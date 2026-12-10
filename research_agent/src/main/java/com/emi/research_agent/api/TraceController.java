package com.emi.research_agent.api;

import com.emi.research_agent.orchestrator.RunNotFoundException;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Exports a run's stored trace with secrets redacted. */
@RestController
@RequestMapping("/api/runs")
@RequiredArgsConstructor
public class TraceController {
    private final ResearchStore researchStore;
    private final SecretRedactor secretRedactor;

    @GetMapping("/{runId}/trace")
    @Operation(summary = "Export redacted run trace")
    public List<TraceEventView> trace(@PathVariable UUID runId) {
        if (researchStore.findRun(runId).isEmpty()) {
            throw new RunNotFoundException("Research run does not exist: " + runId);
        }
        return researchStore.findTraceEvents(runId).stream()
                .map(event -> new TraceEventView(
                        event.eventType(),
                        event.tool(),
                        secretRedactor.redact(event.inputJson()),
                        secretRedactor.redact(event.outputJson()),
                        event.inputTokens(),
                        event.outputTokens(),
                        event.latencyMs(),
                        event.status(),
                        secretRedactor.redact(event.error()),
                        event.createdAt()))
                .toList();
    }
}
