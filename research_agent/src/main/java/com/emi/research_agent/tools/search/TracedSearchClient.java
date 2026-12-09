package com.emi.research_agent.tools.search;

import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.orchestrator.RunCancellationRegistry;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.ToolCallRecorder;
import com.emi.research_agent.tools.common.Clock;

import lombok.RequiredArgsConstructor;

import com.emi.research_agent.tools.dto.request.SearchRequest;
import com.emi.research_agent.tools.dto.response.SearchResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RequiredArgsConstructor 
// A wrapper around a SearchClient that records the request and response for tracing.
public class TracedSearchClient implements SearchClient {
    private final SearchClient delegate;
    private final ToolCallRecorder recorder;
    private final BudgetManager budgetManager;
    private final RunCancellationRegistry cancellationRegistry;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Override
    public List<SearchResult> search(SearchRequest request) {
        cancellationRegistry.check(request.runId());
        String inputJson = writeJson(request);
        String inputHash = sha256(inputJson);
        String stepKey = request.runId() + ":SEARCH_CALL:" + inputHash;
        var saved = researchStore.findStep(request.runId(), stepKey);
        if (saved.isPresent()) {
            return readResults(saved.get().outputJson());
        }
        var tracedResults = findTracedResults(request.runId(), inputJson);
        if (tracedResults != null) {
            saveCheckpoint(request.runId(), stepKey, inputHash, tracedResults);
            return tracedResults;
        }
        List<SearchResult> results = recorder.record(request.runId(), "tavily-search", request, () -> {
            cancellationRegistry.check(request.runId());
            budgetManager.checkBeforeCall(request.runId(), "tavily-search", null, 0, 0);
            return delegate.search(request);
        });
        saveCheckpoint(request.runId(), stepKey, inputHash, results);
        return results;
    }

    private List<SearchResult> findTracedResults(UUID runId, String inputJson) {
        return researchStore.findTraceEvents(runId).stream()
                .filter(event -> event.tool().equals("tavily-search")
                        && event.status().equals("SUCCESS")
                        && event.inputJson().equals(inputJson))
                .findFirst()
                .map(event -> readResults(event.outputJson()))
                .orElse(null);
    }

    private void saveCheckpoint(UUID runId, String stepKey, String inputHash, List<SearchResult> results) {
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(),
                runId,
                stepKey,
                "SEARCH_CALL",
                inputHash,
                writeJson(results),
                "COMPLETED",
                now,
                now));
    }

    private List<SearchResult> readResults(String json) {
        try {
            return objectMapper.readValue(json, new TypeReference<>() {
            });
        } catch (IOException exception) {
            throw new IllegalStateException("Could not read the saved search response checkpoint", exception);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize search checkpoint data", exception);
        }
    }

    private String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
