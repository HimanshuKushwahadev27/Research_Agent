package com.emi.research_agent.budget;

import java.math.BigDecimal;
import java.util.List;

public record RunBudgetReport(
        long inputTokens,
        long outputTokens,
        BigDecimal estimatedCostUsd,
        long elapsedMillis,
        int searches,
        int pagesFetched,
        int pagesFailed,
        List<ModelUsage> models
) {
    public RunBudgetReport {
        models = List.copyOf(models);
    }

    public record ModelUsage(
            String model,
            long inputTokens,
            long outputTokens,
            BigDecimal estimatedCostUsd
    ) {
    }
}
