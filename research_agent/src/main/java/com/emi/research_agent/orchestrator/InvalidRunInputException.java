package com.emi.research_agent.orchestrator;

/** Indicates that a submitted run input cannot be accepted. */
public class InvalidRunInputException extends RuntimeException {
    public InvalidRunInputException(String message) {
        super(message);
    }

    public InvalidRunInputException(String message, Throwable cause) {
        super(message, cause);
    }
}
