package dev.fugu.gacha;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Bidirectional binary framing + UTF-8 JSON codec for Fugu Gacha Reborn Companion UI:
 * <ul>
 *   <li>S2C {@code fugu:gacha_s2c} (4B magic {@code FGC1} + 1B version 1 + UTF-8 JSON)
 *   <li>C2S {@code fugu:gacha_c2s} (4B magic {@code FGK1} + 1B version 1 + UTF-8 JSON)
 * </ul>
 */
public final class GachaWireCodec {
    public static final String S2C_CHANNEL = "fugu:gacha_s2c";
    public static final String C2S_CHANNEL = "fugu:gacha_c2s";
    public static final int MAGIC_S2C = 0x46474331; // FGC1
    public static final int MAGIC_C2S = 0x46474B31; // FGK1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;

    public static final int MAX_TICKETS = 16;
    public static final int MAX_REEL_STRIP = 16;
    public static final int MAX_OUTCOMES = 16;
    public static final int MAX_BATCH_COUNT = 10;
    public static final int MAX_RARITY_CHARS = 32;
    public static final int MAX_TEXT_CHARS = 256;

    public static final Set<String> VALID_ACTION_TYPES =
            Set.of(
                    "OPEN",
                    "SELECT_RARITY",
                    "PULL_COIN",
                    "OPEN_TICKET",
                    "OPEN_MULTI",
                    "BUY_TICKET",
                    "CLAIM",
                    "RESUME",
                    "CLASSIC",
                    "CLOSE",
                    "REROLL_ITEM",
                    "REROLL_ENCHANT",
                    "REROLL_LEVEL",
                    "REROLL_FULL");

    private GachaWireCodec() {}

    public record TicketStock(String rarity, String labelJa, int count, int colorRgb) {
        public TicketStock {
            rarity = safeStr(rarity, MAX_RARITY_CHARS);
            labelJa = safeStr(labelJa, 64);
            count = Math.max(0, count);
        }
    }

    public record PullOutcome(
            String material,
            String itemNameJa,
            String enchantNameJa,
            int enchantLevel,
            String tier,
            String ticketRarity,
            boolean pity,
            boolean freeSpin,
            boolean gokujoWin,
            String gokujoPrizeName) {
        public PullOutcome {
            material = safeStr(material, 64);
            itemNameJa = safeStr(itemNameJa, 96);
            enchantNameJa = safeStr(enchantNameJa, 96);
            enchantLevel = Math.max(0, enchantLevel);
            tier = safeStr(tier, 32);
            ticketRarity = safeStr(ticketRarity, MAX_RARITY_CHARS);
            gokujoPrizeName = safeStr(gokujoPrizeName, 128);
        }
    }

    public record GachaSnapshot(
            boolean open,
            long seq,
            long eventId,
            long balanceMinor,
            int scale,
            long pullCostMinor,
            long ticketCostMinor,
            int pityCount,
            int pityThreshold,
            int dailyBought,
            int dailyCap,
            int pendingCount,
            boolean hasResumeSession,
            boolean inFlight,
            List<TicketStock> tickets,
            String selectedRarity,
            String animPhase,
            String showcaseTier,
            boolean fakeoutUpgrade,
            boolean pityTriggered,
            boolean freeSpinTriggered,
            List<String> reelStripMaterials,
            List<PullOutcome> outcomes,
            boolean canReroll,
            long rerollItemCostMinor,
            long rerollEnchantCostMinor,
            long rerollLevelCostMinor,
            String notice) {
        public GachaSnapshot {
            tickets = copyCapped(tickets, MAX_TICKETS);
            selectedRarity = safeStr(selectedRarity, MAX_RARITY_CHARS);
            animPhase = safeStr(animPhase, 32);
            showcaseTier = safeStr(showcaseTier, 32);
            reelStripMaterials = copyCappedStrings(reelStripMaterials, MAX_REEL_STRIP, 64);
            outcomes = copyCapped(outcomes, MAX_OUTCOMES);
            notice = safeStr(notice, MAX_TEXT_CHARS);
        }
    }

    public record GachaAction(String type, String rarity, int count) {
        public GachaAction {
            type = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
            rarity = rarity == null ? "" : rarity.trim().toUpperCase(Locale.ROOT);
        }

