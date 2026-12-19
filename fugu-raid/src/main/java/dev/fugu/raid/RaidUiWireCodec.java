package dev.fugu.raid;

import dev.fugu.api.combat.BossElement;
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
 * Bidirectional binary framing + UTF-8 JSON codec for Fugu Raid Companion UI:
 * <ul>
 *   <li>S2C {@code fugu:raid_ui_s2c} (4B magic {@code FRU1} + 1B version 1 + UTF-8 JSON)
 *   <li>C2S {@code fugu:raid_ui_c2s} (4B magic {@code FRA1} + 1B version 1 + UTF-8 JSON)
 * </ul>
 */
public final class RaidUiWireCodec {
    public static final String S2C_CHANNEL = "fugu:raid_ui_s2c";
    public static final String C2S_CHANNEL = "fugu:raid_ui_c2s";
    public static final int MAGIC_S2C = 0x46525531; // FRU1
    public static final int MAGIC_C2S = 0x46524131; // FRA1
    public static final int PROTOCOL_VERSION = 1;
    public static final int HEADER_BYTES = 5;
    public static final int MAX_S2C_BYTES = 131_072;
    public static final int MAX_C2S_BYTES = 4_096;

    public static final int MAX_ARG_CHARS = 64;
    public static final int MAX_TIERS = 8;
    public static final int MAX_PARTY_MEMBERS = 8;
    public static final int MAX_INCOMING_INVITES = 16;
    public static final int MAX_CANDIDATES = 32;
    public static final int MAX_RANKING_ROWS = 10;
    public static final int MAX_PARTICIPANTS = 32;
    public static final int MAX_NOTICE_CHARS = 256;
    public static final int MAX_LINE_CHARS = 512;

    public static final Set<String> VALID_ACTIONS =
            Set.of(
                    "refresh",
                    "close",
                    "select_tier",
                    "start_run",
                    "join_run",
                    "cancel_wait",
                    "party_create",
                    "party_leave",
                    "party_ready",
                    "party_invite",
                    "party_accept",
                    "party_kick",
                    "sell_artifacts",
                    "open_classic",
                    "op_end",
                    "op_rebuild",
                    "op_resetcd",
                    "op_give_samples");

    public static final Set<String> ADMIN_ACTIONS =
            Set.of("op_end", "op_rebuild", "op_resetcd", "op_give_samples");

    private RaidUiWireCodec() {}

    public record TierInfo(
            String id,
            String displayName,
            int floors,
            int durationSec,
            long entryCostCoins,
            int cooldownSec,
            long cooldownRemainingSec,
            boolean hasMutator,
            String bossName,
            long expectedMinCoins,
            long expectedMaxCoins,
            int fastestClearSec) {
        public TierInfo {
            id = safeStr(id, 32);
            displayName = safeStr(displayName, 64);
            floors = Math.max(0, floors);
            durationSec = Math.max(0, durationSec);
            entryCostCoins = Math.max(0L, entryCostCoins);
            cooldownSec = Math.max(0, cooldownSec);
            cooldownRemainingSec = Math.max(0L, cooldownRemainingSec);
            bossName = safeStr(bossName, 96);
            expectedMinCoins = Math.max(0L, expectedMinCoins);
            expectedMaxCoins = Math.max(0L, expectedMaxCoins);
            fastestClearSec = Math.max(0, fastestClearSec);
        }
    }

    public record PartyMemberInfo(
            String uuid, String name, boolean leader, boolean ready, boolean online) {
        public PartyMemberInfo {
            uuid = safeStr(uuid, 48);
            name = safeStr(name, 32);
        }
    }

    public record IncomingInviteInfo(
            String leaderUuid,
            String leaderName,
            String tierName,
            int memberCount,
            int maxMembers,
            long expiresInSec) {
        public IncomingInviteInfo {
            leaderUuid = safeStr(leaderUuid, 48);
            leaderName = safeStr(leaderName, 32);
            tierName = safeStr(tierName, 64);
            memberCount = Math.max(0, memberCount);
            maxMembers = Math.max(1, maxMembers);
            expiresInSec = Math.max(0L, expiresInSec);
        }
    }

    public record OnlineCandidateInfo(String uuid, String name, boolean alreadyInvited) {
        public OnlineCandidateInfo {
            uuid = safeStr(uuid, 48);
            name = safeStr(name, 32);
        }
    }

