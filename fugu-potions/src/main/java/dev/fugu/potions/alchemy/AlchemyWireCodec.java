package dev.fugu.potions.alchemy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure-Java binary + UTF-8 JSON codec for {@code fugu:alchemy_s2c} (FAL1 v1) and
 * {@code fugu:alchemy_c2s} (FAK1 v1). No external JSON libraries required.
 */
public final class AlchemyWireCodec {
    public static final String S2C_CHANNEL = "fugu:alchemy_s2c";
    public static final String C2S_CHANNEL = "fugu:alchemy_c2s";
    public static final int S2C_MAGIC = 0x46414C31; // FAL1
    public static final int C2S_MAGIC = 0x46414B31; // FAK1
    public static final byte PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_JSON_BYTES = 262_144;
    public static final int MAX_C2S_JSON_BYTES = 4_096;
    public static final int MAX_TARGET_ID_LENGTH = 64;

    private static final Pattern TARGET_ID_PATTERN = Pattern.compile("^[a-z0-9_]*$");

    public static final Set<String> VALID_ACTIONS = Set.of(
            "OPEN",
            "SWITCH_TAB",
            "SELECT",
            "BREW_FUGU",
            "BREW_VANILLA",
            "CLEAR_EFFECT",
            "CLEAR_ALL",
            "TOGGLE_MINIGAME",
            "STIR_NEARBY",
            "REFUND_NEARBY",
            "CLOSE");

    public static final Set<String> VALID_TABS = Set.of("DEX", "VANILLA", "ACTIVE", "CAULDRON");

    public static final Set<String> VALID_MODIFIERS =
            Set.of("NONE", "EXTENDED", "UPGRADED", "SPLASH", "LINGERING");

    private AlchemyWireCodec() {}

    public record FuguEntry(
            String id,
            String nameJa,
            String shortNameJa,
            String summaryJa,
            String detailJa,
            int durationSec,
            int concentratedSec,
            long shopPrice,
            int liquidRgb,
            boolean discovered,
            int brewCount,
            boolean isNew,
            List<String> ingredients,
            List<String> ingredientNamesJa,
            boolean hasAllIngredients) {}

    public record VanillaEntry(
            String id,
            String nameJa,
            String summaryJa,
            int liquidRgb,
            List<String> ingredients,
            List<String> ingredientNamesJa,
            String modifiersJa,
            boolean hasAllIngredients) {}

    public record ActiveEffect(
            String id, String nameJa, int remainingSec, int totalSec, int liquidRgb) {}

    public record AlchemySnapshot(
            boolean open,
            long seq,
            String tab,
            String selectedId,
            int rankLevel,
            String rankTitleJa,
            int xp,
            int nextRankXp,
            int concentrateChancePct,
            int discoveredCount,
            int totalFuguCount,
            boolean masterTitleUnlocked,
            boolean completionRewardClaimed,
            boolean minigameEnabled,
            int bottleCount,
            boolean hasNearbyCauldron,
            String cauldronSummary,
            List<String> cauldronIngredients,
            boolean cauldronStirring,
            String cauldronPreviewName,
            int cauldronPreviewRgb,
            List<FuguEntry> fuguEntries,
            List<VanillaEntry> vanillaEntries,
            List<ActiveEffect> activeEffects,
            String notice) {}

    public record AlchemyAction(String action, String tab, String targetId, String modifier) {
        public AlchemyAction {
            if (action == null || !VALID_ACTIONS.contains(action)) {
                throw new IllegalArgumentException("Invalid action: " + action);
            }
            tab = tab == null ? "" : tab;
            if (!tab.isEmpty() && !VALID_TABS.contains(tab)) {
                throw new IllegalArgumentException("Invalid tab: " + tab);
            }
            targetId = targetId == null ? "" : targetId;
            if (targetId.length() > MAX_TARGET_ID_LENGTH || !TARGET_ID_PATTERN.matcher(targetId).matches()) {
                throw new IllegalArgumentException("Invalid targetId: " + targetId);
            }
            modifier = (modifier == null || modifier.isEmpty()) ? "NONE" : modifier;
            if (!VALID_MODIFIERS.contains(modifier)) {
                throw new IllegalArgumentException("Invalid modifier: " + modifier);
            }
        }
    }

