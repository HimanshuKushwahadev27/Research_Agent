package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.orchestrator.ResearchRunRequest;
import com.emi.research_agent.orchestrator.ResearchRunResult;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.tools.common.Clock;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Runs the evaluation dataset end-to-end, computes metrics, and writes output reports. */
@Service
@RequiredArgsConstructor
@Slf4j
public class EvaluationRunner {
    private static final int TOTAL_SECTIONS = Brief.SectionKey.values().length;

    private final ResearchRunService researchRunService;
    private final IndependentClaimJudge independentClaimJudge;
    private final EvalReportWriter reportWriter;
    private final RunBudgetProperties budgetProperties;
    private final BudgetManager budgetManager;
    private final EvalProperties evalProperties;
    private final ObjectMapper objectMapper;
    private final ResourceLoader resourceLoader;
    private final Clock clock;

    public EvalRunOutput runAll() throws IOException {
        List<EvalCase> cases = loadCases(evalProperties.datasetPath()).stream()
                .filter(evalCase -> evalProperties.includeHoldout() || !evalCase.holdout())
                .toList();
        Brief.Limits limits = resolveLimits();
        List<EvalMetrics.CaseResult> results = new ArrayList<>(cases.size());
        if (budgetManager.isAnyDailyQuotaExhausted()) {
            log.warn("Evaluation stopped before starting because a provider daily quota is exhausted; cases={}",
                    cases.size());
        }
        for (EvalCase evalCase : cases) {
            if (budgetManager.isAnyDailyQuotaExhausted()) {
                break;
            }
            log.info("Running evaluation case {} ({})", evalCase.id(), evalCase.companyName());
            results.add(runCase(evalCase, limits));
            if (budgetManager.isAnyDailyQuotaExhausted()) {
                log.warn("Evaluation stopped early after provider daily quota exhaustion; completedCases={} "
                                + "remainingCases={}",
                        results.size(), cases.size() - results.size());
            }
        }
        EvalMetrics.Report report = new EvalMetrics.Report(summarize(results), results);
        EvalReportWriter.OutputFiles files = reportWriter.writeReports(
                Path.of(evalProperties.outputDir()), report);
        return new EvalRunOutput(report, files);
    }

    public List<EvalCase> loadCases(String location) throws IOException {
        Path filePath = Path.of(location);
        if (Files.exists(filePath)) {
            try (InputStream input = Files.newInputStream(filePath)) {
                return objectMapper.readValue(input, new TypeReference<>() {
                });
            }
        }
        Resource resource = resourceLoader.getResource(location);
        if (!resource.exists()) {
            throw new IOException("Evaluation dataset not found: " + location);
        }
        try (InputStream input = resource.getInputStream()) {
            return objectMapper.readValue(input, new TypeReference<>() {
            });
        }
    }

    public EvalMetrics.CaseResult runCase(EvalCase evalCase, Brief.Limits limits) {
        long startedNanos = System.nanoTime();
        try {
            ResearchRunResult runResult = researchRunService.start(
                    new ResearchRunRequest(evalCase.toCompanyInput(), limits, evalCase.nonInteractive()));
            Brief brief = runResult.assembly() != null ? runResult.assembly().brief() : null;
            CompanyIdentificationResult identity = researchRunService.status(runResult.runId()).identity();
            var judge = independentClaimJudge.evaluateBrief(
                    runResult.runId(), brief, evalProperties.independentJudgeEnabled());
            judge.rationaleExamples().stream().limit(3).forEach(example ->
                    log.info("Evaluation judge rationale example run={} verdict={} rationale={}",
                            runResult.runId(), example.supported() ? "SUPPORTED" : "UNSUPPORTED",
                            example.rationale()));

            int sectionsCovered = brief == null ? 0 : (int) brief.sections().stream()
                    .filter(section -> section.status() != Brief.SectionStatus.NOT_FOUND)
                    .count();
            int conflictsDetected = brief == null ? 0 : (int) brief.sections().stream()
                    .flatMap(section -> section.claims().stream())
                    .map(Brief.Claim::conflictGroupId)
                    .filter(id -> id != null && !id.isBlank())
                    .distinct()
                    .count();
            var usage = runResult.usage();
            int pagesFetched = usage.pagesFetched();
            int pagesFailed = usage.pagesFailed();
            Double failedPageRate = (pagesFetched + pagesFailed) == 0
                    ? null
                    : (double) pagesFailed / (pagesFetched + pagesFailed);
            int checkedClaims = judge.supportedClaims() + judge.unsupportedClaims();
            Double supportedShare = checkedClaims == 0
                    ? null
                    : (double) judge.supportedClaims() / checkedClaims;
            double elapsedSeconds = usage.elapsedMillis() > 0
                    ? usage.elapsedMillis() / 1000.0
                    : (System.nanoTime() - startedNanos) / 1_000_000_000.0;

            return new EvalMetrics.CaseResult(
                    evalCase.id(),
                    evalCase.companyName(),
                    evalCase.category(),
                    evalCase.holdout(),
                    evalCase.expectedOutcome(),
                    runResult.runId(),
                    runResult.state(),
                    brief != null ? brief.status() : null,
                    matchesOutcome(evalCase.expectedOutcome(), runResult.state(), brief),
                    judge.totalClaims(),
                    judge.supportedClaims(),
                    judge.unsupportedClaims(),
                    judge.notCheckedClaims(),
                    judge.sampledClaims(),
                    judge.missingPassageClaims(),
                    judge.providerFailures(),
                    judge.budgetFailures(),
                    supportedShare,
                    sectionsCovered,
                    (double) sectionsCovered / TOTAL_SECTIONS,
                    usage.inputTokens(),
                    usage.outputTokens(),
                    usage.estimatedCostUsd(),
                    elapsedSeconds,
                    conflictsDetected,
                    pagesFetched,
                    pagesFailed,
                    failedPageRate,
                    evaluateNotFound(evalCase, runResult.state(), brief),
                    evaluateDisambiguation(evalCase, runResult.state(), brief, identity),
                    null);
        } catch (RuntimeException exception) {
            double elapsedSeconds = (System.nanoTime() - startedNanos) / 1_000_000_000.0;
            log.warn("Evaluation case {} failed: {}", evalCase.id(), exception.getMessage());
            return new EvalMetrics.CaseResult(
                    evalCase.id(),
                    evalCase.companyName(),
                    evalCase.category(),
                    evalCase.holdout(),
                    evalCase.expectedOutcome(),
                    null,
                    RunState.FAILED,
                    null,
                    false,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    null,
                    0,
                    0.0,
                    0,
                    0,
                    BigDecimal.ZERO,
                    elapsedSeconds,
                    0,
                    0,
                    0,
                    null,
                    evalCase.category() == EvalCase.Category.NON_EXISTENT ? false : null,
                    isDisambiguationCategory(evalCase.category()) ? false : null,
                    exception.getMessage());
        }
    }

