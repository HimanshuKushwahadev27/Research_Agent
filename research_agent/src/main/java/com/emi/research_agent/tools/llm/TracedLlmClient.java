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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.UUID;

@RequiredArgsConstructor 
// A wrapper around an LLM client that records the request and response for tracing and charges the budget manager for the tokens used.
public class TracedLlmClient implements LlmClient {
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

        for (int attempt = 1; ; attempt++) {
            boolean breakerEntered = false;
            try {
                cancellationRegistry.check(request.runId());
                long estimatedInputTokens = (request.systemPrompt().length()
                        + request.userPrompt().length()
                        + request.jsonSchema().toString().length() + 3L) / 4L;
                budgetManager.checkBeforeCall(
                        request.runId(), toolName, request.model(), estimatedInputTokens, request.maxOutputTokens());
                circuitBreaker.beforeCall(toolName);
                breakerEntered = true;
                var response = recorder.record(
                        request.runId(), toolName, request, () -> delegate.generateJson(request));
                budgetManager.charge(
                        request.runId(), toolName, response.model(), response.inputTokens(), response.outputTokens());
                circuitBreaker.recordSuccess(toolName);
                breakerEntered = false;
                saveCheckpoint(request.runId(), stepKey, inputHash, response);
                return response;
            } catch (ProviderException exception) {
                if (breakerEntered) {
                    circuitBreaker.recordFailure(toolName);
                }
                if (!exception.retryable() || attempt >= retry.maxAttempts()) {
                    throw exception;
                }
                pauseBeforeRetry(attempt);
            }
        }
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

    private void pauseBeforeRetry(int attempt) {
        long multiplier = 1L << Math.min(attempt - 1, 20);
        long baseDelay = retry.initialDelay().toMillis();
        long maxDelay = retry.maxDelay().toMillis();
        long delay = baseDelay == 0 || maxDelay == 0
                ? 0
                : baseDelay > maxDelay / multiplier ? maxDelay : baseDelay * multiplier;
        try {
            Thread.sleep(delay);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ProviderException("Provider retry was interrupted", false, exception);
        }
    }
}
