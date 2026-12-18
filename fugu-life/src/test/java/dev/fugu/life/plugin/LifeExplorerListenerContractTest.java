package dev.fugu.life.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import dev.fugu.life.companion.LifeCompanionUiService;

/**
 * Source/class contract for the explorer activity listener (B-245b Slice
 * 3): all three behaviours (first chunk discovery, natural loot-container
 * opening, suspicious-block brushing) are wired through the required
 * Bukkit events with allow-list gating via {@code LifeExplorerRules},
 * natural-origin brushing via {@code LifePlacedBlockStore}, and rewards
 * forwarded only through {@code LifeCompanionUiService} on the DB
 * executor ({@code submitDbTask}) with FINE fail-soft handling. No Bukkit
 * server is started; Paper API classes are only inspected.
 */
class LifeExplorerListenerContractTest {

    private static final Path SOURCE =
            Path.of("src/main/java/dev/fugu/life/plugin/LifeExplorerListener.java");

    private static String readSource() throws Exception {
        assertTrue(Files.exists(SOURCE), "missing source: " + SOURCE.toAbsolutePath());
        return Files.readString(SOURCE, StandardCharsets.UTF_8);
    }

    private static String classPool() throws Exception {
        try (InputStream in = LifeExplorerListenerContractTest.class.getResourceAsStream(
                "/dev/fugu/life/plugin/LifeExplorerListener.class")) {
            assertTrue(in != null, "LifeExplorerListener.class missing");
            return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    @Test
    void explorerListenerWiresAllThreeBehavioursThroughRequiredEvents() throws Exception {
        String source = readSource();
        for (String required : List.of(
                "PlayerMoveEvent", "org.bukkit.event.player.PlayerTeleportEvent",
                "PlayerTeleportEvent", "onTeleport", "handleChunkEntry",
                "org.bukkit.event.world.LootGenerateEvent",
                "InventoryOpenEvent", "PlayerInteractEvent", "PlayerQuitEvent",
                "priority = EventPriority.MONITOR", "ignoreCancelled = true",
                "LifeExplorerRules.isAllowedWorld", "LifeExplorerRules.isAllowedLootTableKey",
                "LifeExplorerRules.isNaturalContainerBlock", "LifeExplorerRules.isBrushableBlock",
                "LifeExplorerRules.brushTurnedInto",
                "recordFirstDiscoveryActivity", "recordLootChestActivity", "recordBrushActivity",
                "originOf", "LifePlacedBlockStore.Origin.NATURAL",
                "submitDbTask", "runTaskTimer", "Level.FINE")) {
            assertTrue(source.contains(required), "explorer listener missing: " + required);
        }
    }

    @Test
    void explorerListenerGatesEveryBehaviourOnTheWorldAllowList() throws Exception {
        String source = readSource();
        assertFalse(source.contains("event.getEntity() != null"),
                "explorer listener must not drop loot generations carrying an entity");
        assertFalse(source.contains("sessionKey = playerId"),
                "brush session must be keyed by block coordinate, not by player");
        for (String required : List.of(
                "allowedWorlds == null", "Set.copyOf(copy)", "worldId != null",
                "GameMode.SURVIVAL", "event.getEntity()", "entity instanceof Player opener",
                "opener.getGameMode() != GameMode.SURVIVAL", "event.isPlugin()",
                "table.getKey().toString()", "event.getLootContext()",
                "placedBlocks.originOf(block) != LifePlacedBlockStore.Origin.NATURAL",
                "getBlockX() >> 4", "getBlockZ() >> 4", "lastChunk",
                "public void onTeleport(PlayerTeleportEvent event)",
                "handleChunkEntry(event.getPlayer(), event.getTo())",
                "private void handleChunkEntry(Player player, Location to)",
                "pendingLootGenerations", "pendingInventoryOpens", "activeBrushes",
                "ConcurrentHashMap", "System.nanoTime()", "LOOT_CORRELATION_TTL_NANOS",
                "2_000L", "MAX_PENDING_CORRELATIONS", "BRUSH_MAX_TICKS", "200",
                "Action.RIGHT_CLICK_BLOCK", "EquipmentSlot.HAND", "Material.BRUSH",
                "String sessionKey = worldUid", "distanceSquared", "36.0",
                "player.getWorld().getUID().equals(session.worldUid)",
                "pendingInventoryOpens.entrySet().removeIf",
                "public void shutdown()")) {
            assertTrue(source.contains(required), "explorer listener missing gate: " + required);
        }
    }

    @Test
    void explorerListenerHasNoForbiddenRewardOrJobsReferences() throws Exception {
        List<String> forbidden = List.of(
                "CurrencyService", "QuestClaimService", "LifeRuneXpSpi", "dev.fugu.jobs.",
                "BulkMiningGuard", "TreasuryBoostSpi", "FurnaceExtractEvent",
                "consumeIfPlaced", "placed_mining_blocks");
        String source = readSource();
        for (String banned : forbidden) {
            assertFalse(source.contains(banned),
                    "explorer listener source must not reference " + banned);
        }
        String pool = classPool();
        for (String banned : forbidden) {
            assertFalse(pool.contains(banned),
                    "LifeExplorerListener.class must not reference " + banned);
        }
    }

    @Test
    void explorerListenerClassCarriesRewardWiring() throws Exception {
        String pool = classPool();
        for (String required : List.of(
                "LifeExplorerRules", "recordFirstDiscoveryActivity", "recordLootChestActivity",
                "recordBrushActivity", "submitDbTask", "runTaskTimer", "getEntity", "originOf",
                "PlayerTeleportEvent", "onTeleport", "handleChunkEntry")) {
            assertTrue(pool.contains(required),
                    "LifeExplorerListener.class missing: " + required);
        }
    }

    @Test
    void publicApiMatchesPluginWiringContract() throws Exception {
        assertTrue(Listener.class.isAssignableFrom(LifeExplorerListener.class),
                "explorer listener must implement Listener");

        Constructor<?> ctor = LifeExplorerListener.class.getConstructor(
                JavaPlugin.class, LifeCompanionUiService.class, LifePluginRuntime.class,
                LifePlacedBlockStore.class, Set.class, Logger.class);
        assertTrue(Modifier.isPublic(ctor.getModifiers()), "constructor must be public");

        assertMonitorHandler("onMove", PlayerMoveEvent.class, true);
        assertMonitorHandler("onTeleport", PlayerTeleportEvent.class, true);
        Method chunkEntry = LifeExplorerListener.class.getDeclaredMethod(
                "handleChunkEntry", Player.class, Location.class);
        assertTrue(Modifier.isPrivate(chunkEntry.getModifiers()),
                "handleChunkEntry must be private");
        assertMonitorHandler("onLootGenerate", LootGenerateEvent.class, true);
        assertMonitorHandler("onInventoryOpen", InventoryOpenEvent.class, true);
        assertMonitorHandler("onInteract", PlayerInteractEvent.class, true);
        assertMonitorHandler("onQuit", PlayerQuitEvent.class, false);

        Method shutdown = LifeExplorerListener.class.getMethod("shutdown");
        assertTrue(Modifier.isPublic(shutdown.getModifiers()), "shutdown must be public");
        assertEquals(void.class, shutdown.getReturnType());
    }

    private static void assertMonitorHandler(String name, Class<?> eventType,
                                             boolean expectIgnoreCancelled) throws Exception {
        Method method = LifeExplorerListener.class.getMethod(name, eventType);
        assertNotNull(method, "missing handler: " + name);
        EventHandler handler = method.getAnnotation(EventHandler.class);
        assertTrue(handler != null, name + " must carry @EventHandler");
        assertEquals(EventPriority.MONITOR, handler.priority(), name + " must be MONITOR");
        assertEquals(expectIgnoreCancelled, handler.ignoreCancelled(),
                name + " ignoreCancelled mismatch");
    }
}
