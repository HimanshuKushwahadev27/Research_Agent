package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;

import java.time.Duration;

/**
 * Generates schema-constrained JSON through an external language model.
 */
public interface LlmClient {
    LlmResponse generateJson(LlmRequest request);

    /**
     * Signals an expected provider failure and whether retrying may succeed.
     */
    class ProviderException extends RuntimeException {
        private final boolean retryable;
        private final int statusCode;
        private final Duration retryAfter;
        private final boolean dailyQuotaExhausted;

        public ProviderException(String message, boolean retryable) {
            this(message, retryable, -1, null, false, null);
        }

        public ProviderException(String message, boolean retryable, Throwable cause) {
            this(message, retryable, -1, null, false, cause);
        }

        public ProviderException(
                String message,
                boolean retryable,
                int statusCode,
                Duration retryAfter,
                boolean dailyQuotaExhausted,
                Throwable cause
        ) {
            super(message, cause);
            this.retryable = retryable;
            this.statusCode = statusCode;
            this.retryAfter = retryAfter;
            this.dailyQuotaExhausted = dailyQuotaExhausted;
        }

        public boolean retryable() {
            return retryable;
        }

        public int statusCode() {
            return statusCode;
        }

        public Duration retryAfter() {
            return retryAfter;
        }

        public boolean dailyQuotaExhausted() {
            return dailyQuotaExhausted;
        }
    }
}
