package com.emi.research_agent.orchestrator;

/** Indicates that a requested research run does not exist. */
public class RunNotFoundException extends RuntimeException {
    public RunNotFoundException(String message) {
        super(message);
    }
}
