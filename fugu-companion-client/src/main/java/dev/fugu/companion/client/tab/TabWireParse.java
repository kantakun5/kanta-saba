package dev.fugu.companion.client.tab;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Strict reader for the one-line B-135 response.
 *
 * <p>Supported envelopes:
 *
 * <pre>
 * S2C (fugu:tab_s2c, max 16,384B UTF-8):
 *   FGT1|detail|&lt;nonce&gt;|&lt;uuid&gt;|&lt;json&gt;
 *   FGT1|trade|&lt;nonce&gt;|&lt;result&gt;|&lt;message&gt;
 *   FGT1|pay|&lt;nonce&gt;|&lt;result&gt;|&lt;message&gt;
 *   FGT1|error|&lt;nonce&gt;|&lt;code&gt;|&lt;message&gt;
 *
 * C2S (fugu:tab_c2s, max 512B UTF-8):
 *   FGT1|detail|&lt;nonce&gt;|&lt;uuidOrName&gt;
 *   FGT1|trade|&lt;nonce&gt;|&lt;uuid&gt;
 *   FGT1|pay|&lt;nonce&gt;|&lt;uuid&gt;|&lt;amount&gt;
 * </pre>
 *
 * <p>Wire invariants are re-checked here instead of trusting the server. The parser consumes one
 * target only: there is no player-name matching, no "contains(name)" guess and no merge of a
 * second line. HIDDEN never carries a value, so a masked value cannot exist after parsing.
 */
public final class TabWireParse {
    public static final int MAX_C2S_BYTES = 512;
    public static final int MAX_S2C_BYTES = 16_384;
    public static final int MAX_LINE = MAX_S2C_BYTES;
    public static final int MAX_TEXT_CODE_POINTS = 96;
    public static final int MAX_FIELDS = 16;

    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{1,32}");
    private static final Pattern RESULT = Pattern.compile("[A-Za-z0-9_-]{1,40}");
    private static final Set<String> KINDS =
            Set.of(
                    "PRESENCE",
                    "VOICE",
                    "AFK",
                    "COORDINATES",
                    "COMBAT_CLASS",
                    "JOBS_PRIMARY",
                    "JOBS_DETAIL",
                    "CASH_MINOR",
                    "LIFETIME_XP",
                    "COOP");
    private static final Set<String> TEXT_KINDS =
            Set.of("PRESENCE", "VOICE", "AFK", "COORDINATES", "COMBAT_CLASS", "JOBS_PRIMARY", "COOP");
    private static final Set<String> STATES =
            Set.of("VISIBLE", "HIDDEN", "UNKNOWN", "UNAVAILABLE", "UNSUPPORTED", "NONE");

    private TabWireParse() {}

    /** What the envelope claims to be. {@code NONE} means the line did not parse. */
    public enum Kind {
        DETAIL,
        TRADE,
        PAY,
        ERROR,
        NONE
    }

    public enum Reject {
        NOT_FGT1,
        BAD_ENVELOPE,
        BAD_LINE,
        BAD_KIND,
        BAD_NONCE,
        BAD_UUID,
        BAD_JSON,
        BAD_VALUE,
        BAD_RESULT,
        NOT_OUTSTANDING,
        EXPIRED,
        TARGET_MISMATCH,
        NAME_CHANGED
    }

    public record Parsed(
            Kind kind,
            Reject reject,
            TabDetail detail,
            String result,
            String message) {

        public boolean ok() {
            return reject == null;
        }

        static Parsed detail(TabDetail detail) {
            return new Parsed(Kind.DETAIL, null, detail, null, null);
        }

        static Parsed result(Kind kind, String result, String message) {
            return new Parsed(kind, null, null, result, message);
        }

        static Parsed reject(Kind kind, Reject reject) {
            return new Parsed(kind, reject, null, null, null);
        }
    }

    public static boolean isNonce(String value) {
        return value != null && NONCE.matcher(value).matches();
    }

    /** Encodes a C2S detail request: {@code FGT1|detail|<nonce>|<uuidOrName>}. */
    public static String encodeDetailRequest(String nonce, String uuidOrName) {
        requireNonce(nonce);
        String target = requireSegment(uuidOrName, "uuidOrName");
        String line = "FGT1|detail|" + nonce + "|" + target;
        requireC2sLimit(line);
        return line;
    }

