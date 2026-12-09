package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.raid.RaidEntryBillingService.BillingGateway;
import dev.fugu.raid.RaidEntryBillingService.PostingOutcome;
import dev.fugu.raid.RaidUiWireCodec.Action;
import dev.fugu.raid.RaidUiWireCodec.Snapshot;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RaidCompanionBridgeTest {
    private static final UUID ALICE_ID = UUID.fromString("00000000-0000-0000-0000-000000000101");
    private static final UUID BOB_ID = UUID.fromString("00000000-0000-0000-0000-000000000102");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonCloseC2SRegistersViewerAndSuppressesDuplicateSelfRefreshWhileUpdatingPartyMember(
            @TempDir Path tempDir) throws Exception {
        Map<UUID, List<Snapshot>> sentSnapshots = new ConcurrentHashMap<>();
        AtomicBoolean primaryThread = new AtomicBoolean(true);
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        Player alice = mockPlayer(ALICE_ID, "Alice", overworld, sentSnapshots);
        Player bob = mockPlayer(BOB_ID, "Bob", overworld, sentSnapshots);
        Map<UUID, Player> players = Map.of(ALICE_ID, alice, BOB_ID, bob);

        Server testServer = installServer(players, primaryThread);
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.enabledPlugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        try {
            RaidRunService runService =
                    new RaidRunService(
                            plugin,
                            config,
                            worldService,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            new RaidRecoveryStore(
                                    tempDir.resolve("pending-bridge-1.yml"),
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
            RaidLobbyService lobbyService = new RaidLobbyService();
            RaidCompanionBridge bridge =
                    new RaidCompanionBridge(
                            plugin,
                            config,
                            worldService,
                            runService,
                            null,
                            lobbyService,
                            null,
                            null,
                            null,
                            null);
            lobbyService.addGuiRefreshHook(bridge::refreshIfOpen);

            // Bob opens UI normally; Alice is NOT yet in openViewers when sending a C2S action
            assertTrue(bridge.open(bob, 0));
            lobbyService.getOrCreateSoloParty(ALICE_ID);
            lobbyService.invitePlayer(ALICE_ID, BOB_ID);
            assertEquals(RaidLobbyService.ActionOutcome.SUCCESS, lobbyService.joinParty(BOB_ID, ALICE_ID));
            sentSnapshots.clear();

            byte[] readyPayload = RaidUiWireCodec.encodeActionC2S(new Action("party_ready", ""));
            bridge.onPluginMessageReceived(RaidUiWireCodec.C2S_CHANNEL, alice, readyPayload);

            Field viewersField = RaidCompanionBridge.class.getDeclaredField("openViewers");
            viewersField.setAccessible(true);
            Set<UUID> openViewers = (Set<UUID>) viewersField.get(bridge);
            assertTrue(openViewers.contains(ALICE_ID), "non-close C2S must register acting viewer");

            List<Snapshot> aliceSnaps = sentSnapshots.getOrDefault(ALICE_ID, List.of());
            assertEquals(1, aliceSnaps.size(), "acting player should receive only authoritative snapshot");
            assertFalse(aliceSnaps.get(0).notice().isBlank());
            assertEquals("準備完了を解除しました", aliceSnaps.get(0).notice());

            List<Snapshot> bobSnaps = sentSnapshots.getOrDefault(BOB_ID, List.of());
            assertEquals(1, bobSnaps.size(), "other open party member must still receive refresh snapshot");
            assertEquals("", bobSnaps.get(0).notice());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void refreshBalanceAsyncSkipsApplyOffThreadWhenPluginDisabled(@TempDir Path tempDir)
            throws Exception {
        Map<UUID, List<Snapshot>> sentSnapshots = new ConcurrentHashMap<>();
        AtomicBoolean primaryThread = new AtomicBoolean(true);
        World overworld =
                BukkitServerTestSupport.proxy(
                        World.class, (m, a) -> "getName".equals(m.getName()) ? "world" : null);
        Player alice = mockPlayer(ALICE_ID, "Alice", overworld, sentSnapshots);
        Server testServer = installServer(Map.of(ALICE_ID, alice), primaryThread);
        Server prev = BukkitServerTestSupport.install(testServer);
        JavaPlugin plugin =
                TestPluginSupport.enabledPlugin(
                        new YamlConfiguration(), RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        RaidConfig config = new RaidConfig(plugin);
        RaidWorldService worldService =
                new RaidWorldService(plugin, config, new RaidLiftService("fugu_raid", 1000L));
        try {
            RaidRunService runService =
                    new RaidRunService(
                            plugin,
                            config,
                            worldService,
                            new RaidMailboxFallback(
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                                    (p, k, b, c) -> RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            new RaidRecoveryStore(
                                    tempDir.resolve("pending-bridge-2.yml"),
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
            CompletableFuture<Long> balanceFuture = new CompletableFuture<>();
            BillingGateway gateway =
                    new BillingGateway() {
                        @Override
                        public boolean isEconomyActive() {
                            return true;
                        }

                        @Override
                        public CompletableFuture<Long> getBalanceMinorAsync(
                                UUID playerId, String currencyId) {
                            return balanceFuture;
                        }

                        @Override
                        public CompletableFuture<PostingOutcome> postSinkChargeAsync(
                                UUID playerId,
                                String currencyId,
                                long minorCost,
                                String idempotencyKey,
                                String reason) {
                            return CompletableFuture.completedFuture(PostingOutcome.COMMITTED);
                        }

                        @Override
                        public CompletableFuture<PostingOutcome> postSourceRefundAsync(
                                UUID playerId,
                                String currencyId,
                                long minorAmount,
                                String idempotencyKey,
                                String reason) {
                            return CompletableFuture.completedFuture(PostingOutcome.COMMITTED);
                        }
                    };
            RaidEntryBillingService billingService =
                    new RaidEntryBillingService(
                            config,
                            null,
                            RaidLootTagVanillaTest.PaperRuntime.silentLogger(),
                            gateway,
                            System::currentTimeMillis);
            RaidCompanionBridge bridge =
                    new RaidCompanionBridge(
                            plugin,
                            config,
                            worldService,
                            runService,
                            null,
                            new RaidLobbyService(),
                            null,
                            null,
                            null,
                            billingService);

            assertTrue(bridge.open(alice, 0));
            sentSnapshots.clear();

            // Simulate plugin disable + off-thread completion after open()
            Field enabledField = JavaPlugin.class.getDeclaredField("isEnabled");
            enabledField.setAccessible(true);
            enabledField.setBoolean(plugin, false);
            primaryThread.set(false);

            balanceFuture.complete(99_900L);

            Field balField = RaidCompanionBridge.class.getDeclaredField("cachedBalanceMinor");
            balField.setAccessible(true);
            Map<UUID, Long> cached = (Map<UUID, Long>) balField.get(bridge);
            assertFalse(cached.containsKey(ALICE_ID));
            assertTrue(sentSnapshots.getOrDefault(ALICE_ID, List.of()).isEmpty());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    private static Server installServer(Map<UUID, Player> players, AtomicBoolean primaryThread) {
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
                            default -> {
                                try {
                                    yield m.invoke(delegate, a);
                                } catch (Exception ex) {
                                    yield null;
                                }
                            }
                        });
    }

    private static Player mockPlayer(
            UUID uuid, String name, World world, Map<UUID, List<Snapshot>> sentSnapshots) {
        ItemStack[] emptyStorage = new ItemStack[36];
        PlayerInventory inv =
                BukkitServerTestSupport.proxy(
                        PlayerInventory.class,
                        (m, a) ->
                                switch (m.getName()) {
                                    case "getStorageContents" -> emptyStorage;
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
                            case "hasPermission" -> {
                                String perm = a.length > 0 ? String.valueOf(a[0]) : "";
                                yield "fugu.raid.use".equals(perm);
                            }
                            case "getWorld" -> world;
                            case "getInventory" -> inv;
                            case "sendPluginMessage" -> {
                                if (a.length >= 3
                                        && RaidUiWireCodec.S2C_CHANNEL.equals(a[1])
                                        && a[2] instanceof byte[] bytes) {
                                    sentSnapshots
                                            .computeIfAbsent(uuid, k -> new ArrayList<>())
                                            .add(RaidUiWireCodec.decodeSnapshotS2C(bytes));
                                }
                                yield null;
                            }
                            default -> null;
                        });
    }
}
