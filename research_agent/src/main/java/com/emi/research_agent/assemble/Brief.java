package com.emi.research_agent.assemble;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record Brief(
        CompanyInput companyInput,
        ResolvedEntity resolvedEntity,
        Status status,
        Limits limits,
        Usage usage,
        List<Section> sections
) {
    public Brief {
        sections = List.copyOf(sections);
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record CompanyInput(String name, String website, String country) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record ResolvedEntity(
            String canonicalName,
            List<String> aliases,
            String domain,
            String country,
            String selectionReason
    ) {
        public ResolvedEntity {
            aliases = List.copyOf(aliases);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Limits(long maxTokens, BigDecimal maxCostUsd, int maxSeconds) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Usage(
            long inputTokens,
            long outputTokens,
            BigDecimal estimatedCostUsd,
            double elapsedSeconds,
            int searches,
            int pagesFetched,
            int pagesFailed,
            int claimsExtracted,
            int claimsSupported,
            int claimsRemoved,
            int claimsUnverified,
            String verificationFailureReason
    ) {
        public Usage(
                long inputTokens,
                long outputTokens,
                BigDecimal estimatedCostUsd,
                double elapsedSeconds,
                int searches,
                int pagesFetched,
                int pagesFailed
        ) {
            this(inputTokens, outputTokens, estimatedCostUsd, elapsedSeconds, searches, pagesFetched, pagesFailed,
                    0, 0, 0, 0, null);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Section(SectionKey key, SectionStatus status, List<Claim> claims) {
        public Section {
            claims = List.copyOf(claims);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Claim(
            String id,
            String text,
            List<Source> sources,
            Verification verification,
            String conflictGroupId
    ) {
        public Claim {
            sources = List.copyOf(sources);
        }
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Source(
            String url,
            String title,
            String publisher,
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd")
            LocalDate publishedDate,
            @JsonFormat(shape = JsonFormat.Shape.STRING)
            Instant retrievedAt,
            String evidenceQuote,
            int evidenceStart,
            int evidenceEnd
    ) {
    }

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    public record Verification(VerificationStatus status, VerificationMethod method, String note) {
    }

    public enum Status {
        @JsonProperty("complete")
        COMPLETE,
        @JsonProperty("partial")
        PARTIAL,
        @JsonProperty("not_found")
        NOT_FOUND,
        @JsonProperty("needs_clarification")
        NEEDS_CLARIFICATION
    }

    public enum SectionKey {
        @JsonProperty("overview")
        OVERVIEW,
        @JsonProperty("products_services")
        PRODUCTS_SERVICES,
        @JsonProperty("business_model_customers")
        BUSINESS_MODEL_CUSTOMERS,
        @JsonProperty("founders_leadership")
        FOUNDERS_LEADERSHIP,
        @JsonProperty("funding_financials")
        FUNDING_FINANCIALS,
        @JsonProperty("recent_news")
        RECENT_NEWS,
        @JsonProperty("competitors")
        COMPETITORS,
        @JsonProperty("risks_red_flags")
        RISKS_RED_FLAGS
    }

    public enum SectionStatus {
        @JsonProperty("found")
        FOUND,
        @JsonProperty("partial")
        PARTIAL,
        @JsonProperty("not_found")
        NOT_FOUND
    }

    public enum VerificationStatus {
        PENDING,
        SUPPORTED,
        PARTIALLY_SUPPORTED,
        NOT_SUPPORTED,
        CONTRADICTED
    }

    public enum VerificationMethod {
        NONE,
        RULE,
        LLM
    }
}