    /** Encodes a C2S trade request: {@code FGT1|trade|<nonce>|<uuid>}. */
    public static String encodeTradeRequest(String nonce, UUID targetId) {
        requireNonce(nonce);
        if (targetId == null) {
            throw new IllegalArgumentException("targetId must not be null");
        }
        String line = "FGT1|trade|" + nonce + "|" + targetId;
        requireC2sLimit(line);
        return line;
    }

    /** Encodes a C2S pay request: {@code FGT1|pay|<nonce>|<uuid>|<amount>}. */
    public static String encodePayRequest(String nonce, UUID targetId, String amount) {
        requireNonce(nonce);
        if (targetId == null) {
            throw new IllegalArgumentException("targetId must not be null");
        }
        String cleanAmount = requireSegment(amount, "amount");
        if (!cleanAmount.chars().allMatch(c -> (c >= '0' && c <= '9') || c == '.')) {
            throw new IllegalArgumentException("amount must contain only digits and '.'");
        }
        String line = "FGT1|pay|" + nonce + "|" + targetId + "|" + cleanAmount;
        requireC2sLimit(line);
        return line;
    }

    /** Validates a C2S FGT1 payload line against the server's 512-byte UTF-8 contract. */
    public static boolean isValidC2sLine(String line) {
        if (line == null || line.isEmpty() || containsControlChars(line)) {
            return false;
        }
        byte[] bytes = line.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > MAX_C2S_BYTES) {
            return false;
        }
        String[] parts = line.split("\\|", -1);
        if (parts.length < 4 || !"FGT1".equals(parts[0]) || !isNonce(parts[2])) {
            return false;
        }
        return switch (parts[1]) {
            case "detail" -> parts.length == 4 && !parts[3].isBlank();
            case "trade" -> parts.length == 4 && isUuid(parts[3].strip());
            case "pay" -> parts.length == 5
                    && isUuid(parts[3].strip())
                    && !parts[4].isBlank()
                    && parts[4].strip().chars().allMatch(c -> (c >= '0' && c <= '9') || c == '.');
            default -> false;
        };
    }

    private static void requireNonce(String nonce) {
        if (!isNonce(nonce)) {
            throw new IllegalArgumentException("nonce must be 1-32 chars of [A-Za-z0-9_-]");
        }
    }

    private static String requireSegment(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        String stripped = raw.strip();
        if (stripped.indexOf('|') >= 0 || containsControlChars(stripped)) {
            throw new IllegalArgumentException(name + " contains forbidden characters");
        }
        return stripped;
    }

    private static void requireC2sLimit(String line) {
        if (line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_C2S_BYTES) {
            throw new IllegalArgumentException("C2S payload exceeds " + MAX_C2S_BYTES + " bytes");
        }
    }

    private static boolean containsControlChars(String raw) {
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r' || cp == '\n' || cp == '\0' || Character.isISOControl(cp)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isUuid(String value) {
        try {
            UUID parsed = UUID.fromString(value);
            return parsed.toString().equals(value.toLowerCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    /** Cheap nonce extraction for a line that may not parse. Never returns a nonce we did not issue. */
    public static String nonceOf(String line) {
        if (line == null || !line.startsWith("FGT1|")) {
            return null;
        }
        int first = line.indexOf('|');
        int second = first < 0 ? -1 : line.indexOf('|', first + 1);
        if (second < 0) {
            return null;
        }
        int third = line.indexOf('|', second + 1);
        if (third < 0) {
            return null;
        }
        return isNonce(line.substring(second + 1, third))
                ? line.substring(second + 1, third)
                : null;
    }

    public static Parsed parse(String line) {
        if (line == null) {
            return Parsed.reject(Kind.NONE, Reject.NOT_FGT1);
        }
        if (!line.startsWith("FGT1|")) {
            return Parsed.reject(
                    Kind.NONE, line.startsWith("FGT1") ? Reject.BAD_ENVELOPE : Reject.NOT_FGT1);
        }
        if (line.length() > MAX_LINE
                || line.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_S2C_BYTES) {
            return Parsed.reject(Kind.NONE, Reject.BAD_LINE);
        }
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t' || Character.isISOControl(c)) {
                return Parsed.reject(Kind.NONE, Reject.BAD_LINE);
            }
        }

        String[] parts = line.split("\\|", -1);
        if (parts.length < 4) {
            return Parsed.reject(Kind.NONE, Reject.BAD_ENVELOPE);
        }
        String kindText = parts[1];
        Kind kind =
                switch (kindText) {
                    case "detail" -> Kind.DETAIL;
                    case "trade" -> Kind.TRADE;
                    case "pay" -> Kind.PAY;
                    case "error" -> Kind.ERROR;
                    default -> Kind.NONE;
                };
        if (kind == Kind.NONE) {
            return Parsed.reject(Kind.NONE, Reject.BAD_KIND);
        }
        if (!isNonce(parts[2])) {
            return Parsed.reject(kind, Reject.BAD_NONCE);
        }
        if (kind == Kind.DETAIL) {
            if (parts.length != 5) {
                return Parsed.reject(kind, Reject.BAD_ENVELOPE);
            }
            return parseDetail(parts[3], parts[4]);
        }
        if (parts.length != 5) {
            return Parsed.reject(kind, Reject.BAD_ENVELOPE);
        }
        if (!RESULT.matcher(parts[3]).matches()) {
            return Parsed.reject(kind, Reject.BAD_RESULT);
        }
        String message = parts[4].strip();
        if (!message.isEmpty() && textProblem(message) != null) {
            return Parsed.reject(kind, Reject.BAD_VALUE);
        }
        return Parsed.result(kind, parts[3], message);
    }

    private static Parsed parseDetail(String uuidText, String json) {
        UUID playerId;
        try {
            playerId = UUID.fromString(uuidText);
        } catch (IllegalArgumentException ex) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_UUID);
        }
        if (!playerId.toString().equals(uuidText.toLowerCase(Locale.ROOT))) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_UUID);
        }

        Object root;
        try {
            root = StrictJson.parse(json);
        } catch (RuntimeException ex) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
        }
        if (!(root instanceof Map<?, ?> map)) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
        }
        if (!map.keySet().equals(Set.of("name", "online", "lastSeen", "at", "fields"))) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
        }
        if (!(map.get("name") instanceof String name)
                || !(map.get("online") instanceof Long onlineRaw)
                || !(map.get("lastSeen") instanceof Long lastSeen)
                || !(map.get("at") instanceof Long at)
                || !(map.get("fields") instanceof List<?> fieldsRaw)) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
        }
        if (textProblem(name) != null) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_VALUE);
        }
        if (onlineRaw != 0L && onlineRaw != 1L) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
        }
        if (at <= 0L || lastSeen < 0L || lastSeen > at + 5_000L) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
        }
        if (fieldsRaw.size() > MAX_FIELDS) {
            return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
        }

        List<TabDetail.Field> fields = new ArrayList<>(fieldsRaw.size());
        Set<String> seen = new HashSet<>();
        for (Object raw : fieldsRaw) {
            if (!(raw instanceof Map<?, ?> field)) {
                return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
            }
            Set<?> keys = field.keySet();
            if (!keys.equals(Set.of("k", "s"))
                    && !keys.equals(Set.of("k", "s", "t"))
                    && !keys.equals(Set.of("k", "s", "n"))) {
                return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
            }
            if (!(field.get("k") instanceof String fieldKind)
                    || !(field.get("s") instanceof String state)) {
                return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
            }
            if (!KINDS.contains(fieldKind) || !STATES.contains(state)) {
                return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
            }
            if (!seen.add(fieldKind)) {
                return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
            }
            boolean visible = "VISIBLE".equals(state);
            if (visible) {
                boolean textKind = TEXT_KINDS.contains(fieldKind);
                if (textKind) {
                    if (!(field.get("t") instanceof String text) || field.containsKey("n")) {
                        return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
                    }
                    if (textProblem(text) != null) {
                        return Parsed.reject(Kind.DETAIL, Reject.BAD_VALUE);
                    }
                    fields.add(new TabDetail.Field(fieldKind, state, text, null));
                } else {
                    if (!(field.get("n") instanceof Long number) || field.containsKey("t")) {
                        return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
                    }
                    fields.add(new TabDetail.Field(fieldKind, state, null, number));
                }
            } else {
                if (field.containsKey("t") || field.containsKey("n")) {
                    return Parsed.reject(Kind.DETAIL, Reject.BAD_JSON);
                }
                fields.add(new TabDetail.Field(fieldKind, state, null, null));
            }
        }

        return Parsed.detail(
                new TabDetail(playerId, name, onlineRaw == 1L, lastSeen, at, fields));
    }

    private static String textProblem(String text) {
        if (text == null || text.isBlank()) {
            return "blank";
        }
        if (text.codePointCount(0, text.length()) > MAX_TEXT_CODE_POINTS) {
            return "long";
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '|'
                    || cp == '%'
                    || cp == 0xA7
                    || cp == 0x2028
                    || cp == 0x2029
                    || Character.isISOControl(cp)) {
                return "char";
            }
        }
        return null;
    }
}
