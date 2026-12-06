package com.emi.research_agent.tools.fetch;

import com.emi.research_agent.safety.FetchUrlGuard;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.PageFetchRequest;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class HttpPageFetcherTest {
    @RegisterExtension
    static final WireMockExtension WIRE_MOCK = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @Test
    void extractsVisibleTextAndPublicationDate() {
        WIRE_MOCK.stubFor(get(urlEqualTo("/article"))
                .willReturn(ok("""
                        <html><head><title>Acme News</title>
                        <meta property="article:published_time" content="2026-02-03T10:15:00Z">
                        <script>ignore this</script></head>
                        <body><p>Acme announced a new product.</p><div hidden>hidden text</div></body></html>
                        """).withHeader("Content-Type", "text/html; charset=utf-8")));
        var guard = mock(FetchUrlGuard.class);
        var fetcher = fetcher(guard);

        var result = fetcher.fetch(new PageFetchRequest(UUID.randomUUID(), URI.create(WIRE_MOCK.baseUrl() + "/article")));

        assertThat(result.status()).isEqualTo(PageFetchResult.Status.OK);
        assertThat(result.page().title()).isEqualTo("Acme News");
        assertThat(result.page().publishedDate()).isEqualTo(java.time.LocalDate.parse("2026-02-03"));
        assertThat(result.page().text()).contains("Acme announced a new product.")
                .doesNotContain("ignore this", "hidden text");
        assertThat(result.page().retrievedAt()).isEqualTo(Instant.parse("2026-01-01T00:00:00Z"));
    }

    @Test
    void validatesRedirectTargetsBeforeRequestingThem() {
        WIRE_MOCK.stubFor(get(urlEqualTo("/start"))
                .willReturn(temporaryRedirect("/private")));
        var guard = mock(FetchUrlGuard.class);
        doAnswer(invocation -> {
            URI uri = invocation.getArgument(0);
            if (uri.getPath().equals("/private")) {
                throw new FetchUrlGuard.UnsafeUrlException("private target");
            }
            return null;
        }).when(guard).validate(any(URI.class));

        var result = fetcher(guard).fetch(
                new PageFetchRequest(UUID.randomUUID(), URI.create(WIRE_MOCK.baseUrl() + "/start")));

        assertThat(result.status()).isEqualTo(PageFetchResult.Status.UNSAFE_URL);
        verify(guard, times(2)).validate(any(URI.class));
        WIRE_MOCK.verify(0, getRequestedFor(urlEqualTo("/private")));
    }

    private HttpPageFetcher fetcher(FetchUrlGuard guard) {
        return new HttpPageFetcher(
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build(),
                guard,
                (Clock) () -> Instant.parse("2026-01-01T00:00:00Z"),
                new ToolClientProperties.FetchConfig(
                        Duration.ofSeconds(2), Duration.ofSeconds(2), 4096, 3,
                        "test-agent", 500));
    }
}
