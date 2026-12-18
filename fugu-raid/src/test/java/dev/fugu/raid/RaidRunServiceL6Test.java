package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidEntryBillingService.BillingGateway;
import dev.fugu.raid.RaidEntryBillingService.PostingOutcome;
import dev.fugu.raid.RaidUiWireCodec.Action;
import dev.fugu.raid.RaidUiWireCodec.Snapshot;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-230 L6 integration tests: timeout settlement (offline parity, held boss tomes, durable
 * retention plan, stats-once, delivered-seq clearing) and Companion UI close-on-confirm.
 */
final class RaidRunServiceL6Test {
    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    private static final class TestFileConfiguration extends FileConfiguration {
        @Override
        public String saveToString() {
            return "";
        }

        @Override
        public void loadFromString(String contents) {
            throw new UnsupportedOperationException();
        }
    }

    private static Object defaultZero(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        return null;
    }

    private static RaidRunSession extractSession(RaidRunService runService) throws Exception {
        Field field = RaidRunService.class.getDeclaredField("session");
        field.setAccessible(true);
        return (RaidRunSession) field.get(runService);
    }

    /** Minimal mock player with a real storage array for settlement capture/mutation. */
    private static final class MockPlayer {
        final UUID uuid;
        final String name;
        final World world;
        final Location loc;
        final ItemStack[] storage = new ItemStack[36];
        final List<String> messages = new ArrayList<>();
        final Player player;

