package com.emi.research_agent.tools.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;


// Maps the configuration properties for the tool clients (Gemini, Groq, Tavily) and their associated settings such as API keys, base URLs, timeouts, and pricing information. It also includes nested records for provider-specific configurations, fetch settings, retry policies, and model pricing details. The properties are loaded from the application's configuration files using the prefix "research.tools".
@ConfigurationProperties(prefix = "research.tools")
public record ToolClientProperties(
        ProviderConfig gemini,
        ProviderConfig groq,
        TavilyConfig tavily,
        FetchConfig fetch,
        RetryConfig retry,
        PricingConfig pricing
) {
    public record ProviderConfig(
            String apiKey,
            String baseUrl,
            String model,
            Duration timeout,
            int maxOutputTokens
    ) {
    }

    public record TavilyConfig(
            String apiKey,
            String baseUrl,
            Duration timeout,
            int maxResults,
            List<String> blockedDomains
    ) {
        public TavilyConfig {
            blockedDomains = List.copyOf(blockedDomains);
        }
    }

    public record FetchConfig(
            Duration connectTimeout,
            Duration timeout,
            int maxResponseBytes,
            int maxRedirects,
            String userAgent,
            int chunkMaxChars
    ) {
    }

    public record RetryConfig(int maxAttempts, Duration initialDelay, Duration maxDelay) {
    }

    public record PricingConfig(Map<String, ModelPrice> models) {
        public PricingConfig {
            models = Map.copyOf(models);
        }
    }

    public record ModelPrice(BigDecimal inputUsdPerMillion, BigDecimal outputUsdPerMillion) {
        public ModelPrice {
            if (inputUsdPerMillion.signum() < 0 || outputUsdPerMillion.signum() < 0) {
                throw new IllegalArgumentException("model prices cannot be negative");
            }
        }
    }
}
