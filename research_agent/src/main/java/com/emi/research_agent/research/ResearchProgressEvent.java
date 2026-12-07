package com.emi.research_agent.research;

import java.time.Instant;
import java.util.UUID;

// Represents an event in the research progress, including the run ID, event type, round number, question ID, message, and timestamp.
public record ResearchProgressEvent(
        UUID runId,
        String eventType,
        int round,
        String questionId,
        String message,
        Instant occurredAt
) {
    public ResearchProgressEvent {
        if (runId == null || eventType == null || eventType.isBlank()
                || message == null || message.isBlank() || occurredAt == null) {
            throw new IllegalArgumentException("research progress event fields must not be blank");
        }
        if (round < 0) {
            throw new IllegalArgumentException("round cannot be negative");
        }
    }
}
