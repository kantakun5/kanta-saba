package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.guide.AdventureGuideSteps;
import dev.fugu.paper.ticket.GachaTicketRarity;
import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * B-287: ガイド実績28件（ステップ21＋ゴール7）は既存 {@code other} 既定
 * （300.00コイン相当 minor=30000＋COMMONチケット1枚）へ解決し、ルート
 * {@code fugu:guide/root} は報酬対象外であること、および既存カテゴリ既定・
 * 既存明示オーバーライドが不変であることを固定する。
 */
class AchievementRewardGuideMappingTest {

    private static List<String> guideRewardKeys() {
        List<String> keys = new ArrayList<>();
        for (String step : AdventureGuideSteps.ALL_STEPS) {
            keys.add(AdventureGuideSteps.stepAdvancementKey(step));
        }
        keys.addAll(AdventureGuideSteps.ALL_GOAL_KEYS);
        return keys;
    }

    private static AchievementRewardConfig realConfig() {
        File file = new File("src/main/resources/config.yml");
        assertTrue(
                file.isFile(),
                "real config.yml not found (test working dir must be the module dir): "
                        + file.getAbsolutePath());
        return AchievementRewardConfig.fromPluginConfig(YamlConfiguration.loadConfiguration(file));
    }

    private static void assertSpec(
            AchievementRewardConfig config,
            String key,
            long expectedMinor,
            GachaTicketRarity expectedRarity,
            int expectedTicketCount) {
        AchievementRewardConfig.RewardSpec spec =
                config.rewardFor(key).orElseThrow(() -> new AssertionError("no reward for " + key));
        assertEquals(expectedMinor, spec.coinMinor(), key);
        assertEquals(expectedRarity, spec.ticketRarity(), key);
        assertEquals(expectedTicketCount, spec.ticketCount(), key);
    }

    @Test
    void realConfigGuideRootHasNoRewardAndAll28KeysResolveToOtherDefault() {
        AchievementRewardConfig config = realConfig();
        assertTrue(config.coverAll(), "real config must keep achievement-cover-all");

        assertTrue(AchievementRewardConfig.isRoot(AdventureGuideSteps.ROOT_KEY));
        assertTrue(config.rewardFor(AdventureGuideSteps.ROOT_KEY).isEmpty(), "guide root must have no reward");
        assertFalse(config.hasReward(AdventureGuideSteps.ROOT_KEY));
        assertEquals(0L, config.coinMinorFor(AdventureGuideSteps.ROOT_KEY));

        assertEquals(21, AdventureGuideSteps.ALL_STEPS.size());
        assertEquals(7, AdventureGuideSteps.ALL_GOAL_KEYS.size());
        List<String> keys = guideRewardKeys();
        assertEquals(28, keys.size());
        assertEquals(28, new HashSet<>(keys).size(), "guide reward keys must be distinct");

        AchievementRewardConfig.RewardSpec other =
                config.rewardFor("minecraft:mystery/custom").orElseThrow();
        assertEquals(
                new AchievementRewardConfig.RewardSpec(30000L, GachaTicketRarity.COMMON, 1), other);
        for (String key : keys) {
            assertEquals("guide", AchievementRewardConfig.categoryOf(key), key);
            AchievementRewardConfig.RewardSpec spec =
                    config.rewardFor(key).orElseThrow(() -> new AssertionError("no reward for " + key));
            assertEquals(30000L, spec.coinMinor(), key);
            assertEquals(GachaTicketRarity.COMMON, spec.ticketRarity(), key);
            assertEquals(1, spec.ticketCount(), key);
            assertEquals(other, spec, key + " must resolve through the existing other default");
        }
    }

    @Test
    void realConfigExistingCategoryDefaultsUnchanged() {
        AchievementRewardConfig config = realConfig();
        assertSpec(config, "minecraft:story/unlisted_story_step", 50000L, GachaTicketRarity.COMMON, 1);
        assertSpec(config, "minecraft:adventure/sleep_in_bed", 50000L, GachaTicketRarity.COMMON, 1);
        assertSpec(config, "minecraft:nether/obtain_blaze_rod", 100000L, GachaTicketRarity.UNCOMMON, 1);
        assertSpec(config, "minecraft:end/unlisted_end_step", 150000L, GachaTicketRarity.UNCOMMON, 1);
        assertSpec(config, "minecraft:husbandry/unlisted_husbandry_step", 50000L, GachaTicketRarity.COMMON, 1);
        assertSpec(config, "minecraft:mystery/custom", 30000L, GachaTicketRarity.COMMON, 1);
    }

    @Test
    void realConfigExistingExplicitOverridesUnchanged() {
        AchievementRewardConfig config = realConfig();
        assertSpec(config, "minecraft:end/kill_dragon", 5000000L, GachaTicketRarity.EPIC, 1);
        assertSpec(config, "minecraft:story/mine_diamond", 500000L, GachaTicketRarity.UNCOMMON, 1);
        assertSpec(config, "minecraft:story/enter_the_nether", 1000000L, GachaTicketRarity.RARE, 1);
        assertSpec(config, "minecraft:story/obtain_armor", 100000L, GachaTicketRarity.COMMON, 1);
        assertSpec(config, "minecraft:story/follow_ender_eye", 1500000L, GachaTicketRarity.RARE, 1);
    }

    @Test
    void guideKeysFollowOtherDefaultRatherThanHardcodedValues() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("achievement-cover-all", true);
        yaml.set("achievement-skip-recipes", true);
        yaml.set("achievement-skip-roots", true);
        setDefault(yaml, "story", 50000L, "common", 1);
        setDefault(yaml, "adventure", 50000L, "common", 1);
        setDefault(yaml, "nether", 100000L, "uncommon", 1);
        setDefault(yaml, "end", 150000L, "uncommon", 1);
        setDefault(yaml, "husbandry", 50000L, "common", 1);
        // 意図的に実configと異なる other 既定: ガイド28件がこれへ追随すれば
        // ハードコードではなく既存 other フォールバック経路であることが証明される。
        setDefault(yaml, "other", 77700L, "rare", 2);
        yaml.set("achievement-rewards.minecraft:end/kill_dragon.amount-minor", 5000000L);
        yaml.set("achievement-rewards.minecraft:end/kill_dragon.ticket-rarity", "epic");
        yaml.set("achievement-rewards.minecraft:end/kill_dragon.ticket-count", 1);

        AchievementRewardConfig config = AchievementRewardConfig.fromPluginConfig(yaml);

        assertTrue(config.rewardFor(AdventureGuideSteps.ROOT_KEY).isEmpty());
        for (String key : guideRewardKeys()) {
            assertSpec(config, key, 77700L, GachaTicketRarity.RARE, 2);
        }
        assertSpec(config, "minecraft:story/unlisted_story_step", 50000L, GachaTicketRarity.COMMON, 1);
        assertSpec(config, "minecraft:end/kill_dragon", 5000000L, GachaTicketRarity.EPIC, 1);
    }

    private static void setDefault(
            YamlConfiguration yaml, String category, long minor, String rarity, int ticketCount) {
        String base = "achievement-defaults." + category;
        yaml.set(base + ".amount-minor", minor);
        yaml.set(base + ".ticket-rarity", rarity);
        yaml.set(base + ".ticket-count", ticketCount);
    }
}
