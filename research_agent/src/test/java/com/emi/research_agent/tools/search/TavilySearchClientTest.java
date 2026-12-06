package com.emi.research_agent.tools.search;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.SearchRequest;
import com.emi.research_agent.tools.dto.response.SearchResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

class TavilySearchClientTest {
    @RegisterExtension
    static final WireMockExtension WIRE_MOCK = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @Test
    void mapsDatesAndFiltersInvalidAndExcludedDomains() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/search"))
                .withRequestBody(matchingJsonPath("$.max_results", equalTo("5")))
                .willReturn(okJson("""
                        {
                          "results":[
                            {"url":"https://news.example.com/story","title":"Story","content":"Snippet",
                             "published_date":"2026-05-04"},
                            {"url":"https://blocked.test/private","title":"Blocked","content":"No"},
                            {"url":"file:///tmp/unsafe","title":"Unsafe","content":"No"}
                          ]
                        }
                        """)));
        var client = new TavilySearchClient(
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                new ToolClientProperties.TavilyConfig(
                        "test-key", WIRE_MOCK.baseUrl() + "/search", Duration.ofSeconds(2),
                        10, List.of("blocked.test")));

        var results = client.search(new SearchRequest(
                UUID.randomUUID(), "company news", 5, List.of()));

        assertThat(results).containsExactly(new SearchResult(
                "https://news.example.com/story", "Story", "Snippet", java.time.LocalDate.parse("2026-05-04")));
    }
}
