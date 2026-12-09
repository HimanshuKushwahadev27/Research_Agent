package com.emi.research_agent.orchestrator;

import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.common.Clock;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.List;


// A service that handles the recovery of research runs that were in an active state when the application was last running. It updates the state of these runs to INTERRUPTED upon application startup.
@Service
@RequiredArgsConstructor
public class RunRecoveryService {
    private static final List<RunState> ACTIVE_STATES = List.of(
            RunState.CREATED,
            RunState.IDENTIFYING,
            RunState.PLANNING,
            RunState.RESEARCHING,
            RunState.VERIFYING,
            RunState.ASSEMBLING);

    private final ResearchStore researchStore;
    private final Clock clock;

    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        researchStore.findRunsByStates(ACTIVE_STATES).forEach(run ->
                researchStore.updateRunState(run.id(), RunState.INTERRUPTED, clock.instant()));
    }
}