    public record PlayerStatsInfo(
            int runsStarted,
            int extractions,
            int deaths,
            int timeouts,
            int bossKills,
            long totalLootCoins,
            long bestRunCoins) {
        public PlayerStatsInfo {
            runsStarted = Math.max(0, runsStarted);
            extractions = Math.max(0, extractions);
            deaths = Math.max(0, deaths);
            timeouts = Math.max(0, timeouts);
            bossKills = Math.max(0, bossKills);
            totalLootCoins = Math.max(0L, totalLootCoins);
            bestRunCoins = Math.max(0L, bestRunCoins);
        }

        public static PlayerStatsInfo empty() {
            return new PlayerStatsInfo(0, 0, 0, 0, 0, 0L, 0L);
        }
    }

    public record RankingRowInfo(String name, long score, String rankName) {
        public RankingRowInfo {
            name = safeStr(name, 32);
            score = Math.max(0L, score);
            rankName = safeStr(rankName, 64);
        }
    }

    public record Snapshot(
            boolean open,
            long seq,
            int initialTab,
            boolean isAdmin,
            long balanceMinor,
            long minorPerCoin,
            String rankName,
            boolean inRaidWorld,
            String runState,
            boolean runBusy,
            String activeRunId,
            String activeRunTier,
            String activeRunTierName,
            long activeRunRemainingSec,
            int activeRunParticipants,
            boolean canJoinActiveRun,
            boolean canCancelWait,
            String selectedTier,
            List<TierInfo> tiers,
            boolean inParty,
            boolean isPartyLeader,
            boolean partyAllReady,
            int partyMaxMembers,
            List<PartyMemberInfo> partyMembers,
            List<IncomingInviteInfo> incomingInvites,
            List<OnlineCandidateInfo> onlineCandidates,
            int carriedArtifactCount,
            long carriedArtifactCoins,
            boolean exchangeInFlight,
            PlayerStatsInfo stats,
            List<RankingRowInfo> topExtractions,
            List<RankingRowInfo> topBestRunCoins,
            List<RankingRowInfo> topBossKills,
            String adminMetricsLine,
            String adminStatusLine,
            List<String> adminParticipantNames,
            String notice,
            String noticeTone) {
        public Snapshot {
            seq = Math.max(0L, seq);
            initialTab = clampInitialTab(initialTab, isAdmin);
            balanceMinor = balanceMinor < 0L ? -1L : balanceMinor;
            minorPerCoin = Math.max(1L, minorPerCoin);
            rankName = safeStr(rankName, 64);
            runState = safeStr(runState, 32);
            activeRunId = safeStr(activeRunId, 64);
            activeRunTier = safeStr(activeRunTier, 32);
            activeRunTierName = safeStr(activeRunTierName, 64);
            activeRunRemainingSec = Math.max(0L, activeRunRemainingSec);
            activeRunParticipants = Math.max(0, activeRunParticipants);
            selectedTier = safeStr(selectedTier, 32);
            tiers = copyCapped(tiers, MAX_TIERS);
            partyMaxMembers = Math.max(1, partyMaxMembers);
            partyMembers = copyCapped(partyMembers, MAX_PARTY_MEMBERS);
            incomingInvites = copyCapped(incomingInvites, MAX_INCOMING_INVITES);
            onlineCandidates = copyCapped(onlineCandidates, MAX_CANDIDATES);
            carriedArtifactCount = Math.max(0, carriedArtifactCount);
            carriedArtifactCoins = Math.max(0L, carriedArtifactCoins);
            stats = stats == null ? PlayerStatsInfo.empty() : stats;
            topExtractions = copyCapped(topExtractions, MAX_RANKING_ROWS);
            topBestRunCoins = copyCapped(topBestRunCoins, MAX_RANKING_ROWS);
            topBossKills = copyCapped(topBossKills, MAX_RANKING_ROWS);
            if (!isAdmin) {
                adminMetricsLine = "";
                adminStatusLine = "";
                adminParticipantNames = List.of();
            } else {
                adminMetricsLine = safeStr(adminMetricsLine, MAX_LINE_CHARS);
                adminStatusLine = safeStr(adminStatusLine, MAX_LINE_CHARS);
                adminParticipantNames = copyCappedStrings(adminParticipantNames, MAX_PARTICIPANTS, 32);
            }
            notice = safeStr(notice, MAX_NOTICE_CHARS);
            noticeTone = normalizeNoticeTone(noticeTone);
        }
    }

