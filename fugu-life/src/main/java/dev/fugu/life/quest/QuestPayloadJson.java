package dev.fugu.life.quest;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Minimal read-only JSON field extraction for the frozen journal payloads written by this
 * sandbox ({@code qgen} / {@code quest_reroll} / {@code quest_claim} result payloads).
 * Deliberately tiny: it only reads flat string/long/array fields from payloads this
 * module itself produced; anything unparsable yields {@code null} (a mismatch/corruption
 * signal for callers, never a silent default).
 */
public final class QuestPayloadJson {

    private QuestPayloadJson() {
    }

    public static String extractString(String payload, String key) {
        String raw = extractRaw(payload, key);
        if (raw == null || raw.equals("null")) {
            return null;
        }
        return parseJsonString(raw);
    }

    public static Long extractLong(String payload, String key) {
        String raw = extractRaw(payload, key);
        if (raw == null || raw.equals("null")) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Integer extractInt(String payload, String key) {
        Long value = extractLong(payload, key);
        if (value == null || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
            return null;
        }
        return value.intValue();
    }

    /** Extracts a flat JSON string array field, preserving order; null when absent/malformed. */
    public static List<String> extractStringArray(String payload, String key) {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(key, "key");
        int keyIndex = payload.indexOf("\"" + key + "\"");
        if (keyIndex < 0) {
            return null;
        }
        int colon = payload.indexOf(':', keyIndex);
        if (colon < 0) {
            return null;
        }
        int i = colon + 1;
        while (i < payload.length() && Character.isWhitespace(payload.charAt(i))) {
            i++;
        }
        if (i >= payload.length() || payload.charAt(i) != '[') {
            return null;
        }
        List<String> out = new ArrayList<>();
        i++;
        while (true) {
            while (i < payload.length() && (Character.isWhitespace(payload.charAt(i)) || payload.charAt(i) == ',')) {
                i++;
            }
            if (i >= payload.length()) {
                return null;
            }
            if (payload.charAt(i) == ']') {
                return List.copyOf(out);
            }
            if (payload.charAt(i) != '"') {
                return null;
            }
            int end = i + 1;
            while (end < payload.length()) {
                char c = payload.charAt(end);
                if (c == '\\') {
                    end += 2;
                    continue;
                }
                if (c == '"') {
                    break;
                }
                end++;
            }
            if (end >= payload.length()) {
                return null;
            }
            out.add(parseJsonString(payload.substring(i, end + 1)));
            i = end + 1;
        }
    }

    private static String extractRaw(String payload, String key) {
        Objects.requireNonNull(payload, "payload");
        Objects.requireNonNull(key, "key");
        int keyIndex = payload.indexOf("\"" + key + "\"");
        if (keyIndex < 0) {
            return null;
        }
        int colon = payload.indexOf(':', keyIndex);
        if (colon < 0) {
            return null;
        }
        int i = colon + 1;
        while (i < payload.length() && Character.isWhitespace(payload.charAt(i))) {
            i++;
        }
        if (i >= payload.length()) {
            return null;
        }
        char first = payload.charAt(i);
        if (first == '"') {
            int end = i + 1;
            while (end < payload.length()) {
                char c = payload.charAt(end);
                if (c == '\\') {
                    end += 2;
                    continue;
                }
                if (c == '"') {
                    break;
                }
                end++;
            }
            return end < payload.length() ? payload.substring(i, end + 1) : null;
        }
        int end = i;
        while (end < payload.length()
                && "-0123456789truefalsn".indexOf(payload.charAt(end)) >= 0) {
            end++;
        }
        // consume a json null/true/false literal or a number token
        if (payload.startsWith("null", i)) {
            return "null";
        }
        if (payload.startsWith("true", i)) {
            return "true";
        }
        if (payload.startsWith("false", i)) {
            return "false";
        }
        return end > i ? payload.substring(i, end) : null;
    }

    private static String parseJsonString(String quoted) {
        if (quoted == null || quoted.length() < 2) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 1; i < quoted.length() - 1; i++) {
            char c = quoted.charAt(i);
            if (c == '\\' && i + 1 < quoted.length() - 1) {
                char next = quoted.charAt(++i);
                switch (next) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'r' -> out.append('\r');
                    default -> out.append(next);
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    /** Escapes a value for inclusion in the flat payloads this sandbox writes. */
    public static String escape(String value) {
        Objects.requireNonNull(value, "value");
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
