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
}
