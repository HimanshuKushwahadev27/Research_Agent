package com.emi.research_agent.tools.chunking;

import java.util.ArrayList;
import java.util.List;

public class PageChunker {
    private final int defaultMaxChars;

    public PageChunker(int defaultMaxChars) {
        if (defaultMaxChars < 1) {
            throw new IllegalArgumentException("defaultMaxChars must be positive");
        }
        this.defaultMaxChars = defaultMaxChars;
    }

    public List<PageChunk> chunk(String text) {
        return chunk(text, defaultMaxChars);
    }

    public List<PageChunk> chunk(String text, int maxChars) {
        if (text == null) {
            throw new IllegalArgumentException("text must not be null");
        }
        if (maxChars < 1) {
            throw new IllegalArgumentException("maxChars must be positive");
        }
        var chunks = new ArrayList<PageChunk>();
        int start = 0;
        while (start < text.length()) {
            // Try to create a chunk of the desired size.
            int end = Math.min(start + maxChars, text.length()); //goal chunk of maxCHars 
            if (end < text.length()) { //last chunk ? take it else do this
                int minimumEnd = start + Math.max(1, maxChars / 2); //dont shrink the chunk below the half of maxChars
                while (end > minimumEnd && !Character.isWhitespace(text.charAt(end - 1))) {
                    end--; // Move end left until the character just before it is whitespace, or until end reaches minimumEnd.
                }
            }
            if (end == start) {
                end = Math.min(start + maxChars, text.length());
            }
            chunks.add(new PageChunk(chunks.size(), start, end, text.substring(start, end)));
            start = end;
        }
        return List.copyOf(chunks);
    }
}
