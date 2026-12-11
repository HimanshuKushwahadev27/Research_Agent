package com.emi.research_agent.tools.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:tool_properties_test;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class ToolClientPropertiesBindingTest {
    @Autowired
    private ToolClientProperties properties;

    @Test
    void bindsProviderConfigurationFromApplicationYaml() {
        assertThat(properties.gemini()).isNotNull();
        assertThat(properties.groq()).isNotNull();
        assertThat(properties.gemini().minInterval()).isEqualTo(java.time.Duration.ofMillis(4500));
        assertThat(properties.groq().maxTokensPerMinute()).isEqualTo(6000);
    }
}
