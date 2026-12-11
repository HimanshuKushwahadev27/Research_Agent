package com.emi.research_agent.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** Writes evaluation results as CSV, JSON, and a summary Markdown report. */
@Component
@RequiredArgsConstructor
public class EvalReportWriter {
    private final ObjectMapper objectMapper;

    public OutputFiles writeReports(Path outputDir, EvalMetrics.Report report) throws IOException {
        Files.createDirectories(outputDir);
        Path csvPath = outputDir.resolve("results.csv");
        Path jsonPath = outputDir.resolve("results.json");
        Path markdownPath = outputDir.resolve("summary.md");

        Files.writeString(csvPath, toCsv(report.cases()), StandardCharsets.UTF_8);
        Files.writeString(
                jsonPath,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                StandardCharsets.UTF_8);
        Files.writeString(markdownPath, toMarkdown(report), StandardCharsets.UTF_8);
        return new OutputFiles(csvPath, jsonPath, markdownPath);
    }

    private String toCsv(List<EvalMetrics.CaseResult> cases) {
        var csv = new StringBuilder();
        csv.append("id,company_name,category,holdout,expected_outcome,run_id,actual_state,actual_status,")
                .append("outcome_matched,total_claims_in_final,supported_claims_by_judge,")
                .append("unsupported_claims_in_final,judge_not_checked_claims,judge_sampled_claims,")
                .append("judge_missing_passage_claims,")
                .append("judge_provider_failures,judge_budget_failures,supported_claim_share,sections_covered,section_coverage,")
                .append("input_tokens,output_tokens,estimated_cost_usd,elapsed_seconds,conflicts_detected,")
                .append("pages_fetched,pages_failed,failed_page_rate,not_found_correct,disambiguation_correct,error\n");
        for (EvalMetrics.CaseResult row : cases) {
            csv.append(csvField(row.id())).append(',')
                    .append(csvField(row.companyName())).append(',')
                    .append(csvField(row.category().name())).append(',')
                    .append(row.holdout()).append(',')
                    .append(csvField(row.expectedOutcome().name())).append(',')
                    .append(csvField(row.runId() == null ? "" : row.runId().toString())).append(',')
                    .append(csvField(row.actualState() == null ? "" : row.actualState().name())).append(',')
                    .append(csvField(row.actualStatus() == null ? "" : row.actualStatus().name())).append(',')
                    .append(row.outcomeMatched()).append(',')
                    .append(row.totalClaimsInFinal()).append(',')
                    .append(row.supportedClaimsByJudge()).append(',')
                    .append(row.unsupportedClaimsInFinal()).append(',')
                    .append(row.judgeNotCheckedClaims()).append(',')
                    .append(row.judgeSampledClaims()).append(',')
                    .append(row.judgeMissingPassageClaims()).append(',')
                    .append(row.judgeProviderFailures()).append(',')
                    .append(row.judgeBudgetFailures()).append(',')
                    .append(formatRate(row.supportedClaimShare())).append(',')
                    .append(row.sectionsCovered()).append(',')
                    .append(String.format(Locale.ROOT, "%.4f", row.sectionCoverage())).append(',')
                    .append(row.inputTokens()).append(',')
                    .append(row.outputTokens()).append(',')
                    .append(row.estimatedCostUsd() == null ? "0" : row.estimatedCostUsd().toPlainString()).append(',')
                    .append(String.format(Locale.ROOT, "%.3f", row.elapsedSeconds())).append(',')
                    .append(row.conflictsDetected()).append(',')
                    .append(row.pagesFetched()).append(',')
                    .append(row.pagesFailed()).append(',')
                    .append(formatRate(row.failedPageRate())).append(',')
                    .append(row.notFoundCorrect() == null ? "" : row.notFoundCorrect()).append(',')
                    .append(row.disambiguationCorrect() == null ? "" : row.disambiguationCorrect()).append(',')
                    .append(csvField(row.error() == null ? "" : row.error()))
                    .append('\n');
        }
        return csv.toString();
    }

