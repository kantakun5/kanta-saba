package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.junit.jupiter.api.Test;

final class B153Lane2BCombatToolInfinityTest {
    @Test
    void bridgeLootingPowerSubtractsOnlyVanillaMainLevel() {
        assertEquals(1793, LootingEnchantListener.bridgeLootingPower(2048, 255, true));
        assertEquals(0, LootingEnchantListener.bridgeLootingPower(5, 5, true));
        assertEquals(3841, LootingEnchantListener.bridgeLootingPower(2048 + 2048, 255, true));
        assertEquals(2048, LootingEnchantListener.bridgeLootingPower(2048, 255, false));
        assertEquals(0, LootingEnchantListener.bridgeLootingPower(100, 255, true));
    }

    @Test
    void lootingPackStackAmountsSplitsOversizedAndConsolidatedStacksCleanly() {
        assertEquals(List.of(), LootingEnchantListener.packStackAmounts(0L, 64));
        assertEquals(List.of(64, 64, 22), LootingEnchantListener.packStackAmounts(150L, 64));
        assertEquals(List.of(64, 64), LootingEnchantListener.packStackAmounts(128L, 64));
        assertEquals(List.of(16, 4), LootingEnchantListener.packStackAmounts(20L, 16));
    }

    @Test
    void computeMendStepHandlesLv2048AndHugeValuesWithoutIntOverflow() {
        int perXp = 12288;
        assertArrayEquals(new long[] {0L, 0L}, ToolEnchantListener.computeMendStep(0, 100, perXp));
        assertArrayEquals(new long[] {0L, 0L}, ToolEnchantListener.computeMendStep(100, 0, perXp));
        assertArrayEquals(new long[] {0L, 0L}, ToolEnchantListener.computeMendStep(100, 10, 0));

        assertArrayEquals(new long[] {1L, 1L}, ToolEnchantListener.computeMendStep(1, 10, perXp));
        assertArrayEquals(
                new long[] {12288L, 1L}, ToolEnchantListener.computeMendStep(12288, 1, perXp));
        assertArrayEquals(
                new long[] {12289L, 2L}, ToolEnchantListener.computeMendStep(12289, 2, perXp));
        assertArrayEquals(
                new long[] {3_198_489L, 261L},
                ToolEnchantListener.computeMendStep(3_198_489, 500, perXp));

        long[] maxStep =
                ToolEnchantListener.computeMendStep(
                        Integer.MAX_VALUE, Integer.MAX_VALUE, perXp);
        assertEquals((long) Integer.MAX_VALUE, maxStep[0]);
        assertEquals(174_763L, maxStep[1]);
        assertTrue(maxStep[1] >= 1L && maxStep[1] <= Integer.MAX_VALUE);

        assertTrue(DurabilityEnchantListener.shouldCancelVanillaMend(perXp));
        assertTrue(DurabilityEnchantListener.shouldCancelVanillaMend(6));
        assertFalse(DurabilityEnchantListener.shouldCancelVanillaMend(2));
        assertFalse(DurabilityEnchantListener.shouldCancelVanillaMend(0));
    }

    @Test
    void reducedCombustSecondsConvertsTicksToSeconds() {
        assertEquals(14.5f, ArmorEnchantListener.reducedCombustSeconds(15.0f, 10), 1e-6f);
        assertEquals(0.0f, ArmorEnchantListener.reducedCombustSeconds(15.0f, 400), 1e-6f);
        assertEquals(15.0f, ArmorEnchantListener.reducedCombustSeconds(15.0f, 0), 1e-6f);
        assertEquals(0.0f, ArmorEnchantListener.reducedCombustSeconds(0.0f, 10), 1e-6f);
    }

    @Test
    void isUnprotectableCauseBlocksVoidKillBorderSuicideSonicBoomAndStarvation() {
        for (EntityDamageEvent.DamageCause unprotectable :
                List.of(
                        EntityDamageEvent.DamageCause.VOID,
                        EntityDamageEvent.DamageCause.KILL,
                        EntityDamageEvent.DamageCause.WORLD_BORDER,
                        EntityDamageEvent.DamageCause.SUICIDE,
                        EntityDamageEvent.DamageCause.SONIC_BOOM,
                        EntityDamageEvent.DamageCause.STARVATION)) {
            assertTrue(
                    ArmorEnchantListener.isUnprotectableCause(unprotectable),
                    unprotectable.name() + " must be unprotectable");
        }
        for (EntityDamageEvent.DamageCause protectable :
                List.of(
                        EntityDamageEvent.DamageCause.ENTITY_ATTACK,
                        EntityDamageEvent.DamageCause.FALL,
                        EntityDamageEvent.DamageCause.FIRE,
                        EntityDamageEvent.DamageCause.LAVA,
                        EntityDamageEvent.DamageCause.PROJECTILE)) {
            assertFalse(
                    ArmorEnchantListener.isUnprotectableCause(protectable),
                    protectable.name() + " must remain protectable");
        }
        assertFalse(ArmorEnchantListener.isUnprotectableCause(null));
    }

