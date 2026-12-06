package com.emi.research_agent.tools.common;

import org.springframework.stereotype.Component;

import java.time.Instant;

//provides real time system clock for testing and production

@Component
public class SystemClock implements Clock {
    @Override
    public Instant instant() {
        return Instant.now();
    }
}
