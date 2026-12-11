package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.llm.LlmClient;
import com.emi.research_agent.verify.EvidenceQuoteLocator;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Independently re-checks final brief claims against stored cited pages using a separate prompt
 * and judge model.
 */
@Service
@Slf4j
public class IndependentClaimJudge {
    private static final int PASSAGE_WINDOW_CHARS = 800;
    private static final JsonNode JUDGE_SCHEMA = createSchema();

    private final LlmClient judgeClient;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties toolProperties;
    private final SecretRedactor secretRedactor;
    private final BudgetManager budgetManager;
    private final RunBudgetProperties budgetProperties;

    public IndependentClaimJudge(
            @Qualifier("geminiLlmClient") LlmClient judgeClient,
            ResearchStore researchStore,
            ObjectMapper objectMapper,
            ToolClientProperties toolProperties,
            SecretRedactor secretRedactor,
            BudgetManager budgetManager,
            RunBudgetProperties budgetProperties
    ) {
        this.judgeClient = judgeClient;
        this.researchStore = researchStore;
        this.objectMapper = objectMapper;
        this.toolProperties = toolProperties;
        this.secretRedactor = secretRedactor;
        this.budgetManager = budgetManager;
        this.budgetProperties = budgetProperties;
    }

    public JudgeResult evaluateBrief(UUID runId, Brief brief, boolean llmReCheckEnabled) {
        if (brief == null) {
            return new JudgeResult(0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), List.of());
        }
        budgetManager.setPhase(runId, BudgetManager.Phase.JUDGE);
        List<Brief.Claim> claims = brief.sections().stream()
                .flatMap(section -> section.claims().stream())
                .toList();
        int supported = 0;
        int unsupported = 0;
        int notChecked = 0;
        int missingPassage = 0;
        int providerFailures = 0;
        int budgetFailures = 0;
        int responseParseFailures = 0;
        int sampledClaims = 0;
        List<String> rejectionRationales = new ArrayList<>();
        List<JudgeRationale> rationaleExamples = new ArrayList<>();
        List<JudgeCandidate> candidates = new ArrayList<>();
        for (Brief.Claim claim : claims) {
            Optional<PassageMatch> match = findMatchingPassage(runId, claim.sources());
            if (match.isEmpty()) {
                missingPassage++;
                notChecked++;
                continue;
            }
            if (claim.verification() == null
                    || claim.verification().status() != Brief.VerificationStatus.SUPPORTED) {
                notChecked++;
                continue;
            }
            if (!llmReCheckEnabled) {
                notChecked++;
                continue;
            }
            candidates.add(new JudgeCandidate(claim, match.get()));
        }

