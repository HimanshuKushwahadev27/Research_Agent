package com.emi.research_agent.tools.common;

import java.time.Instant;

/**
 * Application clock boundary for deterministic tests.
 */
public interface Clock {
    Instant instant();
}
