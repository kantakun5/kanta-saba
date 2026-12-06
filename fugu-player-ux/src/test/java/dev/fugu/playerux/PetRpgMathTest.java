package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.papermc.paper.persistence.PersistentDataContainerView;
import java.io.InputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

class PetRpgMathTest {
    @Test
    void bondXpTableAndLevelProgressionReachLv20Smoothly() {
        assertEquals(50, PetRpgMath.xpToNextLevel(1, 20));
        assertEquals(450, PetRpgMath.xpToNextLevel(19, 20));
        assertEquals(0, PetRpgMath.xpToNextLevel(20, 20));
        assertEquals(4500, PetRpgMath.totalXpToReach(20, 20));

        int prev = 0;
        for (int lv = 1; lv <= 19; lv++) {
            int req = PetRpgMath.xpToNextLevel(lv, 20);
            assertTrue(req >= prev, "XP curve must be non-decreasing at lv " + lv);
            prev = req;
        }

        PetRpgMath.BondProgress p1 = PetRpgMath.addBondXp(1, 0, 50, 20);
        assertEquals(2, p1.level());
        assertEquals(0, p1.xp());
        assertEquals(65, p1.nextXp());
        assertTrue(p1.leveledUp());

        PetRpgMath.BondProgress p2 = PetRpgMath.addBondXp(1, 25, 100, 20);
        // 25+100 = 125 -> consumes 50 (lv1->2) + 65 (lv2->3) = 115, leaving 10 xp at lv3
        assertEquals(3, p2.level());
        assertEquals(10, p2.xp());
        assertTrue(p2.leveledUp());

        PetRpgMath.BondProgress capped = PetRpgMath.addBondXp(19, 0, 10_000, 20);
        assertEquals(20, capped.level());
        assertEquals(0, capped.xp());
        assertEquals(0, capped.nextXp());
        assertTrue(capped.leveledUp());

        PetRpgMath.BondProgress alreadyMax = PetRpgMath.addBondXp(20, 0, 100, 20);
        assertEquals(20, alreadyMax.level());
        assertFalse(alreadyMax.leveledUp());
    }

    @Test
    void statCurvesAndPassiveRanksMatchDesignSpec() {
        assertEquals(0, PetRpgMath.passiveRank(1));
        assertEquals(0, PetRpgMath.passiveRank(4));
        assertEquals(1, PetRpgMath.passiveRank(5));
        assertEquals(2, PetRpgMath.passiveRank(10));
        assertEquals(3, PetRpgMath.passiveRank(15));
        assertEquals(4, PetRpgMath.passiveRank(20));

        assertEquals(0, PetRpgMath.bondHpPercent(1, 20, 1.50));
        assertEquals(0, PetRpgMath.bondAtkPercent(1, 20, 1.00));
        assertEquals(0, PetRpgMath.bondSpeedPercent(1, 20, 0.20));

        assertEquals(5, PetRpgMath.bondSpeedPercent(5, 20, 0.20));
        assertEquals(10, PetRpgMath.bondSpeedPercent(10, 20, 0.20));
        assertEquals(15, PetRpgMath.bondSpeedPercent(15, 20, 0.20));
        assertEquals(20, PetRpgMath.bondSpeedPercent(20, 20, 0.20));

        assertEquals(1.50, PetRpgMath.bondHpMultiplier(20, 20, 1.50), 1.0e-9);
        assertEquals(1.00, PetRpgMath.bondAtkMultiplier(20, 20, 1.00), 1.0e-9);
        assertEquals(0.20, PetRpgMath.bondSpeedMultiplier(20, 20, 0.20), 1.0e-9);
    }

