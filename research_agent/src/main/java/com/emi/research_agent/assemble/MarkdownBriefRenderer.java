package com.emi.research_agent.assemble;

import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.verify.ClaimVerificationResult;
import org.springframework.stereotype.Component;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Component
public class MarkdownBriefRenderer {
    private static final Pattern SENTENCE_BOUNDARY = Pattern.compile("(?<=[.!?])\\s+");

    public String render(
            Brief brief,
            String explanation,
            CompanyIdentificationResult identification,
            ClaimVerificationResult.Statistics verificationStatistics
    ) {
        SourceCatalog catalog = sourceCatalog(brief);
        StringBuilder markdown = new StringBuilder();
        renderHeader(markdown, brief, explanation, identification);
        for (Brief.Section section : brief.sections()) {
            renderSection(markdown, section, catalog);
        }
        renderSources(markdown, catalog);
        renderStatistics(markdown, brief, verificationStatistics);
        return markdown.toString();
    }

    private void renderHeader(
            StringBuilder markdown,
            Brief brief,
            String explanation,
            CompanyIdentificationResult identification
    ) {
        Brief.ResolvedEntity entity = brief.resolvedEntity();
        markdown.append("# ").append(escape(entity.canonicalName())).append("\n\n");
        if (entity.country() != null && !entity.country().isBlank()) {
            markdown.append("**Country:** ").append(escape(entity.country())).append("\n\n");
        }
        markdown.append("**Why selected:** ")
                .append(escape(entity.selectionReason()));
        List<String> evidenceLinks = identification.resolvedEntity().evidence().stream()
                .map(evidence -> "[selection evidence](<" + evidence.url() + ">)")
                .distinct()
                .toList();
        if (!evidenceLinks.isEmpty()) {
            markdown.append(" ").append(String.join(" ", evidenceLinks));
        }
        markdown.append("\n\n");
        markdown.append("**Status: ")
                .append(brief.status().name())
                .append("** — ")
                .append(escape(explanation))
                .append("\n\n");
    }

    private void renderSection(StringBuilder markdown, Brief.Section section, SourceCatalog catalog) {
        markdown.append("## ").append(sectionName(section.key())).append("\n\n");
        if (section.claims().isEmpty()) {
            markdown.append("Not found in available sources.\n\n");
            return;
        }

        Map<String, List<Brief.Claim>> conflicts = section.claims().stream()
                .filter(claim -> claim.conflictGroupId() != null && !claim.conflictGroupId().isBlank())
                .collect(Collectors.groupingBy(
                        Brief.Claim::conflictGroupId,
                        LinkedHashMap::new,
                        Collectors.toList()));
        List<Brief.Claim> conflictingClaims = conflicts.values().stream()
                .filter(group -> group.size() > 1)
                .flatMap(List::stream)
                .toList();

        section.claims().stream()
                .filter(claim -> !conflictingClaims.contains(claim))
                .forEach(claim -> markdown.append("- ")
                        .append(renderClaim(claim, catalog))
                        .append("\n"));

        List<List<Brief.Claim>> conflictGroups = conflicts.values().stream()
                .filter(group -> group.size() > 1)
                .toList();
        if (!conflictGroups.isEmpty()) {
            if (!section.claims().stream().filter(claim -> !conflictingClaims.contains(claim)).toList().isEmpty()) {
                markdown.append("\n");
            }
            markdown.append("### Conflicting information\n\n");
            for (List<Brief.Claim> group : conflictGroups) {
                markdown.append("| Conflicting value | Conflicting value |\n")
                        .append("|---|---|\n");
                for (int i = 0; i < group.size(); i += 2) {
                    markdown.append("| ")
                            .append(renderClaim(group.get(i), catalog))
                            .append(" | ");
                    if (i + 1 < group.size()) {
                        markdown.append(renderClaim(group.get(i + 1), catalog));
                    }
                    markdown.append(" |\n");
                }
                markdown.append("\n");
            }
        }
        markdown.append("\n");
    }

    private String renderClaim(Brief.Claim claim, SourceCatalog catalog) {
        String citations = claim.sources().stream()
                .map(source -> catalog.citation(source.url()))
                .distinct()
                .collect(Collectors.joining(" "));
        String[] sentences = SENTENCE_BOUNDARY.split(claim.text().strip());
        StringJoiner rendered = new StringJoiner(" ");
        for (String sentence : sentences) {
            if (!sentence.isBlank()) {
                rendered.add(escape(sentence.strip()) + " " + citations);
            }
        }
        return rendered.toString();
    }

