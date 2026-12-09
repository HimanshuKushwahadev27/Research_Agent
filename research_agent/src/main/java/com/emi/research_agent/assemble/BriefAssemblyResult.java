package com.emi.research_agent.assemble;

import java.util.Objects;

public record BriefAssemblyResult(
        Status status,
        Brief brief,
        String markdown,
        String json,
        String explanation
) {
    public BriefAssemblyResult {
        Objects.requireNonNull(status, "status");
        if (explanation == null || explanation.isBlank()) {
            throw new IllegalArgumentException("assembly explanation must not be blank");
        }
        boolean assembled = status == Status.COMPLETE || status == Status.PARTIAL;
        if (assembled && (brief == null || markdown == null || json == null)) {
            throw new IllegalArgumentException("assembled results require a brief, Markdown, and JSON");
        }
        if (!assembled && (brief != null || markdown != null || json != null)) {
            throw new IllegalArgumentException("unresolved results must not contain a brief");
        }
    }

    public enum Status {
        COMPLETE,
        PARTIAL,
        NOT_FOUND,
        NEEDS_CLARIFICATION,
        UNAVAILABLE
    }
}
