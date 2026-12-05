package dev.fugu.combat.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Binary framing + pure-Java JSON codec for Companion radial rune tree channels.
 *
 * <p>S2C {@code fugu:combat_tree_s2c}: 4B magic FCT1 + 2B uint16 v1 + 4B int32 length (<=262144) + UTF-8 JSON.
 * C2S {@code fugu:combat_tree_c2s}: 4B magic FCR1 + 2B uint16 v1 + 2B uint16 length (<=256) + UTF-8 action.
 */
public final class CombatTreeProtocolCodec {
    public static final String CHANNEL_TREE_S2C = "fugu:combat_tree_s2c";
    public static final String CHANNEL_TREE_C2S = "fugu:combat_tree_c2s";

    public static final int MAGIC_S2C = 0x46435431; // FCT1
    public static final int MAGIC_C2S = 0x46435231; // FCR1
    public static final int VERSION = 1;
    public static final int MAX_S2C_JSON_BYTES = 262_144;
    public static final int MAX_C2S_ACTION_BYTES = 256;

    private static final Set<String> VALID_VIEWS =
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
    private static final Set<String> VALID_JOBS =
            Set.of("hunter", "warrior", "mage", "assassin", "priest", "necromancer");

    private CombatTreeProtocolCodec() {}

    public record TreeNodeDto(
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
            String reason) {}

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
            List<TreeNodeDto> nodes) {}

    public static boolean isValidAction(String action) {
        if (action == null || action.isEmpty()) {
            return false;
        }
        byte[] utf8 = action.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_C2S_ACTION_BYTES) {
            return false;
        }
        if (action.equals("OPEN") || action.equals("CLOSE") || action.equals("REFRESH")) {
            return true;
        }
        if (action.startsWith("OPEN:")) {
            String target = action.substring(5);
            return target.equals("job") || VALID_VIEWS.contains(target);
        }
        if (action.startsWith("VIEW:")) {
            String view = action.substring(5);
            return VALID_VIEWS.contains(view);
        }
        if (action.startsWith("UNLOCK:")) {
            return isValidNodeId(action.substring(7));
        }
        if (action.startsWith("TOGGLE:")) {
            return isValidNodeId(action.substring(7));
        }
        if (action.equals("RESPEC:combat") || action.equals("RESPEC:life") || action.equals("RESPEC:job")) {
            return true;
        }
        if (action.startsWith("RESPEC:job:")) {
            String job = action.substring(11);
            return VALID_JOBS.contains(job);
        }
        return false;
    }

    private static boolean isValidNodeId(String nodeId) {
        if (nodeId.isEmpty() || nodeId.length() > 64) {
            return false;
        }
        for (int i = 0; i < nodeId.length(); i++) {
            char c = nodeId.charAt(i);
            if (!((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_')) {
                return false;
            }
        }
        return true;
    }

    public static byte[] encodeSnapshotS2C(TreeSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot");
        }
        String json = toJson(snapshot);
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_S2C_JSON_BYTES) {
            TreeSnapshot trimmed =
                    new TreeSnapshot(
                            snapshot.v(),
                            snapshot.open(),
                            snapshot.view(),
                            snapshot.activeJob(),
                            snapshot.activeJobDisplay(),
                            snapshot.inCombat(),
                            snapshot.combatSp(),
                            snapshot.combatSpTotal(),
                            snapshot.combatXp(),
                            snapshot.lifeSp(),
                            snapshot.lifeSpTotal(),
                            snapshot.lifeXp(),
                            snapshot.jobSp(),
                            snapshot.jobSpTotal(),
                            snapshot.jobXp(),
                            "",
                            snapshot.summaryLines(),
                            snapshot.nodes());
            utf8 = toJson(trimmed).getBytes(StandardCharsets.UTF_8);
            if (utf8.length > MAX_S2C_JSON_BYTES) {
                throw new IllegalArgumentException("S2C tree JSON exceeds max bytes: " + utf8.length);
            }
        }
        ByteBuffer buf = ByteBuffer.allocate(4 + 2 + 4 + utf8.length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC_S2C);
        buf.putShort((short) VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static String decodeSnapshotJsonS2C(byte[] payload) {
        if (payload == null || payload.length < 10) {
            throw new IllegalArgumentException("S2C tree payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != MAGIC_S2C) {
            throw new IllegalArgumentException("Invalid S2C tree magic: " + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported S2C tree version: " + version);
        }
        int len = buf.getInt();
        if (len < 0 || len > MAX_S2C_JSON_BYTES || buf.remaining() != len) {
            throw new IllegalArgumentException("Invalid S2C tree JSON length: " + len);
        }
        byte[] jsonBytes = new byte[len];
        buf.get(jsonBytes);
        return new String(jsonBytes, StandardCharsets.UTF_8);
    }

    public static TreeSnapshot decodeSnapshotS2C(byte[] payload) {
        String json = decodeSnapshotJsonS2C(payload);
        return fromJson(json);
    }

    public static byte[] encodeActionC2S(String action) {
        if (!isValidAction(action)) {
            throw new IllegalArgumentException("Invalid C2S tree action: " + action);
        }
        byte[] utf8 = action.getBytes(StandardCharsets.UTF_8);
        ByteBuffer buf = ByteBuffer.allocate(4 + 2 + 2 + utf8.length).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(MAGIC_C2S);
        buf.putShort((short) VERSION);
        buf.putShort((short) utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static String decodeActionC2S(byte[] payload) {
        if (payload == null || payload.length < 8) {
            throw new IllegalArgumentException("C2S tree payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN);
        int magic = buf.getInt();
        if (magic != MAGIC_C2S) {
            throw new IllegalArgumentException("Invalid C2S tree magic: " + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported C2S tree version: " + version);
        }
        int len = Short.toUnsignedInt(buf.getShort());
        if (len <= 0 || len > MAX_C2S_ACTION_BYTES || buf.remaining() != len) {
            throw new IllegalArgumentException("Invalid C2S tree action length: " + len);
        }
        byte[] bytes = new byte[len];
        buf.get(bytes);
        String action = new String(bytes, StandardCharsets.UTF_8);
        if (!isValidAction(action)) {
            throw new IllegalArgumentException("Invalid C2S tree action: " + action);
        }
        return action;
    }

    public static String toJson(TreeSnapshot s) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append('{');
        field(sb, "v", s.v()).append(',');
        field(sb, "open", s.open()).append(',');
        field(sb, "view", nonNull(s.view())).append(',');
        field(sb, "activeJob", nonNull(s.activeJob())).append(',');
        field(sb, "activeJobDisplay", nonNull(s.activeJobDisplay())).append(',');
        field(sb, "inCombat", s.inCombat()).append(',');
        field(sb, "combatSp", s.combatSp()).append(',');
        field(sb, "combatSpTotal", s.combatSpTotal()).append(',');
        field(sb, "combatXp", s.combatXp()).append(',');
        field(sb, "lifeSp", s.lifeSp()).append(',');
        field(sb, "lifeSpTotal", s.lifeSpTotal()).append(',');
        field(sb, "lifeXp", s.lifeXp()).append(',');
        field(sb, "jobSp", s.jobSp()).append(',');
        field(sb, "jobSpTotal", s.jobSpTotal()).append(',');
        field(sb, "jobXp", s.jobXp()).append(',');
        field(sb, "notice", nonNull(s.notice())).append(',');
        sb.append("\"summary\":[");
        List<String> summary = s.summaryLines() == null ? List.of() : s.summaryLines();
        for (int i = 0; i < summary.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendEscapedString(sb, nonNull(summary.get(i)));
        }
        sb.append("],\"nodes\":[");
        List<TreeNodeDto> nodes = s.nodes() == null ? List.of() : s.nodes();
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendNode(sb, nodes.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendNode(StringBuilder sb, TreeNodeDto n) {
        sb.append('{');
        field(sb, "id", nonNull(n.id())).append(',');
        field(sb, "tree", nonNull(n.tree())).append(',');
        field(sb, "pool", nonNull(n.pool())).append(',');
        field(sb, "branch", nonNull(n.branch())).append(',');
        field(sb, "color", nonNull(n.color())).append(',');
        field(sb, "tier", nonNull(n.tier())).append(',');
        field(sb, "name", nonNull(n.name())).append(',');
        field(sb, "benefit", nonNull(n.benefit())).append(',');
        field(sb, "drawback", nonNull(n.drawback())).append(',');
        field(sb, "synergy", nonNull(n.synergy())).append(',');
        field(sb, "cost", n.cost()).append(',');
        field(sb, "x", n.x()).append(',');
        field(sb, "y", n.y()).append(',');
        sb.append("\"req\":[");
        List<String> req = n.req() == null ? List.of() : n.req();
        for (int i = 0; i < req.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            appendEscapedString(sb, nonNull(req.get(i)));
        }
        sb.append("],");
        if (n.excl() == null) {
            sb.append("\"excl\":null,");
        } else {
            field(sb, "excl", n.excl()).append(',');
        }
        field(sb, "unlocked", n.unlocked()).append(',');
        field(sb, "equipped", n.equipped()).append(',');
        field(sb, "unlockable", n.unlockable()).append(',');
        field(sb, "reason", nonNull(n.reason()));
        sb.append('}');
    }

    @SuppressWarnings("unchecked")
    public static TreeSnapshot fromJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("Empty JSON");
        }
        Object parsed = new JsonParser(json).parseValue();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        Map<String, Object> root = (Map<String, Object>) rawMap;
        List<String> summaryLines = new ArrayList<>();
        Object rawSummary = root.get("summary");
        if (rawSummary instanceof List<?> list) {
            for (Object entry : list) {
                if (entry != null) {
                    summaryLines.add(entry.toString());
                }
            }
        }
        List<TreeNodeDto> nodes = new ArrayList<>();
        Object rawNodes = root.get("nodes");
        if (rawNodes instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> nodeMapRaw) {
                    nodes.add(nodeFromMap((Map<String, Object>) nodeMapRaw));
                }
            }
        }
        return new TreeSnapshot(
                asInt(root.get("v"), VERSION),
                asBool(root.get("open")),
                asString(root.get("view"), ""),
                asString(root.get("activeJob"), ""),
                asString(root.get("activeJobDisplay"), ""),
                asBool(root.get("inCombat")),
                asInt(root.get("combatSp"), 0),
                asInt(root.get("combatSpTotal"), 0),
                asLong(root.get("combatXp"), 0L),
                asInt(root.get("lifeSp"), 0),
                asInt(root.get("lifeSpTotal"), 0),
                asLong(root.get("lifeXp"), 0L),
                asInt(root.get("jobSp"), 0),
                asInt(root.get("jobSpTotal"), 0),
                asLong(root.get("jobXp"), 0L),
                asString(root.get("notice"), ""),
                List.copyOf(summaryLines),
                List.copyOf(nodes));
    }

    private static TreeNodeDto nodeFromMap(Map<String, Object> m) {
        List<String> req = new ArrayList<>();
        Object rawReq = m.get("req");
        if (rawReq instanceof List<?> list) {
            for (Object entry : list) {
                if (entry != null) {
                    req.add(entry.toString());
                }
            }
        }
        Object rawExcl = m.get("excl");
        String excl = rawExcl == null ? null : rawExcl.toString();
        return new TreeNodeDto(
                asString(m.get("id"), ""),
                asString(m.get("tree"), ""),
                asString(m.get("pool"), ""),
                asString(m.get("branch"), ""),
                asString(m.get("color"), ""),
                asString(m.get("tier"), ""),
                asString(m.get("name"), ""),
                asString(m.get("benefit"), ""),
                asString(m.get("drawback"), ""),
                asString(m.get("synergy"), ""),
                asInt(m.get("cost"), 0),
                asInt(m.get("x"), 0),
                asInt(m.get("y"), 0),
                List.copyOf(req),
                excl,
                asBool(m.get("unlocked")),
                asBool(m.get("equipped")),
                asBool(m.get("unlockable")),
                asString(m.get("reason"), ""));
    }

    private static String asString(Object o, String def) {
        return o == null ? def : o.toString();
    }

    private static int asInt(Object o, int def) {
        return o instanceof Number n ? n.intValue() : def;
    }

    private static long asLong(Object o, long def) {
        return o instanceof Number n ? n.longValue() : def;
    }

    private static boolean asBool(Object o) {
        return o instanceof Boolean b && b;
    }

    private static StringBuilder field(StringBuilder sb, String key, String value) {
        sb.append('"').append(key).append("\":");
        appendEscapedString(sb, value);
        return sb;
    }

    private static StringBuilder field(StringBuilder sb, String key, int value) {
        return sb.append('"').append(key).append("\":").append(value);
    }

    private static StringBuilder field(StringBuilder sb, String key, long value) {
        return sb.append('"').append(key).append("\":").append(value);
    }

    private static StringBuilder field(StringBuilder sb, String key, boolean value) {
        return sb.append('"').append(key).append("\":").append(value);
    }

    private static void appendEscapedString(StringBuilder sb, String value) {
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
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }

    private static final class JsonParser {
        private final String src;
        private int pos;

        JsonParser(String src) {
            this.src = src;
        }

        Object parseValue() {
            skipWs();
            if (pos >= src.length()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> parseNumber();
            };
        }

        private Map<String, Object> parseObject() {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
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
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (peek(',')) {
                    pos++;
                } else if (peek('}')) {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException("Expected , or } at " + pos);
                }
            }
        }

        private List<Object> parseArray() {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWs();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(',')) {
                    pos++;
                } else if (peek(']')) {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException("Expected , or ] at " + pos);
                }
            }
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
                        throw new IllegalArgumentException("Unterminated escape");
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
                            int code = Integer.parseInt(src.substring(pos, pos + 4), 16);
                            sb.append((char) code);
                            pos += 4;
                        }
                        default -> throw new IllegalArgumentException("Invalid escape: " + esc);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("Unterminated string");
        }

        private Boolean parseBoolean() {
            if (src.startsWith("true", pos)) {
                pos += 4;
                return Boolean.TRUE;
            }
            if (src.startsWith("false", pos)) {
                pos += 5;
                return Boolean.FALSE;
            }
            throw new IllegalArgumentException("Invalid boolean at " + pos);
        }

        private Object parseNull() {
            if (src.startsWith("null", pos)) {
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
            while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                pos++;
            }
            boolean isDouble = false;
            if (pos < src.length() && src.charAt(pos) == '.') {
                isDouble = true;
                pos++;
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                isDouble = true;
                pos++;
                if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                while (pos < src.length() && Character.isDigit(src.charAt(pos))) {
                    pos++;
                }
            }
            String raw = src.substring(start, pos);
            if (isDouble) {
                return Double.parseDouble(raw);
            }
            return Long.parseLong(raw);
        }

        private void skipWs() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private boolean peek(char c) {
            return pos < src.length() && src.charAt(pos) == c;
        }

        private void expect(char c) {
            if (pos >= src.length() || src.charAt(pos) != c) {
                throw new IllegalArgumentException("Expected '" + c + "' at " + pos);
            }
            pos++;
        }
    }

    /** Per-player C2S rate limiter: >=40ms interval and <=20 messages per 1000ms. */
    public static final class C2sRateLimiter {
        public static final long MIN_INTERVAL_MS = 40L;
        public static final long WINDOW_MS = 1_000L;
        public static final int MAX_PER_WINDOW = 20;

        private static final class Bucket {
            long lastAtMs;
            final Deque<Long> timestamps = new ArrayDeque<>();
        }

        private final Map<UUID, Bucket> buckets = new ConcurrentHashMap<>();

        public boolean allow(UUID playerId, long nowMs) {
            if (playerId == null) {
                return false;
            }
            Bucket bucket = buckets.computeIfAbsent(playerId, ignored -> new Bucket());
            synchronized (bucket) {
                if (bucket.lastAtMs > 0L && nowMs - bucket.lastAtMs < MIN_INTERVAL_MS) {
                    return false;
                }
                long cutoff = nowMs - WINDOW_MS;
                while (!bucket.timestamps.isEmpty() && bucket.timestamps.peekFirst() <= cutoff) {
                    bucket.timestamps.removeFirst();
                }
                if (bucket.timestamps.size() >= MAX_PER_WINDOW) {
                    return false;
                }
                bucket.lastAtMs = nowMs;
                bucket.timestamps.addLast(nowMs);
                return true;
            }
        }

        public void remove(UUID playerId) {
            if (playerId != null) {
                buckets.remove(playerId);
            }
        }
    }
}
