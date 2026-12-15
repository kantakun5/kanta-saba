package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;

/**
 * B-248 / B222-D014 negative/positive controls for the six LootingNativeLootPolicy conditions.
 * Pure-snapshot tests: the policy never receives a death-drop list, so picked-up loot cannot be
 * duplicated by construction (see {@link #pickedUpLootIsNeverDuplicated}).
 */
final class LootingNativeLootPolicyTest {

    private static final Set<String> ALLOWED = Set.of("world", "world_nether", "world_the_end");

    /** Mutable builder over fully-eligible defaults (adult natural zombie in {@code world}). */
    private static final class B {
        String spawnReason = "NATURAL";
        String worldName = "world";
        boolean doMobLoot = true;
        boolean player = false;
        boolean mob = true;
        boolean tamed = false;
        Boolean adult = Boolean.TRUE;
        boolean concreteBaby = false;
        Integer slimeSize = null;
        Set<String> tags = new HashSet<>();
        Set<String> pdcKeys = new HashSet<>();
        String lootTableKey = "minecraft:entities/zombie";
        EntityType entityType = EntityType.ZOMBIE;
        boolean burning = false;
        Boolean sheared = null;
        DyeColor sheepColor = DyeColor.WHITE;

        B type(EntityType type, String lootTable) {
            this.entityType = type;
            this.lootTableKey = lootTable;
            return this;
        }

        LootingNativeLootPolicy.Snapshot build() {
            return new LootingNativeLootPolicy.Snapshot(
                    spawnReason, worldName, doMobLoot, player, mob, tamed, adult, concreteBaby,
                    slimeSize, tags, pdcKeys, lootTableKey, entityType, burning, sheared, sheepColor);
        }
    }

    private static LootingNativeLootPolicy.Snapshot eligibleZombie() {
        return new B().build();
    }

    private static boolean eligible(LootingNativeLootPolicy.Snapshot s) {
        return LootingNativeLootPolicy.isEligible(s, ALLOWED);
    }

    // ---- Condition 1: natural spawn reasons --------------------------------------------

    @Test
    void allWhitelistedSpawnReasonsPass() {
        for (String reason : LootingNativeLootPolicy.NATURAL_SPAWN_REASONS) {
            B b = new B();
            b.spawnReason = reason;
            assertTrue(eligible(b.build()), reason);
        }
        assertEquals(27, LootingNativeLootPolicy.NATURAL_SPAWN_REASONS.size());
    }

    @Test
    void nonNaturalSpawnReasonsFail() {
        for (String reason :
                List.of(
                        "CUSTOM", "COMMAND", "SPAWNER_EGG", "DISPENSE_EGG", "DEFAULT", "SPELL",
                        "POTION_EFFECT", "ENCHANTMENT", "DUPLICATION", "BUILD_WITHER")) {
            B b = new B();
            b.spawnReason = reason;
            assertFalse(eligible(b.build()), reason);
        }
        B nullReason = new B();
        nullReason.spawnReason = null;
        assertFalse(eligible(nullReason.build()));
    }

    // ---- Condition 2: world + DO_MOB_LOOT ----------------------------------------------

    @Test
    void mobLootRuleOffFails() {
        B b = new B();
        b.doMobLoot = false;
        assertFalse(eligible(b.build()));
    }

    @Test
    void worldAllowListAndPrefixes() {
        B unknown = new B();
        unknown.worldName = "custom_world";
        assertFalse(eligible(unknown.build()));

        // Empty allow-list is deny-all (design condition 2).
        assertFalse(LootingNativeLootPolicy.isEligible(eligibleZombie(), Set.of()));
        assertFalse(LootingNativeLootPolicy.isEligible(eligibleZombie(), null));

        // Raid/hunt prefixes are refused even when explicitly allowed.
        for (String world : List.of("fugu_raid_1", "fugu_hunt_arena")) {
            B b = new B();
            b.worldName = world;
            assertFalse(
                    LootingNativeLootPolicy.isEligible(b.build(), Set.of(world)), world);
        }
        B nullWorld = new B();
        nullWorld.worldName = null;
        assertFalse(eligible(nullWorld.build()));

        B nether = new B();
        nether.worldName = "world_nether";
        assertTrue(eligible(nether.build()));
    }

    // ---- Condition 3: kind / ownership / babies / slime size ----------------------------

