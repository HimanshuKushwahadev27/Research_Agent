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
import java.util.concurrent.FutureTask;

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
    void appliesSeparateReservesAcrossResearchExtractionAndFinalization() {
        var manager = manager(() -> Instant.parse("2026-06-01T00:00:00Z"));
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(100, "1.00", 60));

        assertThatThrownBy(() -> manager.checkBeforeCall(runId, "gemini", "model-a", 0, 61))
                .isInstanceOf(RunBudgetLimitException.class);
        manager.setPhase(runId, BudgetManager.Phase.EXTRACTION);
        manager.checkBeforeCall(runId, "gemini", "model-a", 0, 80);

        manager.setPhase(runId, BudgetManager.Phase.FINALIZATION);
        manager.checkBeforeCall(runId, "groq", "model-a", 0, 100);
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
    void stopsResearchAtConfiguredTimeReserveBoundary() {
        var now = new AtomicReference<>(Instant.parse("2026-06-01T00:00:00Z"));
        var properties = new RunBudgetProperties();
        properties.setTimeReserve(new BigDecimal("0.40"));
        var manager = new InMemoryBudgetManager(
                new ToolClientProperties(null, null, null, null, null,
                        new ToolClientProperties.PricingConfig(Map.of())),
                () -> now.get(),
                properties);
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(1_000, "1.00", 10));

        now.set(now.get().plusSeconds(5));
        assertThat(manager.researchTimeReserveReached(runId)).isFalse();
        now.set(now.get().plusSeconds(1));
        assertThat(manager.researchTimeReserveReached(runId)).isTrue();
        assertThat(manager.reachedLimit(runId)).isEmpty();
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

    @Test
    void reservesEstimatedUsageAcrossConcurrentProviderCalls() throws Exception {
        var manager = manager(() -> Instant.parse("2026-06-01T00:00:00Z"));
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(100, "1.00", 60));
        manager.reserveCall(runId, "gemini", "model-a", 20, 20);

        var competingCall = new FutureTask<>(() -> {
            try {
                manager.reserveCall(runId, "gemini", "model-a", 30, 30);
                return null;
            } catch (RunBudgetLimitException exception) {
                return exception.limit();
            }
        });
        Thread worker = new Thread(competingCall);
        worker.start();

        assertThat(competingCall.get()).isEqualTo(RunBudgetLimitException.Limit.TOKENS);
        manager.releaseCallReservation(runId);
        manager.reserveCall(runId, "gemini", "model-a", 20, 30);
        manager.charge(runId, "gemini", "model-a", 20, 30);

        assertThat(manager.reachedLimit(runId)).isEmpty();
    }

    @Test
    void reservesEstimatedCostAcrossConcurrentProviderCalls() {
        var manager = manager(() -> Instant.parse("2026-06-01T00:00:00Z"));
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(2_000_000, "1.00", 60));
        manager.setPhase(runId, BudgetManager.Phase.EXTRACTION);

        assertThatThrownBy(() -> manager.reserveCall(runId, "gemini", "model-a", 0, 900_000))
                .isInstanceOf(RunBudgetLimitException.class)
                .extracting(exception -> ((RunBudgetLimitException) exception).limit())
                .isEqualTo(RunBudgetLimitException.Limit.COST);
    }

    @Test
    void enforcesStageCapsAndPreservesFutureStageReservations() {
        var properties = new RunBudgetProperties();
        properties.setMaxLlmCallsPerRun(10);
        properties.setIdentifyLlmCalls(2);
        properties.setResearchLlmCalls(4);
        properties.setExtractLlmCalls(2);
        properties.setJudgeLlmCalls(2);
        var manager = new InMemoryBudgetManager(
                new ToolClientProperties(null, null, null, null, null,
                        new ToolClientProperties.PricingConfig(Map.of())),
                () -> Instant.parse("2026-06-01T00:00:00Z"),
                properties);
        UUID runId = UUID.randomUUID();
        manager.beginRun(runId, limits(10_000, "1.00", 60));

        makeCalls(manager, runId, 2);
        assertThat(manager.callUsage(runId, BudgetManager.Phase.IDENTIFY))
                .isEqualTo(new BudgetManager.CallUsage(2, 0));
        assertThatThrownBy(() -> manager.reserveCall(runId, "gemini", "model-a", 1, 1))
                .isInstanceOf(RunBudgetLimitException.class)
                .satisfies(error -> {
                    var limit = (RunBudgetLimitException) error;
                    assertThat(limit.limit()).isEqualTo(RunBudgetLimitException.Limit.CALLS);
                    assertThat(limit.stage()).isEqualTo("identify");
                });

        manager.setPhase(runId, BudgetManager.Phase.FINALIZATION);
        makeCalls(manager, runId, 6);
        assertThatThrownBy(() -> manager.reserveCall(runId, "groq", "model-b", 1, 1))
                .isInstanceOf(RunBudgetLimitException.class)
                .satisfies(error -> assertThat(((RunBudgetLimitException) error).limit())
                        .isEqualTo(RunBudgetLimitException.Limit.CALLS));
        assertThat(manager.callUsage(runId, BudgetManager.Phase.JUDGE).remaining()).isEqualTo(2);
    }

    @Test
    void preservesCallCountsWhenTheRunIsResumedAndLatchesQuotaByModel() {
        var manager = manager(() -> Instant.parse("2026-06-01T00:00:00Z"));
        UUID runId = UUID.randomUUID();
        var runLimits = limits(10_000, "1.00", 60);
        manager.beginRun(runId, runLimits);
        manager.setPhase(runId, BudgetManager.Phase.IDENTIFY);
        makeCalls(manager, runId, 1);
        manager.beginRun(runId, runLimits);

        assertThat(manager.callUsage(runId, BudgetManager.Phase.IDENTIFY).used()).isEqualTo(1);
        manager.latchDailyQuotaExhausted("Gemini-Test");
        assertThat(manager.isDailyQuotaExhausted("gemini-test")).isTrue();
        assertThat(manager.isAnyDailyQuotaExhausted()).isTrue();
    }

    private void makeCalls(InMemoryBudgetManager manager, UUID runId, int count) {
        for (int index = 0; index < count; index++) {
            manager.reserveCall(runId, "gemini", "model-a", 1, 1);
            manager.commitCallReservation(runId);
            manager.releaseCallReservation(runId);
        }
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
