package com.emi.research_agent.tools.chunking;

public record PageChunk(int index, int startOffset, int endOffset, String text) {
    public PageChunk {
        if (index < 0 || startOffset < 0 || endOffset < startOffset) {
            throw new IllegalArgumentException("invalid chunk offsets");
        }
        if (text == null) {
            throw new IllegalArgumentException("chunk text must not be null");
        }
        if (text.length() != endOffset - startOffset) {
            throw new IllegalArgumentException("chunk text length must match its source offsets");
        }
    }
}
