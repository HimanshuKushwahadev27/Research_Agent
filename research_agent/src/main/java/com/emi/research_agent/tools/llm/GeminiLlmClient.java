package com.emi.research_agent.tools.llm;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.trace.SecretRedactor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
public class GeminiLlmClient implements LlmClient {
    private static final Duration MINIMUM_REQUEST_GAP = Duration.ofSeconds(1);
    private static final Duration MAX_RETRY_WAIT = Duration.ofSeconds(60);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties.ProviderConfig config;
    private final SecretRedactor secretRedactor;
    private final Clock clock;
    private final ProviderRateLimiter rateLimiter;

    public GeminiLlmClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            ToolClientProperties.ProviderConfig config,
            SecretRedactor secretRedactor,
            Clock clock,
            BudgetManager budgetManager
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.config = config;
        this.secretRedactor = secretRedactor;
        this.clock = clock;
        this.rateLimiter = new ProviderRateLimiter(budgetManager);
    }

    public GeminiLlmClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            ToolClientProperties.ProviderConfig config
    ) {
        this(httpClient, objectMapper, config, new SecretRedactor(), Instant::now, null);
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

        log.info("Gemini call: model={} uri={}", model,
                uri.toString().replaceAll("key=[^&]+", "key=***"));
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
            long estimatedTokens = objectMapper.writeValueAsString(body).length() / 4L;
            var response = sendWithRateLimit(httpRequest, request.runId(), estimatedTokens);
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw providerFailure(status, response.headers().firstValue("Retry-After").orElse(null),
                        response.body());
            }
            log.info("Gemini response status={} model={}", status, model);
            JsonNode root;
            try {
                root = objectMapper.readTree(response.body());
            } catch (IOException exception) {
                log.warn("Gemini response JSON parse error status={}: {}",
                        status, secretRedactor.redact(exception.getMessage()));
                throw new ProviderException("Gemini returned an invalid response body", false, exception);
            }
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

    private ProviderException providerFailure(int status, String retryAfterHeader, String responseBody) {
        String safeBody = truncate(secretRedactor.redact(responseBody == null ? "" : responseBody), 1000);
        Duration retryAfter = ProviderRetryMetadata.retryAfter(
                retryAfterHeader, responseBody, objectMapper, clock);
        boolean dailyQuota = ProviderRetryMetadata.indicatesDailyQuota(responseBody);
        boolean retryable = isRetryableStatus(status) && !dailyQuota
                && (retryAfter == null || retryAfter.compareTo(MAX_RETRY_WAIT) <= 0);
        log.warn("Gemini response status={} retryAfter={} dailyQuotaExhausted={} errorBody={}",
                status, retryAfter, dailyQuota, safeBody);
        return new ProviderException(
                "Gemini returned HTTP " + status + (safeBody.isBlank() ? "" : ": " + safeBody),
                retryable,
                status,
                retryAfter,
                dailyQuota,
                null);
    }

    private HttpResponse<String> sendWithRateLimit(HttpRequest request, UUID runId, long estimatedTokens)
            throws IOException, InterruptedException {
        rateLimiter.acquire(
                runId,
                config.minInterval() == null ? MINIMUM_REQUEST_GAP : config.minInterval(),
                estimatedTokens,
                config.maxTokensPerMinute());
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private void validateJson(String json) {
        try {
            objectMapper.readTree(json);
        } catch (IOException exception) {
            log.warn("Gemini returned invalid generated JSON: {}", secretRedactor.redact(exception.getMessage()));
            throw new ProviderException("Gemini returned invalid JSON", false, exception);
        }
    }

    private boolean isRetryableStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || statusCode >= 500;
    }

    private String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength) + "...";
    }
}
