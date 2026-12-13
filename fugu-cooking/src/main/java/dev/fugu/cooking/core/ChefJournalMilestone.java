package dev.fugu.cooking.core;

import dev.fugu.cooking.catalog.SeasoningType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Chef's Journal milestones (案 B, B-185 v2 §4.2): 4 axes, 11 tiers, zero coin issuance.
 * Rewards are seasoning items only; titles are unlocked for free re-equipping.
 */
public enum ChefJournalMilestone {
    AI_DISCOVER_3("ai_discover_3", Axis.AI_DISCOVERIES, 3, "創作の見習い",
            Map.of(SeasoningType.SECRET_DASHI, 2)),
    AI_DISCOVER_10("ai_discover_10", Axis.AI_DISCOVERIES, 10, "創作の開拓者",
            Map.of(SeasoningType.SPECIAL_SPICE, 2)),
    AI_DISCOVER_25("ai_discover_25", Axis.AI_DISCOVERIES, 25, "無限レシピの巨匠",
            Map.of(SeasoningType.GOLD_LEAF, 2)),
    STAR3_5("star3_5", Axis.THREE_STAR_COOKS, 5, "丁寧な仕事人",
            Map.of(SeasoningType.SECRET_DASHI, 2)),
    STAR3_20("star3_20", Axis.THREE_STAR_COOKS, 20, "三ツ星の腕前",
            Map.of(SeasoningType.SPECIAL_SPICE, 3)),
    STAR3_50("star3_50", Axis.THREE_STAR_COOKS, 50, "極上料理の匠",
            Map.of(SeasoningType.GOLD_LEAF, 2, SeasoningType.SECRET_DASHI, 2)),
    HOST_3("host_3", Axis.FEAST_HOSPITALITY, 3, "小さな食卓の主",
            Map.of(SeasoningType.SECRET_DASHI, 2)),
    HOST_15("host_15", Axis.FEAST_HOSPITALITY, 15, "もてなしの達人",
            Map.of(SeasoningType.SPECIAL_SPICE, 3)),
    HOST_40("host_40", Axis.FEAST_HOSPITALITY, 40, "伝説の宴会王",
            Map.of(SeasoningType.GOLD_LEAF, 3)),
    STATIONS_3("stations_3", Axis.STATION_MASTERY, 3, "多芸な料理人",
            Map.of(SeasoningType.SPECIAL_SPICE, 2)),
    STATIONS_6("stations_6", Axis.STATION_MASTERY, 6, "六道具の匠",
            Map.of(SeasoningType.GOLD_LEAF, 3, SeasoningType.SPECIAL_SPICE, 2));

    /** Progress axes for the Chef's Journal (§4.2/§4.3 anti-cheat rules). */
    public enum Axis {
        AI_DISCOVERIES("AI創作初考案"),
        THREE_STAR_COOKS("丁寧な★★★調理"),
        FEAST_HOSPITALITY("大皿でもてなし"),
        STATION_MASTERY("調理器具マスタリー");

        private final String displayName;

