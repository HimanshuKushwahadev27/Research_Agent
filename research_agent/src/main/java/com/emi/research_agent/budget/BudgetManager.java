package com.emi.research_agent.budget;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Records estimated tool usage for the lifetime of a research run.
 */
public interface BudgetManager {
    UsageCharge charge(UUID runId, String tool, String model, long inputTokens, long outputTokens);

    List<UsageCharge> charges(UUID runId);

    BigDecimal totalCostUsd(UUID runId);
}
