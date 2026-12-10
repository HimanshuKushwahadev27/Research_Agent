package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.config.ToolClientProperties;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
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
        var judge = new IndependentClaimJudge(judgeLlm, store, new ObjectMapper(), props);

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
        assertThat(result.unsupportedClaims()).isEqualTo(2);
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
