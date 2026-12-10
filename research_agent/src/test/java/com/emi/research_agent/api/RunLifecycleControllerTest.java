package com.emi.research_agent.api;

import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.orchestrator.RunNotFoundException;
import com.emi.research_agent.orchestrator.RunStateConflictException;
import com.emi.research_agent.trace.SecretRedactor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;
import java.util.concurrent.ExecutorService;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RunLifecycleControllerTest {
    private final ResearchRunService service = mock(ResearchRunService.class);
    private final ExecutorService executor = mock(ExecutorService.class);
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new RunLifecycleController(service, executor))
                .setControllerAdvice(new ApiExceptionHandler(new SecretRedactor()))
                .build();
    }

    @Test
    void resumesRunThroughLifecycleEndpoint() throws Exception {
        UUID runId = UUID.randomUUID();
        doAnswer(invocation -> null).when(executor).execute(org.mockito.ArgumentMatchers.any(Runnable.class));

        mockMvc.perform(post("/api/runs/{runId}/resume", runId))
                .andExpect(status().isAccepted());

        verify(service).prepareResume(runId);
        verify(executor).execute(org.mockito.ArgumentMatchers.any(Runnable.class));
    }

    @Test
    void acceptsCancellationAndReturnsNotFoundForUnknownRuns() throws Exception {
        UUID runId = UUID.randomUUID();
        when(service.cancel(runId)).thenReturn(true);

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId))
                .andExpect(status().isAccepted());

        UUID missingId = UUID.randomUUID();
        when(service.cancel(missingId)).thenThrow(new RunNotFoundException("Research run does not exist"));
        mockMvc.perform(post("/api/runs/{runId}/cancel", missingId))
                .andExpect(status().isNotFound())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .content().contentType("application/problem+json"));
    }

    @Test
    void reportsConflictWhenACompletedRunCannotBeCancelled() throws Exception {
        UUID runId = UUID.randomUUID();
        when(service.cancel(runId)).thenThrow(
                new RunStateConflictException("A terminal run cannot be cancelled"));

        mockMvc.perform(post("/api/runs/{runId}/cancel", runId))
                .andExpect(status().isConflict())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .content().contentType("application/problem+json"));
    }
}
