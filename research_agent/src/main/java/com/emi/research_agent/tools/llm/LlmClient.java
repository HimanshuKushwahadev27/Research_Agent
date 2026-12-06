package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;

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

        public ProviderException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }

        public ProviderException(String message, boolean retryable, Throwable cause) {
            super(message, cause);
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
