package com.emi.research_agent.orchestrator;

import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.common.Clock;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class RunRecoveryServiceTest {
    @Test
    void marksPersistedActiveRunsInterruptedAtStartup() {
        var store = mock(ResearchStore.class);
        var id = UUID.randomUUID();
        var now = Instant.parse("2026-06-01T00:00:00Z");
        when(store.findRunsByStates(any())).thenReturn(List.of(new ResearchStore.RunRecord(
                id,
                "{\"name\":\"Example\"}",
                "{}",
                com.emi.research_agent.assemble.Brief.Status.PARTIAL,
                RunState.RESEARCHING,
                now,
                now)));
        Clock clock = () -> now;

        new RunRecoveryService(store, clock).recoverOnStartup();

        verify(store).updateRunState(eq(id), eq(RunState.INTERRUPTED), eq(now));
    }
}
