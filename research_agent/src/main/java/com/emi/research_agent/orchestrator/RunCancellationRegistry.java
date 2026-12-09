package com.emi.research_agent.orchestrator;

import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A registry to track cancelled research runs. It allows adding, removing, and checking the cancellation status of runs by their UUIDs. If a run is cancelled, an exception is thrown when checked.
 */
@Component
public class RunCancellationRegistry {
    private final Set<UUID> cancelledRuns = ConcurrentHashMap.newKeySet();

    public void cancel(UUID runId) {
        cancelledRuns.add(runId);
    }

    public void clear(UUID runId) {
        cancelledRuns.remove(runId);
    }

    public boolean isCancelled(UUID runId) {
        return cancelledRuns.contains(runId);
    }

    public void check(UUID runId) {
        if (isCancelled(runId)) {
            throw new RunCancelledException(runId);
        }
    }

    public static final class RunCancelledException extends RuntimeException {
        public RunCancelledException(UUID runId) {
            super("Run " + runId + " was cancelled");
        }
    }
}