    @Test
    void playerNonMobAndTamedFail() {
        B player = new B();
        player.player = true;
        assertFalse(eligible(player.build()));

        B nonMob = new B();
        nonMob.mob = false;
        assertFalse(eligible(nonMob.build()));

        B tamed = new B();
        tamed.tamed = true;
        assertFalse(eligible(tamed.build()));
    }

    @Test
    void babyZombieAgeGateIndependentNegativeControl() {
        // NATURAL reason passes condition 1; the age gate alone must zero the extras.
        B baby = new B();
        baby.adult = Boolean.FALSE;
        assertFalse(eligible(baby.build()));

        // Concrete Zombie#isBaby must exclude even if Ageable reports adult.
        B concrete = new B();
        concrete.concreteBaby = true;
        assertFalse(eligible(concrete.build()));
        assertEquals(
                0,
                LootingNativeLootPolicy.resolve(concrete.build(), ALLOWED, 8, () -> 0.0)
                        .addedXp());
    }

    @Test
    void breedingBabyCowExcludedButBreedingAdultPasses() {
        // Age discrimination, not the reason: BREEDING is whitelisted, babies still excluded.
        B babyCow = new B().type(EntityType.COW, "minecraft:entities/cow");
        babyCow.spawnReason = "BREEDING";
        babyCow.adult = Boolean.FALSE;
        assertFalse(eligible(babyCow.build()));
        assertEquals(
                0,
                LootingNativeLootPolicy.resolve(babyCow.build(), ALLOWED, 8, () -> 0.0)
                        .addedXp());

        B adultCow = new B().type(EntityType.COW, "minecraft:entities/cow");
        adultCow.spawnReason = "BREEDING";
        adultCow.adult = Boolean.TRUE;
        assertTrue(eligible(adultCow.build()));
    }

    @Test
    void slimeSizeGate() {
        B big = new B().type(EntityType.SLIME, "minecraft:entities/slime");
        big.slimeSize = 4;
        assertFalse(eligible(big.build()));

        B small = new B().type(EntityType.SLIME, "minecraft:entities/slime");
        small.slimeSize = 1;
        assertTrue(eligible(small.build()));
    }

    // ---- Condition 4: Fugu tags / PDC ----------------------------------------------------

    @Test
    void excludedScoreboardTagsFail() {
        for (String tag :
                List.of(
                        "fugu_combat_minion", "fugu_combat_training_dummy",
                        "fugu_combat_studio_dummy", "boss", "fugu_hunt_wave2",
                        "fugu_raid_boss", "fugu_pet_owner_cat")) {
            B b = new B();
            b.tags = Set.of(tag);
            assertFalse(eligible(b.build()), tag);
        }
        // Near misses are not exact/prefix matches and must pass.
        for (String tag : List.of("bossman", "fugu_hunt", "my_fugu_pet_x")) {
            B b = new B();
            b.tags = Set.of(tag);
            assertTrue(eligible(b.build()), tag);
        }
    }

    @Test
    void excludedPdcKeysFail() {
        for (String key :
                List.of(
                        "fugucombat:necro_minion_owner",
                        "fuguplayerux:pet_owner",
                        "fuguplayerux:pet_id",
                        "fugu_potions:decoy_owner",
                        "fugu_raid:anything",
                        "fugucombat:training_dummy_7")) {
            B b = new B();
            b.pdcKeys = Set.of(key);
            assertFalse(eligible(b.build()), key);
        }
        for (String key : List.of("fugucombat:other", "other:pet_owner", "fugucombat:training_dummy")) {
            B b = new B();
            b.pdcKeys = Set.of(key);
            assertTrue(eligible(b.build()), key);
        }
    }

    // ---- Condition 5: vanilla loot table -------------------------------------------------

    @Test
    void lootTableGate() {
        B missing = new B();
        missing.lootTableKey = null;
        assertFalse(eligible(missing.build()));

        B chestTable = new B();
        chestTable.lootTableKey = "minecraft:chests/simple_dungeon";
        assertFalse(eligible(chestTable.build()));

        B customTable = new B();
        customTable.lootTableKey = "custom:entities/zombie";
        assertFalse(eligible(customTable.build()));

        assertTrue(eligible(eligibleZombie()));
    }

    // ---- Condition 6 + closed material table ---------------------------------------------

