package com.emi.research_agent.tools.search;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.SearchRequest;
import com.emi.research_agent.tools.dto.response.SearchResult;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

public class TavilySearchClient implements SearchClient {
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties.TavilyConfig config;

    public TavilySearchClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            ToolClientProperties.TavilyConfig config
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.config = config;
    }

    // create the request body for the Tavily API, send the request, handle the response, and return a list of SearchResult objects
    @Override
    public List<SearchResult> search(SearchRequest request) {
        if (config.apiKey().isBlank()) {
            throw new SearchException("Tavily API key is not configured", false);
        }
        var excludedDomains = new LinkedHashSet<>(config.blockedDomains());
        excludedDomains.addAll(request.blockedDomains());
        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("api_key", config.apiKey());
        body.put("query", request.query());
        body.put("max_results", Math.min(request.maxResults(), config.maxResults()));
        body.put("include_published_date", true);
        if (!excludedDomains.isEmpty()) {
            body.put("exclude_domains", List.copyOf(excludedDomains));
        }
        try {
            var httpRequest = HttpRequest.newBuilder(URI.create(config.baseUrl()))
                    .timeout(config.timeout())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            var response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new SearchException(
                        "Tavily returned HTTP " + response.statusCode(),
                        isRetryableStatus(response.statusCode()));
            }
            JsonNode results = objectMapper.readTree(response.body()).path("results");
            var filtered = new ArrayList<SearchResult>();
            for (JsonNode result : results) {
                String url = result.path("url").asText("");
                if (!isHttpUrl(url) || isBlockedDomain(url, excludedDomains)) {
                    continue;
                }
                filtered.add(new SearchResult(
                        url,
                        result.path("title").asText(""),
                        result.path("content").asText(""),
                        parseDate(result.path("published_date").asText(null))));
            }
            return List.copyOf(filtered);
        } catch (IOException exception) {
            throw new SearchException("Tavily request could not be completed", exception, true);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new SearchException("Tavily request was interrupted", exception, false);
        } catch (IllegalArgumentException exception) {
            throw new SearchException("Tavily returned an invalid response", exception, false);
        }
    }

    private boolean isHttpUrl(String value) {
        try {
            var uri = URI.create(value);
            return uri.getHost() != null
                    && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()));
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private boolean isBlockedDomain(String value, Iterable<String> blockedDomains) {
        String host = URI.create(value).getHost().toLowerCase(Locale.ROOT);
        for (String domain : blockedDomains) {
            String normalized = domain.toLowerCase(Locale.ROOT).replaceFirst("^\\.", "");
            if (host.equals(normalized) || host.endsWith("." + normalized)) {
                return true;
            }
        }
        return false;
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException ignored) {
            try {
                return OffsetDateTime.parse(value).toLocalDate();
            } catch (RuntimeException ignoredAgain) {
                return null;
            }
        }
    }

    private boolean isRetryableStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || statusCode >= 500;
    }
}
