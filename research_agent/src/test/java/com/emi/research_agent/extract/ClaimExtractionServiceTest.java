package com.emi.research_agent.extract;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.plan.ResearchPlan;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.argThat;

class ClaimExtractionServiceTest {
    private static final String PAGE_TEXT =
            "Acme manufactures industrial sensors. Its headquarters are in Toronto.";
    private static final String EVIDENCE = "Acme manufactures industrial sensors.";

    @Test
    void validatesSourceQuotesPersistsClaimsAndReusesTheCheckpoint() {
        UUID runId = UUID.randomUUID();
        var store = mock(ResearchStore.class);
        var checkpoints = new ConcurrentHashMap<String, ResearchStore.StepRecord>();
        when(store.findStep(eq(runId), anyString())).thenAnswer(invocation ->
                Optional.ofNullable(checkpoints.get(invocation.getArgument(1))));
        doAnswer(invocation -> {
            ResearchStore.StepRecord step = invocation.getArgument(0);
            checkpoints.put(step.stepKey(), step);
            return null;
        }).when(store).saveStep(any(ResearchStore.StepRecord.class));
        var page = storedPage(runId);
        when(store.findPagesByRunAndUrl(runId, page.url())).thenReturn(List.of(page));

        var extractor = mock(ClaimExtractor.class);
        when(extractor.extractBatch(eq(runId), anyList())).thenReturn(new ClaimExtractor.BatchExtraction(List.of(
                        new ClaimExtractor.DraftClaim(
                                "note-1",
                                "Acme manufactures industrial sensors.", EVIDENCE),
                        new ClaimExtractor.DraftClaim(
                                "note-1",
                                "Acme has more than 100,000 employees.", "Acme has more than 100,000 employees."))));
        var service = service(extractor, store);
        var research = researchResult();

        var result = service.extract(runId, research);

        assertThat(result.status()).isEqualTo(ClaimExtractionResult.Status.PARTIAL);
        assertThat(result.claims()).hasSize(1);
        assertThat(result.claims().getFirst().section()).isEqualTo(Brief.SectionKey.PRODUCTS_SERVICES);
        Brief.Claim briefClaim = result.claims().getFirst().toBriefClaim();
        assertThat(briefClaim.verification().status()).isEqualTo(Brief.VerificationStatus.PENDING);
        assertThat(briefClaim.sources()).singleElement().satisfies(source -> {
            assertThat(source.url()).isEqualTo(page.url());
            assertThat(source.publisher()).isEqualTo("acme.example");
            assertThat(source.publishedDate()).isEqualTo(page.publishedDate());
            assertThat(source.retrievedAt()).isEqualTo(page.retrievedAt());
            assertThat(source.evidenceQuote()).isEqualTo(EVIDENCE);
            assertThat(PAGE_TEXT.substring(source.evidenceStart(), source.evidenceEnd())).isEqualTo(EVIDENCE);
        });
        verify(store).saveClaim(argThat(claim -> claim.runId().equals(runId)
                && claim.sectionKey().equals("\"products_services\"")));

        var resumed = service.extract(runId, research);

        assertThat(resumed).isEqualTo(result);
        verify(extractor, times(1)).extractBatch(eq(runId), anyList());
        verify(store, times(1)).saveClaim(any(ResearchStore.ClaimRecord.class));
    }

    @Test
    void rejectsNotesThatDoNotMatchTheirExactStoredPageText() {
        UUID runId = UUID.randomUUID();
        var store = mock(ResearchStore.class);
        when(store.findStep(eq(runId), anyString())).thenReturn(Optional.empty());
        var page = storedPage(runId);
        when(store.findPagesByRunAndUrl(runId, page.url())).thenReturn(List.of(
                new ResearchStore.PageRecord(
                        page.id(),
                        page.runId(),
                        page.urlHash(),
                        page.url(),
                        page.title(),
                        "Different page content.",
                        page.publishedDate(),
                        page.retrievedAt())));
        var extractor = mock(ClaimExtractor.class);

        var result = service(extractor, store).extract(runId, researchResult());

        assertThat(result.status()).isEqualTo(ClaimExtractionResult.Status.PARTIAL);
        assertThat(result.notesRejected()).isEqualTo(1);
        assertThat(result.claims()).isEmpty();
        verifyNoInteractions(extractor);
        verify(store, never()).saveClaim(any());
    }

