package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public class GeminiLlmClient implements LlmClient {
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties.ProviderConfig config;

    public GeminiLlmClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            ToolClientProperties.ProviderConfig config
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.config = config;
    }

    @Override
    public LlmResponse generateJson(LlmRequest request) {
        if (config.apiKey().isBlank()) {
            throw new ProviderException("Gemini API key is not configured", false);
        }
        String model = request.model() == null || request.model().isBlank()
                ? config.model() : request.model();
        var uri = URI.create(config.baseUrl() + "/models/"
                + URLEncoder.encode(model, StandardCharsets.UTF_8).replace("+", "%20")
                + ":generateContent");
        var body = Map.of(
                "systemInstruction", Map.of("parts", List.of(Map.of("text", request.systemPrompt()))),
                "contents", List.of(Map.of(
                        "role", "user",
                        "parts", List.of(Map.of("text", request.userPrompt())))),
                "generationConfig", Map.of(
                        "temperature", request.temperature(),
                        "maxOutputTokens", Math.min(request.maxOutputTokens(), config.maxOutputTokens()),
                        "responseMimeType", "application/json",
                        "responseJsonSchema", request.jsonSchema()));
        try {
            var httpRequest = HttpRequest.newBuilder(uri)
                    .timeout(config.timeout())
                    .header("Content-Type", "application/json")
                    .header("x-goog-api-key", config.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            var response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ProviderException(
                        "Gemini returned HTTP " + response.statusCode(),
                        isRetryableStatus(response.statusCode()));
            }
            JsonNode root = objectMapper.readTree(response.body());
            String json = root.path("candidates").path(0).path("content").path("parts").path(0)
                    .path("text").asText(null);
            if (json == null || json.isBlank()) {
                throw new ProviderException("Gemini response did not contain generated JSON", false);
            }
            validateJson(json);
            var usage = root.path("usageMetadata");
            return new LlmResponse(
                    json,
                    model,
                    usage.path("promptTokenCount").asLong(0),
                    usage.path("candidatesTokenCount").asLong(0));
        } catch (IOException exception) {
            throw new ProviderException("Gemini request could not be completed", true, exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ProviderException("Gemini request was interrupted", false, exception);
        }
    }

    private void validateJson(String json) {
        try {
            objectMapper.readTree(json);
        } catch (IOException exception) {
            throw new ProviderException("Gemini returned invalid JSON", false, exception);
        }
    }

    private boolean isRetryableStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || statusCode >= 500;
    }
}
