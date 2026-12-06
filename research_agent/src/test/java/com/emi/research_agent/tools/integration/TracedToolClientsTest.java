package com.emi.research_agent.tools.integration;

import com.emi.research_agent.budget.InMemoryBudgetManager;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.trace.ToolCallRecorder;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.request.PageFetchRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.emi.research_agent.tools.fetch.PageFetcher;
import com.emi.research_agent.tools.fetch.TracedPageFetcher;
import com.emi.research_agent.tools.llm.LlmClient;
import com.emi.research_agent.tools.llm.TracedLlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.net.URI;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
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
        var budget = new InMemoryBudgetManager(properties, clock);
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
                new ToolClientProperties.RetryConfig(2, Duration.ZERO, Duration.ZERO));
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
        var fetcher = new TracedPageFetcher(delegate, urlGuard, store, recorder, clock);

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
