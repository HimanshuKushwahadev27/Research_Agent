package com.emi.research_agent.research;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.identify.CompanyIdentificationResult;

import java.util.Objects;
import java.util.UUID;

//loops input parameters for a research run, including the resolved entity and the brief limits
public record ResearchLoopRequest(
        UUID runId,
        CompanyIdentificationResult.Identity resolvedEntity,
        Brief.Limits limits
) {
    public ResearchLoopRequest {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(resolvedEntity, "resolvedEntity");
        Objects.requireNonNull(limits, "limits");
        if (limits.maxTokens() < 1 || limits.maxCostUsd() == null || limits.maxCostUsd().signum() <= 0
                || limits.maxSeconds() < 1) {
            throw new IllegalArgumentException("run token, cost, and time limits must be positive");
        }
    }
}
