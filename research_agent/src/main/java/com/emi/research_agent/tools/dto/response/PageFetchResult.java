package com.emi.research_agent.tools.dto.response;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;

public record PageFetchResult(Status status, FetchedPage page, String message) {
    public PageFetchResult {
        if (status == Status.OK && page == null) {
            throw new IllegalArgumentException("successful fetch must include a page");
        }
        if (status != Status.OK && page != null) {
            throw new IllegalArgumentException("failed fetch must not include a page");
        }
    }

    public static PageFetchResult success(FetchedPage page) {
        return new PageFetchResult(Status.OK, page, null);
    }

    public static PageFetchResult failure(Status status, String message) {
        if (status == Status.OK) {
            throw new IllegalArgumentException("failure status cannot be OK");
        }
        return new PageFetchResult(status, null, message);
    }

    public enum Status {
        OK,
        PAYWALLED,
        LOGIN_WALL,
        CAPTCHA,
        EMPTY_OR_JS_ONLY,
        TIMEOUT,
        HTTP_ERROR,
        TOO_LARGE,
        UNSUPPORTED_CONTENT_TYPE,
        REDIRECT_LIMIT,
        UNSAFE_URL,
        BUDGET_LIMIT,
        INTERRUPTED
    }

    public record FetchedPage(
            URI finalUri,
            String title,
            LocalDate publishedDate,
            Instant retrievedAt,
            String text
    ) {
        public FetchedPage {
            if (finalUri == null || retrievedAt == null || text == null) {
                throw new IllegalArgumentException("fetched page requires a URI, retrieval time, and text");
            }
        }
    }
}
