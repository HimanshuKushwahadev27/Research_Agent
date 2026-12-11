package com.emi.research_agent.verify;

import com.emi.research_agent.assemble.Brief;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceQuoteLocatorTest {
    @Test
    void locatesQuoteOnlyWhenSavedOffsetsMatch() {
        String pageText = "Acme was founded in 2020.";
        Brief.Source source = source("Acme was founded", 0, 16);

        assertThat(EvidenceQuoteLocator.locate(pageText, source))
                .contains(new EvidenceQuoteLocator.Range(0, 16));
        assertThat(EvidenceQuoteLocator.locate(pageText, source("Acme was founded", 1, 17)))
                .isEmpty();
    }

    private Brief.Source source(String quote, int start, int end) {
        return new Brief.Source(
                "https://acme.example/about", "About Acme", "acme.example",
                null, Instant.parse("2026-06-01T00:00:00Z"), quote, start, end);
    }
}
