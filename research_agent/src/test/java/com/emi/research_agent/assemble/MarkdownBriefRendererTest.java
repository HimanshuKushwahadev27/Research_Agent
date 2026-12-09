package com.emi.research_agent.assemble;

import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.verify.ClaimVerificationResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MarkdownBriefRendererTest {
    @Test
    void rendersSectionsCitationsConflictsSourcesAndStatisticsInStableOrder() {
        var sourceOne = source("https://example.com/a", "Acme employs 100 people.");
        var sourceTwo = source("https://example.com/b", "Acme employs 120 people.");
        var firstClaim = claim("claim-a", "Acme employs 100 people.", sourceOne);
        var secondClaim = claim("claim-b", "Acme employs 120 people.", sourceTwo);
        var sections = Arrays.stream(Brief.SectionKey.values())
                .map(key -> new Brief.Section(
                        key,
                        key == Brief.SectionKey.FOUNDERS_LEADERSHIP
                                ? Brief.SectionStatus.FOUND
                                : Brief.SectionStatus.NOT_FOUND,
                        key == Brief.SectionKey.FOUNDERS_LEADERSHIP
                                ? List.of(firstClaim, secondClaim)
                                : List.of()))
                .toList();
        var brief = new Brief(
                new Brief.CompanyInput("Acme", "https://example.com", "US"),
                new Brief.ResolvedEntity(
                        "Acme Corporation", List.of(), "example.com", "US", "Official domain match."),
                Brief.Status.PARTIAL,
                new Brief.Limits(10_000, new BigDecimal("1.00"), 60),
                new Brief.Usage(100, 50, new BigDecimal("0.025"), 3.5, 2, 3, 1),
                sections);
        var identification = new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                new CompanyIdentificationResult.Identity(
                        "Acme Corporation",
                        "example.com",
                        "US",
                        "Official domain match.",
                        List.of(identityEvidence())),
                List.of(),
                "Acme Corporation was selected.");
        var statistics = new ClaimVerificationResult.Statistics(2, 2, 0, 0, 0);

        String markdown = new MarkdownBriefRenderer().render(
                brief,
                "Partial because some sections have no verified claims.",
                identification,
                statistics);

        assertThat(markdown).contains("# Acme Corporation");
        assertThat(markdown).contains("Official domain match");
        assertThat(markdown).contains("[selection evidence](<https://example.com/about>)");
        assertThat(markdown).contains("**Status: PARTIAL**");
        assertThat(markdown).contains("## Founders and leadership");
        assertThat(markdown).contains("### Conflicting information");
        assertThat(markdown).contains("| Acme employs 100 people.");
        assertThat(markdown).contains("| Acme employs 120 people.");
        assertThat(markdown).contains("[1](<https://example.com/a>)");
        assertThat(markdown).contains("[2](<https://example.com/b>)");
        assertThat(markdown).contains("retrieved 2026-06-14");
        assertThat(markdown).contains("Not found in available sources");
        assertThat(markdown).contains("Claims: 2 total; 2 supported; 0 corrected; 0 removed");
        assertThat(markdown).contains("unsupported in final: 0");

        int overviewIndex = markdown.indexOf("## Overview");
        int productsIndex = markdown.indexOf("## Products and services");
        int businessModelIndex = markdown.indexOf("## Business model and customers");
        int foundersIndex = markdown.indexOf("## Founders and leadership");
        int fundingIndex = markdown.indexOf("## Funding and financials");
        int newsIndex = markdown.indexOf("## Recent news");
        int competitorsIndex = markdown.indexOf("## Competitors");
        int risksIndex = markdown.indexOf("## Risks and red flags");
        assertThat(List.of(
                overviewIndex,
                productsIndex,
                businessModelIndex,
                foundersIndex,
                fundingIndex,
                newsIndex,
                competitorsIndex,
                risksIndex))
                .isSorted();
    }

    private Brief.Claim claim(String id, String text, Brief.Source source) {
        return new Brief.Claim(
                id,
                text,
                List.of(source),
                new Brief.Verification(
                        Brief.VerificationStatus.SUPPORTED,
                        Brief.VerificationMethod.LLM,
                        "Supported."),
                "headcount-conflict");
    }

    private Brief.Source source(String url, String quote) {
        return new Brief.Source(
                url,
                "Acme source",
                "Example publisher",
                LocalDate.of(2026, 6, 10),
                Instant.parse("2026-06-14T09:30:00Z"),
                quote,
                0,
                quote.length());
    }

    private CompanyIdentificationResult.Evidence identityEvidence() {
        String quote = "Acme Corporation is the registered company name.";
        return new CompanyIdentificationResult.Evidence(
                "https://example.com/about", quote, 0, quote.length());
    }
}
