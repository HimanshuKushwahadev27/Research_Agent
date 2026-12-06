package com.emi.research_agent.tools.search;

import com.emi.research_agent.trace.ToolCallRecorder;
import com.emi.research_agent.tools.dto.request.SearchRequest;
import com.emi.research_agent.tools.dto.response.SearchResult;

import java.util.List;

// A wrapper around a SearchClient that records the request and response for tracing.
public class TracedSearchClient implements SearchClient {
    private final SearchClient delegate;
    private final ToolCallRecorder recorder;

    public TracedSearchClient(SearchClient delegate, ToolCallRecorder recorder) {
        this.delegate = delegate;
        this.recorder = recorder;
    }

    @Override
    public List<SearchResult> search(SearchRequest request) {
        return recorder.record(request.runId(), "tavily-search", request, () -> delegate.search(request));
    }
}
