package com.emi.research_agent.plan;

import com.emi.research_agent.assemble.Brief;

import java.util.List;
import java.util.Objects;

//simple record to represent a research plan for a given round, including the questions to be answered
public record ResearchPlan(int round, List<Question> questions, boolean templateFallback) {
    public ResearchPlan(int round, List<Question> questions) {
        this(round, questions, false);
    }

    public ResearchPlan {
        if (round < 1) {
            throw new IllegalArgumentException("round must be positive");
        }
        questions = List.copyOf(questions);
        if (questions.isEmpty()) {
            throw new IllegalArgumentException("a research plan must include questions");
        }
    }

    public record Question(
            String id,
            Brief.SectionKey section,
            String question,
            Priority priority,
            List<String> suggestedQueries,
            Status status
    ) {
        public Question {
            if (id == null || id.isBlank() || question == null || question.isBlank()) {
                throw new IllegalArgumentException("question id and text must not be blank");
            }
            Objects.requireNonNull(section, "section");
            Objects.requireNonNull(priority, "priority");
            Objects.requireNonNull(status, "status");
            suggestedQueries = List.copyOf(suggestedQueries);
            if (suggestedQueries.isEmpty() || suggestedQueries.stream().anyMatch(String::isBlank)) {
                throw new IllegalArgumentException("each question must include non-blank search queries");
            }
        }

        public Question withStatus(Status newStatus) {
            return new Question(id, section, question, priority, suggestedQueries, newStatus);
        }

        public Question withSuggestedQueries(List<String> queries) {
            return new Question(id, section, question, priority, queries, status);
        }
    }

    public enum Priority {
        HIGH,
        MEDIUM,
        LOW
    }

    public enum Status {
        OPEN,
        ANSWERED,
        PARTIAL,
        UNANSWERABLE
    }
}
