package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;
import dev.fugu.life.activity.LifeAnglerGuard;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Source/class contract for the angler listener (B-245b Slice 3 + Slice 4
 * dedicated priority): vanilla water catches are wired through
 * {@code LifeCompanionUiService} on the DB executor ({@code submitDbTask})
 * with survival-only, MONITOR/ignoreCancelled handlers, the water-only
 * rule, and AFK suspension — never through any direct currency/quest/rune
 * linkage. Slice 4 adds the dedicated-priority skip: a vanilla-fish catch
 * while FuguFishing is enabled and permitted is left to the FuguFishing
 * custom catch (AFK guard still records first), everything else keeps the
 * single vanilla recording. No Bukkit server is started; Paper API classes
 * are only inspected.
 */
class LifeAnglerListenerContractTest {

    private static final Path SOURCE =
            Path.of("src/main/java/dev/fugu/life/plugin/LifeAnglerListener.java");

    private static final List<String> FORBIDDEN = List.of(
            "CurrencyService", "QuestClaimService", "LifeRuneXpSpi", "dev.fugu.jobs.",
            "FurnaceExtractEvent", "consumeIfPlaced", "placed_mining_blocks",
            "BulkMiningGuard", "TreasuryBoostSpi");

    private static String readSource() throws Exception {
        assertTrue(Files.exists(SOURCE), "missing source: " + SOURCE.toAbsolutePath());
        return Files.readString(SOURCE, StandardCharsets.UTF_8);
    }

    private static String classPool(String className) throws Exception {
        try (InputStream in = LifeAnglerListenerContractTest.class.getResourceAsStream(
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
    void anglerListenerWiresWaterOnlyCatchBehindAfkGuardOnDbTask() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "PlayerFishEvent", "PlayerMoveEvent", "PlayerQuitEvent",
                "@EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)",
                "GameMode.SURVIVAL", "PlayerFishEvent.State.CAUGHT_FISH",
                "hook.isInWater()", "Material.WATER", "Waterlogged", "isWaterlogged()",
                "LifeAnglerRules.isWaterOnlyCatch(true, hookInWater, blockWater)",
                "guard.recordCatch", ".suspended()",
                "recordVanillaFishingActivity", "hook.getUniqueId().toString()",
                "guard.checkMovement", "to.getWorld().getName()", "to.getBlockX()",
                "to.getYaw()", "to.getPitch()", "guard.clear(playerId)")) {
            assertTrue(source.contains(required), "angler listener missing: " + required);
        }
        // Water-only rule and AFK suspension both gate the recording submit.
        assertTrue(source.indexOf("isWaterOnlyCatch") < source.indexOf("recordCatch"),
                "water-only check must precede the AFK guard");
        assertTrue(source.indexOf("recordCatch")
                        < source.indexOf("service.recordVanillaFishingActivity"),
                "AFK suspension must precede the fishing recording");
    }

    @Test
    void anglerListenerSkipsVanillaRecordingForDedicatedFishingCatches() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "import org.bukkit.Bukkit;",
                "event.getCaught() instanceof org.bukkit.entity.Item caughtItem",
                "caughtItem.getItemStack()",
                "caughtStack.getType()",
                "Material.COD", "Material.SALMON", "Material.TROPICAL_FISH",
                "Material.PUFFERFISH",
                "player.hasPermission(\"fugu.fishing.use\")",
                "Bukkit.getPluginManager().isPluginEnabled(\"FuguFishing\")",
                "isDedicatedFishingCatch(event, player)",
                "private boolean isDedicatedFishingCatch",
                "life angler dedicated-fishing skip check skipped")) {
            assertTrue(source.contains(required),
                    "angler listener missing dedicated-priority check: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(source.contains(banned),
                    "angler listener must not reference " + banned);
        }
        // AFK guard records first, the dedicated-priority skip decides
        // next, and only then may the vanilla recording be submitted.
        assertTrue(source.indexOf("guard.recordCatch")
                        < source.indexOf("isDedicatedFishingCatch(event, player)"),
                "AFK guard must precede the dedicated-priority skip");
        assertTrue(source.indexOf("isDedicatedFishingCatch(event, player)")
                        < source.indexOf("service.recordVanillaFishingActivity"),
                "dedicated-priority skip must precede the vanilla recording submit");
        String pool = classPool("LifeAnglerListener");
        for (String required : List.of(
                "getCaught", "hasPermission", "isPluginEnabled", "TROPICAL_FISH",
                "PUFFERFISH", "SALMON", "fugu.fishing.use", "FuguFishing")) {
            assertTrue(pool.contains(required), "angler class missing: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(pool.contains(banned),
                    "LifeAnglerListener.class must not reference " + banned);
        }
    }

    @Test
    void anglerListenerRecordsOnlyViaCompanionUiServiceOnDbTaskAndFailsSoft() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "LifeAnglerRules",
                "LifeAnglerGuard", "submitDbTask", "Level.FINE", "Instant.now()",
                "completedAt", "db queue saturated", "Objects.requireNonNull")) {
            assertTrue(source.contains(required), "angler listener missing reward wiring: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(source.contains(banned),
                    "angler listener must not reference " + banned);
        }
        String pool = classPool("LifeAnglerListener");
        for (String required : List.of(
                "recordVanillaFishingActivity", "submitDbTask", "isWaterOnlyCatch",
                "recordCatch", "checkMovement", "isInWater")) {
            assertTrue(pool.contains(required), "angler class missing: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(pool.contains(banned),
                    "LifeAnglerListener.class must not reference " + banned);
        }
    }

    @Test
    void publicApiMatchesPluginWiringContract() throws Exception {
        assertTrue(Listener.class.isAssignableFrom(LifeAnglerListener.class),
                "angler listener must implement Listener");
        Constructor<?> ctor = LifeAnglerListener.class.getConstructor(
                LifeCompanionUiService.class, LifePluginRuntime.class,
                LifeAnglerGuard.class, Logger.class);
        assertNotNull(ctor);

        assertMonitorHandler(
                LifeAnglerListener.class.getMethod("onPlayerFish", PlayerFishEvent.class), true);
        assertMonitorHandler(
                LifeAnglerListener.class.getMethod("onPlayerMove", PlayerMoveEvent.class), true);
        assertMonitorHandler(
                LifeAnglerListener.class.getMethod("onQuit", PlayerQuitEvent.class), false);
    }
}
