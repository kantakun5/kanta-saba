package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-271 §8.1 (all-lane publication gate) for {@link FuguRaidPlugin} startup: the billing retry
 * scheduler (retained-obligation sweep / unknown-charge reconciliation) must not start at
 * construction, only after the publication gate passes; the gate stays closed while either
 * ledger is degraded; and {@code onDisable} must be safe on a partially initialized plugin.
 * Full {@code onEnable} publication (listener/channel/command registration) is verified by
 * static order audit of {@code FuguRaidPlugin.onEnable}: stats load + billing construction
 * (journal load, scheduler deferred) precede every {@code registerEvents} /
 * {@code registerChannel(s)} / {@code startTickTask} / command / hub registration, all of
 * which sit behind the {@code publicationReady} early-return except the ledger-independent
 * world-protection listeners.
 */
final class RaidPublicationGateTest {

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static RaidConfig configWithBilling(boolean chargeEnabled, boolean cooldownEnabled) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", chargeEnabled);
        yaml.set("raid.entry.cooldown-enabled", cooldownEnabled);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin =
                TestPluginSupport.plugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        return new RaidConfig(plugin);
    }

    private static Object retrySchedulerOf(RaidEntryBillingService billing) throws Exception {
        Field field = RaidEntryBillingService.class.getDeclaredField("retryScheduler");
        field.setAccessible(true);
        return field.get(billing);
    }

    @Test
    void deferredRetrySchedulerStartsOnlyOnExplicitStart(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        RaidStatsStore stats = new RaidStatsStore(
                tempDir.resolve("raid-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        JavaPlugin plugin = TestPluginSupport.plugin(
                new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        // Production startup path: journal loads in the constructor, scheduler deferred.
        RaidEntryBillingService billing = new RaidEntryBillingService(plugin, cfg, stats, false);
        try {
            assertNull(
                    retrySchedulerOf(billing),
                    "retry scheduler must not start at construction (deferred until publication)");
            assertTrue(billing.isPublicationReady(), "genuine first run is publication-ready");
            billing.startRetryScheduler();
            assertNotNull(retrySchedulerOf(billing), "explicit start opens the scheduler");
        } finally {
            billing.shutdown();
        }
        assertNull(retrySchedulerOf(billing), "shutdown stops the scheduler");
        billing.startRetryScheduler();
        assertNull(retrySchedulerOf(billing), "a closed service must not restart the scheduler");
    }

    @Test
    void publicationGateClosedWhileStatsDegraded(@TempDir Path tempDir) throws Exception {
        RaidConfig cfg = configWithBilling(true, true);
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore degradedStats = new RaidStatsStore(
                statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        degradedStats.load();
        assertTrue(degradedStats.isDegraded());
        RaidEntryBillingService degradedBilling = new RaidEntryBillingService(
                cfg,
                degradedStats,
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                null,
                () -> 0L);
        try {
            assertFalse(degradedBilling.isPublicationReady(), "degraded stats ledger holds publication");
            assertFalse(
                    FuguRaidPlugin.publicationGateOpen(degradedBilling),
                    "plugin gate delegates to billing.isPublicationReady()");
            // P1-1 safety guard: an ill-timed start while degraded opens no scheduler and
            // performs no sweep/dispatch (first sweep happens only on a post-gate start).
            degradedBilling.startRetryScheduler();
            assertNull(
                    retrySchedulerOf(degradedBilling),
                    "startRetryScheduler while stats-degraded must not open the scheduler/sweep");
        } finally {
            degradedBilling.shutdown();
        }
        assertFalse(FuguRaidPlugin.publicationGateOpen(null), "missing billing keeps the gate closed");

        RaidStatsStore freshStats = new RaidStatsStore(
                tempDir.resolve("fresh-stats.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        freshStats.load();
        RaidEntryBillingService freshBilling = new RaidEntryBillingService(
                cfg,
                freshStats,
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                null,
                () -> 0L);
        try {
            assertTrue(
                    FuguRaidPlugin.publicationGateOpen(freshBilling),
                    "complete, non-degraded ledgers open the gate");
        } finally {
            freshBilling.shutdown();
        }
    }

    @Test
    void sessionGuardRegisteredInBothGateStatesWhileLedgerSurfacesStayGated() {
        // B-271 gate-closed rescue: the session guard (protective handlers + join rescue
        // delegation) is ledger-independent and registered in both gate states, while every
        // ledger-dependent surface remains gated on publication readiness.
        assertTrue(FuguRaidPlugin.shouldRegisterSessionGuardListener(true));
        assertTrue(FuguRaidPlugin.shouldRegisterSessionGuardListener(false),
                "join rescue must run even while the publication gate is closed");
        assertTrue(FuguRaidPlugin.shouldRegisterLedgerDependentSurfaces(true));
        assertFalse(FuguRaidPlugin.shouldRegisterLedgerDependentSurfaces(false),
                "billing sweep/exchange/entry surfaces must never start while gated closed");
    }

    @Test
    void gateClosedJoinRescueRunsWithoutLedgerSideEffects(@TempDir Path tempDir) throws Exception {
        // Even with a degraded stats ledger (publication gate closed), the session guard's
        // join delegation performs the ledger-independent rescue: the pending recovery is
        // reconciled/consumed, while no stats row, charge, or entry attempt is ever created.
        UUID returning = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", true);
        yaml.set("raid.entry.cooldown-enabled", true);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin = TestPluginSupport.enabledPlugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);

        World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        Player player = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> returning;
            case "getName" -> "Returning";
            case "isOnline" -> true;
            case "getWorld" -> overworld;
            case "getLocation" -> new Location(overworld, 0, 64, 0);
            case "getActivePotionEffects" -> List.of();
            case "isOp" -> false;
            default -> null;
        });
        BukkitScheduler scheduler = BukkitServerTestSupport.proxy(BukkitScheduler.class, (m, a) -> {
            if ("runTask".equals(m.getName()) && a.length >= 2 && a[1] instanceof Runnable runnable) {
                runnable.run(); // inline, like the main-thread scheduling it stands in for
            }
            return null;
        });
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getScheduler" -> scheduler;
            case "getPlayer" -> returning.equals(a[0]) ? player : null;
            case "getWorld" -> "world".equals(a[0]) ? overworld : null;
            case "getOnlinePlayers" -> List.of(player);
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);

        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore stats = new RaidStatsStore(
                statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertTrue(stats.isDegraded(), "publication gate is closed for this scenario");
        RaidEntryBillingService billing = new RaidEntryBillingService(
                config, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), null, () -> 0L);
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);
        try {
            assertFalse(billing.isPublicationReady());
            assertFalse(FuguRaidPlugin.publicationGateOpen(billing));

            // Retained pending recovery (ledger-independent) + session participant standing
            // so the join rescue takes the recovery-reconcile branch.
            Field pendingField = RaidRunService.class.getDeclaredField("pendingRecoveries");
            pendingField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<UUID, RaidRecoveryStore.StoredRecoveryEntry> pending =
                    (Map<UUID, RaidRecoveryStore.StoredRecoveryEntry>) pendingField.get(runService);
            pending.put(returning, new RaidRecoveryStore.StoredRecoveryEntry(
                    returning, "world", 0, 64, 0, 0, 0, "run-old", List.of()));
            RaidRunSession session = runService.sessionForTest();
            assertTrue(session.beginStarting("run-rescue", 42L, 1L, RaidTier.TIER_1));
            assertTrue(session.activate(1_000_000_000L, 900));
            assertTrue(session.addParticipant(returning));

            RaidSessionGuardListener guard = new RaidSessionGuardListener(config, worldService, runService);
            guard.onPlayerJoin(new PlayerJoinEvent(player, net.kyori.adventure.text.Component.text("join")));

            assertFalse(pending.containsKey(returning),
                    "gate-closed join rescue must reconcile/consume the pending recovery");
            assertEquals(0, stats.snapshot(returning).runsStarted(),
                    "rescue must never record stats while degraded");
            assertTrue(billing.attemptState("run-rescue", returning).isEmpty(),
                    "rescue must never start a charge/entry attempt");
            assertFalse(billing.isPublicationReady(), "gate stays closed; rescue is not publication");
        } finally {
            billing.shutdown();
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void gateClosedJoinRescueResidueAndStripBranchesHaveNoLedgerSideEffects(@TempDir Path tempDir)
            throws Exception {
        // B-271 P2-3: beyond the pending-recovery reconcile branch, the other two
        // gate-closed join-rescue branches — pending-residue redelivery and the
        // non-participant strip — must also run with zero stats/billing/new-entry
        // side effects while the publication gate is closed (degraded stats ledger).
        UUID rescueOnly = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", true);
        yaml.set("raid.entry.cooldown-enabled", true);
        yaml.set("raid.entry.currency-id", "coins");
        yaml.set("raid.entry.currency-scale", 2);
        JavaPlugin plugin = TestPluginSupport.enabledPlugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());

        AtomicBoolean storageContentsRead = new AtomicBoolean(false);
        List<ItemStack> capturedAdds = new ArrayList<>();
        ItemStack[] storage = new ItemStack[36];
        storage[0] = new ItemStack(Material.STONE);
        PlayerInventory inventory =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) -> switch (m.getName()) {
                            case "addItem" -> {
                                ItemStack stack = ((ItemStack[]) a[0])[0];
                                capturedAdds.add(stack.clone());
                                yield new HashMap<Integer, ItemStack>();
                            }
                            case "getStorageContents" -> {
                                storageContentsRead.set(true);
                                yield storage;
                            }
                            default -> null;
                        });
        Inventory topInventory =
                BukkitServerTestSupport.proxy(
                        Inventory.class,
                        (m, a) -> switch (m.getName()) {
                            case "getType" -> InventoryType.CRAFTING;
                            case "getSize" -> 0;
                            default -> null;
                        });
        InventoryView view =
                BukkitServerTestSupport.proxy(
                        InventoryView.class,
                        (m, a) -> "getTopInventory".equals(m.getName()) ? topInventory : null);
        World overworld = BukkitServerTestSupport.proxy(World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        Player player = BukkitServerTestSupport.proxy(Player.class, (m, a) -> switch (m.getName()) {
            case "getUniqueId" -> rescueOnly;
            case "getName" -> "RescueOnly";
            case "isOnline" -> true;
            case "getWorld" -> overworld;
            case "getLocation" -> new Location(overworld, 0, 64, 0);
            case "getActivePotionEffects" -> List.of();
            case "isOp" -> false;
            case "getInventory" -> inventory;
            case "getOpenInventory" -> view;
            default -> null;
        });
        BukkitScheduler scheduler = BukkitServerTestSupport.proxy(BukkitScheduler.class, (m, a) -> {
            if ("runTask".equals(m.getName()) && a.length >= 2 && a[1] instanceof Runnable runnable) {
                runnable.run(); // inline, like the main-thread scheduling it stands in for
            }
            return null;
        });
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server = BukkitServerTestSupport.server((m, a) -> switch (m.getName()) {
            case "getScheduler" -> scheduler;
            case "getPlayer" -> rescueOnly.equals(a[0]) ? player : null;
            case "getWorld" -> "world".equals(a[0]) ? overworld : null;
            case "getOnlinePlayers" -> List.of(player);
            default -> {
                try { yield m.invoke(delegate, a); } catch (Exception ex) { yield null; }
            }
        });
        Server prev = BukkitServerTestSupport.install(server);

        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService = new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        Path statsFile = tempDir.resolve("raid-stats.yml");
        Files.writeString(statsFile, "version: 1\n", StandardCharsets.UTF_8);
        RaidStatsStore stats = new RaidStatsStore(
                statsFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        assertTrue(stats.isDegraded(), "publication gate is closed for this scenario");
        RaidEntryBillingService billing = new RaidEntryBillingService(
                config, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), null, () -> 0L);
        RaidResidueStore residueStore = new RaidResidueStore(
                tempDir.resolve("raid-residue.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        residueStore.load();
        residueStore.addPending(rescueOnly, "lich_bone_residue");
        assertTrue(residueStore.save());
        RaidResidueService residueService = new RaidResidueService(
                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                residueStore,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE));
        RaidRunService runService = new RaidRunService(
                plugin, config, worldService,
                new RaidMailboxFallback(RaidLootTagVanillaTest.PaperRuntime.silentLogger(), (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                new RaidRecoveryStore(tempDir.resolve("pending.yml"), RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);
        runService.bindResidueService(residueService);
        try {
            assertFalse(billing.isPublicationReady());
            assertFalse(FuguRaidPlugin.publicationGateOpen(billing));
            // Joining player is NOT a session participant and has no pending recovery:
            // the rescue takes the residue-redelivery + non-participant strip branches.
            RaidSessionGuardListener guard = new RaidSessionGuardListener(config, worldService, runService);
            guard.onPlayerJoin(new PlayerJoinEvent(player, net.kyori.adventure.text.Component.text("join")));

            assertTrue(residueStore.pendingOf(rescueOnly).isEmpty(),
                    "residue redelivery branch must run and consume the pending token while gated closed");
            assertEquals(1, capturedAdds.size(), "pending residue must be handed to the returning player");
            assertTrue(storageContentsRead.get(),
                    "non-participant strip branch must capture inventory slots while gated closed");
            RaidStatsStore.PlayerStats snapshot = stats.snapshot(rescueOnly);
            assertEquals(0, snapshot.runsStarted(), "rescue branches must never record stats while degraded");
            assertEquals(0, snapshot.extractions());
            assertEquals(0, snapshot.deaths());
            assertEquals(0, snapshot.timeouts());
            assertEquals(0, snapshot.bossKills());
            assertTrue(billing.attemptState("run-rescue", rescueOnly).isEmpty(),
                    "rescue branches must never start a charge/entry attempt");
            assertEquals(0, billing.pendingRefundCount());
            assertEquals(0, billing.pendingUnknownChargeCount());
            assertFalse(runService.sessionForTest().isParticipant(rescueOnly),
                    "rescue branches must never add a new entry/participant");
            assertEquals(RaidRunState.IDLE, runService.state());
            assertFalse(billing.isPublicationReady(), "gate stays closed; rescue is not publication");
        } finally {
            billing.shutdown();
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void onDisableIsSafeWithPartialInitialization() throws Exception {
        FuguRaidPlugin plugin = allocatePlugin();
        assertDoesNotThrow(plugin::onDisable, "onDisable must be safe before/without full onEnable");
    }

    /** Allocates a plugin instance without running {@code JavaPlugin()} (see TestPluginSupport). */
    private static FuguRaidPlugin allocatePlugin() throws Exception {
        Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
        Field field = unsafeType.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Object unsafe = field.get(null);
        Method allocateInstance = unsafeType.getMethod("allocateInstance", Class.class);
        return (FuguRaidPlugin) allocateInstance.invoke(unsafe, FuguRaidPlugin.class);
    }
}
