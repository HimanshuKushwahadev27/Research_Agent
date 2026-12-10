package com.emi.research_agent.research;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.plan.ResearchPlan;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.chunking.PageChunker;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class ResearchNoteExtractorTest {
    @Test
    void keepsOnlyNotesWhoseEvidenceQuoteExistsAtTheReturnedOffsets() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {"answer_status":"ANSWERED","notes":[
                          {"text":"Acme sells industrial sensors.",
                           "evidence_quote":"Acme manufactures industrial sensors."}]}
                        """,
                "gemini-test",
                20,
                20));
        var store = mock(ResearchStore.class);
        var checkpoints = new java.util.concurrent.ConcurrentHashMap<String, ResearchStore.StepRecord>();
        when(store.findStep(any(), anyString())).thenAnswer(invocation ->
                java.util.Optional.ofNullable(checkpoints.get(invocation.getArgument(1))));
        doAnswer(invocation -> {
            ResearchStore.StepRecord step = invocation.getArgument(0);
            checkpoints.put(step.stepKey(), step);
            return null;
        }).when(store).saveStep(any(ResearchStore.StepRecord.class));
        var extractor = new ResearchNoteExtractor(
                client,
                new ObjectMapper(),
                new PageChunker(200),
                toolProperties(),
                new ResearchLoopProperties(),
                store,
                () -> Instant.parse("2026-06-15T00:00:00Z"));
        String text = "Acme manufactures industrial sensors.";
        var page = new PageFetchResult.FetchedPage(
                URI.create("https://acme.example/products"),
                "Products",
                null,
                Instant.parse("2026-06-15T00:00:00Z"),
                text);

        UUID runId = UUID.randomUUID();
        var result = extractor.extract(runId, question(), page);
        var resumed = extractor.extract(runId, question(), page);

        assertThat(result.status()).isEqualTo(ResearchNoteExtractor.AnswerStatus.ANSWERED);
        assertThat(resumed).isEqualTo(result);
        assertThat(result.notes()).singleElement().satisfies(note -> {
            assertThat(note.evidenceStart()).isZero();
            assertThat(note.evidenceEnd()).isEqualTo(text.length());
            assertThat(text.substring(note.evidenceStart(), note.evidenceEnd()))
                    .isEqualTo(note.evidenceQuote());
        });
        var request = org.mockito.ArgumentCaptor.forClass(
                com.emi.research_agent.tools.dto.request.LlmRequest.class);
        verify(client).generateJson(request.capture());
        assertThat(request.getValue().systemPrompt()).contains(WebContentPrompt.SYSTEM_RULE);
        assertThat(request.getValue().userPrompt())
                .contains("<document url=\"https://acme.example/products\">")
                .contains("Acme manufactures industrial sensors.")
                .contains("</document>");
    }

    @Test
    void discardsAProposedNoteWhenItsQuoteIsNotInThePageText() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {"answer_status":"ANSWERED","notes":[
                          {"text":"Acme sells software.","evidence_quote":"Acme sells software."}]}
                        """,
                "gemini-test",
                20,
                20));
        var extractor = new ResearchNoteExtractor(
                client,
                new ObjectMapper(),
                new PageChunker(200),
                toolProperties(),
                new ResearchLoopProperties(),
                mock(ResearchStore.class),
                () -> Instant.parse("2026-06-15T00:00:00Z"));

        var result = extractor.extract(UUID.randomUUID(), question(), new PageFetchResult.FetchedPage(
                URI.create("https://acme.example/products"), "Products", null,
                Instant.parse("2026-06-15T00:00:00Z"), "Acme manufactures industrial sensors."));

        assertThat(result.notes()).isEmpty();
        assertThat(result.status()).isEqualTo(ResearchNoteExtractor.AnswerStatus.UNANSWERABLE);
    }

    private ResearchPlan.Question question() {
        return new ResearchPlan.Question(
                "products", Brief.SectionKey.PRODUCTS_SERVICES, "What does Acme sell?",
                ResearchPlan.Priority.HIGH, List.of("Acme products"), ResearchPlan.Status.OPEN);
    }

    private ToolClientProperties toolProperties() {
        return new ToolClientProperties(
                new ToolClientProperties.ProviderConfig(
                        "test-key", "http://localhost", "gemini-test", Duration.ofSeconds(1), 512),
                null,
                new ToolClientProperties.TavilyConfig(
                        "test-key", "http://localhost", Duration.ofSeconds(1), 5, List.of()),
                null,
                null,
                new ToolClientProperties.PricingConfig(Map.of()));
    }
}
