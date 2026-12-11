package com.emi.research_agent.identify;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.store.ResearchStore;
import com.emi.research_agent.safety.WebContentPrompt;
import com.emi.research_agent.tools.chunking.PageChunker;
import com.emi.research_agent.tools.dto.request.LlmRequest;
import com.emi.research_agent.tools.dto.response.LlmResponse;
import com.emi.research_agent.tools.dto.response.PageFetchResult;
import com.emi.research_agent.tools.dto.response.SearchResult;
import com.emi.research_agent.tools.fetch.PageFetcher;
import com.emi.research_agent.tools.llm.LlmClient;
import com.emi.research_agent.tools.search.SearchClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class CompanyIdentificationServiceTest {
    private final UUID runId = UUID.randomUUID();
    private final Brief.CompanyInput input = new Brief.CompanyInput("Acme", null, "Canada");
    private final SearchClient searchClient = mock(SearchClient.class);
    private final PageFetcher pageFetcher = mock(PageFetcher.class);
    private final LlmClient geminiClient = mock(LlmClient.class);
    private final ResearchStore researchStore = mock(ResearchStore.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final CompanyIdentificationService service = new CompanyIdentificationService(
            searchClient,
            pageFetcher,
            geminiClient,
            researchStore,
            objectMapper,
            () -> Instant.parse("2026-12-06T00:00:00Z"),
            new PageChunker(4000));

    @BeforeEach
    void noCompletedCheckpointExists() {
        when(researchStore.findStep(eq(runId), anyString())).thenReturn(Optional.empty());
    }

    @Test
    void resolvesCompanyOnlyWithVerbatimEvidenceFromFetchedPage() {
        String url = "https://acme.example/about";
        String pageText = "Acme Incorporated is headquartered in Canada.";
        stubSearchAndFetch(url, pageText);
        when(geminiClient.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {
                          "status":"RESOLVED",
                          "resolved_entity":{
                            "canonical_name":"Acme Incorporated",
                            "domain":"acme.example",
                            "country":"Canada",
                            "selection_reason":"The page identifies the company and its country.",
                            "evidence":[{"url":"https://acme.example/about",
                              "quote":"Acme Incorporated is headquartered in Canada."}]
                          },
                          "candidates":[],
                          "explanation":"The supplied source matches the requested company."
                        }
                        """,
                "gemini-test",
                40,
                20));

        var result = service.identify(runId, input);

        assertThat(result.status()).isEqualTo(CompanyIdentificationResult.Status.RESOLVED);
        assertThat(result.resolvedEntity().canonicalName()).isEqualTo("Acme Incorporated");
        assertThat(result.resolvedEntity().evidence()).containsExactly(
                new CompanyIdentificationResult.Evidence(url, pageText, 0, pageText.length()));
        var request = org.mockito.ArgumentCaptor.forClass(LlmRequest.class);
        verify(geminiClient).generateJson(request.capture());
        assertThat(request.getValue().systemPrompt()).contains(WebContentPrompt.SYSTEM_RULE);
        assertThat(request.getValue().userPrompt())
                .contains("<document url=\"" + url + "\">")
                .contains(pageText)
                .contains("</document>");
        verify(researchStore).saveTraceEvent(any(ResearchStore.TraceEventRecord.class));
        verify(researchStore).saveStep(any(ResearchStore.StepRecord.class));
    }

    @Test
    void returnsClarificationWhenMultipleEvidenceBackedCompaniesMatch() {
        String firstUrl = "https://acme-one.example/about";
        String secondUrl = "https://acme-two.example/about";
        String firstText = "Acme One is a Canadian manufacturer.";
        String secondText = "Acme Two is a Canadian software provider.";
        when(searchClient.search(any())).thenReturn(List.of(
                new SearchResult(firstUrl, "Acme One", "", null),
                new SearchResult(secondUrl, "Acme Two", "", null)));
        when(pageFetcher.fetch(any())).thenAnswer(invocation -> {
            URI uri = invocation.getArgument(0, com.emi.research_agent.tools.dto.request.PageFetchRequest.class).uri();
            String text = uri.toString().equals(firstUrl) ? firstText : secondText;
            return PageFetchResult.success(new PageFetchResult.FetchedPage(
                    uri, "About", null, Instant.parse("2026-12-06T00:00:00Z"), text));
        });
        when(geminiClient.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {
                          "status":"NEEDS_CLARIFICATION",
                          "resolved_entity":null,
                          "candidates":[
                            {
                              "canonical_name":"Acme One","domain":"acme-one.example","country":"Canada",
                              "selection_reason":"The first page describes a manufacturer.",
                              "evidence":[{"url":"https://acme-one.example/about",
                                "quote":"Acme One is a Canadian manufacturer."}]
                            },
                            {
                              "canonical_name":"Acme Two","domain":"acme-two.example","country":"Canada",
                              "selection_reason":"The second page describes a software provider.",
                              "evidence":[{"url":"https://acme-two.example/about",
                                "quote":"Acme Two is a Canadian software provider."}]
                            }
                          ],
                          "explanation":"Two different companies match the name."
                        }
                        """,
                "gemini-test",
                40,
                20));

        var result = service.identify(runId, input);

        assertThat(result.status()).isEqualTo(CompanyIdentificationResult.Status.NEEDS_CLARIFICATION);
        assertThat(result.candidates()).extracting(CompanyIdentificationResult.Identity::canonicalName)
                .containsExactly("Acme One", "Acme Two");
        assertThat(result.resolvedEntity()).isNull();
    }

    @Test
    void buildsResolvedCandidatesFromDistinctSearchDomainsInsteadOfModelCandidates() {
        List<SearchResult> results = List.of(
                new SearchResult("https://apollo.io/about", "Apollo.io", "", null),
                new SearchResult("https://apollo.com/about", "Apollo Global Management", "", null),
                new SearchResult("https://apollohospitals.com/about", "Apollo Hospitals", "", null));
        when(searchClient.search(any())).thenReturn(results);
        when(pageFetcher.fetch(any())).thenAnswer(invocation -> {
            var request = invocation.getArgument(0, com.emi.research_agent.tools.dto.request.PageFetchRequest.class);
            String host = request.uri().getHost();
            String text = switch (host) {
                case "apollo.io" -> "Apollo.io provides sales intelligence software.";
                case "apollo.com" -> "Apollo Global Management invests in alternative assets.";
                default -> "Apollo Hospitals operates healthcare services.";
            };
            return PageFetchResult.success(new PageFetchResult.FetchedPage(
                    request.uri(), "About Apollo", null, Instant.parse("2026-12-06T00:00:00Z"), text));
        });
        when(geminiClient.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {
                          "status":"RESOLVED",
                          "resolved_entity":{
                            "canonical_name":"Apollo.io","domain":"apollo.io","country":"US",
                            "selection_reason":"The sales intelligence source is the strongest match.",
                            "evidence":[{"url":"https://apollo.io/about",
                              "quote":"Apollo.io provides sales intelligence software."}]
                          },
                          "candidates":[],
                          "explanation":"Apollo.io is the strongest match."
                        }
                        """,
                "gemini-test",
                40,
                20));

        var result = service.identify(
                runId,
                new Brief.CompanyInput("Apollo", null, null));

        assertThat(result.status()).isEqualTo(CompanyIdentificationResult.Status.RESOLVED);
        assertThat(result.candidates())
                .extracting(CompanyIdentificationResult.Identity::domain)
                .containsExactly("apollo.io", "apollo.com", "apollohospitals.com");
        assertThat(result.candidates()).allSatisfy(candidate ->
                assertThat(candidate.evidence()).isNotEmpty());
    }

    @Test
    void returnsNotFoundWhenSearchHasNoCandidates() {
        when(searchClient.search(any())).thenReturn(List.of());

        var result = service.identify(runId, input);

        assertThat(result.status()).isEqualTo(CompanyIdentificationResult.Status.NOT_FOUND);
        assertThat(result.explanation()).contains("No matching company");
        verifyNoInteractions(pageFetcher, geminiClient);
        verify(researchStore).saveStep(any(ResearchStore.StepRecord.class));
    }

    @Test
    void rejectsQuotesNotPresentInTheFetchedPage() {
        String url = "https://acme.example/about";
        stubSearchAndFetch(url, "Acme Incorporated is headquartered in Canada.");
        when(geminiClient.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {
                          "status":"RESOLVED",
                          "resolved_entity":{
                            "canonical_name":"Acme Incorporated",
                            "domain":"acme.example",
                            "country":"Canada",
                            "selection_reason":"The source identifies the company.",
                            "evidence":[{"url":"https://acme.example/about",
                              "quote":"Acme Incorporated is headquartered on Mars."}]
                          },
                          "candidates":[],
                          "explanation":"The source identifies a match."
                        }
                        """,
                "gemini-test",
                40,
                20));

        var result = service.identify(runId, input);

        assertThat(result.status()).isEqualTo(CompanyIdentificationResult.Status.UNAVAILABLE);
        assertThat(result.explanation()).contains("valid evidence");
        verify(researchStore, never()).saveStep(any(ResearchStore.StepRecord.class));
    }

    @Test
    void reusesCompletedCheckpointWithoutRepeatingSearchOrLlmCall() {
        String url = "https://acme.example/about";
        String pageText = "Acme Incorporated is headquartered in Canada.";
        stubSearchAndFetch(url, pageText);
        when(geminiClient.generateJson(any())).thenReturn(new LlmResponse(
                """
                        {
                          "status":"RESOLVED",
                          "resolved_entity":{
                            "canonical_name":"Acme Incorporated","domain":"acme.example","country":"Canada",
                            "selection_reason":"The page identifies the company.",
                            "evidence":[{"url":"https://acme.example/about",
                              "quote":"Acme Incorporated is headquartered in Canada."}]
                          },
                          "candidates":[],
                          "explanation":"The page matches the requested company."
                        }
                        """,
                "gemini-test",
                40,
                20));
        var firstResult = service.identify(runId, input);
        var checkpointCaptor = org.mockito.ArgumentCaptor.forClass(ResearchStore.StepRecord.class);
        verify(researchStore).saveStep(checkpointCaptor.capture());
        when(researchStore.findStep(eq(runId), anyString()))
                .thenReturn(Optional.of(checkpointCaptor.getValue()));

        var resumedResult = service.identify(runId, input);

        assertThat(resumedResult).isEqualTo(firstResult);
        verify(searchClient, times(1)).search(any());
        verify(geminiClient, times(1)).generateJson(any());
    }

    private void stubSearchAndFetch(String url, String pageText) {
        when(searchClient.search(any())).thenReturn(List.of(new SearchResult(url, "About", "", null)));
        when(pageFetcher.fetch(any())).thenAnswer(invocation -> {
            var request = invocation.getArgument(0, com.emi.research_agent.tools.dto.request.PageFetchRequest.class);
            return PageFetchResult.success(new PageFetchResult.FetchedPage(
                    request.uri(), "About", null, Instant.parse("2026-12-06T00:00:00Z"), pageText));
        });
    }
}
