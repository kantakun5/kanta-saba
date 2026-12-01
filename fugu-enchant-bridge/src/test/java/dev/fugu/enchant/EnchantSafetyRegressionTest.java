package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

/** Regression tests for Cycle 1B (fugu-enchant-bridge Wave 1 bug fixes). */
final class EnchantSafetyRegressionTest {

    private static final class FakeStack extends ItemStack {
        private final String tag;
        private int amount;

        FakeStack(String tag, int amount) {
            this.tag = tag;
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return Material.DIAMOND;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean isSimilar(ItemStack stack) {
            return stack instanceof FakeStack other && this.tag.equals(other.tag);
        }
    }

    @Test
    void bug100SweepingRadiusAndAngleRespectSoftCapAndHardCeiling() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("sweeping-edge-radius-at-max", 8.0);
        yaml.set("sweeping-edge-angle-at-max", 180.0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        // Level 1_000_000 with softCap=2048 must clamp to 8.0 / 180.0 (not 8.0 * 1_000_000/2048!)
        assertEquals(8.0, cfg.sweepingRadius(1_000_000, 2048), 1e-9);
        assertEquals(180.0, cfg.sweepingAngleDegrees(1_000_000, 2048), 1e-9);

        // Even with huge config radius-at-max and softCap=0, never exceeds HARD_MAX_SWEEP_RADIUS.
        YamlConfiguration huge = new YamlConfiguration();
        huge.set("sweeping-edge-radius-at-max", 5000.0);
        huge.set("sweeping-edge-angle-at-max", 720.0);
        EnchantBridgeConfig cfgHuge = new EnchantBridgeConfig(huge);
        assertEquals(
                EnchantBridgeConfig.HARD_MAX_SWEEP_RADIUS,
                cfgHuge.sweepingRadius(1_000_000, 0),
                1e-9);
        assertEquals(360.0, cfgHuge.sweepingAngleDegrees(1_000_000, 0), 1e-9);
    }

    @Test
    void bug101And102FortuneAndLootingRollsHaveHardCeilingAndExpSaturates() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("fortune-max-rolls", 0);
        yaml.set("looting-max-rolls", 0);
        EnchantBridgeConfig cfg = new EnchantBridgeConfig(yaml);

        assertEquals(EnchantBridgeConfig.HARD_MAX_FORTUNE_ROLLS, cfg.fortuneRolls(500_000));
        assertEquals(EnchantBridgeConfig.HARD_MAX_LOOTING_ROLLS, cfg.lootingRolls(500_000));
        assertEquals(
                Integer.MAX_VALUE,
                LootingEnchantListener.saturatingAddExp(Integer.MAX_VALUE - 5, 100));
    }

    @Test
    void bug106SaturatedProductNeverOverflowsToNegative() {
        int huge = EnchantHands.saturatedProduct(100_000, 100_000, 0);
        assertEquals(Integer.MAX_VALUE, huge);
        int capped = EnchantHands.saturatedProduct(100_000, 100_000, 2048);
        assertEquals(2048 * 2048, capped);
        assertEquals(0, EnchantHands.saturatedProduct(0, 500, 0));
    }

    @Test
    void bug079CraftEnchantMathCombineSaturatesOnOverflow() {
        Map<String, Integer> combined = new java.util.HashMap<>();
        CraftEnchantMath.add(combined, "sharpness", Integer.MAX_VALUE - 10);
        CraftEnchantMath.add(combined, "sharpness", 500);
        assertEquals(Integer.MAX_VALUE, combined.get("sharpness"));
    }

    @Test
    void bug104UnbreakingMigratedPoolNeverSelfRepairsAtLowDurability() {
        int base = 1561;
        int target = UnbreakingDurability.targetMax(base, 2048);
        // Already migrated item worn down to remaining == base (damage == target - base).
        int damage = target - base;
        int afterNormal = UnbreakingDurability.damageAfterResize(target, damage, base, target, false);
        assertEquals(damage, afterNormal, "Migrated worn item must NOT self-repair");

        // One-time legacy migration still works when allowLegacyRepair=true.
        int afterLegacy = UnbreakingDurability.damageAfterResize(target, damage, base, target, true);
        assertEquals(0, afterLegacy, "One-time legacy migration refills full-health legacy pool");
    }

