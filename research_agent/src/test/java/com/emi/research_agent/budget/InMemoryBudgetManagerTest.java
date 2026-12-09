package com.emi.research_agent.budget;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InMemoryBudgetManagerTest {
    @Test
    void preservesTwentyPercentForFinalizationAndAllowsItAfterResearch() {
        var now = new AtomicReference<>(Instant.parse("2026-06-01T00:00:00Z"));
        var manager = manager(() -> now.get());
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(100, "1.00", 60));

        assertThatThrownBy(() -> manager.checkBeforeCall(runId, "gemini", "model", 1, 80))
                .isInstanceOf(RunBudgetLimitException.class)
                .extracting(exception -> ((RunBudgetLimitException) exception).limit())
                .isEqualTo(RunBudgetLimitException.Limit.TOKENS);

        manager.setPhase(runId, BudgetManager.Phase.FINALIZATION);
        manager.checkBeforeCall(runId, "groq", "model", 1, 99);
    }

    @Test
    void stopsCallsWhenTimeBudgetExpiresAndReportsUsageByModel() {
        var now = new AtomicReference<>(Instant.parse("2026-06-01T00:00:00Z"));
        var manager = manager(() -> now.get());
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(1_000, "1.00", 10));
        manager.charge(runId, "gemini", "model-a", 40, 60);
        manager.charge(runId, "groq", "model-b", 10, 5);
        now.set(now.get().plusSeconds(10));

        assertThat(manager.reachedLimit(runId))
                .contains(RunBudgetLimitException.Limit.TIME);
        var report = manager.report(runId, 10_000, 2, 1, 3);
        assertThat(report.inputTokens()).isEqualTo(50);
        assertThat(report.outputTokens()).isEqualTo(65);
        assertThat(report.searches()).isEqualTo(2);
        assertThat(report.pagesFetched()).isEqualTo(1);
        assertThat(report.pagesFailed()).isEqualTo(3);
        assertThat(report.models()).extracting(RunBudgetReport.ModelUsage::model)
                .containsExactly("model-a", "model-b");
    }

    @Test
    void enforcesReservedCostBeforeTheProviderCall() {
        var manager = manager(() -> Instant.parse("2026-06-01T00:00:00Z"));
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(2_000_000, "1.00", 60));
        manager.charge(runId, "gemini", "model-a", 0, 800_000);

        assertThatThrownBy(() -> manager.checkBeforeCall(runId, "gemini", "model-a", 0, 1))
                .isInstanceOf(RunBudgetLimitException.class)
                .extracting(exception -> ((RunBudgetLimitException) exception).limit())
                .isEqualTo(RunBudgetLimitException.Limit.COST);

        manager.setPhase(runId, BudgetManager.Phase.FINALIZATION);
        manager.checkBeforeCall(runId, "groq", "model-b", 0, 100_000);
    }

    private InMemoryBudgetManager manager(Clock clock) {
        var properties = new ToolClientProperties(
                null, null, null, null, null,
                new ToolClientProperties.PricingConfig(Map.of(
                        "model-a", new ToolClientProperties.ModelPrice(
                                BigDecimal.ZERO, new BigDecimal("1.00")),
                        "model-b", new ToolClientProperties.ModelPrice(
                                BigDecimal.ZERO, new BigDecimal("1.00")))));
        return new InMemoryBudgetManager(properties, clock, new RunBudgetProperties());
    }

    private Brief.Limits limits(long tokens, String cost, int seconds) {
        return new Brief.Limits(tokens, new BigDecimal(cost), seconds);
    }
}
