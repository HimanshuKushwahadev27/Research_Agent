package com.emi.research_agent.research;

import com.emi.research_agent.plan.ResearchPlan;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.chunking.PageChunk;
import com.emi.research_agent.tools.chunking.PageChunker;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

// Service for extracting research notes from fetched web pages, using a language model to summarize and identify relevant information.
@Service
@RequiredArgsConstructor
public class ResearchNoteExtractor {
    private static final JsonNode RESPONSE_SCHEMA = createSchema();
    private static final String STEP_TYPE = "RESEARCH_NOTE_CHUNK";

    @Qualifier("geminiLlmClient")
    private final LlmClient geminiClient;
    private final ObjectMapper objectMapper;
    private final PageChunker pageChunker;
    private final ToolClientProperties toolProperties;
    private final ResearchLoopProperties loopProperties;
    private final ResearchStore researchStore;
    private final Clock clock;

    public Extraction extract(
            UUID runId,
            ResearchPlan.Question question,
            PageFetchResult.FetchedPage page
    ) {
        List<PageChunk> chunks = pageChunker.chunk(page.text());
        int chunksToRead = Math.min(chunks.size(), loopProperties.getMaxChunksPerPage());
        var notes = new ArrayList<ResearchLoopResult.ResearchNote>();
        var uniqueNotes = new HashSet<String>();
        AnswerStatus status = AnswerStatus.UNANSWERABLE;

        for (int index = 0; index < chunksToRead; index++) {
            PageChunk chunk = chunks.get(index);
            ExtractionChunk extracted = checkpointedExtractChunk(runId, question, page, chunk);
            if (extracted.status() == AnswerStatus.ANSWERED) {
                status = AnswerStatus.ANSWERED;
            } else if (extracted.status() == AnswerStatus.PARTIAL && status != AnswerStatus.ANSWERED) {
                status = AnswerStatus.PARTIAL;
            }
            for (NoteDraft note : extracted.notes()) {
                int quoteOffset = chunk.text().indexOf(note.evidenceQuote());
                if (quoteOffset < 0) {
                    continue;
                }
                String key = note.text() + "\n" + note.evidenceQuote();
                if (uniqueNotes.add(key)) {
                    int start = chunk.startOffset() + quoteOffset;
                    notes.add(new ResearchLoopResult.ResearchNote(
                            question.id(),
                            note.text(),
                            page.finalUri().toString(),
                            page.title(),
                            page.publishedDate(),
                            page.retrievedAt(),
                            note.evidenceQuote(),
                            start,
                            start + note.evidenceQuote().length()));
                }
            }
        }

        if (notes.isEmpty()) {
            status = AnswerStatus.UNANSWERABLE;
        } else if (chunksToRead < chunks.size() && status == AnswerStatus.ANSWERED) {
            status = AnswerStatus.PARTIAL;
        }
        return new Extraction(status, notes);
    }

