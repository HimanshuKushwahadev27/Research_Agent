package com.emi.research_agent.orchestrator;

/** Indicates that a requested operation is not valid for the run's current state. */
public class RunStateConflictException extends RuntimeException {
    public RunStateConflictException(String message) {
        super(message);
    }
}
