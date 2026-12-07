package com.emi.research_agent.extract;

import java.util.List;

// Represents the result of a claim extraction process, including the status of the extraction, the list of extracted claims, and counts of processed notes, rejected notes, rejected claims, and model failures
public record ClaimExtractionResult(
        Status status,
        List<AtomicClaim> claims,
        int notesProcessed,
        int notesRejected,
        int claimsRejected,
        int modelFailures
) {
    public ClaimExtractionResult {
        if (status == null || notesProcessed < 0 || notesRejected < 0
                || claimsRejected < 0 || modelFailures < 0) {
            throw new IllegalArgumentException("claim extraction result is invalid");
        }
        claims = List.copyOf(claims);
    }

    public enum Status {
        COMPLETE,
        PARTIAL
    }
}
