package com.emi.research_agent.research;

import com.emi.research_agent.plan.ResearchPlan;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

// The outcome: question states, source-backed notes, counts, and stop reason.
public record ResearchLoopResult(
        Status status,
        List<ResearchPlan.Question> questions,
        List<ResearchNote> notes,
        int rounds,
        int searches,
        int pagesFetched,
        int pagesFailed,
        StopReason stopReason,
        int providerFailures,
        boolean plannerFallbackUsed
) {
    public ResearchLoopResult(
            Status status,
            List<ResearchPlan.Question> questions,
            List<ResearchNote> notes,
            int rounds,
            int searches,
            int pagesFetched,
            int pagesFailed,
            StopReason stopReason,
            int providerFailures
    ) {
        this(status, questions, notes, rounds, searches, pagesFetched, pagesFailed, stopReason, providerFailures, false);
    }

    public ResearchLoopResult(
            Status status,
            List<ResearchPlan.Question> questions,
            List<ResearchNote> notes,
            int rounds,
            int searches,
            int pagesFetched,
            int pagesFailed,
            StopReason stopReason
    ) {
        this(status, questions, notes, rounds, searches, pagesFetched, pagesFailed, stopReason, 0, false);
    }

    public ResearchLoopResult {
        if (status == null) {
            throw new IllegalArgumentException("research loop status is required");
        }
        questions = List.copyOf(questions);
        notes = List.copyOf(notes);
        if (rounds < 0 || searches < 0 || pagesFetched < 0 || pagesFailed < 0
                || providerFailures < 0 || stopReason == null) {
            throw new IllegalArgumentException("research loop summary is invalid");
        }
    }

    public enum Status {
        COMPLETE,
        PARTIAL
    }

    public record ResearchNote(
            String questionId,
            String text,
            String sourceUrl,
            String sourceTitle,
            LocalDate publishedDate,
            Instant retrievedAt,
            String evidenceQuote,
            int evidenceStart,
            int evidenceEnd
    ) {
        public ResearchNote {
            if (questionId == null || questionId.isBlank() || text == null || text.isBlank()
                    || sourceUrl == null || sourceUrl.isBlank()
                    || evidenceQuote == null || evidenceQuote.isBlank()
                    || evidenceStart < 0 || evidenceEnd - evidenceStart != evidenceQuote.length()) {
                throw new IllegalArgumentException("research note requires source-backed text and valid offsets");
            }
        }
    }

    public enum StopReason {
        ALL_QUESTIONS_ANSWERED,
        HIGH_PRIORITY_QUESTIONS_ANSWERED,
        NO_PROGRESS,
        MAX_ROUNDS,
        TIME_RESERVED_FOR_VERIFICATION,
        TIME_LIMIT,
        TOKEN_LIMIT,
        COST_LIMIT,
        CALL_BUDGET,
        PROVIDER_DAILY_QUOTA_EXHAUSTED
    }
}
