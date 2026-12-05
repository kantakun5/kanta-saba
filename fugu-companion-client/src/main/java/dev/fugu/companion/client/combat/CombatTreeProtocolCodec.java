package dev.fugu.companion.client.combat;

import java.nio.ByteBuffer;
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
 * Binary framing and zero-dependency JSON codec for {@code fugu:combat_tree_s2c} ({@code FCT1})
 * and {@code fugu:combat_tree_c2s} ({@code FCR1}).
 */
public final class CombatTreeProtocolCodec {
    public static final String CHANNEL_TREE_S2C = "fugu:combat_tree_s2c";
    public static final int MAGIC_S2C = 0x46435431; // FCT1
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_S2C_JSON_BYTES = 262_144;

    public static final String CHANNEL_TREE_C2S = "fugu:combat_tree_c2s";
    public static final int MAGIC_C2S = 0x46435231; // FCR1
    public static final int MAX_C2S_ACTION_BYTES = 256;

    private static final int S2C_HEADER_BYTES = 10; // 4B magic + 2B uint16 ver + 4B int32 len
    private static final int C2S_HEADER_BYTES = 8; // 4B magic + 2B uint16 ver + 2B uint16 len

    private static final Set<String> ALLOWED_VIEWS =
            Set.of(
                    "combat",
                    "life",
                    "global",
                    "hunter",
                    "warrior",
                    "mage",
                    "assassin",
                    "priest",
                    "necromancer");
    private static final Set<String> ALLOWED_JOBS =
            Set.of("hunter", "warrior", "mage", "assassin", "priest", "necromancer");
    private static final Pattern NODE_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_]{1,64}$");

    private CombatTreeProtocolCodec() {}

    /** Immutable view of a single rune node in the radial tree. */
    public record TreeNodeView(
            String id,
            String tree,
            String pool,
            String branch,
            String color,
            String tier,
            String name,
            String benefit,
            String drawback,
            String synergy,
            int cost,
            int x,
            int y,
            List<String> req,
            String excl,
            boolean unlocked,
            boolean equipped,
            boolean unlockable,
            String reason) {

        public TreeNodeView {
            id = nonNull(id);
            tree = nonNull(tree);
            pool = nonNull(pool);
            branch = nonNull(branch);
            color = nonNull(color);
            tier = nonNull(tier);
            name = nonNull(name);
            benefit = nonNull(benefit);
            drawback = nonNull(drawback);
            synergy = nonNull(synergy);
            req = req == null ? List.of() : req.stream().filter(Objects::nonNull).toList();
            excl = nonNull(excl);
            reason = nonNull(reason);
        }
    }

    /** Immutable snapshot decoded from {@code fugu:combat_tree_s2c}. */
    public record TreeSnapshot(
            int v,
            boolean open,
            String view,
            String activeJob,
            String activeJobDisplay,
            boolean inCombat,
            int combatSp,
            int combatSpTotal,
            long combatXp,
            int lifeSp,
            int lifeSpTotal,
            long lifeXp,
            int jobSp,
            int jobSpTotal,
            long jobXp,
            String notice,
            List<String> summaryLines,
            List<TreeNodeView> nodes) {

        public static final TreeSnapshot EMPTY =
                new TreeSnapshot(
                        PROTOCOL_VERSION,
                        false,
                        "",
                        "",
                        "",
                        false,
                        0,
                        0,
                        0L,
                        0,
                        0,
                        0L,
                        0,
                        0,
                        0L,
                        "",
                        List.of(),
                        List.of());

        public TreeSnapshot {
            view = nonNull(view);
            activeJob = nonNull(activeJob);
            activeJobDisplay = nonNull(activeJobDisplay);
            notice = nonNull(notice);
            summaryLines =
                    summaryLines == null
                            ? List.of()
                            : summaryLines.stream().filter(Objects::nonNull).toList();
            nodes = nodes == null ? List.of() : nodes.stream().filter(Objects::nonNull).toList();
        }
    }

    /** Validates whether a C2S rune tree action conforms to the wire protocol. */
    public static boolean isValidAction(String action) {
        if (action == null || action.isEmpty()) {
            return false;
        }
        if (action.getBytes(StandardCharsets.UTF_8).length > MAX_C2S_ACTION_BYTES) {
            return false;
        }
        if (action.equals("OPEN") || action.equals("CLOSE") || action.equals("REFRESH")) {
            return true;
        }
        if (action.startsWith("OPEN:")) {
            String target = action.substring(5);
            return target.equals("job") || ALLOWED_VIEWS.contains(target);
        }
        if (action.startsWith("VIEW:")) {
            return ALLOWED_VIEWS.contains(action.substring(5));
        }
        if (action.startsWith("UNLOCK:") || action.startsWith("TOGGLE:")) {
            return NODE_ID_PATTERN.matcher(action.substring(7)).matches();
        }
        if (action.equals("RESPEC:combat") || action.equals("RESPEC:life") || action.equals("RESPEC:job")) {
            return true;
        }
        if (action.startsWith("RESPEC:job:")) {
            return ALLOWED_JOBS.contains(action.substring(11));
        }
        return false;
    }

    public static byte[] encodeActionC2S(String action) {
        if (!isValidAction(action)) {
            throw new IllegalArgumentException("invalid combat_tree_c2s action: " + action);
        }
        byte[] utf8 = action.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > MAX_C2S_ACTION_BYTES) {
            throw new IllegalArgumentException(
                    "action UTF-8 length out of range (1.." + MAX_C2S_ACTION_BYTES + "): " + utf8.length);
        }
        ByteBuffer buf = ByteBuffer.allocate(C2S_HEADER_BYTES + utf8.length);
        buf.putInt(MAGIC_C2S);
        buf.putShort((short) PROTOCOL_VERSION);
        buf.putShort((short) utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static String decodeActionC2S(byte[] payload) {
        if (payload == null || payload.length < C2S_HEADER_BYTES) {
            throw new IllegalArgumentException("combat_tree_c2s payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != MAGIC_C2S) {
            throw new IllegalArgumentException("unexpected combat_tree_c2s magic: 0x" + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported combat_tree_c2s version: " + version);
        }
        int len = Short.toUnsignedInt(buf.getShort());
        if (len < 1 || len > MAX_C2S_ACTION_BYTES) {
            throw new IllegalArgumentException("invalid combat_tree_c2s length: " + len);
        }
        if (buf.remaining() != len) {
            throw new IllegalArgumentException(
                    "combat_tree_c2s length mismatch: header=" + len + " actual=" + buf.remaining());
        }
        String action = decodeUtf8Strict(payload, C2S_HEADER_BYTES, len);
        if (!isValidAction(action)) {
            throw new IllegalArgumentException("invalid combat_tree_c2s action: " + action);
        }
        return action;
    }

    public static byte[] encodeSnapshotS2C(TreeSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        return encodeSnapshotJsonS2C(toJson(snapshot));
    }

    public static byte[] encodeSnapshotJsonS2C(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("json must not be blank");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_S2C_JSON_BYTES) {
            throw new IllegalArgumentException(
                    "combat_tree_s2c json exceeds " + MAX_S2C_JSON_BYTES + " bytes: " + utf8.length);
        }
        ByteBuffer buf = ByteBuffer.allocate(S2C_HEADER_BYTES + utf8.length);
        buf.putInt(MAGIC_S2C);
        buf.putShort((short) PROTOCOL_VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static TreeSnapshot decodeSnapshotS2C(byte[] payload) {
        if (payload == null || payload.length < S2C_HEADER_BYTES) {
            throw new IllegalArgumentException("combat_tree_s2c payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != MAGIC_S2C) {
            throw new IllegalArgumentException("unexpected combat_tree_s2c magic: 0x" + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported combat_tree_s2c version: " + version);
        }
        int len = buf.getInt();
        if (len <= 0 || len > MAX_S2C_JSON_BYTES) {
            throw new IllegalArgumentException("invalid combat_tree_s2c length: " + len);
        }
        if (buf.remaining() != len) {
            throw new IllegalArgumentException(
                    "combat_tree_s2c length mismatch: header=" + len + " actual=" + buf.remaining());
        }
        String json = decodeUtf8Strict(payload, S2C_HEADER_BYTES, len);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("combat_tree_s2c root JSON must be an object");
        }
        return toSnapshot(rawMap);
    }

    /** Safely parses a {@code #RRGGBB} or {@code RRGGBB} hex string into a 24-bit RGB int. */
    public static int parseHexRgb(String hex, int fallback) {
        if (hex == null) {
            return fallback;
        }
        String s = hex.trim();
        if (s.startsWith("#")) {
            s = s.substring(1);
        } else if (s.startsWith("0x") || s.startsWith("0X")) {
            s = s.substring(2);
        }
        if (s.length() != 6) {
            return fallback;
        }
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(i);
            boolean isHex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!isHex) {
                return fallback;
            }
        }
        return Integer.parseInt(s, 16) & 0xFFFFFF;
    }

    private static String toJson(TreeSnapshot s) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append('{');
        appendField(sb, "v", s.v(), true);
        appendField(sb, "open", s.open(), false);
        appendField(sb, "view", s.view(), false);
        appendField(sb, "activeJob", s.activeJob(), false);
        appendField(sb, "activeJobDisplay", s.activeJobDisplay(), false);
        appendField(sb, "inCombat", s.inCombat(), false);
        appendField(sb, "combatSp", s.combatSp(), false);
        appendField(sb, "combatSpTotal", s.combatSpTotal(), false);
        appendField(sb, "combatXp", s.combatXp(), false);
        appendField(sb, "lifeSp", s.lifeSp(), false);
        appendField(sb, "lifeSpTotal", s.lifeSpTotal(), false);
        appendField(sb, "lifeXp", s.lifeXp(), false);
        appendField(sb, "jobSp", s.jobSp(), false);
        appendField(sb, "jobSpTotal", s.jobSpTotal(), false);
        appendField(sb, "jobXp", s.jobXp(), false);
        appendField(sb, "notice", s.notice(), false);
        appendStringArray(sb, "summary", s.summaryLines());
        sb.append(",\"nodes\":[");
        List<TreeNodeView> nodes = s.nodes();
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendNode(sb, nodes.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendNode(StringBuilder sb, TreeNodeView n) {
        sb.append('{');
        appendField(sb, "id", n.id(), true);
        appendField(sb, "tree", n.tree(), false);
        appendField(sb, "pool", n.pool(), false);
        appendField(sb, "branch", n.branch(), false);
        appendField(sb, "color", n.color(), false);
        appendField(sb, "tier", n.tier(), false);
        appendField(sb, "name", n.name(), false);
        appendField(sb, "benefit", n.benefit(), false);
        appendField(sb, "drawback", n.drawback(), false);
        appendField(sb, "synergy", n.synergy(), false);
        appendField(sb, "cost", n.cost(), false);
        appendField(sb, "x", n.x(), false);
        appendField(sb, "y", n.y(), false);
        appendStringArray(sb, "req", n.req());
        appendField(sb, "excl", n.excl(), false);
        appendField(sb, "unlocked", n.unlocked(), false);
        appendField(sb, "equipped", n.equipped(), false);
        appendField(sb, "unlockable", n.unlockable(), false);
        appendField(sb, "reason", n.reason(), false);
        sb.append('}');
    }

    private static void appendStringArray(StringBuilder sb, String key, List<String> items) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendJsonString(sb, items.get(i));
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
        if (!first) {
            sb.append(',');
        }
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

    private static TreeSnapshot toSnapshot(Map<?, ?> root) {
        List<TreeNodeView> nodes = new ArrayList<>();
        Object rawNodes = root.get("nodes");
        if (rawNodes instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> nodeMap) {
                    nodes.add(toNode(nodeMap));
                }
            }
        }
        return new TreeSnapshot(
                asInt(root.get("v"), PROTOCOL_VERSION),
                asBoolean(root.get("open"), false),
                asString(root.get("view")),
                asString(root.get("activeJob")),
                asString(root.get("activeJobDisplay")),
                asBoolean(root.get("inCombat"), false),
                asInt(root.get("combatSp"), 0),
                asInt(root.get("combatSpTotal"), 0),
                asLong(root.get("combatXp"), 0L),
                asInt(root.get("lifeSp"), 0),
                asInt(root.get("lifeSpTotal"), 0),
                asLong(root.get("lifeXp"), 0L),
                asInt(root.get("jobSp"), 0),
                asInt(root.get("jobSpTotal"), 0),
                asLong(root.get("jobXp"), 0L),
                asString(root.get("notice")),
                parseStringList(root.get("summary")),
                nodes);
    }

    private static TreeNodeView toNode(Map<?, ?> m) {
        boolean unlocked = asBoolean(m.get("unlocked"), false);
        boolean equipped = asBoolean(m.get("equipped"), unlocked);
        return new TreeNodeView(
                asString(m.get("id")),
                asString(m.get("tree")),
                asString(m.get("pool")),
                asString(m.get("branch")),
                asString(m.get("color")),
                asString(m.get("tier")),
                asString(m.get("name")),
                asString(m.get("benefit")),
                asString(m.get("drawback")),
                asString(m.get("synergy")),
                asInt(m.get("cost"), 0),
                asInt(m.get("x"), 0),
                asInt(m.get("y"), 0),
                parseStringList(m.get("req")),
                asString(m.get("excl")),
                unlocked,
                equipped,
                asBoolean(m.get("unlockable"), false),
                asString(m.get("reason")));
    }

    private static List<String> parseStringList(Object raw) {
        List<String> out = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof String s) {
                    out.add(s);
                }
            }
        }
        return out;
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

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : "";
    }

    private static int asInt(Object value, int fallback) {
        return value instanceof Number n ? n.intValue() : fallback;
    }

    private static long asLong(Object value, long fallback) {
        return value instanceof Number n ? n.longValue() : fallback;
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

    /** Bounded recursive-descent JSON parser with zero external dependencies. */
    private static final class JsonParser {
        private static final int MAX_DEPTH = 32;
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
            pos++; // '{'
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
            pos++; // '['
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
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException ex) {
                                throw new IllegalArgumentException("invalid \\u escape: " + hex, ex);
                            }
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
            if (peek('-')) {
                pos++;
            }
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            boolean isFloat = false;
            if (peek('.')) {
                isFloat = true;
                pos++;
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid fraction at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (peek('e') || peek('E')) {
                isFloat = true;
                pos++;
                if (peek('+') || peek('-')) {
                    pos++;
                }
                if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                    throw new IllegalArgumentException("invalid exponent at " + pos);
                }
                while (pos < src.length() && isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            try {
                if (!isFloat) {
                    return Long.parseLong(raw);
                }
                return Double.parseDouble(raw);
            } catch (NumberFormatException ex) {
                try {
                    return Double.parseDouble(raw);
                } catch (NumberFormatException ex2) {
                    throw new IllegalArgumentException("invalid number: " + raw, ex2);
                }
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
