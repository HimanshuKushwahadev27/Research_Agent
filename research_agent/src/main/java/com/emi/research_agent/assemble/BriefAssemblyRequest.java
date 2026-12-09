package com.emi.research_agent.assemble;

import com.emi.research_agent.extract.ClaimExtractionResult;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.verify.ClaimVerificationResult;

import java.util.Objects;

public record BriefAssemblyRequest(
        Brief.CompanyInput companyInput,
        CompanyIdentificationResult identification,
        ResearchLoopResult research,
        ClaimExtractionResult extraction,
        ClaimVerificationResult verification,
        Brief.Limits limits,
        Brief.Usage usage
) {
    public BriefAssemblyRequest {
        Objects.requireNonNull(companyInput, "companyInput");
        Objects.requireNonNull(identification, "identification");
        Objects.requireNonNull(research, "research");
        Objects.requireNonNull(extraction, "extraction");
        Objects.requireNonNull(verification, "verification");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(usage, "usage");
    }
}