        List<JudgeCandidate> sample = deterministicSample(candidates, budgetProperties.getJudgeLlmCalls());
        notChecked += candidates.size() - sample.size();
        for (int index = 0; index < sample.size(); index++) {
            JudgeCandidate candidate = sample.get(index);
            ClaimCheck check = checkWithJudgeModel(
                    runId, candidate.claim().id(), candidate.claim().text(), candidate.passage());
            if (!check.budgetFailure()) {
                sampledClaims++;
            }
            switch (check.status()) {
                case SUPPORTED -> {
                    supported++;
                    rationaleExamples.add(new JudgeRationale(true, check.rationale()));
                }
                case UNSUPPORTED -> {
                    unsupported++;
                    rejectionRationales.add(check.rationale());
                    rationaleExamples.add(new JudgeRationale(false, check.rationale()));
                }
                case NOT_CHECKED -> notChecked++;
            }
            providerFailures += check.providerFailure() ? 1 : 0;
            budgetFailures += check.budgetFailure() ? 1 : 0;
            responseParseFailures += check.responseParseFailure() ? 1 : 0;
            if (check.budgetFailure()) {
                notChecked += sample.size() - index - 1;
                break;
            }
        }
        log.info("Independent judge counts run={} total={} supported={} unsupported={} notChecked={} "
                        + "sampled={} missingPassage={} providerFailures={} budgetFailures={} "
                        + "responseParseFailures={}",
                runId, claims.size(), supported, unsupported, notChecked, sampledClaims,
                missingPassage, providerFailures, budgetFailures, responseParseFailures);
        return new JudgeResult(
                claims.size(), supported, unsupported, notChecked,
                missingPassage, providerFailures, budgetFailures, responseParseFailures, sampledClaims,
                rejectionRationales, rationaleExamples);
    }

    private List<JudgeCandidate> deterministicSample(List<JudgeCandidate> candidates, int limit) {
        if (candidates.size() <= limit) {
            return List.copyOf(candidates);
        }
        if (limit == 0) {
            return List.of();
        }
        var sample = new ArrayList<JudgeCandidate>(limit);
        for (int index = 0; index < limit; index++) {
            sample.add(candidates.get(index * candidates.size() / limit));
        }
        return List.copyOf(sample);
    }

    private Optional<PassageMatch> findMatchingPassage(UUID runId, List<Brief.Source> sources) {
        for (Brief.Source source : sources) {
            if (source.url() == null) {
                continue;
            }
            for (ResearchStore.PageRecord page : researchStore.findPagesByRunAndUrl(runId, source.url())) {
                Optional<EvidenceQuoteLocator.Range> range =
                        EvidenceQuoteLocator.locate(page.pageText(), source);
                if (range.isPresent()) {
                    return Optional.of(window(
                            source.url(), page.pageText(), range.get().start(), range.get().end()));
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

    private ClaimCheck checkWithJudgeModel(
            UUID runId,
            String claimId,
            String claimText,
            PassageMatch passage
    ) {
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
            JsonNode supportedNode = root.path("supported");
            JsonNode rationaleNode = root.path("rationale");
            if (!root.isObject() || !supportedNode.isBoolean()
                    || !rationaleNode.isTextual() || rationaleNode.asText().isBlank()) {
                log.warn("Independent judge returned invalid JSON shape run={} claimId={}", runId, claimId);
                return ClaimCheck.parseFailed();
            }
            String rationale = secretRedactor.redact(rationaleNode.asText());
            if (supportedNode.asBoolean()) {
                return ClaimCheck.supported(rationale);
            }
            log.info("Independent judge returned supported=false run={} claimId={} rationale={}",
                    runId, claimId, rationale);
            return ClaimCheck.unsupported(rationale);
        } catch (RunBudgetLimitException exception) {
            log.warn("Independent judge budget failure run={} claimId={} limit={} detail={}",
                    runId, claimId, exception.limit(), secretRedactor.redact(exception.getMessage()));
            return ClaimCheck.budgetFailed();
        } catch (LlmClient.ProviderException exception) {
            log.warn("Independent judge provider failure run={} claimId={} status={} detail={}",
                    runId,
                    claimId,
                    exception.statusCode(),
                    truncate(secretRedactor.redact(exception.getMessage()), 1000));
            return ClaimCheck.providerFailed();
        } catch (IOException exception) {
            log.warn("Independent judge response JSON parse error run={} claimId={} detail={}",
                    runId, claimId, truncate(secretRedactor.redact(exception.getMessage()), 500));
            return ClaimCheck.parseFailed();
        }
    }

    private String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "...";
    }

    private static JsonNode createSchema() {
        try {
            return new ObjectMapper().readTree("""
                    {
                      "type": "object",
                      "required": ["supported", "rationale"],
                      "properties": {
                        "supported": { "type": "boolean" },
                        "rationale": { "type": "string" }
                      }
                    }
                    """);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not build independent judge schema", exception);
        }
    }

    private record PassageMatch(String url, String text) {
    }

    private record JudgeCandidate(Brief.Claim claim, PassageMatch passage) {
    }

    private enum CheckStatus {
        SUPPORTED,
        UNSUPPORTED,
        NOT_CHECKED
    }

    private record ClaimCheck(
            CheckStatus status,
            String rationale,
            boolean providerFailure,
            boolean budgetFailure,
            boolean responseParseFailure
    ) {
        private static ClaimCheck supported(String rationale) {
            return new ClaimCheck(CheckStatus.SUPPORTED, rationale, false, false, false);
        }

        private static ClaimCheck unsupported(String rationale) {
            return new ClaimCheck(CheckStatus.UNSUPPORTED, rationale, false, false, false);
        }

        private static ClaimCheck providerFailed() {
            return new ClaimCheck(CheckStatus.NOT_CHECKED, null, true, false, false);
        }

        private static ClaimCheck budgetFailed() {
            return new ClaimCheck(CheckStatus.NOT_CHECKED, null, false, true, false);
        }

        private static ClaimCheck parseFailed() {
            return new ClaimCheck(CheckStatus.NOT_CHECKED, null, false, false, true);
        }
    }

    public record JudgeResult(
            int totalClaims,
            int supportedClaims,
            int unsupportedClaims,
            int notCheckedClaims,
            int missingPassageClaims,
            int providerFailures,
            int budgetFailures,
            int responseParseFailures,
            int sampledClaims,
            List<String> rejectionRationales,
            List<JudgeRationale> rationaleExamples
    ) {
        public JudgeResult {
            rejectionRationales = List.copyOf(rejectionRationales);
            rationaleExamples = List.copyOf(rationaleExamples);
        }
    }

    public record JudgeRationale(boolean supported, String rationale) {
    }
}
