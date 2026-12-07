package com.emi.research_agent.store.entity;

import com.emi.research_agent.store.ResearchStore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "steps", uniqueConstraints = {
        @UniqueConstraint(
                name = "uq_steps_run_type_hash",
                columnNames = {"run_id", "step_type", "input_hash"})
})
public class StepEntity {
    @Id
    @Column(name = "step_id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private RunEntity run;

    @Column(name = "step_key", nullable = false, unique = true, length = 256)
    private String stepKey;

    @Column(name = "step_type", nullable = false, length = 64)
    private String stepType;

    @Column(name = "input_hash", nullable = false, length = 128)
    private String inputHash;

    @Column(name = "output_json", nullable = false, columnDefinition = "TEXT")
    private String outputJson;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected StepEntity() {
    }

    public StepEntity(ResearchStore.StepRecord step, RunEntity run) {
        this.id = step.id();
        this.run = run;
        this.stepKey = step.stepKey();
        this.stepType = step.stepType();
        this.inputHash = step.inputHash();
        this.outputJson = step.outputJson();
        this.status = step.status();
        this.createdAt = step.createdAt();
        this.updatedAt = step.updatedAt();
    }

    public ResearchStore.StepRecord toRecord() {
        return new ResearchStore.StepRecord(
                id,
                run.getId(),
                stepKey,
                stepType,
                inputHash,
                outputJson,
                status,
                createdAt,
                updatedAt);
    }
}