    public static byte[] encodeSnapshot(AlchemySnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        String json = toJson(snapshot);
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + jsonBytes.length > MAX_S2C_JSON_BYTES) {
            throw new IllegalArgumentException("S2C frame exceeds max bytes: " + (HEADER_BYTES + jsonBytes.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + jsonBytes.length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(S2C_MAGIC);
        buf.put(PROTOCOL_VERSION);
        buf.put(jsonBytes);
        return buf.array();
    }

    public static AlchemySnapshot decodeSnapshot(byte[] bytes) {
        String json = unwrapFrame(bytes, S2C_MAGIC, MAX_S2C_JSON_BYTES);
        Map<String, Object> root = asObject(new JsonParser(json).parse(), "root");
        List<FuguEntry> fuguList = new ArrayList<>();
        for (Object item : asArray(root.get("fuguEntries"), "fuguEntries")) {
            Map<String, Object> m = asObject(item, "fuguEntry");
            fuguList.add(new FuguEntry(
                    reqStr(m, "id"),
                    reqStr(m, "nameJa"),
                    reqStr(m, "shortNameJa"),
                    reqStr(m, "summaryJa"),
                    reqStr(m, "detailJa"),
                    reqInt(m, "durationSec"),
                    reqInt(m, "concentratedSec"),
                    reqLong(m, "shopPrice"),
                    reqInt(m, "liquidRgb"),
                    reqBool(m, "discovered"),
                    reqInt(m, "brewCount"),
                    reqBool(m, "isNew"),
                    strList(m.get("ingredients")),
                    strList(m.get("ingredientNamesJa")),
                    reqBool(m, "hasAllIngredients")));
        }
        List<VanillaEntry> vanillaList = new ArrayList<>();
        for (Object item : asArray(root.get("vanillaEntries"), "vanillaEntries")) {
            Map<String, Object> m = asObject(item, "vanillaEntry");
            vanillaList.add(new VanillaEntry(
                    reqStr(m, "id"),
                    reqStr(m, "nameJa"),
                    reqStr(m, "summaryJa"),
                    reqInt(m, "liquidRgb"),
                    strList(m.get("ingredients")),
                    strList(m.get("ingredientNamesJa")),
                    reqStr(m, "modifiersJa"),
                    reqBool(m, "hasAllIngredients")));
        }
        List<ActiveEffect> activeList = new ArrayList<>();
        for (Object item : asArray(root.get("activeEffects"), "activeEffects")) {
            Map<String, Object> m = asObject(item, "activeEffect");
            activeList.add(new ActiveEffect(
                    reqStr(m, "id"),
                    reqStr(m, "nameJa"),
                    reqInt(m, "remainingSec"),
                    reqInt(m, "totalSec"),
                    reqInt(m, "liquidRgb")));
        }
        return new AlchemySnapshot(
                reqBool(root, "open"),
                reqLong(root, "seq"),
                reqStr(root, "tab"),
                reqStr(root, "selectedId"),
                reqInt(root, "rankLevel"),
                reqStr(root, "rankTitleJa"),
                reqInt(root, "xp"),
                reqInt(root, "nextRankXp"),
                reqInt(root, "concentrateChancePct"),
                reqInt(root, "discoveredCount"),
                reqInt(root, "totalFuguCount"),
                reqBool(root, "masterTitleUnlocked"),
                reqBool(root, "completionRewardClaimed"),
                reqBool(root, "minigameEnabled"),
                reqInt(root, "bottleCount"),
                reqBool(root, "hasNearbyCauldron"),
                reqStr(root, "cauldronSummary"),
                strList(root.get("cauldronIngredients")),
                reqBool(root, "cauldronStirring"),
                reqStr(root, "cauldronPreviewName"),
                reqInt(root, "cauldronPreviewRgb"),
                List.copyOf(fuguList),
                List.copyOf(vanillaList),
                List.copyOf(activeList),
                reqStr(root, "notice"));
    }

    public static byte[] encodeAction(AlchemyAction action) {
        Objects.requireNonNull(action, "action");
        StringBuilder sb = new StringBuilder(160);
        sb.append('{');
        fieldStr(sb, "action", action.action(), true);
        fieldStr(sb, "tab", action.tab(), false);
        fieldStr(sb, "targetId", action.targetId(), false);
        fieldStr(sb, "modifier", action.modifier(), false);
        sb.append('}');
        byte[] jsonBytes = sb.toString().getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + jsonBytes.length > MAX_C2S_JSON_BYTES) {
            throw new IllegalArgumentException("C2S frame exceeds max bytes: " + (HEADER_BYTES + jsonBytes.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + jsonBytes.length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(C2S_MAGIC);
        buf.put(PROTOCOL_VERSION);
        buf.put(jsonBytes);
        return buf.array();
    }

    public static AlchemyAction decodeAction(byte[] bytes) {
        String json = unwrapFrame(bytes, C2S_MAGIC, MAX_C2S_JSON_BYTES);
        Map<String, Object> root = asObject(new JsonParser(json).parse(), "root");
        String action = optStr(root, "action");
        String tab = optStr(root, "tab");
        String targetId = optStr(root, "targetId");
        String modifier = optStr(root, "modifier");
        return new AlchemyAction(action, tab, targetId, modifier);
    }

    private static String unwrapFrame(byte[] bytes, int expectedMagic, int maxJsonBytes) {
        if (bytes == null || bytes.length <= HEADER_BYTES) {
            throw new IllegalArgumentException("Packet too short");
        }
        if (bytes.length > maxJsonBytes) {
            throw new IllegalArgumentException("Packet frame exceeds limit: " + bytes.length);
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("Bad magic: 0x" + Integer.toHexString(magic));
        }
        byte version = buf.get();
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("Unsupported version: " + version);
        }
        return decodeUtf8Strict(bytes, HEADER_BYTES, bytes.length - HEADER_BYTES);
    }

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded = StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("Invalid UTF-8 payload", ex);
        }
    }

    static String toJson(AlchemySnapshot s) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append('{');
        fieldBool(sb, "open", s.open(), true);
        fieldLong(sb, "seq", s.seq(), false);
        fieldStr(sb, "tab", s.tab(), false);
        fieldStr(sb, "selectedId", s.selectedId(), false);
        fieldInt(sb, "rankLevel", s.rankLevel(), false);
        fieldStr(sb, "rankTitleJa", s.rankTitleJa(), false);
        fieldInt(sb, "xp", s.xp(), false);
        fieldInt(sb, "nextRankXp", s.nextRankXp(), false);
        fieldInt(sb, "concentrateChancePct", s.concentrateChancePct(), false);
        fieldInt(sb, "discoveredCount", s.discoveredCount(), false);
        fieldInt(sb, "totalFuguCount", s.totalFuguCount(), false);
        fieldBool(sb, "masterTitleUnlocked", s.masterTitleUnlocked(), false);
        fieldBool(sb, "completionRewardClaimed", s.completionRewardClaimed(), false);
        fieldBool(sb, "minigameEnabled", s.minigameEnabled(), false);
        fieldInt(sb, "bottleCount", s.bottleCount(), false);
        fieldBool(sb, "hasNearbyCauldron", s.hasNearbyCauldron(), false);
        fieldStr(sb, "cauldronSummary", s.cauldronSummary(), false);
        fieldStrList(sb, "cauldronIngredients", s.cauldronIngredients(), false);
        fieldBool(sb, "cauldronStirring", s.cauldronStirring(), false);
        fieldStr(sb, "cauldronPreviewName", s.cauldronPreviewName(), false);
        fieldInt(sb, "cauldronPreviewRgb", s.cauldronPreviewRgb(), false);

        sb.append(",\"fuguEntries\":[");
        List<FuguEntry> fugus = s.fuguEntries() == null ? List.of() : s.fuguEntries();
        for (int i = 0; i < fugus.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            FuguEntry e = fugus.get(i);
            sb.append('{');
            fieldStr(sb, "id", e.id(), true);
            fieldStr(sb, "nameJa", e.nameJa(), false);
            fieldStr(sb, "shortNameJa", e.shortNameJa(), false);
            fieldStr(sb, "summaryJa", e.summaryJa(), false);
            fieldStr(sb, "detailJa", e.detailJa(), false);
            fieldInt(sb, "durationSec", e.durationSec(), false);
            fieldInt(sb, "concentratedSec", e.concentratedSec(), false);
            long clampedPrice = Math.max(0L, Math.min(Integer.MAX_VALUE, e.shopPrice()));
            fieldLong(sb, "shopPrice", clampedPrice, false);
            fieldInt(sb, "liquidRgb", e.liquidRgb(), false);
            fieldBool(sb, "discovered", e.discovered(), false);
            fieldInt(sb, "brewCount", e.brewCount(), false);
            fieldBool(sb, "isNew", e.isNew(), false);
            fieldStrList(sb, "ingredients", e.ingredients(), false);
            fieldStrList(sb, "ingredientNamesJa", e.ingredientNamesJa(), false);
            fieldBool(sb, "hasAllIngredients", e.hasAllIngredients(), false);
            sb.append('}');
        }
        sb.append(']');

        sb.append(",\"vanillaEntries\":[");
        List<VanillaEntry> vanillas = s.vanillaEntries() == null ? List.of() : s.vanillaEntries();
        for (int i = 0; i < vanillas.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            VanillaEntry e = vanillas.get(i);
            sb.append('{');
            fieldStr(sb, "id", e.id(), true);
            fieldStr(sb, "nameJa", e.nameJa(), false);
            fieldStr(sb, "summaryJa", e.summaryJa(), false);
            fieldInt(sb, "liquidRgb", e.liquidRgb(), false);
            fieldStrList(sb, "ingredients", e.ingredients(), false);
            fieldStrList(sb, "ingredientNamesJa", e.ingredientNamesJa(), false);
            fieldStr(sb, "modifiersJa", e.modifiersJa(), false);
            fieldBool(sb, "hasAllIngredients", e.hasAllIngredients(), false);
            sb.append('}');
        }
        sb.append(']');

        sb.append(",\"activeEffects\":[");
        List<ActiveEffect> actives = s.activeEffects() == null ? List.of() : s.activeEffects();
        for (int i = 0; i < actives.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            ActiveEffect e = actives.get(i);
            sb.append('{');
            fieldStr(sb, "id", e.id(), true);
            fieldStr(sb, "nameJa", e.nameJa(), false);
            fieldInt(sb, "remainingSec", e.remainingSec(), false);
            fieldInt(sb, "totalSec", e.totalSec(), false);
            fieldInt(sb, "liquidRgb", e.liquidRgb(), false);
            sb.append('}');
        }
        sb.append(']');

        fieldStr(sb, "notice", s.notice(), false);
        sb.append('}');
        return sb.toString();
    }

