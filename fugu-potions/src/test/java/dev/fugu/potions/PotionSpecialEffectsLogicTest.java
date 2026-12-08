package dev.fugu.potions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fox;
import org.bukkit.entity.Ghast;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.MagmaCube;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Parrot;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Shulker;
import org.bukkit.entity.Slime;
import org.bukkit.entity.TropicalFish;
import org.bukkit.entity.Villager;
import org.bukkit.entity.WanderingTrader;
import org.bukkit.entity.Wolf;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.Test;

class PotionSpecialEffectsLogicTest {
    @Test
    void concentratedDurationAddsThirtyPercentRoundedWithFloorOne() {
        assertEquals(78, PotionLogic.concentratedDurationSeconds(60));
        assertEquals(59, PotionLogic.concentratedDurationSeconds(45));
        assertEquals(39, PotionLogic.concentratedDurationSeconds(30));
        assertEquals(117, PotionLogic.concentratedDurationSeconds(90));
        assertEquals(1, PotionLogic.concentratedDurationSeconds(1));
        assertEquals(1, PotionLogic.concentratedDurationSeconds(0));
        assertEquals(1, PotionLogic.concentratedDurationSeconds(-5));

        PotionLogic logic = new PotionLogic();
        UUID player = UUID.randomUUID();
        long concMillis = PotionLogic.concentratedDurationSeconds(60) * 1_000L;
        logic.drink(player, PotionKind.TITAN_REACH, 10_000L, concMillis);
        assertTrue(logic.has(player, PotionKind.TITAN_REACH, 87_999L));
        assertFalse(logic.has(player, PotionKind.TITAN_REACH, 88_000L));
    }

    @Test
    void doubleXpScalesUpOnePointFiveAndClampsExtraAtCap() {
        PotionTuning defaults = PotionTuning.defaults();
        assertEquals(0, PotionLogic.scaleXp(0, defaults));
        assertEquals(-3, PotionLogic.scaleXp(-3, defaults));
        assertEquals(2, PotionLogic.scaleXp(1, defaults));
        assertEquals(3, PotionLogic.scaleXp(2, defaults));
        assertEquals(5, PotionLogic.scaleXp(3, defaults));
        assertEquals(6, PotionLogic.scaleXp(4, defaults));
        assertEquals(150, PotionLogic.scaleXp(100, defaults));
        assertEquals(250, PotionLogic.scaleXp(200, defaults));
        assertEquals(Integer.MAX_VALUE, PotionLogic.scaleXp(Integer.MAX_VALUE, defaults));

        PotionTuning custom = PotionTuning.load(new SingleNumberConfig("tuning.double-xp-extra-cap", 10.0));
        assertEquals(10, custom.doubleXpExtraCap());
        assertEquals(110, PotionLogic.scaleXp(100, custom));
        assertEquals(6, PotionLogic.scaleXp(4, custom));
    }

    @Test
    void mysteryPairExcludesMysteryBrewAndProducesDistinctKinds() {
        Random rng = new Random(42L);
        List<PotionKind> all = List.of(PotionKind.values());
        for (int i = 0; i < 40; i++) {
            List<PotionKind> pair = PotionLogic.pickMysteryPair(all, rng);
            assertEquals(2, pair.size());
            assertNotEquals(pair.get(0), pair.get(1));
            assertFalse(pair.contains(PotionKind.MYSTERY_BREW));
        }
        assertTrue(PotionLogic.pickMysteryPair(List.of(), rng).isEmpty());
        assertTrue(PotionLogic.pickMysteryPair(List.of(PotionKind.MYSTERY_BREW), rng).isEmpty());
        assertEquals(
                List.of(PotionKind.MAGNET),
                PotionLogic.pickMysteryPair(List.of(PotionKind.MAGNET, PotionKind.MAGNET, PotionKind.MYSTERY_BREW), rng));
    }

