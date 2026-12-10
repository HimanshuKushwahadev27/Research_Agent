package com.emi.research_agent.api;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.ResearchRunStatus;
import com.emi.research_agent.orchestrator.RunNotFoundException;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.orchestrator.RunStateConflictException;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RunApiTest {
    private final ResearchRunService service = mock(ResearchRunService.class);
    private final ExecutorService executor = mock(ExecutorService.class);
    private final UUID runId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-10T12:00:00Z");
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new RunApiController(service, new RunBudgetProperties(), executor),
                        new RunLifecycleController(service, executor))
                .setControllerAdvice(new ApiExceptionHandler(new SecretRedactor()))
                .build();
        doAnswer(invocation -> null).when(executor).execute(any(Runnable.class));
    }

    @Test
    void createsRunAsynchronouslyAndReturnsLocation() throws Exception {
        var run = run(RunState.CREATED);
        when(service.create(any())).thenReturn(run);
        when(service.status(runId)).thenReturn(viewFor(run));

        mockMvc.perform(post("/api/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"companyName":"Acme","website":"https://acme.example","maxTokens":100,
                                 "maxCostUsd":1,"maxSeconds":30}
                                """))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", org.hamcrest.Matchers.endsWith(runId.toString())))
                .andExpect(jsonPath("$.id").value(runId.toString()));

        verify(executor).execute(any(Runnable.class));
    }

    @Test
    void getsRunAndListsRuns() throws Exception {
        var run = run(RunState.RESEARCHING);
        when(service.status(runId)).thenReturn(viewFor(run));
        when(service.recentStatuses(1)).thenReturn(List.of(viewFor(run)));

        mockMvc.perform(get("/api/runs/{runId}", runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("RESEARCHING"))
                .andExpect(jsonPath("$.limits.max_tokens").value(100));
        mockMvc.perform(get("/api/runs").param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(runId.toString()));
    }

    @Test
    void returnsProblemDetailsForUnknownRunAndInvalidRequest() throws Exception {
        UUID missingId = UUID.randomUUID();
        when(service.status(missingId)).thenThrow(new RunNotFoundException("Research run does not exist"));

        mockMvc.perform(get("/api/runs/{runId}", missingId))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").exists())
                .andExpect(jsonPath("$.title").value("Run not found"));

        mockMvc.perform(post("/api/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"companyName\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        mockMvc.perform(get("/api/runs").param("limit", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test
    void returnsConflictForMissingBriefAndInvalidLifecycleState() throws Exception {
        when(service.brief(runId)).thenReturn(Optional.empty());
        doThrow(new RunStateConflictException("Run cannot be resumed"))
                .when(service).prepareResume(runId);
        when(service.cancel(runId)).thenThrow(new RunStateConflictException("Run cannot be cancelled"));

        mockMvc.perform(get("/api/runs/{runId}/brief.md", runId))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        mockMvc.perform(post("/api/runs/{runId}/resume", runId))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
        mockMvc.perform(post("/api/runs/{runId}/cancel", runId))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"));
    }

    @Test
    void returns405MethodNotAllowedAsProblemJsonInsteadOf500() throws Exception {
        mockMvc.perform(post("/api/runs/{runId}", runId))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andExpect(jsonPath("$.type").value("urn:company-research-agent:problem:http-405"));
    }

    private ResearchStore.RunRecord run(RunState state) {
        return new ResearchStore.RunRecord(
                runId,
                "{\"name\":\"Acme\"}",
                "{\"companyInput\":{\"name\":\"Acme\"},\"limits\":{\"maxTokens\":100,\"maxCostUsd\":1,\"maxSeconds\":30}}",
                Brief.Status.PARTIAL,
                state,
                now,
                now);
    }

    private ResearchRunStatus viewFor(ResearchStore.RunRecord run) {
        return new ResearchRunStatus(
                run,
                new Brief.CompanyInput("Acme", "https://acme.example", "US"),
                new Brief.Limits(100, BigDecimal.ONE, 30),
                null,
                null,
                new RunBudgetReport(0, 0, BigDecimal.ZERO, 0, 0, 0, 0, List.of()),
                List.of(),
                null);
    }
}
