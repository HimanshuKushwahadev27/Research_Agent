package com.emi.research_agent.tools.fetch;

import com.emi.research_agent.safety.FetchUrlGuard;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.PageFetchRequest;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Locale;

public class HttpPageFetcher implements PageFetcher {
    private final HttpClient httpClient;
    private final FetchUrlGuard urlGuard;
    private final Clock clock;
    private final ToolClientProperties.FetchConfig config;

    public HttpPageFetcher(
            HttpClient httpClient,
            FetchUrlGuard urlGuard,
            Clock clock,
            ToolClientProperties.FetchConfig config
    ) {
        this.httpClient = httpClient;
        this.urlGuard = urlGuard;
        this.clock = clock;
        this.config = config;
    }

    @Override
    public PageFetchResult fetch(PageFetchRequest request) {
        URI currentUri = request.uri();
        int redirects = 0;
        while (true) {
            try {
                urlGuard.validate(currentUri);
                var httpRequest = HttpRequest.newBuilder(currentUri)
                        .timeout(config.timeout())
                        .header("User-Agent", config.userAgent())
                        .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.1")
                        .GET()
                        .build();
                var response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
                int statusCode = response.statusCode();
                if (isRedirect(statusCode)) {
                    try (InputStream ignored = response.body()) {
                        var location = response.headers().firstValue("location");
                        if (location.isEmpty()) {
                            return PageFetchResult.failure(PageFetchResult.Status.HTTP_ERROR,
                                    "Redirect response did not contain a Location header");
                        }
                        if (redirects >= config.maxRedirects()) {
                            return PageFetchResult.failure(PageFetchResult.Status.REDIRECT_LIMIT,
                                    "Page exceeded the redirect limit");
                        }
                        try {
                            currentUri = currentUri.resolve(location.get());
                        } catch (IllegalArgumentException exception) {
                            return PageFetchResult.failure(PageFetchResult.Status.UNSAFE_URL,
                                    "Redirect target was invalid");
                        }
                        redirects++;
                    }
                    continue;
                }

                try (InputStream body = response.body()) {
                    byte[] content = readBounded(body);
                    if (content.length > config.maxResponseBytes()) {
                        return PageFetchResult.failure(PageFetchResult.Status.TOO_LARGE,
                                "Page response exceeded the configured byte limit");
                    }
                    String contentType = response.headers().firstValue("content-type").orElse("");
                    if (statusCode < 200 || statusCode >= 300) {
                        return classifyHttpFailure(statusCode, content, contentType);
                    }
                    if (!isSupportedContentType(contentType)) {
                        return PageFetchResult.failure(PageFetchResult.Status.UNSUPPORTED_CONTENT_TYPE,
                                "Page response was not HTML or plain text");
                    }
                    var page = extract(content, contentType, currentUri);
                    if (page.text().isBlank()) {
                        return PageFetchResult.failure(PageFetchResult.Status.EMPTY_OR_JS_ONLY,
                                "Page did not contain readable text");
                    }
                    var block = detectBlock(page.text());
                    if (block != null) {
                        return PageFetchResult.failure(block,
                                "Page content indicates a " + block.name().toLowerCase(Locale.ROOT));
                    }
                    return PageFetchResult.success(page);
                }
            } catch (FetchUrlGuard.UnsafeUrlException exception) {
                return PageFetchResult.failure(PageFetchResult.Status.UNSAFE_URL, exception.getMessage());
            } catch (java.net.http.HttpTimeoutException exception) {
                return PageFetchResult.failure(PageFetchResult.Status.TIMEOUT, "Page request timed out");
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                return PageFetchResult.failure(PageFetchResult.Status.INTERRUPTED,
                        "Page request was interrupted");
            } catch (IOException exception) {
                return PageFetchResult.failure(PageFetchResult.Status.HTTP_ERROR,
                        "Page response could not be read");
            } catch (IllegalArgumentException exception) {
                return PageFetchResult.failure(PageFetchResult.Status.HTTP_ERROR,
                        "Page response could not be parsed");
            }
        }
    }

