package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Independently re-checks final brief claims against stored cited pages using a separate prompt
 * and judge model.
 */
@Service
public class IndependentClaimJudge {
    private static final int PASSAGE_WINDOW_CHARS = 800;
    private static final JsonNode JUDGE_SCHEMA = createSchema();

    private final LlmClient judgeClient;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties toolProperties;

    public IndependentClaimJudge(
            @Qualifier("geminiLlmClient") LlmClient judgeClient,
            ResearchStore researchStore,
            ObjectMapper objectMapper,
            ToolClientProperties toolProperties
    ) {
        this.judgeClient = judgeClient;
        this.researchStore = researchStore;
        this.objectMapper = objectMapper;
        this.toolProperties = toolProperties;
    }

    public JudgeResult evaluateBrief(UUID runId, Brief brief, boolean llmReCheckEnabled) {
        if (brief == null) {
            return new JudgeResult(0, 0, 0);
        }
        List<Brief.Claim> claims = brief.sections().stream()
                .flatMap(section -> section.claims().stream())
                .toList();
        int supported = 0;
        int unsupported = 0;
        for (Brief.Claim claim : claims) {
            if (isSupported(runId, claim, llmReCheckEnabled)) {
                supported++;
            } else {
                unsupported++;
            }
        }
        return new JudgeResult(claims.size(), supported, unsupported);
    }

    private boolean isSupported(UUID runId, Brief.Claim claim, boolean llmReCheckEnabled) {
        if (claim.verification() == null
                || claim.verification().status() != Brief.VerificationStatus.SUPPORTED
                || claim.sources().isEmpty()) {
            return false;
        }
        Optional<PassageMatch> match = findMatchingPassage(runId, claim.sources());
        if (match.isEmpty()) {
            return false;
        }
        if (!llmReCheckEnabled) {
            return true;
        }
        return checkWithJudgeModel(runId, claim.text(), match.get());
    }

    private Optional<PassageMatch> findMatchingPassage(UUID runId, List<Brief.Source> sources) {
        for (Brief.Source source : sources) {
            if (source.url() == null || source.evidenceQuote() == null || source.evidenceQuote().isBlank()) {
                continue;
            }
            for (ResearchStore.PageRecord page : researchStore.findPagesByRunAndUrl(runId, source.url())) {
                String text = page.pageText();
                if (text == null || text.isBlank()) {
                    continue;
                }
                int start = source.evidenceStart();
                int end = source.evidenceEnd();
                if (start >= 0 && end <= text.length() && end > start
                        && text.substring(start, end).equals(source.evidenceQuote())) {
                    return Optional.of(window(source.url(), text, start, end));
                }
                int fallbackStart = text.indexOf(source.evidenceQuote());
                if (fallbackStart >= 0) {
                    return Optional.of(window(
                            source.url(), text, fallbackStart, fallbackStart + source.evidenceQuote().length()));
                }
            }
        }
        return Optional.empty();
    }

    private PassageMatch window(String url, String text, int start, int end) {
        int from = Math.max(0, start - PASSAGE_WINDOW_CHARS);
        int to = Math.min(text.length(), end + PASSAGE_WINDOW_CHARS);
        return new PassageMatch(url, text.substring(from, to));
    }

    private boolean checkWithJudgeModel(UUID runId, String claimText, PassageMatch passage) {
        String systemPrompt = WebContentPrompt.SYSTEM_RULE + "\n"
                + "You are an independent citation auditor. Decide whether the cited source passage "
                + "directly supports every factual detail in the claim. Return only JSON.";
        String userPrompt = "Claim:\n" + claimText + "\n\nCited passage:\n"
                + WebContentPrompt.document(passage.url(), passage.text())
                + "\n\nDoes the cited passage directly support this claim without relying on outside knowledge?";
        try {
            var response = judgeClient.generateJson(new LlmRequest(
                    runId,
                    toolProperties.gemini().model(),
                    systemPrompt,
                    userPrompt,
                    JUDGE_SCHEMA,
                    0.0,
                    Math.min(512, toolProperties.gemini().maxOutputTokens())));
            JsonNode root = objectMapper.readTree(response.json());
            return root.path("supported").asBoolean(false);
        } catch (LlmClient.ProviderException | IOException exception) {
            return false;
        }
    }

    private static JsonNode createSchema() {
        try {
            return new ObjectMapper().readTree("""
                    {
                      "type": "object",
                      "additionalProperties": false,
                      "required": ["supported", "rationale"],
                      "properties": {
                        "supported": { "type": "boolean" },
                        "rationale": { "type": "string", "minLength": 1 }
                      }
                    }
                    """);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not build independent judge schema", exception);
        }
    }

    private record PassageMatch(String url, String text) {
    }

    public record JudgeResult(int totalClaims, int supportedClaims, int unsupportedClaims) {
    }
}
