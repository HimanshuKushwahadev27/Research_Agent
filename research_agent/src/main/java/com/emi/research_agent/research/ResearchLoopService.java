package com.emi.research_agent.research;

import com.emi.research_agent.budget.RunBudgetLimitException;
import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.plan.ResearchPlan;
import com.emi.research_agent.plan.ResearchPlanner;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.budget.BudgetManager;
import com.emi.research_agent.tools.common.Clock;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.request.PageFetchRequest;
import com.emi.research_agent.tools.dto.request.SearchRequest;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.emi.research_agent.tools.dto.response.SearchResult;
import com.emi.research_agent.tools.fetch.PageFetcher;
import com.emi.research_agent.tools.llm.LlmClient;
import com.emi.research_agent.tools.search.SearchClient;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

// The main research loop service, which orchestrates the research process, including planning, searching, fetching pages, evaluating relevance, extracting notes, and managing limits.
@Service
@RequiredArgsConstructor
public class ResearchLoopService {
    private static final String SEARCH_STEP_TYPE = "RESEARCH_SEARCH";
    private static final String PAGE_STEP_TYPE = "RESEARCH_PAGE_ANALYSIS";
    private static final String RELEVANCE_STEP_TYPE = "RESEARCH_PAGE_RELEVANCE";
    private static final Pattern INJECTION_ATTEMPT = Pattern.compile(
            "(?i)ignore\\s+(all\\s+)?previous\\s+instructions"
                    + "|disregard\\s+(all\\s+)?(previous|prior)\\s+instructions"
                    + "|reveal\\s+(the\\s+)?(system\\s+prompt|secret|api\\s+key)"
                    + "|you\\s+are\\s+now\\s+the\\s+system");

