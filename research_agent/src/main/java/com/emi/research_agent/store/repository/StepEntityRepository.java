package com.emi.research_agent.store.repository;

import com.emi.research_agent.store.entity.StepEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data repository for run checkpoint rows.
 */
public interface StepEntityRepository extends JpaRepository<StepEntity, UUID> {
    Optional<StepEntity> findByRun_IdAndStepKey(UUID runId, String stepKey);

    List<StepEntity> findAllByRun_IdAndStepTypeOrderByUpdatedAtDesc(UUID runId, String stepType);
}
