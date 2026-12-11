package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GeminiLlmClientTest {
    @RegisterExtension
    static final WireMockExtension WIRE_MOCK = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @Test
    void sendsSchemaConstrainedRequestAndReturnsProviderUsage() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/v1beta/models/gemini-test:generateContent"))
                .withHeader("x-goog-api-key", equalTo("test-key"))
                .withRequestBody(matchingJsonPath("$.generationConfig.responseMimeType", equalTo("application/json")))
                .withRequestBody(matchingJsonPath("$.generationConfig.responseJsonSchema.type", equalTo("object")))
                .willReturn(okJson("""
                        {
                          "candidates":[{"content":{"parts":[{"text":"{\\"ok\\":true}"}]}}],
                          "usageMetadata":{"promptTokenCount":12,"candidatesTokenCount":4}
                        }
                        """)));
        var client = new GeminiLlmClient(
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                new ToolClientProperties.ProviderConfig(
                        "test-key", WIRE_MOCK.baseUrl() + "/v1beta", "gemini-test",
                        Duration.ofSeconds(2), 128));

        var response = client.generateJson(new LlmRequest(
                UUID.randomUUID(), null, "system", "user",
                new ObjectMapper().createObjectNode().put("type", "object"), 0, 100));

        assertThat(response.json()).isEqualTo("{\"ok\":true}");
        assertThat(response.model()).isEqualTo("gemini-test");
        assertThat(response.inputTokens()).isEqualTo(12);
        assertThat(response.outputTokens()).isEqualTo(4);
    }

    @Test
    void preservesRetryAfterAndRedactsProviderErrorBody() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/v1beta/models/gemini-test:generateContent"))
                .willReturn(aResponse()
                        .withStatus(429)
                        .withHeader("Retry-After", "5")
                        .withBody("{\"error\":{\"message\":\"temporary\",\"api_key\":\"SECRET\"}}")));
        var client = client();

        assertThatThrownBy(() -> client.generateJson(request()))
                .isInstanceOf(LlmClient.ProviderException.class)
                .satisfies(error -> {
                    var providerError = (LlmClient.ProviderException) error;
                    assertThat(providerError.statusCode()).isEqualTo(429);
                    assertThat(providerError.retryAfter()).isEqualTo(Duration.ofSeconds(5));
                    assertThat(providerError.getMessage()).doesNotContain("SECRET");
                    assertThat(providerError.retryable()).isTrue();
                });
    }

    @Test
    void doesNotRetryWhenGeminiReportsDailyQuotaExhaustionOrExcessiveDelay() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/v1beta/models/gemini-test:generateContent"))
                .willReturn(aResponse()
                        .withStatus(429)
                        .withHeader("Retry-After", "61")
                        .withBody("{\"error\":{\"message\":\"daily quota limit exceeded\"}}")));

        assertThatThrownBy(() -> client().generateJson(request()))
                .isInstanceOf(LlmClient.ProviderException.class)
                .satisfies(error -> {
                    var providerError = (LlmClient.ProviderException) error;
                    assertThat(providerError.dailyQuotaExhausted()).isTrue();
                    assertThat(providerError.retryable()).isFalse();
                    assertThat(providerError.retryAfter()).isEqualTo(Duration.ofSeconds(61));
                });
    }

    @Test
    void spacesGeminiRequestsByConfiguredFreeTierInterval() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/v1beta/models/gemini-test:generateContent"))
                .willReturn(okJson("""
                        {"candidates":[{"content":{"parts":[{"text":"{\\"ok\\":true}"}]}}]}
                        """)));
        var client = client();
        long start = System.nanoTime();

        client.generateJson(request());
        client.generateJson(request());

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(4400));
        WIRE_MOCK.verify(2, postRequestedFor(urlEqualTo("/v1beta/models/gemini-test:generateContent")));
    }

    private GeminiLlmClient client() {
        return new GeminiLlmClient(
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                new ToolClientProperties.ProviderConfig(
                        "test-key", WIRE_MOCK.baseUrl() + "/v1beta", "gemini-test",
                        Duration.ofSeconds(2), 128));
    }

    private LlmRequest request() {
        return new LlmRequest(
                UUID.randomUUID(), null, "system", "user",
                new ObjectMapper().createObjectNode().put("type", "object"), 0, 100);
    }
}
