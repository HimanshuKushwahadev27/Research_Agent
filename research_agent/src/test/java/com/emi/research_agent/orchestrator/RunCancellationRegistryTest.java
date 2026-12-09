package com.emi.research_agent.orchestrator;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RunCancellationRegistryTest {
    @Test
    void cancellationIsObservedAtTheNextCooperativeBoundary() {
        var registry = new RunCancellationRegistry();
        UUID runId = UUID.randomUUID();

        registry.cancel(runId);
        assertThatThrownBy(() -> registry.check(runId))
                .isInstanceOf(RunCancellationRegistry.RunCancelledException.class);

        registry.clear(runId);
        assertThatCode(() -> registry.check(runId)).doesNotThrowAnyException();
    }
}
