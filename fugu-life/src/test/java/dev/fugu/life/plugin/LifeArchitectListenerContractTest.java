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
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;
import dev.fugu.life.activity.LifeArchitectGuard;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Source/class contract for the architect placement listener (B-245b
 * Slice 3): MONITOR/ignoreCancelled BlockPlaceEvent and BlockBreakEvent
 * handlers restrict to survival players and building blocks only, reward
 * placement solely through {@code LifeCompanionUiService} on the DB
 * executor ({@code submitDbTask}) when the {@code LifeArchitectGuard}
 * allows it, feed breaks to the guard for same-material cancellation
 * without rewarding them, and clear guard state on quit — all with FINE
 * fail-soft handling and without ever cancelling events. No Bukkit server
 * is started; Paper API classes are only inspected.
 */
class LifeArchitectListenerContractTest {

    private static final Path SOURCE =
            Path.of("src/main/java/dev/fugu/life/plugin/LifeArchitectListener.java");

    private static final List<String> FORBIDDEN = List.of(
            "CurrencyService", "QuestClaimService", "LifeRuneXpSpi", "dev.fugu.jobs.",
            "BulkMiningGuard", "TreasuryBoostSpi", "FurnaceExtractEvent",
            "consumeIfPlaced", "placed_mining_blocks");

    private static String readSource() throws Exception {
        assertTrue(Files.exists(SOURCE), "missing source: " + SOURCE.toAbsolutePath());
        return Files.readString(SOURCE, StandardCharsets.UTF_8);
    }

    private static String classPool() throws Exception {
        try (InputStream in = LifeArchitectListenerContractTest.class.getResourceAsStream(
                "/dev/fugu/life/plugin/LifeArchitectListener.class")) {
            assertTrue(in != null, "LifeArchitectListener.class missing");
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    void wiresPlaceBreakAndQuitWithBuildingBlockAndSurvivalOnly() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "BlockPlaceEvent", "onPlace(BlockPlaceEvent", "BlockBreakEvent",
                "onBreak(BlockBreakEvent", "PlayerQuitEvent", "onQuit(PlayerQuitEvent",
                "EventPriority.MONITOR", "ignoreCancelled = true", "GameMode.SURVIVAL",
                "getBlockPlaced()", "event.canBuild()",
                "LifeArchitectRules.isBuildingBlock")) {
            assertTrue(source.contains(required), "architect listener missing: " + required);
        }
        assertTrue(source.indexOf("event.canBuild()") >= 0
                        && source.indexOf("event.canBuild()") < source.indexOf("guard.allowPlacement"),
                "canBuild gate must precede the guard decision");
    }

    @Test
    void guardsPlacementRewardsBreaksOnlyForCancellationAndQuitClears() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "LifeArchitectGuard", "allowPlacement", "recordBreak", "guard.clear")) {
            assertTrue(source.contains(required), "architect listener missing guard wiring: " + required);
        }
        int breakStart = source.indexOf("onBreak(BlockBreakEvent");
        int quitStart = source.indexOf("onQuit(PlayerQuitEvent");
        assertTrue(breakStart >= 0 && quitStart > breakStart,
                "architect listener must define onBreak before onQuit");
        String breakHandler = source.substring(breakStart, quitStart);
        assertTrue(breakHandler.contains("recordBreak"),
                "onBreak must feed the guard for same-material cancellation");
        assertFalse(breakHandler.contains("recordArchitectPlacementActivity"),
                "onBreak must not record placement rewards");
        assertFalse(breakHandler.contains("submitDbTask"),
                "onBreak must not submit reward work");
    }

    @Test
    void forwardsRewardsOnlyViaCompanionUiServiceOnDbTaskWithFineFailSoft() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordArchitectPlacementActivity",
                "submitDbTask", "Instant.now()", "completedAt", "Level.FINE",
                "db queue saturated")) {
            assertTrue(source.contains(required), "architect listener missing reward wiring: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(source.contains(banned), "architect listener must not reference " + banned);
        }
        String pool = classPool();
        for (String required : List.of(
                "LifeCompanionUiService", "LifePluginRuntime", "recordArchitectPlacementActivity",
                "submitDbTask", "BlockPlaceEvent", "BlockBreakEvent", "allowPlacement",
                "recordBreak", "LifeArchitectRules")) {
            assertTrue(pool.contains(required), "architect class missing: " + required);
        }
        for (String banned : FORBIDDEN) {
            assertFalse(pool.contains(banned), "architect class must not reference " + banned);
        }
    }

    @Test
    void publicApiMatchesPluginWiringContract() throws Exception {
        assertTrue(Listener.class.isAssignableFrom(LifeArchitectListener.class),
                "architect listener must implement Listener");
        Constructor<?> ctor = LifeArchitectListener.class.getConstructor(
                LifeCompanionUiService.class, LifePluginRuntime.class, LifeArchitectGuard.class,
                Logger.class);
        assertNotNull(ctor);
        Method onPlace = LifeArchitectListener.class.getMethod("onPlace", BlockPlaceEvent.class);
        assertNotNull(onPlace);
        EventHandler placeHandler = onPlace.getAnnotation(EventHandler.class);
        assertNotNull(placeHandler, "onPlace must carry @EventHandler");
        assertEquals(EventPriority.MONITOR, placeHandler.priority());
        assertTrue(placeHandler.ignoreCancelled(), "onPlace must ignore cancelled events");
        Method onBreak = LifeArchitectListener.class.getMethod("onBreak", BlockBreakEvent.class);
        assertNotNull(onBreak);
        EventHandler breakHandler = onBreak.getAnnotation(EventHandler.class);
        assertNotNull(breakHandler, "onBreak must carry @EventHandler");
        assertEquals(EventPriority.MONITOR, breakHandler.priority());
        assertTrue(breakHandler.ignoreCancelled(), "onBreak must ignore cancelled events");
        Method onQuit = LifeArchitectListener.class.getMethod("onQuit", PlayerQuitEvent.class);
        assertNotNull(onQuit);
        EventHandler quitHandler = onQuit.getAnnotation(EventHandler.class);
        assertNotNull(quitHandler, "onQuit must carry @EventHandler");
        assertEquals(EventPriority.MONITOR, quitHandler.priority());
    }
}
