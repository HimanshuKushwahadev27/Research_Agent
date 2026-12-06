package com.emi.research_agent.tools.fetch;

import com.emi.research_agent.tools.dto.request.PageFetchRequest;
import com.emi.research_agent.tools.dto.response.PageFetchResult;

/**
 * Fetches and extracts a publicly accessible web page.
 */
public interface PageFetcher {
    PageFetchResult fetch(PageFetchRequest request);
}
