package com.emi.research_agent.extract;

import com.emi.research_agent.assemble.Brief;

import java.util.List;
import java.util.Objects;

// A simple record to represent an atomic claim extracted from a source, including its ID, section, text, and supporting sources. 
public record AtomicClaim(
        String id,
        Brief.SectionKey section,
        String text,
        List<Brief.Source> sources
) {
    public AtomicClaim {
        if (id == null || id.isBlank() || text == null || text.isBlank()) {
            throw new IllegalArgumentException("claim ID and text must not be blank");
        }
        Objects.requireNonNull(section, "section");
        sources = List.copyOf(sources);
        if (sources.isEmpty()) {
            throw new IllegalArgumentException("claim must include source evidence");
        }
    }

    public Brief.Claim toBriefClaim() {
        return new Brief.Claim(
                id,
                text,
                sources,
                new Brief.Verification(Brief.VerificationStatus.PENDING, Brief.VerificationMethod.NONE, null),
                null);
    }
}
