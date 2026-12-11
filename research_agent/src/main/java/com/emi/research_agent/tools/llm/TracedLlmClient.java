package com.emi.research_agent.tools.llm;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.orchestrator.RunCancellationRegistry;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.ToolCallRecorder;
import com.emi.research_agent.tools.common.Clock;

import lombok.RequiredArgsConstructor;

import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@RequiredArgsConstructor
public class TracedLlmClient implements LlmClient {
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration MAX_RETRY_WAIT = Duration.ofSeconds(60);
    private final String toolName;
    private final LlmClient delegate;
    private final ToolCallRecorder recorder;
    private final BudgetManager budgetManager;
    private final ToolClientProperties.RetryConfig retry;
    private final RunCancellationRegistry cancellationRegistry;
    private final ProviderCircuitBreaker circuitBreaker;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Override
    public LlmResponse generateJson(LlmRequest request) {
        cancellationRegistry.check(request.runId());
        String inputJson = writeJson(request);
        String inputHash = sha256(inputJson);
        String stepKey = request.runId() + ":LLM_CALL:" + inputHash;
        var saved = researchStore.findStep(request.runId(), stepKey);
        if (saved.isPresent()) {
            return readResponse(saved.get().outputJson());
        }
        var tracedResponse = findTracedResponse(request.runId(), inputJson);
        if (tracedResponse != null) {
            saveCheckpoint(request.runId(), stepKey, inputHash, tracedResponse);
            return tracedResponse;
        }

        String quotaModel = quotaModel(request.model());
        if (budgetManager.isDailyQuotaExhausted(quotaModel)) {
            throw dailyQuotaFailure(quotaModel);
        }

        int maxAttempts = Math.max(1, Math.min(MAX_ATTEMPTS, retry.maxAttempts()));
        for (int attempt = 1; ; attempt++) {
            boolean breakerEntered = false;
            boolean budgetReserved = false;
            try {
                cancellationRegistry.check(request.runId());
                long estimatedInputTokens = (request.systemPrompt().length()
                        + request.userPrompt().length()
                        + request.jsonSchema().toString().length() + 3L) / 4L;
                budgetManager.reserveCall(
                        request.runId(), toolName, request.model(), estimatedInputTokens, request.maxOutputTokens());
                budgetReserved = true;
                circuitBreaker.beforeCall(toolName);
                breakerEntered = true;
                var response = recorder.record(
                        request.runId(), toolName, request, () -> {
                            budgetManager.commitCallReservation(request.runId());
                            return delegate.generateJson(request);
                        });
                budgetManager.charge(
                        request.runId(), toolName, response.model(), response.inputTokens(), response.outputTokens());
                circuitBreaker.recordSuccess(toolName);
                breakerEntered = false;
                saveCheckpoint(request.runId(), stepKey, inputHash, response);
                return response;
            } catch (ProviderException exception) {
                if (exception.dailyQuotaExhausted()) {
                    budgetManager.latchDailyQuotaExhausted(quotaModel);
                }
                if (breakerEntered) {
                    if (exception.statusCode() == 429
                            || (exception.retryable() && attempt < maxAttempts)) {
                        circuitBreaker.releaseProbe(toolName);
                    } else {
                        circuitBreaker.recordFailure(toolName);
                    }
                }
                if (exception.dailyQuotaExhausted()
                        || !exception.retryable()
                        || attempt >= maxAttempts) {
                    throw exception;
                }
                Duration delay = retryDelay(exception, attempt);
                if (exception.retryAfter() != null && exception.retryAfter().compareTo(MAX_RETRY_WAIT) > 0) {
                    log.warn("Provider retry stopped provider={} status={} retryAfter={} maximum={}",
                            toolName, exception.statusCode(), exception.retryAfter(), MAX_RETRY_WAIT);
                    throw new ProviderException(
                            "Provider requested a retry delay longer than 60 seconds",
                            false,
                            exception.statusCode(),
                            exception.retryAfter(),
                            false,
                            exception);
                }
                var remainingTime = budgetManager.remainingTime(request.runId());
                if (remainingTime.isPresent()
                        && (remainingTime.get().isZero() || delay.compareTo(remainingTime.get()) >= 0)) {
                    throw new com.emi.research_agent.budget.RunBudgetLimitException(
                            com.emi.research_agent.budget.RunBudgetLimitException.Limit.TIME);
                }
                log.info("Provider retry provider={} status={} attempt={}/{} delay={}",
                        toolName, exception.statusCode(), attempt, maxAttempts, delay);
                budgetManager.releaseCallReservation(request.runId());
                budgetReserved = false;
                pauseBeforeRetry(delay);
            } finally {
                if (budgetReserved) {
                    budgetManager.releaseCallReservation(request.runId());
                }
            }
        }
    }

    private String quotaModel(String model) {
        return model == null || model.isBlank() ? toolName : model;
    }

    private ProviderException dailyQuotaFailure(String model) {
        return new ProviderException(
                "Daily quota is already exhausted for model " + model,
                false,
                429,
                null,
                true,
                null);
    }

    private LlmResponse findTracedResponse(UUID runId, String inputJson) {
        return researchStore.findTraceEvents(runId).stream()
                .filter(event -> event.tool().equals(toolName)
                        && event.status().equals("SUCCESS")
                        && event.inputJson().equals(inputJson))
                .findFirst()
                .map(event -> readResponse(event.outputJson()))
                .orElse(null);
    }

    private void saveCheckpoint(UUID runId, String stepKey, String inputHash, LlmResponse response) {
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(),
                runId,
                stepKey,
                "LLM_CALL",
                inputHash,
                writeJson(response),
                "COMPLETED",
                now,
                now));
    }

    private LlmResponse readResponse(String json) {
        try {
            return objectMapper.readValue(json, LlmResponse.class);
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the saved LLM response checkpoint", exception);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize LLM checkpoint data", exception);
        }
    }

    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private Duration retryDelay(ProviderException exception, int attempt) {
        if (exception.retryAfter() != null) {
            return exception.retryAfter();
        }
        long multiplier = 1L << Math.min(attempt - 1, 20);
        long baseDelay = Math.min(retry.initialDelay().toMillis(), MAX_RETRY_WAIT.toMillis());
        long maxDelay = Math.min(retry.maxDelay().toMillis(), MAX_RETRY_WAIT.toMillis());
        long delayMillis = baseDelay == 0 || maxDelay == 0
                ? 0
                : baseDelay > maxDelay / multiplier ? maxDelay : baseDelay * multiplier;
        return Duration.ofMillis(delayMillis);
    }

    private void pauseBeforeRetry(Duration delay) {
        try {
            TimeUnit.NANOSECONDS.sleep(delay.toNanos());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ProviderException("Provider retry was interrupted", false, exception);
        }
    }
}
