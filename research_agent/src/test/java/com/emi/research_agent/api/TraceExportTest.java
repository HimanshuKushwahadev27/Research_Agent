package com.emi.research_agent.api;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TraceExportTest {
    private final ResearchStore store = mock(ResearchStore.class);
    private final UUID runId = UUID.randomUUID();
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(new TraceController(store, new SecretRedactor()))
                .setControllerAdvice(new ApiExceptionHandler(new SecretRedactor()))
                .build();
    }

    @Test
    void redactsAuthorizationAndApiKeyValuesInTraceExport() throws Exception {
        var now = Instant.parse("2026-12-10T12:00:00Z");
        when(store.findRun(runId)).thenReturn(java.util.Optional.of(new ResearchStore.RunRecord(
                runId,
                "{}",
                Brief.Status.PARTIAL,
                RunState.CREATED,
                now,
                now)));
        when(store.findTraceEvents(runId)).thenReturn(List.of(new ResearchStore.TraceEventRecord(
                UUID.randomUUID(),
                runId,
                "TOOL_CALL",
                "test-tool",
                "{\"header\":\"Authorization: Bearer abc123\"}",
                "{\"api_key\":\"SECRET\",\"secret\":\"TOPSECRET\",\"password\":\"PASS123\",\"stepKey\":\"safe-step\",\"key=private\":\"safe\"}",
                1,
                2,
                3,
                "SUCCESS",
                "api_key=SECRET",
                now)));

        String response = mockMvc.perform(get("/api/runs/{runId}/trace", runId))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(response).doesNotContain("abc123", "SECRET", "TOPSECRET", "PASS123", "private");
        assertThat(response).contains("safe-step");
        assertThat(response).contains("[REDACTED]");
    }
}
