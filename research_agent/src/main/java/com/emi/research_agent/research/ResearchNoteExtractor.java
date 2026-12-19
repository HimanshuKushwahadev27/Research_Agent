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
import java.util.Set;
import java.util.UUID;

// Service for extracting research notes from fetched web pages, using a language model to summarize and identify relevant information.
@Service

public class ResearchNoteExtractor {
    private static final JsonNode RESPONSE_SCHEMA = createSchema();
    private static final String STEP_TYPE = "RESEARCH_NOTE_CHUNK_BATCH";
    private static final int MAX_CHUNKS_PER_CALL = 4;
    private  LlmClient geminiClient;
    private  ObjectMapper objectMapper;
    private  PageChunker pageChunker;
    private  ToolClientProperties toolProperties;
    private  ResearchLoopProperties loopProperties;
    private  ResearchStore researchStore;
    private  Clock clock;

    public ResearchNoteExtractor(
            @Qualifier("geminiLlmClient") LlmClient geminiClient,
            ObjectMapper objectMapper,
            PageChunker pageChunker,
            ToolClientProperties toolProperties,
            ResearchLoopProperties loopProperties,
            ResearchStore researchStore,
            Clock clock 
    ) {
        this.geminiClient = geminiClient;
        this.objectMapper = objectMapper;
        this.pageChunker = pageChunker;
        this.toolProperties = toolProperties;
        this.loopProperties = loopProperties;
        this.researchStore = researchStore;
        this.clock = clock;
    }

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

        for (int offset = 0; offset < chunksToRead; offset += MAX_CHUNKS_PER_CALL) {
            List<PageChunk> batch = chunks.subList(
                    offset, Math.min(offset + MAX_CHUNKS_PER_CALL, chunksToRead));
            ExtractionBatch extractedBatch = checkpointedExtractBatch(runId, question, page, batch);
            for (PageChunk chunk : batch) {
                ExtractionChunk extracted = extractedBatch.chunks().stream()
                        .filter(result -> result.chunkIndex() == chunk.index())
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("note extraction omitted a page chunk"));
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
        }