    public EvalMetrics.Summary summarize(List<EvalMetrics.CaseResult> results) {
        return new EvalMetrics.Summary(
                clock.instant(),
                aggregate(results),
                aggregate(results.stream().filter(result -> !result.holdout()).toList()),
                aggregate(results.stream().filter(EvalMetrics.CaseResult::holdout).toList()));
    }

    private EvalMetrics.Aggregate aggregate(List<EvalMetrics.CaseResult> results) {
        int total = results.size();
        int outcomeMatches = (int) results.stream().filter(EvalMetrics.CaseResult::outcomeMatched).count();

        List<EvalMetrics.CaseResult> briefs = results.stream()
                .filter(result -> result.actualStatus() != null)
                .toList();
        int briefsProduced = briefs.size();
        int partialBriefs = (int) briefs.stream()
                .filter(result -> result.actualStatus() == Brief.Status.PARTIAL)
                .count();
        Double partialRunRate = briefsProduced == 0 ? null : (double) partialBriefs / briefsProduced;

        int totalClaims = results.stream().mapToInt(EvalMetrics.CaseResult::totalClaimsInFinal).sum();
        int supportedClaims = results.stream().mapToInt(EvalMetrics.CaseResult::supportedClaimsByJudge).sum();
        int unsupportedClaims = results.stream().mapToInt(EvalMetrics.CaseResult::unsupportedClaimsInFinal).sum();
        int notCheckedClaims = results.stream().mapToInt(EvalMetrics.CaseResult::judgeNotCheckedClaims).sum();
        int sampledClaims = results.stream().mapToInt(EvalMetrics.CaseResult::judgeSampledClaims).sum();
        int missingPassages = results.stream().mapToInt(EvalMetrics.CaseResult::judgeMissingPassageClaims).sum();
        int judgeProviderFailures = results.stream().mapToInt(EvalMetrics.CaseResult::judgeProviderFailures).sum();
        int judgeBudgetFailures = results.stream().mapToInt(EvalMetrics.CaseResult::judgeBudgetFailures).sum();
        int checkedClaims = supportedClaims + unsupportedClaims;
        Double supportedShare = checkedClaims == 0 ? null : (double) supportedClaims / checkedClaims;

        List<EvalMetrics.CaseResult> briefExpectedCases = results.stream()
                .filter(result -> result.expectedOutcome() == EvalCase.ExpectedOutcome.COMPLETE
                        || result.expectedOutcome() == EvalCase.ExpectedOutcome.PARTIAL)
                .toList();
        double avgSectionCoverage = briefExpectedCases.isEmpty() ? 0.0
                : briefExpectedCases.stream()
                        .mapToDouble(EvalMetrics.CaseResult::sectionCoverage)
                        .average()
                        .orElse(0.0);

        BigDecimal totalBriefCost = briefs.stream()
                .map(EvalMetrics.CaseResult::estimatedCostUsd)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal avgCostPerBrief = briefsProduced == 0
                ? BigDecimal.ZERO
                : totalBriefCost.divide(BigDecimal.valueOf(briefsProduced), 6, RoundingMode.HALF_UP);
        double avgTimePerBrief = briefsProduced == 0
                ? 0.0
                : briefs.stream().mapToDouble(EvalMetrics.CaseResult::elapsedSeconds).average().orElse(0.0);

        List<EvalMetrics.CaseResult> notFoundResults = results.stream()
                .filter(result -> result.notFoundCorrect() != null)
                .toList();
        int correctNotFound = (int) notFoundResults.stream()
                .filter(result -> Boolean.TRUE.equals(result.notFoundCorrect()))
                .count();
        Double notFoundAccuracy = notFoundResults.isEmpty()
                ? null : (double) correctNotFound / notFoundResults.size();

        List<EvalMetrics.CaseResult> disambiguationResults = results.stream()
                .filter(result -> result.disambiguationCorrect() != null)
                .toList();
        int correctDisambiguation = (int) disambiguationResults.stream()
                .filter(result -> Boolean.TRUE.equals(result.disambiguationCorrect()))
                .count();
        Double disambiguationAccuracy = disambiguationResults.isEmpty()
                ? null : (double) correctDisambiguation / disambiguationResults.size();

        int totalConflicts = results.stream().mapToInt(EvalMetrics.CaseResult::conflictsDetected).sum();
        int totalFetched = results.stream().mapToInt(EvalMetrics.CaseResult::pagesFetched).sum();
        int totalFailed = results.stream().mapToInt(EvalMetrics.CaseResult::pagesFailed).sum();
        Double failedPageRate = (totalFetched + totalFailed) == 0
                ? null : (double) totalFailed / (totalFetched + totalFailed);

        return new EvalMetrics.Aggregate(
                total,
                outcomeMatches,
                briefsProduced,
                partialBriefs,
                partialRunRate,
                totalClaims,
                supportedClaims,
                unsupportedClaims,
                notCheckedClaims,
                sampledClaims,
                missingPassages,
                judgeProviderFailures,
                judgeBudgetFailures,
                supportedShare,
                avgSectionCoverage,
                avgCostPerBrief,
                avgTimePerBrief,
                notFoundResults.size(),
                correctNotFound,
                notFoundAccuracy,
                disambiguationResults.size(),
                correctDisambiguation,
                disambiguationAccuracy,
                totalConflicts,
                totalFetched,
                totalFailed,
                failedPageRate);
    }

