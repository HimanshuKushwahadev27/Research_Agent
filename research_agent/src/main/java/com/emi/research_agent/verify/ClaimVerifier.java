package com.emi.research_agent.verify;

import java.util.List;
import java.util.UUID;

/**
 * Independently assesses claims using only their cited source passages.
 */
public interface ClaimVerifier {
    List<Assessment> verifyBatch(UUID runId, List<VerificationInput> inputs);

    record VerificationInput(String claimId, String claimText, List<SourcePassage> sources) {
        public VerificationInput {
            if (claimId == null || claimId.isBlank()
                    || claimText == null || claimText.isBlank()
                    || sources == null || sources.isEmpty()) {
                throw new IllegalArgumentException("claim verification input is invalid");
            }
            sources = List.copyOf(sources);
        }
    }

    record SourcePassage(String url, String text) {
        public SourcePassage {
            if (url == null || url.isBlank() || text == null || text.isBlank()) {
                throw new IllegalArgumentException("cited source passage is invalid");
            }
        }
    }

    record Assessment(
            String claimId,
            Verdict verdict,
            String rationale,
            String supportingQuote,
            String supportingSourceUrl,
            String correctedClaim
    ) {
        public Assessment {
            if (claimId == null || claimId.isBlank()
                    || verdict == null
                    || rationale == null || rationale.isBlank()) {
                throw new IllegalArgumentException("claim assessment is invalid");
            }
        }
    }

    enum Verdict {
        SUPPORTED,
        PARTIALLY_SUPPORTED,
        NOT_SUPPORTED,
        CONTRADICTED
    }
}
