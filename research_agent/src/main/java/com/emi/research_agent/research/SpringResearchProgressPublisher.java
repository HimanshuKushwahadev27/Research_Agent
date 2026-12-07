package com.emi.research_agent.research;

import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SpringResearchProgressPublisher implements ResearchProgressPublisher {
    private final ApplicationEventPublisher eventPublisher;

    @Override
    public void publish(ResearchProgressEvent event) {
        eventPublisher.publishEvent(event);
    }
}
