package com.emi.research_agent.orchestrator;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.assemble.BriefAssembler;
import com.emi.research_agent.assemble.BriefAssemblyRequest;
import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.InMemoryBudgetManager;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.extract.ClaimExtractionResult;
import com.emi.research_agent.extract.ClaimExtractionService;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.identify.CompanyIdentificationService;
import com.emi.research_agent.research.ResearchLoopRequest;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.research.ResearchLoopService;
import com.emi.research_agent.research.ResearchProgressPublisher;
import com.emi.research_agent.plan.ResearchPlan;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.verify.ClaimVerificationResult;
import com.emi.research_agent.verify.ClaimVerificationService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ResearchRunServiceTest {
    @Test
    void countsOkFetchOutcomesAsSuccessfulPages() throws Exception {
        var store = new TestResearchStore();
        UUID runId = UUID.randomUUID();
        Instant now = Instant.parse("2026-06-01T00:00:00Z");
        Clock clock = () -> now;
        var mapper = new ObjectMapper().findAndRegisterModules();
        var request = new ResearchRunRequest(
                new Brief.CompanyInput("Example Company", null, "US"),
                new Brief.Limits(10_000, BigDecimal.ONE, 60));
        store.createRun(new ResearchStore.RunRecord(
                runId,
                mapper.writeValueAsString(request.companyInput()),
                mapper.writeValueAsString(request),
                null,
                RunState.COMPLETED,
                now,
                now));
        store.saveTraceEvent(fetchEvent(runId, "page-1", "OK", now));
        store.saveTraceEvent(fetchEvent(runId, "page-2", "HTTP_ERROR", now));
        store.saveTraceEvent(fetchEvent(runId, "page-3", "OK", now));
        var properties = new ToolClientProperties(
                null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        BudgetManager budget = spy(new InMemoryBudgetManager(properties, clock, new RunBudgetProperties()));
        var service = new ResearchRunService(
                mock(CompanyIdentificationService.class),
                mock(ResearchLoopService.class),
                mock(ClaimExtractionService.class),
                mock(ClaimVerificationService.class),
                mock(BriefAssembler.class),
                store,
                budget,
                new RunBudgetProperties(),
                new RunCancellationRegistry(),
                mapper,
                clock,
                mock(ResearchProgressPublisher.class),
                new SecretRedactor());

        var usage = service.status(runId).usage();

        assertThat(usage.pagesFetched()).isEqualTo(2);
        assertThat(usage.pagesFailed()).isEqualTo(1);
        verify(budget).setPhase(runId, BudgetManager.Phase.FINALIZATION);
    }

    @Test
    void resumesFromSavedStagesWithoutRepeatingCompletedServices() {
        var store = new TestResearchStore();
        var identification = mock(CompanyIdentificationService.class);
        var extractionService = mock(ClaimExtractionService.class);
        var verificationService = mock(ClaimVerificationService.class);
        var assemblyCalls = new AtomicInteger();
        var now = Instant.parse("2026-06-01T00:00:00Z");
        Clock clock = () -> now;
        var toolProperties = new ToolClientProperties(
                null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        BudgetManager budget = spy(
                new InMemoryBudgetManager(toolProperties, clock, new RunBudgetProperties()));
        var researchCalls = new AtomicInteger();
        var research = new ResearchLoopResult(
                ResearchLoopResult.Status.PARTIAL,
                List.of(new ResearchPlan.Question(
                        "q1",
                        Brief.SectionKey.OVERVIEW,
                        "What does the company do?",
                        ResearchPlan.Priority.HIGH,
                        List.of("Example company products"),
                        ResearchPlan.Status.OPEN)),
                List.of(),
                1,
                1,
                0,
                0,
                ResearchLoopResult.StopReason.MAX_ROUNDS,
                0,
                true);
        var researchService = new StubResearchLoopService(research, researchCalls);
        var assembler = new StubBriefAssembler(
                new BriefAssemblyResult(
                        BriefAssemblyResult.Status.UNAVAILABLE, null, null, null, "No brief was assembled."),
                assemblyCalls);
        var service = new ResearchRunService(
                identification,
                researchService,
                extractionService,
                verificationService,
                assembler,
                store,
                budget,
                new RunBudgetProperties(),
                new RunCancellationRegistry(),
                new ObjectMapper().findAndRegisterModules(),
                clock,
                mock(ResearchProgressPublisher.class),
                new SecretRedactor());

        var identity = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                new CompanyIdentificationResult.Identity(
                        "Example Company", "example.com", "US", "Official website",
                        List.of(new CompanyIdentificationResult.Evidence(
                                "https://example.com", "Example Company", 0, 15))),
                List.of(),
                "Company identity confirmed.");
        var extraction = new ClaimExtractionResult(
                ClaimExtractionResult.Status.COMPLETE, List.of(), 0, 0, 0, 0);
        var verification = new ClaimVerificationResult(
                ClaimVerificationResult.Status.COMPLETE,
                List.of(),
                new ClaimVerificationResult.Statistics(0, 0, 0, 0, 0),
                0);
        when(identification.identify(any(), any())).thenReturn(identity);
        when(extractionService.extract(any(), any())).thenReturn(extraction);
        when(verificationService.verify(any(), any())).thenReturn(verification);

        var request = new ResearchRunRequest(
                new Brief.CompanyInput("Example Company", "https://example.com", "US"),
                null);
        ResearchRunResult first = service.start(request);
        assertThat(first.state()).isEqualTo(RunState.PARTIAL);
        assertThat(first.reason()).isEqualTo("research planner failed; used a deterministic template plan");
        assertThat(first.unansweredQuestions()).extracting(ResearchPlan.Question::id).containsExactly("q1");
        assertThat(store.findRun(first.runId()).orElseThrow().runRequestJson())
                .contains("\"max_tokens\":40000")
                .contains("\"max_cost_usd\":1.00")
                .contains("\"max_seconds\":300");
        store.updateRunState(first.runId(), RunState.INTERRUPTED, now);

        ResearchRunResult resumed = service.resume(first.runId());

        assertThat(resumed.state()).isEqualTo(RunState.PARTIAL);
        assertThat(resumed.reason()).isEqualTo("research planner failed; used a deterministic template plan");
        verify(identification, times(1)).identify(any(), any());
        assertThat(researchCalls.get()).isEqualTo(1);
        verify(extractionService, times(1)).extract(any(), any());
        verify(verificationService, times(1)).verify(any(), any());
        assertThat(assemblyCalls.get()).isEqualTo(1);
        var order = inOrder(extractionService, budget, verificationService);
        order.verify(budget).setPhase(any(), eq(BudgetManager.Phase.EXTRACTION));
        order.verify(extractionService).extract(any(), any());
        order.verify(budget).setPhase(any(), eq(BudgetManager.Phase.FINALIZATION));
        order.verify(verificationService).verify(any(), any());
    }

    @Test
    void retriesAnExtractionStageAfterFailureWhileReusingEarlierStages() {
        var store = new TestResearchStore();
        var identityService = mock(CompanyIdentificationService.class);
        var extractionService = mock(ClaimExtractionService.class);
        var verificationService = mock(ClaimVerificationService.class);
        var identity = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                new CompanyIdentificationResult.Identity(
                        "Example Company", "example.com", "US", "Official website",
                        List.of(new CompanyIdentificationResult.Evidence(
                                "https://example.com", "Example Company", 0, 15))),
                List.of(),
                "Company identity confirmed.");
        when(identityService.identify(any(), any())).thenReturn(identity);
        var researchCalls = new AtomicInteger();
        var research = new ResearchLoopResult(
                ResearchLoopResult.Status.COMPLETE, List.of(), List.of(), 1, 1, 0, 0,
                ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED);
        var researchService = new StubResearchLoopService(research, researchCalls);
        when(extractionService.extract(any(), any()))
                .thenReturn(
                        new ClaimExtractionResult(ClaimExtractionResult.Status.PARTIAL, List.of(), 0, 0, 0, 1),
                        new ClaimExtractionResult(ClaimExtractionResult.Status.COMPLETE, List.of(), 0, 0, 0, 0));
        when(verificationService.verify(any(), any())).thenReturn(new ClaimVerificationResult(
                ClaimVerificationResult.Status.COMPLETE,
                List.of(),
                new ClaimVerificationResult.Statistics(0, 0, 0, 0, 0),
                0));
        var assembler = new StubBriefAssembler(
                new BriefAssemblyResult(
                        BriefAssemblyResult.Status.UNAVAILABLE, null, null, null, "No brief was assembled."),
                new AtomicInteger());
        var now = Instant.parse("2026-06-01T00:00:00Z");
        Clock clock = () -> now;
        var toolProperties = new ToolClientProperties(
                null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        BudgetManager budget = spy(new InMemoryBudgetManager(toolProperties, clock, new RunBudgetProperties()));
        doReturn(Optional.of(BudgetManager.Phase.EXTRACTION))
                .when(budget).callBudgetExceededStage(any());
        var service = new ResearchRunService(
                identityService,
                researchService,
                extractionService,
                verificationService,
                assembler,
                store,
                budget,
                new RunBudgetProperties(),
                new RunCancellationRegistry(),
                new ObjectMapper().findAndRegisterModules(),
                clock,
                mock(ResearchProgressPublisher.class),
                new SecretRedactor());
        var request = new ResearchRunRequest(
                new Brief.CompanyInput("Example Company", "https://example.com", "US"),
                new Brief.Limits(10_000, BigDecimal.ONE, 60));

        ResearchRunResult first = service.start(request);
        assertThat(first.reason()).isEqualTo("call budget for extract reached");
        store.updateRunState(first.runId(), RunState.INTERRUPTED, now);
        ResearchRunResult resumed = service.resume(first.runId());

        assertThat(resumed.state()).isEqualTo(RunState.PARTIAL);
        assertThat(resumed.reason()).isEqualTo("call budget for extract reached");
        verify(identityService, times(1)).identify(any(), any());
        assertThat(researchCalls.get()).isEqualTo(1);
        verify(extractionService, times(2)).extract(any(), any());
        verify(verificationService, times(2)).verify(any(), any());
    }

    @Test
    void nonInteractiveModeListsAlternativeCandidatesInBriefReason() {
        var store = new TestResearchStore();
        var identification = mock(CompanyIdentificationService.class);
        var extractionService = mock(ClaimExtractionService.class);
        var verificationService = mock(ClaimVerificationService.class);
        var now = Instant.parse("2026-06-01T00:00:00Z");
        Clock clock = () -> now;
        var toolProperties = new ToolClientProperties(
                null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        BudgetManager budget = new InMemoryBudgetManager(toolProperties, clock, new RunBudgetProperties());
        var research = new ResearchLoopResult(
                ResearchLoopResult.Status.COMPLETE, List.of(), List.of(), 1, 1, 1, 0,
                ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED);
        var researchService = new StubResearchLoopService(research, new AtomicInteger());
        var capturedRequests = new java.util.ArrayList<BriefAssemblyRequest>();
        var assembler = new BriefAssembler(null, null, null, null) {
            @Override
            public BriefAssemblyResult assemble(BriefAssemblyRequest request) {
                capturedRequests.add(request);
                return new BriefAssemblyResult(
                        BriefAssemblyResult.Status.UNAVAILABLE, null, null, null, "No brief");
            }
        };
        var service = new ResearchRunService(
                identification,
                researchService,
                extractionService,
                verificationService,
                assembler,
                store,
                budget,
                new RunBudgetProperties(),
                new RunCancellationRegistry(),
                new ObjectMapper().findAndRegisterModules(),
                clock,
                mock(ResearchProgressPublisher.class),
                new SecretRedactor());

        var primary = new CompanyIdentificationResult.Identity(
                "Mercury Financial", "mercury.com", "US", "US fintech.",
                List.of(new CompanyIdentificationResult.Evidence("https://mercury.com", "Mercury", 0, 7)));
        var alt = new CompanyIdentificationResult.Identity(
                "Mercury Systems", "mrcy.com", "US", "Defense tech.",
                List.of(new CompanyIdentificationResult.Evidence("https://mrcy.com", "Mercury", 0, 7)));
        when(identification.identify(any(), any())).thenReturn(new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.NEEDS_CLARIFICATION,
                null,
                List.of(primary, alt),
                "Multiple candidates."));
        when(extractionService.extract(any(), any())).thenReturn(
                new ClaimExtractionResult(ClaimExtractionResult.Status.COMPLETE, List.of(), 0, 0, 0, 0));
        when(verificationService.verify(any(), any())).thenReturn(
                new ClaimVerificationResult(
                        ClaimVerificationResult.Status.COMPLETE,
                        List.of(),
                        new ClaimVerificationResult.Statistics(0, 0, 0, 0, 0),
                        0));

        service.start(new ResearchRunRequest(new Brief.CompanyInput("Mercury", null, "US"), null, true));

        assertThat(capturedRequests).singleElement().satisfies(req ->
                assertThat(req.identification().resolvedEntity().selectionReason())
                        .contains("Mercury Systems (mrcy.com)"));
    }

    @Test
    void interactiveApolloWithDistinctDomainsAwaitsClarificationWithoutRunningResearch() {
        var selected = candidate("Apollo.io", "apollo.io");
        var candidates = List.of(
                selected,
                candidate("Apollo Global Management", "apollo.com"),
                candidate("Apollo Hospitals", "apollohospitals.com"));
        var identity = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                selected,
                candidates,
                "The model selected Apollo.io.");
        var harness = runHarness(identity);

        ResearchRunResult result = harness.service().start(new ResearchRunRequest(
                new Brief.CompanyInput("Apollo", null, null),
                null,
                false));

        assertThat(result.state()).isEqualTo(RunState.AWAITING_USER);
        assertThat(harness.service().status(result.runId()).identity().status())
                .isEqualTo(CompanyIdentificationResult.Status.NEEDS_CLARIFICATION);
        assertThat(harness.service().status(result.runId()).identity().candidates())
                .extracting(CompanyIdentificationResult.Identity::domain)
                .containsExactly("apollo.io", "apollo.com", "apollohospitals.com");
        assertThat(harness.researchCalls().get()).isZero();
        verify(harness.extractionService(), never()).extract(any(), any());
        verify(harness.verificationService(), never()).verify(any(), any());
    }

    @Test
    void nonInteractiveApolloKeepsBestCandidateAndListsAlternatives() {
        var selected = candidate("Apollo.io", "apollo.io");
        var identity = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                selected,
                List.of(selected, candidate("Apollo Global Management", "apollo.com")),
                "The model selected Apollo.io.");
        var harness = runHarness(identity);

        ResearchRunResult result = harness.service().start(new ResearchRunRequest(
                new Brief.CompanyInput("Apollo", null, null),
                null,
                true));

        assertThat(result.state()).isEqualTo(RunState.PARTIAL);
        var resolved = harness.service().status(result.runId()).identity().resolvedEntity();
        assertThat(resolved.domain()).isEqualTo("apollo.io");
        assertThat(resolved.selectionReason()).contains("Apollo Global Management (apollo.com)");
        assertThat(harness.researchCalls().get()).isEqualTo(1);
        verify(harness.extractionService()).extract(any(), any());
        verify(harness.verificationService()).verify(any(), any());
    }

    @Test
    void suppliedWebsiteSelectsMatchingCandidateAndContinues() {
        var candidates = List.of(
                candidate("Apollo.io", "apollo.io"),
                candidate("Apollo Global Management", "apollo.com"),
                candidate("Apollo Hospitals", "apollohospitals.com"));
        var identity = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.NEEDS_CLARIFICATION,
                null,
                candidates,
                "Multiple candidates.");
        var harness = runHarness(identity);

        ResearchRunResult result = harness.service().start(new ResearchRunRequest(
                new Brief.CompanyInput("Apollo", "https://www.apollohospitals.com/about", null),
                null,
                false));

        assertThat(result.state()).isEqualTo(RunState.PARTIAL);
        assertThat(harness.service().status(result.runId()).identity().resolvedEntity().domain())
                .isEqualTo("apollohospitals.com");
        assertThat(harness.researchCalls().get()).isEqualTo(1);
    }

    @Test
    void suppliedNvidiaWebsiteRemainsResolved() {
        var nvidia = candidate("NVIDIA", "nvidia.com");
        var identity = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                nvidia,
                List.of(nvidia),
                "The supplied NVIDIA website confirms the identity.");
        var harness = runHarness(identity);

        ResearchRunResult result = harness.service().start(new ResearchRunRequest(
                new Brief.CompanyInput("NVIDIA", "https://www.nvidia.com", null),
                null,
                false));

        assertThat(result.state()).isEqualTo(RunState.PARTIAL);
        assertThat(harness.service().status(result.runId()).identity().status())
                .isEqualTo(CompanyIdentificationResult.Status.RESOLVED);
        assertThat(harness.researchCalls().get()).isEqualTo(1);
    }

    @Test
    void interactiveSingleDomainDoesNotRequireClarification() {
        var primary = candidate("Apollo", "apollo.io");
        var sameDomain = new CompanyIdentificationResult.Identity(
                "Apollo Sales", "www.apollo.io", "US", "Same company domain.",
                List.of(new CompanyIdentificationResult.Evidence(
                        "https://www.apollo.io/about", "Apollo", 0, 6)));
        var identity = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                primary,
                List.of(primary, sameDomain),
                "Only one candidate domain is represented.");
        var harness = runHarness(identity);

        ResearchRunResult result = harness.service().start(new ResearchRunRequest(
                new Brief.CompanyInput("Apollo", null, null),
                null,
                false));

        assertThat(result.state()).isEqualTo(RunState.PARTIAL);
        assertThat(harness.service().status(result.runId()).identity().status())
                .isEqualTo(CompanyIdentificationResult.Status.RESOLVED);
        assertThat(harness.researchCalls().get()).isEqualTo(1);
    }

    private RunHarness runHarness(CompanyIdentificationResult identity) {
        var store = new TestResearchStore();
        var identification = mock(CompanyIdentificationService.class);
        var extractionService = mock(ClaimExtractionService.class);
        var verificationService = mock(ClaimVerificationService.class);
        when(identification.identify(any(), any())).thenReturn(identity);
        when(extractionService.extract(any(), any())).thenReturn(
                new ClaimExtractionResult(ClaimExtractionResult.Status.COMPLETE, List.of(), 0, 0, 0, 0));
        when(verificationService.verify(any(), any())).thenReturn(new ClaimVerificationResult(
                ClaimVerificationResult.Status.COMPLETE,
                List.of(),
                new ClaimVerificationResult.Statistics(0, 0, 0, 0, 0),
                0));
        var now = Instant.parse("2026-06-01T00:00:00Z");
        Clock clock = () -> now;
        var toolProperties = new ToolClientProperties(
                null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var researchCalls = new AtomicInteger();
        var research = new ResearchLoopResult(
                ResearchLoopResult.Status.COMPLETE, List.of(), List.of(), 1, 1, 0, 0,
                ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED);
        var researchService = new StubResearchLoopService(research, researchCalls);
        var assembler = new StubBriefAssembler(
                new BriefAssemblyResult(
                        BriefAssemblyResult.Status.UNAVAILABLE, null, null, null, "No brief"),
                new AtomicInteger());
        var service = new ResearchRunService(
                identification,
                researchService,
                extractionService,
                verificationService,
                assembler,
                store,
                new InMemoryBudgetManager(toolProperties, clock, new RunBudgetProperties()),
                new RunBudgetProperties(),
                new RunCancellationRegistry(),
                new ObjectMapper().findAndRegisterModules(),
                clock,
                mock(ResearchProgressPublisher.class),
                new SecretRedactor());
        return new RunHarness(service, researchCalls, extractionService, verificationService);
    }

    private CompanyIdentificationResult.Identity candidate(String name, String domain) {
        return new CompanyIdentificationResult.Identity(
                name,
                domain,
                "US",
                "Source evidence supports this candidate.",
                List.of(new CompanyIdentificationResult.Evidence(
                        "https://" + domain,
                        "Apollo",
                        0,
                        6)));
    }

    private record RunHarness(
            ResearchRunService service,
            AtomicInteger researchCalls,
            ClaimExtractionService extractionService,
            ClaimVerificationService verificationService) {
    }

    private static final class StubResearchLoopService extends ResearchLoopService {
        private final ResearchLoopResult result;
        private final AtomicInteger calls;

        private StubResearchLoopService(ResearchLoopResult result, AtomicInteger calls) {
            super(null, null, null, null, null, null, null, null, null, null, null, null, null);
            this.result = result;
            this.calls = calls;
        }

        @Override
        public ResearchLoopResult research(ResearchLoopRequest request) {
            calls.incrementAndGet();
            return result;
        }
    }

    private static final class StubBriefAssembler extends BriefAssembler {
        private final BriefAssemblyResult result;
        private final AtomicInteger calls;

        private StubBriefAssembler(BriefAssemblyResult result, AtomicInteger calls) {
            super(null, null, null, null);
            this.result = result;
            this.calls = calls;
        }

        @Override
        public BriefAssemblyResult assemble(BriefAssemblyRequest request) {
            calls.incrementAndGet();
            return result;
        }
    }

    private static final class TestResearchStore implements ResearchStore {
        private final Map<UUID, RunRecord> runs = new ConcurrentHashMap<>();
        private final Map<String, StepRecord> steps = new ConcurrentHashMap<>();
        private final List<TraceEventRecord> traceEvents = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public void createRun(RunRecord run) {
            runs.put(run.id(), run);
        }

        @Override
        public Optional<RunRecord> findRun(UUID runId) {
            return Optional.ofNullable(runs.get(runId));
        }

        @Override
        public List<RunRecord> findRunsByStates(List<RunState> states) {
            return runs.values().stream().filter(run -> states.contains(run.state())).toList();
        }

        @Override
        public boolean updateRunState(UUID runId, RunState state, Instant updatedAt) {
            RunRecord run = runs.get(runId);
            if (run == null) {
                return false;
            }
            runs.put(runId, new RunRecord(
                    run.id(), run.companyInputJson(), run.runRequestJson(), run.status(), state,
                    run.createdAt(), updatedAt));
            return true;
        }

        @Override
        public boolean updateRunOutcome(UUID runId, Brief.Status status, RunState state, Instant updatedAt) {
            RunRecord run = runs.get(runId);
            if (run == null) {
                return false;
            }
            runs.put(runId, new RunRecord(
                    run.id(), run.companyInputJson(), run.runRequestJson(), status, state,
                    run.createdAt(), updatedAt));
            return true;
        }

        @Override
        public void saveStep(StepRecord step) {
            steps.put(step.stepKey(), step);
        }

        @Override
        public Optional<StepRecord> findStep(UUID runId, String stepKey) {
            return Optional.ofNullable(steps.get(stepKey));
        }

        @Override
        public Optional<StepRecord> findLatestStepByType(UUID runId, String stepType) {
            return steps.values().stream()
                    .filter(step -> step.runId().equals(runId) && step.stepType().equals(stepType))
                    .max(java.util.Comparator.comparing(StepRecord::createdAt));
        }

        @Override
        public void savePage(PageRecord page) {
        }

        @Override
        public Optional<PageRecord> findPage(UUID runId, String urlHash) {
            return Optional.empty();
        }

        @Override
        public List<PageRecord> findPagesByRunAndUrl(UUID runId, String url) {
            return List.of();
        }

        @Override
        public void saveClaim(ClaimRecord claim) {
        }

        @Override
        public void saveTraceEvent(TraceEventRecord event) {
            traceEvents.add(event);
        }

        @Override
        public List<TraceEventRecord> findTraceEvents(UUID runId) {
            return traceEvents.stream().filter(event -> event.runId().equals(runId)).toList();
        }
    }

    private static ResearchStore.TraceEventRecord fetchEvent(
            UUID runId,
            String pageKey,
            String status,
            Instant at
    ) {
        return new ResearchStore.TraceEventRecord(
                UUID.randomUUID(), runId, "PAGE_FETCH", "page-fetch", pageKey, "{}", 0, 0, 1, status, null, at);
    }
}
