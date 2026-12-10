package com.emi.research_agent.research;

import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.trace.SecretRedactor;
import com.emi.research_agent.tools.common.Clock;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

@Component
@RequiredArgsConstructor
public class SpringResearchProgressPublisher implements ResearchProgressPublisher {
    private final ApplicationEventPublisher eventPublisher;
    private final ResearchStore researchStore;
    private final ObjectMapper objectMapper;
    private final SecretRedactor redactor;
    private final Clock clock;
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<Consumer<ResearchProgressEvent>>> subscribers =
            new ConcurrentHashMap<>();

    @Override
    public void publish(ResearchProgressEvent event) {
        ResearchProgressEvent safeEvent = new ResearchProgressEvent(
                event.runId(),
                event.eventType(),
                event.round(),
                redactor.redact(event.questionId()),
                redactor.redact(event.message()),
                event.occurredAt());
        CopyOnWriteArrayList<Consumer<ResearchProgressEvent>> runSubscribers =
                subscribers.computeIfAbsent(event.runId(), ignored -> new CopyOnWriteArrayList<>());
        synchronized (runSubscribers) {
            researchStore.saveTraceEvent(new ResearchStore.TraceEventRecord(
                    UUID.randomUUID(),
                    safeEvent.runId(),
                    "PROGRESS",
                    "research-progress",
                    "{}",
                    writeJson(safeEvent),
                    0,
                    0,
                    0,
                    "SUCCESS",
                    null,
                    clock.instant()));
            eventPublisher.publishEvent(safeEvent);
            for (Consumer<ResearchProgressEvent> subscriber : runSubscribers) {
                subscriber.accept(safeEvent);
            }
        }
    }

    public Runnable replayAndSubscribe(
            UUID runId,
            boolean includeSavedCompletion,
            Consumer<ResearchProgressEvent> subscriber
    ) {
        CopyOnWriteArrayList<Consumer<ResearchProgressEvent>> runSubscribers =
                subscribers.computeIfAbsent(runId, ignored -> new CopyOnWriteArrayList<>());
        synchronized (runSubscribers) {
            for (ResearchStore.TraceEventRecord traceEvent : researchStore.findTraceEvents(runId)) {
                if (traceEvent.eventType().equals("PROGRESS")) {
                    ResearchProgressEvent event = readEvent(traceEvent.outputJson());
                    if (includeSavedCompletion || !event.eventType().equals("RUN_DONE")) {
                        subscriber.accept(event);
                    }
                }
            }
            runSubscribers.add(subscriber);
        }
        return () -> {
            synchronized (runSubscribers) {
                runSubscribers.remove(subscriber);
            }
        };
    }

    private String writeJson(ResearchProgressEvent event) {
        try {
            return redactor.redact(objectMapper.writeValueAsString(event));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize progress event", exception);
        }
    }

    private ResearchProgressEvent readEvent(String value) {
        try {
            return objectMapper.readValue(value, ResearchProgressEvent.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not restore a saved progress event", exception);
        }
    }
}