    private void renderSources(StringBuilder markdown, SourceCatalog catalog) {
        markdown.append("## Sources\n\n");
        for (int i = 0; i < catalog.sources().size(); i++) {
            Brief.Source source = catalog.sources().get(i);
            int citationNumber = i + 1;
            markdown.append("- [")
                    .append(citationNumber)
                    .append("] [")
                    .append(escape(source.title()))
                    .append("](<")
                    .append(source.url())
                    .append(">) — ")
                    .append(escape(source.publisher()))
                    .append("; retrieved ")
                    .append(source.retrievedAt().atOffset(ZoneOffset.UTC).toLocalDate());
            if (source.publishedDate() != null) {
                markdown.append("; published ").append(source.publishedDate());
            }
            markdown.append(".\n");
        }
        markdown.append("\n");
    }

    private void renderStatistics(
            StringBuilder markdown,
            Brief brief,
            ClaimVerificationResult.Statistics verificationStatistics
    ) {
        Brief.Usage usage = brief.usage();
        markdown.append("---\n\n")
                .append("**Run statistics:** ")
                .append(usage.inputTokens() + usage.outputTokens())
                .append(" tokens (")
                .append(usage.inputTokens())
                .append(" input, ")
                .append(usage.outputTokens())
                .append(" output); estimated cost $")
                .append(usage.estimatedCostUsd().stripTrailingZeros().toPlainString())
                .append("; elapsed ")
                .append(usage.elapsedSeconds())
                .append(" s; searches ")
                .append(usage.searches())
                .append("; pages fetched ")
                .append(usage.pagesFetched())
                .append("; pages failed ")
                .append(usage.pagesFailed())
                .append(".\n\n")
                .append("**Claim verification:** Claims: ")
                .append(verificationStatistics.total())
                .append(" total; ")
                .append(verificationStatistics.supported())
                .append(" supported; ")
                .append(verificationStatistics.corrected())
                .append(" corrected; ")
                .append(verificationStatistics.removed())
                .append(" removed; unsupported in final: ")
                .append(unsupportedCount(brief))
                .append("; ")
                .append(verificationStatistics.unverified())
                .append(" unverified and omitted.");
        if (usage.verificationFailureReason() != null && !usage.verificationFailureReason().isBlank()) {
            markdown.append(" Reason: ").append(escape(usage.verificationFailureReason()));
        }
        markdown.append("\n");
    }

    private int unsupportedCount(Brief brief) {
        return (int) brief.sections().stream()
                .flatMap(section -> section.claims().stream())
                .filter(claim -> claim.verification().status() != Brief.VerificationStatus.SUPPORTED)
                .count();
    }

    private SourceCatalog sourceCatalog(Brief brief) {
        Map<String, Brief.Source> sourceByUrl = new LinkedHashMap<>();
        brief.sections().stream()
                .flatMap(section -> section.claims().stream())
                .flatMap(claim -> claim.sources().stream())
                .forEach(source -> sourceByUrl.putIfAbsent(source.url(), source));
        return new SourceCatalog(new ArrayList<>(sourceByUrl.values()));
    }

    private String escape(String text) {
        if (text == null) {
            return "";
        }
        StringBuilder escaped = new StringBuilder();
        for (char character : text.toCharArray()) {
            if ("\\`*_{}[]<>#+!|".indexOf(character) >= 0) {
                escaped.append('\\');
            }
            escaped.append(character);
        }
        return escaped.toString();
    }

    private String sectionName(Brief.SectionKey key) {
        return switch (key) {
            case OVERVIEW -> "Overview";
            case PRODUCTS_SERVICES -> "Products and services";
            case BUSINESS_MODEL_CUSTOMERS -> "Business model and customers";
            case FOUNDERS_LEADERSHIP -> "Founders and leadership";
            case FUNDING_FINANCIALS -> "Funding and financials";
            case RECENT_NEWS -> "Recent news";
            case COMPETITORS -> "Competitors";
            case RISKS_RED_FLAGS -> "Risks and red flags";
        };
    }

    private record SourceCatalog(List<Brief.Source> sources, Map<String, Integer> citationByUrl) {
        private SourceCatalog(List<Brief.Source> sources) {
            this(
                    List.copyOf(sources),
                    buildCitationMap(sources));
        }

        private String citation(String url) {
            Integer number = citationByUrl.get(url);
            if (number == null) {
                throw new IllegalStateException("Claim citation is missing from the source list: " + url);
            }
            return "[" + number + "](<" + url + ">)";
        }

        private static Map<String, Integer> buildCitationMap(List<Brief.Source> sources) {
            Map<String, Integer> citations = new LinkedHashMap<>();
            for (int i = 0; i < sources.size(); i++) {
                citations.putIfAbsent(sources.get(i).url(), i + 1);
            }
            return Map.copyOf(citations);
        }
    }
}
