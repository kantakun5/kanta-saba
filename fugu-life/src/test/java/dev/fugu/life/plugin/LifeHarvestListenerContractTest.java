package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.junit.jupiter.api.Test;
import dev.fugu.life.activity.LifeHarvestGuard;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Source/class contract for the harvester listener (B-245b Slice 3): the
 * crop/log/bamboo break branches and the breed/shear/milk livestock actions
 * are wired through {@code LifeCompanionUiService} on the DB executor
 * ({@code submitDbTask}) with survival-only, MONITOR/ignoreCancelled
 * handlers, natural-origin gating for logs/bamboo, and the harvest guard
 * for bamboo/milk — never through any direct currency/quest/rune linkage.
 * No Bukkit server is started; Paper API classes are only inspected.
 */
class LifeHarvestListenerContractTest {

    private static final Path SOURCE =
            Path.of("src/main/java/dev/fugu/life/plugin/LifeHarvestListener.java");

    private static final List<String> FORBIDDEN = List.of(
            "CurrencyService", "QuestClaimService", "LifeRuneXpSpi", "dev.fugu.jobs.",
            "FurnaceExtractEvent", "consumeIfPlaced", "placed_mining_blocks",
            "BulkMiningGuard", "TreasuryBoostSpi");

    private static String readSource() throws Exception {
        assertTrue(Files.exists(SOURCE), "missing source: " + SOURCE.toAbsolutePath());
        return Files.readString(SOURCE, StandardCharsets.UTF_8);
    }

    private static String classPool(String className) throws Exception {
        try (InputStream in = LifeHarvestListenerContractTest.class.getResourceAsStream(
                "/dev/fugu/life/plugin/" + className + ".class")) {
            assertTrue(in != null, className + ".class missing");
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static void assertMonitorHandler(Method method, boolean ignoreCancelled) {
        EventHandler annotation = method.getAnnotation(EventHandler.class);
        assertNotNull(annotation, method.getName() + " must carry @EventHandler");
        assertEquals(EventPriority.MONITOR, annotation.priority(),
                method.getName() + " must be MONITOR");
        assertEquals(ignoreCancelled, annotation.ignoreCancelled(),
                method.getName() + " ignoreCancelled mismatch");
        assertEquals(void.class, method.getReturnType(),
                method.getName() + " must return void");
    }

    @Test
    void harvestListenerWiresCropLogBambooBreaksWithNaturalOriginGate() throws Exception {
        String source = readSource();
        assertFalse(source.contains("PlayerQuitEvent"),
                "harvest listener must not depend on PlayerQuitEvent (quit clearing removed)");
        assertFalse(source.contains("guard.clear"),
                "harvest listener must not clear guard state on quit");
        for (String required : List.of(
                "BlockBreakEvent", "EntityBreedEvent", "PlayerShearEntityEvent",
                "PlayerInteractEntityEvent",
                "@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)",
                "GameMode.SURVIVAL", "Ageable", "org.bukkit.entity.Ageable", "isAdult()",
                "LifeHarvestRules.isMatureCrop", "ageable.getAge()",
                "ageable.getMaximumAge()", "recordCropHarvestActivity",
                "LifeHarvestRules.isRewardableLog", "recordLogBreakActivity",
                "LifeHarvestRules.isBamboo", "recordBambooBreakActivity",
                "placedBlocks.originOf(block)", "LifePlacedBlockStore.Origin.NATURAL",
                "guard.tryConsumeBamboo(playerId)")) {
            assertTrue(source.contains(required), "harvest listener missing: " + required);
        }
        // Branch order: mature crop first, then natural log, then guarded bamboo.
        assertTrue(source.indexOf("isMatureCrop") < source.indexOf("isRewardableLog"),
                "mature-crop branch must precede the log branch");
        assertTrue(source.indexOf("isRewardableLog") < source.indexOf("isBamboo"),
                "log branch must precede the bamboo branch");
    }

    @Test
    void harvestListenerWiresLivestockBreedShearMilkWithGuardAndBucketGate() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "instanceof Player", "\"breed\"", "\"shear\"", "\"milk\"",
                "recordLivestockActivity", "EquipmentSlot.HAND",
                "player.getInventory().getItemInMainHand().getType() != Material.BUCKET",
                "LifeHarvestRules.isMilkingTarget", "entity.getType().name()",
                "guard.tryMilk(playerId", "entity.getUniqueId()")) {
            assertTrue(source.contains(required), "harvest listener missing: " + required);
        }
    }

    @Test
    void harvestListenerRecordsOnlyViaCompanionUiServiceOnDbTaskAndFailsSoft() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "LifeHarvestRules",
                "LifeHarvestGuard", "submitDbTask", "Level.FINE", "Instant.now()",
                "completedAt", "db queue saturated", "Objects.requireNonNull")) {
            assertTrue(source.contains(required), "harvest listener missing reward wiring: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(source.contains(banned),
                    "harvest listener must not reference " + banned);
        }
        String pool = classPool("LifeHarvestListener");
        for (String required : List.of(
                "recordCropHarvestActivity", "recordLogBreakActivity",
                "recordBambooBreakActivity", "recordLivestockActivity",
                "submitDbTask", "originOf", "tryConsumeBamboo", "tryMilk", "isAdult")) {
            assertTrue(pool.contains(required), "harvest class missing: " + required);
        }
        assertFalse(pool.contains("PlayerQuitEvent"),
                "LifeHarvestListener.class must not reference PlayerQuitEvent");
        for (String banned : FORBIDDEN) {
            assertFalse(pool.contains(banned),
                    "LifeHarvestListener.class must not reference " + banned);
        }
    }

    @Test
    void publicApiMatchesPluginWiringContract() throws Exception {
        assertTrue(Listener.class.isAssignableFrom(LifeHarvestListener.class),
                "harvest listener must implement Listener");
        Constructor<?> ctor = LifeHarvestListener.class.getConstructor(
                LifeCompanionUiService.class, LifePluginRuntime.class,
                LifePlacedBlockStore.class, LifeHarvestGuard.class, Logger.class);
        assertNotNull(ctor);

        assertMonitorHandler(
                LifeHarvestListener.class.getMethod("onBlockBreak", BlockBreakEvent.class), true);
        assertMonitorHandler(
                LifeHarvestListener.class.getMethod("onBreed", EntityBreedEvent.class), true);
        assertMonitorHandler(
                LifeHarvestListener.class.getMethod("onShear", PlayerShearEntityEvent.class), true);
        assertMonitorHandler(
                LifeHarvestListener.class.getMethod("onInteractEntity",
                        PlayerInteractEntityEvent.class), true);
        assertThrows(NoSuchMethodException.class,
                () -> LifeHarvestListener.class.getMethod("onQuit", PlayerQuitEvent.class),
                "harvest listener must not expose an onQuit handler");
    }
}
