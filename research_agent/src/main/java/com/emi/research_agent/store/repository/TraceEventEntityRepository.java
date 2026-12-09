package com.emi.research_agent.store.repository;

import com.emi.research_agent.store.entity.TraceEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/**
 * Spring Data repository for run trace-event rows.
 */
public interface TraceEventEntityRepository extends JpaRepository<TraceEventEntity, UUID> {
    List<TraceEventEntity> findAllByRun_IdOrderByCreatedAtAsc(UUID runId);
}
