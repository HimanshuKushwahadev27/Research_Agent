package com.emi.research_agent.extract;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;


// The ClaimExtractor class is responsible for extracting atomic factual claims from a research note and supporting evidence using a language model. It constructs a prompt for the model, sends the request, and parses the JSON response to return a structured list of claims. Each claim consists of the claim text and the corresponding evidence quote, ensuring that only verifiable propositions are extracted without adding any additional information from memory.
@Service
@RequiredArgsConstructor
public class ClaimExtractor {
    private static final JsonNode RESPONSE_SCHEMA = loadSchema();

    @Qualifier("geminiLlmClient")
    private final LlmClient geminiClient;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties toolProperties;

    public Extraction extract(UUID runId, String sourceUrl, String researchNote, String evidenceQuote) {
        if (sourceUrl == null || sourceUrl.isBlank()
                || researchNote == null || researchNote.isBlank()
                || evidenceQuote == null || evidenceQuote.isBlank()) {
            throw new IllegalArgumentException("source URL, research note, and evidence quote must not be blank");
        }

        String prompt = """
                Research note from the fetched page:
                %s

                Verbatim source evidence:
                %s

                Extract only atomic factual claims directly supported by the source evidence. Each claim
                must express one verifiable proposition, not combine independent facts. Copy an exact,
                contiguous evidence_quote from the supplied source evidence for every claim. Do not add
                dates, names, figures, or other facts from memory. If no claim is supported, return an
                empty claims array. Do not create source URLs, dates, offsets, verification verdicts,
                or conflict decisions; the application supplies and validates those.
                """.formatted(
                WebContentPrompt.document(sourceUrl, researchNote),
                WebContentPrompt.document(sourceUrl, evidenceQuote));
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
        return parse(response.json());
    }

    private Extraction parse(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode claimsNode = root.path("claims");
            if (!root.isObject() || !claimsNode.isArray()) {
                throw new IllegalArgumentException("claim extraction response must include a claims array");
            }
            var claims = new ArrayList<DraftClaim>();
            for (JsonNode node : claimsNode) {
                String text = requiredText(node, "text");
                String quote = requiredText(node, "evidence_quote");
                claims.add(new DraftClaim(text, quote));
            }
            return new Extraction(claims);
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

    public record DraftClaim(String text, String evidenceQuote) {
        public DraftClaim {
            if (text == null || text.isBlank() || evidenceQuote == null || evidenceQuote.isBlank()) {
                throw new IllegalArgumentException("claim text and evidence quote must not be blank");
            }
        }
    }
}
