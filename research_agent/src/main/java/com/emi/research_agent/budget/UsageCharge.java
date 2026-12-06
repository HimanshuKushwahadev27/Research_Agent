package com.emi.research_agent.budget;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record UsageCharge(
        UUID runId,
        String tool,
        String model,
        long inputTokens,
        long outputTokens,
        BigDecimal estimatedCostUsd,
        Instant chargedAt
) {
}
