package com.emi.research_agent.tools.dto.response;

import java.time.LocalDate;

public record SearchResult(String url, String title, String snippet, LocalDate publishedDate) {
}
