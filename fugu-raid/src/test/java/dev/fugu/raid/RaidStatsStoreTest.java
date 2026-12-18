package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for Wave 4A {@link RaidRank}, {@link RaidStatsStore}, and {@link RaidStatsGui}. */
final class RaidStatsStoreTest {
    private static final UUID P1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID P2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID P3 = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final UUID P4 = UUID.fromString("00000000-0000-0000-0000-000000000004");
    private static final UUID P5 = UUID.fromString("00000000-0000-0000-0000-000000000005");
    private static final UUID P6 = UUID.fromString("00000000-0000-0000-0000-000000000006");

    @BeforeAll
    static void bootstrapPaperRuntime() {
        RaidLootTagVanillaTest.PaperRuntime.ensureInitialized();
    }

    @Test
    void rankEvaluationTransitionsAcrossAllTiers() {
        assertEquals(RaidRank.APPRENTICE, RaidRank.evaluate(0, 0, 0L));
        assertEquals(RaidRank.VETERAN, RaidRank.evaluate(5, 0, 0L));
        assertEquals(RaidRank.ABYSS_STRIDER, RaidRank.evaluate(15, 0, 0L));
        assertEquals(RaidRank.ABYSS_STRIDER, RaidRank.evaluate(2, 3, 0L));
        assertEquals(RaidRank.FORGE_CONQUEROR, RaidRank.evaluate(30, 10, 0L));
        assertEquals(RaidRank.FORGE_CONQUEROR, RaidRank.evaluate(30, 0, 1_000_000L));
        assertEquals(RaidRank.ABYSS_STRIDER, RaidRank.evaluate(30, 0, 0L), "30 extracts without kills or coins stays ABYSS_STRIDER");
    }

    @Test
    void atomicSaveReloadPreservesStatsRankingsAndCooldowns(@TempDir Path tempDir) {
        Path file = tempDir.resolve("raid-stats.yml");
        RaidStatsStore store = new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());

        store.recordRunStarted(P1, "Alpha");
        store.recordExtraction(P1, "Alpha", RaidTier.TIER_1, 420, 14_500L);
        store.recordExtraction(P1, "Alpha", RaidTier.TIER_1, 310, 12_000L);
        store.recordBossKill(P1, "Alpha");
        store.recordDeath(P1, "Alpha");
        store.recordTimeout(P1, "Alpha", 2_500L);
        store.recordEntryCooldown(P1, "Alpha", RaidTier.TIER_2, 10_000L);

        List<UUID> others = List.of(P2, P3, P4, P5, P6);
        for (int i = 0; i < others.size(); i++) {
            UUID id = others.get(i);
            String name = "Player" + (i + 2);
            for (int e = 0; e <= i; e++) {
                store.recordExtraction(id, name, RaidTier.TIER_3, 900 - i * 40, 20_000L * (i + 1));
            }
            store.recordBossKill(id, name);
        }

        RaidStatsStore reloaded = new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        reloaded.load();
        assertFalse(reloaded.isDegraded());

        RaidStatsStore.PlayerStats alpha = reloaded.snapshot(P1);
        assertEquals("Alpha", alpha.lastName());
        assertEquals(1, alpha.runsStarted());
        assertEquals(2, alpha.extractions());
        assertEquals(1, alpha.deaths());
        assertEquals(1, alpha.timeouts());
        assertEquals(1, alpha.bossKills());
        assertEquals(29_000L, alpha.totalLootCoins());
        assertEquals(14_500L, alpha.bestRunCoins());
        assertEquals(310, alpha.fastestClearSec(RaidTier.TIER_1));
        assertEquals(0, alpha.fastestClearSec(RaidTier.TIER_2));
        assertEquals(RaidTier.TIER_2.cooldownSeconds(), reloaded.cooldownRemainingSeconds(P1, RaidTier.TIER_2, 10_000L));
        assertEquals(P1, reloaded.findUuidByLastName("alpha"));