        public boolean isValid() {
            if (!VALID_ACTION_TYPES.contains(type)) {
                return false;
            }
            if (rarity.length() > MAX_RARITY_CHARS) {
                return false;
            }
            if (count < 0 || count > 64) {
                return false;
            }
            return switch (type) {
                case "SELECT_RARITY" -> !rarity.isEmpty();
                case "OPEN_MULTI" -> count <= MAX_BATCH_COUNT;
                case "BUY_TICKET" -> count == 0 || count <= GachaPullService.TICKET_SHOP_DAILY_CAP;
                default -> true;
            };
        }
    }

    public static byte[] encodeSnapshotS2C(GachaSnapshot s) {
        Objects.requireNonNull(s, "snapshot");
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "seq", s.seq(), false);
        appendField(sb, "eventId", s.eventId(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "scale", s.scale(), false);
        appendField(sb, "pullCostMinor", s.pullCostMinor(), false);
        appendField(sb, "ticketCostMinor", s.ticketCostMinor(), false);
        appendField(sb, "pityCount", s.pityCount(), false);
        appendField(sb, "pityThreshold", s.pityThreshold(), false);
        appendField(sb, "dailyBought", s.dailyBought(), false);
        appendField(sb, "dailyCap", s.dailyCap(), false);
        appendField(sb, "pendingCount", s.pendingCount(), false);
        appendField(sb, "hasResumeSession", s.hasResumeSession(), false);
        appendField(sb, "inFlight", s.inFlight(), false);

        sb.append(",\"tickets\":[");
        for (int i = 0; i < s.tickets().size(); i++) {
            if (i > 0) sb.append(',');
            TicketStock t = s.tickets().get(i);
            sb.append('{');
            appendField(sb, "rarity", t.rarity(), true);
            appendField(sb, "labelJa", t.labelJa(), false);
            appendField(sb, "count", t.count(), false);
            appendField(sb, "colorRgb", t.colorRgb(), false);
            sb.append('}');
        }
        sb.append(']');

        appendField(sb, "selectedRarity", s.selectedRarity(), false);
        appendField(sb, "animPhase", s.animPhase(), false);
        appendField(sb, "showcaseTier", s.showcaseTier(), false);
        appendField(sb, "fakeoutUpgrade", s.fakeoutUpgrade(), false);
        appendField(sb, "pityTriggered", s.pityTriggered(), false);
        appendField(sb, "freeSpinTriggered", s.freeSpinTriggered(), false);
        appendStringArray(sb, "reelStripMaterials", s.reelStripMaterials());

        sb.append(",\"outcomes\":[");
        for (int i = 0; i < s.outcomes().size(); i++) {
            if (i > 0) sb.append(',');
            PullOutcome o = s.outcomes().get(i);
            sb.append('{');
            appendField(sb, "material", o.material(), true);
            appendField(sb, "itemNameJa", o.itemNameJa(), false);
            appendField(sb, "enchantNameJa", o.enchantNameJa(), false);
            appendField(sb, "enchantLevel", o.enchantLevel(), false);
            appendField(sb, "tier", o.tier(), false);
            appendField(sb, "ticketRarity", o.ticketRarity(), false);
            appendField(sb, "pity", o.pity(), false);
            appendField(sb, "freeSpin", o.freeSpin(), false);
            appendField(sb, "gokujoWin", o.gokujoWin(), false);
            appendField(sb, "gokujoPrizeName", o.gokujoPrizeName(), false);
            sb.append('}');
        }
        sb.append(']');

        appendField(sb, "canReroll", s.canReroll(), false);
        appendField(sb, "rerollItemCostMinor", s.rerollItemCostMinor(), false);
        appendField(sb, "rerollEnchantCostMinor", s.rerollEnchantCostMinor(), false);
        appendField(sb, "rerollLevelCostMinor", s.rerollLevelCostMinor(), false);
        appendField(sb, "notice", s.notice(), false);
        sb.append('}');
        return frame(MAGIC_S2C, sb.toString(), MAX_S2C_BYTES, "gacha_s2c");
    }

