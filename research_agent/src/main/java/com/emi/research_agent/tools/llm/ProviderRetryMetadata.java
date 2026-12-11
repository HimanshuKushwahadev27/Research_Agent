package com.emi.research_agent.tools.llm;

import com.emi.research_agent.tools.common.Clock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ProviderRetryMetadata {
    private static final Pattern RETRY_DELAY = Pattern.compile("^([0-9]+(?:\\.[0-9]+)?)s$");
    private static final Pattern DAILY_QUOTA = Pattern.compile(
            "(?i)(?:daily|per[_\\s-]+day)[\\s\\S]{0,80}(?:quota|limit|request|token)"
                    + "|(?:quota|limit|request|token)[\\s\\S]{0,80}(?:daily|per[_\\s-]+day)");

    private ProviderRetryMetadata() {
    }

    static Duration retryAfter(String header, String responseBody, ObjectMapper objectMapper, Clock clock) {
        if (header != null && !header.isBlank()) {
            try {
                return Duration.ofSeconds(Math.max(0, Long.parseLong(header.trim())));
            } catch (NumberFormatException ignored) {
                try {
                    Instant retryAt = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                    Duration delay = Duration.between(clock.instant(), retryAt);
                    return delay.isNegative() ? Duration.ZERO : delay;
                } catch (RuntimeException ignoredDate) {
                    return bodyRetryAfter(responseBody, objectMapper);
                }
            }
        }
        return bodyRetryAfter(responseBody, objectMapper);
    }

    static boolean indicatesDailyQuota(String responseBody) {
        return responseBody != null && DAILY_QUOTA.matcher(responseBody).find();
    }

    private static Duration bodyRetryAfter(String responseBody, ObjectMapper objectMapper) {
        if (responseBody == null || responseBody.isBlank()) {
            return null;
        }
        try {
            JsonNode retryDelay = objectMapper.readTree(responseBody).findValue("retryDelay");
            if (retryDelay == null || !retryDelay.isTextual()) {
                return null;
            }
            Matcher matcher = RETRY_DELAY.matcher(retryDelay.asText());
            return matcher.matches()
                    ? Duration.ofMillis((long) (Double.parseDouble(matcher.group(1)) * 1000))
                    : null;
        } catch (IOException | NumberFormatException ignored) {
            return null;
        }
    }
}
