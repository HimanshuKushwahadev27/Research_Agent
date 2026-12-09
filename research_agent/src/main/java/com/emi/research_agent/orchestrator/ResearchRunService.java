package com.emi.research_agent.orchestrator;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.assemble.BriefAssembler;
import com.emi.research_agent.assemble.BriefAssemblyRequest;
import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.budget.UsageCharge;
import com.emi.research_agent.extract.ClaimExtractionService;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.identify.CompanyIdentificationService;
import com.emi.research_agent.research.ResearchLoopRequest;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.research.ResearchLoopService;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.verify.ClaimVerificationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;



/**
 * Service for managing research runs 
 */
@Service
@RequiredArgsConstructor
public class ResearchRunService {
    private static final String IDENTIFICATION_STEP = "RUN_IDENTIFICATION";
    private static final String RESEARCH_STEP = "RUN_RESEARCH";
    private static final String EXTRACTION_STEP = "RUN_EXTRACTION";
    private static final String VERIFICATION_STEP = "RUN_VERIFICATION";
    private static final String ASSEMBLY_STEP = "RUN_ASSEMBLY";

    private final CompanyIdentificationService identificationService;
    private final ResearchLoopService researchLoopService;
    private final ClaimExtractionService extractionService;
    private final ClaimVerificationService verificationService;
    private final BriefAssembler briefAssembler;
    private final ResearchStore researchStore;
    private final BudgetManager budgetManager;
    private final RunBudgetProperties budgetProperties;
    private final RunCancellationRegistry cancellationRegistry;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public ResearchRunResult start(ResearchRunRequest request) {
        request = withDefaults(request);
        UUID runId = UUID.randomUUID();
        Instant now = clock.instant();
        cancellationRegistry.clear(runId);
        String requestJson = writeJson(request);
        researchStore.createRun(new ResearchStore.RunRecord(
                runId,
                writeJson(request.companyInput()),
                requestJson,
                Brief.Status.PARTIAL,
                RunState.CREATED,
                now,
                now));
        return execute(runId, request);
    }

    public ResearchRunResult resume(UUID runId) {
        ResearchStore.RunRecord run = researchStore.findRun(runId)
                .orElseThrow(() -> new IllegalArgumentException("Research run does not exist: " + runId));
        if (run.state() != RunState.INTERRUPTED && run.state() != RunState.PARTIAL
                && run.state() != RunState.FAILED) {
            throw new IllegalStateException("Only interrupted, partial, or failed runs can be resumed");
        }
        ResearchRunRequest request = withDefaults(readJson(run.runRequestJson(), ResearchRunRequest.class));
        cancellationRegistry.clear(runId);
        return execute(runId, request);
    }

    public boolean cancel(UUID runId) {
        ResearchStore.RunRecord run = researchStore.findRun(runId).orElse(null);
        if (run == null) {
            return false;
        }
        if (run.state() == RunState.COMPLETED || run.state() == RunState.NOT_FOUND
                || run.state() == RunState.CANCELLED) {
            throw new IllegalStateException("A terminal run cannot be cancelled");
        }
        cancellationRegistry.cancel(runId);
        boolean updated = researchStore.updateRunOutcome(
                runId, Brief.Status.PARTIAL, RunState.CANCELLED, clock.instant());
        if (!updated) {
            cancellationRegistry.clear(runId);
        }
        return updated;
    }

    private ResearchRunRequest withDefaults(ResearchRunRequest request) {
        return request.limits() == null
                ? new ResearchRunRequest(request.companyInput(), budgetProperties.defaultLimits())
                : request;
    }

