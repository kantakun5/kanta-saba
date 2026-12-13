package dev.fugu.cooking.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class CoreConfigRankAndCapsTest {
    @Test
    void configDefaultsAndYamlOverrides() {
        CookingConfig def = CookingConfig.defaults();
        assertEquals("fugu_coin", def.currencyId());
        assertEquals(2, def.currencyScale());
        assertEquals(10_000L, def.toMinor(100L));
        assertEquals("sarashina3-nano", def.aiModel());
        assertEquals(30, def.aiDailyLimit());
        assertEquals(10, def.aiCooldownSeconds());
        assertFalse(def.resourcePackRequired());

        // B-185 v2 defaults
        assertEquals(100L, def.aiOverflowCostCoins());
        assertEquals(4, def.maxStationsPerTypePerPlayer());
        assertEquals(120, def.smokerStage1Seconds());
        assertEquals(240, def.smokerStage2Seconds());
        assertEquals(360, def.smokerStage3Seconds());
        assertEquals(100L, def.secretDashiCoins());
        assertEquals(200L, def.specialSpiceCoins());
        assertEquals(500L, def.goldLeafCoins());
        assertEquals(500L, def.ironSkilletCoins());
        assertEquals(500L, def.cuttingBoardCoins());
        assertEquals(800L, def.stoneOvenCoins());
        assertEquals(400L, def.cafeCounterCoins());
        assertEquals(600L, def.smokerHearthCoins());
        assertEquals(500L, def.utensilPriceCoins(UtensilType.IRON_SKILLET));
        assertEquals(500L, def.utensilPriceCoins(UtensilType.CUTTING_BOARD));
        assertEquals(800L, def.utensilPriceCoins(UtensilType.STONE_OVEN));
        assertEquals(400L, def.utensilPriceCoins(UtensilType.CAFE_COUNTER));
        assertEquals(600L, def.utensilPriceCoins(UtensilType.SMOKER_HEARTH));
        assertEquals(0L, def.utensilPriceCoins(null));
        // Legacy dex coin rewards are abolished in v2.
        assertEquals(0L, def.milestone10Coins());
        assertEquals(0L, def.milestone20Coins());
        assertEquals(0L, def.milestone30Coins());
        assertEquals(0L, def.milestoneAll3StarCoins());

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("currency-scale", 3);
        yaml.set("ai.daily-limit", 12);
        yaml.set("shop.gold-leaf-coins", 750);
        yaml.set("ai.overflow-cost-coins", 150);
        yaml.set("limits.max-stations-per-type-per-player", 2);
        yaml.set("limits.smoker-stage1-seconds", 60);
        yaml.set("limits.smoker-stage2-seconds", 120);
        yaml.set("limits.smoker-stage3-seconds", 180);
        yaml.set("shop.cutting-board-coins", 550);
        yaml.set("shop.stone-oven-coins", 900);
        yaml.set("shop.cafe-counter-coins", 450);
        yaml.set("shop.smoker-hearth-coins", 650);
        CookingConfig parsed = CookingConfig.fromConfig(yaml);
        assertEquals(3, parsed.currencyScale());
        assertEquals(12, parsed.aiDailyLimit());
        assertEquals(750_000L, parsed.toMinor(750L));
        assertEquals(150L, parsed.aiOverflowCostCoins());
        assertEquals(2, parsed.maxStationsPerTypePerPlayer());
        assertEquals(60, parsed.smokerStage1Seconds());
        assertEquals(120, parsed.smokerStage2Seconds());
        assertEquals(180, parsed.smokerStage3Seconds());
        assertEquals(550L, parsed.cuttingBoardCoins());
        assertEquals(900L, parsed.utensilPriceCoins(UtensilType.STONE_OVEN));
        assertEquals(450L, parsed.utensilPriceCoins(UtensilType.CAFE_COUNTER));
        assertEquals(650L, parsed.utensilPriceCoins(UtensilType.SMOKER_HEARTH));
    }

    @Test
    void chefJournalMilestonesHaveFourAxesElevenTiersAndZeroCoins() {
        assertEquals(11, ChefJournalMilestone.values().length);
        assertEquals(3, ChefJournalMilestone.forAxis(ChefJournalMilestone.Axis.AI_DISCOVERIES).size());
        assertEquals(3, ChefJournalMilestone.forAxis(ChefJournalMilestone.Axis.THREE_STAR_COOKS).size());
        assertEquals(3, ChefJournalMilestone.forAxis(ChefJournalMilestone.Axis.FEAST_HOSPITALITY).size());
        assertEquals(2, ChefJournalMilestone.forAxis(ChefJournalMilestone.Axis.STATION_MASTERY).size());
        assertEquals(List.of(), ChefJournalMilestone.forAxis(null));

        assertMilestone("ai_discover_3", ChefJournalMilestone.Axis.AI_DISCOVERIES, 3, "創作の見習い",
                Map.of(SeasoningType.SECRET_DASHI, 2));
        assertMilestone("ai_discover_10", ChefJournalMilestone.Axis.AI_DISCOVERIES, 10, "創作の開拓者",
                Map.of(SeasoningType.SPECIAL_SPICE, 2));
        assertMilestone("ai_discover_25", ChefJournalMilestone.Axis.AI_DISCOVERIES, 25, "無限レシピの巨匠",
                Map.of(SeasoningType.GOLD_LEAF, 2));
        assertMilestone("star3_5", ChefJournalMilestone.Axis.THREE_STAR_COOKS, 5, "丁寧な仕事人",
                Map.of(SeasoningType.SECRET_DASHI, 2));
        assertMilestone("star3_20", ChefJournalMilestone.Axis.THREE_STAR_COOKS, 20, "三ツ星の腕前",
                Map.of(SeasoningType.SPECIAL_SPICE, 3));
        assertMilestone("star3_50", ChefJournalMilestone.Axis.THREE_STAR_COOKS, 50, "極上料理の匠",
                Map.of(SeasoningType.GOLD_LEAF, 2, SeasoningType.SECRET_DASHI, 2));
        assertMilestone("host_3", ChefJournalMilestone.Axis.FEAST_HOSPITALITY, 3, "小さな食卓の主",
                Map.of(SeasoningType.SECRET_DASHI, 2));
        assertMilestone("host_15", ChefJournalMilestone.Axis.FEAST_HOSPITALITY, 15, "もてなしの達人",
                Map.of(SeasoningType.SPECIAL_SPICE, 3));
        assertMilestone("host_40", ChefJournalMilestone.Axis.FEAST_HOSPITALITY, 40, "伝説の宴会王",
                Map.of(SeasoningType.GOLD_LEAF, 3));
        assertMilestone("stations_3", ChefJournalMilestone.Axis.STATION_MASTERY, 3, "多芸な料理人",
                Map.of(SeasoningType.SPECIAL_SPICE, 2));
        assertMilestone("stations_6", ChefJournalMilestone.Axis.STATION_MASTERY, 6, "六道具の匠",
                Map.of(SeasoningType.GOLD_LEAF, 3, SeasoningType.SPECIAL_SPICE, 2));

        // Threshold judgement is inclusive at the required count.
        assertFalse(ChefJournalMilestone.AI_DISCOVER_3.isAchieved(2));
        assertTrue(ChefJournalMilestone.AI_DISCOVER_3.isAchieved(3));
        assertTrue(ChefJournalMilestone.AI_DISCOVER_3.isUnlocked(3));
        assertTrue(ChefJournalMilestone.AI_DISCOVER_3.meets(4));
        assertFalse(ChefJournalMilestone.STATIONS_6.isAchieved(5));
        assertTrue(ChefJournalMilestone.STATIONS_6.isAchieved(6));
        assertEquals(3, ChefJournalMilestone.AI_DISCOVER_3.threshold());
        assertEquals(3, ChefJournalMilestone.AI_DISCOVER_3.required());

        // Axis-routed progress helpers.
        assertEquals(10, ChefJournalMilestone.progressFor(ChefJournalMilestone.AI_DISCOVER_10, 10, 99, 99, 6));
        assertEquals(20, ChefJournalMilestone.progressFor(ChefJournalMilestone.STAR3_20, 99, 20, 99, 6));
        assertEquals(15, ChefJournalMilestone.progressFor(ChefJournalMilestone.HOST_15, 99, 99, 15, 6));
        assertEquals(6, ChefJournalMilestone.progressFor(ChefJournalMilestone.STATIONS_6, 99, 99, 99, 6));
        assertEquals(0, ChefJournalMilestone.progressFor(null, 1, 2, 3, 4));
        assertTrue(ChefJournalMilestone.isUnlocked(ChefJournalMilestone.HOST_40, 0, 0, 40, 0));
        assertFalse(ChefJournalMilestone.isUnlocked(ChefJournalMilestone.HOST_40, 0, 0, 39, 0));
        assertEquals(
                List.of(ChefJournalMilestone.AI_DISCOVER_3, ChefJournalMilestone.AI_DISCOVER_10),
                ChefJournalMilestone.unlockedFor(ChefJournalMilestone.Axis.AI_DISCOVERIES, 10));
        assertEquals(
                List.of(ChefJournalMilestone.AI_DISCOVER_10, ChefJournalMilestone.HOST_3),
                ChefJournalMilestone.newlyUnlocked(Set.of("ai_discover_3"), 10, 0, 3, 0));

        assertEquals(ChefJournalMilestone.AI_DISCOVER_3, ChefJournalMilestone.byId("AI_DISCOVER_3").orElseThrow());
        assertEquals(ChefJournalMilestone.AI_DISCOVER_3, ChefJournalMilestone.byId("ai_discover_3").orElseThrow());
        assertTrue(ChefJournalMilestone.byId("dex_10").isEmpty(), "legacy dex tier ids are not journal milestones");
        assertTrue(ChefJournalMilestone.byId("").isEmpty());
    }

    private static void assertMilestone(
            String id,
            ChefJournalMilestone.Axis axis,
            int requiredCount,
            String title,
            Map<SeasoningType, Integer> rewards) {
        ChefJournalMilestone milestone = ChefJournalMilestone.byId(id).orElseThrow();
        assertEquals(axis, milestone.axis(), id);
        assertEquals(requiredCount, milestone.requiredCount(), id);
        assertEquals(title, milestone.title(), id);
        assertEquals(title, milestone.unlockedTitle(), id);
        assertEquals(rewards, milestone.rewards(), id + " rewards are seasonings only (zero coins)");
        assertEquals(rewards, milestone.seasoningRewards(), id);
        assertFalse(milestone.rewards().isEmpty(), id);
        assertTrue(milestone.rewardList().stream().allMatch(r -> r.amount() > 0), id);
    }

    @Test
    void regionGuardRejectsRaidAndHuntWorldsOnly() {
        assertTrue(CookingRegionGuard.isForbiddenWorld("fugu_raid"));
        assertTrue(CookingRegionGuard.isForbiddenWorld("fugu_raid_1"));
        assertTrue(CookingRegionGuard.isForbiddenWorld("FUGU_HUNT_ARENA"));
        assertTrue(CookingRegionGuard.isForbiddenWorld("fugu_hunt_01"));
        assertTrue(CookingRegionGuard.isForbiddenWorld("Fugu_Raid_2"));
        assertTrue(CookingRegionGuard.isForbiddenWorld(" fugu_hunt "));
        assertFalse(CookingRegionGuard.isForbiddenWorld("world"));
        assertFalse(CookingRegionGuard.isForbiddenWorld("world_nether"));
        assertFalse(CookingRegionGuard.isForbiddenWorld("world_the_end"));
        assertFalse(CookingRegionGuard.isForbiddenWorld(""));
        assertFalse(CookingRegionGuard.isForbiddenWorld(null));
        assertFalse(CookingRegionGuard.isProbing(), "no probe is active outside canPlace");
    }

    @Test
    void keysMatchLockedNamespaces() {
        assertEquals("fugu_cooking:dish_id", CookingKeys.DISH_ID.toString());
        assertEquals("fugu_cooking:stars", CookingKeys.STARS.toString());
        assertEquals("fugu_cooking:servings", CookingKeys.SERVINGS.toString());
        assertEquals("fugu_cooking:feast_table", CookingKeys.FEAST_TABLE.toString());
        assertEquals("fugu_cooking:ai_combo_hash", CookingKeys.AI_COMBO_HASH.toString());
        assertEquals("fugu_cooking:utensil_id", CookingKeys.UTENSIL_ID.toString());
        assertEquals("fugu_fishing:fish_id", CookingKeys.FISHING_FISH_ID.toString());
        assertEquals("fugu_fishing:rarity", CookingKeys.FISHING_RARITY.toString());
        assertEquals("fugu_fishing:size_cm", CookingKeys.FISHING_SIZE_CM.toString());
        assertEquals("fugu_fishing:caught_at", CookingKeys.FISHING_CAUGHT_AT.toString());
    }

    @Test
    void rankProgressionAndBonuses() {
        assertEquals(CookingRank.LV1, CookingRank.forXp(0));
        assertEquals(0, CookingRank.LV1.qualityBonusPercent());
        assertEquals(CookingRank.LV4, CookingRank.forXp(600));
        assertEquals(10, CookingRank.LV4.qualityBonusPercent());
        assertEquals(CookingRank.LV7, CookingRank.forXp(2400));
        assertEquals(20, CookingRank.LV7.qualityBonusPercent());
        assertEquals(CookingRank.LV10, CookingRank.forXp(7000));
        assertEquals(35, CookingRank.LV10.qualityBonusPercent());
        assertEquals(1, CookingRank.LV10.extraFeastServings());
        assertEquals(0, CookingRank.LV9.extraFeastServings());
    }

    @Test
    void dailySpecialDeterministicAndRotatesAt0200Jst() {
        ZoneId jst = DailySpecial.JST;
        // 2026-12-06 01:59 JST belongs to 2026-12-05
        Clock beforeReset = Clock.fixed(Instant.parse("2026-12-05T16:59:00Z"), jst);
        Clock afterReset = Clock.fixed(Instant.parse("2026-12-05T17:00:00Z"), jst);
        assertEquals("2026-12-05", DailySpecial.dayKey(beforeReset));
        assertEquals("2026-12-06", DailySpecial.dayKey(afterReset));

        LocalDate day = LocalDate.of(2026, 12, 6);
        DishDefinition first = DailySpecial.forDate(day);
        assertEquals(first, DailySpecial.forDate(day));
        assertNotEquals(DailySpecial.forDate(day.minusDays(1)), first);
    }

    @Test
    void buffCapsClampAmplifierAndDurationAndRejectDisallowed() {
        BuffSpec highStrength = CookingBuffCaps.clamp(BuffSpec.potion("STRENGTH", 5, 9999)).orElseThrow();
        assertEquals(0, highStrength.amplifier());
        assertEquals(600, highStrength.durationSeconds());

        BuffSpec lowHaste = CookingBuffCaps.clamp(BuffSpec.potion("FAST_DIGGING", 3, 5)).orElseThrow();
        assertEquals("HASTE", lowHaste.effectType());
        assertEquals(1, lowHaste.amplifier());
        assertEquals(30, lowHaste.durationSeconds());

        assertTrue(CookingBuffCaps.clamp(BuffSpec.potion("WITHER", 0, 120)).isEmpty());
        assertTrue(CookingBuffCaps.clamp(BuffSpec.potion("POISON", 0, 120)).isEmpty());
        assertTrue(CookingBuffCaps.clamp(BuffSpec.potion("INSTANT_DAMAGE", 0, 120)).isEmpty());

        BuffSpec gag = CookingBuffCaps.clampBizarre(BuffSpec.potion("NAUSEA", 4, 60)).orElseThrow();
        assertEquals(0, gag.amplifier());
        assertEquals(15, gag.durationSeconds());
        assertTrue(CookingBuffCaps.clampBizarre(BuffSpec.potion("WITHER", 0, 10)).isEmpty());

        List<BuffSpec> merged = CookingBuffCaps.clampAll(List.of(
                BuffSpec.potion("SPEED", 0, 100),
                BuffSpec.potion("SPEED", 3, 250),
                BuffSpec.potion("WITHER", 1, 100)));
        assertEquals(1, merged.size());
        assertEquals(1, merged.get(0).amplifier());
        assertEquals(250, merged.get(0).durationSeconds());
    }
}
