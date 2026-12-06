package com.emi.research_agent.store.repository;

import com.emi.research_agent.store.entity.PageEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data repository for fetched-page rows.
 */
public interface PageEntityRepository extends JpaRepository<PageEntity, UUID> {
    Optional<PageEntity> findByRun_IdAndUrlHash(UUID runId, String urlHash);
}