    private static void fieldStr(StringBuilder sb, String key, String value, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, key);
        sb.append(':');
        appendJsonString(sb, value == null ? "" : value);
    }

    private static void fieldInt(StringBuilder sb, String key, int value, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, key);
        sb.append(':').append(value);
    }

    private static void fieldLong(StringBuilder sb, String key, long value, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, key);
        sb.append(':').append(value);
    }

    private static void fieldBool(StringBuilder sb, String key, boolean value, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, key);
        sb.append(':').append(value);
    }

    private static void fieldStrList(StringBuilder sb, String key, List<String> list, boolean first) {
        if (!first) {
            sb.append(',');
        }
        appendJsonString(sb, key);
        sb.append(':').append('[');
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendJsonString(sb, list.get(i) == null ? "" : list.get(i));
            }
        }
        sb.append(']');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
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

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asObject(Object val, String name) {
        if (!(val instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Expected object for " + name);
        }
        return (Map<String, Object>) map;
    }

    private static List<?> asArray(Object val, String name) {
        if (!(val instanceof List<?> list)) {
            throw new IllegalArgumentException("Expected array for " + name);
        }
        return list;
    }

    private static List<String> strList(Object val) {
        if (val == null) {
            return List.of();
        }
        List<?> raw = asArray(val, "stringList");
        ArrayList<String> out = new ArrayList<>(raw.size());
        for (Object item : raw) {
            if (!(item instanceof String s)) {
                throw new IllegalArgumentException("Expected string element");
            }
            out.add(s);
        }
        return List.copyOf(out);
    }

    private static String reqStr(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof String s)) {
            throw new IllegalArgumentException("Missing or non-string field: " + key);
        }
        return s;
    }

    private static String optStr(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (val == null) {
            return null;
        }
        if (!(val instanceof String s)) {
            throw new IllegalArgumentException("Non-string field: " + key);
        }
        return s;
    }

    private static int reqInt(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof Number n)) {
            throw new IllegalArgumentException("Missing or non-number field: " + key);
        }
        return n.intValue();
    }

    private static long reqLong(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof Number n)) {
            throw new IllegalArgumentException("Missing or non-number field: " + key);
        }
        return n.longValue();
    }

    private static boolean reqBool(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (!(val instanceof Boolean b)) {
            throw new IllegalArgumentException("Missing or non-boolean field: " + key);
        }
        return b;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 16;
        private final String input;
        private int pos;

        JsonParser(String input) {
            this.input = input == null ? "" : input;
        }

        Object parse() {
            skipWs();
            Object val = parseValue(0);
            skipWs();
            if (pos != input.length()) {
                throw new IllegalArgumentException("Trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting too deep");
            }
            skipWs();
            if (pos >= input.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("Unexpected char '" + c + "' at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            expect('{');
            LinkedHashMap<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWs();
                String key = parseString();
                skipWs();
                expect(':');
                Object val = parseValue(depth);
                map.put(key, val);
                skipWs();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("Expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray(int depth) {
            expect('[');
            ArrayList<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWs();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("Expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= input.length()) {
                        throw new IllegalArgumentException("Incomplete escape");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > input.length()) {
                                throw new IllegalArgumentException("Incomplete unicode escape");
                            }
                            String hex = input.substring(pos, pos + 4);
                            for (int h = 0; h < 4; h++) {
                                char hc = hex.charAt(h);
                                boolean hexDigit = (hc >= '0' && hc <= '9')
                                        || (hc >= 'a' && hc <= 'f')
                                        || (hc >= 'A' && hc <= 'F');
                                if (!hexDigit) {
                                    throw new IllegalArgumentException("Invalid unicode escape: " + hex);
                                }
                            }
                            sb.append((char) Integer.parseInt(hex, 16));
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Bad escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("Unescaped control character in JSON string");
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Boolean parseBoolean() {
            if (input.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (input.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Invalid boolean at " + pos);
        }

        private Object parseNull() {
            if (input.startsWith("null", pos)) {
                pos += 4;
                return null;
            }
            throw new IllegalArgumentException("Invalid null at " + pos);
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) {
                pos++;
            }
            boolean isFloat = false;
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c >= '0' && c <= '9') {
                    pos++;
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    isFloat = true;
                    pos++;
                } else {
                    break;
                }
            }
            String raw = input.substring(start, pos);
            try {
                return isFloat ? Double.parseDouble(raw) : Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("Invalid number: " + raw, ex);
            }
        }

        private void skipWs() {
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char c) {
            return pos < input.length() && input.charAt(pos) == c;
        }

        private void expect(char expected) {
            if (pos >= input.length() || input.charAt(pos) != expected) {
                throw new IllegalArgumentException("Expected '" + expected + "' at " + pos);
            }
            pos++;
        }
    }
}
