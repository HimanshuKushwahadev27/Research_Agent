package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.orchestrator.ResearchRunRequest;
import com.emi.research_agent.orchestrator.ResearchRunResult;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.ResearchRunStatus;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.DefaultResourceLoader;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EvaluationRunnerTest {
    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");

    @Test
    void datasetCoversAllRequiredCategoriesAndHoldoutGroup() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        var runner = new EvaluationRunner(
                mock(ResearchRunService.class),
                mock(IndependentClaimJudge.class),
                new EvalReportWriter(mapper),
                new RunBudgetProperties(),
                mock(BudgetManager.class),
                EvalProperties.defaults(),
                mapper,
                new DefaultResourceLoader(),
                () -> NOW);

        List<EvalCase> cases = runner.loadCases("classpath:eval/companies.json");
        assertThat(cases).hasSizeGreaterThanOrEqualTo(15);
        assertThat(cases.stream().map(EvalCase::category).collect(java.util.stream.Collectors.toSet()))
                .containsAll(EnumSet.allOf(EvalCase.Category.class));
        assertThat(cases.stream().filter(EvalCase::holdout).count()).isGreaterThanOrEqualTo(3);
        assertThat(cases.stream().filter(c -> !c.holdout()).count()).isGreaterThanOrEqualTo(12);
    }

    @Test
    void runsFullDatasetAndWritesCsvJsonAndMarkdownReports(@TempDir Path tempDir) throws Exception {
        Path datasetFile = tempDir.resolve("eval-cases.json");
        Files.writeString(datasetFile, """
                [
                  {
                    "id": "acme-listed",
                    "companyName": "Acme Corp",
                    "website": "https://acme.example",
                    "country": "US",
                    "nonInteractive": true,
                    "category": "LARGE_LISTED",
                    "holdout": false,
                    "expectedOutcome": "COMPLETE",
                    "expectedNameHint": "Acme",
                    "notes": "Listed test"
                  },
                  {
                    "id": "apollo-ambiguous",
                    "companyName": "Apollo",
                    "website": null,
                    "country": null,
                    "nonInteractive": false,
                    "category": "AMBIGUOUS_NAME",
                    "holdout": false,
                    "expectedOutcome": "NEEDS_CLARIFICATION",
                    "expectedNameHint": "Apollo",
                    "notes": "Ambiguous interactive"
                  },
                  {
                    "id": "mercury-auto",
                    "companyName": "Mercury",
                    "website": null,
                    "country": "US",
                    "nonInteractive": true,
                    "category": "AMBIGUOUS_NAME",
                    "holdout": false,
                    "expectedOutcome": "PARTIAL",
                    "expectedNameHint": "Mercury",
                    "notes": "Ambiguous non-interactive"
                  },
                  {
                    "id": "fake-co",
                    "companyName": "Nonexistent Widgets Ltd",
                    "website": null,
                    "country": "IN",
                    "nonInteractive": true,
                    "category": "NON_EXISTENT",
                    "holdout": true,
                    "expectedOutcome": "NOT_FOUND",
                    "expectedNameHint": null,
                    "notes": "Holdout fake company"
                  }
                ]
                """);

        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        ResearchRunService runService = mock(ResearchRunService.class);
        ResearchStore store = mock(ResearchStore.class);
        LlmClient judgeLlm = mock(LlmClient.class);
        ToolClientProperties toolProps = new ToolClientProperties(
                new ToolClientProperties.ProviderConfig("k", "http://localhost", "gemini-2.5-flash",
                        Duration.ofSeconds(10), 2048),
                null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of()));
        var judge = new IndependentClaimJudge(
                judgeLlm,
                store,
                mapper,
                toolProps,
                new SecretRedactor(),
                mock(BudgetManager.class),
                new RunBudgetProperties());

        String pageText = "Acme builds sensors. Mercury provides banking services.";
        when(judgeLlm.generateJson(any())).thenReturn(new LlmResponse(
                "{\"supported\":true,\"rationale\":\"Confirmed by cited quote.\"}",
                "gemini-2.5-flash", 10, 5));

        UUID acmeRun = UUID.randomUUID();
        UUID apolloRun = UUID.randomUUID();
        UUID mercuryRun = UUID.randomUUID();
        UUID fakeRun = UUID.randomUUID();

        when(store.findPagesByRunAndUrl(any(), any())).thenReturn(List.of(new ResearchStore.PageRecord(
                UUID.randomUUID(), acmeRun, "h", "https://acme.example/about", "About", pageText, null, NOW)));

        when(runService.start(any())).thenAnswer(invocation -> {
            ResearchRunRequest req = invocation.getArgument(0);
            String name = req.companyInput().name();
            if (name.equals("Acme Corp")) {
                return briefRunResult(acmeRun, RunState.COMPLETED, Brief.Status.COMPLETE,
                        "Acme Corp", "Official site.", pageText, "Acme builds sensors.", "conflict-1",
                        new BigDecimal("0.0120"), 4, 1);
            }
            if (name.equals("Apollo")) {
                return new ResearchRunResult(
                        apolloRun, RunState.AWAITING_USER,
                        new BriefAssemblyResult(BriefAssemblyResult.Status.NEEDS_CLARIFICATION, null, null, null, "Choose"),
                        new RunBudgetReport(100, 50, new BigDecimal("0.0020"), 1200, 1, 2, 0, List.of()),
                        List.of(), "Multiple candidates");
            }
            if (name.equals("Mercury")) {
                return briefRunResult(mercuryRun, RunState.PARTIAL, Brief.Status.PARTIAL,
                        "Mercury Financial", "Selected best match. Alternatives considered: Mercury Systems.",
                        pageText, "Mercury provides banking services.", null,
                        new BigDecimal("0.0080"), 2, 0);
            }
            return new ResearchRunResult(
                    fakeRun, RunState.NOT_FOUND,
                    new BriefAssemblyResult(BriefAssemblyResult.Status.NOT_FOUND, null, null, null, "Not found"),
                    new RunBudgetReport(50, 20, new BigDecimal("0.0010"), 800, 1, 0, 1, List.of()),
                    List.of(), "No company found");
        });

        when(runService.status(acmeRun)).thenReturn(statusWithIdentity(acmeRun, RunState.COMPLETED, List.of()));
        when(runService.status(apolloRun)).thenReturn(statusWithIdentity(apolloRun, RunState.AWAITING_USER, List.of(
                new CompanyIdentificationResult.Identity("Apollo.io", "apollo.io", "US", "Sales platform",
                        List.of(new CompanyIdentificationResult.Evidence("https://apollo.io", "Apollo", 0, 6))),
                new CompanyIdentificationResult.Identity("Apollo Global", "apollo.com", "US", "Asset manager",
                        List.of(new CompanyIdentificationResult.Evidence("https://apollo.com", "Apollo", 0, 6)))
        )));
        when(runService.status(mercuryRun)).thenReturn(statusWithIdentity(mercuryRun, RunState.PARTIAL, List.of()));
        when(runService.status(fakeRun)).thenReturn(statusWithIdentity(fakeRun, RunState.NOT_FOUND, List.of()));

        Path outputDir = tempDir.resolve("reports");
        EvalProperties evalProps = new EvalProperties(
                datasetFile.toString(),
                outputDir.toString(),
                true,
                true,
                false,
                10000L,
                BigDecimal.ONE,
                60);

        Clock clock = () -> NOW;
        var runner = new EvaluationRunner(
                runService,
                judge,
                new EvalReportWriter(mapper),
                new RunBudgetProperties(),
                mock(BudgetManager.class),
                evalProps,
                mapper,
                new DefaultResourceLoader(),
                clock);

        var output = runner.runAll();
        var overall = output.report().summary().overall();

        assertThat(overall.totalCases()).isEqualTo(4);
        assertThat(overall.outcomeMatches()).isEqualTo(4);
        assertThat(overall.supportedClaimsByJudge()).isEqualTo(2);
        assertThat(overall.judgeSampledClaims()).isEqualTo(2);
        assertThat(overall.unsupportedClaimsInFinal()).isEqualTo(0);
        assertThat(overall.judgeNotCheckedClaims()).isZero();
        assertThat(overall.judgeMissingPassageClaims()).isZero();
        assertThat(overall.supportedClaimShare()).isEqualTo(1.0);
        assertThat(overall.notFoundAccuracy()).isEqualTo(1.0);
        assertThat(overall.disambiguationAccuracy()).isEqualTo(1.0);
        assertThat(overall.partialRunRate()).isEqualTo(0.5);
        assertThat(overall.totalConflictsDetected()).isEqualTo(1);
        assertThat(output.report().summary().devOnly().totalCases()).isEqualTo(3);
        assertThat(output.report().summary().holdoutOnly().totalCases()).isEqualTo(1);

        assertThat(output.outputFiles().csv()).exists();
        assertThat(output.outputFiles().json()).exists();
        assertThat(output.outputFiles().markdown()).exists();
        assertThat(Files.readString(output.outputFiles().csv()))
                .contains("acme-listed", "fake-co", "judge_sampled_claims");
        assertThat(Files.readString(output.outputFiles().markdown()))
                .contains("Overall Metrics", "Hold-Out Set Metrics", "Claims sampled by independent judge", "100.0%");

        // Verify hold-out filtering disables hold-out cases during tuning runs
        EvalProperties devOnlyProps = new EvalProperties(
                datasetFile.toString(),
                tempDir.resolve("reports-dev").toString(),
                false,
                true,
                false,
                null,
                null,
                null);
        var devOnlyRunner = new EvaluationRunner(
                runService, judge, new EvalReportWriter(mapper),
                new RunBudgetProperties(), mock(BudgetManager.class),
                devOnlyProps, mapper, new DefaultResourceLoader(), clock);
        assertThat(devOnlyRunner.runAll().report().summary().overall().totalCases()).isEqualTo(3);
    }

    @Test
    void stopsRemainingCasesAfterDailyQuotaExhaustion(@TempDir Path tempDir) throws Exception {
        Path dataset = tempDir.resolve("cases.json");
        Files.writeString(dataset, """
                [
                  {"id":"one","companyName":"One","category":"LARGE_LISTED","expectedOutcome":"NOT_FOUND"},
                  {"id":"two","companyName":"Two","category":"LARGE_LISTED","expectedOutcome":"NOT_FOUND"}
                ]
                """);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        ResearchRunService runService = mock(ResearchRunService.class);
        UUID runId = UUID.randomUUID();
        var usage = new RunBudgetReport(0, 0, BigDecimal.ZERO, 0, 0, 0, 0, List.of());
        when(runService.start(any())).thenReturn(new ResearchRunResult(
                runId,
                RunState.NOT_FOUND,
                new BriefAssemblyResult(BriefAssemblyResult.Status.NOT_FOUND, null, null, null, "Not found"),
                usage,
                List.of(),
                "Not found"));
        when(runService.status(runId)).thenReturn(statusWithIdentity(runId, RunState.NOT_FOUND, List.of()));
        var judge = mock(IndependentClaimJudge.class);
        when(judge.evaluateBrief(any(), any(), anyBoolean())).thenReturn(
                new IndependentClaimJudge.JudgeResult(
                        0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), List.of()));
        var budget = mock(BudgetManager.class);
        when(budget.isAnyDailyQuotaExhausted()).thenReturn(false, false, true, true);
        var runner = new EvaluationRunner(
                runService,
                judge,
                new EvalReportWriter(mapper),
                new RunBudgetProperties(),
                budget,
                new EvalProperties(dataset.toString(), tempDir.resolve("reports").toString(),
                        true, true, false, 1000L, BigDecimal.ONE, 60),
                mapper,
                new DefaultResourceLoader(),
                () -> NOW);

        var result = runner.runAll();

        assertThat(result.report().cases()).hasSize(1);
        org.mockito.Mockito.verify(runService, org.mockito.Mockito.times(1)).start(any());
    }

    @Test
    void treatsAwaitingUserAsTerminalWithoutAutoSelectingOrResuming(@TempDir Path tempDir) throws Exception {
        Path dataset = tempDir.resolve("apollo.json");
        Files.writeString(dataset, """
                [{
                  "id":"apollo-interactive",
                  "companyName":"Apollo",
                  "website":null,
                  "country":null,
                  "nonInteractive":false,
                  "category":"AMBIGUOUS_NAME",
                  "holdout":false,
                  "expectedOutcome":"NEEDS_CLARIFICATION"
                }]
                """);
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        ResearchRunService runService = mock(ResearchRunService.class);
        UUID runId = UUID.randomUUID();
        when(runService.start(any())).thenReturn(new ResearchRunResult(
                runId,
                RunState.AWAITING_USER,
                new BriefAssemblyResult(
                        BriefAssemblyResult.Status.NEEDS_CLARIFICATION, null, null, null, "Choose a candidate"),
                new RunBudgetReport(0, 0, BigDecimal.ZERO, 0, 0, 0, 0, List.of()),
                List.of(),
                "Choose a candidate"));
        when(runService.status(runId)).thenReturn(statusWithIdentity(runId, RunState.AWAITING_USER, List.of(
                new CompanyIdentificationResult.Identity("Apollo.io", "apollo.io", "US", "Sales platform",
                        List.of(new CompanyIdentificationResult.Evidence("https://apollo.io", "Apollo", 0, 6))),
                new CompanyIdentificationResult.Identity("Apollo Global", "apollo.com", "US", "Asset manager",
                        List.of(new CompanyIdentificationResult.Evidence("https://apollo.com", "Apollo", 0, 6))))));
        var judge = mock(IndependentClaimJudge.class);
        when(judge.evaluateBrief(any(), any(), anyBoolean())).thenReturn(
                new IndependentClaimJudge.JudgeResult(
                        0, 0, 0, 0, 0, 0, 0, 0, 0, List.of(), List.of()));
        var runner = new EvaluationRunner(
                runService,
                judge,
                new EvalReportWriter(mapper),
                new RunBudgetProperties(),
                mock(BudgetManager.class),
                new EvalProperties(dataset.toString(), tempDir.resolve("reports").toString(),
                        true, true, false, 1000L, BigDecimal.ONE, 60),
                mapper,
                new DefaultResourceLoader(),
                () -> NOW);

        var result = runner.runAll();

        assertThat(result.report().cases()).singleElement().satisfies(row -> {
            assertThat(row.outcomeMatched()).isTrue();
            assertThat(row.actualState()).isEqualTo(RunState.AWAITING_USER);
            assertThat(row.actualStatus()).isNull();
        });
        verify(runService, never()).resume(any());
        verify(runService, never()).clarify(any(), anyString());
    }

    private ResearchRunResult briefRunResult(
            UUID runId,
            RunState state,
            Brief.Status briefStatus,
            String canonicalName,
            String selectionReason,
            String pageText,
            String quote,
            String conflictGroupId,
            BigDecimal cost,
            int fetched,
            int failed
    ) {
        int start = pageText.indexOf(quote);
        Brief.Claim claim = new Brief.Claim(
                "claim-1",
                quote,
                List.of(new Brief.Source(
                        "https://acme.example/about", "About", "acme.example",
                        null, NOW, quote, start, start + quote.length())),
                new Brief.Verification(Brief.VerificationStatus.SUPPORTED, Brief.VerificationMethod.LLM, "ok"),
                conflictGroupId);
        List<Brief.Section> sections = java.util.Arrays.stream(Brief.SectionKey.values())
                .map(key -> key == Brief.SectionKey.OVERVIEW
                        ? new Brief.Section(key, Brief.SectionStatus.FOUND, List.of(claim))
                        : new Brief.Section(key, Brief.SectionStatus.NOT_FOUND, List.of()))
                .toList();
        Brief brief = new Brief(
                new Brief.CompanyInput(canonicalName, null, "US"),
                new Brief.ResolvedEntity(canonicalName, List.of(), "example.com", "US", selectionReason),
                briefStatus,
                new Brief.Limits(10_000, BigDecimal.ONE, 60),
                new Brief.Usage(200, 100, cost, 2.5, 2, fetched, failed),
                sections);
        return new ResearchRunResult(
                runId,
                state,
                new BriefAssemblyResult(
                        briefStatus == Brief.Status.COMPLETE
                                ? BriefAssemblyResult.Status.COMPLETE
                                : BriefAssemblyResult.Status.PARTIAL,
                        brief, "# Brief", "{}", "Done"),
                new RunBudgetReport(200, 100, cost, 2500, 2, fetched, failed, List.of()),
                List.of(),
                "Done");
    }

    private ResearchRunStatus statusWithIdentity(
            UUID runId,
            RunState state,
            List<CompanyIdentificationResult.Identity> candidates
    ) {
        var run = new ResearchStore.RunRecord(
                runId, "{}", "{}", Brief.Status.PARTIAL, state, NOW, NOW);
        var identity = candidates.isEmpty()
                ? null
                : new CompanyIdentificationResult(
                        CompanyIdentificationResult.Status.NEEDS_CLARIFICATION, null, candidates, "Multiple");
        return new ResearchRunStatus(
                run,
                new Brief.CompanyInput("Test", null, null),
                new Brief.Limits(10_000, BigDecimal.ONE, 60),
                identity,
                null,
                new RunBudgetReport(0, 0, BigDecimal.ZERO, 0, 0, 0, 0, List.of()),
                List.of(),
                null);
    }
}
