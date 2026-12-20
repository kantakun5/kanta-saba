package dev.fugu.enchant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.qol.DeployedPluginInventory;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.logging.Logger;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.type.Leaves;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockCanBuildEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockExpEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.MenuType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.UnsafeValues;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-243c-2 pure-logic coverage: Veinminer chain guard, extended-durability virtual wear,
 * TreeRecovery stripped mapping / axis preservation, sapling mapping + soils, and the natural-tree
 * BFS / stump-cache decision (fake {@link Block} proxies, no live server).
 */
final class ExternalMiningVisualCompatTest {
    private static final UUID WORLD_ID = UUID.fromString("11111111-2222-3333-4444-555555555555");

    // ---------------------------------------------------------------
    // 1) Veinminer chain guard
    // ---------------------------------------------------------------

    @Test
    void veinminerChainEventNameMatchesExactly() {
        assertEquals(
                "de.miraculixx.veinminer.VeinMinerEvent$VeinminerEvent",
                ExternalMiningVisualCompatListener.VEINMINER_EVENT_CLASS);
        assertTrue(
                ExternalMiningVisualCompatListener.isVeinminerChainEventName(
                        "de.miraculixx.veinminer.VeinMinerEvent$VeinminerEvent"));

        assertFalse(ExternalMiningVisualCompatListener.isVeinminerChainEventName(null));
        assertFalse(ExternalMiningVisualCompatListener.isVeinminerChainEventName(""));
        assertFalse(
                ExternalMiningVisualCompatListener.isVeinminerChainEventName(
                        "org.bukkit.event.block.BlockBreakEvent"));
        assertFalse(
                ExternalMiningVisualCompatListener.isVeinminerChainEventName(
                        "de.miraculixx.veinminer.VeinMinerEvent$VeinminerDropEvent"));
        assertFalse(
                ExternalMiningVisualCompatListener.isVeinminerChainEventName(
                        "de.miraculixx.veinminer.VeinMinerEvent$VeinminerEvent$Sub"));
        assertFalse(
                ExternalMiningVisualCompatListener.isVeinminerChainEventName(
                        "de.miraculixx.veinminer.OtherEvent"));
        assertFalse(ExternalMiningVisualCompatListener.isVeinminerChainEvent(null));
    }

    @Test
    void veinminerDropHandlerSilentlyIgnoresNormalBreakAndExpEvents() throws Exception {
        assertTrue(
                ExternalMiningVisualCompatListener.isVeinminerDropEventName(
                        "de.miraculixx.veinminer.VeinMinerEvent$VeinminerDropEvent"));
        assertFalse(ExternalMiningVisualCompatListener.isVeinminerDropEventName(null));
        assertFalse(
                ExternalMiningVisualCompatListener.isVeinminerDropEventName(
                        "org.bukkit.event.block.BlockBreakEvent"));

        EventHandler dropHandler = handler("onVeinminerDrop", BlockExpEvent.class);
        assertEquals(EventPriority.HIGH, dropHandler.priority());
        assertFalse(dropHandler.ignoreCancelled());

        // Null config/plugin: the name guard must return before any of them is touched.
        var listener = new ExternalMiningVisualCompatListener(null, null);
        Player player = playerProxy();
        Block block = new FakeWorld().blockAt(0, 64, 0);
        BlockBreakEvent breakEvent = new BlockBreakEvent(block, player);
        BlockExpEvent expEvent = new BlockExpEvent(block, 0);

        assertFalse(ExternalMiningVisualCompatListener.isVeinminerDropEvent(breakEvent));
        assertFalse(ExternalMiningVisualCompatListener.isVeinminerDropEvent(expEvent));
        assertFalse(ExternalMiningVisualCompatListener.isVeinminerDropEvent(null));

        assertDoesNotThrow(() -> listener.onVeinminerDrop(breakEvent));
        assertDoesNotThrow(() -> listener.onVeinminerDrop(expEvent));
        assertDoesNotThrow(() -> listener.onVeinminerDrop(null));
        assertDoesNotThrow(() -> listener.applyVeinminerDropFortune(breakEvent));
        assertDoesNotThrow(() -> listener.applyVeinminerDropFortune(expEvent));
        assertDoesNotThrow(() -> listener.applyVeinminerDropFortune(null));
    }

    // ---------------------------------------------------------------
    // 2) Extended-durability virtual wear projection / restore
    // ---------------------------------------------------------------

    @Test
    void virtualWearAppliesOnceVanillaPoolIsNearlyExhausted() {
        int vanilla = 2031; // netherite sword
        int expandedMax = vanilla * 2049;
        var wear =
                ExternalMiningVisualCompatListener.computeVirtualWear(
                                vanilla, expandedMax, 2081, true, false)
                        .orElseThrow();
        assertEquals(vanilla, wear.virtualRemaining());
        assertEquals(0, wear.virtualDamage());
        assertEquals(2081, wear.offset());
        assertEquals(expandedMax - 2081, wear.trueRemaining());

        // Veinminer adds 50 wear on top of the virtual damage; restore lands back on true damage + 50.
        assertEquals(2131, ExternalMiningVisualCompatListener.restoredDamage(50, wear.offset(), expandedMax));
    }

    @Test
    void virtualWearInertWhileVanillaRemainingIsComfortable() {
        int vanilla = 2031;
        int expandedMax = vanilla * 2049;
        // 1031 vanilla remaining > 105 window: Veinminer sees a healthy pool already.
        assertTrue(
                ExternalMiningVisualCompatListener.computeVirtualWear(vanilla, expandedMax, 1000, true, false)
                        .isEmpty());
    }

    @Test
    void virtualWearPreservesTerminalProtectionAtTenRemaining() {
        int vanilla = 2031;
        int trueDamage = 4_000_000;
        int maxDamage = trueDamage + 10;
        var wear =
                ExternalMiningVisualCompatListener.computeVirtualWear(
                                vanilla, maxDamage, trueDamage, true, false)
                        .orElseThrow();
        // Really 10 left: Veinminer must see exactly 10 (its own stop-at-1 rule stays correct).
        assertEquals(10, wear.trueRemaining());
        assertEquals(10, wear.virtualRemaining());
        assertEquals(vanilla - 10, wear.virtualDamage());
        assertEquals(trueDamage - wear.virtualDamage(), wear.offset());

        // Veinminer chews 9 more (virtual 2021 -> 2030); restore returns to true damage + 9.
        assertEquals(
                trueDamage + 9,
                ExternalMiningVisualCompatListener.restoredDamage(
                        wear.virtualDamage() + 9, wear.offset(), maxDamage));
        // Restore is capped at the real max damage.
        assertEquals(
                maxDamage,
                ExternalMiningVisualCompatListener.restoredDamage(
                        wear.virtualDamage() + 500, wear.offset(), maxDamage));
    }

    @Test
    void virtualWearRejectsNonExtendedUnbreakableAndDeadTools() {
        int vanilla = 1561; // diamond pickaxe
        assertTrue(
                ExternalMiningVisualCompatListener.computeVirtualWear(vanilla, vanilla, 1600, true, false)
                        .isEmpty());
        assertTrue(
                ExternalMiningVisualCompatListener.computeVirtualWear(vanilla, vanilla * 2049, 1600, true, true)
                        .isEmpty());
        assertTrue(
                ExternalMiningVisualCompatListener.computeVirtualWear(vanilla, vanilla * 2049, 1600, false, false)
                        .isEmpty());
        assertTrue(
                ExternalMiningVisualCompatListener.computeVirtualWear(0, vanilla * 2049, 1600, true, false)
                        .isEmpty());
        // True remaining == 1: Veinminer must stop on its own; no lease.
        int trueDamage = vanilla * 2049 - 1;
        assertTrue(
                ExternalMiningVisualCompatListener.computeVirtualWear(
                                vanilla, vanilla * 2049, trueDamage, true, false)
                        .isEmpty());
    }

    @Test
    void goldPickaxeAliasWrapperFromContentsIsNotRestoredTwice() {
        // Golden pickaxe: vanillaMax=32, expanded max 65000, already at true damage 50.
        var wear =
                ExternalMiningVisualCompatListener.computeVirtualWear(32, 65000, 50, true, false)
                        .orElseThrow();
        assertEquals(32, wear.virtualRemaining());
        assertEquals(0, wear.virtualDamage());
        assertEquals(50, wear.offset());
        assertTrue(wear.offset() <= 256, "gold tools fall inside the old double-restore window");

        // Two distinct CraftItemStack wrappers over ONE underlying stack (Paper aliasing):
        // both read/write the same backing damage cell. Veinminer added 10 wear while leased.
        int[] sharedDamage = {wear.virtualDamage() + 10};
        AliasedStack mainHandWrapper = new AliasedStack(Material.GOLDEN_PICKAXE, 65000, sharedDamage);
        AliasedStack contentsWrapper = new AliasedStack(Material.GOLDEN_PICKAXE, 65000, sharedDamage);
        assertFalse(mainHandWrapper == contentsWrapper);

        // Production reconcile order: main hand first, then first matching contents slot, then stop.
        int restores = 0;
        for (AliasedStack candidate : List.of(mainHandWrapper, contentsWrapper)) {
            if (ExternalMiningVisualCompatListener.isWearLeaseCandidate(
                    candidate.type,
                    Material.GOLDEN_PICKAXE,
                    candidate.maxDamage,
                    wear.maxDamage(),
                    candidate.currentDamage(),
                    wear.virtualDamage())) {
                candidate.restoreOnce(wear.offset());
                restores++;
                break;
            }
        }

        // Exactly one restore: true damage 50 + veinminer wear 10 = 60 (a second +50 would be 110).
        assertEquals(1, restores);
        assertEquals(60, sharedDamage[0]);
        assertEquals(110, ExternalMiningVisualCompatListener.restoredDamage(60, wear.offset(), 65000));

        // Candidate gate still rejects wrong type / wrong expanded max / pre-virtual damage.
        assertFalse(
                ExternalMiningVisualCompatListener.isWearLeaseCandidate(
                        Material.DIAMOND_PICKAXE, Material.GOLDEN_PICKAXE, 65000, 65000,
                        wear.virtualDamage(), wear.virtualDamage()));
        assertFalse(
                ExternalMiningVisualCompatListener.isWearLeaseCandidate(
                        Material.GOLDEN_PICKAXE, Material.GOLDEN_PICKAXE, 64, 65000,
                        wear.virtualDamage(), wear.virtualDamage()));
        assertFalse(
                ExternalMiningVisualCompatListener.isWearLeaseCandidate(
                        Material.GOLDEN_PICKAXE, Material.GOLDEN_PICKAXE, 65000, 65000,
                        wear.virtualDamage() - 1, wear.virtualDamage()));
    }

