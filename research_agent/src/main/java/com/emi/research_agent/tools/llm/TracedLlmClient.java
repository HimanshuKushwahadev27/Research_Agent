package com.emi.research_agent.tools.llm;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.trace.ToolCallRecorder;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;


// A wrapper around an LLM client that records the request and response for tracing and charges the budget manager for the tokens used.
public class TracedLlmClient implements LlmClient {
    private final String toolName;
    private final LlmClient delegate;
    private final ToolCallRecorder recorder;
    private final BudgetManager budgetManager;
    private final ToolClientProperties.RetryConfig retry;

    public TracedLlmClient(
            String toolName,
            LlmClient delegate,
            ToolCallRecorder recorder,
            BudgetManager budgetManager,
            ToolClientProperties.RetryConfig retry
    ) {
        this.toolName = toolName;
        this.delegate = delegate;
        this.recorder = recorder;
        this.budgetManager = budgetManager;
        this.retry = retry;
    }

    @Override
    public LlmResponse generateJson(LlmRequest request) {
        for (int attempt = 1; ; attempt++) {
            try {
                var response = recorder.record(
                        request.runId(), toolName, request, () -> delegate.generateJson(request));
                budgetManager.charge(
                        request.runId(), toolName, response.model(), response.inputTokens(), response.outputTokens());
                return response;
            } catch (ProviderException exception) {
                if (!exception.retryable() || attempt >= retry.maxAttempts()) {
                    throw exception;
                }
                pauseBeforeRetry(attempt);
            }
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
