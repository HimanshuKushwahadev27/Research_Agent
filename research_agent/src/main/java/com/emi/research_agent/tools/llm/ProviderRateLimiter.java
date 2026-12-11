package com.emi.research_agent.tools.llm;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetLimitException;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Applies per-client request spacing and an optional rolling token limit. */
final class ProviderRateLimiter {
    private static final long WINDOW_NANOS = Duration.ofMinutes(1).toNanos();

    private final BudgetManager budgetManager;
    private final Deque<Reservation> reservations = new ArrayDeque<>();
    private long lastRequestNanos;
    private long reservedTokens;

    ProviderRateLimiter(BudgetManager budgetManager) {
        this.budgetManager = budgetManager;
    }

    synchronized void acquire(
            UUID runId,
            Duration minInterval,
            long estimatedTokens,
            int maxTokensPerMinute
    ) throws InterruptedException {
        if (estimatedTokens < 0 || maxTokensPerMinute < 0) {
            throw new IllegalArgumentException("rate-limit token values cannot be negative");
        }
        if (maxTokensPerMinute > 0 && estimatedTokens > maxTokensPerMinute) {
            throw new LlmClient.ProviderException(
                    "Estimated request exceeds the provider's per-minute token limit", false);
        }

        while (true) {
            long now = System.nanoTime();
            expireOldReservations(now);
            long intervalWait = lastRequestNanos == 0
                    ? 0
                    : Math.max(0, minInterval.toNanos() - (now - lastRequestNanos));
            long tokenWait = 0;
            if (maxTokensPerMinute > 0 && reservedTokens + estimatedTokens > maxTokensPerMinute) {
                Reservation oldest = reservations.peekFirst();
                tokenWait = oldest == null ? 0 : Math.max(0, oldest.startedNanos() + WINDOW_NANOS - now);
            }
            long waitNanos = Math.max(intervalWait, tokenWait);
            if (waitNanos > 0) {
                ensureWaitFitsRun(runId, waitNanos);
                TimeUnit.NANOSECONDS.sleep(waitNanos);
                if (budgetManager != null
                        && budgetManager.reachedLimit(runId).orElse(null) == RunBudgetLimitException.Limit.TIME) {
                    throw new RunBudgetLimitException(RunBudgetLimitException.Limit.TIME);
                }
                continue;
            }

            lastRequestNanos = now;
            if (maxTokensPerMinute > 0) {
                reservations.addLast(new Reservation(now, estimatedTokens));
                reservedTokens += estimatedTokens;
            }
            return;
        }
    }

    private void ensureWaitFitsRun(UUID runId, long waitNanos) {
        if (budgetManager == null) {
            return;
        }
        Optional<Duration> remaining = budgetManager.remainingTime(runId);
        if (remaining.isPresent()
                && (remaining.get().isZero() || waitNanos >= remaining.get().toNanos())) {
            throw new RunBudgetLimitException(RunBudgetLimitException.Limit.TIME);
        }
    }

    private void expireOldReservations(long now) {
        while (!reservations.isEmpty() && now - reservations.peekFirst().startedNanos() >= WINDOW_NANOS) {
            reservedTokens -= reservations.removeFirst().tokens();
        }
    }

    private record Reservation(long startedNanos, long tokens) {
    }
}
