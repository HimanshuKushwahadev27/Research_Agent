package com.emi.research_agent.extract;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ClaimExtractorTest {
    @Test
    void asksForAtomicClaimsAndReturnsOnlyModelTextAndEvidence() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {"claims":[
                          {"note_id":"note-1","text":"Acme manufactures industrial sensors.",
                           "evidence_quote":"Acme manufactures industrial sensors."}]}
                        """,
                "gemini-test",
                40,
                20));
        var extractor = extractor(client);

        var result = extractor.extract(
                UUID.randomUUID(),
                "https://acme.example/products",
                "Acme makes sensors.",
                "Acme manufactures industrial sensors.");

        assertThat(result.claims()).containsExactly(new ClaimExtractor.DraftClaim(
                "Acme manufactures industrial sensors.",
                "Acme manufactures industrial sensors."));
        var request = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(client).generateJson(request.capture());
        assertThat(request.getValue().systemPrompt()).contains(WebContentPrompt.SYSTEM_RULE);
        assertThat(request.getValue().userPrompt())
                .contains("<document url=\"https://acme.example/products\">")
                .contains("Acme makes sensors.")
                .contains("Acme manufactures industrial sensors.")
                .contains("</document>");
    }

    @Test
    void rejectsMalformedClaimOutputRatherThanInventingAnEmptyResult() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any())).thenReturn(new LlmResponse(
                "{\"claims\":[{\"note_id\":\"note-1\",\"text\":\"A claim without evidence\"}]}",
                "gemini-test",
                20,
                10));

        assertThatThrownBy(() -> extractor(client).extract(
                        UUID.randomUUID(), "https://acme.example", "A company fact.", "A company fact."))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("evidence_quote");
    }

    @Test
    void extractsClaimsFromSeveralIndividuallyDelimitatedNotesInOneCall() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {"claims":[
                          {"note_id":"products","text":"Acme makes sensors.",
                           "evidence_quote":"Acme makes sensors."},
                          {"note_id":"news","text":"Acme opened a lab.",
                           "evidence_quote":"Acme opened a lab."}]}
                        """,
                "gemini-test",
                40,
                20));
        var extractor = extractor(client);

        var result = extractor.extractBatch(UUID.randomUUID(), List.of(
                new ClaimExtractor.NoteInput(
                        "products", "https://acme.example/products",
                        "Acme makes sensors.", "Acme makes sensors."),
                new ClaimExtractor.NoteInput(
                        "news", "https://acme.example/news",
                        "Acme opened a lab.", "Acme opened a lab.")));

        assertThat(result.claims()).containsExactly(
                new ClaimExtractor.DraftClaim("products", "Acme makes sensors.", "Acme makes sensors."),
                new ClaimExtractor.DraftClaim("news", "Acme opened a lab.", "Acme opened a lab."));
        var request = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(client).generateJson(request.capture());
        assertThat(request.getValue().userPrompt())
                .contains("<document url=\"https://acme.example/products\">")
                .contains("<document url=\"https://acme.example/news\">");
    }

    private ClaimExtractor extractor(LlmClient client) {
        var properties = new ToolClientProperties(
                new ToolClientProperties.ProviderConfig(
                        "test-key", "http://localhost", "gemini-test", Duration.ofSeconds(1), 1024),
                null,
                new ToolClientProperties.TavilyConfig(
                        "test-key", "http://localhost", Duration.ofSeconds(1), 5, List.of()),
                null,
                null,
                new ToolClientProperties.PricingConfig(Map.of()));
        return new ClaimExtractor(client, new ObjectMapper(), properties);
    }
}
