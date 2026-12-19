package dev.fugu.chatai.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** One bundled player guide ({@code docs/player/*.md} shipped as {@code knowledge/*.md}). */
public record KnowledgeDoc(int number, String fileName, String title, String body) {

    public KnowledgeDoc {
        Objects.requireNonNull(fileName, "fileName");
        title = title == null ? "" : title;
        body = body == null ? "" : body;
    }

    /** First {@code maxChars} of the body without splitting a surrogate pair. */
    public String excerpt(int maxChars) {
        if (maxChars <= 0 || body.isEmpty()) {
            return "";
        }
        int end = Math.min(maxChars, body.length());
        if (end < body.length() && end > 0 && Character.isHighSurrogate(body.charAt(end - 1))) {
            end--;
        }
        return body.substring(0, end);
    }

    /**
     * Splits the body for chat display (each chunk prefixed by the caller with the guide tag).
     * The limit must be at least 2 so a surrogate pair starting at a chunk boundary can never
     * stall the split (progress is always guaranteed).
     */
    public List<String> splitForChat(int maxCharsPerMessage) {
        if (maxCharsPerMessage < 2) {
            throw new IllegalArgumentException("maxCharsPerMessage must be at least 2");
        }
        if (body.isEmpty()) {
            return List.of("");
        }
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < body.length()) {
            int remaining = body.length() - start;
            if (remaining <= maxCharsPerMessage) {
                chunks.add(body.substring(start));
                break;
            }
            int end = start + maxCharsPerMessage;
            if (Character.isHighSurrogate(body.charAt(end - 1))
                    && Character.isLowSurrogate(body.charAt(end))) {
                end--;
            }
            if (end <= start) {
                // Defensive progress guarantee (unreachable for limits >= 2).
                end = Math.min(body.length(), start + 2);
            }
            int breakAt = lastNewlineBreak(start, end);
            if (breakAt > start) {
                chunks.add(body.substring(start, breakAt));
                start = breakAt + 1;
            } else {
                chunks.add(body.substring(start, end));
                start = end;
            }
        }
        return List.copyOf(chunks);
    }

    private int lastNewlineBreak(int start, int end) {
        int earliest = start + (end - start) / 2;
        for (int i = end - 1; i >= earliest; i--) {
            if (body.charAt(i) == '\n') {
                return i;
            }
        }
        return -1;
    }
}
