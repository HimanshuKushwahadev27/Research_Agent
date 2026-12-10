package com.emi.research_agent.api;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.orchestrator.ResearchRunRequest;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.net.URI;
import java.util.Locale;

/** Validated input for creating a research run. */
public record RunRequest(
        @NotBlank @Size(max = 200) String companyName,
        @Size(max = 2048) String website,
        @Size(max = 100) String country,
        boolean nonInteractive,
        @Positive Long maxTokens,
        @Positive BigDecimal maxCostUsd,
        @Positive Integer maxSeconds
) {
    @AssertTrue(message = "website must be an absolute HTTP or HTTPS URL")
    public boolean isWebsiteValid() {
        if (website == null || website.isBlank()) {
            return true;
        }
        try {
            URI uri = URI.create(website);
            String scheme = uri.getScheme();
            return uri.getHost() != null && scheme != null
                    && (scheme.toLowerCase(Locale.ROOT).equals("http")
                            || scheme.toLowerCase(Locale.ROOT).equals("https"));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    ResearchRunRequest toResearchRunRequest(RunBudgetProperties defaults) {
        Brief.Limits defaultLimits = defaults.defaultLimits();
        Brief.Limits limits = new Brief.Limits(
                maxTokens == null ? defaultLimits.maxTokens() : maxTokens,
                maxCostUsd == null ? defaultLimits.maxCostUsd() : maxCostUsd,
                maxSeconds == null ? defaultLimits.maxSeconds() : maxSeconds);
        return new ResearchRunRequest(
                new Brief.CompanyInput(companyName, website, country),
                limits,
                nonInteractive);
    }
}
