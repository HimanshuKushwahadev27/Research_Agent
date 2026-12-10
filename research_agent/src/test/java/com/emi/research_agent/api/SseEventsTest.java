package com.emi.research_agent.api;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.ResearchRunStatus;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.research.ResearchProgressEvent;
import com.emi.research_agent.research.SpringResearchProgressPublisher;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.common.Clock;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

class SseEventsTest {
    private final UUID runId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-10T12:00:00Z");
    private final ResearchRunService runService = mock(ResearchRunService.class);
    private final ResearchStore store = mock(ResearchStore.class);
    private final List<ResearchStore.TraceEventRecord> events = new CopyOnWriteArrayList<>();
    private SpringResearchProgressPublisher publisher;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        when(runService.status(runId)).thenReturn(status());
        when(store.findTraceEvents(runId)).thenAnswer(ignored -> List.copyOf(events));
        org.mockito.Mockito.doAnswer(invocation -> {
            events.add(invocation.getArgument(0));
            return null;
        }).when(store).saveTraceEvent(org.mockito.ArgumentMatchers.any());
        Clock clock = () -> now;
        ApplicationEventPublisher springEvents = ignored -> { };
        publisher = new SpringResearchProgressPublisher(
                springEvents, store, new ObjectMapper().findAndRegisterModules(), new SecretRedactor(), clock);
        mockMvc = MockMvcBuilders.standaloneSetup(new RunEventsController(runService, publisher)).build();
    }

    @Test
    void streamsLiveProgressInOrderAndCompletesWithDone() throws Exception {
        MvcResult request = connect();
        publisher.publish(event("SEARCH_STARTED", "Searching funding news."));
        publisher.publish(event("CLAIM_VERIFICATION_STARTED", "Verifying 14 claims."));
        publisher.publish(event("RUN_DONE", "Run finished with status COMPLETED."));

        String response = dispatch(request);
        assertThat(response.indexOf("Searching funding news"))
                .isLessThan(response.indexOf("Verifying 14 claims"));
        assertThat(response).contains("event:done", "Run finished with status COMPLETED");
    }

    @Test
    void replaysPersistedProgressForLateClients() throws Exception {
        publisher.publish(event("SEARCH_STARTED", "Searching funding news."));
        publisher.publish(event("CLAIM_VERIFICATION_STARTED", "Verifying 14 claims."));
        publisher.publish(event("RUN_DONE", "Run finished with status COMPLETED."));
        when(runService.status(runId)).thenReturn(status(RunState.COMPLETED));

        String response = dispatch(connect());
        assertThat(response.indexOf("Searching funding news"))
                .isLessThan(response.indexOf("Verifying 14 claims"));
        assertThat(response).contains("event:done");
    }

    @Test
    void keepsStreamOpenAcrossInterruptedResumeUntilNewRunDone() throws Exception {
        publisher.publish(event("IDENTIFY_AMBIGUOUS", "Waiting for user candidate choice."));
        publisher.publish(event("RUN_DONE", "Run finished with status AWAITING_USER."));
        when(runService.status(runId)).thenReturn(status(RunState.INTERRUPTED));

        MvcResult request = connect();
        publisher.publish(event("SEARCH_STARTED", "Searching resumed sources."));
        publisher.publish(event("RUN_DONE", "Run finished with status COMPLETED."));

        String response = dispatch(request);
        assertThat(response).contains("Searching resumed sources");
        assertThat(response).doesNotContain("AWAITING_USER");
        assertThat(response).contains("event:done", "Run finished with status COMPLETED");
    }

    private MvcResult connect() throws Exception {
        return mockMvc.perform(get("/api/runs/{runId}/events", runId)
                        .accept("text/event-stream"))
                .andExpect(request().asyncStarted())
                .andReturn();
    }

    private String dispatch(MvcResult request) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .asyncDispatch(request))
                .andReturn()
                .getResponse()
                .getContentAsString();
    }

    private ResearchProgressEvent event(String stage, String message) {
        return new ResearchProgressEvent(runId, stage, 1, null, message, now);
    }

    private ResearchRunStatus status() {
        return status(RunState.RESEARCHING);
    }

    private ResearchRunStatus status(RunState state) {
        var run = new ResearchStore.RunRecord(
                runId,
                "{\"name\":\"Acme\"}",
                "{\"companyInput\":{\"name\":\"Acme\"},\"limits\":{\"maxTokens\":100,\"maxCostUsd\":1,\"maxSeconds\":30}}",
                Brief.Status.PARTIAL,
                state,
                now,
                now);
        return new ResearchRunStatus(
                run,
                new Brief.CompanyInput("Acme", null, null),
                new Brief.Limits(100, BigDecimal.ONE, 30),
                null,
                null,
                new RunBudgetReport(0, 0, BigDecimal.ZERO, 0, 0, 0, 0, List.of()),
                List.of(),
                null);
    }
}
