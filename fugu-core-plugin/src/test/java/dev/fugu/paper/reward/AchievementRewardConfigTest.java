package dev.fugu.paper.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.paper.ticket.GachaTicketRarity;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class AchievementRewardConfigTest {
    @Test
    void parsesAmountMinorAndTickets() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("minecraft:story/mine_stone.amount-minor", 50000L);
        yaml.set("minecraft:story/mine_stone.ticket-rarity", "common");
        yaml.set("minecraft:story/mine_stone.ticket-count", 1);
        yaml.set("minecraft:end/kill_dragon.amount-minor", 5000000L);
        yaml.set("minecraft:end/kill_dragon.ticket-rarity", "epic");

        AchievementRewardConfig config = AchievementRewardConfig.fromSection(yaml);

        assertEquals(50000L, config.coinMinorFor("minecraft:story/mine_stone"));
        AchievementRewardConfig.RewardSpec stone =
                config.rewardFor("minecraft:story/mine_stone").orElseThrow();
        assertEquals(GachaTicketRarity.COMMON, stone.ticketRarity());
        assertEquals(1, stone.ticketCount());

        AchievementRewardConfig.RewardSpec dragon =
                config.rewardFor("minecraft:end/kill_dragon").orElseThrow();
        assertEquals(5000000L, dragon.coinMinor());
        assertEquals(GachaTicketRarity.EPIC, dragon.ticketRarity());
        assertEquals(1, dragon.ticketCount());
        assertEquals(2, config.rewardsByAdvancement().size());
    }

    @Test
    void normalizesKeysCaseInsensitive() {
        AchievementRewardConfig config =
                new AchievementRewardConfig(
                        Map.of(
                                "minecraft:story/mine_stone",
                                new AchievementRewardConfig.RewardSpec(
                                        1000L, GachaTicketRarity.COMMON, 1)));

        assertTrue(config.hasReward("MINECRAFT:story/mine_stone"));
        assertEquals(1000L, config.coinMinorFor("minecraft:STORY/mine_stone"));
    }

    @Test
    void idempotencyKeyIsStablePerPlayerAndAdvancement() {
        String key =
                AchievementRewardConfig.idempotencyKey(
                        "7f6ea1ec-386e-3cbd-a126-cc5c3d13273f", "minecraft:story/mine_stone");

        assertEquals(
                "achievement:7f6ea1ec-386e-3cbd-a126-cc5c3d13273f:minecraft:story/mine_stone",
                key);
        assertEquals(key + "-ticket", AchievementRewardConfig.ticketIdempotencyKey(
                "7f6ea1ec-386e-3cbd-a126-cc5c3d13273f", "minecraft:story/mine_stone"));
    }

    @Test
    void displayNameUsesTailSegment() {
        assertEquals("mine stone", AchievementRewardService.displayName("minecraft:story/mine_stone"));
        assertEquals("kill dragon", AchievementRewardService.displayName("minecraft:end/kill_dragon"));
    }

    @Test
    void skipsZeroOrNegativeRewards() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("minecraft:story/root", 0L);
        yaml.set("minecraft:story/bad.amount-minor", -1L);

        AchievementRewardConfig config = AchievementRewardConfig.fromSection(yaml);

        assertFalse(config.hasReward("minecraft:story/root"));
        assertTrue(config.rewardsByAdvancement().isEmpty());
    }

    @Test
    void coverAllUsesCategoryDefaultsAndSkipsRecipes() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("achievement-cover-all", true);
        yaml.set("achievement-skip-recipes", true);
        yaml.set("achievement-skip-roots", true);
        yaml.set("achievement-defaults.adventure.amount-minor", 50000L);
        yaml.set("achievement-defaults.adventure.ticket-rarity", "common");
        yaml.set("achievement-defaults.nether.amount-minor", 100000L);
        yaml.set("achievement-defaults.nether.ticket-rarity", "uncommon");
        yaml.set("achievement-defaults.other.amount-minor", 30000L);
        yaml.set("achievement-defaults.other.ticket-rarity", "common");
        yaml.set("achievement-rewards.minecraft:end/kill_dragon.amount-minor", 5000000L);
        yaml.set("achievement-rewards.minecraft:end/kill_dragon.ticket-rarity", "epic");

        AchievementRewardConfig config = AchievementRewardConfig.fromPluginConfig(yaml);

        assertTrue(config.coverAll());
        assertFalse(config.hasReward("minecraft:recipes/misc/bread"));
        assertFalse(config.hasReward("minecraft:story/root"));
        assertEquals(50000L, config.coinMinorFor("minecraft:adventure/sleep_in_bed"));
        assertEquals(GachaTicketRarity.UNCOMMON, config.rewardFor("minecraft:nether/obtain_blaze_rod").orElseThrow().ticketRarity());
        assertEquals(30000L, config.coinMinorFor("minecraft:mystery/custom"));
        assertEquals(5000000L, config.coinMinorFor("minecraft:end/kill_dragon"));
        assertEquals(GachaTicketRarity.EPIC, config.rewardFor("minecraft:end/kill_dragon").orElseThrow().ticketRarity());
    }

    @Test
    void categoryOfReadsAdvancementTree() {
        assertEquals("story", AchievementRewardConfig.categoryOf("minecraft:story/mine_stone"));
        assertEquals("recipes", AchievementRewardConfig.categoryOf("minecraft:recipes/misc/bread"));
        assertTrue(AchievementRewardConfig.isRoot("minecraft:adventure/root"));
    }
}
