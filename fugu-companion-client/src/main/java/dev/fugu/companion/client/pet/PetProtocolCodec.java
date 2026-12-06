package dev.fugu.companion.client.pet;

import dev.fugu.companion.client.pet.PetHudSnapshot.HudPetEntry;
import dev.fugu.companion.client.pet.PetSnapshot.GearSlotEntry;
import dev.fugu.companion.client.pet.PetSnapshot.PetEntry;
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

/**
 * Binary framing and zero-dependency JSON codec for {@code fugu:pet_s2c} ({@code FPT1} v1),
 * {@code fugu:pet_c2s} ({@code FPA1} v1), and {@code fugu:pet_hud_s2c} ({@code FPH1} v1).
 */
public final class PetProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:pet_s2c";
    public static final String C2S_CHANNEL = "fugu:pet_c2s";
    public static final String HUD_S2C_CHANNEL = "fugu:pet_hud_s2c";

    public static final int MAGIC_S2C = 0x46505431; // FPT1
    public static final int MAGIC_C2S = 0x46504131; // FPA1
    public static final int MAGIC_HUD_S2C = 0x46504831; // FPH1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;

    public static final int MAX_S2C_BYTES = 262_144;
    public static final int MAX_C2S_BYTES = 4_096;
    public static final int MAX_HUD_S2C_BYTES = 8_192;

    private PetProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(PetSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot must not be null");
        }
        return frame(MAGIC_S2C, toJson(snapshot), MAX_S2C_BYTES, "pet_s2c");
    }

    public static PetSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "pet_s2c");
        return toSnapshot(root);
    }

    public static byte[] encodeActionC2S(PetAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid pet_c2s action: " + action);
        }
        return frame(MAGIC_C2S, toJson(action), MAX_C2S_BYTES, "pet_c2s");
    }

    public static PetAction decodeActionC2S(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "pet_c2s");
        PetAction action =
                new PetAction(
                        asString(root.get("type")),
                        asString(root.get("petId")),
                        asString(root.get("arg")),
                        asLong(root.get("generation"), 0L));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid pet_c2s action: " + action);
        }
        return action;
    }

    public static byte[] encodeHudS2C(PetHudSnapshot hud) {
        if (hud == null) {
            throw new IllegalArgumentException("hud must not be null");
        }
        return frame(MAGIC_HUD_S2C, toJson(hud), MAX_HUD_S2C_BYTES, "pet_hud_s2c");
    }

    public static PetHudSnapshot decodeHudS2C(byte[] payload) {
        Map<?, ?> root = unframeObject(payload, MAGIC_HUD_S2C, MAX_HUD_S2C_BYTES, "pet_hud_s2c");
        List<HudPetEntry> entries = new ArrayList<>();
        if (root.get("entries") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    entries.add(toHudEntry(m));
                }
            }
        }
        return new PetHudSnapshot(asBoolean(root.get("visible"), false), entries);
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

    private static Map<?, ?> unframeObject(byte[] payload, int expectedMagic, int maxBytes, String label) {
        if (payload == null || payload.length <= HEADER_BYTES || payload.length > maxBytes) {
            throw new IllegalArgumentException(
                    label + " payload length out of range: " + (payload == null ? -1 : payload.length));
        }
        ByteBuffer buf = ByteBuffer.wrap(payload);
        int magic = buf.getInt();
        if (magic != expectedMagic) {
            throw new IllegalArgumentException("unexpected " + label + " magic: 0x" + Integer.toHexString(magic));
        }
        int version = Byte.toUnsignedInt(buf.get());
        if (version != PROTOCOL_VERSION) {
            throw new IllegalArgumentException("unsupported " + label + " version: " + version);
        }
        String json = decodeUtf8Strict(payload, HEADER_BYTES, payload.length - HEADER_BYTES);
        Object parsed = new JsonParser(json).parseRoot();
        if (!(parsed instanceof Map<?, ?> rawMap)) {
            throw new IllegalArgumentException(label + " root JSON must be an object");
        }
        return rawMap;
    }

    private static String toJson(PetAction a) {
        StringBuilder sb = new StringBuilder(160);
        sb.append('{');
        appendField(sb, "type", a.type(), true);
        appendField(sb, "petId", a.petId(), false);
        appendField(sb, "arg", a.arg(), false);
        appendField(sb, "generation", a.generation(), false);
        sb.append('}');
        return sb.toString();
    }

    private static String toJson(PetHudSnapshot h) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        appendField(sb, "visible", h.visible(), true);
        sb.append(",\"entries\":[");
        for (int i = 0; i < h.entries().size(); i++) {
            if (i > 0) sb.append(',');
            appendHudEntry(sb, h.entries().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendHudEntry(StringBuilder sb, HudPetEntry e) {
        sb.append('{');
        appendField(sb, "id", e.id(), true);
        appendField(sb, "name", e.name(), false);
        appendField(sb, "species", e.species(), false);
        appendField(sb, "iconMaterial", e.iconMaterial(), false);
        appendField(sb, "bondLevel", e.bondLevel(), false);
        appendField(sb, "hp", e.hp(), false);
        appendField(sb, "maxHp", e.maxHp(), false);
        appendField(sb, "status", e.status(), false);
        appendField(sb, "behavior", e.behavior(), false);
        sb.append('}');
    }

    private static String toJson(PetSnapshot s) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "generation", s.generation(), false);
        appendField(sb, "tab", s.tab(), false);
        appendField(sb, "selectedPetId", s.selectedPetId(), false);
        appendField(sb, "maxPets", s.maxPets(), false);
        appendField(sb, "reviveShards", s.reviveShards(), false);
        appendField(sb, "hudEnabled", s.hudEnabled(), false);
        appendField(sb, "callCooldownSec", s.callCooldownSec(), false);
        appendField(sb, "reviveCooldownSec", s.reviveCooldownSec(), false);
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "balanceCoins", s.balanceCoins(), false);
        appendField(sb, "showArchived", s.showArchived(), false);
        appendField(sb, "archivedCount", s.archivedCount(), false);
        sb.append(",\"pets\":[");
        for (int i = 0; i < s.pets().size(); i++) {
            if (i > 0) sb.append(',');
            appendPetEntry(sb, s.pets().get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void appendPetEntry(StringBuilder sb, PetEntry p) {
        sb.append('{');
        appendField(sb, "id", p.id(), true);
        appendField(sb, "name", p.name(), false);
        appendField(sb, "species", p.species(), false);
        appendField(sb, "speciesLabel", p.speciesLabel(), false);
        appendField(sb, "iconMaterial", p.iconMaterial(), false);
        appendField(sb, "status", p.status(), false);
        appendField(sb, "statusLabel", p.statusLabel(), false);
        appendField(sb, "behavior", p.behavior(), false);
        appendField(sb, "behaviorLabel", p.behaviorLabel(), false);
        appendField(sb, "bondLevel", p.bondLevel(), false);
        appendField(sb, "bondXp", p.bondXp(), false);
        appendField(sb, "bondNextXp", p.bondNextXp(), false);
        appendField(sb, "hp", p.hp(), false);
        appendField(sb, "maxHp", p.maxHp(), false);
        appendField(sb, "worldName", p.worldName(), false);
        appendField(sb, "x", p.x(), false);
        appendField(sb, "y", p.y(), false);
        appendField(sb, "z", p.z(), false);
        appendField(sb, "canHoldWeapon", p.canHoldWeapon(), false);
        appendField(sb, "backpackEligible", p.backpackEligible(), false);
        appendField(sb, "treatCooldownSec", p.treatCooldownSec(), false);
        appendField(sb, "treatHint", p.treatHint(), false);
        appendField(sb, "armorPoints", p.armorPoints(), false);
        appendField(sb, "armorToughness", p.armorToughness(), false);
        appendField(sb, "epfTotal", p.epfTotal(), false);
        appendField(sb, "affixDefensePct", p.affixDefensePct(), false);
        appendField(sb, "affixHealthPct", p.affixHealthPct(), false);
        appendField(sb, "affixKnockbackPct", p.affixKnockbackPct(), false);
        appendField(sb, "weaponBonus", p.weaponBonus(), false);
        appendField(sb, "affixCritPct", p.affixCritPct(), false);
        appendField(sb, "bondHpPct", p.bondHpPct(), false);
        appendField(sb, "bondAtkPct", p.bondAtkPct(), false);
        appendField(sb, "bondSpeedPct", p.bondSpeedPct(), false);
        appendField(sb, "passiveName", p.passiveName(), false);
        appendField(sb, "passiveRank", p.passiveRank(), false);
        appendField(sb, "passiveDesc", p.passiveDesc(), false);
        appendField(sb, "passiveNextUnlock", p.passiveNextUnlock(), false);
        appendField(sb, "awakeningStars", p.awakeningStars(), false);
        appendField(sb, "maxBondLevel", p.maxBondLevel(), false);
        appendField(sb, "personality", p.personality(), false);
        appendField(sb, "personalityLabel", p.personalityLabel(), false);
        appendField(sb, "personalitySummary", p.personalitySummary(), false);
        appendField(sb, "buildPath", p.buildPath(), false);
        appendField(sb, "buildPathLabel", p.buildPathLabel(), false);
        appendStringList(sb, "selectedNodes", p.selectedNodes());
        appendStringList(sb, "ownedAccessories", p.ownedAccessories());
        appendStringList(sb, "equippedAccessories", p.equippedAccessories());
        appendField(sb, "happyRemainingSec", p.happyRemainingSec(), false);
        appendField(sb, "petCooldownSec", p.petCooldownSec(), false);
        appendField(sb, "archived", p.archived(), false);
        sb.append(",\"gear\":[");
        for (int i = 0; i < p.gear().size(); i++) {
            if (i > 0) sb.append(',');
            appendGearSlot(sb, p.gear().get(i));
        }
        sb.append("]}");
    }

    private static void appendStringList(StringBuilder sb, String key, List<String> list) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        if (list != null) {
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                appendJsonString(sb, list.get(i));
            }
        }
        sb.append(']');
    }

    private static void appendGearSlot(StringBuilder sb, GearSlotEntry g) {
        sb.append('{');
        appendField(sb, "slot", g.slot(), true);
        appendField(sb, "occupied", g.occupied(), false);
        appendField(sb, "material", g.material(), false);
        appendField(sb, "displayName", g.displayName(), false);
        appendField(sb, "summary", g.summary(), false);
        appendField(sb, "affixLine", g.affixLine(), false);
        sb.append('}');
    }

    private static PetSnapshot toSnapshot(Map<?, ?> root) {
        List<PetEntry> pets = new ArrayList<>();
        if (root.get("pets") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    pets.add(toPetEntry(m));
                }
            }
        }
        return new PetSnapshot(
                asBoolean(root.get("open"), false),
                asLong(root.get("generation"), 0L),
                asString(root.get("tab")),
                asString(root.get("selectedPetId")),
                asInt(root.get("maxPets"), 12),
                asInt(root.get("reviveShards"), 0),
                asBoolean(root.get("hudEnabled"), true),
                asInt(root.get("callCooldownSec"), 0),
                asInt(root.get("reviveCooldownSec"), 0),
                asString(root.get("notice")),
                pets,
                asLong(root.get("balanceCoins"), -1L),
                asBoolean(root.get("showArchived"), false),
                asInt(root.get("archivedCount"), 0));
    }

    private static PetEntry toPetEntry(Map<?, ?> m) {
        List<GearSlotEntry> gear = new ArrayList<>();
        if (m.get("gear") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> gm) {
                    gear.add(toGearSlot(gm));
                }
            }
        }
        return new PetEntry(
                asString(m.get("id")),
                asString(m.get("name")),
                asString(m.get("species")),
                asString(m.get("speciesLabel")),
                asString(m.get("iconMaterial")),
                asString(m.get("status")),
                asString(m.get("statusLabel")),
                asString(m.get("behavior")),
                asString(m.get("behaviorLabel")),
                asInt(m.get("bondLevel"), 0),
                asInt(m.get("bondXp"), 0),
                asInt(m.get("bondNextXp"), 0),
                asDouble(m.get("hp"), 0.0),
                asDouble(m.get("maxHp"), 0.0),
                asString(m.get("worldName")),
                asInt(m.get("x"), 0),
                asInt(m.get("y"), 0),
                asInt(m.get("z"), 0),
                asBoolean(m.get("canHoldWeapon"), false),
                asBoolean(m.get("backpackEligible"), false),
                asInt(m.get("treatCooldownSec"), 0),
                asString(m.get("treatHint")),
                asDouble(m.get("armorPoints"), 0.0),
                asDouble(m.get("armorToughness"), 0.0),
                asInt(m.get("epfTotal"), 0),
                asInt(m.get("affixDefensePct"), 0),
                asInt(m.get("affixHealthPct"), 0),
                asInt(m.get("affixKnockbackPct"), 0),
                asDouble(m.get("weaponBonus"), 0.0),
                asInt(m.get("affixCritPct"), 0),
                asInt(m.get("bondHpPct"), 0),
                asInt(m.get("bondAtkPct"), 0),
                asInt(m.get("bondSpeedPct"), 0),
                asString(m.get("passiveName")),
                asInt(m.get("passiveRank"), 0),
                asString(m.get("passiveDesc")),
                asString(m.get("passiveNextUnlock")),
                gear,
                asInt(m.get("awakeningStars"), 0),
                asInt(m.get("maxBondLevel"), 20),
                asString(m.get("personality")),
                asString(m.get("personalityLabel")),
                asString(m.get("personalitySummary")),
                asString(m.get("buildPath")),
                asString(m.get("buildPathLabel")),
                asStringList(m.get("selectedNodes")),
                asStringList(m.get("ownedAccessories")),
                asStringList(m.get("equippedAccessories")),
                asInt(m.get("happyRemainingSec"), 0),
                asInt(m.get("petCooldownSec"), 0),
                asBoolean(m.get("archived"), false));
    }

    private static List<String> asStringList(Object value) {
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            out.add(item instanceof String s ? s : "");
        }
        return List.copyOf(out);
    }

    private static GearSlotEntry toGearSlot(Map<?, ?> m) {
        return new GearSlotEntry(
                asString(m.get("slot")),
                asBoolean(m.get("occupied"), false),
                asString(m.get("material")),
                asString(m.get("displayName")),
                asString(m.get("summary")),
                asString(m.get("affixLine")));
    }

    private static HudPetEntry toHudEntry(Map<?, ?> m) {
        return new HudPetEntry(
                asString(m.get("id")),
                asString(m.get("name")),
                asString(m.get("species")),
                asString(m.get("iconMaterial")),
                asInt(m.get("bondLevel"), 0),
                asDouble(m.get("hp"), 0.0),
                asDouble(m.get("maxHp"), 0.0),
                asString(m.get("status")),
                asString(m.get("behavior")));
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

    private static void appendField(StringBuilder sb, String key, double value, boolean first) {
        appendKey(sb, key, first);
        double finite = Double.isFinite(value) ? value : 0.0;
        sb.append(finite);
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
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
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

    private static String asString(Object value) {
        return value instanceof String s ? s : "";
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
        if (value instanceof Double d) {
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("expected integer, got: " + d);
            }
            return (int) d.doubleValue();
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
        throw new IllegalArgumentException("expected integer long, got: " + value);
    }

    private static double asDouble(Object value, double fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Double d) {
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("non-finite double: " + d);
            }
            return d;
        }
        if (value instanceof Long l) {
            return l.doubleValue();
        }
        if (value instanceof Integer i) {
            return i.doubleValue();
        }
        throw new IllegalArgumentException("expected number, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        return value instanceof Boolean b ? b : fallback;
    }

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
