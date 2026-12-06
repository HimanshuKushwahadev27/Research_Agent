package com.emi.research_agent.store.entity;

import com.emi.research_agent.store.ResearchStore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "claims")
public class ClaimEntity {
    @Id
    @Column(name = "claim_id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private RunEntity run;

    @Column(name = "section_key", nullable = false, length = 64)
    private String sectionKey;

    @Column(name = "claim_json", nullable = false, columnDefinition = "TEXT")
    private String claimJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ClaimEntity() {
    }

    public ClaimEntity(ResearchStore.ClaimRecord claim, RunEntity run) {
        this.id = claim.id();
        this.run = run;
        this.sectionKey = claim.sectionKey();
        this.claimJson = claim.claimJson();
        this.createdAt = claim.createdAt();
    }
}
