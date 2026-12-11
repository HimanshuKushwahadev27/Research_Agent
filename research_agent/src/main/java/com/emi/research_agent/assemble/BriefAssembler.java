package com.emi.research_agent.assemble;

import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.verify.ClaimVerificationResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class BriefAssembler {

    private final ObjectMapper objectMapper;
    private final BriefSchemaValidator schemaValidator;
    private final Clock clock;
    private final MarkdownBriefRenderer markdownRenderer;

    public BriefAssemblyResult assemble(BriefAssemblyRequest request) {
        if (request.identification().status() != CompanyIdentificationResult.Status.RESOLVED) {
            return unresolvedResult(request.identification());
        }

        LocalDate runDate = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        Map<Brief.SectionKey, List<Brief.Claim>> claimsBySection = claimsBySection(request, runDate);
        boolean upstreamPartial = request.research().status()
                == com.emi.research_agent.research.ResearchLoopResult.Status.PARTIAL
                || request.extraction().status()
                == com.emi.research_agent.extract.ClaimExtractionResult.Status.PARTIAL
                || request.verification().status() == ClaimVerificationResult.Status.PARTIAL;
        List<Brief.Section> sections = Arrays.stream(Brief.SectionKey.values())
                .map(key -> section(key, claimsBySection.get(key), upstreamPartial))
                .toList();
        List<Brief.SectionKey> missingSections = sections.stream()
                .filter(section -> section.status() == Brief.SectionStatus.NOT_FOUND)
                .map(Brief.Section::key)
                .toList();
        List<String> partialReasons = partialReasons(request, missingSections);
        Brief.Status briefStatus = partialReasons.isEmpty() ? Brief.Status.COMPLETE : Brief.Status.PARTIAL;
        var brief = new Brief(
                request.companyInput(),
                resolvedEntity(request.identification().resolvedEntity()),
                briefStatus,
                request.limits(),
                usage(request.usage(), request.research(), request.extraction(), request.verification()),
                sections);

        List<String> validationErrors = schemaValidator.validate(brief);
        if (!validationErrors.isEmpty()) {
            throw new IllegalStateException("Assembled brief failed JSON Schema validation: "
                    + String.join("; ", validationErrors));
        }

        String json = toJson(brief);
        String explanation = partialReasons.isEmpty()
                ? "All eight sections contain supported claims."
                : String.join(" ", partialReasons);
        String markdown = markdownRenderer.render(
                brief,
                explanation,
                request.identification(),
                request.verification().statistics());
        return new BriefAssemblyResult(
                briefStatus == Brief.Status.COMPLETE
                        ? BriefAssemblyResult.Status.COMPLETE
                        : BriefAssemblyResult.Status.PARTIAL,
                brief,
                markdown,
                json,
                explanation);
    }

    private BriefAssemblyResult unresolvedResult(CompanyIdentificationResult identification) {
        BriefAssemblyResult.Status status = switch (identification.status()) {
            case NOT_FOUND -> BriefAssemblyResult.Status.NOT_FOUND;
            case NEEDS_CLARIFICATION -> BriefAssemblyResult.Status.NEEDS_CLARIFICATION;
            case UNAVAILABLE -> BriefAssemblyResult.Status.UNAVAILABLE;
            case RESOLVED -> throw new IllegalStateException("resolved identification cannot be unresolved");
        };
        return new BriefAssemblyResult(status, null, null, null, identification.explanation());
    }

    private Map<Brief.SectionKey, List<Brief.Claim>> claimsBySection(
            BriefAssemblyRequest request,
            LocalDate runDate
    ) {
        var claimsBySection = new EnumMap<Brief.SectionKey, List<Brief.Claim>>(Brief.SectionKey.class);
        Arrays.stream(Brief.SectionKey.values()).forEach(key -> claimsBySection.put(key, new ArrayList<>()));
        Set<String> claimIds = new HashSet<>();

        for (Brief.Claim claim : request.verification().claims()) {
            if (claim.verification() == null
                    || claim.verification().status() != Brief.VerificationStatus.SUPPORTED) {
                continue;
            }
            if (!claimIds.add(claim.id())) {
                throw new IllegalStateException("Verified claim IDs must be unique: " + claim.id());
            }

            List<Brief.Source> sources = claim.sources();
            if (claimSection(request, claim) == Brief.SectionKey.RECENT_NEWS) {
                LocalDate cutoff = runDate.minusMonths(12);
                sources = sources.stream()
                        .filter(source -> source.publishedDate() != null)
                        .filter(source -> !source.publishedDate().isBefore(cutoff))
                        .filter(source -> !source.publishedDate().isAfter(runDate))
                        .toList();
                if (sources.isEmpty()) {
                    continue;
                }
            }
            validateCitations(claim, sources);
            Brief.Claim outputClaim = new Brief.Claim(
                    claim.id(),
                    claim.text(),
                    sources,
                    claim.verification(),
                    claim.conflictGroupId());
            claimsBySection.get(claimSection(request, claim)).add(outputClaim);
        }
        return claimsBySection;
    }

    private Brief.SectionKey claimSection(BriefAssemblyRequest request, Brief.Claim claim) {
        return request.extraction().claims().stream()
                .filter(extracted -> extracted.id().equals(claim.id()))
                .map(com.emi.research_agent.extract.AtomicClaim::section)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "Verified claim does not match an extracted claim: " + claim.id()));
    }

    private void validateCitations(Brief.Claim claim, List<Brief.Source> sources) {
        if (claim.text() == null || claim.text().isBlank() || sources.isEmpty()) {
            throw new IllegalStateException("Supported claim must contain text and at least one source: " + claim.id());
        }
        for (Brief.Source source : sources) {
            if (!isHttpUrl(source.url())) {
                throw new IllegalStateException(
                        "Supported claim requires a valid HTTP source citation: " + claim.id());
            }
            if (source.evidenceQuote() == null || source.evidenceQuote().isBlank()
                    || source.evidenceStart() < 0
                    || source.evidenceEnd() - source.evidenceStart() != source.evidenceQuote().length()
                    || source.retrievedAt() == null) {
                throw new IllegalStateException(
                        "Supported claim requires locatable quoted evidence and retrieval time: " + claim.id());
            }
        }
    }

    private boolean isHttpUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(url);
            return uri.isAbsolute()
                    && uri.getHost() != null
                    && uri.getUserInfo() == null
                    && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private Brief.Section section(
            Brief.SectionKey key,
            List<Brief.Claim> claims,
            boolean upstreamPartial
    ) {
        Brief.SectionStatus status = claims.isEmpty()
                ? Brief.SectionStatus.NOT_FOUND
                : upstreamPartial ? Brief.SectionStatus.PARTIAL : Brief.SectionStatus.FOUND;
        return new Brief.Section(key, status, claims);
    }

    private List<String> partialReasons(
            BriefAssemblyRequest request,
            List<Brief.SectionKey> missingSections
    ) {
        var reasons = new ArrayList<String>();
        if (!missingSections.isEmpty()) {
            reasons.add("No verified claims were available for: "
                    + missingSections.stream().map(BriefAssembler::sectionName).toList() + ".");
        }
        if (request.research().status() == com.emi.research_agent.research.ResearchLoopResult.Status.PARTIAL) {
            reasons.add("Research stopped because " + humanize(request.research().stopReason()) + ".");
        }
        if (request.extraction().status()
                == com.emi.research_agent.extract.ClaimExtractionResult.Status.PARTIAL) {
            reasons.add("Some research notes or claims could not be extracted.");
        }
        if (request.verification().statistics().unverified() > 0) {
            reasons.add(request.verification().statistics().unverified()
                    + " claim(s) could not be verified and were omitted."
                    + (request.verification().unverifiedReason() == null
                            ? "" : " " + request.verification().unverifiedReason()));
        } else if (request.verification().status() == ClaimVerificationResult.Status.PARTIAL
                || request.verification().verificationFailures() > 0) {
            reasons.add("Some claims could not be verified and were omitted.");
        }
        if (request.verification().statistics().removed() > 0) {
            int removed = request.verification().statistics().removed();
            reasons.add(removed + " claim(s) removed during verification.");
        }
        if (request.verification().statistics().unsupportedInFinal() > 0) {
            reasons.add("Unsupported claims were excluded from the final brief.");
        }
        return List.copyOf(reasons);
    }

    private static String sectionName(Brief.SectionKey key) {
        return switch (key) {
            case OVERVIEW -> "overview";
            case PRODUCTS_SERVICES -> "products and services";
            case BUSINESS_MODEL_CUSTOMERS -> "business model and customers";
            case FOUNDERS_LEADERSHIP -> "founders and leadership";
            case FUNDING_FINANCIALS -> "funding and financials";
            case RECENT_NEWS -> "recent news";
            case COMPETITORS -> "competitors";
            case RISKS_RED_FLAGS -> "risks and red flags";
        };
    }

    private static String humanize(Enum<?> value) {
        return value.name().toLowerCase().replace('_', ' ');
    }

    private Brief.ResolvedEntity resolvedEntity(CompanyIdentificationResult.Identity identity) {
        return new Brief.ResolvedEntity(
                identity.canonicalName(),
                List.of(),
                identity.domain(),
                identity.country(),
                identity.selectionReason());
    }

    private Brief.Usage usage(
            Brief.Usage usage,
            com.emi.research_agent.research.ResearchLoopResult research,
            com.emi.research_agent.extract.ClaimExtractionResult extraction,
            ClaimVerificationResult verification
    ) {
        return new Brief.Usage(
                usage.inputTokens(),
                usage.outputTokens(),
                usage.estimatedCostUsd(),
                usage.elapsedSeconds(),
                research.searches(),
                research.pagesFetched(),
                research.pagesFailed(),
                extraction.claims().size(),
                verification.statistics().supported(),
                verification.statistics().removed(),
                verification.statistics().unverified(),
                verification.unverifiedReason());
    }

    private String toJson(Brief brief) {
        try {
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(brief);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize assembled brief", exception);
        }
    }
}