    @Test
    void oreSonarComputesEightJapaneseDirectionsAndIdentifiesRareOres() {
        assertEquals("北", PotionSpecialEffects.cardinalDirectionJa(0.0, -10.0));
        assertEquals("北東", PotionSpecialEffects.cardinalDirectionJa(10.0, -10.0));
        assertEquals("東", PotionSpecialEffects.cardinalDirectionJa(10.0, 0.0));
        assertEquals("南東", PotionSpecialEffects.cardinalDirectionJa(10.0, 10.0));
        assertEquals("南", PotionSpecialEffects.cardinalDirectionJa(0.0, 10.0));
        assertEquals("南西", PotionSpecialEffects.cardinalDirectionJa(-10.0, 10.0));
        assertEquals("西", PotionSpecialEffects.cardinalDirectionJa(-10.0, 0.0));
        assertEquals("北西", PotionSpecialEffects.cardinalDirectionJa(-10.0, -10.0));
        assertEquals("足元", PotionSpecialEffects.cardinalDirectionJa(0.1, -0.1));

        assertTrue(PotionSpecialEffects.isRareOre(Material.DIAMOND_ORE));
        assertTrue(PotionSpecialEffects.isRareOre(Material.DEEPSLATE_DIAMOND_ORE));
        assertTrue(PotionSpecialEffects.isRareOre(Material.EMERALD_ORE));
        assertTrue(PotionSpecialEffects.isRareOre(Material.DEEPSLATE_EMERALD_ORE));
        assertTrue(PotionSpecialEffects.isRareOre(Material.ANCIENT_DEBRIS));
        assertTrue(PotionSpecialEffects.isRareOre(Material.GOLD_ORE));
        assertTrue(PotionSpecialEffects.isRareOre(Material.DEEPSLATE_GOLD_ORE));
        assertTrue(PotionSpecialEffects.isRareOre(Material.NETHER_GOLD_ORE));
        assertFalse(PotionSpecialEffects.isRareOre(Material.COAL_ORE));
        assertFalse(PotionSpecialEffects.isRareOre(Material.IRON_ORE));
        assertEquals("古代の残骸", PotionSpecialEffects.oreNameJa(Material.ANCIENT_DEBRIS));
    }

    @Test
    void newSixAttributeModifiersMatchContractAndNeverTouchEntityReach() {
        List<String> keys = PotionLogic.allModifierKeys();
        assertEquals(11, keys.size());
        assertEquals(11, new HashSet<>(keys).size());
        assertTrue(keys.containsAll(List.of(
                "moon_leap_jump",
                "moon_leap_safe_fall",
                "dash_wind_speed",
                "dash_wind_step",
                "rainbow_aura_luck",
                "titan_reach_block")));

        List<PotionLogic.ModifierSpec> moon = PotionLogic.modifiers(PotionKind.MOON_LEAP);
        assertEquals(2, moon.size());
        assertEquals(new PotionLogic.ModifierSpec("moon_leap_jump", "jump_strength", 0.26, PotionLogic.Operation.ADD_NUMBER), moon.get(0));
        assertEquals(new PotionLogic.ModifierSpec("moon_leap_safe_fall", "safe_fall_distance", 12.0, PotionLogic.Operation.ADD_NUMBER), moon.get(1));

        List<PotionLogic.ModifierSpec> dash = PotionLogic.modifiers(PotionKind.DASH_WIND);
        assertEquals(2, dash.size());
        assertEquals(new PotionLogic.ModifierSpec("dash_wind_speed", "movement_speed", 0.25, PotionLogic.Operation.ADD_SCALAR), dash.get(0));
        assertEquals(new PotionLogic.ModifierSpec("dash_wind_step", "step_height", 0.4, PotionLogic.Operation.ADD_NUMBER), dash.get(1));

        List<PotionLogic.ModifierSpec> rainbow = PotionLogic.modifiers(PotionKind.RAINBOW_AURA);
        assertEquals(List.of(new PotionLogic.ModifierSpec("rainbow_aura_luck", "luck", 1.0, PotionLogic.Operation.ADD_NUMBER)), rainbow);

        List<PotionLogic.ModifierSpec> titan = PotionLogic.modifiers(PotionKind.TITAN_REACH);
        assertEquals(List.of(new PotionLogic.ModifierSpec("titan_reach_block", "block_interaction_range", 2.5, PotionLogic.Operation.ADD_NUMBER)), titan);
        for (PotionKind kind : PotionKind.values()) {
            for (PotionLogic.ModifierSpec spec : PotionLogic.modifiers(kind)) {
                assertNotEquals("entity_interaction_range", spec.attribute());
            }
        }
    }