    public record Action(String action, String arg) {
        public Action {
            action = action == null ? "" : stripControls(action).trim().toLowerCase(Locale.ROOT);
            arg = arg == null ? "" : stripControls(arg).trim();
        }

        public boolean isValid() {
            return VALID_ACTIONS.contains(action) && arg.length() <= MAX_ARG_CHARS;
        }
    }

    public static byte[] encodeSnapshotS2C(Snapshot s) {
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
            // B-275 §2.6: 弱点は符号化時に id から導出する任意フィールド（未知 id は省略）。
            BossElement bossWeakness = bossWeaknessForTierId(t.id());
            if (bossWeakness != null) {
                appendField(sb, "bossWeakness", bossWeakness.id(), false);
                appendField(sb, "bossWeaknessDisplay", bossWeakness.displayJa(), false);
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
            OnlineCandidateInfo c = s.onlineCandidates().get(i);
            sb.append('{');
            appendField(sb, "uuid", c.uuid(), true);
            appendField(sb, "name", c.name(), false);
            appendField(sb, "alreadyInvited", c.alreadyInvited(), false);
            sb.append('}');
        }
        sb.append(']');

        appendField(sb, "carriedArtifactCount", s.carriedArtifactCount(), false);
        appendField(sb, "carriedArtifactCoins", s.carriedArtifactCoins(), false);
        appendField(sb, "exchangeInFlight", s.exchangeInFlight(), false);

        PlayerStatsInfo st = s.stats();
        sb.append(",\"stats\":{");
        appendField(sb, "runsStarted", st.runsStarted(), true);
        appendField(sb, "extractions", st.extractions(), false);
        appendField(sb, "deaths", st.deaths(), false);
        appendField(sb, "timeouts", st.timeouts(), false);
        appendField(sb, "bossKills", st.bossKills(), false);
        appendField(sb, "totalLootCoins", st.totalLootCoins(), false);
        appendField(sb, "bestRunCoins", st.bestRunCoins(), false);
        sb.append('}');

        appendRankingArray(sb, "topExtractions", s.topExtractions());
        appendRankingArray(sb, "topBestRunCoins", s.topBestRunCoins());
        appendRankingArray(sb, "topBossKills", s.topBossKills());

        appendField(sb, "adminMetricsLine", s.adminMetricsLine(), false);
        appendField(sb, "adminStatusLine", s.adminStatusLine(), false);
        appendStringArray(sb, "adminParticipantNames", s.adminParticipantNames());
        appendField(sb, "notice", s.notice(), false);
        appendField(sb, "noticeTone", s.noticeTone(), false);
        sb.append('}');
        return frame(MAGIC_S2C, sb.toString(), MAX_S2C_BYTES, "raid_ui_s2c");
    }

