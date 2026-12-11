package com.emi.research_agent.extract;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.plan.ResearchPlan;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

// The ClaimExtractionService class is responsible for orchestrating the extraction of atomic claims from research notes and their supporting evidence. It interacts with the ClaimExtractor to perform the extraction, manages checkpoints to avoid redundant processing, validates the extracted claims against the original notes and stored pages, and persists the results in the ResearchStore. The service ensures that only relevant and verifiable claims are retained, while also handling errors and maintaining a record of the extraction process.
@Service
@Slf4j
@RequiredArgsConstructor
public class ClaimExtractionService {
    private static final String STEP_TYPE = "ATOMIC_CLAIM_EXTRACTION_V2";
    private static final int MAX_NOTES_PER_CALL = 6;
    private static final int MAX_NOTES_PER_RUN = 40;

    private final ClaimExtractor claimExtractor;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final ToolClientProperties toolProperties;
    private final SecretRedactor secretRedactor;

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

        Map<String, ResearchPlan.Question> questionById = new HashMap<>();
        research.questions().forEach(question -> questionById.put(question.id(), question));
        var claims = new ArrayList<AtomicClaim>();
        var acceptedKeys = new HashSet<String>();
        var eligibleNotes = new ArrayList<NoteContext>();
        int notesProcessed = 0;
        int notesRejected = 0;
        int claimsRejected = 0;
        int modelFailures = 0;

        for (ResearchLoopResult.ResearchNote note : research.notes()) {
            ResearchPlan.Question question = questionById.get(note.questionId());
            if (question == null) {
                notesRejected++;
                continue;
            }
            Optional<ResearchStore.PageRecord> storedPage = findMatchingStoredPage(runId, note);
            if (storedPage.isEmpty()) {
                notesRejected++;
                continue;
            }
            eligibleNotes.add(new NoteContext(question, note, storedPage.get()));
        }

        List<NoteContext> selectedNotes = selectNotes(eligibleNotes);
        int skippedByLimit = eligibleNotes.size() - selectedNotes.size();
        int nextNoteId = 1;
        extractionBatches:
        for (ResearchPlan.Priority priority : ResearchPlan.Priority.values()) {
            for (Brief.SectionKey section : Brief.SectionKey.values()) {
                List<NoteContext> sectionNotes = selectedNotes.stream()
                        .filter(context -> context.question().priority() == priority)
                        .filter(context -> context.question().section() == section)
                        .toList();
                for (int offset = 0; offset < sectionNotes.size(); offset += MAX_NOTES_PER_CALL) {
                    List<NoteContext> batch = sectionNotes.subList(
                            offset, Math.min(offset + MAX_NOTES_PER_CALL, sectionNotes.size()));
                    Map<String, NoteContext> contextByNoteId = new HashMap<>();
                    List<ClaimExtractor.NoteInput> inputs = new ArrayList<>();
                    for (NoteContext context : batch) {
                        String noteId = "note-" + nextNoteId++;
                        contextByNoteId.put(noteId, context);
                        inputs.add(new ClaimExtractor.NoteInput(
                                noteId,
                                context.note().sourceUrl(),
                                context.note().text(),
                                context.note().evidenceQuote()));
                    }

                    ClaimExtractor.BatchExtraction extraction;
                    try {
                        extraction = claimExtractor.extractBatch(runId, inputs);
                    } catch (LlmClient.ProviderException exception) {
                        modelFailures++;
                        log.warn("Gemini extraction batch failed run={} priority={} section={} notes={} status={} "
                                        + "detail={}",
                                runId,
                                priority,
                                section,
                                batch.size(),
                                exception.statusCode(),
                                secretRedactor.redact(exception.getMessage()));
                        if (exception instanceof RunBudgetLimitException) {
                            break extractionBatches;
                        }
                        if (exception.dailyQuotaExhausted()) {
                            break extractionBatches;
                        }
                        continue;
                    }
                    notesProcessed += batch.size();

                    for (ClaimExtractor.DraftClaim draft : extraction.claims()) {
                        NoteContext context = contextByNoteId.get(draft.noteId());
                        if (context == null) {
                            claimsRejected++;
                            continue;
                        }
                        Brief.SectionKey claimSection = context.question().section();
                        ClaimExtractor.DraftClaim noteClaim =
                                new ClaimExtractor.DraftClaim(draft.text(), draft.evidenceQuote());
                        Optional<Brief.Source> source = sourceForDraft(context.note(), context.page(), noteClaim);
                        if (source.isEmpty()) {
                            claimsRejected++;
                            continue;
                        }
                        String deduplicationKey = claimSection + "\n"
                                + normalize(draft.text()) + "\n"
                                + source.get().url() + "\n"
                                + source.get().evidenceQuote();
                        if (!acceptedKeys.add(deduplicationKey)) {
                            continue;
                        }

                        String id = deterministicClaimId(runId, claimSection, draft.text(), source.get());
                        claims.add(new AtomicClaim(id, claimSection, draft.text().trim(), List.of(source.get())));
                    }
                }
            }
        }

