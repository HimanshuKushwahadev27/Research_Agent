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
    private long defaultMaxTokens = 40_000;
    private BigDecimal defaultMaxCostUsd = new BigDecimal("1.00");
    private int defaultMaxSeconds = 300;

    @PostConstruct
    void validate() {
        if (verificationAssemblyReserve == null || verificationAssemblyReserve.signum() < 0
                || verificationAssemblyReserve.compareTo(BigDecimal.ONE) >= 0
                || defaultMaxTokens < 1
                || defaultMaxCostUsd == null || defaultMaxCostUsd.signum() <= 0
                || defaultMaxSeconds < 1) {
            throw new IllegalArgumentException("run budget defaults and reserve must be valid positive values");
        }
    }

    public Brief.Limits defaultLimits() {
        return new Brief.Limits(defaultMaxTokens, defaultMaxCostUsd, defaultMaxSeconds);
    }

    public BigDecimal getVerificationAssemblyReserve() {
        return verificationAssemblyReserve;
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
}
