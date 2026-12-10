package com.emi.research_agent.store.entity;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.store.ResearchStore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "runs")
public class RunEntity {
    @Id
    @Column(name = "run_id", nullable = false)
    private UUID id;

    @Column(name = "company_input_json", nullable = false, columnDefinition = "TEXT")
    private String companyInputJson;

    @Column(name = "run_request_json", nullable = false, columnDefinition = "TEXT")
    private String runRequestJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private Brief.Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private RunState state;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String error;

    protected RunEntity() {
    }

    public RunEntity(ResearchStore.RunRecord run) {
        this.id = run.id();
        this.companyInputJson = run.companyInputJson();
        this.runRequestJson = run.runRequestJson();
        this.status = run.status();
        this.state = run.state();
        this.createdAt = run.createdAt();
        this.updatedAt = run.updatedAt();
        this.error = run.error();
    }

    public ResearchStore.RunRecord toRecord() {
        return new ResearchStore.RunRecord(
                id, companyInputJson, runRequestJson, status, state, createdAt, updatedAt, error);
    }

    public UUID getId() {
        return id;
    }

    public String getRunRequestJson() {
        return runRequestJson;
    }

    public void updateState(RunState state, Instant updatedAt) {
        this.state = state;
        this.updatedAt = updatedAt;
        this.error = null;
    }

    public void updateOutcome(Brief.Status status, RunState state, Instant updatedAt, String error) {
        this.status = status;
        this.state = state;
        this.updatedAt = updatedAt;
        this.error = error;
    }
}
