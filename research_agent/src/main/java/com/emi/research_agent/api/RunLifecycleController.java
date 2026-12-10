package com.emi.research_agent.api;

import com.emi.research_agent.orchestrator.ResearchRunService;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.UUID;
import java.util.concurrent.ExecutorService;

@RestController
@RequestMapping("/api/runs")
@RequiredArgsConstructor
public class RunLifecycleController {
    private final ResearchRunService researchRunService;
    private final ExecutorService researchRunExecutor;

    @PostMapping("/{runId}/resume")
    @Operation(summary = "Resume a paused research run")
    public ResponseEntity<Void> resume(@PathVariable UUID runId) {
        researchRunService.prepareResume(runId);
        researchRunExecutor.execute(() -> researchRunService.executeCreated(runId));
        var location = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/runs/{runId}")
                .buildAndExpand(runId)
                .toUri();
        return ResponseEntity.accepted().header(HttpHeaders.LOCATION, location.toString()).build();
    }

    @PostMapping("/{runId}/cancel")
    @Operation(summary = "Cancel a research run")
    public ResponseEntity<Void> cancel(@PathVariable UUID runId) {
        researchRunService.cancel(runId);
        return ResponseEntity.accepted().build();
    }
}
