package com.emi.research_agent.tools.dto.request;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record SearchRequest(UUID runId, String query, int maxResults, List<String> blockedDomains) {
    public SearchRequest {
        Objects.requireNonNull(runId, "runId");
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query must not be blank");
        }
        if (maxResults < 1) {
            throw new IllegalArgumentException("maxResults must be positive");
        }
        blockedDomains = List.copyOf(blockedDomains);
    }
}
