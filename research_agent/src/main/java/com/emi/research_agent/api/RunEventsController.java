package com.emi.research_agent.api;

import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.research.ResearchProgressEvent;
import com.emi.research_agent.research.SpringResearchProgressPublisher;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Streams persisted and live progress events for a run. */
@RestController
@RequestMapping("/api/runs")
@RequiredArgsConstructor
public class RunEventsController {
    private static final long STREAM_TIMEOUT_MILLIS = 30 * 60 * 1000L;

    private final ResearchRunService researchRunService;
    private final SpringResearchProgressPublisher progressPublisher;

    @GetMapping(value = "/{runId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Stream run progress events")
    public SseEmitter events(@PathVariable UUID runId) {
        var status = researchRunService.status(runId);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MILLIS);
        AtomicBoolean closed = new AtomicBoolean();
        AtomicBoolean replaying = new AtomicBoolean(true);
        AtomicReference<Runnable> subscriptionRef = new AtomicReference<>();
        Runnable close = () -> {
            closed.set(true);
            closeSubscription(subscriptionRef.get());
        };
        emitter.onCompletion(close);
        emitter.onTimeout(() -> {
            close.run();
            emitter.complete();
        });
        emitter.onError(ignored -> close.run());

        Runnable subscription = progressPublisher.replayAndSubscribe(
                runId,
                isTerminal(status.run().state()),
                event -> send(
                        emitter, event, closed, replaying, isTerminal(status.run().state())));
        subscriptionRef.set(subscription);
        if (closed.get()) {
            closeSubscription(subscription);
        } else {
            replaying.set(false);
            RunState latestState = researchRunService.status(runId).run().state();
            if (isTerminal(latestState)) {
                sendDone(emitter, runId, latestState, closed);
            }
        }
        return emitter;
    }

    private void send(
            SseEmitter emitter,
            ResearchProgressEvent event,
            AtomicBoolean closed,
            AtomicBoolean replaying,
            boolean terminalAtConnect
    ) {
        if (closed.get()) {
            return;
        }
        boolean previousAttemptDone = replaying.get()
                && !terminalAtConnect
                && event.eventType().equals("RUN_DONE");
        boolean done = event.eventType().equals("RUN_DONE") && !previousAttemptDone;
        ProgressPayload payload = new ProgressPayload(
                event.occurredAt(),
                event.runId(),
                done ? "done" : previousAttemptDone ? "previous_attempt_done" : event.eventType(),
                event.message());
        try {
            emitter.send(SseEmitter.event()
                    .name(done ? "done" : "progress")
                    .data(payload));
            if (done) {
                closed.set(true);
                emitter.complete();
            }
        } catch (IOException | IllegalStateException exception) {
            closed.set(true);
            emitter.complete();
        }
    }

    private void sendDone(SseEmitter emitter, UUID runId, RunState state, AtomicBoolean closed) {
        if (closed.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event()
                    .name("done")
                    .data(new ProgressPayload(
                            Instant.now(),
                            runId,
                            "done",
                            "Run finished with status " + state.name() + ".")));
            closed.set(true);
            emitter.complete();
        } catch (IOException | IllegalStateException exception) {
            closed.set(true);
            emitter.complete();
        }
    }

    private boolean isTerminal(RunState state) {
        return switch (state) {
            case AWAITING_USER, COMPLETED, PARTIAL, NOT_FOUND, FAILED, CANCELLED -> true;
            default -> false;
        };
    }

    private void closeSubscription(Runnable subscription) {
        if (subscription == null) {
            return;
        }
        subscription.run();
    }

    public record ProgressPayload(Instant timestamp, UUID runId, String stage, String message) {
    }
}
