package com.emi.research_agent.tools.dto.request;

import java.net.URI;
import java.util.Objects;
import java.util.UUID;

public record PageFetchRequest(UUID runId, URI uri) {
    public PageFetchRequest {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(uri, "uri");
    }
}
