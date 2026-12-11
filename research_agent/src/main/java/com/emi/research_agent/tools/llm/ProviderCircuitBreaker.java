package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.common.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ProviderCircuitBreaker {
    private final Clock clock;
    private final int failureThreshold;
    private final Duration openDuration;
    private final ConcurrentHashMap<String, State> states = new ConcurrentHashMap<>();

    public ProviderCircuitBreaker(
            Clock clock,
            @Value("${research.tools.circuit-breaker.failure-threshold:5}") int failureThreshold,
            @Value("${research.tools.circuit-breaker.open-duration:30s}") Duration openDuration
    ) {
        this.clock = clock;
        this.failureThreshold = failureThreshold;
        this.openDuration = openDuration;
    }

    public synchronized void beforeCall(String provider) {
        State state = states.get(provider);
        if (state == null || state.openUntil == null) {
            return;
        }
        if (clock.instant().isBefore(state.openUntil)) {
            throw new LlmClient.ProviderException("Provider circuit is open: " + provider, false);
        }
        if (state.probeInProgress) {
            throw new LlmClient.ProviderException("Provider circuit is testing recovery: " + provider, false);
        }
        state.probeInProgress = true;
    }

    public synchronized void recordSuccess(String provider) {
        states.remove(provider);
    }

    public synchronized void recordFailure(String provider) {
        State state = states.computeIfAbsent(provider, ignored -> new State());
        state.probeInProgress = false;
        state.failures++;
        if (state.failures >= failureThreshold) {
            state.openUntil = clock.instant().plus(openDuration);
        }
    }

    public synchronized void releaseProbe(String provider) {
        State state = states.get(provider);
        if (state != null) {
            state.probeInProgress = false;
        }
    }

    private static final class State {
        private int failures;
        private Instant openUntil;
        private boolean probeInProgress;
    }
}
