package com.emi.research_agent.verify;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.extract.AtomicClaim;
import com.emi.research_agent.extract.ClaimExtractionResult;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.research.ResearchProgressPublisher;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ClaimVerificationServiceTest {
    private static final Instant RETRIEVED_AT = Instant.parse("2026-06-15T00:00:00Z");
    private static final String EVIDENCE = "Acme manufactures industrial sensors.";
    private static final String PAGE_URL = "https://acme.example/products";
    private static final String PAGE_TEXT =
            "Acme manufactures industrial sensors. It has 100 employees.";

    @Test
    void keepsSupportedClaimsAndRemovesWrongNumberUnsupportedAndContradictedClaims() {
        UUID runId = UUID.randomUUID();
        String otherPageUrl = "https://acme.example/history";
        var store = storeWithPages(
                runId,
                page(runId, PAGE_URL, PAGE_TEXT),
                page(runId, otherPageUrl, "Acme was founded in 1998."));
        var citedOnlyVerifier = mock(ClaimVerifier.class);
        when(citedOnlyVerifier.verifyBatch(eq(runId), anyList())).thenAnswer(invocation -> {
            List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
            assertThat(inputs).hasSize(4);
            assertThat(inputs.stream()
                    .flatMap(input -> input.sources().stream())
                    .map(ClaimVerifier.SourcePassage::url))
                    .containsOnly(PAGE_URL);
            return List.of(
                    assessment(inputs.get(0), ClaimVerifier.Verdict.SUPPORTED,
                            "Acme manufactures industrial sensors.", null),
                    assessment(inputs.get(1), ClaimVerifier.Verdict.CONTRADICTED,
                            "has 100 employees.", null),
                    assessment(inputs.get(2), ClaimVerifier.Verdict.NOT_SUPPORTED,
                            null, null),
                    assessment(inputs.get(3), ClaimVerifier.Verdict.CONTRADICTED,
                            "has 100 employees.", null));
        });

        var result = service(citedOnlyVerifier, store).verify(runId, extraction(
                claim(runId, "Acme manufactures industrial sensors.", "Acme manufactures industrial sensors."),
                claim(runId, "Acme has 700 employees.", "has 100 employees."),
                claim(runId, "Acme was founded in 1998.", "Acme manufactures industrial sensors."),
                claim(runId, "Acme has 50 employees.", "has 100 employees.")));

        assertThat(result.claims()).hasSize(1);
        assertThat(result.claims().getFirst().text()).isEqualTo("Acme manufactures industrial sensors.");
        assertThat(result.claims().getFirst().verification().status())
                .isEqualTo(Brief.VerificationStatus.SUPPORTED);
        assertThat(result.statistics().total()).isEqualTo(4);
        assertThat(result.statistics().supported()).isEqualTo(1);
        assertThat(result.statistics().corrected()).isZero();
        assertThat(result.statistics().removed()).isEqualTo(3);
        assertThat(result.statistics().unsupportedInFinal()).isZero();
        verify(citedOnlyVerifier, times(1)).verifyBatch(eq(runId), anyList());
        verify(store, never()).findPagesByRunAndUrl(runId, otherPageUrl);
    }

    @Test
    void rewritesPartiallySupportedClaimAndReverifiesItOnce() {
        UUID runId = UUID.randomUUID();
        var store = storeWithPages(runId, page(runId, PAGE_URL, PAGE_TEXT));
        var verifier = mock(ClaimVerifier.class);
        when(verifier.verifyBatch(eq(runId), anyList()))
                .thenAnswer(invocation -> {
                    List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
                    ClaimVerifier.VerificationInput input = inputs.getFirst();
                    return List.of(assessment(input, ClaimVerifier.Verdict.PARTIALLY_SUPPORTED,
                            "has 100 employees.", "Acme employs 100 people."));
                })
                .thenAnswer(invocation -> {
                    List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
                    ClaimVerifier.VerificationInput input = inputs.getFirst();
                    assertThat(input.claimText()).isEqualTo("Acme employs 100 people.");
                    return List.of(assessment(input, ClaimVerifier.Verdict.SUPPORTED,
                            "has 100 employees.", null));
                });

        var result = service(verifier, store).verify(runId, extraction(
                claim(runId, "Acme employs 1000 people.", "has 100 employees.")));

        assertThat(result.claims()).singleElement().satisfies(verified -> {
            assertThat(verified.text()).isEqualTo("Acme employs 100 people.");
            assertThat(verified.verification().status()).isEqualTo(Brief.VerificationStatus.SUPPORTED);
        });
        assertThat(result.statistics().total()).isEqualTo(1);
        assertThat(result.statistics().supported()).isEqualTo(1);
        assertThat(result.statistics().corrected()).isEqualTo(1);
        assertThat(result.statistics().removed()).isZero();
        verify(verifier, times(2)).verifyBatch(eq(runId), anyList());
    }

    @Test
    void dropsPartialClaimIfItsSingleRewriteIsNotFullySupported() {
        UUID runId = UUID.randomUUID();
        var store = storeWithPages(runId, page(runId, PAGE_URL, PAGE_TEXT));
        var verifier = mock(ClaimVerifier.class);
        when(verifier.verifyBatch(eq(runId), anyList()))
                .thenAnswer(invocation -> {
                    List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
                    ClaimVerifier.VerificationInput input = inputs.getFirst();
                    return List.of(assessment(input, ClaimVerifier.Verdict.PARTIALLY_SUPPORTED,
                            "has 100 employees.", "Acme employs 100 people."));
                })
                .thenAnswer(invocation -> {
                    List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
                    ClaimVerifier.VerificationInput input = inputs.getFirst();
                    return List.of(assessment(input, ClaimVerifier.Verdict.PARTIALLY_SUPPORTED,
                            "has 100 employees.", "Acme has exactly 100 employees."));
                });

        var result = service(verifier, store).verify(runId, extraction(
                claim(runId, "Acme employs 1000 people.", "has 100 employees.")));

        assertThat(result.claims()).isEmpty();
        assertThat(result.statistics().removed()).isEqualTo(1);
        assertThat(result.statistics().unsupportedInFinal()).isZero();
        verify(verifier, times(2)).verifyBatch(eq(runId), anyList());
    }

    @Test
    void omitsClaimsWhenVerifierProviderFailsAndReportsPartialStatus() {
        UUID runId = UUID.randomUUID();
        var store = storeWithPages(runId, page(runId, PAGE_URL, PAGE_TEXT));
        var verifier = mock(ClaimVerifier.class);
        when(verifier.verifyBatch(eq(runId), anyList()))
                .thenThrow(new LlmClient.ProviderException("Groq unavailable", true));
        ClaimExtractionResult extraction = extraction(
                claim(runId, "Acme manufactures industrial sensors.", "Acme manufactures industrial sensors."));
        assertThat(extraction.claims()).hasSize(1);

        var result = service(verifier, store).verify(runId, extraction);

        assertThat(result.status()).isEqualTo(ClaimVerificationResult.Status.PARTIAL);
        assertThat(result.claims()).isEmpty();
        assertThat(result.verificationFailures()).isEqualTo(1);
        assertThat(result.statistics().unsupportedInFinal()).isZero();
        assertThat(result.statistics().removed()).isZero();
        assertThat(result.statistics().unverified()).isEqualTo(1);
        assertThat(result.unverifiedReason()).contains("Groq unavailable");
    }

    @Test
    void marksTimeLimitedAndUnattemptedVerificationBatchesUnverified() {
        UUID runId = UUID.randomUUID();
        var store = storeWithPages(runId, page(runId, PAGE_URL, PAGE_TEXT));
        var verifier = mock(ClaimVerifier.class);
        when(verifier.verifyBatch(eq(runId), anyList()))
                .thenThrow(new RunBudgetLimitException(RunBudgetLimitException.Limit.TIME));
        AtomicClaim[] claims = java.util.stream.IntStream.range(0, 6)
                .mapToObj(index -> claim(runId, "Acme claim " + index + ".", "Acme manufactures industrial sensors."))
                .toArray(AtomicClaim[]::new);

        var result = service(verifier, store).verify(runId, extraction(claims));

        assertThat(result.statistics().total()).isEqualTo(6);
        assertThat(result.statistics().removed()).isZero();
        assertThat(result.statistics().unverified()).isEqualTo(6);
        assertThat(result.verificationFailures()).isEqualTo(6);
        assertThat(result.unverifiedReason()).contains("Run time limit reached");
        verify(verifier, times(1)).verifyBatch(eq(runId), anyList());
    }

    @Test
    void marksPartialRewriteFailureUnverifiedRatherThanRemoved() {
        UUID runId = UUID.randomUUID();
        var store = storeWithPages(runId, page(runId, PAGE_URL, PAGE_TEXT));
        var verifier = mock(ClaimVerifier.class);
        when(verifier.verifyBatch(eq(runId), anyList()))
                .thenAnswer(invocation -> {
                    List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
                    return List.of(assessment(inputs.getFirst(), ClaimVerifier.Verdict.PARTIALLY_SUPPORTED,
                            "has 100 employees.", "Acme employs 100 people."));
                })
                .thenThrow(new RunBudgetLimitException(RunBudgetLimitException.Limit.TIME));

        var result = service(verifier, store).verify(runId, extraction(
                claim(runId, "Acme employs 1000 people.", "has 100 employees.")));

        assertThat(result.statistics().removed()).isZero();
        assertThat(result.statistics().unverified()).isEqualTo(1);
        assertThat(result.claims()).isEmpty();
    }

    @Test
    void capsVerificationAtFortyClaimsAndKeepsBatchesUnderEstimatedTokenLimit() {
        UUID runId = UUID.randomUUID();
        List<AtomicClaim> claims = new ArrayList<>();
        List<ResearchStore.PageRecord> pages = new ArrayList<>();
        Map<String, Brief.SectionKey> sectionById = new java.util.HashMap<>();
        String longPageText = "x".repeat(900) + EVIDENCE + "y".repeat(900);
        int evidenceStart = 900;
        for (int i = 0; i < 45; i++) {
            Brief.SectionKey section = Brief.SectionKey.values()[i % Brief.SectionKey.values().length];
            String url = "https://acme.example/source/" + i;
            pages.add(page(runId, url, longPageText));
            Brief.Source source = new Brief.Source(
                    url,
                    "Source " + i,
                    "acme.example",
                    LocalDate.parse("2026-06-01"),
                    RETRIEVED_AT,
                    EVIDENCE,
                    evidenceStart,
                    evidenceStart + EVIDENCE.length());
            String id = UUID.nameUUIDFromBytes((runId + "claim-" + i).getBytes()).toString();
            claims.add(new AtomicClaim(
                    id, section, "Claim " + i + " about Acme.", List.of(source)));
            sectionById.put(id, section);
        }
        var store = storeWithPages(runId, pages.toArray(ResearchStore.PageRecord[]::new));
        var verifier = mock(ClaimVerifier.class);
        var verifiedBatches = new ArrayList<List<ClaimVerifier.VerificationInput>>();
        when(verifier.verifyBatch(eq(runId), anyList())).thenAnswer(invocation -> {
            List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
            verifiedBatches.add(inputs);
            return inputs.stream().map(input -> assessment(
                    input,
                    ClaimVerifier.Verdict.SUPPORTED,
                    EVIDENCE,
                    null)).toList();
        });

        var result = service(verifier, store).verify(runId,
                new ClaimExtractionResult(ClaimExtractionResult.Status.COMPLETE, claims, 45, 0, 0, 0));

        assertThat(result.statistics().total()).isEqualTo(45);
        assertThat(result.statistics().supported()).isEqualTo(40);
        assertThat(result.statistics().removed()).isZero();
        assertThat(result.statistics().unverified()).isEqualTo(5);
        assertThat(result.unverifiedReason()).contains("Verification cap");
        assertThat(result.claims()).hasSize(40);
        assertThat(verifiedBatches).allSatisfy(batch -> {
            assertThat(batch).hasSizeBetween(1, 5);
            int promptChars = 2500 + batch.stream().mapToInt(input ->
                    250 + input.claimText().length()
                            + input.sources().stream().mapToInt(source -> source.text().length()).sum()).sum();
            assertThat(promptChars).isLessThanOrEqualTo(7200);
        });
        assertThat(verifiedBatches.stream()
                .flatMap(List::stream)
                .map(ClaimVerifier.VerificationInput::claimId)
                .map(sectionById::get)
                .distinct())
                .containsExactlyInAnyOrder(Brief.SectionKey.values());
    }

    @Test
    void reusesCompletedVerificationCheckpointWithoutCallingVerifierAgain() {
        UUID runId = UUID.randomUUID();
        ResearchStore.PageRecord page = page(runId, PAGE_URL, PAGE_TEXT);
        var store = mock(ResearchStore.class);
        var checkpoints = new ConcurrentHashMap<String, ResearchStore.StepRecord>();
        when(store.findStep(eq(runId), anyString())).thenAnswer(invocation ->
                Optional.ofNullable(checkpoints.get(invocation.getArgument(1))));
        doAnswer(invocation -> {
            ResearchStore.StepRecord step = invocation.getArgument(0);
            checkpoints.put(step.stepKey(), step);
            return null;
        }).when(store).saveStep(any(ResearchStore.StepRecord.class));
        when(store.findPagesByRunAndUrl(runId, PAGE_URL)).thenReturn(List.of(page));

        var verifier = mock(ClaimVerifier.class);
        when(verifier.verifyBatch(eq(runId), anyList())).thenAnswer(invocation -> {
            List<ClaimVerifier.VerificationInput> inputs = invocation.getArgument(1);
            return List.of(assessment(
                    inputs.getFirst(),
                    ClaimVerifier.Verdict.SUPPORTED,
                    "Acme manufactures industrial sensors.",
                    null));
        });
        var service = service(verifier, store);
        var extraction = extraction(
                claim(runId, "Acme manufactures industrial sensors.", "Acme manufactures industrial sensors."));

        ClaimVerificationResult first = service.verify(runId, extraction);
        ClaimVerificationResult resumed = service.verify(runId, extraction);

        assertThat(resumed).isEqualTo(first);
        verify(verifier, times(1)).verifyBatch(eq(runId), anyList());
        verify(store, times(1)).saveClaim(any(ResearchStore.ClaimRecord.class));
    }

    private ClaimVerificationService service(ClaimVerifier verifier, ResearchStore store) {
        return new ClaimVerificationService(
                verifier,
                store,
                new ObjectMapper().findAndRegisterModules(),
                () -> RETRIEVED_AT,
                mock(ResearchProgressPublisher.class),
                toolProperties(),
                new SecretRedactor());
    }

    private ToolClientProperties toolProperties() {
        return new ToolClientProperties(
                new ToolClientProperties.ProviderConfig(
                        "gemini-key", "https://api.gemini.test", "gemini-test", Duration.ofSeconds(1), 1024),
                new ToolClientProperties.ProviderConfig(
                        "groq-key", "https://api.groq.test", "groq-test", Duration.ofSeconds(1), 1024),
                new ToolClientProperties.TavilyConfig(
                        "tavily-key", "https://api.tavily.test", Duration.ofSeconds(1), 5, List.of()),
                null,
                null,
                new ToolClientProperties.PricingConfig(Map.of()));
    }

    private ResearchStore storeWithPages(UUID runId, ResearchStore.PageRecord... pages) {
        ResearchStore store = mock(ResearchStore.class);
        when(store.findStep(eq(runId), anyString())).thenReturn(Optional.empty());
        when(store.findPagesByRunAndUrl(eq(runId), anyString())).thenAnswer(invocation ->
                List.of(pages).stream()
                        .filter(page -> page.url().equals(invocation.getArgument(1)))
                        .toList());
        return store;
    }

    private ResearchStore.PageRecord page(UUID runId, String url, String text) {
        return new ResearchStore.PageRecord(
                UUID.randomUUID(),
                runId,
                UUID.randomUUID().toString(),
                url,
                "Acme products",
                text,
                LocalDate.parse("2026-06-01"),
                RETRIEVED_AT);
    }

    private AtomicClaim claim(UUID runId, String text, String evidence) {
        int start = PAGE_TEXT.indexOf(evidence);
        var source = new Brief.Source(
                PAGE_URL,
                "Acme products",
                "acme.example",
                LocalDate.parse("2026-06-01"),
                RETRIEVED_AT,
                evidence,
                start,
                start + evidence.length());
        return new AtomicClaim(
                UUID.nameUUIDFromBytes((runId + text).getBytes()).toString(),
                Brief.SectionKey.OVERVIEW,
                text,
                List.of(source));
    }

    private ClaimExtractionResult extraction(AtomicClaim... claims) {
        return new ClaimExtractionResult(
                ClaimExtractionResult.Status.COMPLETE, List.of(claims), claims.length, 0, 0, 0);
    }

    private ClaimVerifier.Assessment assessment(
            ClaimVerifier.VerificationInput input,
            ClaimVerifier.Verdict verdict,
            String quote,
            String correctedClaim
    ) {
        String sourceUrl = quote == null ? null : input.sources().getFirst().url();
        return new ClaimVerifier.Assessment(
                input.claimId(),
                verdict,
                "Assessment rationale.",
                quote,
                sourceUrl,
                correctedClaim);
    }
}