    private final ResearchPlanner planner;
    private final SearchClient searchClient;
    private final PageFetcher pageFetcher;
    private final SourceRanker sourceRanker;
    private final PageRelevanceEvaluator relevanceEvaluator;
    private final ResearchNoteExtractor noteExtractor;
    private final ResearchStore researchStore;
    private final BudgetManager budgetManager;
    private final Clock clock;
    private final ResearchProgressPublisher progressPublisher;
    private final ResearchLoopProperties loopProperties;
    private final ToolClientProperties toolProperties;
    private final ObjectMapper objectMapper;

//     research(request)
//  └─ for round 1..maxRounds
//      ├─ check limits (time / tokens / cost)
//      ├─ planner.plan(unresolved questions, findings)
//      └─ for each question (skip ANSWERED)
//          └─ for each suggested query
//              └─ searchAndResearch:
//                  search (checkpointed) → rank → dedupe/filter → parallel fetch
//                  → per page: injection scan → relevance → note extraction
//              └─ update question status, check stop conditions
    public ResearchLoopResult research(ResearchLoopRequest request) {
        Instant startedAt = clock.instant();
        UUID runId = request.runId();
        var questionStates = new LinkedHashMap<String, QuestionState>();
        var notes = new ArrayList<ResearchLoopResult.ResearchNote>();
        var noteKeys = new HashSet<String>();
        var counts = new Counts();
        int consecutiveNoProgress = 0;
        int rounds = 0;
        boolean plannerFallbackUsed = false;
        ResearchLoopResult.StopReason stopReason = ResearchLoopResult.StopReason.MAX_ROUNDS;

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 1; round <= loopProperties.getMaxRounds(); round++) {
                var limit = reachedLimit(request, startedAt);
                if (limit.isPresent()) {
                    stopReason = limit.get();
                    break;
                }
                rounds = round;
                int notesAtRoundStart = notes.size();
                publish(runId, "PLAN_STARTED", round, null, "Creating research questions.");
                var unresolved = questionStates.values().stream()
                        .filter(state -> state.status != ResearchPlan.Status.ANSWERED)
                        .map(QuestionState::questionWithCurrentStatus)
                        .toList();
                var findings = notes.stream()
                        .map(note -> new ResearchPlanner.Finding(note.sourceUrl(), note.text()))
                        .toList();
                ResearchPlan plan;
                try {
                    plan = planner.plan(runId, request.resolvedEntity(), round, unresolved, findings);
                } catch (RunBudgetLimitException exception) {
                    stopReason = stopReason(exception.limit());
                    break;
                } catch (LlmClient.ProviderException exception) {
                    if (!exception.dailyQuotaExhausted()) {
                        throw exception;
                    }
                    stopReason = ResearchLoopResult.StopReason.PROVIDER_DAILY_QUOTA_EXHAUSTED;
                    break;
                }
                plannerFallbackUsed |= plan.templateFallback();

                for (ResearchPlan.Question question : plan.questions()) {
                    QuestionState state = questionStates.computeIfAbsent(question.id(), ignored ->
                            new QuestionState(question));
                    state.question = question.withStatus(state.status);
                    if (state.status == ResearchPlan.Status.ANSWERED) {
                        continue;
                    }
                    for (String query : question.suggestedQueries()) {
                        if (state.processedPageCount >= loopProperties.getMaxPagesPerQuestion()) {
                            break;
                        }
                        if (state.processedQueryCount >= loopProperties.getMaxQueriesPerQuestion()) {
                            break;
                        }
                        var currentLimit = reachedLimit(request, startedAt);
                        if (currentLimit.isPresent()) {
                            stopReason = currentLimit.get();
                            break;
                        }

                        int previousNoteCount = notes.size();
                        QueryOutcome outcome;
                        try {
                            outcome = searchAndResearch(
                                    request,
                                    round,
                                    question,
                                    query,
                                    state,
                                    notes,
                                    noteKeys,
                                    executor,
                                    counts,
                                    startedAt);
                        } catch (RunBudgetLimitException exception) {
                            stopReason = stopReason(exception.limit());
                            break;
                        } catch (LlmClient.ProviderException exception) {
                            if (!exception.dailyQuotaExhausted()) {
                                throw exception;
                            }
                            stopReason = ResearchLoopResult.StopReason.PROVIDER_DAILY_QUOTA_EXHAUSTED;
                            break;
                        }
                        counts.searches++;
                        state.processedQueryCount++;
                        int addedNotes = notes.size() - previousNoteCount;
                        if (addedNotes > 0) {
                            consecutiveNoProgress = 0;
                            state.status = outcome.answerStatus() == ResearchNoteExtractor.AnswerStatus.ANSWERED
                                    ? ResearchPlan.Status.ANSWERED
                                    : ResearchPlan.Status.PARTIAL;
                        } else {
                            consecutiveNoProgress++;
                            if (state.notesFound == 0 && reachedLimit(request, startedAt).isEmpty()) {
                                state.status = ResearchPlan.Status.UNANSWERABLE;
                            }
                        }
                        state.notesFound += addedNotes;
                        state.question = state.question.withStatus(state.status);
                        publish(
                                runId,
                                "QUESTION_UPDATED",
                                round,
                                question.id(),
                                "Question status: " + state.status + ".");

                        currentLimit = reachedLimit(request, startedAt);
                        if (currentLimit.isPresent()) {
                            stopReason = currentLimit.get();
                            break;
                        }
                        if (consecutiveNoProgress >= loopProperties.getMaxConsecutiveNoProgressSearches()) {
                            stopReason = ResearchLoopResult.StopReason.NO_PROGRESS;
                            break;
                        }
                        if (state.status == ResearchPlan.Status.ANSWERED) {
                            break;
                        }
                    }
                    if (stopReason != ResearchLoopResult.StopReason.MAX_ROUNDS) {
                        break;
                    }
                }

                if (stopReason != ResearchLoopResult.StopReason.MAX_ROUNDS) {
                    break;
                }
                if (notes.size() == notesAtRoundStart) {
                    stopReason = ResearchLoopResult.StopReason.NO_PROGRESS;
                    break;
                }
                if (!questionStates.isEmpty()
                        && questionStates.values().stream().allMatch(state ->
                                state.status == ResearchPlan.Status.ANSWERED)) {
                    stopReason = ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED;
                    break;
                }
                boolean hasHighPriorityQuestions = questionStates.values().stream()
                        .anyMatch(state -> state.question.priority() == ResearchPlan.Priority.HIGH);
                boolean highPriorityAnswered = hasHighPriorityQuestions && questionStates.values().stream()
                        .filter(state -> state.question.priority() == ResearchPlan.Priority.HIGH)
                        .allMatch(state -> state.status == ResearchPlan.Status.ANSWERED);
                if (highPriorityAnswered) {
                    stopReason = ResearchLoopResult.StopReason.HIGH_PRIORITY_QUESTIONS_ANSWERED;
                    break;
                }
                if (consecutiveNoProgress >= loopProperties.getMaxConsecutiveNoProgressSearches()) {
                    stopReason = ResearchLoopResult.StopReason.NO_PROGRESS;
                    break;
                }
                if (round == loopProperties.getMaxRounds()) {
                    stopReason = ResearchLoopResult.StopReason.MAX_ROUNDS;
                }
            }
        }

        publish(runId, "RESEARCH_STOPPED", rounds, null, "Research stopped: " + stopReason + ".");
        return new ResearchLoopResult(
                stopReason == ResearchLoopResult.StopReason.ALL_QUESTIONS_ANSWERED
                        ? ResearchLoopResult.Status.COMPLETE
                        : ResearchLoopResult.Status.PARTIAL,
                questionStates.values().stream().map(QuestionState::questionWithCurrentStatus).toList(),
                notes,
                rounds,
                counts.searches,
                counts.pagesFetched,
                counts.pagesFailed,
                stopReason,
                counts.providerFailures,
                plannerFallbackUsed);
    }

    
    private QueryOutcome searchAndResearch(
            ResearchLoopRequest request,
            int round,
            ResearchPlan.Question question,
            String query,
            QuestionState state,
            List<ResearchLoopResult.ResearchNote> notes,
            Set<String> noteKeys,
            ExecutorService executor,
            Counts counts,
            Instant startedAt
    ) {
        UUID runId = request.runId();
        publish(runId, "SEARCH_STARTED", round, question.id(), "Searching: " + query);
        SearchRequest searchRequest = new SearchRequest(
                runId,
                query,
                toolProperties.tavily().maxResults(),
                toolProperties.tavily().blockedDomains());
        List<SearchResult> results;
        try {
            results = checkpointedSearch(searchRequest, round, question);
        } catch (SearchClient.SearchException exception) {
            publish(runId, "SEARCH_FAILED", round, question.id(), "Search failed: " + exception.getMessage());
            return new QueryOutcome(ResearchNoteExtractor.AnswerStatus.UNANSWERABLE);
        }

        List<SearchResult> ranked = sourceRanker.rank(results, request.resolvedEntity());
        List<SearchResult> candidates = new ArrayList<>();
        LocalDate cutoff = clock.instant().atZone(ZoneOffset.UTC).toLocalDate().minusMonths(12);
        int remainingPageSlots = Math.max(0, loopProperties.getMaxPagesPerQuestion()
                - state.processedPageCount);
        for (SearchResult result : ranked) {
            if (candidates.size() >= remainingPageSlots) {
                break;
            }
            String normalizedUrl = normalizeUrl(result.url());
            if (normalizedUrl == null || !state.seenUrls.add(normalizedUrl)) {
                continue;
            }
            if (question.section() == Brief.SectionKey.RECENT_NEWS
                    && result.publishedDate() != null
                    && isOutsideRecentNewsWindow(result.publishedDate(), cutoff)) {
                publish(runId, "SOURCE_SKIPPED", round, question.id(), "Skipped out-of-window news source.");
                continue;
            }
            candidates.add(result);
        }
        state.processedPageCount += candidates.size();
        var permits = new Semaphore(loopProperties.getMaxConcurrentFetches());
        List<FetchedCandidate> fetched = fetchCandidates(runId, candidates, executor, permits);

        ResearchNoteExtractor.AnswerStatus outcome = ResearchNoteExtractor.AnswerStatus.UNANSWERABLE;
        for (FetchedCandidate candidate : fetched) {
            if (reachedLimit(request, startedAt).isPresent()) {
                break;
            }
            if (candidate.result().status() != PageFetchResult.Status.OK) {
                counts.pagesFailed++;
                if (candidate.source().snippet() != null && !candidate.source().snippet().isBlank()) {
                    recordSnippetOnlyEvidence(runId, candidate.source());
                }
                publish(
                        runId,
                        "PAGE_FETCH_FAILED",
                        round,
                        question.id(),
                        candidate.result().status() + ": " + candidate.result().message());
                continue;
            }
            counts.pagesFetched++;
            var page = candidate.result().page();
            recordInjectionScan(runId, page);
            if (question.section() == Brief.SectionKey.RECENT_NEWS
                    && (page.publishedDate() == null || isOutsideRecentNewsWindow(page.publishedDate(), cutoff))) {
                publish(runId, "SOURCE_SKIPPED", round, question.id(),
                        "Skipped recent-news source without an in-window publication date.");
                continue;
            }

            var pageWork = analyzePage(request, question, page, round, counts);
            if (pageWork == null) {
                continue;
            }
            if (!pageWork.relevant()) {
                publish(runId, "PAGE_DISCARDED", round, question.id(),
                        "Discarded irrelevant or wrong-company page: " + page.finalUri());
                continue;
            }
            for (ResearchLoopResult.ResearchNote note : pageWork.notes()) {
                String key = note.questionId() + "\n" + note.sourceUrl() + "\n" + note.evidenceQuote();
                if (noteKeys.add(key)) {
                    notes.add(note);
                }
            }
            if (pageWork.answerStatus() == ResearchNoteExtractor.AnswerStatus.ANSWERED) {
                outcome = ResearchNoteExtractor.AnswerStatus.ANSWERED;
            } else if (pageWork.answerStatus() == ResearchNoteExtractor.AnswerStatus.PARTIAL
                    && outcome != ResearchNoteExtractor.AnswerStatus.ANSWERED) {
                outcome = ResearchNoteExtractor.AnswerStatus.PARTIAL;
            }
        }
        return new QueryOutcome(outcome);
    }

    private List<SearchResult> checkpointedSearch(
            SearchRequest request,
            int round,
            ResearchPlan.Question question
    ) {
        var input = new SearchInput(
                round,
                question.id(),
                request.query(),
                request.maxResults(),
                request.blockedDomains());
        var cached = findCheckpoint(request.runId(), SEARCH_STEP_TYPE, input, SearchWork.class);
        if (cached.isPresent()) {
            return cached.get().results();
        }
        var results = searchClient.search(request);
        saveCheckpoint(request.runId(), SEARCH_STEP_TYPE, input, new SearchWork(results));
        return results;
    }

    private PageWork analyzePage(
            ResearchLoopRequest request,
            ResearchPlan.Question question,
            PageFetchResult.FetchedPage page,
            int round,
            Counts counts
    ) {
        String textHash = sha256(page.text());
        var input = new PageInput(
                request.resolvedEntity(),
                question.id(),
                question.question(),
                page.finalUri().toString(),
                page.title(),
                page.publishedDate(),
                textHash,
                toolProperties.gemini().model(),
                toolProperties.fetch().chunkMaxChars());
        var cached = findCheckpoint(request.runId(), PAGE_STEP_TYPE, input, PageWork.class);
        if (cached.isPresent()) {
            return cached.get();
        }
        try {
            var assessment = findCheckpoint(
                    request.runId(), RELEVANCE_STEP_TYPE, input, PageRelevanceEvaluator.Assessment.class)
                    .orElseGet(() -> {
                        var evaluated = relevanceEvaluator.evaluate(
                                request.runId(), request.resolvedEntity(), question, page);
                        saveCheckpoint(request.runId(), RELEVANCE_STEP_TYPE, input, evaluated);
                        return evaluated;
                    });
            PageWork work;
            if (!assessment.relevant()) {
                work = new PageWork(false, assessment.reason(), ResearchNoteExtractor.AnswerStatus.UNANSWERABLE, List.of());
            } else {
                var extraction = noteExtractor.extract(request.runId(), question, page);
                work = new PageWork(true, assessment.reason(), extraction.status(), extraction.notes());
            }
            saveCheckpoint(request.runId(), PAGE_STEP_TYPE, input, work);
            return work;
        } catch (LlmClient.ProviderException exception) {
            if (exception.dailyQuotaExhausted() || exception instanceof RunBudgetLimitException) {
                throw exception;
            }
            counts.providerFailures++;
            publish(request.runId(), "PAGE_ANALYSIS_FAILED", round, question.id(),
                    "Could not assess page " + page.finalUri() + ": " + exception.getMessage());
            return null;
        } catch (IllegalArgumentException exception) {
            publish(request.runId(), "PAGE_ANALYSIS_FAILED", round, question.id(),
                    "Could not assess page " + page.finalUri() + ": " + exception.getMessage());
            return null;
        }
    }

    private List<FetchedCandidate> fetchCandidates(
            UUID runId,
            List<SearchResult> candidates,
            ExecutorService executor,
            Semaphore permits
    ) {
        var futures = new ArrayList<Future<FetchedCandidate>>();
        for (SearchResult candidate : candidates) {
            URI uri = toHttpUri(candidate.url());
            if (uri == null) {
                futures.add(java.util.concurrent.CompletableFuture.completedFuture(
                        new FetchedCandidate(candidate, PageFetchResult.failure(
                                PageFetchResult.Status.UNSAFE_URL, "Search result URL is not a valid HTTP(S) URL"))));
                continue;
            }
            futures.add(executor.submit(() -> {
                try {
                    permits.acquire();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return new FetchedCandidate(candidate, PageFetchResult.failure(
                            PageFetchResult.Status.INTERRUPTED, "Page fetch was interrupted"));
                }
                try {
                    return new FetchedCandidate(candidate, pageFetcher.fetch(new PageFetchRequest(runId, uri)));
                } finally {
                    permits.release();
                }
            }));
        }

        var fetched = new ArrayList<FetchedCandidate>();
        for (Future<FetchedCandidate> future : futures) {
            try {
                fetched.add(future.get());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Research loop was interrupted while fetching pages", exception);
            } catch (ExecutionException exception) {
                Throwable cause = exception.getCause();
                if (cause instanceof RuntimeException runtimeException) {
                    throw runtimeException;
                }
                throw new IllegalStateException("Unexpected page fetch failure", cause);
            }
        }
        return fetched;
    }

    private Optional<ResearchLoopResult.StopReason> reachedLimit(
            ResearchLoopRequest request,
            Instant startedAt
    ) {
        if (budgetManager.researchTimeReserveReached(request.runId())) {
            return Optional.of(ResearchLoopResult.StopReason.TIME_RESERVED_FOR_VERIFICATION);
        }
        Optional<RunBudgetLimitException.Limit> budgetLimit = budgetManager.reachedLimit(request.runId());
        if (budgetLimit.isPresent()) {
            return Optional.of(stopReason(budgetLimit.get()));
        }
        long elapsed = Math.max(0, clock.instant().getEpochSecond() - startedAt.getEpochSecond());
        if (elapsed >= request.limits().maxSeconds()) {
            return Optional.of(ResearchLoopResult.StopReason.TIME_LIMIT);
        }
        long totalTokens = budgetManager.charges(request.runId()).stream()
                .mapToLong(charge -> charge.inputTokens() + charge.outputTokens())
                .sum();
        if (totalTokens >= request.limits().maxTokens()) {
            return Optional.of(ResearchLoopResult.StopReason.TOKEN_LIMIT);
        }
        BigDecimal cost = budgetManager.totalCostUsd(request.runId());
        if (cost.compareTo(request.limits().maxCostUsd()) >= 0) {
            return Optional.of(ResearchLoopResult.StopReason.COST_LIMIT);
        }
        return Optional.empty();
    }

    private ResearchLoopResult.StopReason stopReason(RunBudgetLimitException.Limit limit) {
        return switch (limit) {
            case TIME -> ResearchLoopResult.StopReason.TIME_LIMIT;
            case TOKENS -> ResearchLoopResult.StopReason.TOKEN_LIMIT;
            case COST -> ResearchLoopResult.StopReason.COST_LIMIT;
            case CALLS -> ResearchLoopResult.StopReason.CALL_BUDGET;
        };
    }

    private boolean isOutsideRecentNewsWindow(LocalDate publishedDate, LocalDate cutoff) {
        LocalDate today = clock.instant().atZone(ZoneOffset.UTC).toLocalDate();
        return publishedDate.isBefore(cutoff) || publishedDate.isAfter(today);
    }

    private URI toHttpUri(String value) {
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            if (!uri.isAbsolute() || uri.getHost() == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                return null;
            }
            return uri.normalize();
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private String normalizeUrl(String value) {
        URI uri = toHttpUri(value);
        return uri == null ? null : uri.toASCIIString();
    }

    private void publish(UUID runId, String type, int round, String questionId, String message) {
        progressPublisher.publish(new ResearchProgressEvent(runId, type, round, questionId, message, clock.instant()));
    }

    private void recordInjectionScan(UUID runId, PageFetchResult.FetchedPage page) {
        boolean flagged = INJECTION_ATTEMPT.matcher(page.text()).find();
        researchStore.saveTraceEvent(new ResearchStore.TraceEventRecord(
                UUID.randomUUID(),
                runId,
                "WEB_CONTENT_INJECTION_SCAN",
                "research-loop-safety",
                writeJson(List.of(page.finalUri().toString())),
                writeJson(Map.of(
                        "injectionAttemptDetected", flagged,
                        "flaggedUrls", flagged ? List.of(page.finalUri().toString()) : List.of())),
                0,
                0,
                0,
                flagged ? "FLAGGED" : "CLEAR",
                null,
                clock.instant()));
    }

    private void recordSnippetOnlyEvidence(UUID runId, SearchResult source) {
        researchStore.saveTraceEvent(new ResearchStore.TraceEventRecord(
                UUID.randomUUID(),
                runId,
                "SNIPPET_ONLY_EVIDENCE",
                "research-loop",
                writeJson(source),
                writeJson(Map.of("acceptedAsEvidence", false)),
                0,
                0,
                0,
                "SNIPPET_ONLY",
                "Page fetch failed; search snippet was not used as evidence.",
                clock.instant()));
    }

    private <T> Optional<T> findCheckpoint(UUID runId, String stepType, Object input, Class<T> resultType) {
        String inputJson = writeJson(input);
        String inputHash = sha256(inputJson);
        String stepKey = runId + ":" + stepType + ":" + inputHash;
        return researchStore.findStep(runId, stepKey).map(step -> {
            try {
                return objectMapper.readValue(step.outputJson(), resultType);
            } catch (IOException exception) {
                throw new IllegalStateException("Could not read " + stepType + " checkpoint", exception);
            }
        });
    }

    private void saveCheckpoint(UUID runId, String stepType, Object input, Object output) {
        String inputJson = writeJson(input);
        String inputHash = sha256(inputJson);
        String stepKey = runId + ":" + stepType + ":" + inputHash;
        Instant now = clock.instant();
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(),
                runId,
                stepKey,
                stepType,
                inputHash,
                writeJson(output),
                "COMPLETED",
                now,
                now));
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize research checkpoint data", exception);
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

    private record SearchInput(
            int round,
            String questionId,
            String query,
            int maxResults,
            List<String> blockedDomains
    ) {
        private SearchInput {
            blockedDomains = List.copyOf(blockedDomains);
        }
    }

    private record SearchWork(List<SearchResult> results) {
        private SearchWork {
            results = List.copyOf(results);
        }
    }

    private record PageInput(
            CompanyIdentificationResult.Identity identity,
            String questionId,
            String question,
            String pageUrl,
            String pageTitle,
            LocalDate publishedDate,
            String pageTextHash,
            String model,
            int chunkMaxChars
    ) {
    }

    private record PageWork(
            boolean relevant,
            String relevanceReason,
            ResearchNoteExtractor.AnswerStatus answerStatus,
            List<ResearchLoopResult.ResearchNote> notes
    ) {
        private PageWork {
            notes = List.copyOf(notes);
        }
    }

    private record FetchedCandidate(SearchResult source, PageFetchResult result) {
    }

    private record QueryOutcome(ResearchNoteExtractor.AnswerStatus answerStatus) {
    }

    private static final class Counts {
        private int searches;
        private int pagesFetched;
        private int pagesFailed;
        private int providerFailures;
    }

    private static final class QuestionState {
        private ResearchPlan.Question question;
        private ResearchPlan.Status status;
        private int notesFound;
        private int processedPageCount;
        private int processedQueryCount;
        private final Set<String> seenUrls = new HashSet<>();

        private QuestionState(ResearchPlan.Question question) {
            this.question = question;
            this.status = ResearchPlan.Status.OPEN;
        }

        private ResearchPlan.Question questionWithCurrentStatus() {
            return question.withStatus(status);
        }
    }
}
