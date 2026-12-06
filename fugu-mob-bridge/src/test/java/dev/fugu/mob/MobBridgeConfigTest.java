package dev.fugu.mob;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.mob.koma.KomaTier;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class MobBridgeConfigTest {
    @Test
    void emptyConfigFallsBackToSafeDefaults() {
        MobBridgeConfig cfg = new MobBridgeConfig(new YamlConfiguration());
        assertEquals(0.000001, cfg.rainbowChance());
        assertEquals(100.0, cfg.rainbowAnnounceRadius());
        assertEquals(0.25, cfg.rainbowGearChance());
        assertEquals(0.15, cfg.crazyDrops().ticketChance());
        assertEquals(0.02, cfg.crazyDrops().gearChance());
        assertEquals(20, cfg.komaBattle().selectSeconds());
        assertEquals(10, cfg.komaBattle().reselectSeconds());
        assertEquals(50, cfg.komaBattle().consolationCoins());
        assertEquals(1, cfg.komaBattle().consolationProofs());
        assertEquals(60, cfg.komaBattle().huntAutoOpenDelayTicks());
    }

    @Test
    void bundledConfigYamlParsesAllB162Sections() throws Exception {
        try (InputStream in =
                MobBridgeConfigTest.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            MobBridgeConfig cfg = new MobBridgeConfig(yaml);
            assertEquals(0.000001, cfg.rainbowChance());
            assertEquals(100.0, cfg.rainbowAnnounceRadius());
            assertEquals(0.25, cfg.rainbowGearChance());
            assertEquals(0.15, cfg.crazyDrops().ticketChance());
            assertEquals(0.02, cfg.crazyDrops().gearChance());
            assertEquals(20, cfg.komaBattle().selectSeconds());
            assertEquals(10, cfg.komaBattle().reselectSeconds());
            assertEquals(50, cfg.komaBattle().consolationCoins());
            assertEquals(1, cfg.komaBattle().consolationProofs());
        }
    }

    @Test
    void pluginYmlHasNoCircularSoftdependOnFuguCombat() throws Exception {
        try (InputStream in =
                MobBridgeConfigTest.class.getClassLoader().getResourceAsStream("plugin.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            List<String> softdepend = yaml.getStringList("softdepend");
            assertFalse(softdepend.contains("FuguCombat"));
        }
    }

    @Test
    void rgbContributorFilterRequiresOnePercentOrKiller() {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        UUID p3 = UUID.randomUUID();
        // maxHealth = 200 -> 1% threshold = 2.0
        List<UUID> eligible =
                RainbowMobDrop.selectEligibleContributors(
                        Map.of(p1, 150.0, p2, 1.5, p3, 0.5), 200.0, p3);
        assertEquals(List.of(p1, p3), eligible);
    }

    @Test
    void rgbSoloDraftBuildsThreeCandidates() {
        List<KomaTier> tiers =
                RainbowMobDrop.planRgbTiers(1, true, new SplittableRandom(7L));
        assertEquals(List.of(KomaTier.GRAND, KomaTier.MEDIUM, KomaTier.SMALL), tiers);

        List<KomaTier> multi =
                RainbowMobDrop.planRgbTiers(4, false, new SplittableRandom(7L));
        assertEquals(4, multi.size());
        assertTrue(multi.stream().filter(t -> t == KomaTier.GRAND).count() <= 2);
    }
}
