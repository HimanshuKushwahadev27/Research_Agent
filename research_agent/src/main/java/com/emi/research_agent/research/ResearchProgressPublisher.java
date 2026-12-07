package com.emi.research_agent.research;

/**
 * Publishes progress updates emitted by the research loop.
 */
public interface ResearchProgressPublisher {
    void publish(ResearchProgressEvent event);
}
