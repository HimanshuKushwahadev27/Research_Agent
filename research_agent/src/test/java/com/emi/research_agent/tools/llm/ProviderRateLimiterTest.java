package com.emi.research_agent.tools.llm;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.tools.config.ToolClientProperties;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProviderRateLimiterTest {
    @Test
    void suppliesFreeTierDefaultsForGeminiAndGroq() {
        var gemini = new ToolClientProperties.ProviderConfig(
                "key", "https://example.test", "gemini-3.5-flash-lite", Duration.ofSeconds(1), 1024);
        var groq = new ToolClientProperties.ProviderConfig(
                "key", "https://example.test", "openai/gpt-oss-20b", Duration.ofSeconds(1), 1024);

        assertThat(gemini.minInterval()).isEqualTo(Duration.ofMillis(4500));
        assertThat(groq.minInterval()).isEqualTo(Duration.ofSeconds(2));
        assertThat(groq.maxTokensPerMinute()).isEqualTo(6000);
    }

    @Test
    void rejectsTokenWindowWaitThatWouldExceedRunTimeBudget() throws InterruptedException {
        UUID runId = UUID.randomUUID();
        BudgetManager budget = mock(BudgetManager.class);
        when(budget.remainingTime(runId)).thenReturn(Optional.of(Duration.ofSeconds(1)));
        var limiter = new ProviderRateLimiter(budget);

        limiter.acquire(runId, Duration.ZERO, 4_000, 6_000);

        assertThatThrownBy(() -> limiter.acquire(runId, Duration.ZERO, 3_000, 6_000))
                .isInstanceOf(RunBudgetLimitException.class)
                .extracting(error -> ((RunBudgetLimitException) error).limit())
                .isEqualTo(RunBudgetLimitException.Limit.TIME);
    }

    @Test
    void rejectsAnIndividualRequestLargerThanTokenWindow() {
        var limiter = new ProviderRateLimiter(null);

        assertThatThrownBy(() -> limiter.acquire(UUID.randomUUID(), Duration.ZERO, 6_001, 6_000))
                .isInstanceOf(LlmClient.ProviderException.class)
                .hasMessageContaining("exceeds");
    }
}