    @Test
    void tempIceTrackerAndPureWaterAndDashWallAndRaidWorldGuards() {
        PotionSpecialEffects.TempIceTracker tracker = new PotionSpecialEffects.TempIceTracker();
        UUID worldA = UUID.randomUUID();
        UUID worldB = UUID.randomUUID();
        PotionSpecialEffects.BlockPos p1 = new PotionSpecialEffects.BlockPos(worldA, 2, 63, 3);
        PotionSpecialEffects.BlockPos p2 = new PotionSpecialEffects.BlockPos(worldA, 20, 63, 3);
        PotionSpecialEffects.BlockPos p3 = new PotionSpecialEffects.BlockPos(worldB, 2, 63, 3);

        tracker.mark(p1, 2_000L);
        tracker.mark(p2, 4_000L);
        tracker.mark(p3, 5_000L);
        assertEquals(3, tracker.size());
        assertTrue(tracker.contains(p1));
        assertTrue(tracker.pollExpired(1_999L).isEmpty());
        assertEquals(List.of(p1), tracker.pollExpired(2_000L));
        assertFalse(tracker.contains(p1));
        assertEquals(List.of(p2), tracker.consumeChunk(worldA, 1, 0));
        assertEquals(1, tracker.size());
        assertEquals(List.of(p3), tracker.drainAll());
        assertEquals(0, tracker.size());

        assertTrue(PotionSpecialEffects.isPureWaterSourceData(Material.WATER, levelled(0)));
        assertFalse(PotionSpecialEffects.isPureWaterSourceData(Material.WATER, levelled(1)));
        assertFalse(PotionSpecialEffects.isPureWaterSourceData(Material.LAVA, levelled(0)));
        assertFalse(PotionSpecialEffects.isPureWaterSourceData(Material.FROSTED_ICE, null));

        assertTrue(PotionSpecialEffects.isRaidWorldName("fugu_raid"));
        assertTrue(PotionSpecialEffects.isRaidWorldName("FUGU_RAID_session_1"));
        assertFalse(PotionSpecialEffects.isRaidWorldName("world"));
        assertFalse(PotionSpecialEffects.isRaidWorldName(null));

        assertTrue(PotionSpecialEffects.isDashBlocked(0.5, 64.0, 0.5, 1.0, 0.0, (x, y, z) -> x == 1 && y == 64 && z == 0));
        assertFalse(PotionSpecialEffects.isDashBlocked(0.5, 64.0, 0.5, 1.0, 0.0, (x, y, z) -> false));

        Vector pulled = PotionSpecialEffects.clampMagnetVelocity(new Vector(8.0, 0.0, 0.0));
        assertTrue(pulled.length() <= PotionSpecialEffects.MAGNET_MAX_SPEED + 1.0e-9);
    }

