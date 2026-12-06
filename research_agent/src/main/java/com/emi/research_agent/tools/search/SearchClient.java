package com.emi.research_agent.tools.search;

import com.emi.research_agent.tools.dto.request.SearchRequest;
import com.emi.research_agent.tools.dto.response.SearchResult;

import java.util.List;

/**
 * Searches the public web and returns source candidates.
 */
public interface SearchClient {
    List<SearchResult> search(SearchRequest request);

    /**
     * Signals an expected search-provider failure.
     */
    class SearchException extends RuntimeException {
        private final boolean retryable;

        public SearchException(String message, Throwable cause, boolean retryable) {
            super(message, cause);
            this.retryable = retryable;
        }

        public SearchException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