    private String toMarkdown(EvalMetrics.Report report) {
        var md = new StringBuilder();
        md.append("# Evaluation Summary\n\n")
                .append("Generated at: ").append(report.summary().generatedAt()).append("\n\n");
        appendAggregateTable(md, "Overall Metrics", report.summary().overall());
        appendAggregateTable(md, "Tuning / Dev Set Metrics", report.summary().devOnly());
        appendAggregateTable(md, "Hold-Out Set Metrics", report.summary().holdoutOnly());

        md.append("## Per-Company Results\n\n")
                .append("| ID | Company | Category | Holdout | Expected | Actual State | Match | Judge (Supp/Checked; Sampled; Not checked) | Coverage | Cost (USD) | Time (s) | Conflicts | Failed Page Rate |\n")
                .append("|---|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (EvalMetrics.CaseResult row : report.cases()) {
            md.append("| ").append(escapeMd(row.id()))
                    .append(" | ").append(escapeMd(row.companyName()))
                    .append(" | ").append(row.category())
                    .append(" | ").append(row.holdout())
                    .append(" | ").append(row.expectedOutcome())
                    .append(" | ").append(row.actualState())
                    .append(" | ").append(row.outcomeMatched() ? "PASS" : "FAIL")
                    .append(" | ").append(row.supportedClaimsByJudge()).append("/")
                    .append(row.supportedClaimsByJudge() + row.unsupportedClaimsInFinal())
                    .append("; ").append(row.judgeSampledClaims())
                    .append("; ").append(row.judgeNotCheckedClaims())
                    .append(" | ").append(row.sectionsCovered()).append("/8 (")
                    .append(formatPercent(row.sectionCoverage())).append(")")
                    .append(" | $").append(formatUsd(row.estimatedCostUsd()))
                    .append(" | ").append(String.format(Locale.ROOT, "%.2f", row.elapsedSeconds()))
                    .append(" | ").append(row.conflictsDetected())
                    .append(" | ").append(formatPercentOrNa(row.failedPageRate()))
                    .append(" |\n");
        }
        return md.toString();
    }

    private void appendAggregateTable(StringBuilder md, String heading, EvalMetrics.Aggregate agg) {
        md.append("## ").append(heading).append("\n\n")
                .append("| Metric | Value |\n|---|---|\n")
                .append("| Cases evaluated | ").append(agg.totalCases()).append(" |\n")
                .append("| Expected outcome match | ").append(agg.outcomeMatches()).append("/").append(agg.totalCases()).append(" |\n")
                .append("| Supported claim share (independent re-check) | ").append(formatPercentOrNa(agg.supportedClaimShare())).append(" (")
                .append(agg.supportedClaimsByJudge()).append("/")
                .append(agg.supportedClaimsByJudge() + agg.unsupportedClaimsInFinal()).append(" checked) |\n")
                .append("| Claims explicitly rejected by independent judge | ").append(agg.unsupportedClaimsInFinal()).append(" |\n")
                .append("| Claims not checked by independent judge | ").append(agg.judgeNotCheckedClaims()).append(" |\n")
                .append("| Claims sampled by independent judge | ").append(agg.judgeSampledClaims()).append(" |\n")
                .append("| Claims without a matching stored passage | ").append(agg.judgeMissingPassageClaims()).append(" |\n")
                .append("| Independent judge provider failures | ").append(agg.judgeProviderFailures()).append(" |\n")
                .append("| Independent judge budget failures | ").append(agg.judgeBudgetFailures()).append(" |\n")
                .append("| Average section coverage | ").append(formatPercent(agg.averageSectionCoverage())).append(" |\n")
                .append("| Average cost per brief | $").append(formatUsd(agg.averageCostPerBriefUsd())).append(" |\n")
                .append("| Average time per brief | ").append(String.format(Locale.ROOT, "%.2fs", agg.averageTimePerBriefSeconds())).append(" |\n")
                .append("| Correct NOT_FOUND on fake companies | ").append(formatPercentOrNa(agg.notFoundAccuracy())).append(" (").append(agg.correctNotFoundCases()).append("/").append(agg.notFoundCases()).append(") |\n")
                .append("| Correct disambiguation | ").append(formatPercentOrNa(agg.disambiguationAccuracy())).append(" (").append(agg.correctDisambiguationCases()).append("/").append(agg.disambiguationCases()).append(") |\n")
                .append("| Partial-run rate | ").append(formatPercentOrNa(agg.partialRunRate())).append(" (").append(agg.partialBriefs()).append("/").append(agg.briefsProduced()).append(") |\n")
                .append("| Total conflicts detected | ").append(agg.totalConflictsDetected()).append(" |\n")
                .append("| Failed-page rate | ").append(formatPercentOrNa(agg.failedPageRate())).append(" (").append(agg.totalPagesFailed()).append("/").append(agg.totalPagesFetched() + agg.totalPagesFailed()).append(") |\n\n");
    }

    private String csvField(String value) {
        if (value == null) {
            return "";
        }
        boolean needsQuotes = value.contains(",") || value.contains("\"")
                || value.contains("\n") || value.contains("\r");
        if (!needsQuotes) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    private String formatRate(Double value) {
        return value == null ? "" : String.format(Locale.ROOT, "%.4f", value);
    }

    private String formatPercent(double value) {
        return String.format(Locale.ROOT, "%.1f%%", value * 100.0);
    }

    private String formatPercentOrNa(Double value) {
        return value == null ? "N/A" : formatPercent(value);
    }

    private String formatUsd(BigDecimal value) {
        return value == null ? "0.0000" : value.setScale(4, RoundingMode.HALF_UP).toPlainString();
    }

    private String escapeMd(String value) {
        return value == null ? "" : value.replace("|", "\\|");
    }

    public record OutputFiles(Path csv, Path json, Path markdown) {
    }
}
