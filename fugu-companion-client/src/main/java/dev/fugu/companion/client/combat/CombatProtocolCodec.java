package dev.fugu.companion.client.combat;

import dev.fugu.companion.client.common.EquipmentRejectReason;
import dev.fugu.companion.client.combat.CombatStateSnapshot.CombatStatsSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummyShop;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummySnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.PeerActorState;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Binary framing + pure-Java JSON codec for {@code fugu:combat_state_s2c} ({@code FCS1}) and
 * {@code fugu:combat_input_c2s} ({@code FCI1}).
 */
public final class CombatProtocolCodec {
    public static final String STATE_CHANNEL = "fugu:combat_state_s2c";
    public static final String INPUT_CHANNEL = "fugu:combat_input_c2s";
    public static final int STATE_MAGIC = 0x46435331; // FCS1
    public static final int INPUT_MAGIC = 0x46434931; // FCI1
    public static final int PROTOCOL_VERSION = 1;
    public static final int MAX_STATE_JSON_BYTES = 32_768;
    public static final int MAX_INPUT_ACTION_BYTES = 256;
    private static final int STATE_HEADER_BYTES = 10; // 4B magic + 2B uint16 ver + 4B int32 len
    private static final int INPUT_HEADER_BYTES = 8; // 4B magic + 2B uint16 ver + 2B uint16 len

    /** B-238 equipment wire contract version (design §6.1); mirrors the server codec. */
    public static final int EQUIPMENT_CONTRACT_VERSION =
            EquipmentRejectReason.EQUIPMENT_CONTRACT_VERSION;

    /**
     * B-238 equipment purchase action (design §6.1): {@code
     * BUY_DUMMY:v2:<quoteId>:<orderOpId>:<expectedPriceMinor>:<catalogGeneration>:<viewEpoch>}.
     * Identical to the server {@code CombatProtocolCodec.BUY_DUMMY_PATTERN}.
     */
    public static final Pattern BUY_DUMMY_PATTERN =
            Pattern.compile(
                    "^BUY_DUMMY:v2:([a-zA-Z0-9_-]{8,48}):([a-zA-Z0-9_-]{8,48}):([1-9][0-9]{0,9}):([0-9]{1,18}):([0-9]{1,18})$");

    public record BuyDummyAction(
            String quoteId, String orderOpId, long expectedPriceMinor, long catalogGeneration, long viewEpoch) {}