    private boolean matchesOutcome(EvalCase.ExpectedOutcome expected, RunState state, Brief brief) {
        return switch (expected) {
            case COMPLETE -> state == RunState.COMPLETED && brief != null && brief.status() == Brief.Status.COMPLETE;
            case PARTIAL -> (state == RunState.PARTIAL || state == RunState.COMPLETED) && brief != null;
            case NOT_FOUND -> state == RunState.NOT_FOUND && brief == null;
            case NEEDS_CLARIFICATION -> state == RunState.AWAITING_USER && brief == null;
        };
    }

    private Boolean evaluateNotFound(EvalCase evalCase, RunState state, Brief brief) {
        if (evalCase.category() != EvalCase.Category.NON_EXISTENT) {
            return null;
        }
        return state == RunState.NOT_FOUND && brief == null;
    }

    private Boolean evaluateDisambiguation(
            EvalCase evalCase,
            RunState state,
            Brief brief,
            CompanyIdentificationResult identity
    ) {
        if (!isDisambiguationCategory(evalCase.category())) {
            return null;
        }
        if (evalCase.category() == EvalCase.Category.AMBIGUOUS_NAME && !evalCase.nonInteractive()) {
            return state == RunState.AWAITING_USER
                    && identity != null
                    && identity.candidates().size() >= 2;
        }
        if (brief == null || brief.resolvedEntity() == null) {
            return false;
        }
        boolean nameMatches = matchesHint(brief.resolvedEntity().canonicalName(), evalCase.expectedNameHint());
        if (evalCase.category() == EvalCase.Category.AMBIGUOUS_NAME) {
            String reason = brief.resolvedEntity().selectionReason();
            return nameMatches && reason != null && reason.contains("Alternatives considered:");
        }
        return nameMatches;
    }

    private boolean isDisambiguationCategory(EvalCase.Category category) {
        return category == EvalCase.Category.AMBIGUOUS_NAME
                || category == EvalCase.Category.ACQUIRED_OR_RENAMED;
    }

    private boolean matchesHint(String canonicalName, String hint) {
        if (hint == null || hint.isBlank()) {
            return canonicalName != null && !canonicalName.isBlank();
        }
        return canonicalName != null
                && canonicalName.toLowerCase(Locale.ROOT).contains(hint.toLowerCase(Locale.ROOT));
    }

    private Brief.Limits resolveLimits() {
        Brief.Limits defaults = budgetProperties.defaultLimits();
        return new Brief.Limits(
                evalProperties.maxTokens() != null ? evalProperties.maxTokens() : defaults.maxTokens(),
                evalProperties.maxCostUsd() != null ? evalProperties.maxCostUsd() : defaults.maxCostUsd(),
                evalProperties.maxSeconds() != null ? evalProperties.maxSeconds() : defaults.maxSeconds());
    }

    public record EvalRunOutput(EvalMetrics.Report report, EvalReportWriter.OutputFiles outputFiles) {
    }
}
