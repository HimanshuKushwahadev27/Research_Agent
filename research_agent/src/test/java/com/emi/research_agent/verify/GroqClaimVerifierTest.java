package com.emi.research_agent.verify;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.llm.LlmClient;
import com.emi.research_agent.trace.SecretRedactor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class GroqClaimVerifierTest {
    private static final UUID RUN_ID = UUID.randomUUID();

    @Test
    void submitsOnlyClaimAndCitedSourceTextAndParsesBatchAssessment() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any(LlmRequest.class))).thenReturn(new LlmResponse(
                """
                {"assessments":[{"claim_id":"claim-1","verdict":"SUPPORTED",
                "rationale":"The cited page states this directly.",
                "supporting_quote":"Acme manufactures sensors.",
                "supporting_source_url":"https://acme.example/products",
                "corrected_claim":null}]}
                """,
                "groq-test",
                40,
                20));
        var verifier = verifier(client);
        var input = new ClaimVerifier.VerificationInput(
                "claim-1",
                "Acme manufactures sensors.",
                List.of(new ClaimVerifier.SourcePassage(
                        "https://acme.example/products",
                        "Acme manufactures sensors.")));

        var assessments = verifier.verifyBatch(RUN_ID, List.of(input));

        assertThat(assessments).containsExactly(new ClaimVerifier.Assessment(
                "claim-1",
                ClaimVerifier.Verdict.SUPPORTED,
                "The cited page states this directly.",
                "Acme manufactures sensors.",
                "https://acme.example/products",
                null));
        var requestCaptor = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(client).generateJson(requestCaptor.capture());
        LlmRequest request = requestCaptor.getValue();
        assertThat(request.temperature()).isZero();
        assertThat(request.systemPrompt()).contains(WebContentPrompt.SYSTEM_RULE);
        assertThat(request.userPrompt())
                .contains("<document url=\\\"https://acme.example/products\\\">")
                .contains("</document>");
        assertThat(request.userPrompt()).contains("Acme manufactures sensors.");
        assertThat(request.userPrompt()).doesNotContain("generator reasoning");
        assertThat(request.jsonSchema().path("required").toString())
                .contains("assessments");
        assertThat(request.jsonSchema()
                .at("/properties/assessments/items/properties/supporting_source_url")
                .has("format"))
                .isFalse();
    }

    @Test
    void rejectsResponsesWithMissingOrUnexpectedClaimIds() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any(LlmRequest.class))).thenReturn(new LlmResponse(
                """
                {"assessments":[{"claim_id":"other-claim","verdict":"SUPPORTED",
                "rationale":"Supported.","supporting_quote":"quote",
                "supporting_source_url":"https://acme.example/source",
                "corrected_claim":null}]}
                """,
                "groq-test",
                20,
                10));

        assertThatThrownBy(() -> verifier(client).verifyBatch(
                RUN_ID,
                List.of(new ClaimVerifier.VerificationInput(
                        "claim-1",
                        "Claim text.",
                        List.of(new ClaimVerifier.SourcePassage(
                                "https://acme.example/source",
                                "Claim text."))))))
                .isInstanceOf(LlmClient.ProviderException.class)
                .hasMessageContaining("claim IDs");
    }

    private GroqClaimVerifier verifier(LlmClient client) {
        var properties = new ToolClientProperties(
                new ToolClientProperties.ProviderConfig(
                        "test-key", "https://api.groq.test", "groq-test", Duration.ofSeconds(1), 1024),
                new ToolClientProperties.ProviderConfig(
                        "test-key", "https://api.groq.test", "groq-test", Duration.ofSeconds(1), 1024),
                new ToolClientProperties.TavilyConfig(
                        "test-key", "https://api.tavily.test", Duration.ofSeconds(1), 5, List.of()),
                null,
                null,
                new ToolClientProperties.PricingConfig(Map.of()));
        return new GroqClaimVerifier(
                client,
                new ObjectMapper(),
                properties,
                new ClassPathResource("schema/claim-verification.schema.json"),
                new SecretRedactor());
    }
}
