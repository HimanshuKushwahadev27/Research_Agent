package com.emi.research_agent.store.repository;

import com.emi.research_agent.store.entity.StepEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Spring Data repository for run checkpoint rows.
 */
public interface StepEntityRepository extends JpaRepository<StepEntity, UUID> {
}