    @Test
    void closedTableCoversEveryDesignEntry() {
        Map<EntityType, List<Material>> expected = new EnumMap<>(EntityType.class);
        expected.put(EntityType.ZOMBIE, List.of(Material.ROTTEN_FLESH));
        expected.put(EntityType.HUSK, List.of(Material.ROTTEN_FLESH));
        expected.put(EntityType.DROWNED, List.of(Material.ROTTEN_FLESH));
        expected.put(EntityType.SKELETON, List.of(Material.BONE, Material.ARROW));
        expected.put(EntityType.STRAY, List.of(Material.BONE, Material.ARROW));
        expected.put(EntityType.BOGGED, List.of(Material.BONE, Material.ARROW));
        expected.put(EntityType.WITHER_SKELETON, List.of(Material.COAL, Material.BONE));
        expected.put(EntityType.CREEPER, List.of(Material.GUNPOWDER));
        expected.put(EntityType.SPIDER, List.of(Material.STRING, Material.SPIDER_EYE));
        expected.put(EntityType.CAVE_SPIDER, List.of(Material.STRING, Material.SPIDER_EYE));
        expected.put(EntityType.ENDERMAN, List.of(Material.ENDER_PEARL));
        expected.put(EntityType.BLAZE, List.of(Material.BLAZE_ROD));
        expected.put(EntityType.GHAST, List.of(Material.GUNPOWDER, Material.GHAST_TEAR));
        expected.put(EntityType.MAGMA_CUBE, List.of(Material.MAGMA_CREAM));
        expected.put(EntityType.SLIME, List.of(Material.SLIME_BALL));
        expected.put(
                EntityType.WITCH,
                List.of(
                        Material.REDSTONE, Material.GLOWSTONE_DUST, Material.SUGAR,
                        Material.GLASS_BOTTLE));
        expected.put(EntityType.PHANTOM, List.of(Material.PHANTOM_MEMBRANE));
        expected.put(EntityType.GUARDIAN, List.of(Material.PRISMARINE_SHARD));
        expected.put(EntityType.ELDER_GUARDIAN, List.of(Material.PRISMARINE_SHARD));
        expected.put(EntityType.SHULKER, List.of(Material.SHULKER_SHELL));
        expected.put(
                EntityType.PIGLIN, List.of(Material.GOLD_NUGGET, Material.ROTTEN_FLESH));
        expected.put(
                EntityType.ZOMBIFIED_PIGLIN,
                List.of(Material.GOLD_NUGGET, Material.ROTTEN_FLESH));
        expected.put(EntityType.COW, List.of(Material.BEEF, Material.LEATHER));
        expected.put(EntityType.MOOSHROOM, List.of(Material.BEEF, Material.LEATHER));
        expected.put(EntityType.PIG, List.of(Material.PORKCHOP));
        expected.put(EntityType.CHICKEN, List.of(Material.CHICKEN, Material.FEATHER));
        expected.put(EntityType.SHEEP, List.of(Material.MUTTON, Material.WHITE_WOOL));
        expected.put(EntityType.RABBIT, List.of(Material.RABBIT_HIDE, Material.RABBIT));
        expected.put(EntityType.SQUID, List.of(Material.INK_SAC));
        expected.put(EntityType.GLOW_SQUID, List.of(Material.GLOW_INK_SAC));
        expected.put(EntityType.IRON_GOLEM, List.of(Material.IRON_INGOT));

        assertEquals(expected.keySet(), LootingNativeLootPolicy.table().keySet());
        expected.forEach(
                (type, materials) ->
                        assertEquals(
                                materials,
                                LootingNativeLootPolicy.materialsFor(type, false, false),
                                type.name()));
    }

    @Test
    void burningSwapsCookableDrops() {
        assertEquals(
                List.of(Material.COOKED_BEEF, Material.LEATHER),
                LootingNativeLootPolicy.materialsFor(EntityType.COW, true, false));
        assertEquals(
                List.of(Material.COOKED_BEEF, Material.LEATHER),
                LootingNativeLootPolicy.materialsFor(EntityType.MOOSHROOM, true, false));
        assertEquals(
                List.of(Material.COOKED_PORKCHOP),
                LootingNativeLootPolicy.materialsFor(EntityType.PIG, true, false));
        assertEquals(
                List.of(Material.COOKED_CHICKEN, Material.FEATHER),
                LootingNativeLootPolicy.materialsFor(EntityType.CHICKEN, true, false));
        assertEquals(
                List.of(Material.COOKED_MUTTON, Material.WHITE_WOOL),
                LootingNativeLootPolicy.materialsFor(EntityType.SHEEP, true, false));
        assertEquals(
                List.of(Material.RABBIT_HIDE, Material.COOKED_RABBIT),
                LootingNativeLootPolicy.materialsFor(EntityType.RABBIT, true, false));
        // Non-cookable entries are unchanged by burning.
        assertEquals(
                List.of(Material.ROTTEN_FLESH),
                LootingNativeLootPolicy.materialsFor(EntityType.ZOMBIE, true, false));
    }

