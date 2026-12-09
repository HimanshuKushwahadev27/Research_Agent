package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.common.Clock;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

class ProviderCircuitBreakerTest {
    @Test
    void opensAfterRepeatedProviderFailuresAndAllowsOneRecoveryProbe() {
        var now = new AtomicReference<>(Instant.parse("2026-06-01T00:00:00Z"));
        var breaker = new ProviderCircuitBreaker(() -> now.get(), 2, Duration.ofSeconds(30));

        breaker.beforeCall("groq");
        breaker.recordFailure("groq");
        breaker.beforeCall("groq");
        breaker.recordFailure("groq");
        assertThatThrownBy(() -> breaker.beforeCall("groq"))
                .isInstanceOf(LlmClient.ProviderException.class)
                .hasMessageContaining("circuit is open");

        now.set(now.get().plusSeconds(30));
        breaker.beforeCall("groq");
        assertThatThrownBy(() -> breaker.beforeCall("groq"))
                .isInstanceOf(LlmClient.ProviderException.class)
                .hasMessageContaining("testing recovery");

        breaker.recordSuccess("groq");
        assertThatCode(() -> breaker.beforeCall("groq")).doesNotThrowAnyException();
    }
}
