package com.emi.research_agent.store.repository;

import com.emi.research_agent.store.entity.ClaimEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * Spring Data repository for extracted-claim rows.
 */
public interface ClaimEntityRepository extends JpaRepository<ClaimEntity, UUID> {
}