    /** Distinct wrapper instances sharing one backing damage cell (CraftItemStack alias model). */
    private static final class AliasedStack {
        private final Material type;
        private final int maxDamage;
        private final int[] sharedDamage;

        private AliasedStack(Material type, int maxDamage, int[] sharedDamage) {
            this.type = type;
            this.maxDamage = maxDamage;
            this.sharedDamage = sharedDamage;
        }

        private int currentDamage() {
            return sharedDamage[0];
        }

        private void restoreOnce(int offset) {
            sharedDamage[0] =
                    ExternalMiningVisualCompatListener.restoredDamage(
                            sharedDamage[0], offset, maxDamage);
        }
    }

    // ---------------------------------------------------------------
    // 3) TreeRecovery stripped mapping + axis preservation
    // ---------------------------------------------------------------

    @Test
    void strippedMappingCoversLogsAndNetherStemsOnly() {
        assertEquals(Material.OAK_LOG, ExternalMiningVisualCompatListener.unstrippedMaterial(Material.STRIPPED_OAK_LOG));
        assertEquals(
                Material.DARK_OAK_LOG,
                ExternalMiningVisualCompatListener.unstrippedMaterial(Material.STRIPPED_DARK_OAK_LOG));
        assertEquals(
                Material.CRIMSON_STEM,
                ExternalMiningVisualCompatListener.unstrippedMaterial(Material.STRIPPED_CRIMSON_STEM));
        assertEquals(
                Material.WARPED_STEM,
                ExternalMiningVisualCompatListener.unstrippedMaterial(Material.STRIPPED_WARPED_STEM));
        assertEquals(
                Material.PALE_OAK_LOG,
                ExternalMiningVisualCompatListener.unstrippedMaterial(Material.STRIPPED_PALE_OAK_LOG));

        assertEquals(null, ExternalMiningVisualCompatListener.unstrippedMaterial(Material.OAK_LOG));
        assertEquals(null, ExternalMiningVisualCompatListener.unstrippedMaterial(Material.OAK_PLANKS));
        assertEquals(null, ExternalMiningVisualCompatListener.unstrippedMaterial(Material.STONE));
        assertEquals(null, ExternalMiningVisualCompatListener.unstrippedMaterial(Material.AIR));
        assertEquals(null, ExternalMiningVisualCompatListener.unstrippedMaterial(null));
    }

    @Test
    void preservedAxisCopiesOrientableAxisOnly() {
        AtomicReference<Axis> targetAxis = new AtomicReference<>(Axis.Z);
        Orientable source = orientableProxy(Axis.X);
        Orientable target = orientableProxy(targetAxis);

        BlockData result = ExternalMiningVisualCompatListener.withPreservedAxis(source, target);
        assertSame(target, result);
        assertEquals(Axis.X, targetAxis.get());

        Leaves leaves = leavesProxy(false);
        assertSame(
                leaves,
                ExternalMiningVisualCompatListener.withPreservedAxis(source, leaves));
        assertSame(
                target,
                ExternalMiningVisualCompatListener.withPreservedAxis(leaves, target));
        assertEquals(Axis.X, targetAxis.get());
    }

    @Test
    void axeMaterialGateAcceptsAxesOnly() {
        assertTrue(ExternalMiningVisualCompatListener.isAxeMaterial(Material.DIAMOND_AXE));
        assertTrue(ExternalMiningVisualCompatListener.isAxeMaterial(Material.IRON_AXE));
        assertTrue(ExternalMiningVisualCompatListener.isAxeMaterial(Material.NETHERITE_AXE));
        assertFalse(ExternalMiningVisualCompatListener.isAxeMaterial(Material.DIAMOND_SWORD));
        assertFalse(ExternalMiningVisualCompatListener.isAxeMaterial(Material.DIAMOND_PICKAXE));
        assertFalse(ExternalMiningVisualCompatListener.isAxeMaterial(Material.STICK));
        assertFalse(ExternalMiningVisualCompatListener.isAxeMaterial(null));
    }

    // ---------------------------------------------------------------
    // 4a) Sapling mapping + soil rules
    // ---------------------------------------------------------------

