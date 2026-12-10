package com.emi.research_agent.store.repository;

import com.emi.research_agent.store.entity.RunEntity;
import com.emi.research_agent.orchestrator.RunState;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

/**
 * Spring Data repository for research run rows.
 */
public interface RunEntityRepository extends JpaRepository<RunEntity, UUID> {
    List<RunEntity> findAllByStateIn(List<RunState> states);

    List<RunEntity> findAllByOrderByCreatedAtDesc(org.springframework.data.domain.Pageable pageable);
}
