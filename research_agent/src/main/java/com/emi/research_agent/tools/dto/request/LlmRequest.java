package com.emi.research_agent.tools.dto.request;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;
import java.util.UUID;

public record LlmRequest(
        UUID runId,
        String model,
        String systemPrompt,
        String userPrompt,
        JsonNode jsonSchema,
        double temperature,
        int maxOutputTokens
) {
    public LlmRequest {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(systemPrompt, "systemPrompt");
        Objects.requireNonNull(userPrompt, "userPrompt");
        Objects.requireNonNull(jsonSchema, "jsonSchema");
        if (!jsonSchema.isObject()) {
            throw new IllegalArgumentException("jsonSchema must be a JSON object");
        }
        if (!Double.isFinite(temperature) || temperature < 0 || temperature > 2) {
            throw new IllegalArgumentException("temperature must be between 0 and 2");
        }
        if (maxOutputTokens < 1) {
            throw new IllegalArgumentException("maxOutputTokens must be positive");
        }
    }
}
