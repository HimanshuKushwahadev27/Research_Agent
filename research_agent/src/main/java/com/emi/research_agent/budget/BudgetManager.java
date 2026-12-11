package com.emi.research_agent.budget;

import com.emi.research_agent.assemble.Brief;

import java.math.BigDecimal;
import java.time.Duration;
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

    /** Reserves estimated LLM usage before a concurrent provider call starts. */
    default void reserveCall(
            UUID runId, String tool, String model, long estimatedInputTokens, long maxOutputTokens
    ) {
        checkBeforeCall(runId, tool, model, estimatedInputTokens, maxOutputTokens);
    }

    /** Releases a reservation when the provider call does not result in a usage charge. */
    default void releaseCallReservation(UUID runId) {
    }

    /** Marks a reserved call as an outbound provider attempt. */
    default void commitCallReservation(UUID runId) {
    }

    default CallUsage callUsage(UUID runId, Phase phase) {
        return new CallUsage(0, 0);
    }

    default Optional<Phase> callBudgetExceededStage(UUID runId) {
        return Optional.empty();
    }

    default void latchDailyQuotaExhausted(String model) {
    }

    default boolean isDailyQuotaExhausted(String model) {
        return false;
    }

    default boolean isAnyDailyQuotaExhausted() {
        return false;
    }

    Optional<RunBudgetLimitException.Limit> reachedLimit(UUID runId);

    default boolean researchTimeReserveReached(UUID runId) {
        return false;
    }

    default Optional<Duration> remainingTime(UUID runId) {
        return Optional.empty();
    }

    void restoreCharges(UUID runId, List<UsageCharge> restoredCharges);

    UsageCharge charge(UUID runId, String tool, String model, long inputTokens, long outputTokens);

    List<UsageCharge> charges(UUID runId);

    BigDecimal totalCostUsd(UUID runId);

    RunBudgetReport report(UUID runId, long elapsedMillis, int searches, int pagesFetched, int pagesFailed);

    record CallUsage(int used, int remaining) {
    }

    enum Phase {
        IDENTIFY,
        RESEARCH,
        EXTRACTION,
        FINALIZATION,
        ASSEMBLY,
        JUDGE
    }
}