    @Test
    void saplingMappingCoversAllNaturalSpeciesAndExcludesStripped() {
        assertEquals(Material.OAK_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.OAK_LOG));
        assertEquals(Material.OAK_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.OAK_WOOD));
        assertEquals(Material.SPRUCE_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.SPRUCE_LOG));
        assertEquals(Material.BIRCH_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.BIRCH_WOOD));
        assertEquals(Material.JUNGLE_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.JUNGLE_LOG));
        assertEquals(Material.ACACIA_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.ACACIA_WOOD));
        assertEquals(Material.DARK_OAK_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.DARK_OAK_LOG));
        assertEquals(
                Material.MANGROVE_PROPAGULE,
                ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.MANGROVE_LOG));
        assertEquals(
                Material.MANGROVE_PROPAGULE,
                ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.MANGROVE_WOOD));
        assertEquals(Material.CHERRY_SAPLING, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.CHERRY_LOG));
        assertEquals(
                Material.PALE_OAK_SAPLING,
                ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.PALE_OAK_WOOD));
        assertEquals(
                Material.CRIMSON_FUNGUS,
                ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.CRIMSON_STEM));
        assertEquals(
                Material.CRIMSON_FUNGUS,
                ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.CRIMSON_HYPHAE));
        assertEquals(
                Material.WARPED_FUNGUS,
                ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.WARPED_STEM));
        assertEquals(
                Material.WARPED_FUNGUS,
                ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.WARPED_HYPHAE));

        // Stripped = processed building material: never replanted.
        assertEquals(null, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.STRIPPED_OAK_LOG));
        assertEquals(null, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.STRIPPED_CRIMSON_STEM));
        assertEquals(null, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.OAK_PLANKS));
        assertEquals(null, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.STONE));
        assertEquals(null, ExternalMiningVisualCompatListener.saplingForNaturalLog(Material.BAMBOO_BLOCK));
        assertEquals(null, ExternalMiningVisualCompatListener.saplingForNaturalLog(null));
    }

    @Test
    void replantSoilRulesSeparateOverworldAndNether() {
        Material oak = Material.OAK_SAPLING;
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.DIRT));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.GRASS_BLOCK));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.PODZOL));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.COARSE_DIRT));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.ROOTED_DIRT));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.MOSS_BLOCK));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.MUD));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.MUDDY_MANGROVE_ROOTS));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.FARMLAND));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.MYCELIUM));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.PALE_MOSS_BLOCK));
        assertFalse(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.STONE));
        assertFalse(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, Material.NETHERRACK));

        Material crimson = Material.CRIMSON_FUNGUS;
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(crimson, Material.DIRT));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(crimson, Material.NETHERRACK));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(crimson, Material.CRIMSON_NYLIUM));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(crimson, Material.WARPED_NYLIUM));
        assertTrue(ExternalMiningVisualCompatListener.isValidReplantSoil(crimson, Material.SOUL_SOIL));
        assertFalse(ExternalMiningVisualCompatListener.isValidReplantSoil(crimson, Material.STONE));

        assertFalse(ExternalMiningVisualCompatListener.isValidReplantSoil(null, Material.DIRT));
        assertFalse(ExternalMiningVisualCompatListener.isValidReplantSoil(oak, null));
    }

    // ---------------------------------------------------------------
    // 4b) Natural-tree BFS / building-log rejection / stump cache
    // ---------------------------------------------------------------

    @Test
    void naturalLeafGateRequiresNonPersistentLeavesOrNetherWart() {
        assertTrue(
                ExternalMiningVisualCompatListener.isNaturalLeaf(
                        Material.OAK_LEAVES, leavesProxy(false), false));
        assertFalse(
                ExternalMiningVisualCompatListener.isNaturalLeaf(
                        Material.OAK_LEAVES, leavesProxy(true), false));
        assertTrue(
                ExternalMiningVisualCompatListener.isNaturalLeaf(
                        Material.NETHER_WART_BLOCK, null, true));
        assertTrue(
                ExternalMiningVisualCompatListener.isNaturalLeaf(
                        Material.WARPED_WART_BLOCK, null, true));
        assertFalse(
                ExternalMiningVisualCompatListener.isNaturalLeaf(
                        Material.NETHER_WART_BLOCK, null, false));
        assertFalse(ExternalMiningVisualCompatListener.isNaturalLeaf(Material.STONE, null, false));
        assertFalse(ExternalMiningVisualCompatListener.isNaturalLeaf(null, null, true));
    }

    @Test
    void naturalTreeBfsFindsBaseConnectedToNaturalLeaves() {
        FakeWorld world = new FakeWorld();
        world.add(0, 63, 0, Material.DIRT, null);
        world.add(0, 64, 0, Material.OAK_LOG, null);
        world.add(0, 65, 0, Material.OAK_LOG, null);
        world.add(0, 66, 0, Material.OAK_LOG, null);
        world.add(1, 66, 0, Material.OAK_LEAVES, leavesProxy(false));

        var component =
                ExternalMiningVisualCompatListener.collectNaturalTreeComponent(
                        world.blockAt(0, 64, 0), Material.OAK_SAPLING, block -> false);

        assertEquals(3, component.logs().size());
        assertTrue(component.hasNaturalLeaf());
        var base = pos(0, 64, 0);
        assertEquals(List.of(base), ExternalMiningVisualCompatListener.selectNaturalRoots(component.logs(), true));
        assertTrue(
                ExternalMiningVisualCompatListener.isNaturalBase(
                        base, component.logs(), true, Map.of(), 1_000L));
        assertFalse(
                ExternalMiningVisualCompatListener.isNaturalBase(
                        pos(0, 66, 0), component.logs(), true, Map.of(), 1_000L));
    }

    @Test
    void leaflessBuildingWallAndPersistentDecorationAreRejected() {
        // Leafless log wall on dirt: no natural leaf connection anywhere.
        FakeWorld wall = new FakeWorld();
        wall.add(0, 63, 0, Material.DIRT, null);
        wall.add(0, 64, 0, Material.OAK_LOG, null);
        wall.add(0, 65, 0, Material.OAK_LOG, null);
        wall.add(0, 66, 0, Material.OAK_LOG, null);
        var wallComponent =
                ExternalMiningVisualCompatListener.collectNaturalTreeComponent(
                        wall.blockAt(0, 64, 0), Material.OAK_SAPLING, block -> false);
        assertFalse(wallComponent.hasNaturalLeaf());
        assertEquals(
                List.of(),
                ExternalMiningVisualCompatListener.selectNaturalRoots(wallComponent.logs(), false));

        // Only persistent (player-placed/decorative) leaves touch the logs.
        FakeWorld decorated = new FakeWorld();
        decorated.add(0, 63, 0, Material.DIRT, null);
        decorated.add(0, 64, 0, Material.OAK_LOG, null);
        decorated.add(0, 65, 0, Material.OAK_LOG, null);
        decorated.add(1, 65, 0, Material.OAK_LEAVES, leavesProxy(true));
        var decoratedComponent =
                ExternalMiningVisualCompatListener.collectNaturalTreeComponent(
                        decorated.blockAt(0, 64, 0), Material.OAK_SAPLING, block -> false);
        assertFalse(decoratedComponent.hasNaturalLeaf());
        assertEquals(
                List.of(),
                ExternalMiningVisualCompatListener.selectNaturalRoots(decoratedComponent.logs(), false));
        assertFalse(
                ExternalMiningVisualCompatListener.isNaturalBase(
                        pos(0, 64, 0), decoratedComponent.logs(), decoratedComponent.hasNaturalLeaf(),
                        Map.of(), 1_000L));
    }

    @Test
    void playerPlacedLogsAreExcludedFromBfsAndRoots() {
        FakeWorld world = new FakeWorld();
        world.add(0, 63, 0, Material.DIRT, null);
        world.add(0, 64, 0, Material.OAK_LOG, null);
        world.add(0, 65, 0, Material.OAK_LOG, null);
        world.add(1, 65, 0, Material.OAK_LEAVES, leavesProxy(false));

        Set<ExternalMiningVisualCompatListener.BlockPosKey> placed = new HashSet<>();
        placed.add(pos(0, 64, 0));
        var placedBase =
                ExternalMiningVisualCompatListener.collectNaturalTreeComponent(
                        world.blockAt(0, 64, 0),
                        Material.OAK_SAPLING,
                        block -> placed.contains(ExternalMiningVisualCompatListener.BlockPosKey.of(block)));
        assertTrue(placedBase.logs().isEmpty());

        // Pure root selection also drops player-placed nodes even with leaves present.
        var placedNode =
                new ExternalMiningVisualCompatListener.NaturalTreeNode(
                        pos(0, 64, 0), Material.OAK_LOG, null, true, true);
        var naturalNode =
                new ExternalMiningVisualCompatListener.NaturalTreeNode(
                        pos(0, 65, 0), Material.OAK_LOG, null, false, true);
        assertEquals(
                List.of(pos(0, 65, 0)),
                ExternalMiningVisualCompatListener.selectNaturalRoots(List.of(placedNode, naturalNode), true));
    }

    @Test
    void cachedStumpStillQualifiesAfterUpperLogsAreCutFirst() {
        var base = pos(0, 64, 0);
        Map<ExternalMiningVisualCompatListener.BlockPosKey, Long> cache = new LinkedHashMap<>();
        ExternalMiningVisualCompatListener.putNaturalBaseCache(cache, base, 1_000L, 2048);

        // Eye-level-first cutting: only the stump remains, leaves are no longer reachable.
        var stump =
                new ExternalMiningVisualCompatListener.NaturalTreeNode(
                        base, Material.OAK_LOG, null, false, true);
        assertEquals(List.of(), ExternalMiningVisualCompatListener.selectNaturalRoots(List.of(stump), false));
        assertTrue(
                ExternalMiningVisualCompatListener.isNaturalBaseCached(cache, base, 2_000L));
        assertTrue(
                ExternalMiningVisualCompatListener.isNaturalBase(
                        base, List.of(stump), false, cache, 2_000L));
        // Expired (TTL boundary) cache no longer qualifies.
        assertFalse(
                ExternalMiningVisualCompatListener.isNaturalBaseCached(
                        cache, base, 1_000L + ExternalMiningVisualCompatListener.NATURAL_BASE_CACHE_TTL_MILLIS));
        assertFalse(
                ExternalMiningVisualCompatListener.isNaturalBase(
                        base, List.of(stump), false, cache,
                        1_000L + ExternalMiningVisualCompatListener.NATURAL_BASE_CACHE_TTL_MILLIS));

        // A cached position whose stump no longer sits on valid soil is rejected.
        var stumpOffSoil =
                new ExternalMiningVisualCompatListener.NaturalTreeNode(
                        base, Material.OAK_LOG, null, false, false);
        assertFalse(
                ExternalMiningVisualCompatListener.isNaturalBase(
                        base, List.of(stumpOffSoil), false, cache, 2_000L));
    }

    @Test
    void naturalBaseCacheEvictsEldestBeyondCap() {
        Map<ExternalMiningVisualCompatListener.BlockPosKey, Long> cache = new LinkedHashMap<>();
        ExternalMiningVisualCompatListener.putNaturalBaseCache(cache, pos(0, 64, 0), 0L, 2);
        ExternalMiningVisualCompatListener.putNaturalBaseCache(cache, pos(1, 64, 0), 0L, 2);
        ExternalMiningVisualCompatListener.putNaturalBaseCache(cache, pos(2, 64, 0), 0L, 2);
        assertEquals(2, cache.size());
        assertFalse(cache.containsKey(pos(0, 64, 0)));
        assertTrue(cache.containsKey(pos(2, 64, 0)));
    }

    @Test
    void netherStemBfsAcceptsWartBlockConnection() {
        FakeWorld world = new FakeWorld();
        world.add(0, 63, 0, Material.NETHERRACK, null);
        world.add(0, 64, 0, Material.CRIMSON_STEM, null);
        world.add(0, 65, 0, Material.CRIMSON_STEM, null);
        world.add(1, 65, 0, Material.NETHER_WART_BLOCK, null);

        var component =
                ExternalMiningVisualCompatListener.collectNaturalTreeComponent(
                        world.blockAt(0, 64, 0), Material.CRIMSON_FUNGUS, block -> false);
        assertTrue(component.hasNaturalLeaf());
        assertEquals(List.of(pos(0, 64, 0)), ExternalMiningVisualCompatListener.selectNaturalRoots(component.logs(), true));
    }

    // ---------------------------------------------------------------
    // 5) Behavior: executeReplant / onTreeRecoveryRestore fail-closed gates
    //    (real listener instances, hand-written fakes 窶・no Mockito on the classpath)
    // ---------------------------------------------------------------

    @Test
    void executeReplantRefusesOwnedUnknownProtectedOfflineAndCancelledPlace(@TempDir Path dir)
            throws Exception {
        FakeEnv env = new FakeEnv(dir);
        try {
            env.installBukkit();

            env.probe.result = WorldGuardProbe.CellResult.owned("spawn");
            assertEquals(
                    EnchantActionGuardHelper.BlockVerdict.OWNED,
                    env.guardHelper.aggregateProtectedBlock(WORLD_ID, 0, 64, 0));
            env.listener.executeReplant(env.replantKey(), env.playerId);
            assertEquals(0, env.target().setBlockDataCalls, "OWNED must refuse the replant");

            env.probe.result = WorldGuardProbe.CellResult.unknown("boom");
            assertEquals(
                    EnchantActionGuardHelper.BlockVerdict.UNKNOWN,
                    env.guardHelper.aggregateProtectedBlock(WORLD_ID, 0, 64, 0));
            env.listener.executeReplant(env.replantKey(), env.playerId);
            assertEquals(0, env.target().setBlockDataCalls, "UNKNOWN must refuse the replant");

            env.probe.result = WorldGuardProbe.CellResult.unowned();
            assertEquals(
                    EnchantActionGuardHelper.BlockVerdict.UNOWNED,
                    env.guardHelper.aggregateProtectedBlock(WORLD_ID, 0, 64, 0),
                    "probe unowned must aggregate to UNOWNED");
            env.listener.setSnapshotGuardForTest(env.protectedSnapshots(0, 64, 0));
            env.listener.executeReplant(env.replantKey(), env.playerId);
            assertEquals(0, env.target().setBlockDataCalls, "protected snapshot must refuse");
            env.listener.setSnapshotGuardForTest(env.protectedSnapshots());
            assertFalse(
                    env.protectedSnapshots().isProtected(WORLD_ID, 0, 64, 0),
                    "empty snapshots must not protect the target cell");

            env.playerState.online = false;
            env.listener.executeReplant(env.replantKey(), env.playerId);
            assertEquals(0, env.target().setBlockDataCalls, "offline player must refuse");
            env.playerState.online = true;

            // Step probes: every pre-event gate must pass for the cancelled-place case below.
            assertTrue(env.world.proxy.isChunkLoaded(0, 0));
            assertSame(env.world.proxy, env.server.getWorld(WORLD_ID));
            var probePlayer = env.server.getPlayer(env.playerId);
            assertTrue(probePlayer != null && probePlayer.isOnline());
            assertTrue(probePlayer.getGameMode() != GameMode.SPECTATOR);
            assertTrue(env.world.proxy.equals(probePlayer.getWorld()));
            assertEquals(Material.AIR, env.target().type);
            assertEquals(
                    Material.DIRT,
                    env.world.blockAt(pos(0, 64, 0)).getRelative(BlockFace.DOWN).getType());
            assertTrue(
                    ExternalMiningVisualCompatListener.isValidReplantSoil(
                            Material.OAK_SAPLING, Material.DIRT));
            assertEquals(
                    Material.OAK_SAPLING,
                    fakeBlockData(Material.OAK_SAPLING).getMaterial(),
                    "the block-data factory must yield data for the sapling material");

            env.cancelPlaceEvents = true;
            env.listener.executeReplant(env.replantKey(), env.playerId);
            assertEquals(0, env.target().setBlockDataCalls, "cancelled place must refuse");
            assertTrue(
                    env.calledEvents.stream().anyMatch(e -> e instanceof BlockPlaceEvent),
                    "a synthetic BlockPlaceEvent must have been fired; called="
                            + env.calledEvents.stream()
                                    .map(e -> e.getClass().getSimpleName())
                                    .toList()
                            + " warnings="
                            + env.pluginWarnings);
            env.cancelPlaceEvents = false;

            env.listener.executeReplant(env.replantKey(), env.playerId);
            assertEquals(
                    1, env.target().setBlockDataCalls, "UNOWNED + all gates pass must plant");
            assertEquals(Material.OAK_SAPLING, env.target().type);
        } finally {
            env.restoreBukkit();
        }
    }

    @Test
    void treeRecoveryRestoreRefusesOwnedUnknownProtectedAndCancelledPlace(@TempDir Path dir)
            throws Exception {
        FakeEnv env = new FakeEnv(dir);
        try {
            env.installBukkit();

            env.probe.result = WorldGuardProbe.CellResult.owned("spawn");
            PlayerInteractEvent ownedEvent = env.treeRecoveryEvent();
            env.listener.onTreeRecoverySuppress(ownedEvent);
            env.listener.onTreeRecoveryRestore(ownedEvent);
            assertTrue(ownedEvent.isCancelled());
            assertEquals(0, env.stripped().setBlockDataCalls, "OWNED must refuse bark restore");
            assertEquals(0, env.axe.damageCalls);

            env.probe.result = WorldGuardProbe.CellResult.unknown("boom");
            PlayerInteractEvent unknownEvent = env.treeRecoveryEvent();
            env.listener.onTreeRecoverySuppress(unknownEvent);
            env.listener.onTreeRecoveryRestore(unknownEvent);
            assertTrue(unknownEvent.isCancelled());
            assertEquals(0, env.stripped().setBlockDataCalls, "UNKNOWN must refuse bark restore");
            assertEquals(0, env.axe.damageCalls);

            env.probe.result = WorldGuardProbe.CellResult.unowned();
            env.listener.setSnapshotGuardForTest(env.protectedSnapshots(2, 64, 0));
            PlayerInteractEvent protectedEvent = env.treeRecoveryEvent();
            env.listener.onTreeRecoverySuppress(protectedEvent);
            env.listener.onTreeRecoveryRestore(protectedEvent);
            assertTrue(protectedEvent.isCancelled());
            assertEquals(
                    0, env.stripped().setBlockDataCalls, "protected snapshot must refuse restore");
            env.listener.setSnapshotGuardForTest(env.protectedSnapshots());

            assertEquals(
                    EnchantActionGuardHelper.BlockVerdict.UNOWNED,
                    env.guardHelper.aggregateProtectedBlock(WORLD_ID, 2, 64, 0),
                    "probe unowned must aggregate to UNOWNED at the stripped cell");
            assertFalse(
                    env.protectedSnapshots().isProtected(WORLD_ID, 2, 64, 0),
                    "empty snapshots must not protect the stripped cell");
            env.cancelPlaceEvents = true;
            PlayerInteractEvent cancelledEvent = env.treeRecoveryEvent();
            env.listener.onTreeRecoverySuppress(cancelledEvent);
            assertEquals(
                    org.bukkit.event.Event.Result.DENY,
                    cancelledEvent.useItemInHand(),
                    "suppress must register the interact event before restore runs");
            env.listener.onTreeRecoveryRestore(cancelledEvent);
            assertTrue(
                    cancelledEvent.isCancelled(),
                    "restore must reach a cancelling gate; called="
                            + env.calledEvents.stream()
                                    .map(e -> e.getClass().getSimpleName())
                                    .toList());
            assertEquals(
                    0,
                    env.stripped().setBlockDataCalls,
                    "cancelled synthetic place must refuse; called="
                            + env.calledEvents.stream()
                                    .map(e -> e.getClass().getSimpleName())
                                    .toList()
                            + " useItemInHand="
                            + cancelledEvent.useItemInHand());
            assertEquals(0, env.axe.damageCalls);
            BlockPlaceEvent synthetic = env.lastPlaceEvent();
            assertEquals(
                    Material.OAK_LOG,
                    synthetic.getItemInHand().getType(),
                    "synthetic place must carry the restored block item, not the axe in hand");
            env.cancelPlaceEvents = false;

            PlayerInteractEvent passEvent = env.treeRecoveryEvent();
            env.listener.onTreeRecoverySuppress(passEvent);
            env.listener.onTreeRecoveryRestore(passEvent);
            assertEquals(1, env.stripped().setBlockDataCalls, "UNOWNED + pass must restore bark");
            assertEquals(Material.OAK_LOG, env.stripped().type);
            assertEquals(1, env.axe.damageCalls, "exactly one damage(1, player) on the axe");
            assertEquals(
                    Material.DIAMOND_AXE, env.axe.getType(), "extended axe must not be consumed");
            assertEquals(Material.DIAMOND_AXE, env.playerState.mainHand.get().getType());
        } finally {
            env.restoreBukkit();
        }
    }

    // ---------------------------------------------------------------
    // 6) Behavior: Veinminer chain exclusion / drop fail-closed / wear leases
    // ---------------------------------------------------------------

    @Test
    void toolEnchantHandlersIgnoreVeinminerChainEvents(@TempDir Path dir) throws Exception {
        ClassLoader loader = compileVeinminerFakes(dir);
        FakeEnv env = new FakeEnv(dir);
        ToolEnchantListener tools =
                new ToolEnchantListener(env.config, null, NamespacedKey.minecraft("bridge_efficiency"));
        Class<?> chainClass =
                Class.forName("de.miraculixx.veinminer.VeinMinerEvent$VeinminerEvent", true, loader);
        Block block = env.world.blockAt(pos(0, 64, 0));
        Object chainEvent = chainClass.getConstructor(Block.class, Player.class)
                .newInstance(block, env.playerState.proxy);
        assertTrue(
                ExternalMiningVisualCompatListener.isVeinminerChainEvent((BlockBreakEvent) chainEvent));

        assertDoesNotThrow(() -> tools.onBreakSilk((BlockBreakEvent) chainEvent));
        assertDoesNotThrow(() -> tools.onEfficiencyAoe((BlockBreakEvent) chainEvent));
        assertDoesNotThrow(() -> tools.onSilkChestProc((BlockBreakEvent) chainEvent));
        assertEquals(
                0,
                env.playerState.getInventoryCalls,
                "chain events must exit before any inventory access");
    }

    @Test
    void veinminerDropStaysUntouchedWhenPlacedBlocksMissing(@TempDir Path dir) throws Exception {
        ClassLoader loader = compileVeinminerFakes(dir);
        FakeEnv env = new FakeEnv(dir);
        // placedBlocks was never wired on this listener: fortune must stay Fail-Closed.
        Class<?> dropClass =
                Class.forName(
                        "de.miraculixx.veinminer.VeinMinerEvent$VeinminerDropEvent", true, loader);
        Block block = env.world.blockAt(pos(0, 64, 0));
        List<ItemStack> items =
                new ArrayList<>(List.of(new FakeStack(Material.OAK_LOG, null)));
        Object dropEvent =
                dropClass.getConstructor(
                                Block.class, int.class, Player.class, BlockState.class, Block.class,
                                List.class)
                        .newInstance(block, 0, env.playerState.proxy, block.getState(), block, items);
        assertTrue(ExternalMiningVisualCompatListener.isVeinminerDropEvent((Event) dropEvent));

        env.listener.onVeinminerDrop((BlockExpEvent) dropEvent);
        assertEquals(1, items.size(), "placedBlocks == null must leave the drops untouched");
    }

    @Test
    void wearLeaseRestoresOnInventoryDragAndPlayerDeath(@TempDir Path dir) {
        FakeEnv env = new FakeEnv(dir);
        // Seed a live virtual-wear lease (damage projected to 0, offset 2000) as
        // tryApplyVirtualWear would after a real BlockDamageEvent; seeding directly avoids
        // the live-registry Material#getMaxDurability path that computeVirtualWear needs.
        env.seedWearLease(2000, 0);
        env.axeMetaState.damage = 0;

        env.listener.onWearLeaseInventoryDrag(env.dragEvent());
        assertEquals(2000, env.axeMetaState.damage, "InventoryDragEvent must restore true damage");

        env.seedWearLease(2000, 0);
        env.axeMetaState.damage = 0;
        env.listener.onWearLeasePlayerDeath(env.deathEvent());
        assertEquals(2000, env.axeMetaState.damage, "PlayerDeathEvent must restore true damage");
    }

    @Test
    void tryApplyVirtualWearReconcilesStaleLeaseBeforeNewLease(@TempDir Path dir) {
        FakeEnv env = new FakeEnv(dir);
        env.seedWearLease(2000, 0);
        env.axeMetaState.damage = 10; // Veinminer wear accumulated on the virtual projection

        // Re-acquisition without an intervening reconcile: the stale lease (+2000 offset) must
        // be restored first (10 + 2000 = 2010) before any new projection runs. Offline, the
        // projection itself fails on the absent Material registry — the restore must already
        // have happened by then, and on a live registry the re-projection + this reconcile
        // converge on the same 2010.
        try {
            env.listener.tryApplyVirtualWear(env.playerId, env.axe);
        } catch (Throwable offlineRegistry) {
            // Material#getMaxDurability has no registry implementation offline; ignore.
        }
        env.listener.reconcileWearLease(env.playerId);
        assertEquals(
                2010, env.axeMetaState.damage, "the stale offset must never stack twice");
    }

    // ---------------------------------------------------------------
    // 7) Behavior: P2-4 cache eviction + unloaded-chunk BFS skip
    // ---------------------------------------------------------------

    @Test
    void naturalBaseCacheEvictsOldestTimestampNotArbitraryEntry() {
        Map<ExternalMiningVisualCompatListener.BlockPosKey, Long> cache = new HashMap<>();
        cache.put(pos(0, 64, 0), 300L);
        cache.put(pos(1, 64, 0), 100L);
        cache.put(pos(2, 64, 0), 200L);
        ExternalMiningVisualCompatListener.putNaturalBaseCache(cache, pos(3, 64, 0), 0L, 3);
        assertEquals(3, cache.size());
        assertFalse(cache.containsKey(pos(1, 64, 0)), "oldest timestamp (100) must be evicted");
        assertTrue(cache.containsKey(pos(0, 64, 0)));
        assertTrue(cache.containsKey(pos(2, 64, 0)));
        assertTrue(cache.containsKey(pos(3, 64, 0)));
    }

    @Test
    void naturalTreeBfsSkipsUnloadedChunks() {
        MutableFakeWorld world = new MutableFakeWorld();
        world.add(15, 63, 0, Material.DIRT, null);
        world.add(15, 64, 0, Material.OAK_LOG, null);
        world.add(15, 65, 0, Material.OAK_LEAVES, leavesProxy(false));
        world.add(16, 64, 0, Material.OAK_LOG, null);

        world.chunkPredicate = (cx, cz) -> cx == 0;
        var unloaded =
                ExternalMiningVisualCompatListener.collectNaturalTreeComponent(
                        world.blockAt(pos(15, 64, 0)), Material.OAK_SAPLING, block -> false);
        assertEquals(1, unloaded.logs().size(), "the chunk-1 log must be skipped, not force-loaded");
        assertTrue(unloaded.hasNaturalLeaf());

        world.chunkPredicate = (cx, cz) -> true;
        var loaded =
                ExternalMiningVisualCompatListener.collectNaturalTreeComponent(
                        world.blockAt(pos(15, 64, 0)), Material.OAK_SAPLING, block -> false);
        assertEquals(2, loaded.logs().size());
    }

    // ---------------------------------------------------------------
    // Handler priorities (protection ordering contract)
    // ---------------------------------------------------------------

    private static EventHandler handler(String method, Class<?> paramType) throws Exception {
        return ExternalMiningVisualCompatListener.class
                .getDeclaredMethod(method, paramType)
                .getAnnotation(EventHandler.class);
    }

    @Test
    void wearLeaseHandlerPrioritiesMatchSpec() throws Exception {
        EventHandler apply = handler("onBlockDamageApplyVirtualWear", BlockDamageEvent.class);
        assertEquals(EventPriority.LOW, apply.priority());
        assertTrue(apply.ignoreCancelled());

        EventHandler reconcileSameEvent = handler("onBlockDamageReconcileVirtualWear", BlockDamageEvent.class);
        assertEquals(EventPriority.HIGHEST, reconcileSameEvent.priority());
        assertFalse(reconcileSameEvent.ignoreCancelled());

        EventHandler breakLease = handler("onBlockBreakWearLease", BlockBreakEvent.class);
        assertEquals(EventPriority.HIGHEST, breakLease.priority());
        assertTrue(breakLease.ignoreCancelled());

        assertEquals(EventPriority.LOWEST, handler("onWearLeaseQuit", PlayerQuitEvent.class).priority());
        assertEquals(EventPriority.LOWEST, handler("onWearLeaseInteract", PlayerInteractEvent.class).priority());
        assertFalse(handler("onWearLeaseQuit", PlayerQuitEvent.class).ignoreCancelled());
        assertEquals(
                EventPriority.LOWEST,
                handler("onWearLeaseInventoryDrag", InventoryDragEvent.class).priority());
        assertFalse(handler("onWearLeaseInventoryDrag", InventoryDragEvent.class).ignoreCancelled());
        assertEquals(
                EventPriority.LOWEST, handler("onWearLeasePlayerDeath", PlayerDeathEvent.class).priority());
        assertFalse(handler("onWearLeasePlayerDeath", PlayerDeathEvent.class).ignoreCancelled());
    }

    @Test
    void treeRecoveryAndReplantHandlerPrioritiesMatchSpec() throws Exception {
        EventHandler suppress = handler("onTreeRecoverySuppress", PlayerInteractEvent.class);
        assertEquals(EventPriority.NORMAL, suppress.priority());
        assertFalse(suppress.ignoreCancelled());

        EventHandler restore = handler("onTreeRecoveryRestore", PlayerInteractEvent.class);
        assertEquals(EventPriority.MONITOR, restore.priority());
        assertFalse(restore.ignoreCancelled());

        EventHandler precheck = handler("onNaturalTreeBreakPrecheck", BlockBreakEvent.class);
        assertEquals(EventPriority.HIGH, precheck.priority());
        assertTrue(precheck.ignoreCancelled());

        EventHandler schedule = handler("onNaturalTreeReplantSchedule", BlockBreakEvent.class);
        assertEquals(EventPriority.MONITOR, schedule.priority());
        assertTrue(schedule.ignoreCancelled());
    }

    // ---------------------------------------------------------------
    // Fakes
    // ---------------------------------------------------------------

    private static ExternalMiningVisualCompatListener.BlockPosKey pos(int x, int y, int z) {
        return new ExternalMiningVisualCompatListener.BlockPosKey(WORLD_ID, x, y, z);
    }

    private static Player playerProxy() {
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakePlayer";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Leaves leavesProxy(boolean persistent) {
        boolean[] state = {persistent};
        return (Leaves)
                Proxy.newProxyInstance(
                        Leaves.class.getClassLoader(),
                        new Class<?>[] {Leaves.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "isPersistent":
                                    return state[0];
                                case "setPersistent":
                                    state[0] = (Boolean) args[0];
                                    return null;
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeLeaves(persistent=" + state[0] + ")";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Orientable orientableProxy(Axis axis) {
        return orientableProxy(new AtomicReference<>(axis));
    }

    private static Orientable orientableProxy(AtomicReference<Axis> axis) {
        return (Orientable)
                Proxy.newProxyInstance(
                        Orientable.class.getClassLoader(),
                        new Class<?>[] {Orientable.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getAxis":
                                    return axis.get();
                                case "setAxis":
                                    axis.set((Axis) args[0]);
                                    return null;
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeOrientable(axis=" + axis.get() + ")";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private record FakeBlock(Material type, BlockData data) {}

    private static final class FakeWorld {
        private final Map<ExternalMiningVisualCompatListener.BlockPosKey, FakeBlock> blocks =
                new HashMap<>();
        private final World world =
                (World)
                        Proxy.newProxyInstance(
                                World.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) -> {
                                    switch (method.getName()) {
                                        case "getUID":
                                            return WORLD_ID;
                                        case "isChunkLoaded":
                                            return true;
                                        case "hashCode":
                                            return System.identityHashCode(proxy);
                                        case "equals":
                                            return proxy == args[0];
                                        case "toString":
                                            return "FakeWorld";
                                        default:
                                            return defaultValue(method.getReturnType());
                                    }
                                });

        void add(int x, int y, int z, Material type, BlockData data) {
            blocks.put(pos(x, y, z), new FakeBlock(type, data));
        }

        Block blockAt(int x, int y, int z) {
            return blockAt(pos(x, y, z));
        }

        private Block blockAt(ExternalMiningVisualCompatListener.BlockPosKey at) {
            FakeBlock spec = blocks.getOrDefault(at, new FakeBlock(Material.AIR, null));
            return (Block)
                    Proxy.newProxyInstance(
                            Block.class.getClassLoader(),
                            new Class<?>[] {Block.class},
                            (proxy, method, args) -> {
                                switch (method.getName()) {
                                    case "getType":
                                        return spec.type();
                                    case "getBlockData":
                                        return spec.data();
                                    case "getX":
                                        return at.x();
                                    case "getY":
                                        return at.y();
                                    case "getZ":
                                        return at.z();
                                    case "getWorld":
                                        return world;
                                    case "getLocation":
                                        return new Location(world, at.x(), at.y(), at.z());
                                    case "getRelative":
                                        return relative(at, args);
                                    case "hashCode":
                                        return System.identityHashCode(proxy);
                                    case "equals":
                                        return proxy == args[0];
                                    case "toString":
                                        return "FakeBlock" + at + "(" + spec.type() + ")";
                                    default:
                                        return defaultValue(method.getReturnType());
                                }
                            });
        }

        private Block relative(ExternalMiningVisualCompatListener.BlockPosKey at, Object[] args) {
            int dx = 0;
            int dy = 0;
            int dz = 0;
            int scale = 1;
            if (args.length == 3) {
                dx = (Integer) args[0];
                dy = (Integer) args[1];
                dz = (Integer) args[2];
            } else if (args.length >= 1 && args[0] instanceof BlockFace face) {
                if (args.length >= 2) {
                    scale = (Integer) args[1];
                }
                dx = face.getModX();
                dy = face.getModY();
                dz = face.getModZ();
            }
            return blockAt(pos(at.x() + dx * scale, at.y() + dy * scale, at.z() + dz * scale));
        }
    }

    // ---------------------------------------------------------------
    // Behavior-test fakes (hand-written; Mockito is not on this classpath)
    // ---------------------------------------------------------------

    /** Builds a real event instance through whichever constructor the API exposes (by type). */
    private static <T> T newEventInstance(Class<T> type, Map<Class<?>, Object> byType) {
        for (Constructor<?> ctor : type.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            Object[] args = new Object[params.length];
            boolean ok = true;
            for (int i = 0; i < params.length; i++) {
                Class<?> param = params[i];
                if (byType.containsKey(param)) {
                    args[i] = byType.get(param);
                } else if (param == int.class || param == Integer.class) {
                    args[i] = 0;
                } else if (param == long.class || param == Long.class) {
                    args[i] = 0L;
                } else if (param == boolean.class || param == Boolean.class) {
                    args[i] = false;
                } else if (param == double.class || param == Double.class) {
                    args[i] = 0d;
                } else if (param == float.class || param == Float.class) {
                    args[i] = 0f;
                } else if (java.util.Collection.class.isAssignableFrom(param)) {
                    args[i] = List.of();
                } else if (java.util.Map.class.isAssignableFrom(param)) {
                    args[i] = Map.of();
                } else if (param == String.class) {
                    args[i] = "";
                } else if (param == net.kyori.adventure.text.Component.class) {
                    args[i] = net.kyori.adventure.text.Component.empty();
                } else {
                    Object supplied = null;
                    for (Map.Entry<Class<?>, Object> entry : byType.entrySet()) {
                        if (param.isInstance(entry.getValue())) {
                            supplied = entry.getValue();
                            break;
                        }
                    }
                    if (supplied != null) {
                        args[i] = supplied;
                    } else {
                        ok = false;
                        break;
                    }
                }
            }
            if (!ok) {
                continue;
            }
            try {
                ctor.setAccessible(true);
                return type.cast(ctor.newInstance(args));
            } catch (Throwable ignored) {
                // try the next constructor shape
            }
        }
        throw new AssertionError("no usable constructor for " + type.getName());
    }

    private static void setField(Object target, Class<?> owner, String name, Object value) {
        try {
            Field field = owner.getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Exception e) {
            throw new AssertionError("setField " + owner.getName() + "." + name, e);
        }
    }

    private static final sun.misc.Unsafe UNSAFE = loadUnsafe();

    private static sun.misc.Unsafe loadUnsafe() {
        try {
            Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true);
            return (sun.misc.Unsafe) field.get(null);
        } catch (Exception e) {
            throw new AssertionError("Sun Unsafe unavailable", e);
        }
    }

    private static <T> T allocate(Class<T> type) {
        try {
            return type.cast(UNSAFE.allocateInstance(type));
        } catch (Exception e) {
            throw new AssertionError("allocateInstance failed for " + type, e);
        }
    }

    private static final class FakeMetaState {
        int damage;
        int maxDamage;
        boolean hasMaxDamage;
        boolean unbreakable;
        final Map<org.bukkit.enchantments.Enchantment, Integer> enchants = new HashMap<>();
    }

    private static ItemMeta fakeMeta(FakeMetaState state) {
        return (ItemMeta)
                Proxy.newProxyInstance(
                        Damageable.class.getClassLoader(),
                        new Class<?>[] {Damageable.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getDamage":
                                    return state.damage;
                                case "setDamage":
                                    state.damage = (Integer) args[0];
                                    return null;
                                case "hasDamage":
                                    return state.damage > 0;
                                case "getMaxDamage":
                                    return state.maxDamage;
                                case "setMaxDamage":
                                    state.maxDamage = (Integer) args[0];
                                    return null;
                                case "hasMaxDamage":
                                    return state.hasMaxDamage;
                                case "isUnbreakable":
                                    return state.unbreakable;
                                case "setUnbreakable":
                                    state.unbreakable = (Boolean) args[0];
                                    return null;
                                case "getEnchants":
                                    return new HashMap<>(state.enchants);
                                case "hasEnchant":
                                    return state.enchants.containsKey(args[0]);
                                case "getEnchantLevel":
                                    return state.enchants.getOrDefault(args[0], 0);
                                case "addEnchant":
                                case "addStoredEnchant":
                                    state.enchants.put(
                                            (org.bukkit.enchantments.Enchantment) args[0],
                                            (Integer) args[1]);
                                    return null;
                                case "removeEnchant":
                                    state.enchants.remove(args[0]);
                                    return null;
                                case "getPersistentDataContainer":
                                    return fakePdc();
                                case "clone":
                                    return fakeMeta(state);
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeMeta(damage=" + state.damage + ")";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static PersistentDataContainer fakePdc() {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakePdc";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static final class FakeStack extends ItemStack {
        private final Material type;
        private ItemMeta meta;
        private int amount = 1;
        int damageCalls = 0;

        FakeStack(Material type, ItemMeta meta) {
            this.type = type;
            this.meta = meta;
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public ItemMeta getItemMeta() {
            return meta;
        }

        @Override
        public boolean hasItemMeta() {
            return meta != null;
        }

        @Override
        public boolean setItemMeta(ItemMeta meta) {
            this.meta = meta;
            return true;
        }

        @Override
        public ItemStack clone() {
            return this;
        }

        @Override
        public ItemStack damage(int amount, LivingEntity entity) {
            damageCalls++;
            return this;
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
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public String toString() {
            return "FakeStack(" + type + ")";
        }
    }

    private static BlockData fakeBlockData(Material material) {
        return (BlockData)
                Proxy.newProxyInstance(
                        BlockData.class.getClassLoader(),
                        new Class<?>[] {BlockData.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getMaterial":
                                    return material;
                                case "clone":
                                    return fakeBlockData(material);
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeBlockData(" + material + ")";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static final class Cell {
        final ExternalMiningVisualCompatListener.BlockPosKey pos;
        Material type = Material.AIR;
        BlockData data;
        int setBlockDataCalls = 0;
        BlockData lastData;
        private Block block;
        private BlockState state;

        Cell(ExternalMiningVisualCompatListener.BlockPosKey pos) {
            this.pos = pos;
        }

        Block block(MutableFakeWorld world) {
            if (block == null) {
                block = createBlockProxy(world, this);
            }
            return block;
        }

        BlockState state(MutableFakeWorld world) {
            if (state == null) {
                state = createStateProxy(world, this);
            }
            return state;
        }
    }

    private static final class MutableFakeWorld {
        final Map<ExternalMiningVisualCompatListener.BlockPosKey, Cell> cells = new HashMap<>();
        BiPredicate<Integer, Integer> chunkPredicate;
        final List<String> playedSounds = new ArrayList<>();
        final World proxy;

        MutableFakeWorld() {
            this.proxy = createWorldProxy(this);
        }

        Cell cellAt(ExternalMiningVisualCompatListener.BlockPosKey at) {
            return cells.computeIfAbsent(at, Cell::new);
        }

        void add(int x, int y, int z, Material type, BlockData data) {
            Cell cell = cellAt(pos(x, y, z));
            cell.type = type;
            cell.data = data;
        }

        Block blockAt(ExternalMiningVisualCompatListener.BlockPosKey at) {
            return cellAt(at).block(this);
        }

        boolean isChunkLoaded(int cx, int cz) {
            return chunkPredicate == null || chunkPredicate.test(cx, cz);
        }
    }

    private static World createWorldProxy(MutableFakeWorld world) {
        return (World)
                Proxy.newProxyInstance(
                        World.class.getClassLoader(),
                        new Class<?>[] {World.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getUID":
                                    return WORLD_ID;
                                case "isChunkLoaded":
                                    return world.isChunkLoaded(
                                            (Integer) args[0], (Integer) args[1]);
                                case "getBlockAt":
                                    if (args[0] instanceof Location loc) {
                                        return world.blockAt(
                                                pos(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()));
                                    }
                                    return world.blockAt(
                                            pos((Integer) args[0], (Integer) args[1], (Integer) args[2]));
                                case "playSound":
                                    world.playedSounds.add(String.valueOf(args[1]));
                                    return null;
                                case "getName":
                                    return "FakeWorld";
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeWorld";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Block createBlockProxy(MutableFakeWorld world, Cell cell) {
        return (Block)
                Proxy.newProxyInstance(
                        Block.class.getClassLoader(),
                        new Class<?>[] {Block.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getType":
                                    return cell.type;
                                case "getBlockData":
                                    return cell.data;
                                case "getX":
                                    return cell.pos.x();
                                case "getY":
                                    return cell.pos.y();
                                case "getZ":
                                    return cell.pos.z();
                                case "getWorld":
                                    return world.proxy;
                                case "getLocation":
                                    return new Location(
                                            world.proxy, cell.pos.x(), cell.pos.y(), cell.pos.z());
                                case "getRelative":
                                    return relativeBlock(world, cell.pos, args);
                                case "getState":
                                    return cell.state(world);
                                case "setBlockData":
                                    cell.setBlockDataCalls++;
                                    cell.data = (BlockData) args[0];
                                    cell.lastData = cell.data;
                                    if (cell.data != null && cell.data.getMaterial() != null) {
                                        cell.type = cell.data.getMaterial();
                                    }
                                    return null;
                                case "setType":
                                    cell.type = (Material) args[0];
                                    return null;
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeBlock" + cell.pos + "(" + cell.type + ")";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static Block relativeBlock(
            MutableFakeWorld world, ExternalMiningVisualCompatListener.BlockPosKey at, Object[] args) {
        int dx = 0;
        int dy = 0;
        int dz = 0;
        int scale = 1;
        if (args.length == 3) {
            dx = (Integer) args[0];
            dy = (Integer) args[1];
            dz = (Integer) args[2];
        } else if (args.length >= 1 && args[0] instanceof BlockFace face) {
            if (args.length >= 2) {
                scale = (Integer) args[1];
            }
            dx = face.getModX();
            dy = face.getModY();
            dz = face.getModZ();
        }
        return world.blockAt(pos(at.x() + dx * scale, at.y() + dy * scale, at.z() + dz * scale));
    }

    private static BlockState createStateProxy(MutableFakeWorld world, Cell cell) {
        return (BlockState)
                Proxy.newProxyInstance(
                        BlockState.class.getClassLoader(),
                        new Class<?>[] {BlockState.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getType":
                                    return cell.type;
                                case "getBlockData":
                                    return cell.data;
                                case "getBlock":
                                    return cell.block(world);
                                case "getWorld":
                                    return world.proxy;
                                case "getLocation":
                                    return new Location(
                                            world.proxy, cell.pos.x(), cell.pos.y(), cell.pos.z());
                                case "getX":
                                    return cell.pos.x();
                                case "getY":
                                    return cell.pos.y();
                                case "getZ":
                                    return cell.pos.z();
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeBlockState" + cell.pos;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static final class FakePlayerState {
        final UUID id = UUID.randomUUID();
        boolean online = true;
        GameMode gameMode = GameMode.SURVIVAL;
        final World world;
        final AtomicReference<ItemStack> mainHand;
        ItemStack offHand;
        int getInventoryCalls = 0;
        int swingCalls = 0;
        final PlayerInventory inventory;
        final Player proxy;

        FakePlayerState(World initialWorld, ItemStack initialMainHand) {
            this.world = initialWorld;
            this.mainHand = new AtomicReference<>(initialMainHand);
            this.inventory =
                    (PlayerInventory)
                            Proxy.newProxyInstance(
                                    PlayerInventory.class.getClassLoader(),
                                    new Class<?>[] {PlayerInventory.class},
                                    (p, method, args) -> {
                                        switch (method.getName()) {
                                            case "getItemInMainHand":
                                                return mainHand.get();
                                            case "setItemInMainHand":
                                                mainHand.set((ItemStack) args[0]);
                                                return null;
                                            case "getItemInOffHand":
                                                return offHand;
                                            case "setItemInOffHand":
                                                offHand = (ItemStack) args[0];
                                                return null;
                                            case "getContents":
                                                return new ItemStack[] {mainHand.get(), offHand};
                                            case "getStorageContents":
                                                return new ItemStack[] {mainHand.get()};
                                            case "getArmorContents":
                                                return new ItemStack[4];
                                            case "getItem":
                                                int slot = (Integer) args[0];
                                                return slot == 0 ? mainHand.get() : slot == 40 ? offHand : null;
                                            case "setItem":
                                                if ((Integer) args[0] == 0) {
                                                    mainHand.set((ItemStack) args[1]);
                                                } else if ((Integer) args[0] == 40) {
                                                    offHand = (ItemStack) args[1];
                                                }
                                                return null;
                                            case "getSize":
                                                return 41;
                                            case "hashCode":
                                                return System.identityHashCode(p);
                                            case "equals":
                                                return p == args[0];
                                            case "toString":
                                                return "FakePlayerInventory";
                                            default:
                                                return defaultValue(method.getReturnType());
                                        }
                                    });
            this.proxy =
                    (Player)
                            Proxy.newProxyInstance(
                                    Player.class.getClassLoader(),
                                    new Class<?>[] {Player.class},
                                    (p, method, args) -> {
                                        switch (method.getName()) {
                                            case "getUniqueId":
                                                return id;
                                            case "isOnline":
                                                return online;
                                            case "getGameMode":
                                                return gameMode;
                                            case "getWorld":
                                                return world;
                                            case "getInventory":
                                                getInventoryCalls++;
                                                return inventory;
                                            case "getLocation":
                                                return new Location(world, 0, 64, 0);
                                            case "swingMainHand":
                                                swingCalls++;
                                                return null;
                                            case "isSneaking":
                                                return false;
                                            case "getName":
                                                return "FakePlayer";
                                            case "hashCode":
                                                return System.identityHashCode(p);
                                            case "equals":
                                                return p == args[0];
                                            case "toString":
                                                return "FakePlayer";
                                            default:
                                                return defaultValue(method.getReturnType());
                                        }
                                    });
        }
    }

    private static final class FakeProbe implements WorldGuardProbe {
        WorldGuardProbe.CellResult result = WorldGuardProbe.CellResult.unowned();
        boolean healthy = true;

        @Override
        public boolean isHealthy(Plugin wg) {
            return wg != null && wg.isEnabled() && healthy;
        }

        @Override
        public WorldGuardProbe.CellResult queryCell(
                Plugin wg, UUID worldId, int x, int y, int z) {
            return result;
        }
    }

    private static Plugin stubPluginProxy(String name, boolean enabled) {
        return (Plugin)
                Proxy.newProxyInstance(
                        Plugin.class.getClassLoader(),
                        new Class<?>[] {Plugin.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getName":
                                    return name;
                                case "isEnabled":
                                    return enabled;
                                case "getLogger":
                                    return Logger.getLogger("stub-" + name);
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "StubPlugin(" + name + ")";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static EnchantActionGuardHelper fakeGuard(Path dir, WorldGuardProbe probe) {
        DeployedPluginInventory inventory = DeployedPluginInventory.scan(dir, List.of(), true);
        Map<String, Plugin> plugins = new HashMap<>();
        plugins.put("WorldEdit", stubPluginProxy("WorldEdit", true));
        plugins.put("WorldGuard", stubPluginProxy("WorldGuard", true));
        return new EnchantActionGuardHelper(
                () -> inventory,
                contract -> List.of(),
                name -> plugins.get(name),
                "FuguEnchantBridge",
                probe);
    }

    private static Plugin fakePlugin(Server server) {
        return (Plugin)
                Proxy.newProxyInstance(
                        Plugin.class.getClassLoader(),
                        new Class<?>[] {Plugin.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getServer":
                                    return server;
                                case "getLogger":
                                    return Logger.getLogger("FakePlugin");
                                case "getName":
                                    return "FuguEnchantBridge";
                                case "isEnabled":
                                    return true;
                                case "getDataFolder":
                                    return new File(".");
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakePlugin";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    private static BlockData fakeCreateBlockData(Object[] args) {
        Material material = null;
        if (args[0] instanceof Material m) {
            material = m;
        } else if (args[0] instanceof String s) {
            try {
                material = Material.matchMaterial(s);
            } catch (Throwable ignored) {
                material = null;
            }
        }
        BlockData data = fakeBlockData(material == null ? Material.AIR : material);
        for (Object arg : args) {
            if (arg instanceof java.util.function.Consumer<?> consumer) {
                @SuppressWarnings("unchecked")
                java.util.function.Consumer<BlockData> apply =
                        (java.util.function.Consumer<BlockData>) consumer;
                apply.accept(data);
            }
        }
        return data;
    }

    private static BukkitTask fakeTask() {
        boolean[] cancelled = {false};
        return (BukkitTask)
                Proxy.newProxyInstance(
                        BukkitTask.class.getClassLoader(),
                        new Class<?>[] {BukkitTask.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "cancel":
                                    cancelled[0] = true;
                                    return null;
                                case "isCancelled":
                                    return cancelled[0];
                                case "getTaskId":
                                    return 0;
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeTask";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }

    /** Runtime-compiles the exact-name Veinminer doubles (nested classes in that package). */
    private static ClassLoader compileVeinminerFakes(Path baseDir) throws Exception {
        Path classesDir = baseDir.resolve("veinminer-classes");
        Path srcDir = baseDir.resolve("veinminer-src/de/miraculixx/veinminer");
        Files.createDirectories(srcDir);
        Files.createDirectories(classesDir);
        String source =
                """
                package de.miraculixx.veinminer;
                import java.util.List;
                import org.bukkit.block.Block;
                import org.bukkit.block.BlockState;
                import org.bukkit.entity.Player;
                import org.bukkit.event.block.BlockBreakEvent;
                import org.bukkit.event.block.BlockExpEvent;
                import org.bukkit.inventory.ItemStack;
                public class VeinMinerEvent {
                    public static class VeinminerEvent extends BlockBreakEvent {
                        public VeinminerEvent(Block block, Player player) { super(block, player); }
                    }
                    public static class VeinminerDropEvent extends BlockExpEvent {
                        private final Player player;
                        private final BlockState blockState;
                        private final List<ItemStack> items;
                        public VeinminerDropEvent(Block block, int exp, Player player, BlockState blockState, Block droppedBlock, List<ItemStack> items) {
                            super(block, exp);
                            this.player = player;
                            this.blockState = blockState;
                            this.items = items;
                        }
                        public Player getPlayer() { return player; }
                        public BlockState getBlockState() { return blockState; }
                        public List<ItemStack> getItems() { return items; }
                    }
                }
                """;
        Path sourceFile = srcDir.resolve("VeinMinerEvent.java");
        Files.writeString(sourceFile, source);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "tests must run on a JDK");
        // The Gradle test worker's java.class.path may not carry the full test runtime
        // classpath, so append the code-source jars of the API types the source references.
        StringBuilder compileCp = new StringBuilder(System.getProperty("java.class.path"));
        for (Class<?> apiType :
                new Class<?>[] {
                    Material.class,
                    Player.class,
                    ItemStack.class,
                    net.kyori.adventure.text.Component.class,
                    com.google.common.collect.ImmutableList.class
                }) {
            compileCp.append(File.pathSeparator).append(codeSourcePath(apiType));
        }
        java.io.ByteArrayOutputStream compilerErrors = new java.io.ByteArrayOutputStream();
        int rc =
                compiler.run(
                        null,
                        null,
                        compilerErrors,
                        "-cp",
                        compileCp.toString(),
                        "-d",
                        classesDir.toString(),
                        sourceFile.toString());
        assertEquals(
                0,
                rc,
                "runtime Veinminer fake compilation failed: "
                        + compilerErrors.toString(java.nio.charset.StandardCharsets.UTF_8));
        return new URLClassLoader(
                new URL[] {classesDir.toUri().toURL()},
                ExternalMiningVisualCompatTest.class.getClassLoader());
    }

    private static String codeSourcePath(Class<?> type) {
        try {
            return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString();
        } catch (Exception e) {
            throw new AssertionError("code source unavailable for " + type, e);
        }
    }

    private static InventoryView fakeView(HumanEntity player) {
        return (InventoryView)
                Proxy.newProxyInstance(
                        InventoryView.class.getClassLoader(),
                        new Class<?>[] {InventoryView.class},
                        (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getPlayer":
                                    return player;
                                case "getType":
                                    return InventoryType.CHEST;
                                case "getTitle":
                                case "getOriginalTitle":
                                    return "fake";
                                case "countSlots":
                                    return 0;
                                case "convertSlot":
                                    return args[0];
                                case "getSlotType":
                                    return InventoryType.SlotType.CONTAINER;
                                case "getMenuType":
                                    return MenuType.GENERIC_9X3;
                                case "hashCode":
                                    return System.identityHashCode(proxy);
                                case "equals":
                                    return proxy == args[0];
                                case "toString":
                                    return "FakeInventoryView";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
    }


    private static final class FakeEnv {
        final EnchantBridgeConfig config =
                new EnchantBridgeConfig(new org.bukkit.configuration.file.YamlConfiguration());
        final MutableFakeWorld world = new MutableFakeWorld();
        final FakeMetaState axeMetaState = new FakeMetaState();
        final FakeStack axe;
        final FakePlayerState playerState;
        final UUID playerId;
        final List<Event> calledEvents = new ArrayList<>();
        final List<String> pluginWarnings = new ArrayList<>();
        private java.util.logging.Handler warningCapture;
        boolean cancelPlaceEvents = false;
        boolean denyCanBuild = false;
        final Server server;
        final Plugin plugin;
        final FakeProbe probe = new FakeProbe();
        final EnchantActionGuardHelper guardHelper;
        final ExternalMiningVisualCompatListener listener;
        private Object previousServer;
        private boolean bukkitInstalled;

        FakeEnv(Path dir) {
            world.add(0, 63, 0, Material.DIRT, null);
            world.add(2, 63, 0, Material.DIRT, null);
            world.add(
                    2,
                    64,
                    0,
                    Material.STRIPPED_OAK_LOG,
                    fakeBlockData(Material.STRIPPED_OAK_LOG));
            axeMetaState.damage = 2000;
            // Vanilla diamond axe durability is 1561; Material#getMaxDurability needs a live
            // registry (absent offline), so the expanded 2048LV-style pool is a plain literal.
            axeMetaState.maxDamage = 1561 * 40;
            axeMetaState.hasMaxDamage = true;
            axe = new FakeStack(Material.DIAMOND_AXE, fakeMeta(axeMetaState));
            playerState = new FakePlayerState(world.proxy, axe);
            playerId = playerState.id;
            server = createServerProxy(this);
            plugin = fakePlugin(server);
            guardHelper = fakeGuard(dir, probe);
            listener = new ExternalMiningVisualCompatListener(config, plugin);
            listener.setSingleItemFactoryForTest(m -> new FakeStack(m, null));
            listener.setBlockDataFactoryForTest(ExternalMiningVisualCompatTest::fakeBlockData);
            listener.setGuardHelper(guardHelper);
            listener.setSnapshotGuardForTest(protectedSnapshots());
            warningCapture =
                    new java.util.logging.Handler() {
                        @Override
                        public void publish(java.util.logging.LogRecord record) {
                            pluginWarnings.add(record.getMessage());
                        }

                        @Override
                        public void flush() {}

                        @Override
                        public void close() {}
                    };
            Logger.getLogger("FakePlugin").addHandler(warningCapture);
            Logger.getLogger("FakePlugin").setUseParentHandlers(false);
        }

        Cell target() {
            return world.cellAt(pos(0, 64, 0));
        }

        Cell stripped() {
            return world.cellAt(pos(2, 64, 0));
        }

        ExternalMiningVisualCompatListener.ReplantKey replantKey() {
            return new ExternalMiningVisualCompatListener.ReplantKey(
                    pos(0, 64, 0), Material.OAK_SAPLING);
        }

        ExternalMiningVisualCompatListener.SnapshotCellGuard protectedSnapshots(int... xyz) {
            if (xyz.length != 3) {
                return (worldId, x, y, z) -> false;
            }
            return (worldId, x, y, z) ->
                    WORLD_ID.equals(worldId) && x == xyz[0] && y == xyz[1] && z == xyz[2];
        }

        PlayerInteractEvent treeRecoveryEvent() {
            return new PlayerInteractEvent(
                    playerState.proxy,
                    org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK,
                    axe,
                    world.blockAt(pos(2, 64, 0)),
                    BlockFace.NORTH,
                    EquipmentSlot.HAND);
        }

        BlockPlaceEvent lastPlaceEvent() {
            for (int i = calledEvents.size() - 1; i >= 0; i--) {
                if (calledEvents.get(i) instanceof BlockPlaceEvent place) {
                    return place;
                }
            }
            throw new AssertionError("no synthetic BlockPlaceEvent was fired");
        }

        InventoryDragEvent dragEvent() {
            Map<Class<?>, Object> byType = new HashMap<>();
            byType.put(InventoryView.class, fakeView(playerState.proxy));
            byType.put(ItemStack.class, new FakeStack(Material.AIR, null));
            byType.put(Player.class, playerState.proxy);
            byType.put(HumanEntity.class, playerState.proxy);
            return newEventInstance(InventoryDragEvent.class, byType);
        }

        PlayerDeathEvent deathEvent() {
            // PlayerDeathEvent constructors all need live-registry types (DamageSource etc.);
            // allocate it bare and bind the entity the handler actually reads.
            PlayerDeathEvent event = allocate(PlayerDeathEvent.class);
            setField(event, org.bukkit.event.entity.EntityEvent.class, "entity", playerState.proxy);
            return event;
        }

        @SuppressWarnings("unchecked")
        Map<UUID, ExternalMiningVisualCompatListener.ActiveWearLease> wearLeases() {
            try {
                Field field = ExternalMiningVisualCompatListener.class.getDeclaredField("wearLeases");
                field.setAccessible(true);
                return (Map<UUID, ExternalMiningVisualCompatListener.ActiveWearLease>) field.get(listener);
            } catch (Exception e) {
                throw new AssertionError("reading wearLeases failed", e);
            }
        }

        void seedWearLease(int offset, int virtualDamage) {
            wearLeases()
                    .put(
                            playerId,
                            new ExternalMiningVisualCompatListener.ActiveWearLease(
                                    axe, offset, virtualDamage, axeMetaState.maxDamage));
        }

        void installBukkit() {
            try {
                Field field = Bukkit.class.getDeclaredField("server");
                field.setAccessible(true);
                previousServer = field.get(null);
                field.set(null, server);
                bukkitInstalled = true;
            } catch (Exception e) {
                throw new AssertionError("installing fake Bukkit server failed", e);
            }
        }

        void restoreBukkit() {
            if (warningCapture != null) {
                Logger.getLogger("FakePlugin").removeHandler(warningCapture);
                warningCapture = null;
            }
            if (!bukkitInstalled) {
                return;
            }
            try {
                Field field = Bukkit.class.getDeclaredField("server");
                field.setAccessible(true);
                field.set(null, previousServer);
            } catch (Exception e) {
                throw new AssertionError("restoring Bukkit server failed", e);
            }
            bukkitInstalled = false;
        }

        private static Server createServerProxy(FakeEnv env) {
            PluginManager pluginManager =
                    (PluginManager)
                            Proxy.newProxyInstance(
                                    PluginManager.class.getClassLoader(),
                                    new Class<?>[] {PluginManager.class},
                                    (proxy, method, args) -> {
                                        switch (method.getName()) {
                                            case "callEvent":
                                                Event event = (Event) args[0];
                                                env.calledEvents.add(event);
                                                if (event instanceof BlockPlaceEvent place
                                                        && env.cancelPlaceEvents) {
                                                    place.setCancelled(true);
                                                }
                                                if (event instanceof BlockCanBuildEvent canBuild
                                                        && env.denyCanBuild) {
                                                    canBuild.setBuildable(false);
                                                }
                                                return null;
                                            case "isPluginEnabled":
                                                return true;
                                            case "getPlugin":
                                                return null;
                                            case "getPlugins":
                                                return List.of();
                                            case "hashCode":
                                                return System.identityHashCode(proxy);
                                            case "equals":
                                                return proxy == args[0];
                                            case "toString":
                                                return "FakePluginManager";
                                            default:
                                                return defaultValue(method.getReturnType());
                                        }
                                    });
            BukkitScheduler scheduler =
                    (BukkitScheduler)
                            Proxy.newProxyInstance(
                                    BukkitScheduler.class.getClassLoader(),
                                    new Class<?>[] {BukkitScheduler.class},
                                    (proxy, method, args) -> {
                                        switch (method.getName()) {
                                            case "runTaskLater":
                                            case "runTask":
                                            case "runTaskTimer":
                                            case "runTaskAsynchronously":
                                            case "runTaskTimerAsynchronously":
                                                return fakeTask();
                                            case "hashCode":
                                                return System.identityHashCode(proxy);
                                            case "equals":
                                                return proxy == args[0];
                                            case "toString":
                                                return "FakeScheduler";
                                            default:
                                                return defaultValue(method.getReturnType());
                                        }
                                    });
            UnsafeValues unsafe =
                    (UnsafeValues)
                            Proxy.newProxyInstance(
                                    UnsafeValues.class.getClassLoader(),
                                    new Class<?>[] {UnsafeValues.class},
                                    (proxy, method, args) -> {
                                        switch (method.getName()) {
                                            case "createBlockData":
                                                return fakeCreateBlockData(args);
                                            case "hashCode":
                                                return System.identityHashCode(proxy);
                                            case "equals":
                                                return proxy == args[0];
                                            case "toString":
                                                return "FakeUnsafeValues";
                                            default:
                                                return defaultValue(method.getReturnType());
                                        }
                                    });
            org.bukkit.inventory.ItemFactory itemFactory =
                    (org.bukkit.inventory.ItemFactory)
                            Proxy.newProxyInstance(
                                    org.bukkit.inventory.ItemFactory.class.getClassLoader(),
                                    new Class<?>[] {org.bukkit.inventory.ItemFactory.class},
                                    (proxy, method, args) -> {
                                        switch (method.getName()) {
                                            case "getItemMeta":
                                                FakeMetaState state = new FakeMetaState();
                                                if (args[0] instanceof Material m) {
                                                    try {
                                                        state.maxDamage = m.getMaxDurability();
                                                    } catch (Throwable ignored) {
                                                        state.maxDamage = 0;
                                                    }
                                                    state.hasMaxDamage = state.maxDamage > 0;
                                                }
                                                return fakeMeta(state);
                                            case "hashCode":
                                                return System.identityHashCode(proxy);
                                            case "equals":
                                                return proxy == args[0];
                                            case "toString":
                                                return "FakeItemFactory";
                                            default:
                                                return defaultValue(method.getReturnType());
                                        }
                                    });
            return (Server)
                    Proxy.newProxyInstance(
                            Server.class.getClassLoader(),
                            new Class<?>[] {Server.class},
                            (proxy, method, args) -> {
                                switch (method.getName()) {
                                    case "getPluginManager":
                                        return pluginManager;
                                    case "getScheduler":
                                        return scheduler;
                                    case "getUnsafe":
                                        return unsafe;
                                    case "getItemFactory":
                                        return itemFactory;
                                    case "getLogger":
                                        return Logger.getLogger("FakeServer");
                                    case "getPlayer":
                                        if (args[0] instanceof UUID id && id.equals(env.playerId)) {
                                            return env.playerState.proxy;
                                        }
                                        return null;
                                    case "getWorld":
                                        return WORLD_ID.equals(args[0]) ? env.world.proxy : null;
                                    case "createBlockData":
                                        return fakeCreateBlockData(args);
                                    case "getOnlinePlayers":
                                        return List.of(env.playerState.proxy);
                                    case "getName":
                                        return "FakeServer";
                                    case "getVersion":
                                        return "test";
                                    case "getBukkitVersion":
                                        return "26.2";
                                    case "hashCode":
                                        return System.identityHashCode(proxy);
                                    case "equals":
                                        return proxy == args[0];
                                    case "toString":
                                        return "FakeServer";
                                    default:
                                        return defaultValue(method.getReturnType());
                                }
                            });
        }
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
