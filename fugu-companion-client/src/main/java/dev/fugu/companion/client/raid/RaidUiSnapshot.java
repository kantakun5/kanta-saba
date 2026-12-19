package dev.fugu.companion.client.raid;

import java.util.ArrayList;
import java.util.List;

/**
 * Client-side immutable snapshot decoded from {@code fugu:raid_ui_s2c} ({@code FRU1} v1).
 * Field names, caps, and semantics match server {@code dev.fugu.raid.RaidUiWireCodec} verbatim.
 */
public record RaidUiSnapshot(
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
        PersonalStats stats,
        List<RankingRow> topExtractions,
        List<RankingRow> topBestRunCoins,
        List<RankingRow> topBossKills,
        String adminMetricsLine,
        String adminStatusLine,
        List<String> adminParticipantNames,
        String notice,
        String noticeTone) {

    public static final int MAX_TIERS = 8;
    public static final int MAX_PARTY_MEMBERS = 8;
    public static final int MAX_INVITES = 16;
    public static final int MAX_CANDIDATES = 32;
    public static final int MAX_RANKINGS = 10;
    public static final int MAX_PARTICIPANTS = 32;
    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_BOSS_NAME_CHARS = 96;
    public static final int MAX_TEXT_CHARS = 256;
    public static final int MAX_LINE_CHARS = 512;

    /**
     * レイド難易度情報（B-275 §2.6 でボス弱点の任意フィールドを末尾追加）。
     *
     * <p>既存 12 引数構築は overload として残し、{@code bossWeakness} /
     * {@code bossWeaknessDisplay} は旧サーバー（キー欠落）時に空文字へフォールバックする。</p>
     */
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
            int fastestClearSec,
            String bossWeakness,
            String bossWeaknessDisplay) {
        public TierInfo {
            id = safeStr(id, 32);
            displayName = safeStr(displayName, MAX_NAME_CHARS);
            floors = Math.max(0, floors);
            durationSec = Math.max(0, durationSec);
            entryCostCoins = Math.max(0L, entryCostCoins);
            cooldownSec = Math.max(0, cooldownSec);
            cooldownRemainingSec = Math.max(0L, cooldownRemainingSec);
            bossName = safeStr(bossName, MAX_BOSS_NAME_CHARS);
            expectedMinCoins = Math.max(0L, expectedMinCoins);
            expectedMaxCoins = Math.max(expectedMinCoins, expectedMaxCoins);
            fastestClearSec = Math.max(0, fastestClearSec);
            bossWeakness = safeStr(bossWeakness, 32);
            bossWeaknessDisplay = safeStr(bossWeaknessDisplay, 32);
        }

        /** 既存 12 引数構築（弱点なし）。 */
        public TierInfo(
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
            this(
                    id,
                    displayName,
                    floors,
                    durationSec,
                    entryCostCoins,
                    cooldownSec,
                    cooldownRemainingSec,
                    hasMutator,
                    bossName,
                    expectedMinCoins,
                    expectedMaxCoins,
                    fastestClearSec,
                    "",
                    "");
        }

        /** 弱点表示ラベル（表示名優先、なければコード。弱点なしは空文字）。 */
        public String bossWeaknessLabel() {
            if (!bossWeaknessDisplay.isBlank()) {
                return bossWeaknessDisplay;
            }
            return bossWeakness;
        }
    }

    public record PartyMemberInfo(
            String uuid, String name, boolean leader, boolean ready, boolean online) {
        public PartyMemberInfo {
            uuid = safeStr(uuid, 48);
            name = safeStr(name, MAX_NAME_CHARS);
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
            leaderName = safeStr(leaderName, MAX_NAME_CHARS);
            tierName = safeStr(tierName, MAX_NAME_CHARS);
            memberCount = Math.max(0, memberCount);
            maxMembers = Math.max(0, maxMembers);
            expiresInSec = Math.max(0L, expiresInSec);
        }
    }

    public record OnlineCandidateInfo(String uuid, String name, boolean alreadyInvited) {
        public OnlineCandidateInfo {
            uuid = safeStr(uuid, 48);
            name = safeStr(name, MAX_NAME_CHARS);
        }
    }

    public record PersonalStats(
            int runsStarted,
            int extractions,
            int deaths,
            int timeouts,
            int bossKills,
            long totalLootCoins,
            long bestRunCoins) {
        public static final PersonalStats EMPTY = new PersonalStats(0, 0, 0, 0, 0, 0L, 0L);

        public PersonalStats {
            runsStarted = Math.max(0, runsStarted);
            extractions = Math.max(0, extractions);
            deaths = Math.max(0, deaths);
            timeouts = Math.max(0, timeouts);
            bossKills = Math.max(0, bossKills);
            totalLootCoins = Math.max(0L, totalLootCoins);
            bestRunCoins = Math.max(0L, bestRunCoins);
        }
    }

    public record RankingRow(String name, long score, String rankName) {
        public RankingRow {
            name = safeStr(name, MAX_NAME_CHARS);
            score = Math.max(0L, score);
            rankName = safeStr(rankName, MAX_NAME_CHARS);
        }
    }

    public RaidUiSnapshot {
        seq = Math.max(0L, seq);
        initialTab = Math.max(-1, Math.min(4, initialTab));
        balanceMinor = Math.max(-1L, balanceMinor);
        minorPerCoin = minorPerCoin <= 0L ? 100L : minorPerCoin;
        rankName = safeStr(rankName, MAX_NAME_CHARS);
        runState = safeStr(runState, 32);
        activeRunId = safeStr(activeRunId, 64);
        activeRunTier = safeStr(activeRunTier, 32);
        activeRunTierName = safeStr(activeRunTierName, MAX_NAME_CHARS);
        activeRunRemainingSec = Math.max(0L, activeRunRemainingSec);
        activeRunParticipants = Math.max(0, activeRunParticipants);
        selectedTier = safeStr(selectedTier, 32);
        tiers = copyCapped(tiers, MAX_TIERS);
        partyMaxMembers = Math.max(0, partyMaxMembers);
        partyMembers = copyCapped(partyMembers, MAX_PARTY_MEMBERS);
        incomingInvites = copyCapped(incomingInvites, MAX_INVITES);
        onlineCandidates = copyCapped(onlineCandidates, MAX_CANDIDATES);
        carriedArtifactCount = Math.max(0, carriedArtifactCount);
        carriedArtifactCoins = Math.max(0L, carriedArtifactCoins);
        stats = stats == null ? PersonalStats.EMPTY : stats;
        topExtractions = copyCapped(topExtractions, MAX_RANKINGS);
        topBestRunCoins = copyCapped(topBestRunCoins, MAX_RANKINGS);
        topBossKills = copyCapped(topBossKills, MAX_RANKINGS);
        adminMetricsLine = safeStr(adminMetricsLine, MAX_LINE_CHARS);
        adminStatusLine = safeStr(adminStatusLine, MAX_LINE_CHARS);
        adminParticipantNames = copyCappedStrings(adminParticipantNames, MAX_PARTICIPANTS, MAX_NAME_CHARS);
        notice = safeStr(notice, MAX_TEXT_CHARS);
        noticeTone = safeStr(noticeTone, 16);
    }

    public int visibleTabCount() {
        return isAdmin ? 5 : 4;
    }

    public TierInfo selectedTierInfo() {
        for (TierInfo tier : tiers) {
            if (tier.id().equalsIgnoreCase(selectedTier)) {
                return tier;
            }
        }
        return tiers.isEmpty() ? null : tiers.get(0);
    }

    public static RaidUiSnapshot closed() {
        return new RaidUiSnapshot(
                false,
                0L,
                -1,
                false,
                -1L,
                100L,
                "",
                false,
                "IDLE",
                false,
                "",
                "",
                "",
                0L,
                0,
                false,
                false,
                "",
                List.of(),
                false,
                false,
                false,
                4,
                List.of(),
                List.of(),
                List.of(),
                0,
                0L,
                false,
                PersonalStats.EMPTY,
                List.of(),
                List.of(),
                List.of(),
                "",
                "",
                List.of(),
                "",
                "info");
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
        List<T> filtered = new ArrayList<>(Math.min(max, items.size()));
        for (T item : items) {
            if (item != null) {
                filtered.add(item);
                if (filtered.size() >= max) {
                    break;
                }
            }
        }
        return List.copyOf(filtered);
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
}
