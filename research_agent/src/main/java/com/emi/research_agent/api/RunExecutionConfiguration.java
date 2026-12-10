package com.emi.research_agent.api;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Provides virtual-thread execution for submitted research runs. */
@Configuration
public class RunExecutionConfiguration {
    @Bean(destroyMethod = "close")
    ExecutorService researchRunExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }
}
