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

    List<RunRecord> findRunsByStates(List<RunState> states);

    boolean updateRunState(UUID runId, RunState state, Instant updatedAt);

    boolean updateRunOutcome(UUID runId, Brief.Status status, RunState state, Instant updatedAt);

    void saveStep(StepRecord step);

    Optional<StepRecord> findStep(UUID runId, String stepKey);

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
            Instant updatedAt
    ) {
        public RunRecord(
                UUID id,
                String companyInputJson,
                Brief.Status status,
                RunState state,
                Instant createdAt,
                Instant updatedAt
        ) {
            this(id, companyInputJson, "{}", status, state, createdAt, updatedAt);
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