    @Test
    void vanillaFortuneBlocksIncludeWave2BlocksAndEnforceAntiDupeRules() {
        for (Material m :
                List.of(
                        Material.IRON_ORE,
                        Material.DEEPSLATE_IRON_ORE,
                        Material.GOLD_ORE,
                        Material.DEEPSLATE_GOLD_ORE,
                        Material.NETHER_WART,
                        Material.GRAVEL,
                        Material.GILDED_BLACKSTONE,
                        Material.SEA_LANTERN,
                        Material.CREAKING_HEART,
                        Material.SHORT_GRASS,
                        Material.FERN)) {
            assertTrue(
                    VanillaFortuneBlocks.isVanillaFortuneBlock(m),
                    m.name() + " must be a vanilla Fortune block");
        }

        assertTrue(FortuneRules.canMultiplyDrop(Material.GRAVEL, false, Material.FLINT));
        assertFalse(FortuneRules.canMultiplyDrop(Material.GRAVEL, false, Material.GRAVEL));

        assertTrue(FortuneRules.canApplyBridgeFortune(Material.NETHER_WART, true, 3, 3, false));
        assertFalse(FortuneRules.canApplyBridgeFortune(Material.NETHER_WART, true, 2, 3, false));
        assertTrue(FortuneRules.canMultiplyDrop(Material.NETHER_WART, true, Material.NETHER_WART));

        assertTrue(
                FortuneRules.canMultiplyDrop(
                        Material.SEA_LANTERN, false, Material.PRISMARINE_CRYSTALS));
        assertFalse(
                FortuneRules.canMultiplyDrop(
                        Material.SEA_LANTERN, false, Material.SEA_LANTERN));

        assertTrue(FortuneRules.canMultiplyDrop(Material.IRON_ORE, false, Material.RAW_IRON));
        assertFalse(FortuneRules.canMultiplyDrop(Material.IRON_ORE, false, Material.IRON_ORE));
        assertTrue(
                FortuneRules.canMultiplyDrop(
                        Material.CREAKING_HEART, false, Material.RESIN_CLUMP));
        assertFalse(
                FortuneRules.canMultiplyDrop(
                        Material.CREAKING_HEART, false, Material.CREAKING_HEART));

        for (Material crop :
                List.of(
                        Material.NETHER_WART,
                        Material.WHEAT,
                        Material.CARROTS,
                        Material.POTATOES,
                        Material.BEETROOTS,
                        Material.SWEET_BERRY_BUSH,
                        Material.COCOA)) {
            assertFalse(
                    PlacedBlockTracker.shouldTrackPlacement(crop, true),
                    crop.name() + " Ageable crop must not be tracked as player-placed");
        }
    }

    @Test
    void consumedEnchantAndInfinityBucketGuardsWorkAsSpecified() throws Exception {
        assertFalse(ConsumedEnchantListener.shouldAbsorbConsumed(true));
        assertTrue(ConsumedEnchantListener.shouldAbsorbConsumed(false));

        assertTrue(
                InfinityItemListener.isPowderSnowBucketPlace(
                        Material.POWDER_SNOW_BUCKET, Material.POWDER_SNOW));
        assertFalse(
                InfinityItemListener.isPowderSnowBucketPlace(
                        Material.WATER_BUCKET, Material.WATER));
        assertFalse(
                InfinityItemListener.isPowderSnowBucketPlace(
                        Material.STONE, Material.POWDER_SNOW));

        assertTrue(InfinityItemListener.isRefundableFluidBucket(Material.WATER_BUCKET, 1));
        assertTrue(InfinityItemListener.isRefundableFluidBucket(Material.LAVA_BUCKET, 1));
        assertFalse(InfinityItemListener.isRefundableFluidBucket(Material.WATER_BUCKET, 2));
        assertFalse(InfinityItemListener.isRefundableFluidBucket(Material.LAVA_BUCKET, 2));
        assertFalse(InfinityItemListener.isRefundableFluidBucket(Material.WATER_BUCKET, 0));
        assertFalse(InfinityItemListener.isRefundableFluidBucket(null, 1));
        for (Material excluded :
                List.of(
                        Material.AXOLOTL_BUCKET,
                        Material.TROPICAL_FISH_BUCKET,
                        Material.COD_BUCKET,
                        Material.SALMON_BUCKET,
                        Material.PUFFERFISH_BUCKET,
                        Material.TADPOLE_BUCKET,
                        Material.BUCKET,
                        Material.MILK_BUCKET,
                        Material.POWDER_SNOW_BUCKET)) {
            assertFalse(
                    InfinityItemListener.isRefundableFluidBucket(excluded, 1),
                    excluded.name() + " must not be refunded via onBucketEmpty");
        }

        EventHandler mendHandler =
                DurabilityEnchantListener.class
                        .getDeclaredMethod("onItemMend", PlayerItemMendEvent.class)
                        .getAnnotation(EventHandler.class);
        assertNotNull(mendHandler);
        assertEquals(EventPriority.HIGHEST, mendHandler.priority());
        assertTrue(mendHandler.ignoreCancelled());

        EventHandler emptyHandler =
                InfinityItemListener.class
                        .getDeclaredMethod("onBucketEmpty", PlayerBucketEmptyEvent.class)
                        .getAnnotation(EventHandler.class);
        assertNotNull(emptyHandler);
        assertEquals(EventPriority.HIGH, emptyHandler.priority());
        assertTrue(emptyHandler.ignoreCancelled());

        assertThrows(
                NoSuchMethodException.class,
                () ->
                        InfinityItemListener.class.getDeclaredMethod(
                                "onBucketFill", PlayerBucketFillEvent.class));

        EventHandler combustHandler =
                ArmorEnchantListener.class
                        .getDeclaredMethod("onCombust", EntityCombustEvent.class)
                        .getAnnotation(EventHandler.class);
        assertNotNull(combustHandler);
        assertEquals(EventPriority.HIGH, combustHandler.priority());
        assertTrue(combustHandler.ignoreCancelled());

        EventHandler consumeHandler =
                ConsumedEnchantListener.class
                        .getDeclaredMethod("onConsume", PlayerItemConsumeEvent.class)
                        .getAnnotation(EventHandler.class);
        assertNotNull(consumeHandler);
        assertEquals(EventPriority.MONITOR, consumeHandler.priority());
        assertTrue(consumeHandler.ignoreCancelled());
    }
}
