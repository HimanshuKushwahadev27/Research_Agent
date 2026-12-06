package com.emi.research_agent.tools.config;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.InMemoryBudgetManager;
import com.emi.research_agent.safety.FetchUrlGuard;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.ToolCallRecorder;
import com.emi.research_agent.tools.chunking.PageChunker;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.fetch.HttpPageFetcher;
import com.emi.research_agent.tools.fetch.PageFetcher;
import com.emi.research_agent.tools.fetch.TracedPageFetcher;
import com.emi.research_agent.tools.llm.GeminiLlmClient;
import com.emi.research_agent.tools.llm.GroqLlmClient;
import com.emi.research_agent.tools.llm.LlmClient;
import com.emi.research_agent.tools.llm.TracedLlmClient;
import com.emi.research_agent.tools.search.SearchClient;
import com.emi.research_agent.tools.search.TavilySearchClient;
import com.emi.research_agent.tools.search.TracedSearchClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.http.HttpClient;

@Configuration
@EnableConfigurationProperties(ToolClientProperties.class)
public class ToolClientConfiguration {
    @Bean
    HttpClient toolHttpClient(ToolClientProperties properties) {
        return HttpClient.newBuilder()
                .connectTimeout(properties.fetch().connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Bean
    PageChunker pageChunker(ToolClientProperties properties) {
        return new PageChunker(properties.fetch().chunkMaxChars());
    }

    @Bean
    BudgetManager budgetManager(ToolClientProperties properties, Clock clock) {
        return new InMemoryBudgetManager(properties, clock);
    }

    @Bean
    @Qualifier("geminiLlmClient")
    LlmClient geminiLlmClient(
            HttpClient toolHttpClient,
            ObjectMapper objectMapper,
            ToolClientProperties properties,
            ToolCallRecorder recorder,
            BudgetManager budgetManager
    ) {
        return new TracedLlmClient(
                "gemini",
                new GeminiLlmClient(toolHttpClient, objectMapper, properties.gemini()),
                recorder,
                budgetManager,
                properties.retry());
    }

    @Bean
    @Qualifier("groqLlmClient")
    LlmClient groqLlmClient(
            HttpClient toolHttpClient,
            ObjectMapper objectMapper,
            ToolClientProperties properties,
            ToolCallRecorder recorder,
            BudgetManager budgetManager
    ) {
        return new TracedLlmClient(
                "groq",
                new GroqLlmClient(toolHttpClient, objectMapper, properties.groq()),
                recorder,
                budgetManager,
                properties.retry());
    }

    @Bean
    SearchClient tavilySearchClient(
            HttpClient toolHttpClient,
            ObjectMapper objectMapper,
            ToolClientProperties properties,
            ToolCallRecorder recorder
    ) {
        return new TracedSearchClient(
                new TavilySearchClient(toolHttpClient, objectMapper, properties.tavily()), recorder);
    }

    @Bean
    PageFetcher httpPageFetcher(
            HttpClient toolHttpClient,
            FetchUrlGuard urlGuard,
            Clock clock,
            ToolClientProperties properties,
            ResearchStore researchStore,
            ToolCallRecorder recorder
    ) {
        return new TracedPageFetcher(
                new HttpPageFetcher(toolHttpClient, urlGuard, clock, properties.fetch()),
                urlGuard,
                researchStore,
                recorder,
                clock);
    }
}