    /**
     * Execute a research run.
     *
     * @param runId The ID of the research run to execute.
     * @param runRequest The request for the research run.
     * @return The result of the research run.
     */
    private ResearchRunResult execute(UUID runId, ResearchRunRequest runRequest) {
        ResearchRunRequest request = withDefaults(runRequest);
        Instant runStartedAt = researchStore.findRun(runId)
                .orElseThrow(() -> new IllegalStateException("Research run does not exist: " + runId))
                .createdAt();
        ResearchLoopResult research = null;
        budgetManager.beginRun(runId, request.limits());
        budgetManager.restoreCharges(runId, restoredCharges(runId));
        try {
            CompanyIdentificationResult identity = stage(
                    runId, IDENTIFICATION_STEP, RunState.IDENTIFYING, request,
                    CompanyIdentificationResult.class,
                    () -> identificationService.identify(runId, request.companyInput()));
            if (identity.status() != CompanyIdentificationResult.Status.RESOLVED) {
                BriefAssemblyResult unresolved = new BriefAssemblyResult(
                        unresolvedStatus(identity.status()), null, null, null, identity.explanation());
                RunState terminal = identity.status() == CompanyIdentificationResult.Status.NOT_FOUND
                        ? RunState.NOT_FOUND : RunState.PARTIAL;
                finish(runId, briefStatus(unresolved.status()), terminal);
                return result(runId, terminal, unresolved, runStartedAt, identity.explanation(), null);
            }

            research = stage(
                    runId, RESEARCH_STEP, RunState.RESEARCHING, request,
                    ResearchLoopResult.class,
                    () -> researchLoopService.research(new ResearchLoopRequest(
                            runId, identity.resolvedEntity(), request.limits())));
            ResearchLoopResult completedResearch = research;
            budgetManager.setPhase(runId, BudgetManager.Phase.FINALIZATION);
            var extraction = stage(
                    runId, EXTRACTION_STEP, RunState.VERIFYING, completedResearch,
                    com.emi.research_agent.extract.ClaimExtractionResult.class,
                    () -> extractionService.extract(runId, completedResearch));
            var verification = stage(
                    runId, VERIFICATION_STEP, RunState.VERIFYING, extraction,
                    com.emi.research_agent.verify.ClaimVerificationResult.class,
                    () -> verificationService.verify(runId, extraction));

            var usage = runUsage(runId, runStartedAt);
            var assemblyRequest = new BriefAssemblyRequest(
                    request.companyInput(),
                    identity,
                    completedResearch,
                    extraction,
                    verification,
                    request.limits(),
                    new Brief.Usage(
                            usage.inputTokens(),
                            usage.outputTokens(),
                            usage.estimatedCostUsd(),
                            usage.elapsedMillis() / 1000.0,
                            usage.searches(),
                            usage.pagesFetched(),
                            usage.pagesFailed()));
            BriefAssemblyResult assembly = stage(
                    runId, ASSEMBLY_STEP, RunState.ASSEMBLING, assemblyRequest,
                    BriefAssemblyResult.class,
                    () -> briefAssembler.assemble(assemblyRequest));
            RunState terminal = assembly.status() == BriefAssemblyResult.Status.COMPLETE
                    ? RunState.COMPLETED
                    : assembly.status() == BriefAssemblyResult.Status.NOT_FOUND
                            ? RunState.NOT_FOUND : RunState.PARTIAL;
            finish(runId, briefStatus(assembly.status()), terminal);
            return result(runId, terminal, assembly, runStartedAt, assembly.explanation(), completedResearch);
        } catch (RunCancellationRegistry.RunCancelledException exception) {
            BriefAssemblyResult cancelled = new BriefAssemblyResult(
                    BriefAssemblyResult.Status.UNAVAILABLE, null, null, null, exception.getMessage());
            finish(runId, Brief.Status.PARTIAL, RunState.CANCELLED);
            return result(runId, RunState.CANCELLED, cancelled, runStartedAt, exception.getMessage(), research);
        } catch (RuntimeException exception) {
            finish(runId, Brief.Status.PARTIAL, RunState.FAILED);
            throw exception;
        }
    }

