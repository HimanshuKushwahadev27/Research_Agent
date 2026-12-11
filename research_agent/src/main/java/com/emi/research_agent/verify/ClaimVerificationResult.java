package com.emi.research_agent.verify;

import com.emi.research_agent.assemble.Brief;

import java.util.List;

public record ClaimVerificationResult(
        Status status,
        List<Brief.Claim> claims,
        Statistics statistics,
        int verificationFailures,
        String unverifiedReason
) {
    public ClaimVerificationResult(
            Status status,
            List<Brief.Claim> claims,
            Statistics statistics,
            int verificationFailures
    ) {
        this(status, claims, statistics, verificationFailures, null);
    }

    public ClaimVerificationResult {
        if (status == null || statistics == null || verificationFailures < 0) {
            throw new IllegalArgumentException("claim verification result is invalid");
        }
        claims = List.copyOf(claims);
    }

    public enum Status {
        COMPLETE,
        PARTIAL
    }

    public record Statistics(
            int total,
            int supported,
            int corrected,
            int removed,
            int unsupportedInFinal,
            int unverified
    ) {
        public Statistics(int total, int supported, int corrected, int removed, int unsupportedInFinal) {
            this(total, supported, corrected, removed, unsupportedInFinal, 0);
        }

        public Statistics {
            if (total < 0 || supported < 0 || corrected < 0 || removed < 0
                    || unsupportedInFinal < 0 || unverified < 0
                    || supported + removed + unverified != total
                    || corrected > supported || unsupportedInFinal > supported) {
                throw new IllegalArgumentException("claim verification statistics are invalid");
            }
        }
    }
}
