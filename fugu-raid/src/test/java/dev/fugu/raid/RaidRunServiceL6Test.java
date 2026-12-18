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
import java.nio.file.Files;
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
                            .count()
                            + deliveredMailKeys.stream()
                                    .filter(k -> k.contains(p1Id.toString()) && k.contains("timeout_tome"))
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
        final List<String> allChargeKeys = new ArrayList<>();
        final List<String> refundKeys = new ArrayList<>();
        final java.util.Set<String> creditedRefundKeys = new java.util.HashSet<>();
        UUID unknownFor = null;
        boolean unknownDeducts = false;
        PostingOutcome reconcileOutcome = PostingOutcome.OUTCOME_UNKNOWN;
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
            allChargeKeys.add(idempotencyKey);
            if (playerId.equals(unknownFor)) {
                if (unknownDeducts) {
                    balances.merge(playerId, -minorCost, Long::sum);
                }
                return CompletableFuture.completedFuture(PostingOutcome.OUTCOME_UNKNOWN);
            }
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
            if (creditedRefundKeys.add(idempotencyKey)) {
                balances.merge(playerId, minorAmount, Long::sum);
                refundKeys.add(playerId + ":" + idempotencyKey);
            }
            return CompletableFuture.completedFuture(PostingOutcome.COMMITTED);
        }

        @Override
        public CompletableFuture<PostingOutcome> reconcileChargeAsync(
                UUID playerId, String currencyId, long minorCost, String idempotencyKey, String reason) {
            return CompletableFuture.completedFuture(reconcileOutcome);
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

    // ------------------------------------------------------------------ Patrol round fixes

    private record TimeoutFixture(
            RaidRunService runService,
            RaidStatsStore stats,
            RaidWorldService worldService,
            MockPlayer p1,
            MockPlayer p2,
            List<String> deliveredMailKeys,
            Server prev,
            UUID p1Id,
            UUID p2Id,
            String runId,
            RaidRunSession session,
            RecoveryFileOps recoveryOps) {
        void close() {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    private TimeoutFixture createTimeoutFixture(
            Path tempDir, String suffix, boolean p2OnlineObject, boolean corruptRetention,
            int p1LootUnits, int tomesEach, boolean recoveryWriteFails)
            throws Exception {
        UUID p1Id = UUID.fromString("00000000-0000-0000-0000-000000000601");
        UUID p2Id = UUID.fromString("00000000-0000-0000-0000-000000000602");
        String runId = "R-patrol-" + suffix;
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
        MockPlayer p1 = new MockPlayer(p1Id, "PatrolP1", raidWorld);
        MockPlayer p2 = new MockPlayer(p2Id, "PatrolP2", raidWorld);
        for (int i = 0; i < p1LootUnits; i++) {
            ItemStack loot = new ItemStack(Material.DIAMOND, 1);
            RaidLootTag.mark(loot, runId);
            p1.storage[i] = loot;
        }
        if (corruptRetention) {
            Files.writeString(tempDir.resolve("raid-timeout-retention.tsv"), "GARBAGE\tbroken\n");
        }
        Server delegate = RaidLootTagVanillaTest.PaperRuntime.defaultServer();
        Server server =
                BukkitServerTestSupport.server(
                        (m, a) -> {
                            if ("getPlayer".equals(m.getName()) && a.length > 0) {
                                if (p1Id.equals(a[0])) return p1.player;
                                if (p2Id.equals(a[0])) return p2OnlineObject ? p2.player : null;
                            }
                            if ("getWorlds".equals(m.getName())) return List.of(hubWorld);
                            if ("getWorld".equals(m.getName()) && a.length > 0) {
                                if ("world".equals(a[0])) return hubWorld;
                                if ("fugu_raid".equals(a[0])) return raidWorld;
                            }
                            if ("getOnlinePlayers".equals(m.getName())) {
                                return p2OnlineObject ? List.of(p1.player, p2.player) : List.of(p1.player);
                            }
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
        RecoveryFileOps recoveryOps = new RecoveryFileOps();
        recoveryOps.failWrite = recoveryWriteFails;
        RaidRecoveryStore recoveryStore =
                new RaidRecoveryStore(
                        tempDir.resolve("pending-patrol-" + suffix + ".yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                        recoveryOps);
        RaidRunService runService =
                new RaidRunService(plugin, config, worldService, mailbox, recoveryStore);
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats-patrol-" + suffix + ".yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        runService.bindStatsStore(stats);
        RaidRunSession session = extractSession(runService);
        assertTrue(session.beginStarting(runId, 21L, 21L, RaidTier.TIER_1));
        assertTrue(session.activate(System.nanoTime(), 600));
        assertTrue(session.addParticipant(p1Id));
        assertTrue(session.addParticipant(p2Id));
        injectHeldTomes(runService, p1Id, runId, tomesEach);
        injectHeldTomes(runService, p2Id, runId, tomesEach);
        return new TimeoutFixture(
                runService, stats, worldService, p1, p2, deliveredMailKeys, prev, p1Id, p2Id, runId, session,
                recoveryOps);
    }

    private static long countDiamonds(MockPlayer p) {
        return java.util.Arrays.stream(p.storage)
                .filter(s -> s != null && s.getType() == Material.DIAMOND && s.getAmount() > 0)
                .count();
    }

    private static long countSealedTomes(MockPlayer p) {
        return java.util.Arrays.stream(p.storage)
                .filter(
                        s ->
                                s != null
                                        && s.getType() == Material.ENCHANTED_BOOK
                                        && RaidSealedTomeItems.isSealedTome(s))
                .count();
    }

    @Test
    void shutdownSettlesLikeTimeoutWithTomesAndOfflineParity(@TempDir Path tempDir) throws Exception {
        TimeoutFixture fx = createTimeoutFixture(tempDir, "shutdown", false, false, 4, 2, false);
        try {
            fx.runService().shutdown();
            assertEquals(RaidRunState.IDLE, fx.session().state());
            long p1TomeMail =
                    fx.deliveredMailKeys().stream()
                            .filter(k -> k.contains(fx.p1Id().toString()) && k.contains("timeout_tome"))
                            .count();
            assertEquals(
                    3,
                    countDiamonds(fx.p1()) + countSealedTomes(fx.p1()) + p1TomeMail,
                    "shutdown keeps floor(6*0.5)=3 across loot+tomes, online");
            assertEquals(1, fx.stats().snapshot(fx.p1Id()).timeouts());
            long p2Mail =
                    fx.deliveredMailKeys().stream()
                            .filter(k -> k.contains(fx.p2Id().toString()) && k.contains("timeout_tome"))
                            .count();
            assertEquals(1, p2Mail, "offline participant keeps floor(2*0.5)=1 tome at shutdown");
            assertEquals(1, fx.stats().snapshot(fx.p2Id()).timeouts());
            String p1Settlement =
                    RaidRecoveryReconciler.buildTimeoutSettlementId(fx.runId(), fx.p1Id(), "timeout");
            assertTrue(
                    ((RaidRunService.FileRetentionDecisionStore) fx.runService().timeoutRetentionStoreForTest())
                            .isApplied(p1Settlement));
        } finally {
            fx.close();
        }
    }

    @Test
    void quitCaptureFeedsTimeoutDrawExactlyOnce(@TempDir Path tempDir) throws Exception {
        TimeoutFixture fx = createTimeoutFixture(tempDir, "quit", true, false, 4, 2, false);
        try {
            fx.runService().onPlayerQuit(fx.p1().player);
            assertEquals(0, countDiamonds(fx.p1()), "quit strip removes loot from live inventory");
            Field capField = RaidRunService.class.getDeclaredField("pendingQuitCaptures");
            capField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<UUID, ?> captures = (Map<UUID, ?>) capField.get(fx.runService());
            assertTrue(captures.containsKey(fx.p1Id()), "disconnect capture retains loot+tomes");
            Field tomeField = RaidRunService.class.getDeclaredField("pendingBossTomesByPlayer");
            tomeField.setAccessible(true);
            @SuppressWarnings("unchecked")
            Map<UUID, ?> tomes = (Map<UUID, ?>) tomeField.get(fx.runService());
            assertFalse(tomes.containsKey(fx.p1Id()), "tomes moved into the quit capture");

            Method endTimeout = RaidRunService.class.getDeclaredMethod("endRunTimeout");
            endTimeout.setAccessible(true);
            endTimeout.invoke(fx.runService());

            long p1Deliveries =
                    fx.deliveredMailKeys().stream()
                            .filter(
                                    k ->
                                            k.contains(fx.p1Id().toString())
                                                    && (k.contains("timeout_loot") || k.contains("timeout_tome")))
                            .count();
            assertEquals(3, p1Deliveries, "captured quit loot+tomes join the single 50% draw");
            assertEquals(1, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(1, fx.stats().snapshot(fx.p2Id()).timeouts());
        } finally {
            fx.close();
        }
    }

    @Test
    void retentionPersistFailurePreservesAllOnlineAndOffline(@TempDir Path tempDir) throws Exception {
        TimeoutFixture fx = createTimeoutFixture(tempDir, "degraded", false, true, 4, 2, false);
        try {
            Method endTimeout = RaidRunService.class.getDeclaredMethod("endRunTimeout");
            endTimeout.setAccessible(true);
            endTimeout.invoke(fx.runService());

            // Online: everything preserved to the recovery store before any strip; no stats.
            assertEquals(0, countDiamonds(fx.p1()));
            assertEquals(0, countSealedTomes(fx.p1()));
            var p1Entry = fx.runService().pendingRecovery(fx.p1Id());
            assertTrue(p1Entry != null, "preserved online loot must be in recovery");
            assertTrue(p1Entry.items().size() >= 6, "4 loot + 2 tomes preserved: " + p1Entry.items());
            assertTrue(p1Entry.items().stream().allMatch(i -> i.idempotencyKey().contains("timeout_preserve")));
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).timeouts(), "no timeout stats without a durable plan");

            // Offline: held tomes preserved likewise; nothing delivered by the 50% draw.
            var p2Entry = fx.runService().pendingRecovery(fx.p2Id());
            assertTrue(p2Entry != null, "preserved offline tomes must be in recovery");
            assertEquals(2, p2Entry.items().size());
            assertEquals(0, fx.stats().snapshot(fx.p2Id()).timeouts());
            long p2Mail =
                    fx.deliveredMailKeys().stream()
                            .filter(k -> k.contains(fx.p2Id().toString()) && k.contains("timeout_tome"))
                            .count();
            assertEquals(0, p2Mail);
            String p1Settlement =
                    RaidRecoveryReconciler.buildTimeoutSettlementId(fx.runId(), fx.p1Id(), "timeout");
            assertFalse(
                    ((RaidRunService.FileRetentionDecisionStore) fx.runService().timeoutRetentionStoreForTest())
                            .isApplied(p1Settlement));
        } finally {
            fx.close();
        }
    }

    @Test
    void retentionStorePrunesAppliedPlansButNeverUnapplied(@TempDir Path tempDir) {
        RaidRunService.FileRetentionDecisionStore store =
                new RaidRunService.FileRetentionDecisionStore(
                        tempDir.resolve("raid-timeout-retention-prune.tsv"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        var unapplied =
                new RaidRecoveryReconciler.TimeoutRetentionPlan(
                        "raid:timeout:run:unapplied:timeout", Map.of("k", 1), 2, 1, 1);
        assertTrue(store.saveIfAbsent(unapplied));
        int cap = RaidRunService.FileRetentionDecisionStore.MAX_RETAINED_PLANS;
        String lastId = null;
        for (int i = 0; i < cap + 100; i++) {
            String id = "raid:timeout:run:applied-" + i + ":timeout";
            lastId = id;
            assertTrue(
                    store.saveIfAbsent(
                            new RaidRecoveryReconciler.TimeoutRetentionPlan(id, Map.of("k", 1), 2, 1, 1)));
            store.markApplied(id);
        }
        assertTrue(store.find(unapplied.settlementId()).isPresent(), "unapplied plan must never be pruned");
        assertTrue(store.find("raid:timeout:run:applied-0:timeout").isEmpty(), "oldest applied plan pruned");
        assertTrue(store.find(lastId).isPresent(), "newest applied plan retained");
        assertTrue(store.planCountForTest() <= cap + 1, "plans bounded: " + store.planCountForTest());

        RaidRunService.FileRetentionDecisionStore reloaded =
                new RaidRunService.FileRetentionDecisionStore(
                        tempDir.resolve("raid-timeout-retention-prune.tsv"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        assertTrue(reloaded.find(unapplied.settlementId()).isPresent());
        assertTrue(reloaded.planCountForTest() <= cap + 1);
    }

    @Test
    void unknownChargeStartAbortThenReconcileRefundsExactlyOnce(@TempDir Path tempDir) throws Exception {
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
        StubGateway gateway = new StubGateway();
        long initial = 20_000L * 100L;
        gateway.balances.put(ALICE_ID, initial);
        gateway.unknownFor = ALICE_ID;
        gateway.unknownDeducts = true;
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("stats-unk-abort.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        config, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), gateway, () -> 1_000_000L);
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        config,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-unk-abort.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);
        try {
            runService.startRun(alice, null, RaidTier.TIER_1);
            assertEquals(RaidRunState.IDLE, runService.state(), "unknown charge aborts the start");
            assertFalse(gateway.allChargeKeys.isEmpty());
            String idem = gateway.allChargeKeys.get(0);
            String runId = idem.split(":")[2];
            assertTrue(
                    billing.isCancellationRequested(runId, ALICE_ID),
                    "abort must record cancel intent on the unknown attempt");
            assertTrue(billing.hasUnresolvedAttempt(runId, ALICE_ID));
            assertEquals(initial - 100_000L, (long) gateway.balances.get(ALICE_ID));

            gateway.reconcileOutcome = PostingOutcome.COMMITTED;
            var outcome = billing.reconcileUnknownChargeAsync(runId, ALICE_ID).join();
            assertEquals(RaidEntryBillingService.UnknownResolution.NOW_COMMITTED, outcome.resolution());
            assertEquals(initial, (long) gateway.balances.get(ALICE_ID), "reconciled commit auto-refunds once");
            assertEquals(1, gateway.refundKeys.size());

            var again = billing.reconcileUnknownChargeAsync(runId, ALICE_ID).join();
            assertEquals(RaidEntryBillingService.UnknownResolution.NO_UNKNOWN_ATTEMPT, again.resolution());
            assertEquals(initial, (long) gateway.balances.get(ALICE_ID));
            assertEquals(1, gateway.refundKeys.size(), "refund must happen exactly once");
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    void companionPartyFailureOnlyNotifiesCurrentlyOpenViewers(@TempDir Path tempDir) throws Exception {
        Map<UUID, List<Snapshot>> sent = new ConcurrentHashMap<>();
        AtomicBoolean primaryThread = new AtomicBoolean(true);
        UUID bobId = UUID.fromString("00000000-0000-0000-0000-000000000102");
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        Player alice = bridgePlayer(ALICE_ID, "Alice", overworld, sent);
        Player bob = bridgePlayer(bobId, "Bob", overworld, sent);
        Server prev =
                BukkitServerTestSupport.install(
                        installBridgeServer(Map.of(ALICE_ID, alice, bobId, bob), overworld, primaryThread));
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
                                tempDir.resolve("pending-party-notify.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        RaidStatsStore stats =
                new RaidStatsStore(
                        tempDir.resolve("stats-party-notify.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        stats.load();
        StubGateway gateway = new StubGateway(); // zero balances -> party charge fails
        RaidEntryBillingService billing =
                new RaidEntryBillingService(
                        config, stats, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), gateway, () -> 1_000_000L);
        runService.bindStatsStore(stats);
        runService.bindEntryBillingService(billing);
        RaidLobbyService lobbyService = new RaidLobbyService();
        RaidCompanionBridge bridge =
                new RaidCompanionBridge(
                        plugin, config, worldService, runService, null, lobbyService, null, null, null, billing);
        lobbyService.addGuiRefreshHook(bridge::refreshIfOpen);
        try {
            lobbyService.getOrCreateSoloParty(ALICE_ID);
            assertEquals(
                    RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.invitePlayer(ALICE_ID, bobId));
            assertEquals(
                    RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.joinParty(bobId, ALICE_ID));
            lobbyService.toggleReady(bobId);
            // Only Alice opens the UI; Bob never does.
            assertTrue(bridge.open(alice, 0));
            sent.clear();
            byte[] payload = RaidUiWireCodec.encodeActionC2S(new Action("start_run", ""));
            bridge.onPluginMessageReceived(RaidUiWireCodec.C2S_CHANNEL, alice, payload);
            List<Snapshot> aliceSnaps = sent.getOrDefault(ALICE_ID, List.of());
            assertFalse(aliceSnaps.isEmpty());
            assertTrue(aliceSnaps.get(aliceSnaps.size() - 1).open(), "acting viewer stays open on failure");
            assertFalse(aliceSnaps.get(aliceSnaps.size() - 1).notice().isBlank());
            assertTrue(
                    sent.getOrDefault(bobId, List.of()).isEmpty(),
                    "non-viewer party member must not be force-opened");
            assertFalse(openViewersOf(bridge).contains(bobId));
            assertTrue(openViewersOf(bridge).contains(ALICE_ID));
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    // ------------------------------------------------------------------ Patrol R2 fixes

    private static boolean holdsTomes(RaidRunService runService, UUID uuid) throws Exception {
        Field field = RaidRunService.class.getDeclaredField("pendingBossTomesByPlayer");
        field.setAccessible(true);
        return ((Map<?, ?>) field.get(runService)).containsKey(uuid);
    }

    private static boolean holdsQuitCapture(RaidRunService runService, UUID uuid) throws Exception {
        Field field = RaidRunService.class.getDeclaredField("pendingQuitCaptures");
        field.setAccessible(true);
        return ((Map<?, ?>) field.get(runService)).containsKey(uuid);
    }

    private static RaidRunService.FileRetentionDecisionStore retentionStoreOf(RaidRunService runService) {
        return (RaidRunService.FileRetentionDecisionStore) runService.timeoutRetentionStoreForTest();
    }

    private static void invokeEndRunTimeout(RaidRunService runService) throws Exception {
        Method endTimeout = RaidRunService.class.getDeclaredMethod("endRunTimeout");
        endTimeout.setAccessible(true);
        endTimeout.invoke(runService);
    }

    @Test
    void doubleFailureKeepsEverythingUnsettledThenRetryPreserves(@TempDir Path tempDir) throws Exception {
        // Retention store degraded (corrupt file) AND recovery store writes failing.
        TimeoutFixture fx = createTimeoutFixture(tempDir, "doublefail", false, true, 4, 2, true);
        try {
            invokeEndRunTimeout(fx.runService());
            assertEquals(
                    RaidRunState.FINISHING,
                    fx.session().state(),
                    "double failure must not finalize to IDLE");
            assertEquals(4, countDiamonds(fx.p1()), "online inventory untouched on double failure");
            assertTrue(holdsTomes(fx.runService(), fx.p1Id()), "online tomes retained unsettled");
            assertTrue(holdsTomes(fx.runService(), fx.p2Id()), "offline tomes retained unsettled");
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(0, fx.stats().snapshot(fx.p2Id()).timeouts());
            String p1Settlement =
                    RaidRecoveryReconciler.buildTimeoutSettlementId(fx.runId(), fx.p1Id(), "timeout");
            assertFalse(retentionStoreOf(fx.runService()).isApplied(p1Settlement));
            assertEquals(null, fx.runService().pendingRecovery(fx.p1Id()), "nothing preserved yet");

            // Heal the recovery store only: retry now preserves everything (retention still degraded).
            fx.recoveryOps().failWrite = false;
            assertTrue(fx.runService().retryUnsettledTimeoutSettlements());
            assertEquals(RaidRunState.IDLE, fx.session().state());
            assertEquals(0, countDiamonds(fx.p1()), "preserved loot stripped after successful save");
            var p1Entry = fx.runService().pendingRecovery(fx.p1Id());
            assertTrue(p1Entry != null && p1Entry.items().size() >= 6, "all loot+tomes preserved on retry");
            var p2Entry = fx.runService().pendingRecovery(fx.p2Id());
            assertTrue(p2Entry != null && p2Entry.items().size() == 2, "offline tomes preserved on retry");
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).timeouts(), "preservation path records no timeout stats");
            assertFalse(holdsTomes(fx.runService(), fx.p1Id()));
        } finally {
            fx.close();
        }
    }

    @Test
    void recoveryPersistFailureKeepsSettlementRetryableWithoutLoss(@TempDir Path tempDir) throws Exception {
        // Retention plan persists fine; recovery-store writes fail -> ordering must abort before mutation.
        TimeoutFixture fx = createTimeoutFixture(tempDir, "recfail", false, false, 4, 2, true);
        try {
            invokeEndRunTimeout(fx.runService());
            assertEquals(RaidRunState.FINISHING, fx.session().state());
            assertEquals(4, countDiamonds(fx.p1()), "no inventory mutation before durable capture persist");
            assertTrue(holdsTomes(fx.runService(), fx.p1Id()));
            assertTrue(holdsTomes(fx.runService(), fx.p2Id()), "offline tomes retained on persist failure");
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(0, fx.stats().snapshot(fx.p2Id()).timeouts());
            String p1Settlement =
                    RaidRecoveryReconciler.buildTimeoutSettlementId(fx.runId(), fx.p1Id(), "timeout");
            assertTrue(
                    retentionStoreOf(fx.runService()).find(p1Settlement).isPresent(),
                    "retention plan itself is durable before apply");
            assertFalse(retentionStoreOf(fx.runService()).isApplied(p1Settlement));

            fx.recoveryOps().failWrite = false;
            assertTrue(fx.runService().retryUnsettledTimeoutSettlements());
            assertEquals(RaidRunState.IDLE, fx.session().state());
            // Kept units: diamonds retained in inventory + tomes delivered via mailbox (distinct keys).
            java.util.Set<String> p1TomeKeys =
                    fx.deliveredMailKeys().stream()
                            .filter(k -> k.contains(fx.p1Id().toString()) && k.contains("timeout_tome"))
                            .collect(java.util.stream.Collectors.toSet());
            assertEquals(3, countDiamonds(fx.p1()) + p1TomeKeys.size());
            assertEquals(1, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(1, fx.stats().snapshot(fx.p2Id()).timeouts());
            assertTrue(retentionStoreOf(fx.runService()).isApplied(p1Settlement));
            assertFalse(holdsTomes(fx.runService(), fx.p1Id()));
        } finally {
            fx.close();
        }
    }

    @Test
    void markAppliedFailureRollsBackUntilPersistSucceeds(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("raid-timeout-retention-mark.tsv");
        RaidRunService.FileRetentionDecisionStore store =
                new RaidRunService.FileRetentionDecisionStore(
                        file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        String id = "raid:timeout:run:markfail:timeout";
        assertTrue(
                store.saveIfAbsent(
                        new RaidRecoveryReconciler.TimeoutRetentionPlan(id, Map.of("k", 1), 2, 1, 1)));
        // Block the temp file the store rewrites through: every persist now fails.
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(tmp);
        assertFalse(store.markApplied(id), "unpersistable marker must report failure");
        assertFalse(store.isApplied(id), "failed marker is rolled back for retry");
        Files.delete(tmp);
        assertTrue(store.markApplied(id), "marker persists once the path is writable again");
        assertTrue(store.isApplied(id));
    }

    @Test
    void allDisconnectEndsRunWithoutTimeoutDraw(@TempDir Path tempDir) throws Exception {
        // R2 P2-3 intent: if every participant disconnects, finishRunIfEmpty ends the run as
        // QUIT (total loss, consistent with voluntary leave) — captures are discarded and no
        // timeout draw/stats occur. Only a timeout/shutdown of a still-running session draws.
        TimeoutFixture fx = createTimeoutFixture(tempDir, "allquit", true, false, 4, 2, false);
        try {
            fx.runService().onPlayerQuit(fx.p1().player);
            assertTrue(holdsQuitCapture(fx.runService(), fx.p1Id()));
            fx.runService().onPlayerQuit(fx.p2().player);
            assertEquals(RaidRunState.IDLE, fx.session().state());
            assertFalse(holdsQuitCapture(fx.runService(), fx.p1Id()), "captures discarded at normal run end");
            assertFalse(holdsQuitCapture(fx.runService(), fx.p2Id()));
            long timeoutDeliveries =
                    fx.deliveredMailKeys().stream()
                            .filter(k -> k.contains("timeout_loot") || k.contains("timeout_tome"))
                            .count();
            assertEquals(0, timeoutDeliveries);
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(0, fx.stats().snapshot(fx.p2Id()).timeouts());
        } finally {
            fx.close();
        }
    }

    // ------------------------------------------------------------------ Patrol R3 fixes

    private static void putSessionIntoRetryWindow(TimeoutFixture fx) {
        assertTrue(fx.session().tryBeginFinishing() != null);
        assertTrue(fx.session().tryBeginSettlement(fx.p1Id(), fx.runId()));
        assertTrue(fx.session().tryBeginSettlement(fx.p2Id(), fx.runId()));
    }

    private static long distinctP1MailKeys(TimeoutFixture fx) {
        return fx.deliveredMailKeys().stream()
                .filter(
                        k ->
                                k.contains(fx.p1Id().toString())
                                        && (k.contains("timeout_loot") || k.contains("timeout_tome")))
                .distinct()
                .count();
    }

    @Test
    void shutdownSynchronouslyRetriesPreExistingFinishingUnsettled(@TempDir Path tempDir)
            throws Exception {
        TimeoutFixture fx = createTimeoutFixture(tempDir, "sdretry", false, false, 4, 2, false);
        try {
            putSessionIntoRetryWindow(fx);
            fx.runService().shutdown();
            assertEquals(RaidRunState.IDLE, fx.session().state(), "sync shutdown retry finalizes");
            assertEquals(3, countDiamonds(fx.p1()) + distinctP1MailKeys(fx));
            assertEquals(1, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(1, fx.stats().snapshot(fx.p2Id()).timeouts());
        } finally {
            fx.close();
        }
    }

    @Test
    void shutdownSyncRetryFailureKeepsMapsAndState(@TempDir Path tempDir) throws Exception {
        TimeoutFixture fx = createTimeoutFixture(tempDir, "sdfail", false, true, 4, 2, true);
        try {
            putSessionIntoRetryWindow(fx);
            fx.runService().shutdown();
            assertEquals(
                    RaidRunState.FINISHING, fx.session().state(), "unsettled shutdown stays FINISHING");
            assertEquals(4, countDiamonds(fx.p1()), "inventory untouched when preservation fails");
            assertTrue(holdsTomes(fx.runService(), fx.p1Id()), "held tomes not cleared by shutdown");
            assertTrue(holdsTomes(fx.runService(), fx.p2Id()));
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).timeouts());
        } finally {
            fx.close();
        }
    }

    @Test
    void retryWindowQuitIsCapturedAndDeliveredOnceOnRetry(@TempDir Path tempDir) throws Exception {
        TimeoutFixture fx = createTimeoutFixture(tempDir, "quitwin", true, false, 4, 2, true);
        try {
            invokeEndRunTimeout(fx.runService());
            assertEquals(RaidRunState.FINISHING, fx.session().state());
            assertEquals(RaidParticipantState.SETTLING, fx.session().participantState(fx.p1Id()));

            fx.runService().onPlayerQuit(fx.p1().player);
            assertTrue(holdsQuitCapture(fx.runService(), fx.p1Id()), "quit capture retains the population");
            assertEquals(0, countDiamonds(fx.p1()), "live inventory stripped after capture");
            assertEquals(
                    RaidParticipantState.SETTLING,
                    fx.session().participantState(fx.p1Id()),
                    "participant stays SETTLING for the retry");
            assertEquals(RaidRunState.FINISHING, fx.session().state());

            fx.recoveryOps().failWrite = false;
            assertTrue(fx.runService().retryUnsettledTimeoutSettlements());
            assertEquals(RaidRunState.IDLE, fx.session().state());
            assertEquals(3, distinctP1MailKeys(fx), "captured population drawn exactly once");
            assertEquals(1, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(1, fx.stats().snapshot(fx.p2Id()).timeouts());
        } finally {
            fx.close();
        }
    }

    @Test
    void retryWindowDeathIsCapturedAndDeliveredOnceOnRetry(@TempDir Path tempDir) throws Exception {
        TimeoutFixture fx = createTimeoutFixture(tempDir, "deathwin", true, false, 4, 2, true);
        try {
            invokeEndRunTimeout(fx.runService());
            assertEquals(RaidRunState.FINISHING, fx.session().state());

            fx.runService().settleDeath(fx.p1().player);
            assertTrue(holdsQuitCapture(fx.runService(), fx.p1Id()), "death capture retains the population");
            assertEquals(0, countDiamonds(fx.p1()));
            assertEquals(RaidParticipantState.SETTLING, fx.session().participantState(fx.p1Id()));
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).deaths(), "retry-window death records no death stats");

            fx.recoveryOps().failWrite = false;
            assertTrue(fx.runService().retryUnsettledTimeoutSettlements());
            assertEquals(RaidRunState.IDLE, fx.session().state());
            assertEquals(3, distinctP1MailKeys(fx), "captured population drawn exactly once after death");
            assertEquals(1, fx.stats().snapshot(fx.p1Id()).timeouts());
            assertEquals(0, fx.stats().snapshot(fx.p1Id()).deaths());
        } finally {
            fx.close();
        }
    }

    @Test
    void billingNullGateFailsClosedOnlyWhenChargingEnabled(@TempDir Path tempDir) throws Exception {
        // No billing bound + charge enabled (default test config) -> fail-closed.
        TimeoutFixture fx = createTimeoutFixture(tempDir, "billgate", false, false, 0, 0, false);
        try {
            assertFalse(fx.runService().canStartNewRaidCurrencyTransaction());
        } finally {
            fx.close();
        }
        // No billing bound + charge disabled -> no currency transaction to gate.
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("raid.entry.charge-enabled", false);
        JavaPlugin plugin =
                TestPluginSupport.plugin(yaml, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig disabledConfig = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, disabledConfig, new RaidLiftService("fugu_raid", 1000L));
        RaidRunService runService =
                new RaidRunService(
                        plugin,
                        disabledConfig,
                        worldService,
                        new RaidMailboxFallback(
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                        new RaidRecoveryStore(
                                tempDir.resolve("pending-billgate.yml"),
                                RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
        try {
            assertTrue(runService.canStartNewRaidCurrencyTransaction());
        } finally {
            worldService.shutdown();
        }
    }
}
