package com.emi.research_agent.tools.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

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
            int maxOutputTokens,
            Duration minInterval,
            int maxTokensPerMinute
    ) {
        public ProviderConfig(
                String apiKey,
                String baseUrl,
                String model,
                Duration timeout,
                int maxOutputTokens
        ) {
            this(apiKey, baseUrl, model, timeout, maxOutputTokens, null, 0);
        }

        @ConstructorBinding
        public ProviderConfig {
            if (minInterval == null) {
                minInterval = model != null && model.toLowerCase().contains("gemini")
                        ? Duration.ofMillis(4500)
                        : Duration.ofSeconds(2);
            }
            if (maxTokensPerMinute < 0) {
                throw new IllegalArgumentException("provider token rate limit cannot be negative");
            }
            if (maxTokensPerMinute == 0 && model != null && model.contains("gpt-oss-20b")) {
                maxTokensPerMinute = 6000;
            }
        }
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
