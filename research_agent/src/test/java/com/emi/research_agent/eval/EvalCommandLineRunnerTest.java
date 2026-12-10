package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.orchestrator.ResearchRunResult;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.ResearchRunStatus;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.store.ResearchStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:eval_runner_test;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "research.eval.exit-on-complete=false",
        "research.eval.independent-judge-enabled=false"
})
@ActiveProfiles("eval")
class EvalCommandLineRunnerTest {
    @TempDir
    static Path tempDir;

    @MockitoBean
    private ResearchRunService researchRunService;

    @Autowired
    private EvalCommandLineRunner runner;

    @DynamicPropertySource
    static void registerEvalProperties(DynamicPropertyRegistry registry) throws Exception {
        Path dataset = tempDir.resolve("companies.json");
        Files.writeString(dataset, """
                [
                  {
                    "id": "fake-co",
                    "companyName": "Nonexistent Test Co",
                    "website": null,
                    "country": "IN",
                    "nonInteractive": true,
                    "category": "NON_EXISTENT",
                    "holdout": false,
                    "expectedOutcome": "NOT_FOUND",
                    "expectedNameHint": null,
                    "notes": "Smoke check for eval Spring profile"
                  }
                ]
                """);
        registry.add("research.eval.dataset-path", dataset::toString);
        registry.add("research.eval.output-dir", () -> tempDir.resolve("out").toString());
    }

    @Test
    void evalProfileRunsAndWritesAllReportFormats() throws Exception {
        UUID runId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-10T12:00:00Z");
        when(researchRunService.start(any())).thenReturn(new ResearchRunResult(
                runId,
                RunState.NOT_FOUND,
                null,
                new RunBudgetReport(10, 5, BigDecimal.ZERO, 250, 1, 0, 0, List.of()),
                List.of(),
                "Not found"));
        when(researchRunService.status(runId)).thenReturn(new ResearchRunStatus(
                new ResearchStore.RunRecord(runId, "{}", "{}", Brief.Status.NOT_FOUND, RunState.NOT_FOUND, now, now),
                new Brief.CompanyInput("Nonexistent Test Co", null, "IN"),
                new Brief.Limits(1000, BigDecimal.ONE, 60),
                null,
                null,
                new RunBudgetReport(10, 5, BigDecimal.ZERO, 250, 1, 0, 0, List.of()),
                List.of(),
                "Not found"));

        assertThat(runner).isNotNull();
        Path outDir = tempDir.resolve("out");
        assertThat(outDir.resolve("results.csv")).exists();
        assertThat(outDir.resolve("results.json")).exists();
        assertThat(outDir.resolve("summary.md")).exists();
    }
}
