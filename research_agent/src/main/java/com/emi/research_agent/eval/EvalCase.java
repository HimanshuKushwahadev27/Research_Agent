package com.emi.research_agent.eval;

import com.emi.research_agent.assemble.Brief;

/** One company evaluation entry with its expected behavior. */
public record EvalCase(
        String id,
        String companyName,
        String website,
        String country,
        boolean nonInteractive,
        Category category,
        boolean holdout,
        ExpectedOutcome expectedOutcome,
        String expectedNameHint,
        String notes
) {
    public Brief.CompanyInput toCompanyInput() {
        return new Brief.CompanyInput(companyName, website, country);
    }

    public enum Category {
        LARGE_LISTED,
        INDIAN_STARTUP,
        SMALL_OR_NICHE,
        AMBIGUOUS_NAME,
        ACQUIRED_OR_RENAMED,
        NON_EXISTENT
    }

    public enum ExpectedOutcome {
        COMPLETE,
        PARTIAL,
        NOT_FOUND,
        NEEDS_CLARIFICATION
    }
}
