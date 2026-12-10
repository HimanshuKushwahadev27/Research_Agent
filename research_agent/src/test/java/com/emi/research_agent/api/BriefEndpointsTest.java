package com.emi.research_agent.api;

import com.emi.research_agent.assemble.Brief;
import com.emi.research_agent.assemble.BriefAssemblyResult;
import com.emi.research_agent.budget.RunBudgetProperties;
import com.emi.research_agent.orchestrator.ResearchRunService;
import com.emi.research_agent.trace.SecretRedactor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BriefEndpointsTest {
    private final ResearchRunService service = mock(ResearchRunService.class);
    private final UUID runId = UUID.randomUUID();
    private MockMvc mockMvc;
    private String markdown;
    private String json;

    @BeforeEach
    void setUp() throws Exception {
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new RunApiController(service, new RunBudgetProperties(), mock(ExecutorService.class)))
                .setControllerAdvice(new ApiExceptionHandler(new SecretRedactor()))
                .build();
        Brief.Claim claim = new Brief.Claim(
                "claim-1",
                "Acme makes industrial sensors.",
                List.of(new Brief.Source(
                        "https://acme.example/about",
                        "About Acme",
                        "Acme",
                        LocalDate.parse("2026-10-01"),
                        Instant.parse("2026-12-10T12:00:00Z"),
                        "Acme makes industrial sensors.",
                        0,
                        29)),
                new Brief.Verification(
                        Brief.VerificationStatus.SUPPORTED,
                        Brief.VerificationMethod.LLM,
                        "Supported by the cited page."),
                null);
        Brief brief = new Brief(
                new Brief.CompanyInput("Acme", "https://acme.example", "US"),
                new Brief.ResolvedEntity("Acme", List.of(), "acme.example", "US", "Official source matched."),
                Brief.Status.COMPLETE,
                new Brief.Limits(100, BigDecimal.ONE, 30),
                new Brief.Usage(10, 5, BigDecimal.ZERO, 1, 1, 1, 0),
                List.of(new Brief.Section(
                        Brief.SectionKey.OVERVIEW, Brief.SectionStatus.FOUND, List.of(claim))));
        json = new ObjectMapper().findAndRegisterModules().writeValueAsString(brief);
        markdown = "# Acme\n\nAcme makes industrial sensors. [1](https://acme.example/about)\n";
        when(service.brief(runId)).thenReturn(java.util.Optional.of(new BriefAssemblyResult(
                BriefAssemblyResult.Status.COMPLETE, brief, markdown, json, "Research completed.")));
    }

    @Test
    void returnsBothStoredFormatsFromTheSameAssembly() throws Exception {
        var markdownResult = mockMvc.perform(get("/api/runs/{runId}/brief.md", runId))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/markdown"))
                .andReturn();
        var jsonResult = mockMvc.perform(get("/api/runs/{runId}/brief.json", runId))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn();
        String markdownBody = markdownResult.getResponse().getContentAsString();
        var briefJson = new ObjectMapper().readTree(jsonResult.getResponse().getContentAsString());
        for (var section : briefJson.path("sections")) {
            for (var claim : section.path("claims")) {
                assertThat(markdownBody).contains(claim.path("text").asText());
            }
        }
        assertThat(markdownBody).isEqualTo(markdown);
        assertThat(jsonResult.getResponse().getContentAsString()).isEqualTo(json);
    }
}
