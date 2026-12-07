package com.emi.research_agent.research;

import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

//bounded settings from application.properties for research loop
@Component
@ConfigurationProperties(prefix = "research.loop")
public class ResearchLoopProperties {
    private int maxRounds = 3;
    private int maxConsecutiveNoProgressSearches = 3;
    private int maxQueriesPerQuestion = 2;
    private int maxPagesPerQuestion = 5;
    private int maxConcurrentFetches = 4;
    private int maxChunksPerPage = 4;

    @PostConstruct
    void validate() {
        if (maxRounds < 1 || maxConsecutiveNoProgressSearches < 1
                || maxQueriesPerQuestion < 1 || maxPagesPerQuestion < 1
                || maxConcurrentFetches < 1 || maxChunksPerPage < 1) {
            throw new IllegalArgumentException("research loop limits must be positive");
        }
    }

    public int getMaxRounds() {
        return maxRounds;
    }

    public void setMaxRounds(int maxRounds) {
        this.maxRounds = maxRounds;
    }

    public int getMaxConsecutiveNoProgressSearches() {
        return maxConsecutiveNoProgressSearches;
    }

    public void setMaxConsecutiveNoProgressSearches(int maxConsecutiveNoProgressSearches) {
        this.maxConsecutiveNoProgressSearches = maxConsecutiveNoProgressSearches;
    }

    public int getMaxQueriesPerQuestion() {
        return maxQueriesPerQuestion;
    }

    public void setMaxQueriesPerQuestion(int maxQueriesPerQuestion) {
        this.maxQueriesPerQuestion = maxQueriesPerQuestion;
    }

    public int getMaxPagesPerQuestion() {
        return maxPagesPerQuestion;
    }

    public void setMaxPagesPerQuestion(int maxPagesPerQuestion) {
        this.maxPagesPerQuestion = maxPagesPerQuestion;
    }

    public int getMaxConcurrentFetches() {
        return maxConcurrentFetches;
    }

    public void setMaxConcurrentFetches(int maxConcurrentFetches) {
        this.maxConcurrentFetches = maxConcurrentFetches;
    }

    public int getMaxChunksPerPage() {
        return maxChunksPerPage;
    }

    public void setMaxChunksPerPage(int maxChunksPerPage) {
        this.maxChunksPerPage = maxChunksPerPage;
    }
}
