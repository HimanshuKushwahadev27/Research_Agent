package com.emi.research_agent.store;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.orchestrator.RunState;
import com.emi.research_agent.store.repository.ClaimEntityRepository;
import com.emi.research_agent.store.repository.PageEntityRepository;
import com.emi.research_agent.store.repository.StepEntityRepository;
import com.emi.research_agent.store.repository.TraceEventEntityRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@Import(JpaResearchStore.class)
class JpaResearchStoreTest {
    private final ResearchStore researchStore;
    private final StepEntityRepository stepRepository;
    private final PageEntityRepository pageRepository;
    private final ClaimEntityRepository claimRepository;
    private final TraceEventEntityRepository traceEventRepository;

    @Autowired
    JpaResearchStoreTest(
            ResearchStore researchStore,
            StepEntityRepository stepRepository,
            PageEntityRepository pageRepository,
            ClaimEntityRepository claimRepository,
            TraceEventEntityRepository traceEventRepository
    ) {
        this.researchStore = researchStore;
        this.stepRepository = stepRepository;
        this.pageRepository = pageRepository;
        this.claimRepository = claimRepository;
        this.traceEventRepository = traceEventRepository;
    }

    @Test
    void createsUpdatesAndReloadsRun() {
        var runId = UUID.randomUUID();
        var createdAt = Instant.parse("2026-12-06T09:00:00Z");
        var initial = new ResearchStore.RunRecord(
                runId,
                "{\"name\":\"Example\"}",
                "{\"companyInput\":{\"name\":\"Example\"},\"limits\":{\"maxTokens\":100}}",
                Brief.Status.PARTIAL,
                RunState.CREATED,
                createdAt,
                createdAt);

        researchStore.createRun(initial);

        assertThat(researchStore.updateRunState(
                runId,
                RunState.RESEARCHING,
                createdAt.plusSeconds(5))).isTrue();
        assertThat(researchStore.findRun(runId))
                .contains(new ResearchStore.RunRecord(
                        runId,
                        "{\"name\":\"Example\"}",
                        "{\"companyInput\":{\"name\":\"Example\"},\"limits\":{\"maxTokens\":100}}",
                        Brief.Status.PARTIAL,
                        RunState.RESEARCHING,
                        createdAt,
                        createdAt.plusSeconds(5)));
        assertThat(researchStore.findRunsByStates(List.of(RunState.RESEARCHING)))
                .contains(new ResearchStore.RunRecord(
                        runId,
                        "{\"name\":\"Example\"}",
                        "{\"companyInput\":{\"name\":\"Example\"},\"limits\":{\"maxTokens\":100}}",
                        Brief.Status.PARTIAL,
                        RunState.RESEARCHING,
                        createdAt,
                        createdAt.plusSeconds(5)));
        assertThat(researchStore.updateRunOutcome(
                runId, Brief.Status.COMPLETE, RunState.COMPLETED, createdAt.plusSeconds(8))).isTrue();
        assertThat(researchStore.findRun(runId).orElseThrow().status()).isEqualTo(Brief.Status.COMPLETE);
        assertThat(researchStore.updateRunState(
                UUID.randomUUID(),
                RunState.COMPLETED,
                createdAt.plusSeconds(10))).isFalse();
    }

    @Test
    void savesCheckpointsPagesClaimsAndTraceEvents() {
        var runId = UUID.randomUUID();
        var now = Instant.parse("2026-12-06T09:00:00Z");
        researchStore.createRun(new ResearchStore.RunRecord(
                runId,
                "{\"name\":\"Example\"}",
                Brief.Status.PARTIAL,
                RunState.CREATED,
                now,
                now));

        var step = new ResearchStore.StepRecord(
                UUID.randomUUID(), runId, "identify-abc", "IDENTIFY", "abc", "{}", "COMPLETED", now, now);
        researchStore.saveStep(step);
        var pageId = UUID.randomUUID();
        researchStore.savePage(new ResearchStore.PageRecord(
                pageId, runId, "url-hash", "https://example.com", "Example", "Page text",
                LocalDate.parse("2026-12-01"), now));
        researchStore.saveClaim(new ResearchStore.ClaimRecord(
                UUID.randomUUID(), runId, "overview", "{\"id\":\"claim-1\"}", now));
        var traceEvent = new ResearchStore.TraceEventRecord(
                UUID.randomUUID(), runId, "LLM_CALL", "gemini", "{}", "{}", 10, 5, 120, "SUCCESS", null, now);
        researchStore.saveTraceEvent(traceEvent);

        assertThat(stepRepository.count()).isEqualTo(1);
        assertThat(researchStore.findStep(runId, "identify-abc")).contains(step);
        assertThat(pageRepository.count()).isEqualTo(1);
        assertThat(researchStore.findPage(runId, "url-hash"))
                .contains(new ResearchStore.PageRecord(
                        pageId, runId, "url-hash",
                        "https://example.com", "Example", "Page text", LocalDate.parse("2026-12-01"), now));
        assertThat(claimRepository.count()).isEqualTo(1);
        assertThat(traceEventRepository.count()).isEqualTo(1);
        assertThat(researchStore.findTraceEvents(runId)).containsExactly(traceEvent);
    }

