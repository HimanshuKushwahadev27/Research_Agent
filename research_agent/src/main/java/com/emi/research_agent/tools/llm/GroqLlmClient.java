package com.emi.research_agent.tools.llm;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.emi.research_agent.trace.SecretRedactor;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
public class GroqLlmClient implements LlmClient {
    private static final Duration MAX_RETRY_WAIT = Duration.ofSeconds(60);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ToolClientProperties.ProviderConfig config;
    private final SecretRedactor secretRedactor;
    private final Clock clock;
    private final ProviderRateLimiter rateLimiter;

    public GroqLlmClient(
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

    public GroqLlmClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            ToolClientProperties.ProviderConfig config
    ) {
        this(httpClient, objectMapper, config, new SecretRedactor(), Instant::now, null);
    }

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
            long estimatedTokens = objectMapper.writeValueAsString(body).length() / 4L;
            log.info("Groq request estimate model={} estimatedTokens={}", model, estimatedTokens);
            rateLimiter.acquire(
                    request.runId(),
                    config.minInterval(),
                    estimatedTokens,
                    config.maxTokensPerMinute());
            var httpRequest = HttpRequest.newBuilder(URI.create(config.baseUrl() + "/chat/completions"))
                    .timeout(config.timeout())
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + config.apiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            var response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                String responseBody = response.body() == null ? "" : response.body();
                String safeBody = truncate(secretRedactor.redact(responseBody), 1000);
                Duration retryAfter = ProviderRetryMetadata.retryAfter(
                        response.headers().firstValue("Retry-After").orElse(null),
                        responseBody,
                        objectMapper,
                        clock);
                boolean dailyQuota = ProviderRetryMetadata.indicatesDailyQuota(responseBody);
                boolean retryable = isRetryableStatus(status) && !dailyQuota
                        && (retryAfter == null || retryAfter.compareTo(MAX_RETRY_WAIT) <= 0);
                log.warn("Groq response status={} retryAfter={} dailyQuotaExhausted={} errorBody={}",
                        status, retryAfter, dailyQuota, safeBody);
                throw new ProviderException(
                        "Groq returned HTTP " + status + (safeBody.isBlank() ? "" : ": " + safeBody),
                        retryable,
                        status,
                        retryAfter,
                        dailyQuota,
                        null);
            }
            log.info("Groq response status={} model={}", status, model);
            JsonNode root;
            try {
                root = objectMapper.readTree(response.body());
            } catch (IOException exception) {
                log.warn("Groq response JSON parse error status={}: {}",
                        status, secretRedactor.redact(exception.getMessage()));
                throw new ProviderException("Groq returned an invalid response body", false, exception);
            }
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
            log.warn("Groq returned invalid generated JSON: {}", secretRedactor.redact(exception.getMessage()));
            throw new ProviderException("Groq returned invalid JSON", false, exception);
        }
    }

    private String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength) + "...";
    }

    private boolean isRetryableStatus(int statusCode) {
        return statusCode == 408 || statusCode == 429 || statusCode >= 500;
    }
}
