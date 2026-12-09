package com.emi.research_agent.tools.fetch;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.orchestrator.RunCancellationRegistry;
import com.emi.research_agent.safety.FetchUrlGuard;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.ToolCallRecorder;

import lombok.RequiredArgsConstructor;

import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.dto.request.PageFetchRequest;
import com.emi.research_agent.tools.dto.response.PageFetchResult;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * A wrapper around a PageFetcher that records the request and response for tracing, and caches the fetched pages in a ResearchStore. It also validates the URL using a FetchUrlGuard before fetching.
 */
@RequiredArgsConstructor 
public class TracedPageFetcher implements PageFetcher {
    private final PageFetcher delegate;
    private final FetchUrlGuard urlGuard;
    private final ResearchStore researchStore;
    private final ToolCallRecorder recorder;
    private final Clock clock;
    private final BudgetManager budgetManager;
    private final RunCancellationRegistry cancellationRegistry;

    @Override
    public PageFetchResult fetch(PageFetchRequest request) {
        cancellationRegistry.check(request.runId());
        try {
            urlGuard.validate(request.uri());
        } catch (FetchUrlGuard.UnsafeUrlException exception) {
            return recorder.record(
                    request.runId(),
                    "page-fetch",
                    request,
                    () -> PageFetchResult.failure(PageFetchResult.Status.UNSAFE_URL, exception.getMessage()));
        }

        String urlHash = hash(request.uri().normalize().toASCIIString());
        var cached = researchStore.findPage(request.runId(), urlHash);
        if (cached.isPresent()) {
            var page = cached.get();
            return recorder.record(request.runId(), "page-cache", request, () -> PageFetchResult.success(
                    new PageFetchResult.FetchedPage(
                            java.net.URI.create(page.url()),
                            page.title(),
                            page.publishedDate(),
                            page.retrievedAt(),
                            page.pageText())));
        }

        PageFetchResult result;
        try {
            result = recorder.record(request.runId(), "page-fetch", request, () -> {
                cancellationRegistry.check(request.runId());
                budgetManager.checkBeforeCall(request.runId(), "page-fetch", null, 0, 0);
                return delegate.fetch(request);
            });
        } catch (RunBudgetLimitException exception) {
            return PageFetchResult.failure(PageFetchResult.Status.BUDGET_LIMIT, exception.getMessage());
        }
        if (result.status() == PageFetchResult.Status.OK) {
            var fetched = result.page();
            researchStore.savePage(new ResearchStore.PageRecord(
                    UUID.randomUUID(),
                    request.runId(),
                    urlHash,
                    fetched.finalUri().toString(),
                    fetched.title() == null ? "" : fetched.title(),
                    fetched.text(),
                    fetched.publishedDate(),
                    fetched.retrievedAt() == null ? clock.instant() : fetched.retrievedAt()));
        }
        return result;
    }

    private String hash(String value) {
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