        Axis(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    /** One seasoning grant line of a milestone reward. */
    public record SeasoningReward(SeasoningType seasoning, int amount) {
        public SeasoningReward {
            seasoning = seasoning == null ? SeasoningType.SECRET_DASHI : seasoning;
            amount = Math.max(1, amount);
        }
    }

    private static final Map<String, ChefJournalMilestone> BY_ID;

    static {
        Map<String, ChefJournalMilestone> map = new LinkedHashMap<>();
        for (ChefJournalMilestone value : values()) {
            map.put(value.id, value);
        }
        BY_ID = Collections.unmodifiableMap(map);
    }

    private final String id;
    private final Axis axis;
    private final int requiredCount;
    private final String title;
    private final Map<SeasoningType, Integer> rewards;

    ChefJournalMilestone(
            String id,
            Axis axis,
            int requiredCount,
            String title,
            Map<SeasoningType, Integer> rewards) {
        this.id = id;
        this.axis = axis;
        this.requiredCount = Math.max(0, requiredCount);
        this.title = title == null ? "" : title.strip();
        Map<SeasoningType, Integer> copy = new LinkedHashMap<>();
        if (rewards != null) {
            rewards.forEach((k, v) -> {
                if (k != null && v != null && v > 0) {
                    copy.put(k, v);
                }
            });
        }
        this.rewards = Collections.unmodifiableMap(copy);
    }

    public String id() {
        return id;
    }

    public Axis axis() {
        return axis;
    }

    public int requiredCount() {
        return requiredCount;
    }

    /** Alias for {@link #requiredCount()}. */
    public int threshold() {
        return requiredCount;
    }

    /** Alias for {@link #requiredCount()}. */
    public int required() {
        return requiredCount;
    }

    /** Unlocked title granted by this milestone. */
    public String title() {
        return title;
    }

    /** Alias for {@link #title()}. */
    public String unlockedTitle() {
        return title;
    }

    /** Seasoning grants (coins are never issued). */
    public Map<SeasoningType, Integer> rewards() {
        return rewards;
    }

    /** Alias for {@link #rewards()}. */
    public Map<SeasoningType, Integer> seasoningRewards() {
        return rewards;
    }

    /** Seasoning grants as a list, for GUI/item-grant callers preferring records. */
    public List<SeasoningReward> rewardList() {
        List<SeasoningReward> out = new ArrayList<>();
        rewards.forEach((seasoning, amount) -> out.add(new SeasoningReward(seasoning, amount)));
        return List.copyOf(out);
    }

    /** Alias for {@link #rewardList()}. */
    public List<SeasoningReward> seasoningRewardList() {
        return rewardList();
    }

    public boolean isAchieved(int progress) {
        return progress >= requiredCount;
    }

    /** Alias for {@link #isAchieved(int)}. */
    public boolean isUnlocked(int progress) {
        return isAchieved(progress);
    }

    /** Alias for {@link #isAchieved(int)}. */
    public boolean meets(int progress) {
        return isAchieved(progress);
    }

    public static Optional<ChefJournalMilestone> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        String norm = id.strip().toLowerCase(Locale.ROOT);
        ChefJournalMilestone direct = BY_ID.get(norm);
        if (direct != null) {
            return Optional.of(direct);
        }
        try {
            return Optional.of(ChefJournalMilestone.valueOf(norm.toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
    }

    public static List<ChefJournalMilestone> forAxis(Axis axis) {
        if (axis == null) {
            return List.of();
        }
        List<ChefJournalMilestone> out = new ArrayList<>();
        for (ChefJournalMilestone milestone : values()) {
            if (milestone.axis == axis) {
                out.add(milestone);
            }
        }
        return List.copyOf(out);
    }

    public static List<ChefJournalMilestone> unlockedFor(Axis axis, int progress) {
        List<ChefJournalMilestone> out = new ArrayList<>();
        for (ChefJournalMilestone milestone : forAxis(axis)) {
            if (milestone.isAchieved(progress)) {
                out.add(milestone);
            }
        }
        return List.copyOf(out);
    }

    /** Progress value relevant to {@code milestone}'s axis. */
    public static int progressFor(
            ChefJournalMilestone milestone,
            int aiDiscoveries,
            int threeStarCooks,
            int feastGuestsServed,
            int masteredStationCount) {
        if (milestone == null) {
            return 0;
        }
        int raw = switch (milestone.axis) {
            case AI_DISCOVERIES -> aiDiscoveries;
            case THREE_STAR_COOKS -> threeStarCooks;
            case FEAST_HOSPITALITY -> feastGuestsServed;
            case STATION_MASTERY -> masteredStationCount;
        };
        return Math.max(0, raw);
    }

    public static boolean isUnlocked(
            ChefJournalMilestone milestone,
            int aiDiscoveries,
            int threeStarCooks,
            int feastGuestsServed,
            int masteredStationCount) {
        if (milestone == null) {
            return false;
        }
        return milestone.isAchieved(
                progressFor(milestone, aiDiscoveries, threeStarCooks, feastGuestsServed, masteredStationCount));
    }

    /** Achieved but not yet claimed milestones for the given counters. */
    public static List<ChefJournalMilestone> newlyUnlocked(
            Set<String> claimedIds,
            int aiDiscoveries,
            int threeStarCooks,
            int feastGuestsServed,
            int masteredStationCount) {
        Set<String> claimed = claimedIds == null ? Set.of() : claimedIds;
        List<ChefJournalMilestone> out = new ArrayList<>();
        for (ChefJournalMilestone milestone : values()) {
            if (claimed.contains(milestone.id)) {
                continue;
            }
            if (isUnlocked(milestone, aiDiscoveries, threeStarCooks, feastGuestsServed, masteredStationCount)) {
                out.add(milestone);
            }
        }
        return List.copyOf(out);
    }
}