    public static Snapshot decodeSnapshotS2C(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_S2C, MAX_S2C_BYTES, "raid_ui_s2c");
        boolean isAdmin = asBoolean(map.get("isAdmin"), false);
        return new Snapshot(
                asBoolean(map.get("open"), false),
                asLong(map.get("seq"), 0L),
                asInt(map.get("initialTab"), -1),
                isAdmin,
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
                asInt(map.get("partyMaxMembers"), RaidParty.MAX_MEMBERS),
                parsePartyMembers(map.get("partyMembers")),
                parseIncomingInvites(map.get("incomingInvites")),
                parseOnlineCandidates(map.get("onlineCandidates")),
                asInt(map.get("carriedArtifactCount"), 0),
                asLong(map.get("carriedArtifactCoins"), 0L),
                asBoolean(map.get("exchangeInFlight"), false),
                parseStats(map.get("stats")),
                parseRankings(map.get("topExtractions")),
                parseRankings(map.get("topBestRunCoins")),
                parseRankings(map.get("topBossKills")),
                asString(map.get("adminMetricsLine")),
                asString(map.get("adminStatusLine")),
                parseStringList(map.get("adminParticipantNames"), MAX_PARTICIPANTS, 32),
                asString(map.get("notice")),
                asString(map.get("noticeTone")));
    }

    public static byte[] encodeActionC2S(Action action) {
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

    public static Action decodeActionC2S(byte[] payload) {
        Map<?, ?> map = parseFrameObject(payload, MAGIC_C2S, MAX_C2S_BYTES, "raid_ui_c2s");
        Action action = new Action(asString(map.get("action")), asString(map.get("arg")));
        if (!action.isValid()) {
            throw new IllegalArgumentException("invalid raid_ui_c2s action: " + action);
        }
        return action;
    }

    /**
     * Tier ID（{@code TIER_1}..{@code TIER_4}）からボスの弱点属性を導出する。
     * 未知・不正な ID の場合は {@code null}（フィールド省略）。
     */
    static BossElement bossWeaknessForTierId(String tierId) {
        if (tierId == null || tierId.isBlank()) {
            return null;
        }
        try {
            RaidTier tier = RaidTier.valueOf(tierId.trim().toUpperCase(Locale.ROOT));
            return RaidBossArchetype.forTier(tier).weakness();
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static int clampInitialTab(int rawTab, boolean isAdmin) {
        if (rawTab < -1 || rawTab > 4) {
            return -1;
        }
        if (!isAdmin && rawTab == 4) {
            return 0;
        }
        return rawTab;
    }

    private static String normalizeNoticeTone(String raw) {
        if (raw == null) {
            return "info";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "ok", "warn", "danger" -> lower;
            default -> "info";
        };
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

    private static List<TierInfo> parseTiers(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("tiers must be array");
        }
        if (list.size() > MAX_TIERS) {
            throw new IllegalArgumentException("tiers exceeds max " + MAX_TIERS);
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
                            asInt(m.get("fastestClearSec"), 0)));
        }
        return List.copyOf(out);
    }

    private static List<PartyMemberInfo> parsePartyMembers(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("partyMembers must be array");
        }
        if (list.size() > MAX_PARTY_MEMBERS) {
            throw new IllegalArgumentException("partyMembers exceeds max " + MAX_PARTY_MEMBERS);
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
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("incomingInvites must be array");
        }
        if (list.size() > MAX_INCOMING_INVITES) {
            throw new IllegalArgumentException("incomingInvites exceeds max " + MAX_INCOMING_INVITES);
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
                            asInt(m.get("maxMembers"), RaidParty.MAX_MEMBERS),
                            asLong(m.get("expiresInSec"), 0L)));
        }
        return List.copyOf(out);
    }

    private static List<OnlineCandidateInfo> parseOnlineCandidates(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("onlineCandidates must be array");
        }
        if (list.size() > MAX_CANDIDATES) {
            throw new IllegalArgumentException("onlineCandidates exceeds max " + MAX_CANDIDATES);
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

    private static PlayerStatsInfo parseStats(Object raw) {
        if (raw == null) {
            return PlayerStatsInfo.empty();
        }
        if (!(raw instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("stats must be object");
        }
        return new PlayerStatsInfo(
                asInt(m.get("runsStarted"), 0),
                asInt(m.get("extractions"), 0),
                asInt(m.get("deaths"), 0),
                asInt(m.get("timeouts"), 0),
                asInt(m.get("bossKills"), 0),
                asLong(m.get("totalLootCoins"), 0L),
                asLong(m.get("bestRunCoins"), 0L));
    }

    private static List<RankingRowInfo> parseRankings(Object raw) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("rankings must be array");
        }
        if (list.size() > MAX_RANKING_ROWS) {
            throw new IllegalArgumentException("rankings exceeds max " + MAX_RANKING_ROWS);
        }
        List<RankingRowInfo> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            if (!(elem instanceof Map<?, ?> m)) {
                throw new IllegalArgumentException("ranking entry must be object");
            }
            out.add(
                    new RankingRowInfo(
                            asString(m.get("name")),
                            asLong(m.get("score"), 0L),
                            asString(m.get("rankName"))));
        }
        return List.copyOf(out);
    }

    private static List<String> parseStringList(Object raw, int maxSize, int maxChars) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("expected string array");
        }
        if (list.size() > maxSize) {
            throw new IllegalArgumentException("array exceeds max " + maxSize);
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object elem : list) {
            out.add(safeStr(asString(elem), maxChars));
        }
        return List.copyOf(out);
    }

    private static void appendRankingArray(
            StringBuilder sb, String key, List<RankingRowInfo> rows) {
        sb.append(',');
        appendJsonString(sb, key);
        sb.append(":[");
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                if (i > 0) sb.append(',');
                RankingRowInfo r = rows.get(i);
                sb.append('{');
                appendField(sb, "name", r.name(), true);
                appendField(sb, "score", r.score(), false);
                appendField(sb, "rankName", r.rankName(), false);
                sb.append('}');
            }
        }
        sb.append(']');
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

    private static String decodeUtf8Strict(byte[] bytes, int offset, int length) {
        try {
            CharBuffer cb =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(bytes, offset, length));
            return cb.toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid UTF-8 JSON", ex);
        }
    }

    private static String asString(Object value) {
        if (value == null) return "";
        if (value instanceof String s) return s;
        throw new IllegalArgumentException("expected string, got: " + value);
    }

    private static boolean asBoolean(Object value, boolean fallback) {
        if (value == null) return fallback;
        if (value instanceof Boolean b) return b;
        throw new IllegalArgumentException("expected boolean, got: " + value);
    }

    private static int asInt(Object value, int fallback) {
        if (value == null) return fallback;
        if (value instanceof Integer i) return i;
        if (value instanceof Long l) {
            if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("int overflow: " + l);
            }
            return l.intValue();
        }
        throw new IllegalArgumentException("expected integer, got: " + value);
    }

    private static long asLong(Object value, long fallback) {
        if (value == null) return fallback;
        if (value instanceof Long l) return l;
        if (value instanceof Integer i) return i.longValue();
        throw new IllegalArgumentException("expected long, got: " + value);
    }

    private static String safeStr(String raw, int maxLen) {
        if (raw == null || raw.isEmpty() || maxLen <= 0) {
            return "";
        }
        String cleaned = stripControls(raw);
        return cleaned.length() <= maxLen ? cleaned : cleaned.substring(0, maxLen);
    }

    private static String stripControls(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static <T> List<T> copyCapped(List<T> src, int max) {
        if (src == null || src.isEmpty() || max <= 0) return List.of();
        List<T> out = new ArrayList<>(Math.min(src.size(), max));
        for (T item : src) {
            if (item == null) continue;
            out.add(item);
            if (out.size() >= max) break;
        }
        return List.copyOf(out);
    }

    private static List<String> copyCappedStrings(List<String> src, int maxItems, int maxChars) {
        if (src == null || src.isEmpty() || maxItems <= 0) return List.of();
        List<String> out = new ArrayList<>(Math.min(src.size(), maxItems));
        for (String item : src) {
            if (item == null) continue;
            out.add(safeStr(item, maxChars));
            if (out.size() >= maxItems) break;
        }
        return List.copyOf(out);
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
                                throw new IllegalArgumentException("incomplete unicode escape");
                            }
                            String hex = src.substring(pos, pos + 4);
                            pos += 4;
                            try {
                                out.append((char) Integer.parseInt(hex, 16));
                            } catch (NumberFormatException ex) {
                                throw new IllegalArgumentException("invalid unicode escape: " + hex, ex);
                            }
                        }
                        default -> throw new IllegalArgumentException("invalid escape: \\" + esc);
                    }
                } else {
                    if (c < 0x20) {
                        throw new IllegalArgumentException("unescaped control char in JSON string");
                    }
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string");
        }

        private Object parseLiteral(String literal, Object value) {
            if (!src.startsWith(literal, pos)) {
                throw new IllegalArgumentException("expected '" + literal + "' at " + pos);
            }
            pos += literal.length();
            return value;
        }

        private Number parseNumber() {
            int start = pos;
            if (peek('-')) pos++;
            if (pos >= src.length() || !isDigit(src.charAt(pos))) {
                throw new IllegalArgumentException("invalid JSON number at " + start);
            }
            if (src.charAt(pos) == '0') {
                pos++;
            } else {
                while (pos < src.length() && isDigit(src.charAt(pos))) pos++;
            }
            if (pos < src.length() && (src.charAt(pos) == '.' || src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                throw new IllegalArgumentException("floating-point numbers not supported at " + start);
            }
            String numStr = src.substring(start, pos);
            try {
                long l = Long.parseLong(numStr);
                if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) {
                    return (int) l;
                }
                return l;
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("invalid integer: " + numStr, ex);
            }
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private boolean peek(char expected) {
            return pos < src.length() && src.charAt(pos) == expected;
        }

        private void expect(char expected) {
            if (pos >= src.length() || src.charAt(pos) != expected) {
                throw new IllegalArgumentException("expected '" + expected + "' at " + pos);
            }
            pos++;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }
    }
}
