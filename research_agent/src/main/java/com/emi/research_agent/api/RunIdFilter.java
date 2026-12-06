package com.emi.research_agent.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

//checking for the runId in the request header and if not present generating a new runId and adding it to the response header
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RunIdFilter extends OncePerRequestFilter {
    static final String RUN_ID = "runId";

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String runId = request.getHeader("X-Run-Id");
        if (runId == null || runId.isBlank()) {
            runId = UUID.randomUUID().toString();
        }

        //Mapped Diagnostic Context for logging
        MDC.put(RUN_ID, runId);
        response.setHeader("X-Run-Id", runId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(RUN_ID);
        }
    }
}
