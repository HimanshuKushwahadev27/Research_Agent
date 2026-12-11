package com.emi.research_agent.verify;

import com.emi.research_agent.assemble.Brief;

import java.util.Optional;

/** Locates a citation quote only when its saved offsets still match the page text. */
public final class EvidenceQuoteLocator {
    private EvidenceQuoteLocator() {
    }

    public static Optional<Range> locate(String pageText, Brief.Source source) {
        if (pageText == null || pageText.isBlank() || source == null
                || source.evidenceQuote() == null || source.evidenceQuote().isBlank()) {
            return Optional.empty();
        }
        int start = source.evidenceStart();
        int end = source.evidenceEnd();
        if (start < 0 || end > pageText.length() || end <= start
                || end - start != source.evidenceQuote().length()
                || !pageText.substring(start, end).equals(source.evidenceQuote())) {
            return Optional.empty();
        }
        return Optional.of(new Range(start, end));
    }

    public record Range(int start, int end) {
    }
}