    public static GachaSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "gacha_s2c");
        List<TicketStock> tickets = parseTickets(map.get("tickets"));
        List<String> reelStrip = parseStringList(map.get("reelStripMaterials"), MAX_REEL_STRIP, 64);
        List<PullOutcome> outcomes = parseOutcomes(map.get("outcomes"));
        return new GachaSnapshot(
                asBoolean(map.get("open"), false),
                asLong(map.get("seq"), 0L),
                asLong(map.get("eventId"), 0L),
                asLong(map.get("balanceMinor"), 0L),
                asInt(map.get("scale"), 2),
                asLong(map.get("pullCostMinor"), 0L),
                asLong(map.get("ticketCostMinor"), 0L),
                asInt(map.get("pityCount"), 0),
                asInt(map.get("pityThreshold"), GachaLevelBands.DEFAULT_PITY_THRESHOLD),
                asInt(map.get("dailyBought"), 0),
                asInt(map.get("dailyCap"), GachaPullService.TICKET_SHOP_DAILY_CAP),
                asInt(map.get("pendingCount"), 0),
                asBoolean(map.get("hasResumeSession"), false),
                asBoolean(map.get("inFlight"), false),
                tickets,
                asString(map.get("selectedRarity")),
                asString(map.get("animPhase")),
                asString(map.get("showcaseTier")),
                asBoolean(map.get("fakeoutUpgrade"), false),
                asBoolean(map.get("pityTriggered"), false),
                asBoolean(map.get("freeSpinTriggered"), false),
                reelStrip,
                outcomes,
                asBoolean(map.get("canReroll"), false),
                asLong(map.get("rerollItemCostMinor"), 0L),
                asLong(map.get("rerollEnchantCostMinor"), 0L),
                asLong(map.get("rerollLevelCostMinor"), 0L),
                asString(map.get("notice")));
    }

    public static byte[] encodeActionC2S(GachaAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid gacha_c2s action: " + action);
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "type", action.type(), true);
        appendField(sb, "rarity", action.rarity(), false);
        appendField(sb, "count", action.count(), false);
        sb.append('}');
        return frame(MAGIC_C2S, sb.toString(), MAX_C2S_BYTES, "gacha_c2s");
    }

    public static GachaAction decodeActionC2S(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "gacha_c2s");
        GachaAction action =
                new GachaAction(
                        asString(map.get("type")),
                        asString(map.get("rarity")),
                        asInt(map.get("count"), 0));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid gacha_c2s action: " + action);
        }
        return action;
    }

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload exceeds " + maxBytes + " bytes: " + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    private static Map<?, ?> parseFrameObject(byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException(
                    "unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return map;
    }

    private static List<TicketStock> parseTickets(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("tickets must be array");
        }
        if (list.size() > MAX_TICKETS) {
            throw new IllegalArgumentException("tickets exceeds max " + MAX_TICKETS);
        }
        List<TicketStock> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("ticket entry must be object");
            }
            out.add(
                    new TicketStock(
                            asString(m.get("rarity")),
                            asString(m.get("labelJa")),
                            asInt(m.get("count"), 0),
                            asInt(m.get("colorRgb"), 0xFFFFFF)));
        }
        return List.copyOf(out);
    }

    private static List<PullOutcome> parseOutcomes(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("outcomes must be array");
        }
        if (list.size() > MAX_OUTCOMES) {
            throw new IllegalArgumentException("outcomes exceeds max " + MAX_OUTCOMES);
        }
        List<PullOutcome> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("outcome entry must be object");
            }
            out.add(
                    new PullOutcome(
                            asString(m.get("material")),
                            asString(m.get("itemNameJa")),
                            asString(m.get("enchantNameJa")),
                            asInt(m.get("enchantLevel"), 0),
                            asString(m.get("tier")),
                            asString(m.get("ticketRarity")),
                            asBoolean(m.get("pity"), false),
                            asBoolean(m.get("freeSpin"), false),
                            asBoolean(m.get("gokujoWin"), false),
                            asString(m.get("gokujoPrizeName"))));
        }
        return List.copyOf(out);
    }

    private static List<String> parseStringList(Object raw, int maxItems, int maxChars) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("expected string array");
        }
        if (list.size() > maxItems) {
            throw new IllegalArgumentException("string array exceeds max " + maxItems);
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            out.add(safeStr(asString(elem), maxChars));
        }
        return List.copyOf(out);
    }

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer decoded =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return decoded.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 payload", ex);
        }
    }

    private static String safeStr(String value, int maxChars) {
        if (value == null) {
            return "";
        }
        return value.length() > maxChars ? value.substring(0, maxChars) : value;
    }

    private static <T> List<T> copyCapped(List<T> items, int max) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        return List.copyOf(items.size() > max ? items.subList(0, max) : items);
    }

    private static List<String> copyCappedStrings(List<String> items, int maxItems, int maxChars) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        int count = Math.min(maxItems, items.size());
        List<String> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(safeStr(items.get(i), maxChars));
        }
        return List.copyOf(out);
    }

    private static String asString(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof String s) {
            return s;
        }
        throw new IllegalArgumentException("expected string, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException("expected boolean, got: " + value);
    }

    private static int asInt(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("integer out of range: " + l);
            }
            return l.intValue();
        }
        if (value instanceof Integer i) {
            return i;
        }
        throw new IllegalArgumentException("expected integer, got: " + value);
    }

    private static long asLong(Object value, long fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Long l) {
            return l;
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        throw new IllegalArgumentException("expected long, got: " + value);
    }

    private static void appendStringArray(StringBuilder sb, String key, List<String> items) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(',');
                appendJsonString(sb, items.get(i));
            }
        }
        sb.append(']');
    }

    private static void appendField(StringBuilder sb, String key, String value, boolean first) {
        appendKey(sb, key, first);
        appendJsonString(sb, value);
    }

    private static void appendField(StringBuilder sb, String key, int value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, long value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendField(StringBuilder sb, String key, boolean value, boolean first) {
        appendKey(sb, key, first);
        sb.append(value);
    }

    private static void appendKey(StringBuilder sb, String key, boolean first) {
        if (!first) sb.append(',');
        appendJsonString(sb, key);
        sb.append(':');
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        String s = value == null ? "" : value;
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
        private static final int MAX_DEPTH = 16;
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseRoot() {
            skipWhitespace();
            Object val = parseValue(0);
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("unexpected trailing JSON content at " + pos);
            }
            return val;
        }

        private Object parseValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting depth exceeds " + MAX_DEPTH);
            }
            skipWhitespace();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject(depth + 1);
                case '[' -> parseArray(depth + 1);
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new IllegalArgumentException("unexpected JSON char '" + c + "' at " + pos);
                }
            };
        }

        private Map<String, Object> parseObject(int depth) {
            pos++;
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected string key at " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object value = parseValue(depth);
                map.put(key, value);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek('}')) {
                    pos++;
                    return map;
                }
                throw new IllegalArgumentException("expected ',' or '}' at " + pos);
            }
        }

        private List<Object> parseArray(int depth) {
            pos++;
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue(depth));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    continue;
                }
                if (peek(']')) {
                    pos++;
                    return list;
                }
                throw new IllegalArgumentException("expected ',' or ']' at " + pos);
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> out.append(esc);
                        case 'b' -> out.append('\b');
                        case 'f' -> out.append('\f');
                        case 'n' -> out.append('\n');
                        case 'r' -> out.append('\r');
                        case 't' -> out.append('\t');
                        case 'u' -> {
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("incomplete \\u escape at " + pos);
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            for (int h = 0; h < 4; h++) {
                                char hc = hex.charAt(h);
                                boolean isHex =
                                        (hc >= '0' && hc <= '9')
                                                || (hc >= 'a' && hc <= 'f')
                                                || (hc >= 'A' && hc <= 'F');
                                if (!isHex) {
                                    throw new IllegalArgumentException("invalid \\u escape: " + hex);
                                }
                            }
                            out.append((char) Integer.parseInt(hex, 16));
                        }
                        default -> throw new IllegalArgumentException("invalid JSON escape: \\" + esc);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in JSON string");
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            String raw = src.substring(start, pos);
            try {
                if (isFloat) {
                    return Double.parseDouble(raw);
                }
                return Long.parseLong(raw);
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("invalid number: " + raw, ex);
            }
        }

        private Object parseLiteral(String expected, Object result) {
            if (!src.startsWith(expected, pos)) {
                throw new IllegalArgumentException("unexpected token at " + pos);
            }
            pos += expected.length();
            return result;
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char ch) {
            return pos < src.length() && src.charAt(pos) == ch;
        }

        private void expect(char ch) {
            if (pos >= src.length() || src.charAt(pos) != ch) {
                throw new IllegalArgumentException("expected '" + ch + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
