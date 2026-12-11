package com.emi.research_agent.verify;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.extract.AtomicClaim;
import com.emi.research_agent.extract.ClaimExtractionResult;
import com.emi.research_agent.research.ResearchProgressEvent;
import com.emi.research_agent.research.ResearchProgressPublisher;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Verifies extracted claims against their cached cited pages before they can enter a brief.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class ClaimVerificationService {
    private static final String STEP_TYPE = "CLAIM_VERIFICATION_V2";
    private static final int MAX_CLAIMS_PER_RUN = 40;
    private static final int MAX_CLAIMS_PER_BATCH = 5;
    private static final int MAX_BATCH_PROMPT_CHARS = 7200;
    private static final int FIXED_PROMPT_ESTIMATE_CHARS = 2500;
    private static final int PASSAGE_CONTEXT_CHARS = 400;

    private final ClaimVerifier claimVerifier;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ResearchProgressPublisher progressPublisher;
    private final ToolClientProperties toolProperties;
    private final SecretRedactor secretRedactor;

    public ClaimVerificationResult verify(UUID runId, ClaimExtractionResult extraction) {
        List<AtomicClaim> claims = extraction.claims();
        List<AtomicClaim> selectedClaims = prioritizeClaims(claims);
        Set<String> selectedIds = selectedClaims.stream().map(AtomicClaim::id)
                .collect(java.util.stream.Collectors.toSet());
        List<AtomicClaim> limitedClaims = claims.stream()
                .filter(claim -> !selectedIds.contains(claim.id()))
                .toList();
        Map<String, PreparedClaim> preparedById = new LinkedHashMap<>();
        Map<String, String> rejectedInputs = new LinkedHashMap<>();
        for (AtomicClaim claim : selectedClaims) {
            if (preparedById.containsKey(claim.id()) || rejectedInputs.containsKey(claim.id())) {
                throw new IllegalArgumentException("claim IDs must be unique within a verification batch");
            }
            prepareClaim(runId, claim)
                    .ifPresentOrElse(
                            prepared -> preparedById.put(claim.id(), prepared),
                            () -> rejectedInputs.put(
                                    claim.id(),
                                    "No cited evidence quote matched the stored source page."));
        }

        String inputJson = writeJson(new VerificationSnapshot(
                claims.stream().map(AtomicClaim::id).toList(),
                preparedById.values().stream().map(this::verificationInput).toList(),
                rejectedInputs,
                toolProperties.groq().model(),
                toolProperties.groq().maxOutputTokens()));
        String inputHash = sha256(inputJson);
        String finalStepKey = runId + ":" + STEP_TYPE + ":FINAL:" + inputHash;
        Optional<ResearchStore.StepRecord> checkpoint = researchStore.findStep(runId, finalStepKey);
        if (checkpoint.isPresent()) {
            return readResult(checkpoint.get().outputJson());
        }

        publish(runId, "CLAIM_VERIFICATION_STARTED", 0,
                "Verifying " + claims.size() + " extracted claims against their cited sources.");

        Map<String, FinalizedClaim> finalized = new LinkedHashMap<>();
        rejectedInputs.forEach((claimId, reason) -> {
            AtomicClaim claim = findClaim(claims, claimId);
            finalized.put(claimId, new FinalizedClaim(
                    toBriefClaim(claim, claim.text(), claim.sources(),
                            Brief.VerificationStatus.NOT_SUPPORTED, Brief.VerificationMethod.RULE, reason),
                    null,
                    false));
        });

        long verificationStartedNanos = System.nanoTime();
        BatchResults initialResults = verifyBatches(runId, preparedById.values().stream().toList(), "INITIAL");
        Map<String, PreparedClaim> claimsToRewrite = new LinkedHashMap<>();
        Set<String> failedClaimIds = new LinkedHashSet<>(initialResults.failedClaimIds());
        Map<String, String> failureReasons = new LinkedHashMap<>(initialResults.failureReasons());

        for (PreparedClaim prepared : preparedById.values()) {
            ClaimVerifier.Assessment assessment = initialResults.assessments().get(prepared.claim().id());
            if (assessment == null) {
                finalized.put(prepared.claim().id(), pendingAfterFailure(prepared));
                continue;
            }
            switch (assessment.verdict()) {
                case SUPPORTED -> {
                    Optional<PreparedClaim> withEvidence = applySupportingQuote(prepared, assessment);
                    if (withEvidence.isPresent()) {
                        finalized.put(prepared.claim().id(), supported(withEvidence.get(), assessment, false));
                    } else {
                        finalized.put(prepared.claim().id(), removed(
                                prepared,
                                Brief.VerificationStatus.NOT_SUPPORTED,
                                "The verifier's supporting quote was not found in the cited passage."));
                    }
                }
                case PARTIALLY_SUPPORTED -> {
                    Optional<PreparedClaim> corrected = correctedClaim(prepared, assessment);
                    if (corrected.isPresent()) {
                        claimsToRewrite.put(prepared.claim().id(), corrected.get());
                    } else {
                        finalized.put(prepared.claim().id(), removed(
                                prepared,
                                Brief.VerificationStatus.PARTIALLY_SUPPORTED,
                                "The partial assessment did not provide a valid source quote and correction."));
                    }
                }
                case NOT_SUPPORTED, CONTRADICTED -> finalized.put(
                        prepared.claim().id(),
                        removed(prepared, verificationStatus(assessment.verdict()), assessment.rationale()));
            }
        }

        BatchResults rewriteResults = verifyBatches(
                runId, claimsToRewrite.values().stream().toList(), "REWRITE");
        failedClaimIds.addAll(rewriteResults.failedClaimIds());
        failureReasons.putAll(rewriteResults.failureReasons());
        for (PreparedClaim corrected : claimsToRewrite.values()) {
            ClaimVerifier.Assessment assessment = rewriteResults.assessments().get(corrected.claim().id());
            if (assessment == null) {
                finalized.put(corrected.claim().id(), pendingAfterFailure(corrected));
                continue;
            }
            if (assessment.verdict() == ClaimVerifier.Verdict.SUPPORTED) {
                Optional<PreparedClaim> withEvidence = applySupportingQuote(corrected, assessment);
                if (withEvidence.isPresent()) {
                    finalized.put(corrected.claim().id(), supported(withEvidence.get(), assessment, true));
                    continue;
                }
            }
            finalized.put(corrected.claim().id(), removed(
                    corrected,
                    verificationStatus(assessment.verdict()),
                    assessment.rationale()));
        }
        for (AtomicClaim limited : limitedClaims) {
            finalized.put(limited.id(), pendingDueToLimit(limited));
        }

        List<Brief.Claim> verifiedClaims = claims.stream()
                .map(AtomicClaim::id)
                .map(finalized::get)
                .filter(finalizedClaim -> finalizedClaim != null && finalizedClaim.verifiedClaim() != null)
                .map(FinalizedClaim::verifiedClaim)
                .toList();
        int correctedCount = (int) finalized.values().stream().filter(FinalizedClaim::corrected).count();
        int unsupportedInFinal = (int) verifiedClaims.stream()
                .filter(claim -> claim.verification().status() != Brief.VerificationStatus.SUPPORTED)
                .count();
        int unverifiedCount = failedClaimIds.size() + limitedClaims.size();
        int removedCount = (int) finalized.entrySet().stream()
                .filter(entry -> !failedClaimIds.contains(entry.getKey())
                        && limitedClaims.stream().noneMatch(claim -> claim.id().equals(entry.getKey())))
                .filter(entry -> entry.getValue().verifiedClaim() == null)
                .count();
        String unverifiedReason = unverifiedReason(limitedClaims, failedClaimIds, failureReasons);
        int verificationCalls = initialResults.calls() + rewriteResults.calls();
        var result = new ClaimVerificationResult(
                unverifiedCount == 0
                        ? ClaimVerificationResult.Status.COMPLETE
                        : ClaimVerificationResult.Status.PARTIAL,
                verifiedClaims,
                new ClaimVerificationResult.Statistics(
                        claims.size(),
                        verifiedClaims.size(),
                        correctedCount,
                        removedCount,
                        unsupportedInFinal,
                        unverifiedCount),
                failedClaimIds.size(),
                unverifiedReason);

        persistClaims(runId, claims, finalized);
        if (unverifiedCount == 0) {
            saveCheckpoint(runId, finalStepKey, inputHash, result);
        }
        publish(
                runId,
                result.status() == ClaimVerificationResult.Status.COMPLETE
                        ? "CLAIM_VERIFICATION_COMPLETED"
                        : "CLAIM_VERIFICATION_PARTIAL",
                0,
                "Verified " + result.statistics().supported() + " of " + claims.size()
                        + " claims; removed " + result.statistics().removed()
                        + "; unverified " + result.statistics().unverified() + ".");
        log.info("Verification counts run={} elapsedMs={} calls={} claimsExtracted={} submitted={} "
                        + "supported={} removed={} unverified={} providerFailures={}",
                runId,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - verificationStartedNanos),
                verificationCalls,
                result.statistics().total(),
                selectedClaims.size(),
                result.statistics().supported(),
                result.statistics().removed(),
                result.statistics().unverified(),
                result.verificationFailures());
        return result;
    }

    private Optional<PreparedClaim> prepareClaim(UUID runId, AtomicClaim claim) {
        List<PreparedSource> sources = claim.sources().stream()
                .map(source -> findPreparedSource(runId, source))
                .flatMap(Optional::stream)
                .toList();
        if (sources.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new PreparedClaim(claim, claim.text(), sources));
    }

    private Optional<PreparedSource> findPreparedSource(UUID runId, Brief.Source source) {
        if (source.url() == null || source.evidenceQuote() == null || source.evidenceQuote().isBlank()
                || source.evidenceStart() < 0
                || source.evidenceEnd() - source.evidenceStart() != source.evidenceQuote().length()) {
            return Optional.empty();
        }
        return researchStore.findPagesByRunAndUrl(runId, source.url()).stream()
                .map(page -> EvidenceQuoteLocator.locate(page.pageText(), source)
                        .map(range -> preparedSource(source, page, range.start(), range.end())))
                .flatMap(Optional::stream)
                .min(Comparator.comparingLong(page -> retrievalDistance(page.page(), source)));
    }

    private long retrievalDistance(ResearchStore.PageRecord page, Brief.Source source) {
        if (page.retrievedAt() == null || source.retrievedAt() == null) {
            return Long.MAX_VALUE;
        }
        return Math.abs(Duration.between(page.retrievedAt(), source.retrievedAt()).toMillis());
    }

    private PreparedSource preparedSource(Brief.Source source, ResearchStore.PageRecord page, int start, int end) {
        int passageStart = Math.max(0, start - PASSAGE_CONTEXT_CHARS);
        int passageEnd = Math.min(page.pageText().length(), end + PASSAGE_CONTEXT_CHARS);
        return new PreparedSource(
                source,
                page,
                passageStart,
                passageEnd,
                page.pageText().substring(passageStart, passageEnd));
    }

    private BatchResults verifyBatches(UUID runId, List<PreparedClaim> claims, String phase) {
        Map<String, ClaimVerifier.Assessment> assessments = new LinkedHashMap<>();
        Set<String> failedClaimIds = new LinkedHashSet<>();
        Map<String, String> failureReasons = new LinkedHashMap<>();
        List<List<PreparedClaim>> batches = verificationBatches(claims);
        int calls = 0;
        for (int batchIndex = 0; batchIndex < batches.size(); batchIndex++) {
            int batchNumber = batchIndex + 1;
            List<PreparedClaim> batch = batches.get(batchIndex);
            List<ClaimVerifier.VerificationInput> inputs = batch.stream()
                    .map(this::verificationInput)
                    .toList();
            publish(runId, "CLAIM_VERIFICATION_BATCH_STARTED", batchNumber,
                    phase + " verification batch " + batchNumber + " of "
                            + batches.size() + ".");
            try {
                calls++;
                List<ClaimVerifier.Assessment> batchAssessments = loadOrVerifyBatch(
                        runId, phase, batchNumber, inputs);
                batchAssessments.forEach(assessment -> assessments.put(assessment.claimId(), assessment));
                publish(runId, "CLAIM_VERIFICATION_BATCH_COMPLETED", batchNumber,
                        phase + " verification batch " + batchNumber + " completed.");
            } catch (LlmClient.ProviderException exception) {
                String detail = secretRedactor.redact(exception.getMessage());
                markUnverified(batch, detail, failedClaimIds, failureReasons);
                log.warn("Groq verification failed run={} phase={} batch={} claims={} status={} detail={}",
                        runId, phase, batchNumber, batch.size(), exception.statusCode(), detail);
                publish(runId, "CLAIM_VERIFICATION_BATCH_FAILED", batchNumber,
                        phase + " verification batch " + batchNumber + " failed: " + detail);
                if (exception instanceof RunBudgetLimitException) {
                    for (int remaining = batchIndex + 1; remaining < batches.size(); remaining++) {
                        markUnverified(
                                batches.get(remaining),
                                detail,
                                failedClaimIds,
                                failureReasons);
                    }
                    break;
                }
            }
        }
        return new BatchResults(assessments, List.copyOf(failedClaimIds), failureReasons, calls);
    }

    private List<AtomicClaim> prioritizeClaims(List<AtomicClaim> claims) {
        Map<Brief.SectionKey, List<AtomicClaim>> bySection = new LinkedHashMap<>();
        for (Brief.SectionKey section : Brief.SectionKey.values()) {
            bySection.put(section, new ArrayList<>());
        }
        claims.forEach(claim -> bySection.get(claim.section()).add(claim));

        List<AtomicClaim> selected = new ArrayList<>();
        while (selected.size() < MAX_CLAIMS_PER_RUN) {
            boolean added = false;
            Set<String> sourcesThisPass = new HashSet<>();
            for (Brief.SectionKey section : Brief.SectionKey.values()) {
                List<AtomicClaim> candidates = bySection.get(section);
                int index = 0;
                while (index < candidates.size()
                        && sourcesThisPass.contains(primarySource(candidates.get(index)))) {
                    index++;
                }
                if (index == candidates.size()) {
                    continue;
                }
                AtomicClaim claim = candidates.remove(index);
                selected.add(claim);
                sourcesThisPass.add(primarySource(claim));
                added = true;
                if (selected.size() == MAX_CLAIMS_PER_RUN) {
                    break;
                }
            }
            if (!added) {
                break;
            }
        }
        return List.copyOf(selected);
    }

    private String primarySource(AtomicClaim claim) {
        return claim.sources().isEmpty() ? "" : claim.sources().getFirst().url();
    }

    private List<List<PreparedClaim>> verificationBatches(List<PreparedClaim> claims) {
        List<List<PreparedClaim>> batches = new ArrayList<>();
        List<PreparedClaim> batch = new ArrayList<>();
        int estimatedChars = FIXED_PROMPT_ESTIMATE_CHARS;
        for (PreparedClaim claim : claims) {
            int claimChars = estimateClaimChars(claim);
            if (!batch.isEmpty()
                    && (batch.size() >= MAX_CLAIMS_PER_BATCH
                    || estimatedChars + claimChars > MAX_BATCH_PROMPT_CHARS)) {
                batches.add(List.copyOf(batch));
                batch.clear();
                estimatedChars = FIXED_PROMPT_ESTIMATE_CHARS;
            }
            batch.add(claim);
            estimatedChars += claimChars;
        }
        if (!batch.isEmpty()) {
            batches.add(List.copyOf(batch));
        }
        return List.copyOf(batches);
    }

    private int estimateClaimChars(PreparedClaim claim) {
        return 250 + claim.text().length()
                + claim.preparedSources().stream().mapToInt(source -> source.passageText().length()).sum();
    }

    private void markUnverified(
            List<PreparedClaim> claims,
            String reason,
            Set<String> failedClaimIds,
            Map<String, String> failureReasons
    ) {
        for (PreparedClaim claim : claims) {
            failedClaimIds.add(claim.claim().id());
            failureReasons.putIfAbsent(claim.claim().id(), reason);
        }
    }

    private String unverifiedReason(
            List<AtomicClaim> limitedClaims,
            Set<String> failedClaimIds,
            Map<String, String> failureReasons
    ) {
        List<String> reasons = new ArrayList<>();
        if (!limitedClaims.isEmpty()) {
            reasons.add("Verification cap: " + limitedClaims.size()
                    + " lower-priority or less source-diverse claim(s) were not submitted.");
        }
        if (!failedClaimIds.isEmpty()) {
            String detail = failureReasons.values().stream().findFirst()
                    .map(secretRedactor::redact)
                    .orElse("provider or time limit");
            reasons.add("Verification failed (" + detail + "); affected claims were omitted.");
        }
        return reasons.isEmpty() ? null : String.join(" ", reasons);
    }

    private List<ClaimVerifier.Assessment> loadOrVerifyBatch(
            UUID runId,
            String phase,
            int batchNumber,
            List<ClaimVerifier.VerificationInput> inputs
    ) {
        String batchInputJson = writeJson(new VerificationBatchInput(
                phase,
                inputs,
                toolProperties.groq().model(),
                toolProperties.groq().maxOutputTokens()));
        String inputHash = sha256(batchInputJson);
        String stepType = STEP_TYPE + "_" + phase;
        String stepKey = runId + ":" + stepType + ":" + batchNumber + ":" + inputHash;
        Optional<ResearchStore.StepRecord> checkpoint = researchStore.findStep(runId, stepKey);
        if (checkpoint.isPresent()) {
            List<ClaimVerifier.Assessment> cached = readAssessments(checkpoint.get().outputJson());
            validateAssessmentIds(inputs, cached);
            return cached;
        }

        List<ClaimVerifier.Assessment> assessments = claimVerifier.verifyBatch(runId, inputs);
        validateAssessmentIds(inputs, assessments);
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(),
                runId,
                stepKey,
                stepType,
                inputHash,
                writeJson(assessments),
                "COMPLETED",
                now,
                now));
        return assessments;
    }

    private void validateAssessmentIds(
            List<ClaimVerifier.VerificationInput> inputs,
            List<ClaimVerifier.Assessment> assessments
    ) {
        if (assessments == null || assessments.size() != inputs.size()) {
            throw new LlmClient.ProviderException("Verifier returned an incomplete assessment batch", false);
        }
        List<String> expected = inputs.stream().map(ClaimVerifier.VerificationInput::claimId).sorted().toList();
        List<String> actual = assessments.stream()
                .map(ClaimVerifier.Assessment::claimId)
                .sorted()
                .toList();
        if (!expected.equals(actual)) {
            throw new LlmClient.ProviderException("Verifier returned mismatched claim IDs", false);
        }
    }

    private ClaimVerifier.VerificationInput verificationInput(PreparedClaim prepared) {
        return new ClaimVerifier.VerificationInput(
                prepared.claim().id(),
                prepared.text(),
                prepared.preparedSources().stream()
                        .map(source -> new ClaimVerifier.SourcePassage(source.source().url(), source.passageText()))
                        .toList());
    }

    private Optional<PreparedClaim> correctedClaim(
            PreparedClaim original,
            ClaimVerifier.Assessment assessment
    ) {
        if (assessment.correctedClaim() == null || assessment.correctedClaim().isBlank()) {
            return Optional.empty();
        }
        return applySupportingQuote(original, assessment)
                .map(prepared -> new PreparedClaim(
                        prepared.claim(),
                        assessment.correctedClaim().trim(),
                        prepared.preparedSources()));
    }

    private Optional<PreparedClaim> applySupportingQuote(
            PreparedClaim prepared,
            ClaimVerifier.Assessment assessment
    ) {
        if (assessment.supportingQuote() == null || assessment.supportingQuote().isBlank()
                || assessment.supportingSourceUrl() == null) {
            return Optional.empty();
        }
        int matchingIndex = -1;
        int quoteOffset = -1;
        for (int i = 0; i < prepared.preparedSources().size(); i++) {
            PreparedSource source = prepared.preparedSources().get(i);
            if (source.source().url().equals(assessment.supportingSourceUrl())) {
                int localOffset = source.passageText().indexOf(assessment.supportingQuote());
                if (localOffset >= 0) {
                    matchingIndex = i;
                    quoteOffset = source.passageStart() + localOffset;
                    break;
                }
            }
        }
        if (matchingIndex < 0) {
            return Optional.empty();
        }

        List<PreparedSource> updatedSources = new ArrayList<>(prepared.preparedSources());
        PreparedSource selected = updatedSources.get(matchingIndex);
        Brief.Source oldSource = selected.source();
        Brief.Source sourceWithQuote = new Brief.Source(
                oldSource.url(),
                oldSource.title(),
                oldSource.publisher(),
                oldSource.publishedDate(),
                oldSource.retrievedAt(),
                assessment.supportingQuote(),
                quoteOffset,
                quoteOffset + assessment.supportingQuote().length());
        updatedSources.set(
                matchingIndex,
                preparedSource(
                        sourceWithQuote,
                        selected.page(),
                        quoteOffset,
                        quoteOffset + assessment.supportingQuote().length()));
        return Optional.of(new PreparedClaim(prepared.claim(), prepared.text(), List.copyOf(updatedSources)));
    }

    private FinalizedClaim supported(
            PreparedClaim prepared,
            ClaimVerifier.Assessment assessment,
            boolean corrected
    ) {
        Brief.Claim verifiedClaim = toBriefClaim(
                prepared.claim(),
                prepared.text(),
                prepared.preparedSources().stream().map(PreparedSource::source).toList(),
                Brief.VerificationStatus.SUPPORTED,
                Brief.VerificationMethod.LLM,
                assessment.rationale());
        return new FinalizedClaim(
                verifiedClaim,
                verifiedClaim,
                corrected);
    }

    private FinalizedClaim removed(
            PreparedClaim prepared,
            Brief.VerificationStatus status,
            String note
    ) {
        return new FinalizedClaim(
                toBriefClaim(
                        prepared.claim(),
                        prepared.text(),
                        prepared.preparedSources().stream().map(PreparedSource::source).toList(),
                        status,
                        Brief.VerificationMethod.LLM,
                        note),
                null,
                false);
    }

    private FinalizedClaim pendingAfterFailure(PreparedClaim prepared) {
        return new FinalizedClaim(
                toBriefClaim(
                        prepared.claim(),
                        prepared.text(),
                        prepared.preparedSources().stream().map(PreparedSource::source).toList(),
                        Brief.VerificationStatus.PENDING,
                        Brief.VerificationMethod.LLM,
                        "Verification failed; claim omitted from the verified output."),
                null,
                false);
    }

    private FinalizedClaim pendingDueToLimit(AtomicClaim claim) {
                return new FinalizedClaim(
                        toBriefClaim(
                                claim,
                                claim.text(),
                                claim.sources(),
                                Brief.VerificationStatus.PENDING,
                                Brief.VerificationMethod.NONE,
                                "Verification limit reached; claim omitted from the verified output."),
                        null,
                        false);
    }

    private Brief.Claim toBriefClaim(
            AtomicClaim claim,
            String text,
            List<Brief.Source> sources,
            Brief.VerificationStatus status,
            Brief.VerificationMethod method,
            String note
    ) {
        return new Brief.Claim(
                claim.id(),
                text,
                sources,
                new Brief.Verification(status, method, note),
                null);
    }

    private Brief.VerificationStatus verificationStatus(ClaimVerifier.Verdict verdict) {
        return switch (verdict) {
            case SUPPORTED -> Brief.VerificationStatus.SUPPORTED;
            case PARTIALLY_SUPPORTED -> Brief.VerificationStatus.PARTIALLY_SUPPORTED;
            case NOT_SUPPORTED -> Brief.VerificationStatus.NOT_SUPPORTED;
            case CONTRADICTED -> Brief.VerificationStatus.CONTRADICTED;
        };
    }

    private void persistClaims(
            UUID runId,
            List<AtomicClaim> claims,
            Map<String, FinalizedClaim> finalized
    ) {
        for (AtomicClaim claim : claims) {
            FinalizedClaim claimResult = finalized.get(claim.id());
            if (claimResult == null) {
                throw new IllegalStateException("claim verification did not produce an outcome for " + claim.id());
            }
            Brief.Claim persisted = claimResult.persistedClaim();
            researchStore.saveClaim(new ResearchStore.ClaimRecord(
                    UUID.fromString(claim.id()),
                    runId,
                    writeJson(claim.section()),
                    writeJson(persisted),
                    clock.instant()));
        }
    }

    private AtomicClaim findClaim(List<AtomicClaim> claims, String claimId) {
        return claims.stream()
                .filter(claim -> claim.id().equals(claimId))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("claim disappeared during verification"));
    }

    private List<ClaimVerifier.Assessment> readAssessments(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the claim verification checkpoint", exception);
        }
    }

    private ClaimVerificationResult readResult(String json) {
        try {
            return objectMapper.readValue(json, ClaimVerificationResult.class);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the claim verification result checkpoint", exception);
        }
    }

    private void saveCheckpoint(
            UUID runId,
            String stepKey,
            String inputHash,
            ClaimVerificationResult result
    ) {
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(),
                runId,
                stepKey,
                STEP_TYPE + "_FINAL",
                inputHash,
                writeJson(result),
                "COMPLETED",
                now,
                now));
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize claim verification data", exception);
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void publish(UUID runId, String eventType, int round, String message) {
        progressPublisher.publish(new ResearchProgressEvent(
                runId, eventType, round, null, message, clock.instant()));
    }

    private record PreparedSource(
            Brief.Source source,
            ResearchStore.PageRecord page,
            int passageStart,
            int passageEnd,
            String passageText
    ) {
    }

    private record PreparedClaim(AtomicClaim claim, String text, List<PreparedSource> preparedSources) {
        private PreparedClaim {
            preparedSources = List.copyOf(preparedSources);
        }

        private List<Brief.Source> sourceMetadata() {
            return preparedSources.stream().map(PreparedSource::source).toList();
        }
    }

    private record FinalizedClaim(Brief.Claim persistedClaim, Brief.Claim verifiedClaim, boolean corrected) {
    }

    private record BatchResults(
            Map<String, ClaimVerifier.Assessment> assessments,
            List<String> failedClaimIds,
            Map<String, String> failureReasons,
            int calls
    ) {
    }

    private record VerificationSnapshot(
            List<String> claimIds,
            List<ClaimVerifier.VerificationInput> preparedClaims,
            Map<String, String> rejectedInputs,
            String model,
            int maxOutputTokens
    ) {
    }

    private record VerificationBatchInput(
            String phase,
            List<ClaimVerifier.VerificationInput> inputs,
            String model,
            int maxOutputTokens
    ) {
    }
}