    @Test
    void bossSignalsDetectsHuntBossRaidTagsAndVanillaBossTypes() {
        assertFalse(BossSignals.isAnyBoss(null));
        assertFalse(BossSignals.isHuntBoss(null));

        Entity hunt = stubEntity(EntityType.ZOMBIE, Set.of(BossSignals.HUNT_BOSS_TAG));
        Entity genericBoss = stubEntity(EntityType.ZOMBIE, Set.of(BossSignals.BOSS_TAG));
        Entity raidBoss = stubEntity(EntityType.ZOMBIE, Set.of(BossSignals.RAID_BOSS_TAG));
        Entity raidMini = stubEntity(EntityType.SKELETON, Set.of(BossSignals.RAID_MINIBOSS_TAG));
        Entity raidPillar = stubEntity(EntityType.ARMOR_STAND, Set.of(BossSignals.RAID_BOSS_PILLAR_TAG));
        Entity dragon = stubEntity(EntityType.ENDER_DRAGON, Set.of());
        Entity wither = stubEntity(EntityType.WITHER, Set.of());
        Entity warden = stubEntity(EntityType.WARDEN, Set.of());
        Entity elder = stubEntity(EntityType.ELDER_GUARDIAN, Set.of());
        Entity normal = stubEntity(EntityType.ZOMBIE, Set.of());

        assertTrue(BossSignals.isHuntBoss(hunt));
        assertTrue(BossSignals.isHuntBoss(genericBoss));
        assertFalse(BossSignals.isHuntBoss(raidBoss));

        assertTrue(BossSignals.isAnyBoss(hunt));
        assertTrue(BossSignals.isAnyBoss(genericBoss));
        assertTrue(BossSignals.isAnyBoss(raidBoss));
        assertTrue(BossSignals.isAnyBoss(raidMini));
        assertTrue(BossSignals.isAnyBoss(raidPillar));
        assertTrue(BossSignals.isAnyBoss(dragon));
        assertTrue(BossSignals.isAnyBoss(wither));
        assertTrue(BossSignals.isAnyBoss(warden));
        assertTrue(BossSignals.isAnyBoss(elder));
        assertFalse(BossSignals.isAnyBoss(normal));
    }

