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

class GroqLlmClientTest {
    @RegisterExtension
    static final WireMockExtension WIRE_MOCK = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort())
            .build();

    @Test
    void requestsJsonSchemaAndMapsTokenUsage() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/openai/v1/chat/completions"))
                .withHeader("Authorization", equalTo("Bearer test-key"))
                .withRequestBody(matchingJsonPath("$.response_format.type", equalTo("json_schema")))
                .withRequestBody(matchingJsonPath("$.response_format.json_schema.strict", equalTo("true")))
                .willReturn(okJson("""
                        {
                          "model":"openai/gpt-oss-20b",
                          "choices":[{"message":{"content":"{\\"verdict\\":\\"SUPPORTED\\"}"}}],
                          "usage":{"prompt_tokens":21,"completion_tokens":8}
                        }
                        """)));
        var client = new GroqLlmClient(
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                new ToolClientProperties.ProviderConfig(
                        "test-key", WIRE_MOCK.baseUrl() + "/openai/v1", "openai/gpt-oss-20b",
                        Duration.ofSeconds(2), 128));

        var response = client.generateJson(new LlmRequest(
                UUID.randomUUID(), null, "verify", "claim", new ObjectMapper().createObjectNode(), 0, 80));

        assertThat(response.json()).contains("SUPPORTED");
        assertThat(response.inputTokens()).isEqualTo(21);
        assertThat(response.outputTokens()).isEqualTo(8);
    }

    @Test
    void recordsStatusRetryAfterAndRedactsProviderErrorBody() {
        WIRE_MOCK.stubFor(post(urlEqualTo("/openai/v1/chat/completions"))
                .willReturn(aResponse()
                        .withStatus(429)
                        .withHeader("Retry-After", "4")
                        .withBody("{\"error\":{\"message\":\"temporary\",\"api_key\":\"SECRET\"}}")));
        var client = new GroqLlmClient(
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                new ToolClientProperties.ProviderConfig(
                        "test-key", WIRE_MOCK.baseUrl() + "/openai/v1", "openai/gpt-oss-20b",
                        Duration.ofSeconds(2), 128));

        assertThatThrownBy(() -> client.generateJson(new LlmRequest(
                UUID.randomUUID(), null, "verify", "claim", new ObjectMapper().createObjectNode(), 0, 80)))
                .isInstanceOf(LlmClient.ProviderException.class)
                .satisfies(error -> {
                    var providerError = (LlmClient.ProviderException) error;
                    assertThat(providerError.statusCode()).isEqualTo(429);
                    assertThat(providerError.retryAfter()).isEqualTo(Duration.ofSeconds(4));
                    assertThat(providerError.getMessage()).doesNotContain("SECRET");
                });
    }

    @Test
    void rejectsARequestOverTheConfiguredTokenEstimateBeforeSending() {
        var client = new GroqLlmClient(
                HttpClient.newHttpClient(),
                new ObjectMapper(),
                new ToolClientProperties.ProviderConfig(
                        "test-key", WIRE_MOCK.baseUrl() + "/openai/v1", "openai/gpt-oss-20b",
                        Duration.ofSeconds(2), 128));

        assertThatThrownBy(() -> client.generateJson(new LlmRequest(
                UUID.randomUUID(),
                null,
                "system",
                "x".repeat(25_000),
                new ObjectMapper().createObjectNode(),
                0,
                80)))
                .isInstanceOf(LlmClient.ProviderException.class)
                .hasMessageContaining("exceeds");
        WIRE_MOCK.verify(0, postRequestedFor(urlEqualTo("/openai/v1/chat/completions")));
    }
}