    @Test
    void shearedSheepLosesOnlyWool() {
        assertEquals(
                List.of(Material.MUTTON),
                LootingNativeLootPolicy.materialsFor(EntityType.SHEEP, false, true));
        assertEquals(
                List.of(Material.COOKED_MUTTON),
                LootingNativeLootPolicy.materialsFor(EntityType.SHEEP, true, true));

        B sheared = new B().type(EntityType.SHEEP, "minecraft:entities/sheep");
        sheared.sheared = Boolean.TRUE;
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(sheared.build(), ALLOWED, 4, () -> 0.0);
        assertEquals(4, result.addedXp());
        assertEquals(
                List.of(Material.MUTTON),
                result.items().stream()
                        .map(LootingNativeLootPolicy.DropAmount::material)
                        .distinct()
                        .toList());
    }

    // ---- Sheep wool colour (P2-7): wool follows the sheep, sheared sheep lose only wool ------

    @Test
    void everyDyeColorMapsToMatchingWool() {
        for (DyeColor color : DyeColor.values()) {
            assertEquals(
                    List.of(Material.MUTTON, Material.valueOf(color.name() + "_WOOL")),
                    LootingNativeLootPolicy.materialsFor(EntityType.SHEEP, false, false, color),
                    color.name());
        }
    }

    @Test
    void colouredUnshearedSheepDropsMatchingWoolAndMutton() {
        B red = new B().type(EntityType.SHEEP, "minecraft:entities/sheep");
        red.sheepColor = DyeColor.RED;
        red.sheared = Boolean.FALSE;
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(red.build(), ALLOWED, 2, () -> 0.0);
        assertEquals(2, result.addedXp());
        assertEquals(
                List.of(Material.MUTTON, Material.RED_WOOL),
                result.items().stream().map(LootingNativeLootPolicy.DropAmount::material).toList());

        // Burning swaps only the mutton; wool still follows the sheep's colour.
        assertEquals(
                List.of(Material.COOKED_MUTTON, Material.BLUE_WOOL),
                LootingNativeLootPolicy.materialsFor(EntityType.SHEEP, true, false, DyeColor.BLUE));
    }

    @Test
    void unspecifiedSheepColorDefaultsToWhiteWool() {
        B unspecified = new B().type(EntityType.SHEEP, "minecraft:entities/sheep");
        unspecified.sheepColor = null;
        unspecified.sheared = Boolean.FALSE;
        LootingNativeLootPolicy.Snapshot snapshot = unspecified.build();
        assertEquals(DyeColor.WHITE, snapshot.sheepColor(), "null colour is normalised to WHITE");
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(snapshot, ALLOWED, 2, () -> 0.0);
        assertTrue(
                result.items().stream()
                        .anyMatch(drop -> drop.material() == Material.WHITE_WOOL));
        // The pre-colour (15-arg) constructor also defaults to WHITE.
        assertEquals(
                DyeColor.WHITE,
                new LootingNativeLootPolicy.Snapshot(
                                snapshot.spawnReason(),
                                snapshot.worldName(),
                                snapshot.doMobLoot(),
                                snapshot.player(),
                                snapshot.mob(),
                                snapshot.tamed(),
                                snapshot.adult(),
                                snapshot.concreteBaby(),
                                snapshot.slimeSize(),
                                snapshot.scoreboardTags(),
                                snapshot.pdcKeys(),
                                snapshot.lootTableKey(),
                                snapshot.entityType(),
                                snapshot.burning(),
                                snapshot.sheared())
                        .sheepColor());
    }

