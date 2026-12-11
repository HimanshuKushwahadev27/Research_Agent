package com.emi.research_agent.budget;

import com.emi.research_agent.assemble.Brief;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component
@ConfigurationProperties(prefix = "research.budget")
public class RunBudgetProperties {
    private BigDecimal verificationAssemblyReserve = new BigDecimal("0.20");
    private BigDecimal extractionReserve = new BigDecimal("0.20");
    private BigDecimal timeReserve = new BigDecimal("0.40");
    private long defaultMaxTokens = 40_000;
    private BigDecimal defaultMaxCostUsd = new BigDecimal("1.00");
    private int defaultMaxSeconds = 300;
    private int maxLlmCallsPerRun = 70;
    private int identifyLlmCalls = 6;
    private int researchLlmCalls = 40;
    private int extractLlmCalls = 12;
    private int judgeLlmCalls = 8;

    @PostConstruct
    void validate() {
        if (verificationAssemblyReserve == null || verificationAssemblyReserve.signum() < 0
                || verificationAssemblyReserve.compareTo(BigDecimal.ONE) >= 0
                || extractionReserve == null || extractionReserve.signum() < 0
                || verificationAssemblyReserve.add(extractionReserve).compareTo(BigDecimal.ONE) >= 0
                || timeReserve == null || timeReserve.signum() < 0
                || timeReserve.compareTo(BigDecimal.ONE) >= 0
                || defaultMaxTokens < 1
                || defaultMaxCostUsd == null || defaultMaxCostUsd.signum() <= 0
                || defaultMaxSeconds < 1
                || maxLlmCallsPerRun < 1
                || identifyLlmCalls < 0 || researchLlmCalls < 0
                || extractLlmCalls < 0 || judgeLlmCalls < 0
                || (long) identifyLlmCalls + researchLlmCalls + extractLlmCalls + judgeLlmCalls
                        > maxLlmCallsPerRun) {
            throw new IllegalArgumentException("run budget defaults and reserve must be valid positive values");
        }
    }

    public Brief.Limits defaultLimits() {
        return new Brief.Limits(defaultMaxTokens, defaultMaxCostUsd, defaultMaxSeconds);
    }

    public BigDecimal getVerificationAssemblyReserve() {
        return verificationAssemblyReserve;
    }

    public BigDecimal getExtractionReserve() {
        return extractionReserve;
    }

    public void setExtractionReserve(BigDecimal extractionReserve) {
        this.extractionReserve = extractionReserve;
    }

    public BigDecimal getTimeReserve() {
        return timeReserve;
    }

    public void setTimeReserve(BigDecimal timeReserve) {
        this.timeReserve = timeReserve;
    }

    public void setVerificationAssemblyReserve(BigDecimal verificationAssemblyReserve) {
        this.verificationAssemblyReserve = verificationAssemblyReserve;
    }

    public long getDefaultMaxTokens() {
        return defaultMaxTokens;
    }

    public void setDefaultMaxTokens(long defaultMaxTokens) {
        this.defaultMaxTokens = defaultMaxTokens;
    }

    public BigDecimal getDefaultMaxCostUsd() {
        return defaultMaxCostUsd;
    }

    public void setDefaultMaxCostUsd(BigDecimal defaultMaxCostUsd) {
        this.defaultMaxCostUsd = defaultMaxCostUsd;
    }

    public int getDefaultMaxSeconds() {
        return defaultMaxSeconds;
    }

    public void setDefaultMaxSeconds(int defaultMaxSeconds) {
        this.defaultMaxSeconds = defaultMaxSeconds;
    }

    public int getMaxLlmCallsPerRun() {
        return maxLlmCallsPerRun;
    }

    public void setMaxLlmCallsPerRun(int maxLlmCallsPerRun) {
        this.maxLlmCallsPerRun = maxLlmCallsPerRun;
    }

    public int getIdentifyLlmCalls() {
        return identifyLlmCalls;
    }

    public void setIdentifyLlmCalls(int identifyLlmCalls) {
        this.identifyLlmCalls = identifyLlmCalls;
    }

    public int getResearchLlmCalls() {
        return researchLlmCalls;
    }

    public void setResearchLlmCalls(int researchLlmCalls) {
        this.researchLlmCalls = researchLlmCalls;
    }

    public int getExtractLlmCalls() {
        return extractLlmCalls;
    }

    public void setExtractLlmCalls(int extractLlmCalls) {
        this.extractLlmCalls = extractLlmCalls;
    }

    public int getJudgeLlmCalls() {
        return judgeLlmCalls;
    }

    public void setJudgeLlmCalls(int judgeLlmCalls) {
        this.judgeLlmCalls = judgeLlmCalls;
    }
}
