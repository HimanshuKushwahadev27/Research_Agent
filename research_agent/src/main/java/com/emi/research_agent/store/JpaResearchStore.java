package com.emi.research_agent.store;

import com.emi.research_agent.store.entity.ClaimEntity;
import com.emi.research_agent.store.entity.PageEntity;
import com.emi.research_agent.store.entity.RunEntity;
import com.emi.research_agent.store.entity.StepEntity;
import com.emi.research_agent.store.entity.TraceEventEntity;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.store.repository.ClaimEntityRepository;
import com.emi.research_agent.store.repository.PageEntityRepository;
import com.emi.research_agent.store.repository.RunEntityRepository;
import com.emi.research_agent.store.repository.StepEntityRepository;
import com.emi.research_agent.store.repository.TraceEventEntityRepository;

import lombok.RequiredArgsConstructor;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
@RequiredArgsConstructor 
public class JpaResearchStore implements ResearchStore {
    private final RunEntityRepository runRepository;
    private final StepEntityRepository stepRepository;
    private final PageEntityRepository pageRepository;
    private final ClaimEntityRepository claimRepository;
    private final TraceEventEntityRepository traceEventRepository;


    @Override
    public void createRun(RunRecord run) {
        runRepository.save(new RunEntity(run));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<RunRecord> findRun(UUID runId) {
        return runRepository.findById(runId).map(RunEntity::toRecord);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RunRecord> findRecentRuns(int limit) {
        return runRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(0, limit)).stream()
                .map(RunEntity::toRecord)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<RunRecord> findRunsByStates(List<RunState> states) {
        return runRepository.findAllByStateIn(states).stream()
                .map(RunEntity::toRecord)
                .toList();
    }

    @Override
    public boolean updateRunState(UUID runId, RunState state, Instant updatedAt) {
        return runRepository.findById(runId)
                .map(run -> {
                    run.updateState(state, updatedAt);
                    runRepository.save(run);
                    return true;
                })
                .orElse(false);
    }

    @Override
    public boolean updateRunOutcome(
            UUID runId,
            com.emi.research_agent.assemble.Brief.Status status,
            RunState state,
            Instant updatedAt
    ) {
        return updateRunOutcome(runId, status, state, updatedAt, null);
    }

    @Override
    public boolean updateRunOutcome(
            UUID runId,
            com.emi.research_agent.assemble.Brief.Status status,
            RunState state,
            Instant updatedAt,
            String error
    ) {
        return runRepository.findById(runId)
                .map(run -> {
                    run.updateOutcome(status, state, updatedAt, error);
                    runRepository.save(run);
                    return true;
                })
                .orElse(false);
    }

    @Override
    public void saveStep(StepRecord step) {
        var run = runRepository.getReferenceById(step.runId());
        stepRepository.save(new StepEntity(step, run));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<StepRecord> findStep(UUID runId, String stepKey) {
        return stepRepository.findByRun_IdAndStepKey(runId, stepKey).map(StepEntity::toRecord);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<StepRecord> findLatestStepByType(UUID runId, String stepType) {
        return stepRepository.findAllByRun_IdAndStepTypeOrderByUpdatedAtDesc(runId, stepType).stream()
                .findFirst()
                .map(StepEntity::toRecord);
    }

    @Override
    public void savePage(PageRecord page) {
        var run = runRepository.getReferenceById(page.runId());
        pageRepository.save(new PageEntity(page, run));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PageRecord> findPage(UUID runId, String urlHash) {
        return pageRepository.findByRun_IdAndUrlHash(runId, urlHash).map(PageEntity::toRecord);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PageRecord> findPagesByRunAndUrl(UUID runId, String url) {
        return pageRepository.findAllByRun_IdAndUrlOrderByRetrievedAtDesc(runId, url).stream()
                .map(PageEntity::toRecord)
                .toList();
    }

    @Override
    public void saveClaim(ClaimRecord claim) {
        var run = runRepository.getReferenceById(claim.runId());
        claimRepository.save(new ClaimEntity(claim, run));
    }

    @Override
    public void saveTraceEvent(TraceEventRecord event) {
        var run = runRepository.getReferenceById(event.runId());
        traceEventRepository.save(new TraceEventEntity(event, run));
    }

    @Override
    @Transactional(readOnly = true)
    public List<TraceEventRecord> findTraceEvents(UUID runId) {
        return traceEventRepository.findAllByRun_IdOrderByCreatedAtAsc(runId).stream()
                .map(TraceEventEntity::toRecord)
                .toList();
    }
}
