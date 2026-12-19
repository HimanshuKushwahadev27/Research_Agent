package com.emi.research_agent.extract;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;


// The ClaimExtractor class is responsible for extracting atomic factual claims from a research note and supporting evidence using a language model. It constructs a prompt for the model, sends the request, and parses the JSON response to return a structured list of claims. Each claim consists of the claim text and the corresponding evidence quote, ensuring that only verifiable propositions are extracted without adding any additional information from memory.
@Service
@Slf4j

public class ClaimExtractor {
    private static final JsonNode RESPONSE_SCHEMA = loadSchema();

    private  LlmClient geminiClient;
    private  ObjectMapper objectMapper;
    private  ToolClientProperties toolProperties;

    public ClaimExtractor(
            @Qualifier("geminiLlmClient") LlmClient geminiClient,
            ObjectMapper objectMapper,
            ToolClientProperties toolProperties
    ) {
        this.geminiClient = geminiClient;
        this.objectMapper = objectMapper;
        this.toolProperties = toolProperties;
    }
        

    public Extraction extract(UUID runId, String sourceUrl, String researchNote, String evidenceQuote) {
        BatchExtraction result = extractBatch(runId, List.of(
                new NoteInput("note-1", sourceUrl, researchNote, evidenceQuote)));
        return new Extraction(result.claims().stream()
                .map(claim -> new DraftClaim(claim.text(), claim.evidenceQuote()))
                .toList());
    }

    public BatchExtraction extractBatch(UUID runId, List<NoteInput> notes) {
        validateNotes(notes);
        String prompt = buildBatchPrompt(notes);
        var response = geminiClient.generateJson(new LlmRequest(
                runId,
                toolProperties.gemini().model(),
                WebContentPrompt.SYSTEM_RULE + "\n"
                        + "Extract claims only from the provided source evidence. Never use model memory. "
                        + "Return only JSON.",
                prompt,
                RESPONSE_SCHEMA,
                0.1,
                toolProperties.gemini().maxOutputTokens()));
        try {
            BatchExtraction extraction = parseBatch(response.json());
            Set<String> noteIds = notes.stream().map(NoteInput::id).collect(java.util.stream.Collectors.toSet());
            if (extraction.claims().stream().anyMatch(claim -> !noteIds.contains(claim.noteId()))) {
                throw new IllegalArgumentException("claim extraction returned an unknown note_id");
            }
            return extraction;
        } catch (IllegalArgumentException exception) {
            log.warn("Gemini extraction response JSON/shape error: {}", exception.getMessage());
            throw exception;
        }
    }

    private String buildBatchPrompt(List<NoteInput> notes) {
        var prompt = new StringBuilder(
                "Each input note is independent. Extract claims only from its own source evidence. "
                        + "Return the exact note_id for each claim; never combine facts across notes.\n");
        for (NoteInput note : notes) {
            prompt.append("\nNote ID: ").append(note.id()).append("\nSource note:\n")
                    .append(WebContentPrompt.document(note.sourceUrl(), note.researchNote()))
                    .append("\nVerbatim source evidence:\n")
                    .append(WebContentPrompt.document(note.sourceUrl(), note.evidenceQuote()))
                    .append('\n');
        }
        return prompt.append("""

                Extract only atomic factual claims directly supported by that note's evidence. Each claim
                must express one verifiable proposition. Copy an exact, contiguous evidence_quote from
                that note's supplied evidence. Do not add facts from memory. Return no claim when a note
                supports none. Do not create source URLs, dates, offsets, verification verdicts, or conflict
                decisions; the application supplies and validates those.
                """).toString();
    }

    private void validateNotes(List<NoteInput> notes) {
        if (notes == null || notes.isEmpty() || notes.size() > 6) {
            throw new IllegalArgumentException("claim extraction batch must contain one to six notes");
        }
        Set<String> ids = new HashSet<>();
        for (NoteInput note : notes) {
            if (note == null || note.id() == null || note.id().isBlank()
                    || note.sourceUrl() == null || note.sourceUrl().isBlank()
                    || note.researchNote() == null || note.researchNote().isBlank()
                    || note.evidenceQuote() == null || note.evidenceQuote().isBlank()
                    || !ids.add(note.id())) {
                throw new IllegalArgumentException("extraction notes require unique IDs and source-backed text");
            }
        }
    }

    private BatchExtraction parseBatch(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode claimsNode = root.path("claims");
            if (!root.isObject() || !claimsNode.isArray()) {
                throw new IllegalArgumentException("claim extraction response must include a claims array");
            }
            var claims = new ArrayList<DraftClaim>();
            for (JsonNode node : claimsNode) {
                String noteId = requiredText(node, "note_id");
                String text = requiredText(node, "text");
                String quote = requiredText(node, "evidence_quote");
                claims.add(new DraftClaim(noteId, text, quote));
            }
            return new BatchExtraction(claims);
        } catch (IOException exception) {
            throw new IllegalArgumentException("claim extractor returned invalid JSON", exception);
        }
    }

    private String requiredText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("claim extraction field must be non-blank: " + field);
        }
        return value.asText();
    }

    private static JsonNode loadSchema() {
        try (var input = new ClassPathResource("schema/atomic-claims.schema.json").getInputStream()) {
            return new ObjectMapper().readTree(input);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not load the atomic claims response schema", exception);
        }
    }

    public record Extraction(List<DraftClaim> claims) {
        public Extraction {
            claims = List.copyOf(claims);
        }
    }

    public record BatchExtraction(List<DraftClaim> claims) {
        public BatchExtraction {
            claims = List.copyOf(claims);
        }
    }

    public record NoteInput(String id, String sourceUrl, String researchNote, String evidenceQuote) {
    }

    public record DraftClaim(String noteId, String text, String evidenceQuote) {
        public DraftClaim(String text, String evidenceQuote) {
            this("note-1", text, evidenceQuote);
        }

        public DraftClaim {
            if (noteId == null || noteId.isBlank()
                    || text == null || text.isBlank()
                    || evidenceQuote == null || evidenceQuote.isBlank()) {
                throw new IllegalArgumentException("claim note ID, text, and evidence quote must not be blank");
            }
        }
    }
}
