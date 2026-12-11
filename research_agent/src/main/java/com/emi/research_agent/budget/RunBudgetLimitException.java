package com.emi.research_agent.budget;

import com.emi.research_agent.tools.llm.LlmClient;

public class RunBudgetLimitException extends LlmClient.ProviderException {
    private final Limit limit;
    private final String stage;

    public RunBudgetLimitException(Limit limit) {
        this(limit, null);
    }

    public RunBudgetLimitException(Limit limit, String stage) {
        super(stage == null
                ? "Run " + limit.name().toLowerCase() + " limit reached"
                : "Call budget for " + stage + " reached", false);
        this.limit = limit;
        this.stage = stage;
    }

    public Limit limit() {
        return limit;
    }

    public String stage() {
        return stage;
    }

    public enum Limit {
        TIME,
        TOKENS,
        COST,
        CALLS
    }
}
