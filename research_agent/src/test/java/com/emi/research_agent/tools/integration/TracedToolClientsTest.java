package com.emi.research_agent.tools.integration;

import com.emi.research_agent.budget.InMemoryBudgetManager;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.orchestrator.RunCancellationRegistry;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.trace.ToolCallRecorder;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.request.PageFetchRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.emi.research_agent.tools.dto.response.SearchResult;
import com.emi.research_agent.tools.fetch.PageFetcher;
import com.emi.research_agent.tools.fetch.TracedPageFetcher;
import com.emi.research_agent.tools.llm.LlmClient;
import com.emi.research_agent.tools.llm.ProviderCircuitBreaker;
import com.emi.research_agent.tools.llm.TracedLlmClient;
import com.emi.research_agent.tools.search.SearchClient;
import com.emi.research_agent.tools.search.TracedSearchClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class TracedToolClientsTest {
    @Test
    void retriesTransientLlmErrorsAndRecordsEachAttemptAndUsage() {
        var store = mock(ResearchStore.class);
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var recorder = new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock);
        var properties = new ToolClientProperties(
                null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of(
                        "test-model", new ToolClientProperties.ModelPrice(
                                new BigDecimal("2"), new BigDecimal("4")))));
        var budget = new InMemoryBudgetManager(properties, clock, new RunBudgetProperties());
        var attempts = new AtomicInteger();
        LlmClient delegate = request -> {
            if (attempts.getAndIncrement() == 0) {
                throw new LlmClient.ProviderException("temporary", true);
            }
            return new LlmResponse("{\"ok\":true}", "test-model", 500_000, 250_000);
        };
        var client = new TracedLlmClient(
                "test-llm",
                delegate,
                recorder,
                budget,
                new ToolClientProperties.RetryConfig(2, Duration.ZERO, Duration.ZERO),
                new RunCancellationRegistry(),
                new ProviderCircuitBreaker(clock, 5, Duration.ofSeconds(30)),
                store,
                mapper(),
                clock);
        var request = new LlmRequest(
                UUID.randomUUID(), null, "system", "user", mapper().createObjectNode(), 0, 100);

        var response = client.generateJson(request);

        assertThat(response.json()).isEqualTo("{\"ok\":true}");
        assertThat(attempts.get()).isEqualTo(2);
        assertThat(budget.totalCostUsd(request.runId())).isEqualByComparingTo("2");
        verify(store, times(2)).saveTraceEvent(any(ResearchStore.TraceEventRecord.class));
    }

    @Test
    void redactsSecretsFromStructuredTraceFields() {
        var redactor = new SecretRedactor();

        assertThat(redactor.redact("{\"api_key\":\"private\",\"safe\":\"value\"}"))
                .isEqualTo("{\"api_key\":\"[REDACTED]\",\"safe\":\"value\"}");
        assertThat(redactor.redact("Authorization: Bearer abc123")).isEqualTo("Authorization: Bearer [REDACTED]");
        assertThat(redactor.redact("{\"maxOutputTokens\":2048,\"safe\":\"value\"}"))
                .isEqualTo("{\"maxOutputTokens\":2048,\"safe\":\"value\"}");
    }

    @Test
    void capsAttemptsAndDoesNotCountRateLimitsAsCircuitBreakerFailures() {
        var store = mock(ResearchStore.class);
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var recorder = new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock);
        var properties = new ToolClientProperties(null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var budget = new InMemoryBudgetManager(properties, clock, new RunBudgetProperties());
        var attempts = new AtomicInteger();
        LlmClient delegate = request -> {
            attempts.incrementAndGet();
            throw new LlmClient.ProviderException(
                    "rate limited", true, 429, Duration.ZERO, false, null);
        };
        var breaker = new ProviderCircuitBreaker(clock, 1, Duration.ofMinutes(1));
        var client = new TracedLlmClient(
                "gemini",
                delegate,
                recorder,
                budget,
                new ToolClientProperties.RetryConfig(9, Duration.ZERO, Duration.ZERO),
                new RunCancellationRegistry(),
                breaker,
                store,
                mapper(),
                clock);
        var request = new LlmRequest(
                UUID.randomUUID(), null, "system", "user", mapper().createObjectNode(), 0, 100);

        assertThatThrownBy(() -> client.generateJson(request))
                .isInstanceOf(LlmClient.ProviderException.class)
                .hasMessageContaining("rate limited");
        assertThatThrownBy(() -> client.generateJson(request))
                .isInstanceOf(LlmClient.ProviderException.class)
                .hasMessageContaining("rate limited");

        assertThat(attempts.get()).isEqualTo(6);
    }

    @Test
    void stopsRetryWhenDelayWouldExceedTheRunTimeBudget() {
        var store = mock(ResearchStore.class);
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var recorder = new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock);
        var properties = new ToolClientProperties(null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var budget = new InMemoryBudgetManager(properties, clock, new RunBudgetProperties());
        UUID runId = UUID.randomUUID();
        budget.beginRun(runId, new com.emi.research_agent.assemble.Brief.Limits(
                10_000, BigDecimal.ONE, 1));
        var attempts = new AtomicInteger();
        LlmClient delegate = request -> {
            attempts.incrementAndGet();
            throw new LlmClient.ProviderException(
                    "temporarily unavailable", true, 503, Duration.ofSeconds(2), false, null);
        };
        var client = new TracedLlmClient(
                "gemini",
                delegate,
                recorder,
                budget,
                new ToolClientProperties.RetryConfig(3, Duration.ZERO, Duration.ZERO),
                new RunCancellationRegistry(),
                new ProviderCircuitBreaker(clock, 5, Duration.ofSeconds(30)),
                store,
                mapper(),
                clock);
        var request = new LlmRequest(
                runId, null, "system", "user", mapper().createObjectNode(), 0, 10);

        assertThatThrownBy(() -> client.generateJson(request))
                .isInstanceOf(RunBudgetLimitException.class)
                .hasMessageContaining("time");
        assertThat(attempts.get()).isEqualTo(1);
    }

    @Test
    void quotaLatchBlocksTheNextRequestForTheExhaustedModel() {
        var store = mock(ResearchStore.class);
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var properties = new ToolClientProperties(null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var budget = new InMemoryBudgetManager(properties, clock, new RunBudgetProperties());
        UUID runId = UUID.randomUUID();
        budget.beginRun(runId, new com.emi.research_agent.assemble.Brief.Limits(
                10_000, BigDecimal.ONE, 60));
        var attempts = new AtomicInteger();
        LlmClient delegate = request -> {
            attempts.incrementAndGet();
            throw new LlmClient.ProviderException(
                    "daily quota exhausted", false, 429, null, true, null);
        };
        var client = new TracedLlmClient(
                "gemini",
                delegate,
                new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock),
                budget,
                new ToolClientProperties.RetryConfig(3, Duration.ZERO, Duration.ZERO),
                new RunCancellationRegistry(),
                new ProviderCircuitBreaker(clock, 5, Duration.ofSeconds(30)),
                store,
                mapper(),
                clock);
        var firstRequest = new LlmRequest(
                runId, "model-a", "system", "first", mapper().createObjectNode(), 0, 100);
        var secondRequest = new LlmRequest(
                runId, "model-a", "system", "different request", mapper().createObjectNode(), 0, 100);

        assertThatThrownBy(() -> client.generateJson(firstRequest))
                .isInstanceOf(LlmClient.ProviderException.class)
                .satisfies(error -> assertThat(((LlmClient.ProviderException) error).dailyQuotaExhausted()).isTrue());
        assertThatThrownBy(() -> client.generateJson(secondRequest))
                .isInstanceOf(LlmClient.ProviderException.class)
                .satisfies(error -> assertThat(((LlmClient.ProviderException) error).dailyQuotaExhausted()).isTrue());

        assertThat(attempts.get()).isEqualTo(1);
        assertThat(budget.isDailyQuotaExhausted("model-a")).isTrue();
    }

    @Test
    void enforcesStageCallCapBeforeTheProviderRequest() {
        var store = mock(ResearchStore.class);
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var budgetProperties = new RunBudgetProperties();
        budgetProperties.setMaxLlmCallsPerRun(1);
        budgetProperties.setIdentifyLlmCalls(1);
        budgetProperties.setResearchLlmCalls(0);
        budgetProperties.setExtractLlmCalls(0);
        budgetProperties.setJudgeLlmCalls(0);
        var budget = new InMemoryBudgetManager(
                new ToolClientProperties(null, null, null, null, null,
                        new ToolClientProperties.PricingConfig(Map.of())),
                clock,
                budgetProperties);
        UUID runId = UUID.randomUUID();
        budget.beginRun(runId, new com.emi.research_agent.assemble.Brief.Limits(
                10_000, BigDecimal.ONE, 60));
        budget.setPhase(runId, com.emi.research_agent.budget.BudgetManager.Phase.IDENTIFY);
        var attempts = new AtomicInteger();
        LlmClient delegate = request -> {
            attempts.incrementAndGet();
            return new LlmResponse("{\"ok\":true}", "model-a", 5, 3);
        };
        var client = new TracedLlmClient(
                "gemini",
                delegate,
                new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock),
                budget,
                new ToolClientProperties.RetryConfig(1, Duration.ZERO, Duration.ZERO),
                new RunCancellationRegistry(),
                new ProviderCircuitBreaker(clock, 5, Duration.ofSeconds(30)),
                store,
                mapper(),
                clock);

        client.generateJson(new LlmRequest(
                runId, "model-a", "system", "first", mapper().createObjectNode(), 0, 100));
        assertThatThrownBy(() -> client.generateJson(new LlmRequest(
                runId, "model-a", "system", "second", mapper().createObjectNode(), 0, 100)))
                .isInstanceOf(RunBudgetLimitException.class)
                .satisfies(error -> assertThat(((RunBudgetLimitException) error).limit())
                        .isEqualTo(RunBudgetLimitException.Limit.CALLS));

        assertThat(attempts.get()).isEqualTo(1);
        assertThat(budget.callUsage(runId, com.emi.research_agent.budget.BudgetManager.Phase.IDENTIFY).used())
                .isEqualTo(1);
    }

    @Test
    void doesNotRepeatCompletedLlmRequestWhenItsCheckpointExists() throws Exception {
        var store = mock(ResearchStore.class);
        var saved = new AtomicReference<ResearchStore.StepRecord>();
        when(store.findStep(any(), anyString())).thenAnswer(invocation ->
                Optional.ofNullable(saved.get()));
        doAnswer(invocation -> {
            saved.set(invocation.getArgument(0));
            return null;
        }).when(store).saveStep(any(ResearchStore.StepRecord.class));
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var recorder = new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock);
        var properties = new ToolClientProperties(null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var budget = new InMemoryBudgetManager(properties, clock, new RunBudgetProperties());
        var calls = new AtomicInteger();
        LlmClient delegate = request -> {
            calls.incrementAndGet();
            return new LlmResponse("{\"ok\":true}", "test-model", 5, 3);
        };
        var client = new TracedLlmClient(
                "gemini",
                delegate,
                recorder,
                budget,
                new ToolClientProperties.RetryConfig(1, Duration.ZERO, Duration.ZERO),
                new RunCancellationRegistry(),
                new ProviderCircuitBreaker(clock, 5, Duration.ofSeconds(30)),
                store,
                mapper(),
                clock);
        var request = new LlmRequest(
                UUID.randomUUID(), "test-model", "system", "user", mapper().createObjectNode(), 0, 100);

        client.generateJson(request);
        client.generateJson(request);

        assertThat(calls.get()).isEqualTo(1);
        assertThat(budget.charges(request.runId())).hasSize(1);
    }

    @Test
    void doesNotRepeatCompletedSearchRequestWhenItsCheckpointExists() {
        var store = mock(ResearchStore.class);
        var saved = new AtomicReference<ResearchStore.StepRecord>();
        when(store.findStep(any(), anyString())).thenAnswer(invocation ->
                Optional.ofNullable(saved.get()));
        doAnswer(invocation -> {
            saved.set(invocation.getArgument(0));
            return null;
        }).when(store).saveStep(any(ResearchStore.StepRecord.class));
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var recorder = new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock);
        var budget = new InMemoryBudgetManager(
                new ToolClientProperties(null, null, null, null, null,
                        new ToolClientProperties.PricingConfig(Map.of())),
                clock,
                new RunBudgetProperties());
        SearchClient delegate = mock(SearchClient.class);
        var expected = List.of(new SearchResult(
                "https://example.com", "Example", "Description", null));
        when(delegate.search(any())).thenReturn(expected);
        var client = new TracedSearchClient(
                delegate,
                recorder,
                budget,
                new RunCancellationRegistry(),
                store,
                mapper(),
                clock);
        var request = new com.emi.research_agent.tools.dto.request.SearchRequest(
                UUID.randomUUID(), "example", 5, List.of());

        assertThat(client.search(request)).isEqualTo(expected);
        assertThat(client.search(request)).isEqualTo(expected);

        verify(delegate, times(1)).search(request);
    }

    @Test
    void deniesLlmCallBeforeProviderWhenTheResearchReserveWouldBeConsumed() {
        var store = mock(ResearchStore.class);
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var recorder = new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock);
        var properties = new ToolClientProperties(null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var budget = new InMemoryBudgetManager(properties, clock, new RunBudgetProperties());
        var runId = UUID.randomUUID();
        budget.beginRun(runId, new com.emi.research_agent.assemble.Brief.Limits(
                100, new BigDecimal("1.00"), 60));
        var calls = new AtomicInteger();
        LlmClient delegate = request -> {
            calls.incrementAndGet();
            return new LlmResponse("{\"ok\":true}", "test-model", 1, 1);
        };
        var client = new TracedLlmClient(
                "gemini",
                delegate,
                recorder,
                budget,
                new ToolClientProperties.RetryConfig(1, Duration.ZERO, Duration.ZERO),
                new RunCancellationRegistry(),
                new ProviderCircuitBreaker(clock, 5, Duration.ofSeconds(30)),
                store,
                mapper(),
                clock);
        var request = new LlmRequest(
                runId, "test-model", "system", "user", mapper().createObjectNode(), 0, 100);

        assertThatThrownBy(() -> client.generateJson(request))
                .isInstanceOf(RunBudgetLimitException.class);
        assertThat(calls.get()).isZero();
    }

    @Test
    void returnsCachedPageWithPublicationDateWithoutFetchingAgain() {
        var runId = UUID.randomUUID();
        var uri = URI.create("https://example.com/news");
        var cachedPage = new ResearchStore.PageRecord(
                UUID.randomUUID(), runId, "url-hash", uri.toString(), "Example", "Cached text",
                LocalDate.parse("2026-05-01"), Instant.parse("2026-05-02T00:00:00Z"));
        var store = mock(ResearchStore.class);
        when(store.findPage(eq(runId), any())).thenReturn(Optional.of(cachedPage));
        var delegate = mock(PageFetcher.class);
        var urlGuard = mock(com.emi.research_agent.safety.FetchUrlGuard.class);
        Clock clock = () -> Instant.parse("2026-06-01T00:00:00Z");
        var recorder = new ToolCallRecorder(store, mapper(), new SecretRedactor(), clock);
        var budget = new InMemoryBudgetManager(
                new ToolClientProperties(null, null, null, null, null,
                        new ToolClientProperties.PricingConfig(Map.of())),
                clock,
                new RunBudgetProperties());
        var fetcher = new TracedPageFetcher(
                delegate, urlGuard, store, recorder, clock, budget, new RunCancellationRegistry());

        var result = fetcher.fetch(new PageFetchRequest(runId, uri));

        assertThat(result.status()).isEqualTo(PageFetchResult.Status.OK);
        assertThat(result.page().publishedDate()).isEqualTo(LocalDate.parse("2026-05-01"));
        assertThat(result.page().text()).isEqualTo("Cached text");
        verify(delegate, never()).fetch(any());
    }

    private ObjectMapper mapper() {
        return new ObjectMapper().findAndRegisterModules();
    }
}