    /**
     * A generic method to handle the execution of a stage in the research run process. It checks for cancellation, updates the run state, and either retrieves a saved result or executes the provided operation to generate a new result.
     */
    private <T> T stage(
            UUID runId,
            String stepType,
            RunState state,
            Object input,
            Class<T> resultType,
            Supplier<T> operation
    ) {
        cancellationRegistry.check(runId);
        updateState(runId, state);
        String inputJson = writeJson(input);
        String inputHash = sha256(inputJson);
        String stepKey = runId + ":" + stepType + ":" + inputHash;
        var saved = researchStore.findStep(runId, stepKey);
        if (saved.isPresent()) {
            return readJson(saved.get().outputJson(), resultType);
        }
        T output = operation.get();
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(), runId, stepKey, stepType, inputHash,
                writeJson(output), "COMPLETED", now, now));
        return output;
    }

    // A method to restore usage charges for a given research run. It retrieves trace events from the research store, filters for successful events with non-zero token usage, and maps them to UsageCharge objects. If any event's output JSON cannot be parsed, an exception is thrown.
    private List<UsageCharge> restoredCharges(UUID runId) {
        return researchStore.findTraceEvents(runId).stream()
                .filter(event -> event.status().equals("SUCCESS") && event.inputTokens() + event.outputTokens() > 0)
                .map(event -> {
                    try {
                        JsonNode response = objectMapper.readTree(event.outputJson());
                        String model = response.path("model").asText();
                        long inputTokens = response.path("inputTokens").asLong(event.inputTokens());
                        long outputTokens = response.path("outputTokens").asLong(event.outputTokens());
                        if (model.isBlank()) {
                            return null;
                        }
                        return new UsageCharge(
                                runId,
                                event.tool(),
                                model,
                                inputTokens,
                                outputTokens,
                                BigDecimal.ZERO,
                                event.createdAt());
                    } catch (IOException exception) {
                        throw new IllegalStateException("Could not restore usage from run trace", exception);
                    }
                })
                .filter(charge -> charge != null)
                .toList();
    }

    // A method to create a ResearchRunResult object based on the provided parameters. It calculates unanswered questions from the research result, determines the final reason for the run's outcome, and constructs a new ResearchRunResult with the relevant information.
    private ResearchRunResult result(
            UUID runId,
            RunState state,
            BriefAssemblyResult assembly,
            Instant startedAt,
            String reason,
            ResearchLoopResult research
    ) {
        List<com.emi.research_agent.plan.ResearchPlan.Question> unanswered = research == null
                ? List.of()
                : research.questions().stream()
                        .filter(question -> question.status()
                                != com.emi.research_agent.plan.ResearchPlan.Status.ANSWERED)
                        .toList();
        String finalReason = reason;
        if (research != null && isBudgetStop(research.stopReason())) {
            finalReason = "Research stopped at the " + research.stopReason().name().toLowerCase()
                    + " limit. " + reason;
        }
        return new ResearchRunResult(
                runId,
                state,
                assembly,
                runUsage(runId, startedAt),
                unanswered,
                finalReason);
    }

    private boolean isBudgetStop(ResearchLoopResult.StopReason stopReason) {
        return stopReason == ResearchLoopResult.StopReason.TIME_LIMIT
                || stopReason == ResearchLoopResult.StopReason.TOKEN_LIMIT
                || stopReason == ResearchLoopResult.StopReason.COST_LIMIT;
    }

    private RunBudgetReport runUsage(UUID runId, Instant startedAt) {
        List<ResearchStore.TraceEventRecord> events = researchStore.findTraceEvents(runId);
        int searches = (int) events.stream()
                .filter(event -> event.tool().equals("tavily-search"))
                .map(ResearchStore.TraceEventRecord::inputJson)
                .distinct()
                .count();
        Map<String, List<ResearchStore.TraceEventRecord>> pageCalls = events.stream()
                .filter(event -> event.tool().equals("page-fetch") || event.tool().equals("page-cache"))
                .collect(java.util.stream.Collectors.groupingBy(ResearchStore.TraceEventRecord::inputJson));
        int fetched = (int) pageCalls.values().stream()
                .filter(page -> page.stream().anyMatch(event -> event.status().equals("SUCCESS")))
                .count();
        int failed = (int) pageCalls.values().stream()
                .filter(page -> page.stream().noneMatch(event -> event.status().equals("SUCCESS")))
                .count();
        long elapsedMillis = Math.max(0, clock.instant().toEpochMilli() - startedAt.toEpochMilli());
        return budgetManager.report(runId, elapsedMillis, searches, fetched, failed);
    }

    private void updateState(UUID runId, RunState state) {
        if (!researchStore.updateRunState(runId, state, clock.instant())) {
            throw new IllegalStateException("Could not update run state: " + runId);
        }
    }

    private void finish(UUID runId, Brief.Status status, RunState state) {
        if (!researchStore.updateRunOutcome(runId, status, state, clock.instant())) {
            throw new IllegalStateException("Could not finish run: " + runId);
        }
    }

    private BriefAssemblyResult.Status unresolvedStatus(CompanyIdentificationResult.Status status) {
        return switch (status) {
            case NOT_FOUND -> BriefAssemblyResult.Status.NOT_FOUND;
            case NEEDS_CLARIFICATION -> BriefAssemblyResult.Status.NEEDS_CLARIFICATION;
            case UNAVAILABLE -> BriefAssemblyResult.Status.UNAVAILABLE;
            case RESOLVED -> throw new IllegalStateException("resolved identity is not unresolved");
        };
    }

    private Brief.Status briefStatus(BriefAssemblyResult.Status status) {
        return switch (status) {
            case COMPLETE -> Brief.Status.COMPLETE;
            case PARTIAL, UNAVAILABLE -> Brief.Status.PARTIAL;
            case NOT_FOUND -> Brief.Status.NOT_FOUND;
            case NEEDS_CLARIFICATION -> Brief.Status.NEEDS_CLARIFICATION;
        };
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize run data", exception);
        }
    }

    private <T> T readJson(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not restore persisted run data", exception);
        }
    }

    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
