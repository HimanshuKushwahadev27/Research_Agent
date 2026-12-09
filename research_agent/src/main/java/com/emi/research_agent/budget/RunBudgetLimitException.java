package com.emi.research_agent.budget;

import com.emi.research_agent.tools.llm.LlmClient;

public class RunBudgetLimitException extends LlmClient.ProviderException {
    private final Limit limit;

    public RunBudgetLimitException(Limit limit) {
        super("Run " + limit.name().toLowerCase() + " limit reached", false);
        this.limit = limit;
    }

    public Limit limit() {
        return limit;
    }

    public enum Limit {
        TIME,
        TOKENS,
        COST
    }
}
