package com.emi.research_agent.identify;

import java.util.List;

public record CompanyIdentificationResult(
        Status status,
        Identity resolvedEntity,
        List<Identity> candidates,
        String explanation
) {
    public CompanyIdentificationResult {
        candidates = List.copyOf(candidates);
        if (status == Status.RESOLVED && resolvedEntity == null) {
            throw new IllegalArgumentException("resolved result must include a selected entity");
        }
        if (status != Status.RESOLVED && resolvedEntity != null) {
            throw new IllegalArgumentException("only resolved results may include a selected entity");
        }
        if (explanation == null || explanation.isBlank()) {
            throw new IllegalArgumentException("explanation must not be blank");
        }
    }

    public enum Status {
        RESOLVED,
        NEEDS_CLARIFICATION,
        NOT_FOUND,
        UNAVAILABLE
    }

    public record Identity(
            String canonicalName,
            String domain,
            String country,
            String selectionReason,
            List<Evidence> evidence
    ) {
        public Identity {
            if (canonicalName == null || canonicalName.isBlank()) {
                throw new IllegalArgumentException("canonical name must not be blank");
            }
            if (selectionReason == null || selectionReason.isBlank()) {
                throw new IllegalArgumentException("selection reason must not be blank");
            }
            evidence = List.copyOf(evidence);
            if (evidence.isEmpty()) {
                throw new IllegalArgumentException("identity must include supporting evidence");
            }
        }
    }

    public record Evidence(String url, String quote, int startOffset, int endOffset) {
        public Evidence {
            if (url == null || url.isBlank() || quote == null || quote.isBlank()) {
                throw new IllegalArgumentException("evidence requires a source URL and quote");
            }
            if (startOffset < 0 || endOffset <= startOffset || endOffset - startOffset != quote.length()) {
                throw new IllegalArgumentException("evidence offsets are invalid");
            }
        }
    }
}