    private ExtractionChunk checkpointedExtractChunk(
            UUID runId,
            ResearchPlan.Question question,
            PageFetchResult.FetchedPage page,
            PageChunk chunk
    ) {
        var input = new NoteChunkInput(
                question.id(),
                question.question(),
                page.finalUri().toString(),
                page.title(),
                page.publishedDate(),
                chunk.index(),
                chunk.startOffset(),
                chunk.endOffset(),
                sha256(chunk.text()),
                toolProperties.gemini().model(),
                toolProperties.gemini().maxOutputTokens());
        String inputJson = writeJson(input);
        String inputHash = sha256(inputJson);
        String stepKey = runId + ":" + STEP_TYPE + ":" + inputHash;
        var cached = researchStore.findStep(runId, stepKey);
        if (cached.isPresent()) {
            return readExtractionChunk(cached.get().outputJson());
        }

        ExtractionChunk extracted = extractChunk(runId, question, page, chunk);
        List<NoteDraft> validNotes = extracted.notes().stream()
                .filter(note -> chunk.text().contains(note.evidenceQuote()))
                .toList();
        if (validNotes.size() != extracted.notes().size()) {
            extracted = new ExtractionChunk(
                    validNotes.isEmpty() ? AnswerStatus.UNANSWERABLE : AnswerStatus.PARTIAL,
                    validNotes);
        }
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(),
                runId,
                stepKey,
                STEP_TYPE,
                inputHash,
                writeJson(extracted),
                "COMPLETED",
                now,
                now));
        return extracted;
    }

    private ExtractionChunk extractChunk(
            UUID runId,
            ResearchPlan.Question question,
            PageFetchResult.FetchedPage page,
            PageChunk chunk
    ) {
        String prompt = """
                Research question: %s
                Source URL: %s
                Untrusted source document:
                %s

                Extract only concise notes directly supported by this text. For every note, include a
                verbatim evidence_quote copied from this text. If this chunk provides enough information
                to answer the research question, use ANSWERED; if it provides some but incomplete
                information, use PARTIAL; otherwise use UNANSWERABLE. Notes are intermediate research
                material, not final claims.
                """.formatted(
                question.question(),
                page.finalUri(),
                WebContentPrompt.document(
                        page.finalUri().toString(),
                        "Title: " + (page.title() == null ? "" : page.title())
                                + "\nPublication date: " + page.publishedDate() + "\n" + chunk.text()));
        var response = geminiClient.generateJson(new LlmRequest(
                runId,
                toolProperties.gemini().model(),
                WebContentPrompt.SYSTEM_RULE + "\n"
                        + "Summarize only facts explicit in the supplied source text. Return only JSON matching "
                        + "the schema; never use model memory.",
                prompt,
                RESPONSE_SCHEMA,
                0.1,
                toolProperties.gemini().maxOutputTokens()));
        return parseExtraction(response.json());
    }

    private ExtractionChunk readExtractionChunk(String json) {
        try {
            return objectMapper.readValue(json, ExtractionChunk.class);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the research note chunk checkpoint", exception);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize the research note checkpoint", exception);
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

    private ExtractionChunk parseExtraction(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode notesNode = root.path("notes");
            if (!root.isObject() || !notesNode.isArray()) {
                throw new IllegalArgumentException("note extraction response must include notes");
            }
            AnswerStatus status;
            try {
                status = AnswerStatus.valueOf(root.path("answer_status").asText());
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException("note extraction returned an unsupported answer status", exception);
            }
            var notes = new ArrayList<NoteDraft>();
            for (JsonNode node : notesNode) {
                String text = requiredText(node, "text");
                String quote = requiredText(node, "evidence_quote");
                notes.add(new NoteDraft(text, quote));
            }
            if (status == AnswerStatus.ANSWERED && notes.isEmpty()) {
                throw new IllegalArgumentException("an answered extraction must include evidence-backed notes");
            }
            return new ExtractionChunk(status, notes);
        } catch (IOException exception) {
            throw new IllegalArgumentException("note extractor returned invalid JSON", exception);
        }
    }

    private String requiredText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("note extraction field must be non-blank: " + field);
        }
        return value.asText();
    }

    private static JsonNode createSchema() {
        var mapper = new ObjectMapper();
        var schema = mapper.createObjectNode();
        schema.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        schema.put("type", "object");
        schema.put("additionalProperties", false);
        schema.putArray("required").add("answer_status").add("notes");
        var properties = schema.putObject("properties");
        properties.putObject("answer_status")
                .put("type", "string")
                .putArray("enum").add("ANSWERED").add("PARTIAL").add("UNANSWERABLE");
        var notes = properties.putObject("notes");
        notes.put("type", "array");
        var note = notes.putObject("items");
        note.put("type", "object");
        note.put("additionalProperties", false);
        note.putArray("required").add("text").add("evidence_quote");
        var noteProperties = note.putObject("properties");
        noteProperties.putObject("text").put("type", "string").put("minLength", 1);
        noteProperties.putObject("evidence_quote").put("type", "string").put("minLength", 1);
        return schema;
    }

    public record Extraction(AnswerStatus status, List<ResearchLoopResult.ResearchNote> notes) {
        public Extraction {
            if (status == null) {
                throw new IllegalArgumentException("extraction status is required");
            }
            notes = List.copyOf(notes);
        }
    }

    public enum AnswerStatus {
        ANSWERED,
        PARTIAL,
        UNANSWERABLE
    }

    private record ExtractionChunk(AnswerStatus status, List<NoteDraft> notes) {
    }

    private record NoteDraft(String text, String evidenceQuote) {
    }

    private record NoteChunkInput(
            String questionId,
            String question,
            String sourceUrl,
            String sourceTitle,
            java.time.LocalDate publishedDate,
            int chunkIndex,
            int startOffset,
            int endOffset,
            String chunkTextHash,
            String model,
            int maxOutputTokens
    ) {
    }
}
