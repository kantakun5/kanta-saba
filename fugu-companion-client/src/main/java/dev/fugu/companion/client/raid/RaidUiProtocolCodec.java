package dev.fugu.companion.client.raid;

import dev.fugu.companion.client.raid.RaidUiSnapshot.IncomingInviteInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.OnlineCandidateInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PartyMemberInfo;
import dev.fugu.companion.client.raid.RaidUiSnapshot.PersonalStats;
import dev.fugu.companion.client.raid.RaidUiSnapshot.RankingRow;
import dev.fugu.companion.client.raid.RaidUiSnapshot.TierInfo;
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

/**
 * Pure-Java binary-framed UTF-8 JSON codec mirroring {@code dev.fugu.raid.RaidUiWireCodec}
 * byte-for-byte with zero external JSON dependencies:
 * <ul>
 *   <li>S2C {@code fugu:raid_ui_s2c}: 4B magic {@code FRU1} ({@code 0x46525531}) + 1B version 1 + UTF-8 JSON
 *   <li>C2S {@code fugu:raid_ui_c2s}: 4B magic {@code FRA1} ({@code 0x46524131}) + 1B version 1 + UTF-8 JSON
 * </ul>
 */
public final class RaidUiProtocolCodec {
    public static final String S2C_CHANNEL = "fugu:raid_ui_s2c";
    public static final String C2S_CHANNEL = "fugu:raid_ui_c2s";
    public static final int MAGIC_S2C = 0x46525531; // FRU1
    public static final int MAGIC_C2S = 0x46524131; // FRA1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 131_072;
    public static final int MAX_C2S_BYTES = 4_096;

    private RaidUiProtocolCodec() {}

