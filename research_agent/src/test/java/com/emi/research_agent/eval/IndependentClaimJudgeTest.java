package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class IndependentClaimJudgeTest {
    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

    @Test
    void countsSupportedAndUnsupportedClaimsAgainstStoredPages() {
        UUID runId = UUID.randomUUID();
        LlmClient judgeLlm = mock(LlmClient.class);
        ResearchStore store = mock(ResearchStore.class);
        ToolClientProperties props = new ToolClientProperties(
                new ToolClientProperties.ProviderConfig("key", "http://localhost", "gemini-2.5-flash",
                        Duration.ofSeconds(10), 2048),
                null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var judge = judge(judgeLlm, store, new ObjectMapper(), props, new RunBudgetProperties());

        String pageText = "Acme Corp was founded in 2020 in Bengaluru.";
        String quote1 = "Acme Corp was founded in 2020";
        String quote2 = "in Bengaluru.";
        when(store.findPagesByRunAndUrl(runId, "https://acme.example/about"))
                .thenReturn(List.of(new ResearchStore.PageRecord(
                        UUID.randomUUID(), runId, "h1", "https://acme.example/about",
                        "About Acme", pageText, null, NOW)));

        when(judgeLlm.generateJson(any()))
                .thenReturn(new LlmResponse(
                        "{\"supported\":true,\"rationale\":\"Quote directly confirms founding year.\"}",
                        "gemini-2.5-flash", 10, 5))
                .thenReturn(new LlmResponse(
                        "{\"supported\":false,\"rationale\":\"Passage does not mention revenue.\"}",
                        "gemini-2.5-flash", 10, 5));

        Brief brief = briefWithClaims(List.of(
                claim("c1", "Acme Corp was founded in 2020.", quote1, 0, quote1.length(),
                        Brief.VerificationStatus.SUPPORTED),
                claim("c2", "Acme Corp earned $50M revenue.", quote2,
                        pageText.indexOf(quote2), pageText.indexOf(quote2) + quote2.length(),
                        Brief.VerificationStatus.SUPPORTED),
                claim("c3", "Unverified claim.", "Missing quote", 0, 13,
                        Brief.VerificationStatus.NOT_SUPPORTED)
        ));

        var result = judge.evaluateBrief(runId, brief, true);

        assertThat(result.totalClaims()).isEqualTo(3);
        assertThat(result.supportedClaims()).isEqualTo(1);
        assertThat(result.unsupportedClaims()).isEqualTo(1);
        assertThat(result.notCheckedClaims()).isEqualTo(1);
        assertThat(result.rejectionRationales()).containsExactly("Passage does not mention revenue.");
        assertThat(result.rationaleExamples())
                .extracting(IndependentClaimJudge.JudgeRationale::supported)
                .containsExactly(true, false);
    }

    @Test
    void missingPassageIsNotCheckedAndDoesNotCallJudge() {
        UUID runId = UUID.randomUUID();
        LlmClient judgeLlm = mock(LlmClient.class);
        ResearchStore store = mock(ResearchStore.class);
        var judge = judge(judgeLlm, store, new ObjectMapper(), properties(), new RunBudgetProperties());
        when(store.findPagesByRunAndUrl(runId, "https://acme.example/about"))
                .thenReturn(List.of(new ResearchStore.PageRecord(
                        UUID.randomUUID(), runId, "h1", "https://acme.example/about",
                        "About Acme", "No matching quote here.", null, NOW)));

        var result = judge.evaluateBrief(
                runId,
                briefWithClaims(List.of(claim(
                        "c1", "Acme was founded in 2020.", "Acme Corp was founded in 2020",
                        0, "Acme Corp was founded in 2020".length(),
                        Brief.VerificationStatus.SUPPORTED))),
                true);

        assertThat(result.supportedClaims()).isZero();
        assertThat(result.unsupportedClaims()).isZero();
        assertThat(result.notCheckedClaims()).isEqualTo(1);
        assertThat(result.missingPassageClaims()).isEqualTo(1);
        verify(judgeLlm, never()).generateJson(any());
    }

    @Test
    void providerFailureIsNotCountedAsUnsupported() {
        UUID runId = UUID.randomUUID();
        LlmClient judgeLlm = mock(LlmClient.class);
        ResearchStore store = mock(ResearchStore.class);
        var judge = judge(judgeLlm, store, new ObjectMapper(), properties(), new RunBudgetProperties());
        String quote = "Acme Corp was founded in 2020";
        String pageText = quote + " in Bengaluru.";
        when(store.findPagesByRunAndUrl(runId, "https://acme.example/about"))
                .thenReturn(List.of(new ResearchStore.PageRecord(
                        UUID.randomUUID(), runId, "h1", "https://acme.example/about",
                        "About Acme", pageText, null, NOW)));
        when(judgeLlm.generateJson(any())).thenThrow(new LlmClient.ProviderException(
                "Gemini returned HTTP 429: Authorization: Bearer abc123", false,
                429, null, false, null));

        var result = judge.evaluateBrief(
                runId,
                briefWithClaims(List.of(claim(
                        "c1", "Acme was founded in 2020.", quote, 0, quote.length(),
                        Brief.VerificationStatus.SUPPORTED))),
                true);

        assertThat(result.unsupportedClaims()).isZero();
        assertThat(result.notCheckedClaims()).isEqualTo(1);
        assertThat(result.providerFailures()).isEqualTo(1);
        assertThat(result.budgetFailures()).isZero();
    }

    @Test
    void budgetFailureIsNotCountedAsProviderFailureOrUnsupported() {
        UUID runId = UUID.randomUUID();
        LlmClient judgeLlm = mock(LlmClient.class);
        ResearchStore store = mock(ResearchStore.class);
        var judge = judge(judgeLlm, store, new ObjectMapper(), properties(), new RunBudgetProperties());
        String quote = "Acme Corp was founded in 2020";
        when(store.findPagesByRunAndUrl(runId, "https://acme.example/about"))
                .thenReturn(List.of(new ResearchStore.PageRecord(
                        UUID.randomUUID(), runId, "h1", "https://acme.example/about",
                        "About Acme", quote + " in Bengaluru.", null, NOW)));
        when(judgeLlm.generateJson(any())).thenThrow(
                new RunBudgetLimitException(RunBudgetLimitException.Limit.TOKENS));

        var result = judge.evaluateBrief(
                runId,
                briefWithClaims(List.of(claim(
                        "c1", "Acme was founded in 2020.", quote, 0, quote.length(),
                        Brief.VerificationStatus.SUPPORTED))),
                true);

        assertThat(result.unsupportedClaims()).isZero();
        assertThat(result.notCheckedClaims()).isEqualTo(1);
        assertThat(result.providerFailures()).isZero();
        assertThat(result.budgetFailures()).isEqualTo(1);
    }

    @Test
    void invalidJudgeJsonIsNotCountedAsUnsupported() {
        UUID runId = UUID.randomUUID();
        LlmClient judgeLlm = mock(LlmClient.class);
        ResearchStore store = mock(ResearchStore.class);
        var judge = judge(judgeLlm, store, new ObjectMapper(), properties(), new RunBudgetProperties());
        String quote = "Acme Corp was founded in 2020";
        when(store.findPagesByRunAndUrl(runId, "https://acme.example/about"))
                .thenReturn(List.of(new ResearchStore.PageRecord(
                        UUID.randomUUID(), runId, "h1", "https://acme.example/about",
                        "About Acme", quote + " in Bengaluru.", null, NOW)));
        when(judgeLlm.generateJson(any())).thenReturn(new LlmResponse(
                "not-json", "gemini-2.5-flash", 10, 5));

        var result = judge.evaluateBrief(
                runId,
                briefWithClaims(List.of(claim(
                        "c1", "Acme was founded in 2020.", quote, 0, quote.length(),
                        Brief.VerificationStatus.SUPPORTED))),
                true);

        assertThat(result.unsupportedClaims()).isZero();
        assertThat(result.notCheckedClaims()).isEqualTo(1);
        assertThat(result.responseParseFailures()).isEqualTo(1);
    }

    @Test
    void judgeSchemaAvoidsUnsupportedGeminiKeywords() {
        UUID runId = UUID.randomUUID();
        LlmClient judgeLlm = mock(LlmClient.class);
        ResearchStore store = mock(ResearchStore.class);
        var judge = judge(judgeLlm, store, new ObjectMapper(), properties(), new RunBudgetProperties());
        String quote = "Acme Corp was founded in 2020";
        String pageText = quote + " in Bengaluru.";
        when(store.findPagesByRunAndUrl(runId, "https://acme.example/about"))
                .thenReturn(List.of(new ResearchStore.PageRecord(
                        UUID.randomUUID(), runId, "h1", "https://acme.example/about",
                        "About Acme", pageText, null, NOW)));
        when(judgeLlm.generateJson(any())).thenReturn(new LlmResponse(
                "{\"supported\":true,\"rationale\":\"The passage confirms the date.\"}",
                "gemini-2.5-flash", 10, 5));

        judge.evaluateBrief(
                runId,
                briefWithClaims(List.of(claim(
                        "c1", "Acme was founded in 2020.", quote, 0, quote.length(),
                        Brief.VerificationStatus.SUPPORTED))),
                true);

        var request = forClass(LlmRequest.class);
        verify(judgeLlm).generateJson(request.capture());
        assertThat(request.getValue().jsonSchema().toString())
                .doesNotContain("additionalProperties", "minLength");
    }

    @Test
    void samplesSupportedClaimsWithinTheJudgeCallBudget() {
        UUID runId = UUID.randomUUID();
        LlmClient judgeLlm = mock(LlmClient.class);
        ResearchStore store = mock(ResearchStore.class);
        String quote = "Acme Corp was founded in 2020";
        String pageText = quote + " in Bengaluru.";
        when(store.findPagesByRunAndUrl(runId, "https://acme.example/about"))
                .thenReturn(List.of(new ResearchStore.PageRecord(
                        UUID.randomUUID(), runId, "h1", "https://acme.example/about",
                        "About Acme", pageText, null, NOW)));
        when(judgeLlm.generateJson(any())).thenReturn(new LlmResponse(
                "{\"supported\":true,\"rationale\":\"The passage confirms the claim.\"}",
                "gemini-2.5-flash", 10, 5));
        var limits = new RunBudgetProperties();
        limits.setJudgeLlmCalls(2);
        var judge = judge(judgeLlm, store, new ObjectMapper(), properties(), limits);
        List<Brief.Claim> claims = java.util.stream.IntStream.range(0, 5)
                .mapToObj(index -> claim(
                        "claim-" + index,
                        "Acme was founded in 2020.",
                        quote,
                        0,
                        quote.length(),
                        Brief.VerificationStatus.SUPPORTED))
                .toList();

        var result = judge.evaluateBrief(runId, briefWithClaims(claims), true);

        assertThat(result.sampledClaims()).isEqualTo(2);
        assertThat(result.supportedClaims()).isEqualTo(2);
        assertThat(result.notCheckedClaims()).isEqualTo(3);
        verify(judgeLlm, times(2)).generateJson(any());
    }

    private ToolClientProperties properties() {
        return new ToolClientProperties(
                new ToolClientProperties.ProviderConfig("key", "http://localhost", "gemini-2.5-flash",
                        Duration.ofSeconds(10), 2048),
                null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
    }

    private IndependentClaimJudge judge(
            LlmClient judgeLlm,
            ResearchStore store,
            ObjectMapper mapper,
            ToolClientProperties toolProperties,
            RunBudgetProperties budgetProperties
    ) {
        return new IndependentClaimJudge(
                judgeLlm,
                store,
                mapper,
                toolProperties,
                new SecretRedactor(),
                mock(BudgetManager.class),
                budgetProperties);
    }

    private Brief briefWithClaims(List<Brief.Claim> claims) {
        return new Brief(
                new Brief.CompanyInput("Acme", "https://acme.example", "IN"),
                new Brief.ResolvedEntity("Acme Corp", List.of(), "acme.example", "IN", "Official site"),
                Brief.Status.COMPLETE,
                new Brief.Limits(10_000, BigDecimal.ONE, 60),
                new Brief.Usage(0, 0, BigDecimal.ZERO, 1.0, 1, 1, 0),
                List.of(new Brief.Section(Brief.SectionKey.OVERVIEW, Brief.SectionStatus.FOUND, claims)));
    }

    private Brief.Claim claim(
            String id,
            String text,
            String quote,
            int start,
            int end,
            Brief.VerificationStatus status
    ) {
        return new Brief.Claim(
                id,
                text,
                List.of(new Brief.Source(
                        "https://acme.example/about", "About Acme", "acme.example",
                        null, NOW, quote, start, end)),
                new Brief.Verification(status, Brief.VerificationMethod.LLM, "Note"),
                null);
    }
}
