package com.emi.research_agent.tools.dto.response;

public record LlmResponse(String json, String model, long inputTokens, long outputTokens) {
    public LlmResponse {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("json response must not be blank");
        }
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("token counts cannot be negative");
        }
    }
}
