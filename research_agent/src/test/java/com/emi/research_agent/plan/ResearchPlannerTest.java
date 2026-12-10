package com.emi.research_agent.plan;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.research.ResearchLoopProperties;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.tools.config.ToolClientProperties;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.llm.LlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ResearchPlannerTest {
    private static final String PLAN_JSON = """
            {"questions":[
              {"question_id":"overview","section":"overview","question":"What does Acme do?","priority":"HIGH","suggested_queries":["Acme official about"]},
              {"question_id":"products","section":"products_services","question":"What does Acme sell?","priority":"HIGH","suggested_queries":["Acme products"]},
              {"question_id":"business","section":"business_model_customers","question":"Who pays Acme?","priority":"MEDIUM","suggested_queries":["Acme customers"]},
              {"question_id":"leaders","section":"founders_leadership","question":"Who leads Acme?","priority":"MEDIUM","suggested_queries":["Acme leadership"]},
              {"question_id":"funding","section":"funding_financials","question":"How is Acme funded?","priority":"MEDIUM","suggested_queries":["Acme funding"]},
              {"question_id":"news","section":"recent_news","question":"What happened recently?","priority":"MEDIUM","suggested_queries":["Acme news"]},
              {"question_id":"competitors","section":"competitors","question":"Who competes with Acme?","priority":"LOW","suggested_queries":["Acme competitors"]},
              {"question_id":"risks","section":"risks_red_flags","question":"What risks are reported?","priority":"LOW","suggested_queries":["Acme risk"]}]}
            """;

    @Test
    void createsAndReusesASectionCompletePlanCheckpoint() {
        UUID runId = UUID.randomUUID();
        var client = mock(LlmClient.class);
        var store = mock(ResearchStore.class);
        var saved = org.mockito.ArgumentCaptor.forClass(ResearchStore.StepRecord.class);
        when(store.findStep(eq(runId), anyString())).thenReturn(Optional.empty());
        when(client.generateJson(any())).thenReturn(new LlmResponse(PLAN_JSON, "gemini-test", 25, 30));
        var planner = planner(client, store);
        var identity = identity();

        var first = planner.plan(runId, identity, 1, List.of(), List.of());
        verify(store).saveStep(saved.capture());
        when(store.findStep(eq(runId), anyString())).thenReturn(Optional.of(saved.getValue()));

        var resumed = planner.plan(runId, identity, 1, List.of(), List.of());

        assertThat(first.questions()).hasSize(Brief.SectionKey.values().length);
        assertThat(first.questions()).extracting(ResearchPlan.Question::status)
                .containsOnly(ResearchPlan.Status.OPEN);
        assertThat(resumed).isEqualTo(first);
        verify(client, times(1)).generateJson(any());
    }

    @Test
    void rejectsAnInitialPlanThatOmitsRequiredSections() {
        var client = mock(LlmClient.class);
        when(client.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {"questions":[{"question_id":"overview","section":"overview",
                        "question":"What does Acme do?","priority":"HIGH",
                        "suggested_queries":["Acme about"]}]}
                        """,
                "gemini-test",
                10,
                10));

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                        planner(client, mock(ResearchStore.class))
                                .plan(UUID.randomUUID(), identity(), 1, List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cover all brief sections");
    }

    @Test
    void wrapsExistingWebFindingsWithTheirSourceUrlAndSharedSystemRule() {
        UUID runId = UUID.randomUUID();
        var client = mock(LlmClient.class);
        when(client.generateJson(any())).thenReturn(new LlmResponse(PLAN_JSON, "gemini-test", 25, 30));
        var finding = new ResearchPlanner.Finding("https://acme.example/about", "Acme makes sensors.");

        planner(client, mock(ResearchStore.class))
                .plan(runId, identity(), 2, List.of(), List.of(finding));

        var request = org.mockito.ArgumentCaptor.forClass(
                com.emi.research_agent.tools.dto.request.LlmRequest.class);
        verify(client).generateJson(request.capture());
        assertThat(request.getValue().systemPrompt()).contains(WebContentPrompt.SYSTEM_RULE);
        assertThat(request.getValue().userPrompt())
                .contains("<document url=\"https://acme.example/about\">")
                .contains("Acme makes sensors.")
                .contains("</document>");
    }

    private ResearchPlanner planner(LlmClient client, ResearchStore store) {
        var gemini = new ToolClientProperties.ProviderConfig(
                "test-key", "http://localhost", "gemini-test", Duration.ofSeconds(1), 1024);
        var tools = new ToolClientProperties(
                gemini,
                null,
                new ToolClientProperties.TavilyConfig(
                        "test-key", "http://localhost", Duration.ofSeconds(1), 5, List.of()),
                null,
                null,
                new ToolClientProperties.PricingConfig(Map.of()));
        return new ResearchPlanner(
                client,
                store,
                new ObjectMapper().findAndRegisterModules(),
                () -> Instant.parse("2026-06-15T00:00:00Z"),
                tools,
                new ResearchLoopProperties());
    }

    private CompanyIdentificationResult.Identity identity() {
        String quote = "Acme is a Canadian company.";
        return new CompanyIdentificationResult.Identity(
                "Acme", "acme.example", "Canada", "Verified official company site",
                List.of(new CompanyIdentificationResult.Evidence(
                        "https://acme.example/about", quote, 0, quote.length())));
    }
}