    @Test
    void sixSpeciesPassivesAndJapaneseDescriptionsMatchSpec() {
        // Wolf
        assertEquals(0.0, PetRpgMath.wolfBleedChance(0), 1.0e-9);
        assertEquals(0.30, PetRpgMath.wolfBleedChance(1), 1.0e-9);
        assertEquals(0.40, PetRpgMath.wolfBleedChance(2), 1.0e-9);
        assertEquals(0.50, PetRpgMath.wolfBleedChance(3), 1.0e-9);
        assertEquals(0.60, PetRpgMath.wolfBleedChance(4), 1.0e-9);
        assertEquals(2.0, PetRpgMath.wolfBleedDamagePerSec(1), 1.0e-9);
        assertEquals(3.0, PetRpgMath.wolfBleedDamagePerSec(2), 1.0e-9);
        assertEquals(4.0, PetRpgMath.wolfBleedDamagePerSec(3), 1.0e-9);
        assertEquals(5.5, PetRpgMath.wolfBleedDamagePerSec(4), 1.0e-9);
        assertEquals(0.18, PetRpgMath.wolfPackMultiplier(1, 3), 1.0e-9);
        assertEquals(0.24, PetRpgMath.wolfPackMultiplier(1, 7), 1.0e-9);

        // Cat
        assertEquals(0.15, PetRpgMath.catXpBonus(1), 1.0e-9);
        assertEquals(0.25, PetRpgMath.catXpBonus(2), 1.0e-9);
        assertEquals(0.35, PetRpgMath.catXpBonus(3), 1.0e-9);
        assertEquals(0.50, PetRpgMath.catXpBonus(4), 1.0e-9);
        assertEquals(0.08, PetRpgMath.catDropLuckChance(1), 1.0e-9);
        assertEquals(0.14, PetRpgMath.catDropLuckChance(2), 1.0e-9);
        assertEquals(0.20, PetRpgMath.catDropLuckChance(3), 1.0e-9);
        assertEquals(0.28, PetRpgMath.catDropLuckChance(4), 1.0e-9);

        // Fox
        assertEquals(1.5, PetRpgMath.foxCritMultiplier(), 1.0e-9);
        assertEquals(0.30, PetRpgMath.foxCritChance(1), 1.0e-9);
        assertEquals(0.60, PetRpgMath.foxCritChance(4), 1.0e-9);
        assertEquals(0.15, PetRpgMath.foxDodgeChance(1), 1.0e-9);
        assertEquals(0.30, PetRpgMath.foxDodgeChance(4), 1.0e-9);

        // Parrot
        assertEquals(1.5, PetRpgMath.parrotHealAmount(1), 1.0e-9);
        assertEquals(2.5, PetRpgMath.parrotHealAmount(2), 1.0e-9);
        assertEquals(3.5, PetRpgMath.parrotHealAmount(3), 1.0e-9);
        assertEquals(5.0, PetRpgMath.parrotHealAmount(4), 1.0e-9);
        assertEquals(12.0, PetRpgMath.parrotHealRadius(), 1.0e-9);

        // Allay
        assertEquals(12.0, PetRpgMath.allayMagnetRadius(1), 1.0e-9);
        assertEquals(14.0, PetRpgMath.allayMagnetRadius(2), 1.0e-9);
        assertEquals(16.0, PetRpgMath.allayMagnetRadius(3), 1.0e-9);
        assertEquals(20.0, PetRpgMath.allayMagnetRadius(4), 1.0e-9);
        assertEquals(2.0, PetRpgMath.allayAbsorptionHp(1), 1.0e-9);
        assertEquals(4.0, PetRpgMath.allayAbsorptionHp(2), 1.0e-9);
        assertEquals(6.0, PetRpgMath.allayAbsorptionHp(3), 1.0e-9);
        assertEquals(8.0, PetRpgMath.allayAbsorptionHp(4), 1.0e-9);

        // Axolotl
        assertEquals(0.20, PetRpgMath.axolotlWaterAtkBonus(1), 1.0e-9);
        assertEquals(0.50, PetRpgMath.axolotlWaterAtkBonus(4), 1.0e-9);
        assertEquals(0.15, PetRpgMath.axolotlWaterDamageReduction(1), 1.0e-9);
        assertEquals(0.30, PetRpgMath.axolotlWaterDamageReduction(4), 1.0e-9);

        // Tropical Fish
        assertEquals(0.0, PetRpgMath.tropicalFishHealAmount(0), 1.0e-9);
        assertEquals(1.0, PetRpgMath.tropicalFishHealAmount(1), 1.0e-9);
        assertEquals(1.5, PetRpgMath.tropicalFishHealAmount(2), 1.0e-9);
        assertEquals(2.0, PetRpgMath.tropicalFishHealAmount(3), 1.0e-9);
        assertEquals(3.0, PetRpgMath.tropicalFishHealAmount(4), 1.0e-9);
        assertEquals("アクアの癒し", PetRpgMath.passiveName(EntityType.TROPICAL_FISH));

        for (EntityType type :
                List.of(
                        EntityType.WOLF,
                        EntityType.CAT,
                        EntityType.FOX,
                        EntityType.PARROT,
                        EntityType.ALLAY,
                        EntityType.AXOLOTL,
                        EntityType.TROPICAL_FISH)) {
            assertFalse(PetRpgMath.passiveName(type).isBlank());
            assertTrue(PetRpgMath.passiveDesc(type, 0).contains("Lv5"));
            assertFalse(PetRpgMath.passiveDesc(type, 4).isBlank());
        }
        assertEquals("Lv5 で Rank 1 解放", PetRpgMath.passiveNextUnlock(EntityType.WOLF, 1));
        assertEquals("Lv10 で Rank 2 強化", PetRpgMath.passiveNextUnlock(EntityType.WOLF, 5));
        assertEquals("Lv15 で Rank 3 強化", PetRpgMath.passiveNextUnlock(EntityType.WOLF, 12));
        assertEquals("Lv20 で Rank 4 最大強化", PetRpgMath.passiveNextUnlock(EntityType.WOLF, 19));
        assertEquals("最大ランク到達", PetRpgMath.passiveNextUnlock(EntityType.WOLF, 20));
    }

