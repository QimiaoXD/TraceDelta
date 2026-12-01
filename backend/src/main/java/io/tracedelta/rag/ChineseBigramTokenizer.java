package io.tracedelta.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Dependency-free Chinese + English tokenizer:
 * - Emits consecutive CJK character bigrams (with unigram fallback for isolated single CJK chars).
 * - Emits lowercased ASCII alphanumeric tokens (e.g. java, 21, bm25, ssrf, reentrantlock).
 */
@Component
public class ChineseBigramTokenizer {

    public List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String normalized = text.toLowerCase(Locale.ROOT);
        List<String> tokens = new ArrayList<>();
        StringBuilder asciiBuf = new StringBuilder();
        StringBuilder cjkBuf = new StringBuilder();

        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (isAsciiWordChar(ch)) {
                flushCjk(cjkBuf, tokens);
                asciiBuf.append(ch);
            } else if (isCjk(ch)) {
                flushAscii(asciiBuf, tokens);
                cjkBuf.append(ch);
            } else {
                flushAscii(asciiBuf, tokens);
                flushCjk(cjkBuf, tokens);
            }
        }
        flushAscii(asciiBuf, tokens);
        flushCjk(cjkBuf, tokens);
        return tokens;
    }

    public List<String> extractUnigramsAndBigrams(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> result = new ArrayList<>(tokenize(text));
        String normalized = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (isCjk(ch)) {
                result.add(String.valueOf(ch));
            }
        }
        return result;
    }

    private static void flushAscii(StringBuilder buf, List<String> tokens) {
        if (!buf.isEmpty()) {
            tokens.add(buf.toString());
            buf.setLength(0);
        }
    }

    private static void flushCjk(StringBuilder buf, List<String> tokens) {
        int len = buf.length();
        if (len == 0) {
            return;
        }
        if (len == 1) {
            tokens.add(buf.toString());
        } else {
            for (int i = 0; i < len - 1; i++) {
                tokens.add(buf.substring(i, i + 2));
            }
        }
        buf.setLength(0);
    }

    private static boolean isAsciiWordChar(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-';
    }

    private static boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }
}