    private byte[] readBounded(InputStream input) throws IOException {
        return input.readNBytes(config.maxResponseBytes() + 1);
    }

    private PageFetchResult.FetchedPage extract(byte[] content, String contentType, URI uri) throws IOException {
        String charsetName = contentType.matches("(?is).*charset\\s*=\\s*[^;]+.*")
                ? contentType.replaceFirst("(?is).*charset\\s*=\\s*['\"]?([^;'\"]+).*", "$1").trim()
                : null;
        String charset = charsetName;
        if (charsetName != null) {
            try {
                charset = Charset.forName(charsetName).name();
            } catch (IllegalArgumentException exception) {
                charset = null;
            }
        }
        Document document = Jsoup.parse(new ByteArrayInputStream(content), charset, uri.toString());
        document.select("script,style,noscript,svg,iframe,canvas,template").remove();
        document.select("[hidden],[aria-hidden=true],[style*=display:none],[style*=visibility:hidden]").remove();
        String text = document.body() == null ? "" : document.body().text();
        return new PageFetchResult.FetchedPage(
                uri,
                document.title(),
                publicationDate(document),
                clock.instant(),
                text);
    }

    private LocalDate publicationDate(Document document) {
        String[] selectors = {
                "meta[property=article:published_time]",
                "meta[name=date]",
                "meta[name=publish_date]",
                "meta[name=publication_date]",
                "time[datetime]"
        };
        for (String selector : selectors) {
            var element = document.selectFirst(selector);
            if (element == null) {
                continue;
            }
            String value = element.hasAttr("content")
                    ? element.attr("content") : element.attr("datetime");
            var parsed = parseDate(value);
            if (parsed != null) {
                return parsed;
            }
        }
        return null;
    }

    private LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value).toLocalDate();
            } catch (DateTimeParseException ignoredAgain) {
                try {
                    return Instant.parse(value).atZone(java.time.ZoneOffset.UTC).toLocalDate();
                } catch (DateTimeParseException ignoredFinal) {
                    return null;
                }
            }
        }
    }

    private PageFetchResult.Status detectBlock(String text) {
        String normalized = text.toLowerCase(Locale.ROOT);
        if (normalized.contains("verify you are human") || normalized.contains("captcha")) {
            return PageFetchResult.Status.CAPTCHA;
        }
        if (normalized.contains("sign in to continue") || normalized.contains("log in to continue")
                || normalized.contains("login required")) {
            return PageFetchResult.Status.LOGIN_WALL;
        }
        if (normalized.contains("subscribe to continue") || normalized.contains("subscription required")
                || normalized.contains("paywall")) {
            return PageFetchResult.Status.PAYWALLED;
        }
        return null;
    }

    private PageFetchResult classifyHttpFailure(int status, byte[] content, String contentType) {
        String text = isSupportedContentType(contentType)
                ? new String(content, java.nio.charset.StandardCharsets.UTF_8).toLowerCase(Locale.ROOT)
                : "";
        if (status == 401) {
            return PageFetchResult.failure(PageFetchResult.Status.LOGIN_WALL, "Page requires authentication");
        }
        if (status == 402 || text.contains("subscription required") || text.contains("subscribe to continue")) {
            return PageFetchResult.failure(PageFetchResult.Status.PAYWALLED, "Page requires a subscription");
        }
        if (text.contains("captcha") || text.contains("verify you are human")) {
            return PageFetchResult.failure(PageFetchResult.Status.CAPTCHA, "Page returned a CAPTCHA challenge");
        }
        return PageFetchResult.failure(PageFetchResult.Status.HTTP_ERROR, "Page returned HTTP " + status);
    }

    private boolean isSupportedContentType(String contentType) {
        String normalized = contentType.toLowerCase(Locale.ROOT);
        return normalized.contains("text/html") || normalized.contains("application/xhtml+xml")
                || normalized.contains("text/plain");
    }

    private boolean isRedirect(int statusCode) {
        return statusCode == 301 || statusCode == 302 || statusCode == 303
                || statusCode == 307 || statusCode == 308;
    }
}
