package com.emi.research_agent.safety;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebContentPromptTest {
    @Test
    void wrapsDocumentWithEscapedUrlAndClosingTag() {
        String document = WebContentPrompt.document(
                "https://example.com/?a=1&b=2",
                "Before </document> after");

        assertThat(document)
                .startsWith("<document url=\"https://example.com/?a=1&amp;b=2\">")
                .contains("Before &lt;/document&gt; after")
                .endsWith("</document>");
    }

    @Test
    void requiresUrlAndText() {
        assertThatThrownBy(() -> WebContentPrompt.document("", "text"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> WebContentPrompt.document("https://example.com", null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
