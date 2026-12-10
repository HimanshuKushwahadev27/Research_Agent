package com.emi.research_agent.api;

import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.RunStateConflictException;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

/** Creates runs and exposes their persisted status and brief. */
@RestController
@RequestMapping("/api/runs")
@RequiredArgsConstructor
@Validated
public class RunApiController {
    private final ResearchRunService researchRunService;
    private final RunBudgetProperties budgetProperties;
    private final ExecutorService researchRunExecutor;

    @PostMapping
    @Operation(summary = "Create a research run")
    public ResponseEntity<RunView> create(@Valid @RequestBody RunRequest request) {
        var run = researchRunService.create(request.toResearchRunRequest(budgetProperties));
        researchRunExecutor.execute(() -> researchRunService.executeCreated(run.id()));
        var location = ServletUriComponentsBuilder.fromCurrentRequest()
                .path("/{runId}")
                .buildAndExpand(run.id())
                .toUri();
        return ResponseEntity.accepted()
                .location(location)
                .body(RunView.from(researchRunService.status(run.id())));
    }

    @GetMapping
    @Operation(summary = "List recent research runs")
    public List<RunView> list(@RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
        if (limit < 1 || limit > 100) {
            throw new com.emi.research_agent.orchestrator.InvalidRunInputException(
                    "limit must be between 1 and 100");
        }
        return researchRunService.recentStatuses(limit).stream().map(RunView::from).toList();
    }

    @GetMapping("/defaults")
    @Operation(summary = "Get default run limits")
    public com.emi.research_agent.assemble.Brief.Limits defaults() {
        return budgetProperties.defaultLimits();
    }

    @GetMapping("/{runId}")
    @Operation(summary = "Get run status and usage")
    public RunView get(@PathVariable UUID runId) {
        return RunView.from(researchRunService.status(runId));
    }

    @GetMapping(value = "/{runId}/brief.md", produces = "text/markdown")
    @Operation(summary = "Get the stored Markdown brief")
    public ResponseEntity<String> markdown(@PathVariable UUID runId) {
        BriefAssemblyResult assembly = requireBrief(runId);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/markdown"))
                .body(assembly.markdown());
    }

    @GetMapping(value = "/{runId}/brief.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Get the stored JSON brief")
    public ResponseEntity<String> json(@PathVariable UUID runId) {
        BriefAssemblyResult assembly = requireBrief(runId);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(assembly.json());
    }

    @PostMapping("/{runId}/clarify")
    @Operation(summary = "Choose a company identity candidate")
    public ResponseEntity<RunView> clarify(
            @PathVariable UUID runId,
            @Valid @RequestBody ChooseCandidateRequest request
    ) {
        researchRunService.clarify(runId, request.candidateId());
        researchRunExecutor.execute(() -> researchRunService.executeCreated(runId));
        var location = ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/runs/{runId}")
                .buildAndExpand(runId)
                .toUri();
        return ResponseEntity.accepted()
                .header(HttpHeaders.LOCATION, location.toString())
                .body(RunView.from(researchRunService.status(runId)));
    }

    private BriefAssemblyResult requireBrief(UUID runId) {
        return researchRunService.brief(runId)
                .orElseThrow(() -> new RunStateConflictException("The run does not have a brief yet"));
    }

    public record ChooseCandidateRequest(
            @jakarta.validation.constraints.NotBlank String candidateId
    ) {
    }
}
