package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

public class GroqLlmClient implements LlmClient {
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties.ProviderConfig config;

    public GroqLlmClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            ToolClientProperties.ProviderConfig config
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.config = config;
    }

    //making the URI and body for the request to Groq API and sending the request and handling the response
    //also validating the response and returning the LlmResponse object
    @Override
    public LlmResponse generateJson(LlmRequest request) {
        if (config.apiKey().isBlank()) {
            throw new ProviderException("Groq API key is not configured", false);
        }
        String model = request.model() == null || request.model().isBlank()
                ? config.model() : request.model();
        var body = Map.of(
                "model", model,
                "messages", List.of(
                        Map.of("role", "system", "content", request.systemPrompt()),
                        Map.of("role", "user", "content", request.userPrompt())),
                "temperature", request.temperature(),
                "max_tokens", Math.min(request.maxOutputTokens(), config.maxOutputTokens()),
                "response_format", Map.of(
                        "type", "json_schema",
                        "json_schema", Map.of(
                                "name", "structured_response",
                                "strict", true,
                                "schema", request.jsonSchema())));
        try {
            var httpRequest = HttpRequest.newBuilder(URI.create(config.baseUrl() + "/chat/completions"))
                    .timeout(config.timeout())
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + config.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            var response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ProviderException(
                        "Groq returned HTTP " + response.statusCode(),
                        isRetryableStatus(response.statusCode()));
            }
            JsonNode root = objectMapper.readTree(response.body());
            String json = root.path("choices").path(0).path("message").path("content").asText(null);
            if (json == null || json.isBlank()) {
                throw new ProviderException("Groq response did not contain generated JSON", false);
            }
            validateJson(json);
            var usage = root.path("usage");
            return new LlmResponse(
                    json,
                    root.path("model").asText(model),
                    usage.path("prompt_tokens").asLong(0),
                    usage.path("completion_tokens").asLong(0));
        } catch (IOException exception) {
            throw new ProviderException("Groq request could not be completed", true, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ProviderException("Groq request was interrupted", false, exception);
        }
    }

    private void validateJson(String json) {
        try {
            objectMapper.readTree(json);
        } catch (IOException exception) {
            throw new ProviderException("Groq returned invalid JSON", false, exception);
        }
    }

    private boolean isRetryableStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || statusCode >= 500;
    }
}