    @Test
    void shearedColouredSheepLosesOnlyWoolKeepsMuttonAndXp() {
        assertEquals(
                List.of(Material.MUTTON),
                LootingNativeLootPolicy.materialsFor(EntityType.SHEEP, false, true, DyeColor.RED));
        assertEquals(
                List.of(Material.COOKED_MUTTON),
                LootingNativeLootPolicy.materialsFor(EntityType.SHEEP, true, true, DyeColor.RED));

        B shearedRed = new B().type(EntityType.SHEEP, "minecraft:entities/sheep");
        shearedRed.sheepColor = DyeColor.RED;
        shearedRed.sheared = Boolean.TRUE;
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(shearedRed.build(), ALLOWED, 4, () -> 0.0);
        assertEquals(4, result.addedXp(), "shearing must not remove the XP");
        assertEquals(
                List.of(Material.MUTTON),
                result.items().stream()
                        .map(LootingNativeLootPolicy.DropAmount::material)
                        .distinct()
                        .toList());
    }

    @Test
    void unregisteredMobGrantsNothing() {
        for (EntityType type : List.of(EntityType.VILLAGER, EntityType.BAT)) {
            B b = new B().type(type, "minecraft:entities/" + type.name().toLowerCase());
            assertFalse(eligible(b.build()), type.name());
            LootingNativeLootPolicy.Result result =
                    LootingNativeLootPolicy.resolve(b.build(), ALLOWED, 8, () -> 0.0);
            assertTrue(result.items().isEmpty(), type.name());
            assertEquals(0, result.addedXp(), type.name());
        }
    }

    // ---- Generation / picked-up loot separation -------------------------------------------

    @Test
    void eligibleZombieGeneratesNativeFleshAndXp() {
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(eligibleZombie(), ALLOWED, 4, () -> 0.0);
        assertEquals(4, result.addedXp());
        assertEquals(1, result.items().size());
        assertEquals(Material.ROTTEN_FLESH, result.items().get(0).material());
        assertEquals(4, result.items().get(0).amount());
    }

    @Test
    void pickedUpLootIsNeverDuplicated() {
        // A natural adult zombie holding a picked-up gacha ticket / plain diamond: the policy
        // input contains no death-drop list at all, so extras can only be native flesh + XP.
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(eligibleZombie(), ALLOWED, 4, () -> 0.0);
        assertTrue(
                result.items().stream()
                        .allMatch(drop -> drop.material() == Material.ROTTEN_FLESH));
        assertFalse(
                result.items().stream()
                        .anyMatch(
                                drop ->
                                        drop.material() == Material.DIAMOND
                                                || drop.material() == Material.PAPER));
        // Native loot and added XP still occur independently of the held loot.
        assertEquals(4, result.addedXp());
        assertFalse(result.items().isEmpty());
    }

    @Test
    void failedRollsStillGrantXpButIneligibleGrantsNeither() {
        LootingNativeLootPolicy.Result failed =
                LootingNativeLootPolicy.resolve(eligibleZombie(), ALLOWED, 4, () -> 0.99);
        assertTrue(failed.items().isEmpty());
        assertEquals(4, failed.addedXp());

        B custom = new B();
        custom.spawnReason = "CUSTOM";
        LootingNativeLootPolicy.Result none =
                LootingNativeLootPolicy.resolve(custom.build(), ALLOWED, 4, () -> 0.0);
        assertTrue(none.items().isEmpty());
        assertEquals(0, none.addedXp());
    }

    @Test
    void zeroRollsGrantNothingEvenWhenEligible() {
        LootingNativeLootPolicy.Result result =
                LootingNativeLootPolicy.resolve(eligibleZombie(), ALLOWED, 0, () -> 0.0);
        assertTrue(result.items().isEmpty());
        assertEquals(0, result.addedXp());
    }

    @Test
    void rollExtrasUsesFiftyPercent() {
        assertEquals(0, LootingNativeLootPolicy.rollExtras(0, () -> 0.0));
        assertEquals(4, LootingNativeLootPolicy.rollExtras(4, () -> 0.0));
        assertEquals(0, LootingNativeLootPolicy.rollExtras(8, () -> 0.50));
        assertEquals(8, LootingNativeLootPolicy.rollExtras(8, () -> 0.49));
    }

    @Test
    void nullSnapshotIsIneligible() {
        assertFalse(LootingNativeLootPolicy.isEligible(null, ALLOWED));
        assertEquals(
                0, LootingNativeLootPolicy.resolve(null, ALLOWED, 8, () -> 0.0).addedXp());
    }
}
