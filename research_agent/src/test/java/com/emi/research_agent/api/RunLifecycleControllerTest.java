package com.emi.research_agent.api;

import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.orchestrator.ResearchRunResult;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.RunState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RunLifecycleControllerTest {
    private final ResearchRunService service = mock(ResearchRunService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new RunLifecycleController(service)).build();
    }

    @Test
    void resumesRunThroughLifecycleEndpoint() throws Exception {
        UUID runId = UUID.randomUUID();
        when(service.resume(runId)).thenReturn(new ResearchRunResult(
                runId,
                RunState.PARTIAL,
                new BriefAssemblyResult(
                        BriefAssemblyResult.Status.UNAVAILABLE, null, null, null, "Run incomplete."),
                new RunBudgetReport(10, 5, BigDecimal.ZERO, 100, 1, 0, 1, List.of()),
                List.of(),
                "Run incomplete."));

        mockMvc.perform(post("/api/runs/{runId}/resume", runId))
                .andExpect(status().isOk());

        verify(service).resume(runId);
    }

    @Test
    void acceptsCancellationAndReturnsNotFoundForUnknownRuns() throws Exception {
        UUID runId = UUID.randomUUID();
        when(service.cancel(runId)).thenReturn(true);

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId))
                .andExpect(status().isAccepted());

        UUID missingId = UUID.randomUUID();
        when(service.cancel(missingId)).thenReturn(false);
        mockMvc.perform(post("/api/runs/{runId}/cancel", missingId))
                .andExpect(status().isNotFound());
    }

    @Test
    void reportsConflictWhenACompletedRunCannotBeCancelled() throws Exception {
        UUID runId = UUID.randomUUID();
        when(service.cancel(runId)).thenThrow(new IllegalStateException("A terminal run cannot be cancelled"));

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId))
                .andExpect(status().isConflict());
    }
}
