package com.emi.research_agent.budget;

import com.emi.research_agent.assemble.Brief;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Records estimated tool usage for the lifetime of a research run.
 */
public interface BudgetManager {
    void beginRun(UUID runId, Brief.Limits limits);

    void setPhase(UUID runId, Phase phase);

    void checkBeforeCall(UUID runId, String tool, String model, long estimatedInputTokens, long maxOutputTokens);

    Optional<RunBudgetLimitException.Limit> reachedLimit(UUID runId);

    void restoreCharges(UUID runId, List<UsageCharge> restoredCharges);

    UsageCharge charge(UUID runId, String tool, String model, long inputTokens, long outputTokens);

    List<UsageCharge> charges(UUID runId);

    BigDecimal totalCostUsd(UUID runId);

    RunBudgetReport report(UUID runId, long elapsedMillis, int searches, int pagesFetched, int pagesFailed);

    enum Phase {
        RESEARCH,
        FINALIZATION
    }
}
