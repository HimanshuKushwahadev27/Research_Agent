package com.emi.research_agent.api;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetReport;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.orchestrator.ResearchRunStatus;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.plan.ResearchPlan;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** API representation of a persisted run and its current progress. */
public record RunView(
        UUID id,
        RunState state,
        Brief.Status status,
        Brief.CompanyInput companyInput,
        Brief.ResolvedEntity resolvedEntity,
        List<Candidate> candidates,
        Brief.Limits limits,
        RunBudgetReport usage,
        String reason,
        List<ResearchPlan.Question> unansweredQuestions,
        Instant createdAt,
        Instant updatedAt
) {
    public RunView {
        candidates = List.copyOf(candidates);
        unansweredQuestions = List.copyOf(unansweredQuestions);
    }

    static RunView from(ResearchRunStatus status) {
        CompanyIdentificationResult identity = status.identity();
        Brief.ResolvedEntity resolved = status.assembly() != null && status.assembly().brief() != null
                ? status.assembly().brief().resolvedEntity()
                : identity == null || identity.resolvedEntity() == null
                        ? null
                        : new Brief.ResolvedEntity(
                                identity.resolvedEntity().canonicalName(),
                                List.of(),
                                identity.resolvedEntity().domain(),
                                identity.resolvedEntity().country(),
                                identity.resolvedEntity().selectionReason());
        List<Candidate> candidates = identity == null
                ? List.of()
                : java.util.stream.IntStream.range(0, identity.candidates().size())
                        .mapToObj(index -> Candidate.from(index, identity.candidates().get(index)))
                        .toList();
        var run = status.run();
        return new RunView(
                run.id(),
                run.state(),
                run.status(),
                status.companyInput(),
                resolved,
                candidates,
                status.limits(),
                status.usage(),
                status.reason(),
                status.unansweredQuestions(),
                run.createdAt(),
                run.updatedAt());
    }

    public record Candidate(
            String id,
            String canonicalName,
            String domain,
            String country,
            String selectionReason
    ) {
        private static Candidate from(int index, CompanyIdentificationResult.Identity identity) {
            return new Candidate(
                    "candidate-" + (index + 1),
                    identity.canonicalName(),
                    identity.domain(),
                    identity.country(),
                    identity.selectionReason());
        }
    }
}