    public static byte[] encodeSnapshotS2C(RaidUiSnapshot s) {
        Objects.requireNonNull(s, "snapshot");
        StringBuilder sb = new StringBuilder(2048);
        sb.append('{');
        appendField(sb, "open", s.open(), true);
        appendField(sb, "seq", s.seq(), false);
        appendField(sb, "initialTab", s.initialTab(), false);
        appendField(sb, "isAdmin", s.isAdmin(), false);
        appendField(sb, "balanceMinor", s.balanceMinor(), false);
        appendField(sb, "minorPerCoin", s.minorPerCoin(), false);
        appendField(sb, "rankName", s.rankName(), false);
        appendField(sb, "inRaidWorld", s.inRaidWorld(), false);

        appendField(sb, "runState", s.runState(), false);
        appendField(sb, "runBusy", s.runBusy(), false);
        appendField(sb, "activeRunId", s.activeRunId(), false);
        appendField(sb, "activeRunTier", s.activeRunTier(), false);
        appendField(sb, "activeRunTierName", s.activeRunTierName(), false);
        appendField(sb, "activeRunRemainingSec", s.activeRunRemainingSec(), false);
        appendField(sb, "activeRunParticipants", s.activeRunParticipants(), false);
        appendField(sb, "canJoinActiveRun", s.canJoinActiveRun(), false);
        appendField(sb, "canCancelWait", s.canCancelWait(), false);

        appendField(sb, "selectedTier", s.selectedTier(), false);
        sb.append(",\"tiers\":[");
        for (int i = 0; i < s.tiers().size(); i++) {
            if (i > 0) sb.append(',');
            TierInfo t = s.tiers().get(i);
            sb.append('{');
            appendField(sb, "id", t.id(), true);
            appendField(sb, "displayName", t.displayName(), false);
            appendField(sb, "floors", t.floors(), false);
            appendField(sb, "durationSec", t.durationSec(), false);
            appendField(sb, "entryCostCoins", t.entryCostCoins(), false);
            appendField(sb, "cooldownSec", t.cooldownSec(), false);
            appendField(sb, "cooldownRemainingSec", t.cooldownRemainingSec(), false);
            appendField(sb, "hasMutator", t.hasMutator(), false);
            appendField(sb, "bossName", t.bossName(), false);
            appendField(sb, "expectedMinCoins", t.expectedMinCoins(), false);
            appendField(sb, "expectedMaxCoins", t.expectedMaxCoins(), false);
            appendField(sb, "fastestClearSec", t.fastestClearSec(), false);
            // B-275 §2.6: 弱点は任意キー（空のときは出力せず旧 JSON と一致させる）。
            if (!t.bossWeakness().isEmpty()) {
                appendField(sb, "bossWeakness", t.bossWeakness(), false);
            }
            if (!t.bossWeaknessDisplay().isEmpty()) {
                appendField(sb, "bossWeaknessDisplay", t.bossWeaknessDisplay(), false);
            }
            sb.append('}');
        }
        sb.append(']');

        appendField(sb, "inParty", s.inParty(), false);
        appendField(sb, "isPartyLeader", s.isPartyLeader(), false);
        appendField(sb, "partyAllReady", s.partyAllReady(), false);
        appendField(sb, "partyMaxMembers", s.partyMaxMembers(), false);

        sb.append(",\"partyMembers\":[");
        for (int i = 0; i < s.partyMembers().size(); i++) {
            if (i > 0) sb.append(',');
            PartyMemberInfo m = s.partyMembers().get(i);
            sb.append('{');
            appendField(sb, "uuid", m.uuid(), true);
            appendField(sb, "name", m.name(), false);
            appendField(sb, "leader", m.leader(), false);
            appendField(sb, "ready", m.ready(), false);
            appendField(sb, "online", m.online(), false);
            sb.append('}');
        }
        sb.append(']');

        sb.append(",\"incomingInvites\":[");
        for (int i = 0; i < s.incomingInvites().size(); i++) {
            if (i > 0) sb.append(',');
            IncomingInviteInfo inv = s.incomingInvites().get(i);
            sb.append('{');
            appendField(sb, "leaderUuid", inv.leaderUuid(), true);
            appendField(sb, "leaderName", inv.leaderName(), false);
            appendField(sb, "tierName", inv.tierName(), false);
            appendField(sb, "memberCount", inv.memberCount(), false);
            appendField(sb, "maxMembers", inv.maxMembers(), false);
            appendField(sb, "expiresInSec", inv.expiresInSec(), false);
            sb.append('}');
        }
        sb.append(']');

        sb.append(",\"onlineCandidates\":[");
        for (int i = 0; i < s.onlineCandidates().size(); i++) {
            if (i > 0) sb.append(',');
            OnlineCandidateInfo cand = s.onlineCandidates().get(i);
            sb.append('{');
            appendField(sb, "uuid", cand.uuid(), true);
            appendField(sb, "name", cand.name(), false);
            appendField(sb, "alreadyInvited", cand.alreadyInvited(), false);
            sb.append('}');
        }
        sb.append(']');

        appendField(sb, "carriedArtifactCount", s.carriedArtifactCount(), false);
        appendField(sb, "carriedArtifactCoins", s.carriedArtifactCoins(), false);
        appendField(sb, "exchangeInFlight", s.exchangeInFlight(), false);

        PersonalStats st = s.stats();
        sb.append(",\"stats\":{");
        appendField(sb, "runsStarted", st.runsStarted(), true);
        appendField(sb, "extractions", st.extractions(), false);
        appendField(sb, "deaths", st.deaths(), false);
        appendField(sb, "timeouts", st.timeouts(), false);
        appendField(sb, "bossKills", st.bossKills(), false);
        appendField(sb, "totalLootCoins", st.totalLootCoins(), false);
        appendField(sb, "bestRunCoins", st.bestRunCoins(), false);
        sb.append('}');

        appendRankings(sb, "topExtractions", s.topExtractions());
        appendRankings(sb, "topBestRunCoins", s.topBestRunCoins());
        appendRankings(sb, "topBossKills", s.topBossKills());

        appendField(sb, "adminMetricsLine", s.adminMetricsLine(), false);
        appendField(sb, "adminStatusLine", s.adminStatusLine(), false);
        appendStringArray(sb, "adminParticipantNames", s.adminParticipantNames());
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "noticeTone", s.noticeTone(), false);
        sb.append('}');
        return frame(MAGIC_S2C, sb.toString(), MAX_S2C_BYTES, "raid_ui_s2c");
    }

    public static RaidUiSnapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "raid_ui_s2c");
        return new RaidUiSnapshot(
                asBoolean(map.get("open"), false),
                asLong(map.get("seq"), 0L),
                asInt(map.get("initialTab"), -1),
                asBoolean(map.get("isAdmin"), false),
                asLong(map.get("balanceMinor"), -1L),
                asLong(map.get("minorPerCoin"), 100L),
                asString(map.get("rankName")),
                asBoolean(map.get("inRaidWorld"), false),
                asString(map.get("runState")),
                asBoolean(map.get("runBusy"), false),
                asString(map.get("activeRunId")),
                asString(map.get("activeRunTier")),
                asString(map.get("activeRunTierName")),
                asLong(map.get("activeRunRemainingSec"), 0L),
                asInt(map.get("activeRunParticipants"), 0),
                asBoolean(map.get("canJoinActiveRun"), false),
                asBoolean(map.get("canCancelWait"), false),
                asString(map.get("selectedTier")),
                parseTiers(map.get("tiers")),
                asBoolean(map.get("inParty"), false),
                asBoolean(map.get("isPartyLeader"), false),
                asBoolean(map.get("partyAllReady"), false),
                asInt(map.get("partyMaxMembers"), 4),
                parsePartyMembers(map.get("partyMembers")),
                parseIncomingInvites(map.get("incomingInvites")),
                parseOnlineCandidates(map.get("onlineCandidates")),
                asInt(map.get("carriedArtifactCount"), 0),
                asLong(map.get("carriedArtifactCoins"), 0L),
                asBoolean(map.get("exchangeInFlight"), false),
                parsePersonalStats(map.get("stats")),
                parseRankings(map.get("topExtractions"), "topExtractions"),
                parseRankings(map.get("topBestRunCoins"), "topBestRunCoins"),
                parseRankings(map.get("topBossKills"), "topBossKills"),
                asString(map.get("adminMetricsLine")),
                asString(map.get("adminStatusLine")),
                parseStringList(
                        map.get("adminParticipantNames"),
                        RaidUiSnapshot.MAX_PARTICIPANTS,
                        RaidUiSnapshot.MAX_NAME_CHARS),
                asString(map.get("notice")),
                asString(map.get("noticeTone")));
    }

    public static byte[] encodeActionC2S(RaidUiAction action) {
        if (action == null || !action.isValid()) {
            throw new IllegalArgumentException("invalid raid_ui_c2s action: " + action);
        }
        StringBuilder sb = new StringBuilder(128);
        sb.append('{');
        appendField(sb, "action", action.action(), true);
        appendField(sb, "arg", action.arg(), false);
        sb.append('}');
        return frame(MAGIC_C2S, sb.toString(), MAX_C2S_BYTES, "raid_ui_c2s");
    }

    public static RaidUiAction decodeActionC2S(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "raid_ui_c2s");
        RaidUiAction action =
                new RaidUiAction(asString(map.get("action")), asString(map.get("arg")));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid raid_ui_c2s action: " + action);
        }
        return action;
    }

    private static void appendRankings(StringBuilder sb, String key, List<RankingRow> rows) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (i > 0) sb.append(',');
                RankingRow r = rows.get(i);
                sb.append('{');
                appendField(sb, "name", r.name(), true);
                appendField(sb, "score", r.score(), false);
                appendField(sb, "rankName", r.rankName(), false);
                sb.append('}');
            }
        }
        sb.append(']');
    }

    private static List<TierInfo> parseTiers(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("tiers must be array");
        }
        if (list.size() > RaidUiSnapshot.MAX_TIERS) {
            throw new IllegalArgumentException("tiers exceeds max " + RaidUiSnapshot.MAX_TIERS);
        }
        List<TierInfo> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("tier entry must be object");
            }
            out.add(
                    new TierInfo(
                            asString(m.get("id")),
                            asString(m.get("displayName")),
                            asInt(m.get("floors"), 0),
                            asInt(m.get("durationSec"), 0),
                            asLong(m.get("entryCostCoins"), 0L),
                            asInt(m.get("cooldownSec"), 0),
                            asLong(m.get("cooldownRemainingSec"), 0L),
                            asBoolean(m.get("hasMutator"), false),
                            asString(m.get("bossName")),
                            asLong(m.get("expectedMinCoins"), 0L),
                            asLong(m.get("expectedMaxCoins"), 0L),
                            asInt(m.get("fastestClearSec"), 0),
                            // B-275 §2.6: 弱点は任意キー（欠落時は空文字）。
                            asString(m.get("bossWeakness")),
                            asString(m.get("bossWeaknessDisplay"))));
        }
        return List.copyOf(out);
    }

    private static List<PartyMemberInfo> parsePartyMembers(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("partyMembers must be array");
        }
        if (list.size() > RaidUiSnapshot.MAX_PARTY_MEMBERS) {
            throw new IllegalArgumentException(
                    "partyMembers exceeds max " + RaidUiSnapshot.MAX_PARTY_MEMBERS);
        }
        List<PartyMemberInfo> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("partyMember entry must be object");
            }
            out.add(
                    new PartyMemberInfo(
                            asString(m.get("uuid")),
                            asString(m.get("name")),
                            asBoolean(m.get("leader"), false),
                            asBoolean(m.get("ready"), false),
                            asBoolean(m.get("online"), false)));
        }
        return List.copyOf(out);
    }

    private static List<IncomingInviteInfo> parseIncomingInvites(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("incomingInvites must be array");
        }
        if (list.size() > RaidUiSnapshot.MAX_INVITES) {
            throw new IllegalArgumentException(
                    "incomingInvites exceeds max " + RaidUiSnapshot.MAX_INVITES);
        }
        List<IncomingInviteInfo> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("incomingInvite entry must be object");
            }
            out.add(
                    new IncomingInviteInfo(
                            asString(m.get("leaderUuid")),
                            asString(m.get("leaderName")),
                            asString(m.get("tierName")),
                            asInt(m.get("memberCount"), 0),
                            asInt(m.get("maxMembers"), 0),
                            asLong(m.get("expiresInSec"), 0L)));
        }
        return List.copyOf(out);
    }

    private static List<OnlineCandidateInfo> parseOnlineCandidates(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("onlineCandidates must be array");
        }
        if (list.size() > RaidUiSnapshot.MAX_CANDIDATES) {
            throw new IllegalArgumentException(
                    "onlineCandidates exceeds max " + RaidUiSnapshot.MAX_CANDIDATES);
        }
        List<OnlineCandidateInfo> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("onlineCandidate entry must be object");
            }
            out.add(
                    new OnlineCandidateInfo(
                            asString(m.get("uuid")),
                            asString(m.get("name")),
                            asBoolean(m.get("alreadyInvited"), false)));
        }
        return List.copyOf(out);
    }

    private static PersonalStats parsePersonalStats(Object raw) {
        if (raw == null) {
            return PersonalStats.EMPTY;
        }
        if (!(raw instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("stats must be object");
        }
        return new PersonalStats(
                asInt(m.get("runsStarted"), 0),
                asInt(m.get("extractions"), 0),
                asInt(m.get("deaths"), 0),
                asInt(m.get("timeouts"), 0),
                asInt(m.get("bossKills"), 0),
                asLong(m.get("totalLootCoins"), 0L),
                asLong(m.get("bestRunCoins"), 0L));
    }

    private static List<RankingRow> parseRankings(Object raw, String fieldName) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException(fieldName + " must be array");
        }
        if (list.size() > RaidUiSnapshot.MAX_RANKINGS) {
            throw new IllegalArgumentException(
                    fieldName + " exceeds max " + RaidUiSnapshot.MAX_RANKINGS);
        }
        List<RankingRow> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException(fieldName + " entry must be object");
            }
            out.add(
                    new RankingRow(
                            asString(m.get("name")),
                            asLong(m.get("score"), 0L),
                            asString(m.get("rankName"))));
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
            String s = asString(elem);
            out.add(s.length() > maxChars ? s.substring(0, maxChars) : s);
        }
        return List.copyOf(out);
    }

    private static byte[] frame(int magic, String json, int maxBytes, String label) {
        byte[] utf8 = json.getBytes(StandardCharsets.UTF_8);
        if (HEADER_BYTES + utf8.length > maxBytes) {
            throw new IllegalArgumentException(
                    label
                            + " payload exceeds "
                            + maxBytes
                            + " bytes: "
                            + (HEADER_BYTES + utf8.length));
        }
        ByteBuffer buf = ByteBuffer.allocate(HEADER_BYTES + utf8.length);
        buf.putInt(magic);
        buf.put((byte) PROTOCOL_VERSION);
        buf.put(utf8);
        return buf.array();
    }

    private static Map<?, ?> parseFrameObject(
            byte[] payload, int expectedMagic, int maxBytes, String label) {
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
