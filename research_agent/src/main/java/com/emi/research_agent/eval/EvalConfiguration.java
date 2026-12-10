package com.emi.research_agent.eval;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Enables evaluation runner configuration properties. */
@Configuration
@EnableConfigurationProperties(EvalProperties.class)
public class EvalConfiguration {
}
