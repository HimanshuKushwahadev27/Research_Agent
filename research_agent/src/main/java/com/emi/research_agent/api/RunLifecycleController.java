package com.emi.research_agent.api;

import com.emi.research_agent.orchestrator.ResearchRunResult;
import com.emi.research_agent.orchestrator.ResearchRunService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@RestController
@RequestMapping("/api/runs")
@RequiredArgsConstructor
public class RunLifecycleController {
    private final ResearchRunService researchRunService;

    @PostMapping("/{runId}/resume")
    public ResearchRunResult resume(@PathVariable UUID runId) {
        try {
            return researchRunService.resume(runId);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, exception.getMessage(), exception);
        }
    }

    @PostMapping("/{runId}/cancel")
    public ResponseEntity<Void> cancel(@PathVariable UUID runId) {
        try {
            if (!researchRunService.cancel(runId)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Research run does not exist: " + runId);
            }
        } catch (IllegalStateException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, exception.getMessage(), exception);
        }
        return ResponseEntity.accepted().build();
    }
}
