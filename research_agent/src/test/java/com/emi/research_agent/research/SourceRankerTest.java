package com.emi.research_agent.research;

import com.emi.research_agent.identify.CompanyIdentificationResult;
import com.emi.research_agent.tools.dto.response.SearchResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SourceRankerTest {
    @Test
    void prioritizesCompanyGovernmentAndReputableNewsSources() {
        var identity = new CompanyIdentificationResult.Identity(
                "Acme", "acme.example", "Canada", "official source",
                List.of(new CompanyIdentificationResult.Evidence(
                        "https://acme.example/about", "Acme is a company.", 0, 18)));
        var results = List.of(
                result("https://blog.example/acme", "Blog"),
                result("https://reuters.com/acme", "Reuters"),
                result("https://canada.gc.ca/acme", "Government"),
                result("https://www.acme.example/investors", "Company"));

        var ranked = new SourceRanker().rank(results, identity);

        assertThat(ranked).extracting(SearchResult::title)
                .containsExactly("Company", "Government", "Reuters", "Blog");
    }

    private SearchResult result(String url, String title) {
        return new SearchResult(url, title, "", null);
    }
}
