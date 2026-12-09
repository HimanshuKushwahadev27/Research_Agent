package com.emi.research_agent.budget;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class InMemoryBudgetManager implements BudgetManager {
    private static final BigDecimal TOKENS_PER_MILLION = new BigDecimal("1000000");

    private final ToolClientProperties properties;
    private final Clock clock;
    private final RunBudgetProperties budgetProperties;
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<UsageCharge>> charges = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, RunBudget> runs = new ConcurrentHashMap<>();

    public InMemoryBudgetManager(
            ToolClientProperties properties,
            Clock clock,
            RunBudgetProperties budgetProperties
    ) {
        this.properties = properties;
        this.clock = clock;
        this.budgetProperties = budgetProperties;
    }

    @Override
    public void beginRun(UUID runId, Brief.Limits limits) {
        runs.put(runId, new RunBudget(limits, clock.instant(), Phase.RESEARCH));
    }

    @Override
    public void setPhase(UUID runId, Phase phase) {
        RunBudget run = runs.get(runId);
        if (run != null) {
            run.phase = phase;
        }
    }

    @Override
    public void checkBeforeCall(
            UUID runId,
            String tool,
            String model,
            long estimatedInputTokens,
            long maxOutputTokens
    ) {
        if (estimatedInputTokens < 0 || maxOutputTokens < 0) {
            throw new IllegalArgumentException("token estimates cannot be negative");
        }
        Optional<RunBudgetLimitException.Limit> limit = reachedLimit(runId);
        if (limit.isPresent()) {
            throw new RunBudgetLimitException(limit.get());
        }
        RunBudget run = runs.get(runId);
        if (run == null || model == null || (estimatedInputTokens == 0 && maxOutputTokens == 0)) {
            return;
        }
        long reserved = reservedTokens(run);
        long allowedTokens = run.limits.maxTokens() - reserved;
        long usedTokens = totalTokens(runId);
        long availableTokens = Math.max(0, allowedTokens - usedTokens);
        if (estimatedInputTokens > availableTokens
                || maxOutputTokens > availableTokens - estimatedInputTokens) {
            throw new RunBudgetLimitException(RunBudgetLimitException.Limit.TOKENS);
        }
        BigDecimal reservedCost = run.phase == Phase.FINALIZATION
                ? BigDecimal.ZERO
                : run.limits.maxCostUsd().multiply(budgetProperties.getVerificationAssemblyReserve());
        BigDecimal allowedCost = run.limits.maxCostUsd().subtract(reservedCost);
        BigDecimal estimatedCost = estimateCost(model, estimatedInputTokens, maxOutputTokens);
        if (totalCostUsd(runId).add(estimatedCost).compareTo(allowedCost) > 0) {
            throw new RunBudgetLimitException(RunBudgetLimitException.Limit.COST);
        }
    }

    @Override
    public Optional<RunBudgetLimitException.Limit> reachedLimit(UUID runId) {
        RunBudget run = runs.get(runId);
        if (run == null) {
            return Optional.empty();
        }
        if (!clock.instant().isBefore(run.startedAt.plusSeconds(run.limits.maxSeconds()))) {
            return Optional.of(RunBudgetLimitException.Limit.TIME);
        }
        if (totalTokens(runId) >= run.limits.maxTokens() - reservedTokens(run)) {
            return Optional.of(RunBudgetLimitException.Limit.TOKENS);
        }
        BigDecimal reservedCost = run.phase == Phase.FINALIZATION
                ? BigDecimal.ZERO
                : run.limits.maxCostUsd().multiply(budgetProperties.getVerificationAssemblyReserve());
        if (totalCostUsd(runId).compareTo(run.limits.maxCostUsd().subtract(reservedCost)) >= 0) {
            return Optional.of(RunBudgetLimitException.Limit.COST);
        }
        return Optional.empty();
    }

    @Override
    public void restoreCharges(UUID runId, List<UsageCharge> restoredCharges) {
        charges.put(runId, new CopyOnWriteArrayList<>(restoredCharges.stream()
                .map(charge -> new UsageCharge(
                        runId,
                        charge.tool(),
                        charge.model(),
                        charge.inputTokens(),
                        charge.outputTokens(),
                        estimateCost(charge.model(), charge.inputTokens(), charge.outputTokens()),
                        charge.chargedAt()))
                .toList()));
    }

    @Override
    public UsageCharge charge(UUID runId, String tool, String model, long inputTokens, long outputTokens) {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts cannot be negative");
        }
        var charge = new UsageCharge(
                runId, tool, model, inputTokens, outputTokens, estimateCost(model, inputTokens, outputTokens),
                clock.instant());
        charges.computeIfAbsent(runId, ignored -> new CopyOnWriteArrayList<>()).add(charge);
        return charge;
    }

    @Override
    public List<UsageCharge> charges(UUID runId) {
        return List.copyOf(charges.getOrDefault(runId, new CopyOnWriteArrayList<>()));
    }

    @Override
    public BigDecimal totalCostUsd(UUID runId) {
        return charges(runId).stream()
                .map(UsageCharge::estimatedCostUsd)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Override
    public RunBudgetReport report(UUID runId, long elapsedMillis, int searches, int pagesFetched, int pagesFailed) {
        Map<String, List<UsageCharge>> byModel = new HashMap<>();
        charges(runId).forEach(charge ->
                byModel.computeIfAbsent(charge.model(), ignored -> new ArrayList<>()).add(charge));
        List<RunBudgetReport.ModelUsage> modelUsages = byModel.entrySet().stream()
                .map(entry -> new RunBudgetReport.ModelUsage(
                        entry.getKey(),
                        sumTokens(entry.getValue(), true),
                        sumTokens(entry.getValue(), false),
                        entry.getValue().stream().map(UsageCharge::estimatedCostUsd)
                                .reduce(BigDecimal.ZERO, BigDecimal::add)))
                .sorted(Comparator.comparing(RunBudgetReport.ModelUsage::model))
                .toList();
        return new RunBudgetReport(
                sumTokens(charges(runId), true),
                sumTokens(charges(runId), false),
                totalCostUsd(runId),
                elapsedMillis,
                searches,
                pagesFetched,
                pagesFailed,
                modelUsages);
    }

    private long totalTokens(UUID runId) {
        return charges(runId).stream()
                .mapToLong(charge -> saturatedAdd(charge.inputTokens(), charge.outputTokens()))
                .reduce(0, InMemoryBudgetManager::saturatedAdd);
    }

    private long sumTokens(List<UsageCharge> items, boolean input) {
        return items.stream()
                .mapToLong(charge -> input ? charge.inputTokens() : charge.outputTokens())
                .reduce(0, InMemoryBudgetManager::saturatedAdd);
    }

    private long reservedTokens(RunBudget run) {
        return run.phase == Phase.FINALIZATION
                ? 0
                : BigDecimal.valueOf(run.limits.maxTokens())
                        .multiply(budgetProperties.getVerificationAssemblyReserve())
                        .setScale(0, RoundingMode.CEILING)
                        .longValueExact();
    }

    private static long saturatedAdd(long left, long right) {
        if (Long.MAX_VALUE - left < right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    private BigDecimal estimateCost(String model, long inputTokens, long outputTokens) {
        var pricing = properties.pricing().models().get(model);
        return pricing == null
                ? BigDecimal.ZERO
                : pricing.inputUsdPerMillion().multiply(BigDecimal.valueOf(inputTokens))
                        .add(pricing.outputUsdPerMillion().multiply(BigDecimal.valueOf(outputTokens)))
                        .divide(TOKENS_PER_MILLION, 12, RoundingMode.HALF_UP);
    }

    private static final class RunBudget {
        private final Brief.Limits limits;
        private final Instant startedAt;
        private volatile Phase phase;

        private RunBudget(Brief.Limits limits, Instant startedAt, Phase phase) {
            this.limits = limits;
            this.startedAt = startedAt;
            this.phase = phase;
        }
    }
}
