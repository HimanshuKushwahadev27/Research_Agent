package com.emi.research_agent.orchestrator;

import com.emi.research_agent.assemble.Brief;

import java.util.Objects;

public record ResearchRunRequest(Brief.CompanyInput companyInput, Brief.Limits limits, boolean nonInteractive) {
    public ResearchRunRequest(Brief.CompanyInput companyInput, Brief.Limits limits) {
        this(companyInput, limits, false);
    }

    public ResearchRunRequest {
        Objects.requireNonNull(companyInput, "companyInput");
        if (companyInput.name() == null || companyInput.name().isBlank()) {
            throw new IllegalArgumentException("company name is required");
        }
        if (limits != null && (limits.maxTokens() < 1 || limits.maxCostUsd() == null
                || limits.maxCostUsd().signum() <= 0
                || limits.maxSeconds() < 1)) {
            throw new IllegalArgumentException("run token, cost, and time limits must be positive");
        }
    }
}
