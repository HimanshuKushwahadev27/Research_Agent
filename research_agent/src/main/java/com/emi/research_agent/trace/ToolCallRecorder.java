package com.emi.research_agent.trace;

import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.function.Supplier;

// Records the input and output of tool calls(llm, search, fetch) for tracing and debugging purposes. It saves the trace events to a ResearchStore, including the input and output data, token counts, latency, status, and any errors that occurred during the tool call. The input and output data are serialized to JSON and redacted to remove any sensitive information before being saved.
@Component
public class ToolCallRecorder {
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final SecretRedactor redactor;
    private final Clock clock;

    public ToolCallRecorder(
            ResearchStore researchStore,
            ObjectMapper objectMapper,
            SecretRedactor redactor,
            Clock clock
    ) {
        this.researchStore = researchStore;
        this.objectMapper = objectMapper;
        this.redactor = redactor;
        this.clock = clock;
    }

    public <T> T record(UUID runId, String tool, Object input, Supplier<T> action) {
        long startedAt = System.nanoTime();
        try {
            T output = action.get();
            var status = output instanceof PageFetchResult pageResult
                    ? pageResult.status().name()
                    : "SUCCESS";
            var error = output instanceof PageFetchResult pageResult ? pageResult.message() : null;
            save(runId, tool, input, output, tokenCount(output, true), tokenCount(output, false),
                    elapsedMillis(startedAt), status, error);
            return output;
        } catch (RuntimeException failure) {
            try {
                save(runId, tool, input, null, 0, 0, elapsedMillis(startedAt),
                        "ERROR", failure.getMessage());
            } catch (RuntimeException traceFailure) {
                failure.addSuppressed(traceFailure);
            }
            throw failure;
        }
    }

    private void save(
            UUID runId,
            String tool,
            Object input,
            Object output,
            long inputTokens,
            long outputTokens,
            long latencyMs,
            String status,
            String error
    ) {
        researchStore.saveTraceEvent(new ResearchStore.TraceEventRecord(
                UUID.randomUUID(),
                runId,
                "TOOL_CALL",
                tool,
                serialize(input),
                serialize(output),
                inputTokens,
                outputTokens,
                latencyMs,
                status,
                redactor.redact(error),
                clock.instant()));
    }

    // Serialize the input or output object to a JSON string and redact any secrets.
    private String serialize(Object value) {
        try {
            return redactor.redact(objectMapper.writeValueAsString(value));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize tool trace data", exception);
        }
    }

    private long tokenCount(Object output, boolean input) {
        if (output instanceof LlmResponse response) {
            return input ? response.inputTokens() : response.outputTokens();
        }
        return 0;
    }

    private long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }
}