    @Test
    void bug105ContainerBlocksExcludedFromInfinityPlaceRefund() {
        assertTrue(InfinityItemListener.isContainerBlockMaterial(Material.SHULKER_BOX));
        assertTrue(InfinityItemListener.isContainerBlockMaterial(Material.BLUE_SHULKER_BOX));
        assertTrue(InfinityItemListener.isContainerBlockMaterial(Material.CHEST));
        assertTrue(InfinityItemListener.isContainerBlockMaterial(Material.BARREL));
        assertTrue(InfinityItemListener.isContainerBlockMaterial(Material.HOPPER));
        assertTrue(InfinityItemListener.isContainerBlockMaterial(Material.DECORATED_POT));
        assertTrue(InfinityItemListener.isContainerBlockMaterial(Material.LECTERN));
        assertFalse(InfinityItemListener.isContainerBlockMaterial(Material.STONE));
        assertFalse(InfinityItemListener.isContainerBlockMaterial(Material.DIAMOND_BLOCK));
    }

    @Test
    void bug107SilkTouchFinalizeRunsAtMonitorIgnoringNothing() throws Exception {
        Method m = ToolEnchantListener.class.getMethod("onBreakSilkFinalize", BlockBreakEvent.class);
        EventHandler ann = m.getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, ann.priority());
        assertFalse(ann.ignoreCancelled());
    }

    @Test
    void bug108BucketEmptyRunsAtHighToMutateResultStack() throws Exception {
        Method m =
                InfinityItemListener.class.getMethod("onBucketEmpty", PlayerBucketEmptyEvent.class);
        EventHandler ann = m.getAnnotation(EventHandler.class);
        assertEquals(EventPriority.HIGH, ann.priority());
        assertTrue(ann.ignoreCancelled());
    }

    @Test
    void bug027And028And029PlacedSnapshotExplosionEndermanAndFallingMaterials() throws Exception {
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.ANVIL));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.CHIPPED_ANVIL));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.DAMAGED_ANVIL));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.DRAGON_EGG));
        assertTrue(PlacedEnchantSnapshotListener.isFallingMaterial(Material.POINTED_DRIPSTONE));

        Method blockExplode =
                PlacedEnchantSnapshotListener.class.getMethod("onExplode", BlockExplodeEvent.class);
        assertEquals(EventPriority.HIGHEST, blockExplode.getAnnotation(EventHandler.class).priority());
        Method entityExplode =
                PlacedEnchantSnapshotListener.class.getMethod("onExplode", EntityExplodeEvent.class);
        assertEquals(EventPriority.HIGHEST, entityExplode.getAnnotation(EventHandler.class).priority());
        Method enderman =
                PlacedEnchantSnapshotListener.class.getMethod(
                        "onEndermanPickup", EntityChangeBlockEvent.class);
        assertEquals(EventPriority.HIGHEST, enderman.getAnnotation(EventHandler.class).priority());
    }

    @Test
    void bug030And031BindingDropReplaceMatchesExactAmountAndReplacesOnLift() {
        // BUG-031: player had a 64-stack and a 1-stack of the same bound item.
        FakeStack big = new FakeStack("bound_block", 64);
        FakeStack single = new FakeStack("bound_block", 1);
        List<ItemStack> drops = new ArrayList<>(List.of(big, single));

        assertTrue(BindingCurseListener.replaceOrRemoveDrop(drops, single, null));
        assertEquals(1, drops.size());
        assertSame(big, drops.get(0));
        assertEquals(64, drops.get(0).getAmount());

        // BUG-030: on final death (curse lifted), drop is replaced with uncursed stack.
        FakeStack lifted = new FakeStack("uncursed_block", 64);
        assertTrue(BindingCurseListener.replaceOrRemoveDrop(drops, big, lifted));
        assertEquals(1, drops.size());
        assertSame(lifted, drops.get(0));
    }

    @Test
    void bug080VehicleMaterialIncludesBoatsAndCartsAndDestroyIgnoresCancelled() throws Exception {
        assertTrue(PlacedVehicleSnapshotListener.isVehicleMaterial(Material.OAK_BOAT));
        assertTrue(PlacedVehicleSnapshotListener.isVehicleMaterial(Material.OAK_CHEST_BOAT));
        assertTrue(PlacedVehicleSnapshotListener.isVehicleMaterial(Material.BAMBOO_RAFT));
        assertTrue(PlacedVehicleSnapshotListener.isVehicleMaterial(Material.MINECART));
        assertTrue(PlacedVehicleSnapshotListener.isVehicleMaterial(Material.CHEST_MINECART));
        assertFalse(PlacedVehicleSnapshotListener.isVehicleMaterial(Material.TNT_MINECART));
        assertFalse(PlacedVehicleSnapshotListener.isVehicleMaterial(Material.DIAMOND_SWORD));

        Method onDestroy =
                PlacedVehicleSnapshotListener.class.getMethod("onDestroy", VehicleDestroyEvent.class);
        assertTrue(onDestroy.getAnnotation(EventHandler.class).ignoreCancelled());
    }
}
