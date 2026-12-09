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
@Table(name = "trace_events")
public class TraceEventEntity {
    @Id
    @Column(name = "event_id", nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private RunEntity run;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(name = "tool", nullable = false, length = 128)
    private String tool;

    @Column(name = "input_json", nullable = false, columnDefinition = "TEXT")
    private String inputJson;

    @Column(name = "output_json", nullable = false, columnDefinition = "TEXT")
    private String outputJson;

    @Column(name = "input_tokens", nullable = false)
    private long inputTokens;

    @Column(name = "output_tokens", nullable = false)
    private long outputTokens;

    @Column(name = "latency_ms", nullable = false)
    private long latencyMs;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "error", columnDefinition = "TEXT")
    private String error;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TraceEventEntity() {
    }

    public TraceEventEntity(ResearchStore.TraceEventRecord event, RunEntity run) {
        this.id = event.id();
        this.run = run;
        this.eventType = event.eventType();
        this.tool = event.tool();
        this.inputJson = event.inputJson();
        this.outputJson = event.outputJson();
        this.inputTokens = event.inputTokens();
        this.outputTokens = event.outputTokens();
        this.latencyMs = event.latencyMs();
        this.status = event.status();
        this.error = event.error();
        this.createdAt = event.createdAt();
    }

    public ResearchStore.TraceEventRecord toRecord() {
        return new ResearchStore.TraceEventRecord(
                id,
                run.getId(),
                eventType,
                tool,
                inputJson,
                outputJson,
                inputTokens,
                outputTokens,
                latencyMs,
                status,
                error,
                createdAt);
    }
}
