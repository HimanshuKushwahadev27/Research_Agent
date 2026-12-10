package com.emi.research_agent.extract;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// The ClaimExtractionService class is responsible for orchestrating the extraction of atomic claims from research notes and their supporting evidence. It interacts with the ClaimExtractor to perform the extraction, manages checkpoints to avoid redundant processing, validates the extracted claims against the original notes and stored pages, and persists the results in the ResearchStore. The service ensures that only relevant and verifiable claims are retained, while also handling errors and maintaining a record of the extraction process.
@Service
@RequiredArgsConstructor
public class ClaimExtractionService {
    private static final String STEP_TYPE = "ATOMIC_CLAIM_EXTRACTION";

    private final ClaimExtractor claimExtractor;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ToolClientProperties toolProperties;

    public ClaimExtractionResult extract(UUID runId, ResearchLoopResult research) {
        var input = new ExtractionInput(
                research,
                toolProperties.gemini().model(),
                toolProperties.gemini().maxOutputTokens());
        String inputJson = writeJson(input);
        String inputHash = sha256(inputJson);
        String stepKey = runId + ":" + STEP_TYPE + ":" + inputHash;
        var checkpoint = researchStore.findStep(runId, stepKey);
        if (checkpoint.isPresent()) {
            return readResult(checkpoint.get().outputJson());
        }

        Map<String, Brief.SectionKey> sectionByQuestionId = new HashMap<>();
        research.questions().forEach(question ->
                sectionByQuestionId.put(question.id(), question.section()));

        var claims = new ArrayList<AtomicClaim>();
        var acceptedKeys = new HashSet<String>();
        int notesProcessed = 0;
        int notesRejected = 0;
        int claimsRejected = 0;
        int modelFailures = 0;

        for (ResearchLoopResult.ResearchNote note : research.notes()) {
            Brief.SectionKey section = sectionByQuestionId.get(note.questionId());
            if (section == null) {
                notesRejected++;
                continue;
            }
            Optional<ResearchStore.PageRecord> storedPage = findMatchingStoredPage(runId, note);
            if (storedPage.isEmpty()) {
                notesRejected++;
                continue;
            }

            ClaimExtractor.Extraction extraction;
            try {
                extraction = claimExtractor.extract(
                        runId, note.sourceUrl(), note.text(), note.evidenceQuote());
            } catch (LlmClient.ProviderException exception) {
                modelFailures++;
                continue;
            }
            notesProcessed++;

            for (ClaimExtractor.DraftClaim draft : extraction.claims()) {
                Optional<Brief.Source> source = sourceForDraft(note, storedPage.get(), draft);
                if (source.isEmpty()) {
                    claimsRejected++;
                    continue;
                }
                String deduplicationKey = section + "\n"
                        + normalize(draft.text()) + "\n"
                        + source.get().url() + "\n"
                        + source.get().evidenceQuote();
                if (!acceptedKeys.add(deduplicationKey)) {
                    continue;
                }

                String id = deterministicClaimId(runId, section, draft.text(), source.get());
                claims.add(new AtomicClaim(id, section, draft.text().trim(), List.of(source.get())));
            }
        }

        var status = notesRejected == 0 && claimsRejected == 0 && modelFailures == 0
                ? ClaimExtractionResult.Status.COMPLETE
                : ClaimExtractionResult.Status.PARTIAL;
        var result = new ClaimExtractionResult(
                status, claims, notesProcessed, notesRejected, claimsRejected, modelFailures);
        persistClaims(runId, result.claims());
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(),
                runId,
                stepKey,
                STEP_TYPE,
                inputHash,
                writeJson(result),
                "COMPLETED",
                now,
                now));
        return result;
    }

    private Optional<ResearchStore.PageRecord> findMatchingStoredPage(
            UUID runId,
            ResearchLoopResult.ResearchNote note
    ) {
        if (note.evidenceStart() < 0 || note.evidenceEnd() > Integer.MAX_VALUE
                || note.evidenceEnd() - note.evidenceStart() != note.evidenceQuote().length()) {
            return Optional.empty();
        }
        return researchStore.findPagesByRunAndUrl(runId, note.sourceUrl()).stream()
                .filter(page -> note.evidenceEnd() <= page.pageText().length())
                .filter(page -> page.pageText()
                        .substring(note.evidenceStart(), note.evidenceEnd())
                        .equals(note.evidenceQuote()))
                .min(Comparator.comparingLong(page ->
                        Math.abs(Duration.between(page.retrievedAt(), note.retrievedAt()).toMillis())));
    }

    private Optional<Brief.Source> sourceForDraft(
            ResearchLoopResult.ResearchNote note,
            ResearchStore.PageRecord page,
            ClaimExtractor.DraftClaim draft
    ) {
        if (!note.evidenceQuote().contains(draft.evidenceQuote())) {
            return Optional.empty();
        }
        int relativeStart = note.evidenceQuote().indexOf(draft.evidenceQuote());
        if (relativeStart < 0) {
            return Optional.empty();
        }
        int start = note.evidenceStart() + relativeStart;
        int end = start + draft.evidenceQuote().length();
        if (end > page.pageText().length()
                || !page.pageText().substring(start, end).equals(draft.evidenceQuote())) {
            return Optional.empty();
        }

        String publisher = URI.create(page.url()).getHost();
        if (publisher == null || publisher.isBlank()) {
            publisher = "Not found in available sources";
        }
        return Optional.of(new Brief.Source(
                page.url(),
                page.title(),
                publisher,
                page.publishedDate(),
                page.retrievedAt(),
                draft.evidenceQuote(),
                start,
                end));
    }

    private void persistClaims(UUID runId, List<AtomicClaim> claims) {
        for (AtomicClaim claim : claims) {
            Brief.Claim briefClaim = claim.toBriefClaim();
            researchStore.saveClaim(new ResearchStore.ClaimRecord(
                    UUID.fromString(claim.id()),
                    runId,
                    sectionJson(claim.section()),
                    writeJson(briefClaim),
                    clock.instant()));
        }
    }

    private String sectionJson(Brief.SectionKey section) {
        try {
            return objectMapper.writeValueAsString(section);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize claim section", exception);
        }
    }

    private String deterministicClaimId(
            UUID runId,
            Brief.SectionKey section,
            String text,
            Brief.Source source
    ) {
        String material = runId + "\n" + section + "\n" + normalize(text) + "\n"
                + source.url() + "\n" + source.evidenceQuote();
        try {
            return UUID.nameUUIDFromBytes(material.getBytes(StandardCharsets.UTF_8)).toString();
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Could not create deterministic claim ID", exception);
        }
    }

    private String normalize(String text) {
        return text.trim().replaceAll("\\s+", " ");
    }

    private ClaimExtractionResult readResult(String json) {
        try {
            return objectMapper.readValue(json, ClaimExtractionResult.class);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the claim extraction checkpoint", exception);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize claim extraction data", exception);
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

    private record ExtractionInput(ResearchLoopResult research, String model, int maxOutputTokens) {
    }
}
