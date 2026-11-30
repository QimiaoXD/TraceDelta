package io.tracedelta.rag;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ChineseTextChunker {

    public static final int DEFAULT_CHUNK_SIZE = 260;
    public static final int DEFAULT_CHUNK_OVERLAP = 40;

    public List<String> chunk(String text, int chunkSize, int chunkOverlap) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String trimmed = text.trim();
        int size = Math.max(20, chunkSize);
        int overlap = Math.max(0, Math.min(chunkOverlap, size / 2));

        if (trimmed.length() <= size) {
            return List.of(trimmed);
        }

        List<String> chunks = new ArrayList<>();
        int start = 0;
        int len = trimmed.length();
        while (start < len) {
            int rawEnd = Math.min(len, start + size);
            int end = rawEnd;
            if (rawEnd < len) {
                int boundary = findSentenceBoundary(trimmed, start + size / 2, rawEnd);
                if (boundary > start) {
                    end = boundary;
                }
            }
            String piece = trimmed.substring(start, end).trim();
            if (!piece.isEmpty()) {
                chunks.add(piece);
            }
            if (end >= len) {
                break;
            }
            int nextStart = Math.max(start + 1, end - overlap);
            start = nextStart;
        }
        return chunks;
    }

    private int findSentenceBoundary(String text, int minPos, int maxPos) {
        for (int i = maxPos; i > minPos; i--) {
            char ch = text.charAt(i - 1);
            if (ch == '。' || ch == '！' || ch == '？' || ch == '\n' || ch == '；' || ch == '.') {
                return i;
            }
        }
        return -1;
    }
}
