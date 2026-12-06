package com.emi.research_agent.budget;

import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public class InMemoryBudgetManager implements BudgetManager {
    private static final BigDecimal TOKENS_PER_MILLION = new BigDecimal("1000000");

    private final ToolClientProperties properties;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<UsageCharge>> charges = new ConcurrentHashMap<>();

    public InMemoryBudgetManager(ToolClientProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public UsageCharge charge(UUID runId, String tool, String model, long inputTokens, long outputTokens) {
        var pricing = properties.pricing().models().get(model);
        var cost = pricing == null
                ? BigDecimal.ZERO
                : pricing.inputUsdPerMillion().multiply(BigDecimal.valueOf(inputTokens))
                        .add(pricing.outputUsdPerMillion().multiply(BigDecimal.valueOf(outputTokens)))
                        .divide(TOKENS_PER_MILLION, 12, RoundingMode.HALF_UP);
        var charge = new UsageCharge(
                runId, tool, model, inputTokens, outputTokens, cost, clock.instant());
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
}
