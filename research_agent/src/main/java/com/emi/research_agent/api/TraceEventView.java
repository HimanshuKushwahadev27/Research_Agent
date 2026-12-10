package com.emi.research_agent.api;

import java.time.Instant;

/** Redacted JSON export of one trace event. */
public record TraceEventView(
        String type,
        String tool,
        String input,
        String output,
        long inputTokens,
        long outputTokens,
        long latencyMs,
        String status,
        String error,
        Instant timestamp
) {
}
