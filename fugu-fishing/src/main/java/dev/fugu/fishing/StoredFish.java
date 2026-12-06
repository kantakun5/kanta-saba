package dev.fugu.fishing;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Immutable snapshot of a caught custom fish used by PDC item codecs and {@code fish_displays.fish_json}.
 */
public record StoredFish(
        String fishId,
        FishRarity rarity,
        double sizeCm,
        double weightKg,
        UUID catcherUuid,
        String catcherName,
        long caughtAtMs,
        boolean minigameBonus) {
    public StoredFish {
        Objects.requireNonNull(fishId, "fishId");
        Objects.requireNonNull(rarity, "rarity");
        Objects.requireNonNull(catcherUuid, "catcherUuid");
        catcherName = catcherName == null ? "" : catcherName;
    }

    public static String encodeList(List<StoredFish> fishList) {
        if (fishList == null || fishList.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder(fishList.size() * 140);
        sb.append('[');
        for (int i = 0; i < fishList.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            StoredFish f = fishList.get(i);
            sb.append('{');
            appendStringField(sb, "fish_id", f.fishId());
            sb.append(',');
            appendStringField(sb, "rarity", f.rarity().name());
            sb.append(',');
            appendNumberField(sb, "size_cm", Double.toString(f.sizeCm()));
            sb.append(',');
            appendNumberField(sb, "weight_kg", Double.toString(f.weightKg()));
            sb.append(',');
            appendStringField(sb, "catcher_uuid", f.catcherUuid().toString());
            sb.append(',');
            appendStringField(sb, "catcher_name", f.catcherName());
            sb.append(',');
            appendNumberField(sb, "caught_at", Long.toString(f.caughtAtMs()));
            sb.append(',');
            appendBooleanField(sb, "minigame_bonus", f.minigameBonus());
            sb.append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    public static List<StoredFish> decodeList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        JsonParser parser = new JsonParser(json);
        List<StoredFish> result = parser.parseFishArray();
        parser.expectEnd();
        return List.copyOf(result);
    }

    private static void appendStringField(StringBuilder sb, String key, String value) {
        appendJsonString(sb, key);
        sb.append(':');
        appendJsonString(sb, value == null ? "" : value);
    }

    private static void appendNumberField(StringBuilder sb, String key, String numericLiteral) {
        appendJsonString(sb, key);
        sb.append(':').append(numericLiteral);
    }

    private static void appendBooleanField(StringBuilder sb, String key, boolean value) {
        appendJsonString(sb, key);
        sb.append(':').append(value);
    }

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static final class JsonParser {
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        List<StoredFish> parseFishArray() {
            skipWs();
            expect('[');
            skipWs();
            List<StoredFish> out = new ArrayList<>();
            if (peek(']')) {
                pos++;
                return out;
            }
            while (true) {
                out.add(parseFishObject());
                skipWs();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                expect(']');
                break;
            }
            return out;
        }

        private StoredFish parseFishObject() {
            skipWs();
            expect('{');
            skipWs();
            String fishId = null;
            FishRarity rarity = null;
            Double sizeCm = null;
            Double weightKg = null;
            UUID catcherUuid = null;
            String catcherName = "";
            Long caughtAt = null;
            boolean minigameBonus = false;

            if (!peek('}')) {
                while (true) {
                    skipWs();
                    String key = parseString();
                    skipWs();
                    expect(':');
                    skipWs();
                    switch (key) {
                        case "fish_id" -> fishId = parseString();
                        case "rarity" -> {
                            String raw = parseString();
                            rarity = FishRarity.parse(raw)
                                    .orElseThrow(() -> new IllegalArgumentException("Invalid rarity: " + raw));
                        }
                        case "size_cm" -> sizeCm = parseDouble();
                        case "weight_kg" -> weightKg = parseDouble();
                        case "catcher_uuid" -> {
                            String raw = parseString();
                            try {
                                catcherUuid = UUID.fromString(raw);
                            } catch (IllegalArgumentException ex) {
                                throw new IllegalArgumentException("Invalid catcher_uuid: " + raw, ex);
                            }
                        }
                        case "catcher_name" -> catcherName = parseString();
                        case "caught_at" -> caughtAt = parseLong();
                        case "minigame_bonus" -> minigameBonus = parseBoolean();
                        default -> skipValue();
                    }
                    skipWs();
                    if (peek(',')) {
                        pos++;
                        continue;
                    }
                    break;
                }
            }
            expect('}');
            if (fishId == null
                    || rarity == null
                    || sizeCm == null
                    || weightKg == null
                    || catcherUuid == null
                    || caughtAt == null) {
                throw new IllegalArgumentException("Missing required StoredFish JSON field");
            }
            return new StoredFish(
                    fishId, rarity, sizeCm, weightKg, catcherUuid, catcherName, caughtAt, minigameBonus);
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("Unterminated escape in JSON string");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("Invalid unicode escape");
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException ex) {
                                throw new IllegalArgumentException("Invalid unicode escape: " + hex, ex);
                            }
                        }
                        default -> throw new IllegalArgumentException("Invalid escape: \\" + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private double parseDouble() {
            String token = readNumberToken();
            try {
                double v = Double.parseDouble(token);
                if (!Double.isFinite(v)) {
                    throw new IllegalArgumentException("Non-finite double: " + token);
                }
                return v;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid double: " + token, ex);
            }
        }

        private long parseLong() {
            String token = readNumberToken();
            try {
                return Long.parseLong(token);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid long: " + token, ex);
            }
        }

        private String readNumberToken() {
            int start = pos;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            if (pos == start) {
                throw new IllegalArgumentException("Expected number at index " + pos);
            }
            return src.substring(start, pos);
        }

        private boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return true;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return false;
            }
            throw new IllegalArgumentException("Expected boolean at index " + pos);
        }

        private void skipValue() {
            skipWs();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = src.charAt(pos);
            if (c == '"') {
                parseString();
            } else if (c == '{') {
                pos++;
                skipWs();
                if (!peek('}')) {
                    while (true) {
                        skipWs();
                        parseString();
                        skipWs();
                        expect(':');
                        skipValue();
                        skipWs();
                        if (peek(',')) {
                            pos++;
                            continue;
                        }
                        break;
                    }
                }
                expect('}');
            } else if (c == '[') {
                pos++;
                skipWs();
                if (!peek(']')) {
                    while (true) {
                        skipValue();
                        skipWs();
                        if (peek(',')) {
                            pos++;
                            continue;
                        }
                        break;
                    }
                }
                expect(']');
            } else if (c == 't' || c == 'f') {
                parseBoolean();
            } else if (c == 'n' && src.startsWith("null", pos)) {
                pos += 4;
            } else {
                readNumberToken();
            }
        }

        void expectEnd() {
            skipWs();
            if (pos != src.length()) {
                throw new IllegalArgumentException("Trailing JSON content at index " + pos);
            }
        }

        private void skipWs() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos >= src.length() || src.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at index " + pos);
            }
            pos++;
        }
    }
}