        MockPlayer(UUID uuid, String name, World world) {
            this.uuid = uuid;
            this.name = name;
            this.world = world;
            this.loc = new Location(world, 8, 64, 8);
            AttributeInstance maxHp =
                    BukkitServerTestSupport.proxy(
                            AttributeInstance.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getValue", "getBaseValue" -> 20.0;
                                        default -> null;
                                    });
            Inventory top =
                    BukkitServerTestSupport.proxy(
                            Inventory.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getType" -> InventoryType.CRAFTING;
                                        case "getSize" -> 5;
                                        default -> null;
                                    });
            InventoryView view =
                    BukkitServerTestSupport.proxy(
                            InventoryView.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getTopInventory" -> top;
                                        case "getCursor" -> null;
                                        default -> null;
                                    });
            PlayerInventory inv =
                    BukkitServerTestSupport.proxy(
                            PlayerInventory.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getStorageContents" -> storage.clone();
                                        case "getItem" -> a[0] instanceof Integer i && i >= 0 && i < 36 ? storage[i] : null;
                                        case "setItem" -> {
                                            if (a[0] instanceof Integer i && i >= 0 && i < 36) {
                                                storage[i] = (ItemStack) a[1];
                                            }
                                            yield null;
                                        }
                                        case "getItemInOffHand" -> null;
                                        case "addItem" -> {
                                            ItemStack stack =
                                                    (a[0] instanceof ItemStack[] arr && arr.length > 0)
                                                            ? arr[0].clone()
                                                            : ((ItemStack) a[0]).clone();
                                            for (int i = 0; i < storage.length; i++) {
                                                if (storage[i] == null || storage[i].getType().isAir()) {
                                                    storage[i] = stack;
                                                    yield Map.of();
                                                }
                                            }
                                            yield Map.of(0, stack);
                                        }
                                        default -> null;
                                    });
            this.player =
                    BukkitServerTestSupport.proxy(
                            Player.class,
                            (m, a) ->
                                    switch (m.getName()) {
                                        case "getUniqueId" -> uuid;
                                        case "getName" -> name;
                                        case "isOnline" -> true;
                                        case "isDead" -> false;
                                        case "getWorld" -> world;
                                        case "getLocation" -> loc.clone();
                                        case "getInventory" -> inv;
                                        case "getOpenInventory" -> view;
                                        case "getItemOnCursor" -> null;
                                        case "setItemOnCursor" -> null;
                                        case "getActivePotionEffects" -> List.of();
                                        case "addPotionEffect" -> true;
                                        case "removePotionEffect" -> null;
                                        case "getAttribute" ->
                                                (a.length > 0 && a[0] == Attribute.MAX_HEALTH) ? maxHp : null;
                                        case "getHealth" -> 20.0;
                                        case "teleport" -> true;
                                        case "teleportAsync" -> CompletableFuture.completedFuture(true);
                                        case "sendMessage" -> {
                                            if (a.length > 0 && a[0] instanceof String s) {
                                                messages.add(s);
                                            }
                                            yield null;
                                        }
                                        case "sendActionBar" -> null;
                                        case "closeInventory" -> null;
                                        case "saveData" -> null;
                                        default -> defaultZero(m.getReturnType());
                                    });
        }
    }

    private static void injectHeldTomes(RaidRunService runService, UUID uuid, String runId, int count)
            throws Exception {
        Field field = RaidRunService.class.getDeclaredField("pendingBossTomesByPlayer");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, List<Object>> byPlayer = (Map<UUID, List<Object>>) field.get(runService);
        Class<?> recordClass = Class.forName("dev.fugu.raid.RaidRunService$PendingBossTome");
        var ctor = recordClass.getDeclaredConstructor(String.class, ItemStack.class);
        ctor.setAccessible(true);
        List<Object> tomes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            tomes.add(ctor.newInstance(runId, RaidSealedTomeItems.createSealedTome(runId, 2, true)));
        }
        byPlayer.put(uuid, tomes);
    }

    @Test
    void timeoutSettlesOnlineAndOfflineWithSameDurablePlanAndTomes(@TempDir Path tempDir)
            throws Exception {
        UUID p1Id = UUID.fromString("00000000-0000-0000-0000-000000000601");
        UUID p2Id = UUID.fromString("00000000-0000-0000-0000-000000000602");
        String runId = "R-timeout-l6";
        World raidWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "fugu_raid";
                                    case "getEntities", "getLivingEntities", "getPlayers" -> List.of();
                                    case "getEntitiesByClass" -> List.of();
                                    default -> null;
                                });
        java.util.concurrent.atomic.AtomicReference<World> hubRef =
                new java.util.concurrent.atomic.AtomicReference<>();
        World hubWorld =
                BukkitServerTestSupport.proxy(
                        World.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getName" -> "world";
                                    case "getSpawnLocation" -> new Location(hubRef.get(), 0, 64, 0);
                                    default -> null;
                                });
        hubRef.set(hubWorld);
        MockPlayer p1 = new MockPlayer(p1Id, "TimeoutP1", raidWorld);
        // Four loot units in storage (tagged current-run) + 2 held tomes => 6 eligible, keep 3.
        for (int i = 0; i < 4; i++) {
            ItemStack loot = new ItemStack(Material.DIAMOND, 1);
            RaidLootTag.mark(loot, runId);
            p1.storage[i] = loot;
        }
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getPlayer".equals(m.getName()) && a.length > 0) {
                                if (p1Id.equals(a[0])) return p1.player;
                                if (p2Id.equals(a[0])) return null;
                            }
                            if ("getWorlds".equals(m.getName())) return List.of(hubWorld);
                            if ("getWorld".equals(m.getName()) && a.length > 0) {
                                if ("world".equals(a[0])) return hubWorld;
                                if ("fugu_raid".equals(a[0])) return raidWorld;
                            }
                            if ("getOnlinePlayers".equals(m.getName())) return List.of(p1.player);
                            if ("isPrimaryThread".equals(m.getName())) return true;
                            try {
                                return m.invoke(delegate, a);
                            } catch (Exception ex) {
                                return null;
                            }
                        });
        Server prev = BukkitServerTestSupport.install(server);
        JavaPlugin plugin =
                TestPluginSupport.plugin(
                        new TestFileConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        List<String> deliveredMailKeys = new ArrayList<>();
        RaidMailboxFallback mailbox =
                new RaidMailboxFallback(
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        (pid, key, b64, count) -> {
                            deliveredMailKeys.add(pid + ":" + key);
                            return RaidMailboxFallback.DeliveryOutcome.DELIVERED;
                        });
        Path recoveryFile = tempDir.resolve("pending-recoveries.yml");
        RaidRecoveryStore recoveryStore =
                new RaidRecoveryStore(recoveryFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidRunService runService =
                new RaidRunService(plugin, config, worldService, mailbox, recoveryStore);
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        runService.bindStatsStore(stats);
        try {
            RaidRunSession session = extractSession(runService);
            assertTrue(session.beginStarting(runId, 11L, 11L, RaidTier.TIER_1));
            assertTrue(session.activate(System.nanoTime(), 600));
            assertTrue(session.addParticipant(p1Id));
            assertTrue(session.addParticipant(p2Id));
            injectHeldTomes(runService, p1Id, runId, 2);
            injectHeldTomes(runService, p2Id, runId, 2);

            // Stale extraction delivery sequence must be cleared at run end.
            Field seqField = RaidRunService.class.getDeclaredField("deliveredExtractSlotSeq");
            seqField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<String, Integer> seq = (Map<String, Integer>) seqField.get(runService);
            seq.put(runId + ":stale", 3);
            assertEquals(1, runService.deliveredExtractSlotSeqSizeForTest());

            Method endTimeout = RaidRunService.class.getDeclaredMethod("endRunTimeout");
            endTimeout.setAccessible(true);
            endTimeout.invoke(runService);

            assertEquals(RaidRunState.IDLE, runService.state());
            assertEquals(0, runService.deliveredExtractSlotSeqSizeForTest(), "SEQ cleared at run end");

            // P1 (online): 4 loot + 2 tomes = 6 eligible, exactly 3 kept across both pools.
            long keptDiamonds =
                    java.util.Arrays.stream(p1.storage)
                            .filter(s -> s != null && s.getType() == Material.DIAMOND && s.getAmount() > 0)
                            .count();
            long keptTomesP1 =
                    java.util.Arrays.stream(p1.storage)
                            .filter(
                                    s ->
                                            s != null
                                                    && s.getType() == Material.ENCHANTED_BOOK
                                                    && RaidSealedTomeItems.isSealedTome(s))
                            .count();
            assertEquals(3, keptDiamonds + keptTomesP1, "online timeout keeps floor(6*0.5)=3 units");
            assertEquals(1, stats.snapshot(p1Id).timeouts());

            // P2 (offline, no Player object): 2 held tomes, exactly 1 kept via mailbox, stats once.
            long p2TomeDeliveries =
                    deliveredMailKeys.stream()
                            .filter(k -> k.contains(p2Id.toString()) && k.contains("timeout_tome"))
                            .count();
            assertEquals(1, p2TomeDeliveries, "offline tome kept count = floor(2*0.5)=1");
            assertEquals(1, stats.snapshot(p2Id).timeouts());

            // Durable plan: findable, applied, and a second offline settle is a no-op.
            String p1Settlement = RaidRecoveryReconciler.buildTimeoutSettlementId(runId, p1Id, "timeout");
            String p2Settlement = RaidRecoveryReconciler.buildTimeoutSettlementId(runId, p2Id, "timeout");
            var store = runService.timeoutRetentionStoreForTest();
            assertTrue(store.find(p1Settlement).isPresent());
            assertEquals(3, store.find(p1Settlement).get().keptEligibleUnits());
            assertTrue(store.find(p2Settlement).isPresent());
            assertEquals(1, store.find(p2Settlement).get().keptEligibleUnits());
            assertTrue(
                    ((RaidRunService.FileRetentionDecisionStore) store).isApplied(p2Settlement));

            Method offlineSettle =
                    RaidRunService.class.getDeclaredMethod(
                            "settleTimeoutForOfflineParticipant", UUID.class, String.class, double.class);
            offlineSettle.setAccessible(true);
            offlineSettle.invoke(runService, p2Id, runId, 0.5);
            assertEquals(1, stats.snapshot(p2Id).timeouts(), "re-settle must not double-record stats");
            assertEquals(
                    1,
                    deliveredMailKeys.stream()
                            .filter(k -> k.contains(p2Id.toString()) && k.contains("timeout_tome"))
                            .count(),
                    "re-settle must not re-deliver");

            // A fresh store over the same file sees the same plans (restart durability).
            RaidRecoveryStore store2 =
                    new RaidRecoveryStore(recoveryFile, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
            RaidRunService runService2 =
                    new RaidRunService(plugin, config, worldService, mailbox, store2);
            assertTrue(runService2.timeoutRetentionStoreForTest().find(p1Settlement).isPresent());
            assertEquals(
                    store.find(p1Settlement).get().keptByKey(),
                    runService2.timeoutRetentionStoreForTest().find(p1Settlement).get().keptByKey());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    // ------------------------------------------------------------------ Companion bridge

    private static final UUID ALICE_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");

    private static Server installBridgeServer(
            Map<UUID, Player> players, World overworld, AtomicBoolean primaryThread) {
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        return BukkitServerTestSupport.server(
                (m, a) ->
                        switch (m.getName()) {
                            case "isPrimaryThread" -> primaryThread.get();
                            case "getPlayer" -> {
                                if (a.length > 0 && a[0] instanceof UUID id) {
                                    yield players.get(id);
                                }
                                if (a.length > 0 && a[0] instanceof String name) {
                                    yield players.values().stream()
                                            .filter(p -> p.getName().equalsIgnoreCase(name))
                                            .findFirst()
                                            .orElse(null);
                                }
                                yield null;
                            }
                            case "getPlayerExact" -> {
                                String name = a.length > 0 ? String.valueOf(a[0]) : "";
                                yield players.values().stream()
                                        .filter(p -> p.getName().equals(name))
                                        .findFirst()
                                        .orElse(null);
                            }
                            case "getOnlinePlayers" -> new ArrayList<>(players.values());
                            case "getWorld" -> overworld;
                            default -> {
                                try {
                                    yield m.invoke(delegate, a);
                                } catch (Exception ex) {
                                    yield null;
                                }
                            }
                        });
    }

    private static Player bridgePlayer(
            UUID uuid, String name, World world, Map<UUID, List<Snapshot>> sent) {
        PlayerInventory inv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> new ItemStack[36];
                                    case "getItemInOffHand" -> null;
                                    default -> null;
                                });
        return BukkitServerTestSupport.proxy(
                Player.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getUniqueId" -> uuid;
                            case "getName" -> name;
                            case "isOnline" -> true;
                            case "isDead" -> false;
                            case "hasPermission" -> "fugu.raid.use".equals(a[0]);
                            case "getWorld" -> world;
                            case "getLocation" -> new Location(world, 0, 64, 0);
                            case "getInventory" -> inv;
                            case "sendPluginMessage" -> {
                                if (a.length >= 3
                                        && RaidUiWireCodec.S2C_CHANNEL.equals(a[1])
                                        && a[2] instanceof byte[] bytes) {
                                    sent.computeIfAbsent(uuid, k -> new ArrayList<>())
                                            .add(RaidUiWireCodec.decodeSnapshotS2C(bytes));
                                }
                                yield null;
                            }
                            default -> null;
                        });
    }

    @SuppressWarnings("unchecked")
    private static Set<UUID> openViewersOf(RaidCompanionBridge bridge) throws Exception {
        Field field = RaidCompanionBridge.class.getDeclaredField("openViewers");
        field.setAccessible(true);
        return (Set<UUID>) field.get(bridge);
    }

    private static final class StubGateway implements BillingGateway {
        final Map<UUID, Long> balances = new HashMap<>();
        long probe = 100L;

        @Override
        public boolean isEconomyActive() {
            return true;
        }

        @Override
        public CompletableFuture<Long> getBalanceMinorAsync(UUID playerId, String currencyId) {
            return CompletableFuture.completedFuture(balances.getOrDefault(playerId, 0L));
        }

        @Override
        public CompletableFuture<PostingOutcome> postSinkChargeAsync(
                UUID playerId, String currencyId, long minorCost, String idempotencyKey, String reason) {
            long bal = balances.getOrDefault(playerId, 0L);
            if (bal < minorCost) {
                return CompletableFuture.completedFuture(PostingOutcome.EXPLICIT_REJECTED);
            }
            balances.put(playerId, bal - minorCost);
            return CompletableFuture.completedFuture(PostingOutcome.COMMITTED);
        }

        @Override
        public CompletableFuture<PostingOutcome> postSourceRefundAsync(
                UUID playerId, String currencyId, long minorAmount, String idempotencyKey, String reason) {
            balances.merge(playerId, minorAmount, Long::sum);
            return CompletableFuture.completedFuture(PostingOutcome.COMMITTED);
        }

        @Override
        public long probeMinorPerCoin() {
            return probe;
        }
    }

    @Test
    void companionStartFailureKeepsUiOpenWithNotice(@TempDir Path tempDir) throws Exception {
        Map<UUID, List<Snapshot>> sent = new ConcurrentHashMap<>();
        AtomicBoolean primaryThread = new AtomicBoolean(true);
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        Player alice = bridgePlayer(ALICE_ID, "Alice", overworld, sent);
        Server prev =
                BukkitServerTestSupport.install(
                        installBridgeServer(Map.of(ALICE_ID, alice), overworld, primaryThread));
        JavaPlugin plugin =
                TestPluginSupport.enabledPlugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-bridge-l6.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("stats-bridge-l6.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        StubGateway gateway = new StubGateway();
        gateway.balances.put(ALICE_ID, 0L); // cannot afford Tier 1 entry
        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        config, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), gateway, () -> 1_000_000L);
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);
        RaidLobbyService lobbyService = new RaidLobbyService();
        RaidCompanionBridge bridge =
                new RaidCompanionBridge(plugin, config, worldService, runService, null, lobbyService, null, null, null, billing);
        lobbyService.addGuiRefreshHook(bridge::refreshIfOpen);
        try {
            assertTrue(bridge.open(alice, 0));
            sent.clear();
            byte[] payload = RaidUiWireCodec.encodeActionC2S(new Action("start_run", ""));
            bridge.onPluginMessageReceived(RaidUiWireCodec.C2S_CHANNEL, alice, payload);
            List<Snapshot> snaps = sent.getOrDefault(ALICE_ID, List.of());
            assertFalse(snaps.isEmpty(), "failure must produce a notice snapshot");
            assertTrue(snaps.get(snaps.size() - 1).open(), "UI must stay open on start failure");
            assertFalse(snaps.get(snaps.size() - 1).notice().isBlank());
            assertTrue(openViewersOf(bridge).contains(ALICE_ID), "viewer remains registered on failure");
            assertEquals(RaidRunState.IDLE, runService.state());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void companionJoinNonMemberKeepsUiOpenWithNotice(@TempDir Path tempDir) throws Exception {
        Map<UUID, List<Snapshot>> sent = new ConcurrentHashMap<>();
        AtomicBoolean primaryThread = new AtomicBoolean(true);
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        Player alice = bridgePlayer(ALICE_ID, "Alice", overworld, sent);
        Server prev =
                BukkitServerTestSupport.install(
                        installBridgeServer(Map.of(ALICE_ID, alice), overworld, primaryThread));
        JavaPlugin plugin =
                TestPluginSupport.enabledPlugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-bridge-l6b.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidLobbyService lobbyService = new RaidLobbyService();
        RaidCompanionBridge bridge =
                new RaidCompanionBridge(plugin, config, worldService, runService, null, lobbyService, null, null, null, null);
        lobbyService.addGuiRefreshHook(bridge::refreshIfOpen);
        try {
            RaidRunSession session = extractSession(runService);
            assertTrue(session.beginStarting("R-bridge-join", 5L, 5L, RaidTier.TIER_1));
            assertTrue(session.activate(System.nanoTime(), 900));
            UUID other1 = UUID.randomUUID();
            UUID other2 = UUID.randomUUID();
            assertTrue(session.addParticipant(other1));
            runService.recordRunPartyForJoinValidation(
                    List.of(other1, other2), UUID.randomUUID(), false);
            assertTrue(bridge.open(alice, 0));
            sent.clear();
            byte[] payload = RaidUiWireCodec.encodeActionC2S(new Action("join_run", ""));
            bridge.onPluginMessageReceived(RaidUiWireCodec.C2S_CHANNEL, alice, payload);
            List<Snapshot> snaps = sent.getOrDefault(ALICE_ID, List.of());
            assertFalse(snaps.isEmpty());
            assertTrue(snaps.get(snaps.size() - 1).open(), "UI must stay open on join rejection");
            assertFalse(snaps.get(snaps.size() - 1).notice().isBlank());
            assertTrue(openViewersOf(bridge).contains(ALICE_ID));
            assertFalse(runService.isActiveParticipant(ALICE_ID));
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }
}