        List<RaidStatsStore.RankingEntry> topExtracts = reloaded.topByExtractions(5);
        assertEquals(5, topExtracts.size());
        assertEquals(P6, topExtracts.get(0).playerId());
        assertEquals(P6, reloaded.topByBestRunCoins(5).get(0).playerId());
    }

    @Test
    void syntaxCorruptStoreIsDegradedAndRefusesSaveUntilRepaired(@TempDir Path tempDir)
            throws IOException {
        // B-230 §3.3: parse failure is "original unreadable" - degraded, original left in
        // place, and auto-save (including record* saves) is refused.
        Path file = tempDir.resolve("raid-stats.yml");
        String corrupt = ":::not_valid_yaml:::\n\t[unclosed_bracket";
        Files.writeString(file, corrupt, StandardCharsets.UTF_8);

        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        assertTrue(store.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.UNREADABLE_DEGRADED, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath());
        assertEquals(corrupt, Files.readString(file, StandardCharsets.UTF_8));

        store.recordExtraction(P1, "Survivor", RaidTier.TIER_1, 300, 11_000L);
        assertEquals(
                corrupt,
                Files.readString(file, StandardCharsets.UTF_8),
                "degraded store must never overwrite the original");

        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertTrue(restarted.isDegraded(), "restart must stay degraded until repaired");
        assertEquals(corrupt, Files.readString(file, StandardCharsets.UTF_8));
    }

    private static String mixedStatsYaml() {
        return """
                version: 1
                players:
                  %s:
                    name: Alpha
                    runsStarted: 3
                    extractions: 2
                    totalLootCoins: 29000
                  not-a-uuid:
                    name: Bad
                    runsStarted: 1
                  %s:
                    name: Beta
                    runsStarted: "not-a-number"
                    extractions: 7
                """.formatted(P1, P2);
    }

    @Test
    void mixedRowsKeepValidStatsAndPreserveOriginalCopy(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        String original = mixedStatsYaml();
        Files.writeString(file, original, StandardCharsets.UTF_8);

        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();

        assertFalse(store.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.PARTIAL_REJECTED, store.lastLoadReport().status());
        assertEquals(1, store.lastLoadReport().acceptedCount());
        assertEquals(2, store.lastLoadReport().rejectedCount());
        RaidStatsStore.PlayerStats alpha = store.snapshot(P1);
        assertEquals("Alpha", alpha.lastName());
        assertEquals(3, alpha.runsStarted());
        assertEquals(2, alpha.extractions());
        assertEquals(29_000L, alpha.totalLootCoins());
        assertEquals(0, store.snapshot(P2).runsStarted(), "malformed row must be isolated");

        assertNotNull(store.lastQuarantinedPath());
        assertEquals(
                original,
                Files.readString(store.lastQuarantinedPath(), StandardCharsets.UTF_8),
                "original bytes are preserved before any save replaces the file");

        assertTrue(store.save());
        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertEquals(RaidStatsStore.LoadStatus.OK, restarted.lastLoadReport().status());
        assertEquals("Alpha", restarted.snapshot(P1).lastName());
    }

    @Test
    void allRowsRejectedIsDegradedAndUntouched(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        String original = "version: 1\nplayers:\n  not-a-uuid:\n    name: Bad\n    runsStarted: 1\n";
        Files.writeString(file, original, StandardCharsets.UTF_8);

        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        assertTrue(store.isDegraded());
        assertEquals(
                RaidStatsStore.LoadStatus.ALL_REJECTED_DEGRADED, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath());
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));

        assertFalse(store.save());
        store.recordRunStarted(P1, "Alpha");
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void blankAndEmptyPlayersAreNormalEmpty(@TempDir Path tempDir) throws IOException {
        Path blank = tempDir.resolve("raid-stats.yml");
        Files.writeString(blank, "  \n", StandardCharsets.UTF_8);
        RaidStatsStore blankStore =
                new RaidStatsStore(blank, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        blankStore.load();
        assertFalse(blankStore.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.EMPTY_NORMAL, blankStore.lastLoadReport().status());
        blankStore.recordRunStarted(P1, "Alpha");
        assertEquals(1, blankStore.snapshot(P1).runsStarted());

        Path emptyPlayers = tempDir.resolve("empty.yml");
        Files.writeString(emptyPlayers, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
        RaidStatsStore emptyStore =
                new RaidStatsStore(emptyPlayers, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        emptyStore.load();
        assertFalse(emptyStore.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.EMPTY_NORMAL, emptyStore.lastLoadReport().status());
    }

    /** Fault-injectable file ops for {@link RaidStatsStore} partial-load copy failures. */
    private static final class StatsFileOps implements RaidStatsStore.FileOps {
        boolean failCopy;

        @Override
        public boolean exists(Path path) {
            return Files.exists(path);
        }

        @Override
        public String readString(Path path) throws IOException {
            return Files.readString(path, StandardCharsets.UTF_8);
        }

        @Override
        public void writeString(Path path, String content) throws IOException {
            Files.writeString(path, content, StandardCharsets.UTF_8);
        }

        @Override
        public void moveAtomicOrReplace(Path source, Path target) throws IOException {
            Files.move(
                    source,
                    target,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        }

        @Override
        public void createDirectories(Path dir) throws IOException {
            Files.createDirectories(dir);
        }

        @Override
        public void copy(Path source, Path target) throws IOException {
            if (failCopy) {
                throw new IOException("injected copy failure");
            }
            Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Test
    void partialLoadCopyFailureKeepsRowsInMemoryButRefusesSaves(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        String original = mixedStatsYaml();
        Files.writeString(file, original, StandardCharsets.UTF_8);
        StatsFileOps ops = new StatsFileOps();
        ops.failCopy = true;

        RaidStatsStore store =
                new RaidStatsStore(
                        file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        assertEquals("Alpha", store.snapshot(P1).lastName(), "valid rows remain in memory");
        assertTrue(store.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.PARTIAL_REJECTED, store.lastLoadReport().status());
        assertNull(store.lastLoadReport().quarantinedPathOrNull());
        assertFalse(store.save());
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void statsGuiAndLobbyGuiWave4SlotsRenderWithoutItalics(@TempDir Path tempDir) {
        Server prev = BukkitServerTestSupport.install(RaidLootTagVanillaTest.PaperRuntime.defaultServer());
        RaidStatsStore store =
                new RaidStatsStore(
                        tempDir.resolve("raid-stats.yml"),
                        RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.recordExtraction(P1, "FuguAce", RaidTier.TIER_1, 250, 12_000L);
        store.recordEntryCooldown(P1, "FuguAce", RaidTier.TIER_1, System.currentTimeMillis());

        RaidStatsGui statsGui = new RaidStatsGui(store);
        RaidStatsHolder statsHolder = new RaidStatsHolder(P1);
        ItemStack[] statsContents = new ItemStack[RaidStatsGui.GUI_SIZE];
        Inventory statsInv = arrayInventory(statsHolder, statsContents);
        statsGui.populateInventory(P1, statsInv);

        assertEquals(Material.PLAYER_HEAD, statsContents[RaidStatsGui.SLOT_PERSONAL].getType());
        assertEquals("lobby:open", RaidLobbyGui.readAction(statsContents[RaidStatsGui.SLOT_BACK_LOBBY]));
        assertEquals("close", RaidLobbyGui.readAction(statsContents[RaidStatsGui.SLOT_CLOSE]));
        assertEquals(
                "ふぐレイド 戦績・ランキング",
                PlainTextComponentSerializer.plainText().serialize(RaidStatsGui.TITLE));

        JavaPlugin plugin =
                TestPluginSupport.plugin(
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
                                    (p, k, b, c) ->
                                            RaidMailboxFallback.DeliveryOutcome.CORE_UNAVAILABLE),
                            new RaidRecoveryStore(
                                    tempDir.resolve("pending.yml"),
                                    RaidLootTagVanillaTest.PaperRuntime.silentLogger()));
            RaidLobbyService lobbyService = new RaidLobbyService();
            RaidLobbyGui lobbyGui = new RaidLobbyGui(lobbyService, runService);
            lobbyGui.bindWave4Services(store, null);

            RaidLobbyHolder lobbyHolder = new RaidLobbyHolder(P1);
            ItemStack[] lobbyContents = new ItemStack[RaidLobbyGui.GUI_SIZE];
            lobbyGui.populateInventory(P1, arrayInventory(lobbyHolder, lobbyContents));
            assertEquals("stats:open", RaidLobbyGui.readAction(lobbyContents[RaidLobbyGui.SLOT_STATS_PREVIEW]));
            assertEquals("raid:sell_artifacts", RaidLobbyGui.readAction(lobbyContents[RaidLobbyGui.SLOT_SELL_ARTIFACTS]));
            assertNotNull(lobbyContents[RaidLobbyGui.SLOT_TIER_1].getItemMeta().lore());
        } finally {
            worldService.shutdown();
            BukkitServerTestSupport.restore(prev);
        }
    }

    private static Inventory arrayInventory(InventoryHolder holder, ItemStack[] contents) {
        return BukkitServerTestSupport.proxy(
                Inventory.class,
                (m, a) ->
                        switch (m.getName()) {
                            case "getHolder" -> holder;
                            case "getSize" -> contents.length;
                            case "getItem" -> contents[(Integer) a[0]];
                            case "setItem" -> {
                                contents[(Integer) a[0]] = (ItemStack) a[1];
                                yield null;
                            }
                            default -> null;
                        });
    }
}