    @Test
    void decoyTauntTargetsOnlyHostileMobsAndExcludesPetsVillagersAndBosses() {
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(null));

        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Monster.class, EntityType.ZOMBIE, false, Set.of(), Set.of())));
        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Slime.class, EntityType.SLIME, false, Set.of(), Set.of())));
        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(MagmaCube.class, EntityType.MAGMA_CUBE, false, Set.of(), Set.of())));
        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Phantom.class, EntityType.PHANTOM, false, Set.of(), Set.of())));
        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Ghast.class, EntityType.GHAST, false, Set.of(), Set.of())));
        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Hoglin.class, EntityType.HOGLIN, false, Set.of(), Set.of())));
        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Shulker.class, EntityType.SHULKER, false, Set.of(), Set.of())));
        assertTrue(PotionSpecialEffects.isDecoyTauntTarget(stubMob(
                Monster.class,
                EntityType.SKELETON,
                false,
                Set.of(),
                Set.of(NamespacedKey.fromString("fugu_raid:raid_mob_run_id")))));

        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Player.class, EntityType.PLAYER, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Villager.class, EntityType.VILLAGER, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(WanderingTrader.class, EntityType.WANDERING_TRADER, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Cow.class, EntityType.COW, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(IronGolem.class, EntityType.IRON_GOLEM, false, Set.of(), Set.of())));

        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Wolf.class, EntityType.WOLF, true, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Wolf.class, EntityType.WOLF, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Cat.class, EntityType.CAT, true, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Parrot.class, EntityType.PARROT, true, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Fox.class, EntityType.FOX, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Allay.class, EntityType.ALLAY, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Axolotl.class, EntityType.AXOLOTL, false, Set.of(), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(TropicalFish.class, EntityType.TROPICAL_FISH, false, Set.of(), Set.of())));

        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(stubMob(
                Monster.class,
                EntityType.ZOMBIE,
                false,
                Set.of(),
                Set.of(NamespacedKey.fromString("fuguplayerux:pet_owner")))));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(stubMob(
                Mob.class,
                EntityType.ALLAY,
                false,
                Set.of(),
                Set.of(NamespacedKey.fromString("fuguplayerux:pet_id")))));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(stubMob(
                Monster.class,
                EntityType.ZOMBIE,
                false,
                Set.of(),
                Set.of(NamespacedKey.fromString("fugucombat:necro_minion_owner")))));

        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Monster.class, EntityType.ZOMBIE, false, Set.of(BossSignals.RAID_BOSS_TAG), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Monster.class, EntityType.ZOMBIE, false, Set.of(BossSignals.HUNT_BOSS_TAG), Set.of())));
        assertFalse(PotionSpecialEffects.isDecoyTauntTarget(
                stubMob(Monster.class, EntityType.WARDEN, false, Set.of(), Set.of())));
    }

    @Test
    void rainbowPaletteHasSevenVividColorsAndDecoyHeadFallbackHandlesNull() {
        assertEquals(7, PotionSpecialEffects.RAINBOW_PALETTE_RGB.length);
        assertEquals(1.25f, PotionSpecialEffects.RAINBOW_DUST_SIZE);
        assertEquals(Color.fromRGB(0xFF3B30), PotionSpecialEffects.rainbowColor(0));
        assertEquals(Color.fromRGB(0xFF8C00), PotionSpecialEffects.rainbowColor(1));
        assertEquals(Color.fromRGB(0xFFE020), PotionSpecialEffects.rainbowColor(2));
        assertEquals(Color.fromRGB(0x34C759), PotionSpecialEffects.rainbowColor(3));
        assertEquals(Color.fromRGB(0x00D4FF), PotionSpecialEffects.rainbowColor(4));
        assertEquals(Color.fromRGB(0x2F6BFF), PotionSpecialEffects.rainbowColor(5));
        assertEquals(Color.fromRGB(0xB54BFF), PotionSpecialEffects.rainbowColor(6));
        assertEquals(Color.fromRGB(0xB54BFF), PotionSpecialEffects.rainbowColor(-1));
        assertEquals(Color.fromRGB(0xFF3B30), PotionSpecialEffects.rainbowColor(7));

        assertTrue(PotionSpecialEffects.needsDecoyHeadFallback(null));
    }

    private static Entity stubMob(
            Class<?> iface, EntityType type, boolean tamed, Set<String> tags, Set<NamespacedKey> pdcKeys) {
        PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(),
                new Class<?>[] {PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getKeys" -> pdcKeys;
                    case "has" -> args != null && args.length > 0 && pdcKeys.contains(args[0]);
                    default -> null;
                });
        return (Entity) Proxy.newProxyInstance(
                iface.getClassLoader(),
                new Class<?>[] {iface},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> type;
                    case "getScoreboardTags" -> tags;
                    case "isTamed" -> tamed;
                    case "getPersistentDataContainer" -> pdc;
                    default -> null;
                });
    }

    private static BlockData levelled(int level) {
        return (BlockData) Proxy.newProxyInstance(
                Levelled.class.getClassLoader(),
                new Class<?>[] {Levelled.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLevel" -> level;
                    case "getMaximumLevel" -> 15;
                    case "getMaterial" -> Material.WATER;
                    default -> null;
                });
    }

    private static Entity stubEntity(EntityType type, Set<String> tags) {
        return (Entity) Proxy.newProxyInstance(
                Entity.class.getClassLoader(),
                new Class<?>[] {Entity.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> type;
                    case "getScoreboardTags" -> tags;
                    default -> null;
                });
    }

    private record SingleNumberConfig(String key, double value) implements PotionTuning.ConfigNumbers {
        @Override
        public boolean contains(String path) {
            return key.equals(path);
        }

        @Override
        public Double number(String path) {
            return key.equals(path) ? value : null;
        }

        @Override
        public Map<String, Double> section(String path) {
            return Map.of();
        }
    }
}