    @Test
    void reviveShardDropMathClassifierAndPdcValidationWork() throws Exception {
        assertEquals(0.03, PetRpgMath.shardDropChance(false, 0, 0.03, 0.01, 0.08), 1.0e-9);
        assertEquals(0.06, PetRpgMath.shardDropChance(false, 3, 0.03, 0.01, 0.08), 1.0e-9);
        assertEquals(0.08, PetRpgMath.shardDropChance(false, 20, 0.03, 0.01, 0.08), 1.0e-9);
        assertEquals(1.0, PetRpgMath.shardDropChance(true, 0, 0.03, 0.01, 0.08), 1.0e-9);

        PetRpgSettings defaults = PetRpgSettings.defaults();
        assertTrue(PetReviveShard.shouldDrop(true, 0, defaults, 0.999));
        assertTrue(PetReviveShard.shouldDrop(false, 0, defaults, 0.029));
        assertFalse(PetReviveShard.shouldDrop(false, 0, defaults, 0.03));
        assertTrue(PetReviveShard.shouldDrop(false, 3, defaults, 0.059));
        assertFalse(PetReviveShard.shouldDrop(false, 100, defaults, 0.08));

        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.WITHER, List.of(), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.ENDER_DRAGON, List.of(), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.WARDEN, List.of(), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.ELDER_GUARDIAN, List.of(), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.EVOKER, List.of(), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.RAVAGER, List.of(), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.ZOMBIE, List.of("fugu_crazy_mob"), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.ZOMBIE, List.of("fugu_combat_crazy_elite"), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.ZOMBIE, List.of("fugu_raid_boss"), List.of()));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.ZOMBIE, List.of(), List.of("fugu:fugu_raid_boss")));
        assertFalse(PetReviveShard.isGuaranteedDrop(EntityType.BLAZE, List.of("fugu_raid_boss_pillar"), List.of()));
        assertFalse(PetReviveShard.isGuaranteedDrop(EntityType.BLAZE, List.of(), List.of("fugu:fugu_raid_boss_pillar")));
        assertTrue(PetReviveShard.isGuaranteedDrop(EntityType.SKELETON, List.of(), List.of("fugu:fugu_mob_tier")));
        assertFalse(PetReviveShard.isGuaranteedDrop(EntityType.ZOMBIE, List.of(), List.of()));

        NamespacedKey shardKey = new NamespacedKey("fuguplayerux", "pet_revive_shard");
        assertTrue(PetReviveShard.isShard(Material.ECHO_SHARD, pdcView(Map.of(shardKey, (byte) 1)), shardKey));
        assertFalse(PetReviveShard.isShard(Material.ECHO_SHARD, pdcView(Map.of()), shardKey));
        assertFalse(PetReviveShard.isShard(Material.DIAMOND, pdcView(Map.of(shardKey, (byte) 1)), shardKey));

        try (InputStream in = PetRpgSettings.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            var rpgSec = yaml.getConfigurationSection("pet-rpg");
            assertTrue(rpgSec != null);
            PetRpgSettings parsed = PetRpgSettings.from(rpgSec);
            assertEquals(defaults, parsed);
        }
    }

    private static PersistentDataContainerView pdcView(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainerView)
                Proxy.newProxyInstance(
                        PersistentDataContainerView.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainerView.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                return store.get((NamespacedKey) args[0]);
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                return store.containsKey((NamespacedKey) args[0]);
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            return null;
                        });
    }
}
