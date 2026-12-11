package com.emi.research_agent.assemble;

import com.emi.research_agent.extract.AtomicClaim;
import com.emi.research_agent.extract.ClaimExtractionResult;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.research.ResearchLoopResult;
import com.emi.research_agent.verify.ClaimVerificationResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BriefAssemblerTest {
    private static final Instant NOW = Instant.parse("2026-06-15T00:00:00Z");
    private static final LocalDate RUN_DATE = LocalDate.of(2026, 6, 15);

    private ObjectMapper objectMapper;
    private BriefAssembler assembler;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        assembler = new BriefAssembler(
                objectMapper,
                new BriefSchemaValidator(objectMapper),
                () -> NOW,
                new MarkdownBriefRenderer());
    }

    @Test
    void buildsSchemaValidJsonAndMarkdownFromOnlySupportedClaims() throws Exception {
        Brief.Claim supported = verifiedClaim(
                "claim-supported",
                Brief.SectionKey.OVERVIEW,
                "Acme makes industrial sensors.",
                source("https://acme.example/products", "Acme makes industrial sensors.", RUN_DATE.minusDays(2)),
                "group-1");
        Brief.Claim pending = new Brief.Claim(
                "claim-pending",
                "Acme has 700 employees.",
                List.of(source("https://acme.example/team", "Acme has 700 employees.", RUN_DATE.minusDays(1))),
                new Brief.Verification(Brief.VerificationStatus.PENDING, Brief.VerificationMethod.NONE, null),
                null);
        var result = assembler.assemble(request(
                resolvedIdentification(),
                ResearchLoopResult.Status.COMPLETE,
                ClaimExtractionResult.Status.COMPLETE,
                verification(
                        List.of(supported, pending),
                        new ClaimVerificationResult.Statistics(2, 1, 0, 1, 0),
                        ClaimVerificationResult.Status.COMPLETE)));

        assertThat(result.status()).isEqualTo(BriefAssemblyResult.Status.PARTIAL);
        assertThat(result.brief()).isNotNull();
        assertThat(result.brief().sections()).hasSize(8);
        assertThat(result.brief().sections().getFirst().claims())
                .extracting(Brief.Claim::id)
                .containsExactly("claim-supported");
        assertThat(result.json()).contains("\"claim-supported\"");
        assertThat(result.json()).doesNotContain("claim-pending");
        assertThat(objectMapper.readTree(result.json()).path("sections").size()).isEqualTo(8);
        assertThat(result.markdown()).contains("Acme makes industrial sensors.");
        assertThat(result.markdown()).doesNotContain("Acme has 700 employees.");
        assertThat(result.markdown()).contains("Not found in available sources");
        assertThat(result.markdown()).contains("1 claim(s) removed during verification");
    }

    @Test
    void includesOnlyDatedRecentNewsAndUsesTheRunDateAsTheCutoff() throws Exception {
        Brief.Claim recentNews = verifiedClaim(
                "recent-news",
                Brief.SectionKey.RECENT_NEWS,
                "Acme opened a new office.",
                source("https://news.example/recent", "Acme opened a new office.", RUN_DATE.minusMonths(12)),
                null);
        Brief.Claim oldNews = verifiedClaim(
                "old-news",
                Brief.SectionKey.RECENT_NEWS,
                "Acme launched a product last year.",
                source("https://news.example/old", "Acme launched a product last year.", RUN_DATE.minusMonths(12).minusDays(1)),
                null);
        Brief.Claim undatedNews = verifiedClaim(
                "undated-news",
                Brief.SectionKey.RECENT_NEWS,
                "Acme announced a partnership.",
                source("https://news.example/undated", "Acme announced a partnership.", null),
                null);
        Brief.Claim futureNews = verifiedClaim(
                "future-news",
                Brief.SectionKey.RECENT_NEWS,
                "Acme will open a new office.",
                source("https://news.example/future", "Acme will open a new office.", RUN_DATE.plusDays(1)),
                null);

        var result = assembler.assemble(request(
                resolvedIdentification(),
                ResearchLoopResult.Status.COMPLETE,
                ClaimExtractionResult.Status.COMPLETE,
                verification(
                        List.of(recentNews, oldNews, undatedNews, futureNews),
                        new ClaimVerificationResult.Statistics(4, 4, 0, 0, 0),
                        ClaimVerificationResult.Status.COMPLETE)));

        JsonNode newsClaims = objectMapper.readTree(result.json())
                .path("sections").get(5).path("claims");
        assertThat(newsClaims).hasSize(1);
        assertThat(newsClaims.get(0).path("id").asText()).isEqualTo("recent-news");
        assertThat(result.markdown()).contains("Acme opened a new office.");
        assertThat(result.markdown()).doesNotContain("Acme launched a product last year.");
        assertThat(result.markdown()).doesNotContain("Acme announced a partnership.");
        assertThat(result.markdown()).doesNotContain("Acme will open a new office.");
        assertThat(result.markdown()).contains("2025-06-15");
    }

    @Test
    void marksBriefCompleteWhenEverySectionHasVerifiedClaims() {
        List<Brief.Claim> claims = Arrays.stream(Brief.SectionKey.values())
                .map(section -> verifiedClaim(
                        section.name().toLowerCase(),
                        section,
                        "Acme has verified information about " + section.name().toLowerCase() + ".",
                        source(
                                "https://acme.example/" + section.name().toLowerCase(),
                                "Acme has verified information about " + section.name().toLowerCase() + ".",
                                RUN_DATE.minusDays(1)),
                        null))
                .toList();

        var result = assembler.assemble(request(
                resolvedIdentification(),
                ResearchLoopResult.Status.COMPLETE,
                ClaimExtractionResult.Status.COMPLETE,
                verification(
                        claims,
                        new ClaimVerificationResult.Statistics(8, 8, 0, 0, 0),
                        ClaimVerificationResult.Status.COMPLETE)));

        assertThat(result.status()).isEqualTo(BriefAssemblyResult.Status.COMPLETE);
        assertThat(result.brief().status()).isEqualTo(Brief.Status.COMPLETE);
        assertThat(result.brief().sections()).allSatisfy(section -> {
            assertThat(section.status()).isEqualTo(Brief.SectionStatus.FOUND);
            assertThat(section.claims()).hasSize(1);
        });
        assertThat(result.markdown()).contains("**Status: COMPLETE**");
    }

    @Test
    void reportsTimeFailureAndUnverifiedClaimsInPartialBriefStatistics() throws Exception {
        Brief.Claim supported = verifiedClaim(
                "claim-supported",
                Brief.SectionKey.OVERVIEW,
                "Acme makes industrial sensors.",
                source("https://acme.example/products", "Acme makes industrial sensors.", RUN_DATE.minusDays(2)),
                null);
        Brief.Claim pending = new Brief.Claim(
                "claim-pending",
                "Acme employs 100 people.",
                List.of(source("https://acme.example/team", "Acme employs 100 people.", RUN_DATE.minusDays(1))),
                new Brief.Verification(Brief.VerificationStatus.PENDING, Brief.VerificationMethod.LLM,
                        "Verification failed; claim omitted."),
                null);
        var stats = new ClaimVerificationResult.Statistics(2, 1, 0, 0, 0, 1);
        var verification = new ClaimVerificationResult(
                ClaimVerificationResult.Status.PARTIAL,
                List.of(supported, pending),
                stats,
                1,
                "Run time limit reached; affected claims were omitted.");

        var result = assembler.assemble(request(
                resolvedIdentification(),
                ResearchLoopResult.Status.COMPLETE,
                ClaimExtractionResult.Status.COMPLETE,
                verification));

        JsonNode usage = objectMapper.readTree(result.json()).path("usage");
        assertThat(usage.path("claims_extracted").asInt()).isEqualTo(2);
        assertThat(usage.path("claims_supported").asInt()).isEqualTo(1);
        assertThat(usage.path("claims_removed").asInt()).isZero();
        assertThat(usage.path("claims_unverified").asInt()).isEqualTo(1);
        assertThat(result.explanation())
                .contains("1 claim(s) could not be verified and were omitted")
                .contains("Run time limit reached");
        assertThat(result.markdown())
                .contains("1 unverified and omitted")
                .contains("Run time limit reached")
                .doesNotContain("Acme employs 100 people.");
    }

    @Test
    void returnsNoBriefForUnresolvedIdentity() {
        var result = assembler.assemble(request(
                new CompanyIdentificationResult(
                        CompanyIdentificationResult.Status.NOT_FOUND,
                        null,
                        List.of(),
                        "No reliable sources identified this company."),
                ResearchLoopResult.Status.PARTIAL,
                ClaimExtractionResult.Status.PARTIAL,
                verification(
                        List.of(),
                        new ClaimVerificationResult.Statistics(0, 0, 0, 0, 0),
                        ClaimVerificationResult.Status.PARTIAL)));

        assertThat(result.status()).isEqualTo(BriefAssemblyResult.Status.NOT_FOUND);
        assertThat(result.brief()).isNull();
        assertThat(result.json()).isNull();
        assertThat(result.markdown()).isNull();
        assertThat(result.explanation()).contains("No reliable sources");
    }

    @Test
    void rejectsSupportedClaimWithoutAValidSourceCitation() {
        Brief.Claim unsupportedCitation = verifiedClaim(
                "claim-no-source",
                Brief.SectionKey.OVERVIEW,
                "Acme makes sensors.",
                new Brief.Source(
                        "not-a-url",
                        "Acme",
                        "Acme",
                        RUN_DATE,
                        NOW,
                        "Acme makes sensors.",
                        0,
                        20),
                null);

        assertThatThrownBy(() -> assembler.assemble(request(
                resolvedIdentification(),
                ResearchLoopResult.Status.COMPLETE,
                ClaimExtractionResult.Status.COMPLETE,
                verification(
                        List.of(unsupportedCitation),
                        new ClaimVerificationResult.Statistics(1, 1, 0, 0, 0),
                        ClaimVerificationResult.Status.COMPLETE))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("valid HTTP source citation");
    }

    private BriefAssemblyRequest request(
            CompanyIdentificationResult identification,
            ResearchLoopResult.Status researchStatus,
            ClaimExtractionResult.Status extractionStatus,
            ClaimVerificationResult verification
    ) {
        List<AtomicClaim> extractedClaims = verification.claims().stream()
                .map(claim -> new AtomicClaim(
                        claim.id(),
                        sectionFor(claim.id()),
                        claim.text(),
                        claim.sources()))
                .toList();
        return new BriefAssemblyRequest(
                new Brief.CompanyInput("Acme", "https://acme.example", "CA"),
                identification,
                new ResearchLoopResult(
                        researchStatus,
                        List.of(),
                        List.of(),
                        1,
                        2,
                        3,
                        1,
                        researchStatus == ResearchLoopResult.Status.COMPLETE
                                ? ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED
                                : ResearchLoopResult.StopReason.MAX_ROUNDS),
                new ClaimExtractionResult(
                        extractionStatus, extractedClaims, extractedClaims.size(), 0, 0, 0),
                verification,
                new Brief.Limits(10_000, new BigDecimal("1.00"), 120),
                new Brief.Usage(120, 60, new BigDecimal("0.03"), 4.2, 0, 0, 0));
    }

    private CompanyIdentificationResult resolvedIdentification() {
        return new CompanyIdentificationResult(
                CompanyIdentificationResult.Status.RESOLVED,
                new CompanyIdentificationResult.Identity(
                        "Acme Corporation",
                        "acme.example",
                        "CA",
                        "The official company domain matched the supplied website.",
                        List.of(identityEvidence())),
                List.of(),
                "Acme Corporation was selected based on its official domain.");
    }

    private ClaimVerificationResult verification(
            List<Brief.Claim> claims,
            ClaimVerificationResult.Statistics statistics,
            ClaimVerificationResult.Status status
    ) {
        return new ClaimVerificationResult(status, claims, statistics, 0);
    }

    private Brief.Claim verifiedClaim(
            String id,
            Brief.SectionKey section,
            String text,
            Brief.Source source,
            String conflictGroupId
    ) {
        return new Brief.Claim(
                id,
                text,
                List.of(source),
                new Brief.Verification(
                        Brief.VerificationStatus.SUPPORTED,
                        Brief.VerificationMethod.LLM,
                        "The cited source supports this statement."),
                conflictGroupId);
    }

    private Brief.Source source(String url, String quote, LocalDate publishedDate) {
        return new Brief.Source(
                url,
                "Acme source",
                "Acme",
                publishedDate,
                NOW.minus(Duration.ofHours(1)),
                quote,
                0,
                quote.length());
    }

    private Brief.SectionKey sectionFor(String claimId) {
        return switch (claimId) {
            case "recent-news", "old-news", "undated-news", "future-news" -> Brief.SectionKey.RECENT_NEWS;
            case "claim-supported", "claim-pending", "claim-no-source" -> Brief.SectionKey.OVERVIEW;
            default -> Brief.SectionKey.valueOf(claimId.toUpperCase());
        };
    }

    private CompanyIdentificationResult.Evidence identityEvidence() {
        String quote = "Acme Corporation is an industrial technology company.";
        return new CompanyIdentificationResult.Evidence(
                "https://acme.example/about", quote, 0, quote.length());
    }
}