    @Test
    void reportsProviderFailureAsPartialWithoutPersistingUnsupportedClaims() {
        UUID runId = UUID.randomUUID();
        var store = mock(ResearchStore.class);
        when(store.findStep(eq(runId), anyString())).thenReturn(Optional.empty());
        var page = storedPage(runId);
        when(store.findPagesByRunAndUrl(runId, page.url())).thenReturn(List.of(page));
        var extractor = mock(ClaimExtractor.class);
        when(extractor.extractBatch(any(), anyList()))
                .thenThrow(new LlmClient.ProviderException("provider unavailable", true))
                .thenReturn(new ClaimExtractor.BatchExtraction(List.of(
                        new ClaimExtractor.DraftClaim("note-1", "Acme makes sensors.", EVIDENCE))));

        var claimService = service(extractor, store);
        var result = claimService.extract(runId, researchResult());

        assertThat(result.status()).isEqualTo(ClaimExtractionResult.Status.PARTIAL);
        assertThat(result.modelFailures()).isEqualTo(1);
        assertThat(result.claims()).isEmpty();
        verify(store, never()).saveStep(any(ResearchStore.StepRecord.class));
        verify(store, never()).saveClaim(any());

        var resumed = claimService.extract(runId, researchResult());

        assertThat(resumed.claims()).hasSize(1);
        verify(extractor, times(2)).extractBatch(any(), anyList());
        verify(store).saveStep(any(ResearchStore.StepRecord.class));
    }

    @Test
    void capsExtractionAtFortyNotesAndUsesBatchesOfAtMostSix() {
        UUID runId = UUID.randomUUID();
        var store = mock(ResearchStore.class);
        when(store.findStep(eq(runId), anyString())).thenReturn(Optional.empty());
        List<ResearchStore.PageRecord> pages = java.util.stream.IntStream.range(0, 42)
                .mapToObj(index -> new ResearchStore.PageRecord(
                        UUID.randomUUID(),
                        runId,
                        "hash-" + index,
                        "https://acme.example/products/" + index,
                        "Products",
                        PAGE_TEXT,
                        LocalDate.parse("2026-06-01"),
                        Instant.parse("2026-06-15T00:00:00Z")))
                .toList();
        when(store.findPagesByRunAndUrl(eq(runId), anyString())).thenAnswer(invocation -> pages.stream()
                .filter(page -> page.url().equals(invocation.getArgument(1)))
                .toList());
        var extractor = mock(ClaimExtractor.class);
        when(extractor.extractBatch(eq(runId), anyList())).thenAnswer(invocation -> {
            List<ClaimExtractor.NoteInput> inputs = invocation.getArgument(1);
            return new ClaimExtractor.BatchExtraction(inputs.stream()
                    .map(input -> new ClaimExtractor.DraftClaim(
                            input.id(), "Acme manufactures industrial sensors.", EVIDENCE))
                    .toList());
        });
        List<ResearchLoopResult.ResearchNote> notes = pages.stream()
                .map(page -> new ResearchLoopResult.ResearchNote(
                        "products",
                        "Acme makes industrial sensors.",
                        page.url(),
                        page.title(),
                        page.publishedDate(),
                        page.retrievedAt(),
                        EVIDENCE,
                        PAGE_TEXT.indexOf(EVIDENCE),
                        PAGE_TEXT.indexOf(EVIDENCE) + EVIDENCE.length()))
                .toList();
        var research = new ResearchLoopResult(
                ResearchLoopResult.Status.COMPLETE,
                researchResult().questions(),
                notes,
                1,
                1,
                42,
                0,
                ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED);

        var result = service(extractor, store).extract(runId, research);

        assertThat(result.notesProcessed()).isEqualTo(40);
        assertThat(result.notesSkippedByLimit()).isEqualTo(2);
        assertThat(result.claims()).hasSize(40);
        var batches = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(extractor, times(7)).extractBatch(eq(runId), batches.capture());
        assertThat(batches.getAllValues()).allSatisfy(batch -> assertThat(batch).hasSizeBetween(1, 6));
    }

