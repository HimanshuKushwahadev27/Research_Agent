package com.emi.research_agent.trace;

import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class SecretRedactor {
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(Bearer\\s+)[A-Za-z0-9._~+/-]+=*"
                    + "|(?<![A-Za-z0-9_])([\"']?authorization[\"']?\\s*[:=]\\s*)([\"']?)(?!\\s*Bearer\\s+)([^\"'\\r\\n,;]+)([\"']?)"
                    + "|(?<![A-Za-z0-9_])([\"']?(?:api[_-]?key|access[_-]?token|secret|password|key|token)[\"']?\\s*[=:]\\s*)([\"']?)([^&\\s\"'`,;]+)([\"']?)");

    public String redact(String value) {
        if (value == null) {
            return null;
        }
        Matcher matcher = SECRET.matcher(value);
        StringBuilder redacted = new StringBuilder(value.length());
        while (matcher.find()) {
            String replacement;
            if (matcher.group(1) != null) {
                replacement = matcher.group(1) + "[REDACTED]";
            } else if (matcher.group(2) != null) {
                replacement = matcher.group(2) + groupOrEmpty(matcher, 3) + "[REDACTED]"
                        + groupOrEmpty(matcher, 5);
            } else {
                replacement = matcher.group(6) + groupOrEmpty(matcher, 7) + "[REDACTED]"
                        + groupOrEmpty(matcher, 9);
            }
            matcher.appendReplacement(redacted, Matcher.quoteReplacement(replacement));
        }
        return matcher.appendTail(redacted).toString();
    }

    private String groupOrEmpty(Matcher matcher, int group) {
        String value = matcher.group(group);
        return value == null ? "" : value;
    }
}