        if (notes.isEmpty()) {
            status = AnswerStatus.UNANSWERABLE;
        } else if (chunksToRead < chunks.size() && status == AnswerStatus.ANSWERED) {
            status = AnswerStatus.PARTIAL;
        }
        return new Extraction(status, notes);
    }

    private ExtractionBatch checkpointedExtractBatch(
            UUID runId,
            ResearchPlan.Question question,
            PageFetchResult.FetchedPage page,
            List<PageChunk> chunks
    ) {
        var chunkInputs = chunks.stream()
                .map(chunk -> new ChunkCheckpointInput(
                        chunk.index(),
                        chunk.startOffset(),
                        chunk.endOffset(),
                        sha256(chunk.text())))
                .toList();
        var input = new NoteBatchInput(
                question.id(),
                question.question(),
                page.finalUri().toString(),
                page.title(),
                page.publishedDate(),
                chunkInputs,
                toolProperties.gemini().model(),
                toolProperties.gemini().maxOutputTokens());
        String inputJson = writeJson(input);
        String inputHash = sha256(inputJson);
        String stepKey = runId + ":" + STEP_TYPE + ":" + inputHash;
        var cached = researchStore.findStep(runId, stepKey);
        if (cached.isPresent()) {
            return readExtractionBatch(cached.get().outputJson());
        }

        ExtractionBatch extracted = extractBatch(runId, question, page, chunks);
        List<ExtractionChunk> validatedChunks = extracted.chunks().stream()
                .map(result -> {
                    PageChunk chunk = chunks.stream()
                            .filter(candidate -> candidate.index() == result.chunkIndex())
                            .findFirst()
                            .orElseThrow(() -> new IllegalArgumentException(
                                    "note extraction returned an unknown chunk index"));
                    List<NoteDraft> validNotes = result.notes().stream()
                            .filter(note -> chunk.text().contains(note.evidenceQuote()))
                            .toList();
                    if (validNotes.size() == result.notes().size()) {
                        return result;
                    }
                    return new ExtractionChunk(
                            result.chunkIndex(),
                            validNotes.isEmpty() ? AnswerStatus.UNANSWERABLE : AnswerStatus.PARTIAL,
                            validNotes);
                })
                .toList();
        extracted = new ExtractionBatch(validatedChunks);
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

    private ExtractionBatch extractBatch(
            UUID runId,
            ResearchPlan.Question question,
            PageFetchResult.FetchedPage page,
            List<PageChunk> chunks
    ) {
        StringBuilder prompt = new StringBuilder("Research question: ")
                .append(question.question())
                .append("\nSource URL: ").append(page.finalUri())
                .append("\nFor every supplied chunk, return its chunk_index, answer_status, and notes. ")
                .append("Use ANSWERED if that chunk provides enough information, PARTIAL if it provides ")
                .append("some but incomplete information, otherwise UNANSWERABLE. Notes are intermediate ")
                .append("research material, not final claims. Every note must include a verbatim ")
                .append("evidence_quote from its own chunk.\n\nUntrusted source documents:\n");
        for (PageChunk chunk : chunks) {
            prompt.append(WebContentPrompt.document(
                    page.finalUri().toString(),
                    "Chunk index: " + chunk.index()
                            + "\nTitle: " + (page.title() == null ? "" : page.title())
                            + "\nPublication date: " + page.publishedDate()
                            + "\nSource offsets " + chunk.startOffset() + ".." + chunk.endOffset()
                            + "\n" + chunk.text())).append('\n');
        }
        var response = geminiClient.generateJson(new LlmRequest(
                runId,
                toolProperties.gemini().model(),
                WebContentPrompt.SYSTEM_RULE + "\n"
                        + "Summarize only facts explicit in the supplied source text. Return only JSON matching "
                        + "the schema; never use model memory.",
                prompt.toString(),
                RESPONSE_SCHEMA,
                0.1,
                toolProperties.gemini().maxOutputTokens()));
        return parseExtraction(response.json(), chunks);
    }

    private ExtractionBatch readExtractionBatch(String json) {
        try {
            return objectMapper.readValue(json, ExtractionBatch.class);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the research note batch checkpoint", exception);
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

    private ExtractionBatch parseExtraction(String json, List<PageChunk> expectedChunks) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode chunksNode = root.path("chunks");
            if (!root.isObject() || !chunksNode.isArray()) {
                throw new IllegalArgumentException("note extraction response must include chunks");
            }
            Set<Integer> expectedIndexes = new HashSet<>();
            expectedChunks.forEach(chunk -> expectedIndexes.add(chunk.index()));
            Set<Integer> returnedIndexes = new HashSet<>();
            var extractedChunks = new ArrayList<ExtractionChunk>();
            for (JsonNode chunkNode : chunksNode) {
                int chunkIndex = chunkNode.path("chunk_index").asInt(-1);
                if (!expectedIndexes.contains(chunkIndex) || !returnedIndexes.add(chunkIndex)) {
                    throw new IllegalArgumentException("note extraction returned an invalid chunk index");
                }
                AnswerStatus status = AnswerStatus.valueOf(chunkNode.path("answer_status").asText());
                JsonNode notesNode = chunkNode.path("notes");
                if (!notesNode.isArray()) {
                    throw new IllegalArgumentException("note extraction chunk must include notes");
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
                extractedChunks.add(new ExtractionChunk(chunkIndex, status, notes));
            }
            if (returnedIndexes.size() != expectedIndexes.size()) {
                throw new IllegalArgumentException("note extraction omitted one or more chunks");
            }
            return new ExtractionBatch(extractedChunks);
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
        schema.putArray("required").add("chunks");
        var properties = schema.putObject("properties");
        var chunks = properties.putObject("chunks");
        chunks.put("type", "array");
        var chunk = chunks.putObject("items");
        chunk.put("type", "object");
        chunk.put("additionalProperties", false);
        chunk.putArray("required").add("chunk_index").add("answer_status").add("notes");
        var chunkProperties = chunk.putObject("properties");
        chunkProperties.putObject("chunk_index").put("type", "integer");
        chunkProperties.putObject("answer_status")
                .put("type", "string")
                .putArray("enum").add("ANSWERED").add("PARTIAL").add("UNANSWERABLE");
        var notes = chunkProperties.putObject("notes");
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

    private record ExtractionBatch(List<ExtractionChunk> chunks) {
        private ExtractionBatch {
            chunks = List.copyOf(chunks);
        }
    }

    private record ExtractionChunk(int chunkIndex, AnswerStatus status, List<NoteDraft> notes) {
        private ExtractionChunk {
            notes = List.copyOf(notes);
        }
    }

    private record NoteDraft(String text, String evidenceQuote) {
    }

    private record NoteBatchInput(
            String questionId,
            String question,
            String sourceUrl,
            String sourceTitle,
            java.time.LocalDate publishedDate,
            List<ChunkCheckpointInput> chunks,
            String model,
            int maxOutputTokens
    ) {
        private NoteBatchInput {
            chunks = List.copyOf(chunks);
        }
    }

    private record ChunkCheckpointInput(
            int chunkIndex,
            int startOffset,
            int endOffset,
            String chunkTextHash
    ) {
    }
}
