package com.emi.research_agent.tools.chunking;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PageChunkerTest {
    @Test
    void chunksRetainContiguousOffsetsIntoTheOriginalText() {
        String text = "First evidence sentence. Second evidence sentence. Third evidence sentence.";

        var chunks = new PageChunker(24).chunk(text);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.getFirst().startOffset()).isZero();
        assertThat(chunks.getLast().endOffset()).isEqualTo(text.length());
        for (int index = 0; index < chunks.size(); index++) {
            var chunk = chunks.get(index);
            assertThat(chunk.index()).isEqualTo(index);
            assertThat(chunk.text().length()).isLessThanOrEqualTo(24);
            assertThat(chunk.text()).isEqualTo(text.substring(chunk.startOffset(), chunk.endOffset()));
            if (index > 0) {
                assertThat(chunk.startOffset()).isEqualTo(chunks.get(index - 1).endOffset());
            }
        }
    }
}
