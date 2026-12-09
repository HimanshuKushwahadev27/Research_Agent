package com.emi.research_agent.orchestrator;

import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.plan.ResearchPlan;

import java.util.List;
import java.util.UUID;

public record ResearchRunResult(
        UUID runId,
        RunState state,
        BriefAssemblyResult assembly,
        RunBudgetReport usage,
        List<ResearchPlan.Question> unansweredQuestions,
        String reason
) {
    public ResearchRunResult {
        unansweredQuestions = List.copyOf(unansweredQuestions);
    }
}
