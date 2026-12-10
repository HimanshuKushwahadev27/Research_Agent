package com.emi.research_agent.eval;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/** Configuration for the offline/live evaluation runner. */
@ConfigurationProperties(prefix = "research.eval")
public record EvalProperties(
        String datasetPath,
        String outputDir,
        boolean includeHoldout,
        boolean independentJudgeEnabled,
        boolean exitOnComplete,
        Long maxTokens,
        BigDecimal maxCostUsd,
        Integer maxSeconds
) {
    public EvalProperties {
        datasetPath = datasetPath == null || datasetPath.isBlank()
                ? "classpath:eval/companies.json" : datasetPath;
        outputDir = outputDir == null || outputDir.isBlank()
                ? "eval-results" : outputDir;
    }

    public static EvalProperties defaults() {
        return new EvalProperties(
                "classpath:eval/companies.json",
                "eval-results",
                true,
                true,
                false,
                null,
                null,
                null);
    }
}
