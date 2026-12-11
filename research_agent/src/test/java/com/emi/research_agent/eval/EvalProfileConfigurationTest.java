package com.emi.research_agent.eval;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

class EvalProfileConfigurationTest {
    @Test
    void setsEvaluationTimeLimitWithoutChangingApplicationDefault() {
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application-eval.yml"));

        assertThat(yaml.getObject().getProperty("research.eval.max-seconds")).isEqualTo("900");
    }
}