    @Test
    void stopsExtractionCallsAfterTheRunTimeBudgetIsReached() {
        UUID runId = UUID.randomUUID();
        var store = mock(ResearchStore.class);
        when(store.findStep(eq(runId), anyString())).thenReturn(Optional.empty());
        List<ResearchStore.PageRecord> pages = java.util.stream.IntStream.range(0, 7)
                .mapToObj(index -> new ResearchStore.PageRecord(
                        UUID.randomUUID(),
                        runId,
                        "time-hash-" + index,
                        "https://acme.example/products/time-" + index,
                        "Products",
                        PAGE_TEXT,
                        LocalDate.parse("2026-06-01"),
                        Instant.parse("2026-06-15T00:00:00Z")))
                .toList();
        when(store.findPagesByRunAndUrl(eq(runId), anyString())).thenAnswer(invocation -> pages.stream()
                .filter(page -> page.url().equals(invocation.getArgument(1)))
                .toList());
        var extractor = mock(ClaimExtractor.class);
        when(extractor.extractBatch(eq(runId), anyList()))
                .thenThrow(new RunBudgetLimitException(RunBudgetLimitException.Limit.TIME));
        List<ResearchLoopResult.ResearchNote> notes = pages.stream()
                .map(page -> new ResearchLoopResult.ResearchNote(
                        "products",
                        "Acme makes industrial sensors.",
                        page.url(),
                        page.title(),
                        page.publishedDate(),
                        page.retrievedAt(),
                        EVIDENCE,
                        PAGE_TEXT.indexOf(EVIDENCE),
                        PAGE_TEXT.indexOf(EVIDENCE) + EVIDENCE.length()))
                .toList();
        var research = new ResearchLoopResult(
                ResearchLoopResult.Status.COMPLETE,
                researchResult().questions(),
                notes,
                1,
                1,
                7,
                0,
                ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED);

        var result = service(extractor, store).extract(runId, research);

        assertThat(result.status()).isEqualTo(ClaimExtractionResult.Status.PARTIAL);
        assertThat(result.modelFailures()).isEqualTo(1);
        assertThat(result.notesProcessed()).isZero();
        assertThat(result.claims()).isEmpty();
        verify(extractor, times(1)).extractBatch(eq(runId), anyList());
    }

    private ClaimExtractionService service(ClaimExtractor extractor, ResearchStore store) {
        var tools = new ToolClientProperties(
                new ToolClientProperties.ProviderConfig(
                        "test-key", "http://localhost", "gemini-test", Duration.ofSeconds(1), 1024),
                null,
                new ToolClientProperties.TavilyConfig(
                        "test-key", "http://localhost", Duration.ofSeconds(1), 5, List.of()),
                null,
                null,
                new ToolClientProperties.PricingConfig(Map.of()));
        return new ClaimExtractionService(
                extractor,
                store,
                new ObjectMapper().findAndRegisterModules(),
                () -> Instant.parse("2026-06-15T00:00:00Z"),
                tools,
                new SecretRedactor());
    }

    private ResearchLoopResult researchResult() {
        int start = PAGE_TEXT.indexOf(EVIDENCE);
        return new ResearchLoopResult(
                ResearchLoopResult.Status.COMPLETE,
                List.of(new ResearchPlan.Question(
                        "products",
                        Brief.SectionKey.PRODUCTS_SERVICES,
                        "What does Acme sell?",
                        ResearchPlan.Priority.HIGH,
                        List.of("Acme products"),
                        ResearchPlan.Status.ANSWERED)),
                List.of(new ResearchLoopResult.ResearchNote(
                        "products",
                        "Acme makes industrial sensors.",
                        "https://acme.example/products",
                        "Products",
                        LocalDate.parse("2026-06-01"),
                        Instant.parse("2026-06-15T00:00:00Z"),
                        EVIDENCE,
                        start,
                        start + EVIDENCE.length())),
                1,
                1,
                1,
                0,
                ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED);
    }

    private ResearchStore.PageRecord storedPage(UUID runId) {
        return new ResearchStore.PageRecord(
                UUID.randomUUID(),
                runId,
                "url-hash",
                "https://acme.example/products",
                "Products",
                PAGE_TEXT,
                LocalDate.parse("2026-06-01"),
                Instant.parse("2026-06-15T00:00:00Z"));
    }
}