    @Test
    void findsAllStoredPageVersionsByTheirFinalRedirectUrl() {
        var runId = UUID.randomUUID();
        var now = Instant.parse("2026-12-06T09:00:00Z");
        researchStore.createRun(new ResearchStore.RunRecord(
                runId,
                "{\"name\":\"Example\"}",
                Brief.Status.PARTIAL,
                RunState.CREATED,
                now,
                now));
        String finalUrl = "https://example.com/company";
        var firstPage = new ResearchStore.PageRecord(
                UUID.randomUUID(),
                runId,
                "first-request-hash",
                finalUrl,
                "Company",
                "First version",
                null,
                now);
        var secondPage = new ResearchStore.PageRecord(
                UUID.randomUUID(),
                runId,
                "second-request-hash",
                finalUrl,
                "Company",
                "Second version",
                null,
                now.plusSeconds(5));
        researchStore.savePage(firstPage);
        researchStore.savePage(secondPage);

        assertThat(researchStore.findPagesByRunAndUrl(runId, finalUrl))
                .containsExactly(secondPage, firstPage);
        assertThat(researchStore.findPagesByRunAndUrl(UUID.randomUUID(), finalUrl)).isEmpty();
    }

    @Test
    void listsRunsNewestFirstAndPersistsOutcomeError() {
        var firstId = UUID.randomUUID();
        var secondId = UUID.randomUUID();
        var now = Instant.parse("2026-12-10T09:00:00Z");
        researchStore.createRun(new ResearchStore.RunRecord(
                firstId, "{}", "{}", Brief.Status.PARTIAL, RunState.CREATED, now, now));
        researchStore.createRun(new ResearchStore.RunRecord(
                secondId, "{}", "{}", Brief.Status.PARTIAL, RunState.CREATED, now.plusSeconds(5), now.plusSeconds(5)));

        assertThat(researchStore.findRecentRuns(1)).extracting(ResearchStore.RunRecord::id)
                .containsExactly(secondId);
        assertThat(researchStore.updateRunOutcome(
                secondId,
                Brief.Status.PARTIAL,
                RunState.FAILED,
                now.plusSeconds(10),
                "Run failed due to an internal error.")).isTrue();
        assertThat(researchStore.findRun(secondId).orElseThrow().error())
                .isEqualTo("Run failed due to an internal error.");
    }

    @Test
    void findsTheMostRecentlyUpdatedCheckpointByType() {
        var runId = UUID.randomUUID();
        var now = Instant.parse("2026-12-10T09:00:00Z");
        researchStore.createRun(new ResearchStore.RunRecord(
                runId, "{}", Brief.Status.PARTIAL, RunState.CREATED, now, now));
        researchStore.saveStep(new ResearchStore.StepRecord(
                UUID.randomUUID(), runId, "identity-old", "RUN_IDENTIFICATION", "old",
                "{\"status\":\"old\"}", "COMPLETED", now, now));
        var newest = new ResearchStore.StepRecord(
                UUID.randomUUID(), runId, "identity-new", "RUN_IDENTIFICATION", "new",
                "{\"status\":\"new\"}", "COMPLETED", now.plusSeconds(1), now.plusSeconds(1));
        researchStore.saveStep(newest);

        assertThat(researchStore.findLatestStepByType(runId, "RUN_IDENTIFICATION"))
                .contains(newest);
    }
}