    public static Optional<BuyDummyAction> parseBuyDummyAction(String action) {
        if (action == null) {
            return Optional.empty();
        }
        Matcher matcher = BUY_DUMMY_PATTERN.matcher(action);
        if (!matcher.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(
                    new BuyDummyAction(
                            matcher.group(1),
                            matcher.group(2),
                            Long.parseLong(matcher.group(3)),
                            Long.parseLong(matcher.group(4)),
                            Long.parseLong(matcher.group(5))));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    public static String encodeBuyDummyAction(
            String quoteId,
            String orderOpId,
            long expectedPriceMinor,
            long catalogGeneration,
            long viewEpoch) {
        String action =
                "BUY_DUMMY:v2:"
                        + quoteId
                        + ":"
                        + orderOpId
                        + ":"
                        + expectedPriceMinor
                        + ":"
                        + catalogGeneration
                        + ":"
                        + viewEpoch;
        if (action.getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_ACTION_BYTES
                || parseBuyDummyAction(action).isEmpty()) {
            throw new IllegalArgumentException("invalid BUY_DUMMY action");
        }
        return action;
    }

    /** Strict root-version guard: only exactly {@code 2} enables the dummy purchase path. */
    public static boolean isStrictEquipmentContractVersion(long version) {
        return EquipmentRejectReason.isStrictEquipmentContractVersion(version);
    }

    /** An equipment element is purchasable only with a non-blank durable quote id. */
    public static boolean hasUsableQuoteId(String quoteId) {
        return EquipmentRejectReason.hasUsableQuoteId(quoteId);
    }

    private CombatProtocolCodec() {}

    public static byte[] encodeInput(String action) {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action must not be blank");
        }
        byte[] utf8 = action.getBytes(StandardCharsets.UTF_8);
        if (utf8.length == 0 || utf8.length > MAX_INPUT_ACTION_BYTES) {
            throw new IllegalArgumentException(
                    "action UTF-8 length out of range (1.." + MAX_INPUT_ACTION_BYTES + "): " + utf8.length);
        }
        ByteBuffer buf = ByteBuffer.allocate(INPUT_HEADER_BYTES + utf8.length);
        buf.putInt(INPUT_MAGIC);
        buf.putShort((short) PROTOCOL_VERSION);
        buf.putShort((short) utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static String decodeInput(byte[] payload) {
        if (payload == null || payload.length < INPUT_HEADER_BYTES) {
            throw new IllegalArgumentException("combat_input_c2s payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != INPUT_MAGIC) {
            throw new IllegalArgumentException("unexpected combat_input_c2s magic: 0x" + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported combat_input_c2s version: " + version);
        }
        int len = Short.toUnsignedInt(buf.getShort());
        if (len < 1 || len > MAX_INPUT_ACTION_BYTES) {
            throw new IllegalArgumentException("invalid combat_input_c2s length: " + len);
        }
        if (buf.remaining() != len) {
            throw new IllegalArgumentException(
                    "combat_input_c2s length mismatch: header=" + len + " actual=" + buf.remaining());
        }
        String action = decodeUtf8Strict(payload, INPUT_HEADER_BYTES, len);
        if (action.isBlank()) {
            throw new IllegalArgumentException("combat_input_c2s action must not be blank");
        }
        return action;
    }

    public static byte[] encodeStateJson(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("json must not be blank");
        }
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_STATE_JSON_BYTES) {
            throw new IllegalArgumentException(
                    "combat_state_s2c json exceeds " + MAX_STATE_JSON_BYTES + " bytes: " + utf8.length);
        }
        ByteBuffer buf = ByteBuffer.allocate(STATE_HEADER_BYTES + utf8.length);
        buf.putInt(STATE_MAGIC);
        buf.putShort((short) PROTOCOL_VERSION);
        buf.putInt(utf8.length);
        buf.put(utf8);
        return buf.array();
    }

    public static CombatStateSnapshot decodeState(byte[] payload) {
        if (payload == null || payload.length < STATE_HEADER_BYTES) {
            throw new IllegalArgumentException("combat_state_s2c payload too short");
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != STATE_MAGIC) {
            throw new IllegalArgumentException("unexpected combat_state_s2c magic: 0x" + Integer.toHexString(magic));
        }
        int version = Short.toUnsignedInt(buf.getShort());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported combat_state_s2c version: " + version);
        }
        int len = buf.getInt();
        if (len <= 0 || len > MAX_STATE_JSON_BYTES) {
            throw new IllegalArgumentException("invalid combat_state_s2c length: " + len);
        }
        if (buf.remaining() != len) {
            throw new IllegalArgumentException(
                    "combat_state_s2c length mismatch: header=" + len + " actual=" + buf.remaining());
        }
        String json = decodeUtf8Strict(payload, STATE_HEADER_BYTES, len);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException("combat_state_s2c root JSON must be an object");
        }
        return toSnapshot(rawMap);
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

    private static CombatStateSnapshot toSnapshot(Map<?, ?> root) {
        List<SkillSlotState> slots = new ArrayList<>();
        Object rawSlots = root.get("slots");
        if (rawSlots instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> slotMap) {
                    slots.add(toSlot(slotMap));
                }
            }
        }
        CombatStatsSnapshot stats =
                root.get("stats") instanceof Map<?, ?> statsMap
                        ? toStats(statsMap)
                        : CombatStatsSnapshot.EMPTY;
        DummySnapshot dummy =
                root.get("dummy") instanceof Map<?, ?> dummyMap
                        ? toDummy(dummyMap)
                        : DummySnapshot.EMPTY;
        TargetSnapshot target =
                root.get("target") instanceof Map<?, ?> targetMap
                        ? toTarget(targetMap)
                        : TargetSnapshot.EMPTY;
        List<PeerActorState> peers = toPeers(root.get("peers"));
        DummyShop dummyShop =
                root.get("dummyShop") instanceof Map<?, ?> shopMap ? toDummyShop(shopMap) : null;
        return new CombatStateSnapshot(
                asInt(root.get("v"), 1),
                asString(root.get("job")),
                asString(root.get("jobDisplay")),
                asString(root.get("weaponIcon")),
                asString(root.get("mode")),
                asInt(root.get("souls"), 0),
                asInt(root.get("soulCap"), 0),
                asInt(root.get("comboIndex"), 0),
                asLong(root.get("comboRemainMs"), 0L),
                asLong(root.get("comboMaxMs"), 0L),
                asInt(root.get("proofs"), 0),
                asInt(root.get("passivePoints"), 0),
                asLong(root.get("dodgeCdMs"), 0L),
                asLong(root.get("dodgeMaxMs"), 0L),
                asLong(root.get("justDodgeMs"), 0L),
                slots,
                asInt(root.get("storageCount"), 0),
                asInt(root.get("paperSkillsCount"), 0),
                stats,
                dummy,
                asString(root.get("notice")),
                target,
                peers,
                asInt(root.get("equipmentContractVersion"), 0),
                dummyShop);
    }

