package com.emi.research_agent.research;

import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.tools.dto.response.SearchResult;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

// Ranks search results based on their relevance to the identified company, considering factors such as domain matching, government and educational sources, and reputable news hosts.
@Component
public class SourceRanker {
    private static final Set<String> REPUTABLE_NEWS_HOSTS = Set.of(
            "apnews.com",
            "bbc.com",
            "bloomberg.com",
            "cnbc.com",
            "economist.com",
            "ft.com",
            "reuters.com",
            "wsj.com");

    public List<SearchResult> rank(
            List<SearchResult> results,
            CompanyIdentificationResult.Identity identity
    ) {
        String companyDomain = normalizeDomain(identity.domain());
        return results.stream()
                .sorted(Comparator.comparingInt((SearchResult result) -> score(result.url(), companyDomain))
                        .reversed())
                .toList();
    }

    int score(String url, String companyDomain) {
        String host = host(url);
        if (host == null) {
            return -1;
        }
        if (companyDomain != null
                && (host.equals(companyDomain) || host.endsWith("." + companyDomain))) {
            return 100;
        }
        if (isGovernment(host)) {
            return 80;
        }
        if (host.endsWith(".edu")) {
            return 75;
        }
        if (REPUTABLE_NEWS_HOSTS.stream().anyMatch(domain -> host.equals(domain) || host.endsWith("." + domain))) {
            return 70;
        }
        return 40;
    }

    private String normalizeDomain(String domain) {
        if (domain == null || domain.isBlank()) {
            return null;
        }
        String host = host(domain.contains("://") ? domain : "https://" + domain);
        return host == null ? null : host.startsWith("www.") ? host.substring(4) : host;
    }

    private String host(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(url).getHost();
            if (host == null) {
                return null;
            }
            String normalized = host.toLowerCase(Locale.ROOT);
            return normalized.startsWith("www.") ? normalized.substring(4) : normalized;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private boolean isGovernment(String host) {
        return host.endsWith(".gov")
                || host.endsWith(".gov.uk")
                || host.endsWith(".gc.ca")
                || host.endsWith(".gov.au")
                || host.equals("europa.eu")
                || host.endsWith(".europa.eu");
    }
}
