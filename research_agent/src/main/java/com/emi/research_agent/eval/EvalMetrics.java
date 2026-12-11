package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.orchestrator.RunState;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Per-case and aggregated evaluation metrics. */
public final class EvalMetrics {
    private EvalMetrics() {
    }

    public record CaseResult(
            String id,
            String companyName,
            EvalCase.Category category,
            boolean holdout,
            EvalCase.ExpectedOutcome expectedOutcome,
            UUID runId,
            RunState actualState,
            Brief.Status actualStatus,
            boolean outcomeMatched,
            int totalClaimsInFinal,
            int supportedClaimsByJudge,
            int unsupportedClaimsInFinal,
            int judgeNotCheckedClaims,
            int judgeSampledClaims,
            int judgeMissingPassageClaims,
            int judgeProviderFailures,
            int judgeBudgetFailures,
            Double supportedClaimShare,
            int sectionsCovered,
            double sectionCoverage,
            long inputTokens,
            long outputTokens,
            BigDecimal estimatedCostUsd,
            double elapsedSeconds,
            int conflictsDetected,
            int pagesFetched,
            int pagesFailed,
            Double failedPageRate,
            Boolean notFoundCorrect,
            Boolean disambiguationCorrect,
            String error
    ) {
    }

    public record Aggregate(
            int totalCases,
            int outcomeMatches,
            int briefsProduced,
            int partialBriefs,
            Double partialRunRate,
            int totalClaimsInFinal,
            int supportedClaimsByJudge,
            int unsupportedClaimsInFinal,
            int judgeNotCheckedClaims,
            int judgeSampledClaims,
            int judgeMissingPassageClaims,
            int judgeProviderFailures,
            int judgeBudgetFailures,
            Double supportedClaimShare,
            double averageSectionCoverage,
            BigDecimal averageCostPerBriefUsd,
            double averageTimePerBriefSeconds,
            int notFoundCases,
            int correctNotFoundCases,
            Double notFoundAccuracy,
            int disambiguationCases,
            int correctDisambiguationCases,
            Double disambiguationAccuracy,
            int totalConflictsDetected,
            int totalPagesFetched,
            int totalPagesFailed,
            Double failedPageRate
    ) {
    }

    public record Summary(
            Instant generatedAt,
            Aggregate overall,
            Aggregate devOnly,
            Aggregate holdoutOnly
    ) {
    }

    public record Report(Summary summary, List<CaseResult> cases) {
        public Report {
            cases = List.copyOf(cases);
        }
    }
}
