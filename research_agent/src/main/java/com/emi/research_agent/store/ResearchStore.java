package com.emi.research_agent.store;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.orchestrator.RunState;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persists research runs and their checkpoints, fetched pages, claims, and trace events.
 */
public interface ResearchStore {
    void createRun(RunRecord run);

    Optional<RunRecord> findRun(UUID runId);

    default List<RunRecord> findRecentRuns(int limit) {
        return List.of();
    }

    List<RunRecord> findRunsByStates(List<RunState> states);

    boolean updateRunState(UUID runId, RunState state, Instant updatedAt);

    boolean updateRunOutcome(UUID runId, Brief.Status status, RunState state, Instant updatedAt);

    default boolean updateRunOutcome(
            UUID runId,
            Brief.Status status,
            RunState state,
            Instant updatedAt,
            String error
    ) {
        return updateRunOutcome(runId, status, state, updatedAt);
    }

    void saveStep(StepRecord step);

    Optional<StepRecord> findStep(UUID runId, String stepKey);

    default Optional<StepRecord> findLatestStepByType(UUID runId, String stepType) {
        return Optional.empty();
    }

    void savePage(PageRecord page);

    Optional<PageRecord> findPage(UUID runId, String urlHash);

    List<PageRecord> findPagesByRunAndUrl(UUID runId, String url);

    void saveClaim(ClaimRecord claim);

    void saveTraceEvent(TraceEventRecord event);

    List<TraceEventRecord> findTraceEvents(UUID runId);

    record RunRecord(
            UUID id,
            String companyInputJson,
            String runRequestJson,
            Brief.Status status,
            RunState state,
            Instant createdAt,
            Instant updatedAt,
            String error
    ) {
        public RunRecord(
                UUID id,
                String companyInputJson,
                String runRequestJson,
                Brief.Status status,
                RunState state,
                Instant createdAt,
                Instant updatedAt
        ) {
            this(id, companyInputJson, runRequestJson, status, state, createdAt, updatedAt, null);
        }

        public RunRecord(
                UUID id,
                String companyInputJson,
                Brief.Status status,
                RunState state,
                Instant createdAt,
                Instant updatedAt
        ) {
            this(id, companyInputJson, "{}", status, state, createdAt, updatedAt, null);
        }
    }

    record StepRecord(
            UUID id,
            UUID runId,
            String stepKey,
            String stepType,
            String inputHash,
            String outputJson,
            String status,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    record PageRecord(
            UUID id,
            UUID runId,
            String urlHash,
            String url,
            String title,
            String pageText,
            LocalDate publishedDate,
            Instant retrievedAt
    ) {
    }

    record ClaimRecord(
            UUID id,
            UUID runId,
            String sectionKey,
            String claimJson,
            Instant createdAt
    ) {
    }

    record TraceEventRecord(
            UUID id,
            UUID runId,
            String eventType,
            String tool,
            String inputJson,
            String outputJson,
            long inputTokens,
            long outputTokens,
            long latencyMs,
            String status,
            String error,
            Instant createdAt
    ) {
    }
}
