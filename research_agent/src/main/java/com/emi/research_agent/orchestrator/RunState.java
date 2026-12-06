package com.emi.research_agent.orchestrator;

public enum RunState {
    CREATED,
    IDENTIFYING,
    AWAITING_USER,
    PLANNING,
    RESEARCHING,
    VERIFYING,
    ASSEMBLING,
    COMPLETED,
    PARTIAL,
    NOT_FOUND,
    FAILED,
    INTERRUPTED,
    CANCELLED
}
