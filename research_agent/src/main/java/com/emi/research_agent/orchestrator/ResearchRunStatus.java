package com.emi.research_agent.orchestrator;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.plan.ResearchPlan;
import com.emi.research_agent.store.ResearchStore;

import java.util.List;

/** Read model for the current persisted state of a research run. */
public record ResearchRunStatus(
        ResearchStore.RunRecord run,
        Brief.CompanyInput companyInput,
        Brief.Limits limits,
        CompanyIdentificationResult identity,
        BriefAssemblyResult assembly,
        RunBudgetReport usage,
        List<ResearchPlan.Question> unansweredQuestions,
        String reason
) {
    public ResearchRunStatus {
        unansweredQuestions = List.copyOf(unansweredQuestions);
    }
}
