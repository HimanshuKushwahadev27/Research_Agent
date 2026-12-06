package com.emi.research_agent.trace;

import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

@Component

//redacts (removing)secrets from the text using regex patterns for JSON secrets, Bearer tokens, and API key parameters
public class SecretRedactor {
    private static final Pattern JSON_SECRET = Pattern.compile(
            "(?i)(\"(?:api[_-]?key|authorization|access[_-]?token|secret|password)\"\\s*:\\s*\")[^\"]*(\")");
    private static final Pattern BEARER = Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._~+/-]+=*");
    private static final Pattern API_KEY_PARAMETER = Pattern.compile(
            "(?i)([?&](?:key|api_key|token)=)[^&\\s]+");

    public String redact(String value) {
        if (value == null) {
            return null;
        }
        return API_KEY_PARAMETER.matcher(
                BEARER.matcher(
                        JSON_SECRET.matcher(value).replaceAll("$1[REDACTED]$2"))
                        .replaceAll("Bearer [REDACTED]"))
                .replaceAll("$1[REDACTED]");
    }
}
