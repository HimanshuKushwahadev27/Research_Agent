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
import com.emi.research_agent.extract.ClaimExtractionResult;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.identify.CompanyIdentificationService;
import com.emi.research_agent.research.ResearchLoopRequest;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.research.ResearchLoopService;
import com.emi.research_agent.research.ResearchProgressEvent;
import com.emi.research_agent.research.ResearchProgressPublisher;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.verify.ClaimVerificationService;
import com.emi.research_agent.verify.ClaimVerificationResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;



/**
 * Service for managing research runs 
 */
@Service
@RequiredArgsConstructor
@Slf4j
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
    private final ResearchProgressPublisher progressPublisher;
    private final SecretRedactor secretRedactor;

    public ResearchRunResult start(ResearchRunRequest request) {
        ResearchStore.RunRecord run = create(request);
        return execute(run.id(), withDefaults(request));
    }

    private CompanyIdentificationResult resolveIdentity(
            ResearchRunRequest request,
            CompanyIdentificationResult identity
    ) {
        List<CompanyIdentificationResult.Identity> candidates = identityCandidates(identity);
        String websiteDomain = normalizedDomain(request.companyInput().website());
        if (!websiteDomain.isBlank()) {
            Optional<CompanyIdentificationResult.Identity> websiteMatch = candidates.stream()
                    .filter(candidate -> candidateDomain(candidate).equals(websiteDomain))
                    .findFirst();
            if (websiteMatch.isPresent()) {
                return resolvedWithAlternatives(
                        websiteMatch.get(), candidates,
                        "Selected the candidate matching the supplied website.");
            }
        }

        if (!request.nonInteractive()
                && hasNoIdentityHints(request.companyInput())
                && distinctCandidateDomains(candidates) >= 2) {
            return new CompanyIdentificationResult(
                    CompanyIdentificationResult.Status.NEEDS_CLARIFICATION,
                    null,
                    candidates,
                    "Multiple plausible candidates with different domains match the company name.");
        }

        if (request.nonInteractive()) {
            if (identity.status() == CompanyIdentificationResult.Status.NEEDS_CLARIFICATION
                    && !candidates.isEmpty()) {
                return resolvedWithAlternatives(
                        candidates.getFirst(),
                        candidates,
                        "Selected the highest-ranked candidate in non-interactive mode.");
            }
            if (identity.status() == CompanyIdentificationResult.Status.RESOLVED
                    && identity.resolvedEntity() != null) {
                return resolvedWithAlternatives(
                        identity.resolvedEntity(),
                        candidates,
                        "Selected the best-supported candidate in non-interactive mode.");
            }
        }

        if (identity.status() == CompanyIdentificationResult.Status.NEEDS_CLARIFICATION
                && !candidates.equals(identity.candidates())) {
            return new CompanyIdentificationResult(
                    identity.status(), null, candidates, identity.explanation());
        }
        return identity;
    }

    private List<CompanyIdentificationResult.Identity> identityCandidates(
            CompanyIdentificationResult identity
    ) {
        Map<String, CompanyIdentificationResult.Identity> candidates = new LinkedHashMap<>();
        for (CompanyIdentificationResult.Identity candidate : identity.candidates()) {
            candidates.putIfAbsent(candidateKey(candidate), candidate);
        }
        if (identity.resolvedEntity() != null) {
            candidates.putIfAbsent(candidateKey(identity.resolvedEntity()), identity.resolvedEntity());
        }
        return List.copyOf(candidates.values());
    }

    private String candidateKey(CompanyIdentificationResult.Identity candidate) {
        String domain = candidateDomain(candidate);
        return domain.isBlank()
                ? "name:" + candidate.canonicalName().strip().toLowerCase(Locale.ROOT)
                : "domain:" + domain;
    }

    private long distinctCandidateDomains(List<CompanyIdentificationResult.Identity> candidates) {
        return candidates.stream()
                .map(this::candidateDomain)
                .filter(domain -> !domain.isBlank())
                .distinct()
                .count();
    }

    private String candidateDomain(CompanyIdentificationResult.Identity candidate) {
        String domain = normalizedDomain(candidate.domain());
        if (!domain.isBlank()) {
            return domain;
        }
        return candidate.evidence().stream()
                .map(CompanyIdentificationResult.Evidence::url)
                .map(this::normalizedDomain)
                .filter(value -> !value.isBlank())
                .findFirst()
                .orElse("");
    }

    private String normalizedDomain(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            String uriValue = value.contains("://") ? value : "https://" + value;
            String host = URI.create(uriValue).getHost();
            if (host == null) {
                return "";
            }
            host = host.toLowerCase(Locale.ROOT);
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (IllegalArgumentException exception) {
            return "";
        }
    }

    private boolean hasNoIdentityHints(Brief.CompanyInput input) {
        return (input.website() == null || input.website().isBlank())
                && (input.country() == null || input.country().isBlank());
    }

    private CompanyIdentificationResult resolvedWithAlternatives(
            CompanyIdentificationResult.Identity selected,
            List<CompanyIdentificationResult.Identity> candidates,
            String reason
    ) {
        String selectedDomain = candidateDomain(selected);
        String alternatives = candidates.stream()
                .filter(candidate -> !candidateDomain(candidate).equals(selectedDomain))
                .map(candidate -> candidate.domain() != null && !candidate.domain().isBlank()
                        ? candidate.canonicalName() + " (" + candidate.domain() + ")"
                        : candidate.canonicalName())
                .distinct()
                .collect(java.util.stream.Collectors.joining(", "));
        String selectedReason = selected.selectionReason();
        String explanation = reason + " " + selected.canonicalName()
                + (alternatives.isBlank() ? "." : ". Alternatives considered: " + alternatives + ".");
        if (!alternatives.isBlank()) {
            selectedReason += " Alternatives considered: " + alternatives + ".";
        }
        CompanyIdentificationResult.Identity selectedWithAlternatives =
                new CompanyIdentificationResult.Identity(
                        selected.canonicalName(),
                        selected.domain(),
                        selected.country(),
                        selectedReason,
                        selected.evidence());
        return new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                selectedWithAlternatives,
                List.of(),
                explanation);
    }

    public ResearchStore.RunRecord create(ResearchRunRequest request) {
        request = withDefaults(request);
        UUID runId = UUID.randomUUID();
        Instant now = clock.instant();
        cancellationRegistry.clear(runId);
        String requestJson = writeJson(request);
        ResearchStore.RunRecord run = new ResearchStore.RunRecord(
                runId,
                writeJson(request.companyInput()),
                requestJson,
                Brief.Status.PARTIAL,
                RunState.CREATED,
                now,
                now,
                null);
        researchStore.createRun(run);
        return run;
    }

    public void executeCreated(UUID runId) {
        ResearchStore.RunRecord run = requireRun(runId);
        if (run.state() == RunState.CANCELLED) {
            return;
        }
        if (run.state() != RunState.CREATED && run.state() != RunState.INTERRUPTED) {
            throw new RunStateConflictException("The run is not ready to execute");
        }
        ResearchRunRequest request = withDefaults(readJson(run.runRequestJson(), ResearchRunRequest.class));
        cancellationRegistry.clear(runId);
        try {
            execute(runId, request);
        } catch (RuntimeException exception) {
            log.error("Asynchronous research run {} failed: {}", runId, secretRedactor.redact(exception.getMessage()));
        }
    }

    public ResearchRunResult resume(UUID runId) {
        ResearchStore.RunRecord run = requireRun(runId);
        validateResumable(run);
        ResearchRunRequest request = withDefaults(readJson(run.runRequestJson(), ResearchRunRequest.class));
        cancellationRegistry.clear(runId);
        return execute(runId, request);
    }

    public void prepareResume(UUID runId) {
        ResearchStore.RunRecord run = requireRun(runId);
        validateResumable(run);
        if (!researchStore.updateRunState(runId, RunState.INTERRUPTED, clock.instant())) {
            throw new RunNotFoundException("Research run does not exist: " + runId);
        }
        cancellationRegistry.clear(runId);
    }

    public boolean cancel(UUID runId) {
        ResearchStore.RunRecord run = requireRun(runId);
        if (run.state() == RunState.COMPLETED || run.state() == RunState.NOT_FOUND
                || run.state() == RunState.CANCELLED) {
            throw new RunStateConflictException("A terminal run cannot be cancelled");
        }
        cancellationRegistry.cancel(runId);
        boolean updated = researchStore.updateRunOutcome(
                runId, Brief.Status.PARTIAL, RunState.CANCELLED, clock.instant(), null);
        if (!updated) {
            cancellationRegistry.clear(runId);
            throw new RunNotFoundException("Research run does not exist: " + runId);
        }
        publishDone(runId, RunState.CANCELLED);
        return updated;
    }

    public void clarify(UUID runId, String candidateId) {
        ResearchStore.RunRecord run = requireRun(runId);
        if (run.state() != RunState.AWAITING_USER) {
            throw new RunStateConflictException("Only runs awaiting clarification can be clarified");
        }
        ResearchStore.StepRecord step = researchStore.findLatestStepByType(runId, IDENTIFICATION_STEP)
                .orElseThrow(() -> new RunStateConflictException("The run has no saved clarification candidates"));
        CompanyIdentificationResult identity = readJson(step.outputJson(), CompanyIdentificationResult.class);
        if (identity.status() != CompanyIdentificationResult.Status.NEEDS_CLARIFICATION) {
            throw new RunStateConflictException("The run has no pending clarification");
        }
        int selectedIndex = candidateIndex(candidateId, identity.candidates().size());
        CompanyIdentificationResult.Identity selected = identity.candidates().get(selectedIndex);
        var resolved = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                selected,
                List.of(),
                "Selected by the user: " + selected.canonicalName());
        researchStore.saveStep(new ResearchStore.StepRecord(
                step.id(), step.runId(), step.stepKey(), step.stepType(), step.inputHash(),
                writeJson(resolved), step.status(), step.createdAt(), clock.instant()));
        if (!researchStore.updateRunOutcome(
                runId, Brief.Status.PARTIAL, RunState.INTERRUPTED, clock.instant(), null)) {
            throw new RunNotFoundException("Research run does not exist: " + runId);
        }
    }

    public ResearchRunStatus status(UUID runId) {
        ResearchStore.RunRecord run = requireRun(runId);
        ResearchRunRequest request = withDefaults(readJson(run.runRequestJson(), ResearchRunRequest.class));
        CompanyIdentificationResult identity = findStepResult(
                runId, IDENTIFICATION_STEP, CompanyIdentificationResult.class).orElse(null);
        BriefAssemblyResult assembly = findStepResult(runId, ASSEMBLY_STEP, BriefAssemblyResult.class).orElse(null);
        ResearchLoopResult research = findStepResult(runId, RESEARCH_STEP, ResearchLoopResult.class).orElse(null);
        if (run.state() != RunState.CREATED && !isActive(run.state())) {
            budgetManager.beginRun(runId, request.limits());
            budgetManager.restoreCharges(runId, restoredCharges(runId));
            budgetManager.setPhase(runId, BudgetManager.Phase.FINALIZATION);
        }
        List<com.emi.research_agent.plan.ResearchPlan.Question> unanswered = research == null
                ? List.of()
                : research.questions().stream()
                        .filter(question -> question.status()
                                != com.emi.research_agent.plan.ResearchPlan.Status.ANSWERED)
                        .toList();
        String reason = run.error() != null ? run.error()
                : assembly != null ? assembly.explanation()
                : identity != null ? identity.explanation() : null;
        return new ResearchRunStatus(
                run,
                request.companyInput(),
                request.limits(),
                identity,
                assembly,
                runUsage(runId, run.createdAt()),
                unanswered,
                reason);
    }

    public List<ResearchRunStatus> recentStatuses(int limit) {
        return researchStore.findRecentRuns(limit).stream().map(run -> status(run.id())).toList();
    }

    public Optional<BriefAssemblyResult> brief(UUID runId) {
        requireRun(runId);
        return findStepResult(runId, ASSEMBLY_STEP, BriefAssemblyResult.class)
                .filter(assembly -> assembly.brief() != null);
    }

    private ResearchStore.RunRecord requireRun(UUID runId) {
        return researchStore.findRun(runId)
                .orElseThrow(() -> new RunNotFoundException("Research run does not exist: " + runId));
    }

    private void validateResumable(ResearchStore.RunRecord run) {
        if (run.state() != RunState.INTERRUPTED && run.state() != RunState.PARTIAL
                && run.state() != RunState.FAILED) {
            throw new RunStateConflictException("Only interrupted, partial, or failed runs can be resumed");
        }
    }

    private int candidateIndex(String candidateId, int candidateCount) {
        if (candidateId == null || !candidateId.startsWith("candidate-")) {
            throw new InvalidRunInputException("chosen candidate id is invalid");
        }
        try {
            int index = Integer.parseInt(candidateId.substring("candidate-".length())) - 1;
            if (index < 0 || index >= candidateCount) {
                throw new InvalidRunInputException("chosen candidate id is invalid");
            }
            return index;
        } catch (NumberFormatException exception) {
            throw new InvalidRunInputException("chosen candidate id is invalid", exception);
        }
    }

    private boolean isActive(RunState state) {
        return switch (state) {
            case IDENTIFYING, PLANNING, RESEARCHING, VERIFYING, ASSEMBLING -> true;
            default -> false;
        };
    }

    private <T> Optional<T> findStepResult(UUID runId, String stepType, Class<T> resultType) {
        return researchStore.findLatestStepByType(runId, stepType)
                .map(step -> readJson(step.outputJson(), resultType));
    }

    private ResearchRunRequest withDefaults(ResearchRunRequest request) {
        return request.limits() == null
                ? new ResearchRunRequest(request.companyInput(), budgetProperties.defaultLimits(),
                        request.nonInteractive())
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
            budgetManager.setPhase(runId, BudgetManager.Phase.IDENTIFY);
            CompanyIdentificationResult identity = stage(
                    runId, IDENTIFICATION_STEP, RunState.IDENTIFYING, request,
                    CompanyIdentificationResult.class,
                    () -> resolveIdentity(
                            request,
                            identificationService.identify(runId, request.companyInput())));
            if (identity.status() != CompanyIdentificationResult.Status.RESOLVED) {
                String stopReason = partialReason(runId, null);
                String reason = stopReason == null ? identity.explanation() : stopReason;
                BriefAssemblyResult unresolved = new BriefAssemblyResult(
                        unresolvedStatus(identity.status()), null, null, null, reason);
                RunState terminal = switch (identity.status()) {
                    case NOT_FOUND -> RunState.NOT_FOUND;
                    case NEEDS_CLARIFICATION -> RunState.AWAITING_USER;
                    case UNAVAILABLE -> RunState.PARTIAL;
                    case RESOLVED -> throw new IllegalStateException("resolved identity is not unresolved");
                };
                if (stopReason != null) {
                    terminal = RunState.PARTIAL;
                }
                finish(runId, briefStatus(unresolved.status()), terminal, reason);
                publishDone(runId, terminal);
                return result(runId, terminal, unresolved, runStartedAt, reason, null);
            }

            budgetManager.setPhase(runId, BudgetManager.Phase.RESEARCH);
            research = stage(
                    runId, RESEARCH_STEP, RunState.RESEARCHING, request,
                    ResearchLoopResult.class,
                    () -> researchLoopService.research(new ResearchLoopRequest(
                            runId, identity.resolvedEntity(), request.limits())));
            ResearchLoopResult completedResearch = research;
            budgetManager.setPhase(runId, BudgetManager.Phase.EXTRACTION);
            var extraction = stage(
                    runId, EXTRACTION_STEP, RunState.VERIFYING, completedResearch,
                    com.emi.research_agent.extract.ClaimExtractionResult.class,
                    () -> extractionService.extract(runId, completedResearch));
            budgetManager.setPhase(runId, BudgetManager.Phase.FINALIZATION);
            var verification = stage(
                    runId, VERIFICATION_STEP, RunState.VERIFYING, extraction,
                    com.emi.research_agent.verify.ClaimVerificationResult.class,
                    () -> verificationService.verify(runId, extraction));

            budgetManager.setPhase(runId, BudgetManager.Phase.ASSEMBLY);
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
            String reason = partialReason(runId, completedResearch);
            Brief.Status storedBriefStatus = reason == null
                    ? briefStatus(assembly.status())
                    : Brief.Status.PARTIAL;
            if (reason != null) {
                terminal = RunState.PARTIAL;
            }
            finish(runId, storedBriefStatus, terminal, reason);
            publishDone(runId, terminal);
            return result(runId, terminal, assembly, runStartedAt,
                    reason == null ? assembly.explanation() : reason, completedResearch);
        } catch (RunCancellationRegistry.RunCancelledException exception) {
            BriefAssemblyResult cancelled = new BriefAssemblyResult(
                    BriefAssemblyResult.Status.UNAVAILABLE, null, null, null, exception.getMessage());
            finish(runId, Brief.Status.PARTIAL, RunState.CANCELLED, exception.getMessage());
            return result(runId, RunState.CANCELLED, cancelled, runStartedAt, exception.getMessage(), research);
        } catch (RuntimeException exception) {
            finish(runId, Brief.Status.PARTIAL, RunState.FAILED, "Run failed due to an internal error.");
            publishDone(runId, RunState.FAILED);
            throw exception;
        }
    }

    private void publishDone(UUID runId, RunState state) {
        progressPublisher.publish(new ResearchProgressEvent(
                runId,
                "RUN_DONE",
                0,
                null,
                "Run finished with status " + state.name() + ".",
                clock.instant()));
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
            BudgetManager.CallUsage callUsage = budgetManager.callUsage(runId, phaseForStage(stepType));
            log.info("Run stage metrics run={} stage={} elapsedMs=0 llmCallsUsed={} "
                            + "llmCallsRemaining={} checkpoint=reused",
                    runId, stepType, callUsage.used(), callUsage.remaining());
            return readJson(saved.get().outputJson(), resultType);
        }
        long startedNanos = System.nanoTime();
        int traceEventsBefore = researchStore.findTraceEvents(runId).size();
        T output;
        try {
            output = operation.get();
        } catch (RuntimeException exception) {
            logStageMetrics(runId, stepType, startedNanos, traceEventsBefore, "failed");
            throw exception;
        }
        boolean saveCheckpoint = shouldCheckpoint(stepType, output);
        logStageMetrics(runId, stepType, startedNanos, traceEventsBefore,
                saveCheckpoint ? "created" : "not-saved-after-failure");
        if (!saveCheckpoint) {
            return output;
        }
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(), runId, stepKey, stepType, inputHash,
                writeJson(output), "COMPLETED", now, now));
        return output;
    }

    private void logStageMetrics(
            UUID runId,
            String stepType,
            long startedNanos,
            int traceEventsBefore,
            String checkpointStatus
    ) {
        int traceEvents = Math.max(0, researchStore.findTraceEvents(runId).size() - traceEventsBefore);
        BudgetManager.CallUsage callUsage = budgetManager.callUsage(runId, phaseForStage(stepType));
        log.info("Run stage metrics run={} stage={} elapsedMs={} traceEvents={} llmCallsUsed={} "
                        + "llmCallsRemaining={} checkpoint={}",
                runId,
                stepType,
                java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos),
                traceEvents,
                callUsage.used(),
                callUsage.remaining(),
                checkpointStatus);
    }

    private boolean shouldCheckpoint(String stepType, Object output) {
        if (IDENTIFICATION_STEP.equals(stepType)
                && output instanceof CompanyIdentificationResult identity) {
            return identity.status() != CompanyIdentificationResult.Status.UNAVAILABLE;
        }
        if (RESEARCH_STEP.equals(stepType) && output instanceof ResearchLoopResult researchResult) {
            return researchResult.providerFailures() == 0
                    && researchResult.stopReason() != ResearchLoopResult.StopReason.CALL_BUDGET
                    && researchResult.stopReason()
                            != ResearchLoopResult.StopReason.PROVIDER_DAILY_QUOTA_EXHAUSTED;
        }
        if (EXTRACTION_STEP.equals(stepType) && output instanceof ClaimExtractionResult extraction) {
            return extraction.modelFailures() == 0;
        }
        if (VERIFICATION_STEP.equals(stepType) && output instanceof ClaimVerificationResult verification) {
            return verification.status() == ClaimVerificationResult.Status.COMPLETE
                    && verification.verificationFailures() == 0;
        }
        return true;
    }

    private BudgetManager.Phase phaseForStage(String stepType) {
        return switch (stepType) {
            case IDENTIFICATION_STEP -> BudgetManager.Phase.IDENTIFY;
            case RESEARCH_STEP -> BudgetManager.Phase.RESEARCH;
            case EXTRACTION_STEP -> BudgetManager.Phase.EXTRACTION;
            case VERIFICATION_STEP -> BudgetManager.Phase.FINALIZATION;
            case ASSEMBLY_STEP -> BudgetManager.Phase.ASSEMBLY;
            default -> throw new IllegalArgumentException("Unknown run stage: " + stepType);
        };
    }

    private String partialReason(UUID runId, ResearchLoopResult research) {
        String reason = null;
        if (budgetManager.isAnyDailyQuotaExhausted()) {
            reason = "provider daily quota exhausted";
        } else if (research != null
                && research.stopReason() == ResearchLoopResult.StopReason.PROVIDER_DAILY_QUOTA_EXHAUSTED) {
            reason = "provider daily quota exhausted";
        } else if (research != null && research.stopReason() == ResearchLoopResult.StopReason.CALL_BUDGET) {
            reason = "call budget for research reached";
        } else {
            Optional<BudgetManager.Phase> callLimitStage = budgetManager.callBudgetExceededStage(runId);
            if (callLimitStage.isPresent()) {
                String stage = switch (callLimitStage.get()) {
                    case IDENTIFY -> "identify";
                    case RESEARCH -> "research";
                    case EXTRACTION -> "extract";
                    case FINALIZATION -> "verification";
                    case ASSEMBLY -> "assembly";
                    case JUDGE -> "judge";
                };
                reason = "call budget for " + stage + " reached";
            } else if (research != null && research.providerFailures() > 0) {
                reason = "provider calls failed during research";
            }
        }
        if (research != null && research.plannerFallbackUsed()) {
            reason = reason == null
                    ? "research planner failed; used a deterministic template plan"
                    : reason + "; research planner failed and a deterministic template plan was used";
        }
        return reason;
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
            finalReason = research.stopReason() == ResearchLoopResult.StopReason.TIME_RESERVED_FOR_VERIFICATION
                    ? "Research stopped because time reserved for verification. " + reason
                    : "Research stopped at the " + research.stopReason().name().toLowerCase()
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
                || stopReason == ResearchLoopResult.StopReason.TIME_RESERVED_FOR_VERIFICATION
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
                .filter(page -> page.stream().anyMatch(event -> isSuccessfulFetchStatus(event.status())))
                .count();
        int failed = (int) pageCalls.values().stream()
                .filter(page -> page.stream().noneMatch(event -> isSuccessfulFetchStatus(event.status())))
                .count();
        long elapsedMillis = Math.max(0, clock.instant().toEpochMilli() - startedAt.toEpochMilli());
        return budgetManager.report(runId, elapsedMillis, searches, fetched, failed);
    }

    private boolean isSuccessfulFetchStatus(String status) {
        return status.equals("OK") || status.equals("SUCCESS");
    }

    private void updateState(UUID runId, RunState state) {
        if (!researchStore.updateRunState(runId, state, clock.instant())) {
            throw new IllegalStateException("Could not update run state: " + runId);
        }
    }

    private void finish(UUID runId, Brief.Status status, RunState state, String error) {
        if (!researchStore.updateRunOutcome(runId, status, state, clock.instant(), error)) {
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