        var status = notesRejected == 0 && claimsRejected == 0 && modelFailures == 0 && skippedByLimit == 0
                ? ClaimExtractionResult.Status.COMPLETE
                : ClaimExtractionResult.Status.PARTIAL;
        var result = new ClaimExtractionResult(
                status, claims, notesProcessed, notesRejected, claimsRejected, modelFailures, skippedByLimit);
        persistClaims(runId, result.claims());
        Instant now = clock.instant();
        if (result.modelFailures() == 0) {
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
        }
        log.info("Atomic extraction counts run={} notes={} selected={} processed={} rejected={} skippedByLimit={} "
                        + "claimsExtracted={} quoteGuardDropped={} failedCalls={}",
                runId,
                research.notes().size(),
                selectedNotes.size(),
                result.notesProcessed(),
                result.notesRejected(),
                result.notesSkippedByLimit(),
                result.claims().size(),
                result.claimsRejected(),
                result.modelFailures());
        return result;
    }

    private List<NoteContext> selectNotes(List<NoteContext> notes) {
        Map<ResearchPlan.Priority, Map<Brief.SectionKey, List<NoteContext>>> grouped = new EnumMap<>(
                ResearchPlan.Priority.class);
        for (ResearchPlan.Priority priority : ResearchPlan.Priority.values()) {
            grouped.put(priority, new EnumMap<>(Brief.SectionKey.class));
        }
        for (NoteContext note : notes) {
            grouped.get(note.question().priority())
                    .computeIfAbsent(note.question().section(), ignored -> new ArrayList<>())
                    .add(note);
        }

        List<NoteContext> selected = new ArrayList<>();
        for (ResearchPlan.Priority priority : ResearchPlan.Priority.values()) {
            Map<Brief.SectionKey, List<NoteContext>> bySection = grouped.get(priority);
            while (selected.size() < MAX_NOTES_PER_RUN) {
                boolean added = false;
                Set<String> sourcesThisPass = new HashSet<>();
                for (Brief.SectionKey section : Brief.SectionKey.values()) {
                    List<NoteContext> candidates = bySection.get(section);
                    if (candidates == null || candidates.isEmpty()) {
                        continue;
                    }
                    int index = 0;
                    while (index < candidates.size()
                            && sourcesThisPass.contains(candidates.get(index).note().sourceUrl())) {
                        index++;
                    }
                    if (index == candidates.size()) {
                        continue;
                    }
                    NoteContext chosen = candidates.remove(index);
                    selected.add(chosen);
                    sourcesThisPass.add(chosen.note().sourceUrl());
                    added = true;
                    if (selected.size() == MAX_NOTES_PER_RUN) {
                        break;
                    }
                }
                if (!added) {
                    break;
                }
            }
            if (selected.size() == MAX_NOTES_PER_RUN) {
                break;
            }
        }
        return List.copyOf(selected);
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

    private record NoteContext(
            ResearchPlan.Question question,
            ResearchLoopResult.ResearchNote note,
            ResearchStore.PageRecord page
    ) {
    }
}