    private static DummyShop toDummyShop(Map<?, ?> m) {
        return new DummyShop(
                asBoolean(m.get("enabled"), false),
                asBoolean(m.get("unlocked"), false),
                asString(m.get("itemKey")),
                asString(m.get("optionArg")),
                asLong(m.get("priceMinor"), 0L),
                asString(m.get("quoteId")),
                asLong(m.get("catalogGeneration"), 0L),
                asLong(m.get("providerRegEpoch"), 0L),
                asLong(m.get("viewEpoch"), 0L),
                asInt(m.get("placedCount"), 0),
                asInt(m.get("maxPlaced"), 2),
                asInt(m.get("ownedCount"), 0),
                asInt(m.get("maxOwned"), 2),
                asBoolean(m.get("eligible"), false),
                asString(m.get("reason")),
                asString(m.get("traderLocationHint")));
    }

    private static SkillSlotState toSlot(Map<?, ?> m) {
        return new SkillSlotState(
                asInt(m.get("slot"), 0),
                asString(m.get("id")),
                asString(m.get("name")),
                asBoolean(m.get("evolved"), false),
                asInt(m.get("level"), 0),
                asString(m.get("rarity")),
                asString(m.get("element")),
                asInt(m.get("soulCost"), 0),
                asLong(m.get("cdMs"), 0L),
                asLong(m.get("cdMaxMs"), 0L),
                asBoolean(m.get("ult"), false),
                asBoolean(m.get("ready"), false));
    }

    private static CombatStatsSnapshot toStats(Map<?, ?> m) {
        return new CombatStatsSnapshot(
                asDouble(m.get("damagePct"), 0.0),
                asDouble(m.get("skillDamagePct"), 0.0),
                asDouble(m.get("critChancePct"), 0.0),
                asDouble(m.get("critDamagePct"), 0.0),
                asDouble(m.get("cooldownPct"), 0.0),
                asDouble(m.get("maxHealthPct"), 0.0),
                asDouble(m.get("moveSpeedPct"), 0.0),
                asDouble(m.get("damageReductionPct"), 0.0),
                asDouble(m.get("soulDamagePct"), 0.0),
                asDouble(m.get("elementDamagePct"), 0.0),
                asDouble(m.get("skillRange"), 0.0),
                asDouble(m.get("castSpeedPct"), 0.0),
                asDouble(m.get("healingPct"), 0.0),
                asDouble(m.get("ccResistPct"), 0.0));
    }

    private static DummySnapshot toDummy(Map<?, ?> m) {
        return new DummySnapshot(
                asBoolean(m.get("active"), false),
                asDouble(m.get("dps5s"), 0.0),
                asDouble(m.get("total"), 0.0),
                asDouble(m.get("maxHit"), 0.0),
                asInt(m.get("hits"), 0),
                asString(m.get("profile")));
    }

    private static TargetSnapshot toTarget(Map<?, ?> m) {
        List<String> debuffs = List.of();
        if (m.get("debuffs") instanceof List<?> rawList && !rawList.isEmpty()) {
            List<String> parsed = new ArrayList<>(Math.min(rawList.size(), TargetSnapshot.MAX_DEBUFFS));
            for (Object item : rawList) {
                if (item instanceof String code && !code.isBlank()) {
                    parsed.add(code);
                    if (parsed.size() >= TargetSnapshot.MAX_DEBUFFS) {
                        break;
                    }
                }
            }
            debuffs = parsed;
        }
        // B-275 §2.6: 弱点・体勢は任意キー（旧 JSON・欠落時は既定値へフォールバック）。
        return new TargetSnapshot(
                asBoolean(m.get("active"), false),
                asString(m.get("name")),
                asDouble(m.get("hp"), 0.0),
                asDouble(m.get("maxHp"), 0.0),
                asDouble(m.get("dist"), 0.0),
                asBoolean(m.get("boss"), false),
                debuffs,
                asString(m.get("weakness")),
                asDouble(m.get("stance"), 0.0),
                asDouble(m.get("stanceMax"), 0.0),
                asBoolean(m.get("stanceBroken"), false),
                asLong(m.get("staggerRemainMs"), 0L),
                asLong(m.get("stanceLockedMs"), 0L));
    }

    private static List<PeerActorState> toPeers(Object rawPeers) {
        if (!(rawPeers instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<PeerActorState> peers = new ArrayList<>(Math.min(list.size(), CombatStateSnapshot.MAX_PEERS));
        for (Object item : list) {
            if (item instanceof Map<?, ?> m) {
                peers.add(
                        new PeerActorState(
                                asString(m.get("u")),
                                asString(m.get("j")),
                                asString(m.get("m"))));
                if (peers.size() >= CombatStateSnapshot.MAX_PEERS) {
                    break;
                }
            }
        }
        return peers.isEmpty() ? List.of() : List.copyOf(peers);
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

    private static double asDouble(Object value, double fallback) {
        if (value instanceof Number n) {
            double d = n.doubleValue();
            return Double.isFinite(d) ? d : fallback;
        }
        return fallback;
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
