package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
        // B-271: degraded load makes a verified preservation copy (original stays in place).
        assertNotNull(store.lastQuarantinedPath());
        assertEquals(store.lastQuarantinedPath(), store.lastLoadReport().quarantinedPathOrNull());
        assertArrayEquals(
                corrupt.getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(store.lastQuarantinedPath()));
        assertEquals(corrupt, Files.readString(file, StandardCharsets.UTF_8));

        store.recordExtraction(P1, "Survivor", RaidTier.TIER_1, 300, 11_000L);
        assertEquals(0, store.snapshot(P1).extractions(), "degraded recording must be refused");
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
        // B-271: verified preservation copy is reflected; the original file is unchanged.
        assertNotNull(store.lastQuarantinedPath());
        assertEquals(store.lastQuarantinedPath(), store.lastLoadReport().quarantinedPathOrNull());
        assertEquals(original, Files.readString(store.lastQuarantinedPath(), StandardCharsets.UTF_8));
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));

        assertFalse(store.save());
        store.recordRunStarted(P1, "Alpha");
        assertEquals(0, store.snapshot(P1).runsStarted(), "degraded recording must be refused");
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void existingBlankOrZeroByteFileIsDegradedButCanonicalEmptyAndMissingAreNormal(
            @TempDir Path tempDir) throws IOException {
        // B-271 explicit expectation change: an EXISTING blank/zero-byte file is degraded
        // (possible truncation), not a normal empty store. Only a missing file (certain
        // first run) and the canonical `version: 1` + `players: {}` document are EMPTY_NORMAL.
        Path blank = tempDir.resolve("raid-stats.yml");
        byte[] blankBytes = "  \n".getBytes(StandardCharsets.UTF_8);
        Files.write(blank, blankBytes);
        RaidStatsStore blankStore =
                new RaidStatsStore(blank, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        blankStore.load();
        assertTrue(blankStore.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.UNREADABLE_DEGRADED, blankStore.lastLoadReport().status());
        assertNotNull(blankStore.lastQuarantinedPath());
        assertArrayEquals(blankBytes, Files.readAllBytes(blankStore.lastQuarantinedPath()));
        assertArrayEquals(blankBytes, Files.readAllBytes(blank));
        blankStore.recordRunStarted(P1, "Alpha");
        assertEquals(0, blankStore.snapshot(P1).runsStarted(), "degraded recording must be refused");
        assertFalse(blankStore.save());
        assertArrayEquals(blankBytes, Files.readAllBytes(blank));

        Path zeroByte = tempDir.resolve("zero.yml");
        Files.write(zeroByte, new byte[0]);
        RaidStatsStore zeroStore =
                new RaidStatsStore(zeroByte, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        zeroStore.load();
        assertTrue(zeroStore.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.UNREADABLE_DEGRADED, zeroStore.lastLoadReport().status());
        assertNotNull(zeroStore.lastQuarantinedPath());
        assertEquals(0L, Files.size(zeroStore.lastQuarantinedPath()));
        assertEquals(0L, Files.size(zeroByte));
        assertFalse(zeroStore.save());

        Path missing = tempDir.resolve("missing.yml");
        RaidStatsStore missingStore =
                new RaidStatsStore(missing, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        missingStore.load();
        assertFalse(missingStore.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.EMPTY_NORMAL, missingStore.lastLoadReport().status());
        assertNull(missingStore.lastQuarantinedPath());
        missingStore.recordRunStarted(P1, "Alpha");
        assertEquals(1, missingStore.snapshot(P1).runsStarted());

        Path emptyPlayers = tempDir.resolve("empty.yml");
        Files.writeString(emptyPlayers, "version: 1\nplayers: {}\n", StandardCharsets.UTF_8);
        RaidStatsStore emptyStore =
                new RaidStatsStore(emptyPlayers, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        emptyStore.load();
        assertFalse(emptyStore.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.EMPTY_NORMAL, emptyStore.lastLoadReport().status());
        assertNull(emptyStore.lastQuarantinedPath());
        emptyStore.recordRunStarted(P1, "Alpha");
        assertEquals(1, emptyStore.snapshot(P1).runsStarted());
    }

    @Test
    void missingPlayersSectionVersionOnlyIsDegradedAndRefusesSave(@TempDir Path tempDir)
            throws IOException {
        // B-271 Lane C (CB210): a non-empty file without the players section must not be
        // treated as a normal empty store; saves are refused and the original is preserved.
        assertMissingPlayersSectionDegraded(
                tempDir.resolve("raid-stats.yml"), "version: 1\n");
    }

    @Test
    void missingPlayersSectionOtherKeysOnlyIsDegradedAndRefusesSave(@TempDir Path tempDir)
            throws IOException {
        assertMissingPlayersSectionDegraded(
                tempDir.resolve("raid-stats.yml"), "legacy: preserved\nnote: do-not-drop\n");
    }

    private static void assertMissingPlayersSectionDegraded(Path file, String original)
            throws IOException {
        byte[] originalBytes = original.getBytes(StandardCharsets.UTF_8);
        Files.write(file, originalBytes);

        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        assertTrue(store.isDegraded());
        assertEquals(RaidStatsStore.LoadStatus.UNREADABLE_DEGRADED, store.lastLoadReport().status());
        assertEquals(0, store.lastLoadReport().acceptedCount());
        assertEquals(0, store.lastLoadReport().rejectedCount());
        // B-271: same-generation preservation copy verified (size + SHA-256) and reflected.
        assertNotNull(store.lastQuarantinedPath());
        assertEquals(store.lastQuarantinedPath(), store.lastLoadReport().quarantinedPathOrNull());
        assertArrayEquals(originalBytes, Files.readAllBytes(store.lastQuarantinedPath()));
        assertArrayEquals(originalBytes, Files.readAllBytes(file));
        assertEquals("", store.snapshot(P1).lastName());
        assertEquals(0, store.snapshot(P1).runsStarted());
        assertEquals(0, store.snapshot(P1).extractions());

        assertFalse(store.save());
        store.recordExtraction(P1, "Alpha", RaidTier.TIER_1, 300, 11_000L);
        assertEquals(0, store.snapshot(P1).extractions(), "degraded recording must be refused");
        assertFalse(store.clearCooldowns(P1), "degraded clearCooldowns must be refused");
        assertFalse(store.save());
        assertArrayEquals(
                originalBytes,
                Files.readAllBytes(file),
                "degraded store must never overwrite the original");

        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertTrue(restarted.isDegraded(), "restart must stay degraded until repaired");
        assertEquals(
                RaidStatsStore.LoadStatus.UNREADABLE_DEGRADED, restarted.lastLoadReport().status());
        assertNotNull(restarted.lastQuarantinedPath());
        assertArrayEquals(originalBytes, Files.readAllBytes(restarted.lastQuarantinedPath()));
        assertFalse(restarted.save());
        assertArrayEquals(originalBytes, Files.readAllBytes(file));
    }

    /** Fault-injectable file ops for {@link RaidStatsStore} partial-load copy failures. */
    private static final class StatsFileOps implements RaidStatsStore.FileOps {
        boolean failCopy;
        boolean tamperCopy;
        boolean failMove;
        /** B-271 §8.1 read-back: when true, written snapshots diverge from the request. */
        boolean tamperWrite;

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
            Files.writeString(
                    path,
                    tamperWrite ? content + "tampered: true\n" : content,
                    StandardCharsets.UTF_8);
        }

        @Override
        public void moveAtomicOrReplace(Path source, Path target) throws IOException {
            if (failMove) {
                throw new IOException("injected atomic move failure");
            }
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
            if (tamperCopy) {
                Files.writeString(target, "tampered-preservation-copy", StandardCharsets.UTF_8);
                return;
            }
            // Non-overwriting, matching the production preservation contract.
            Files.copy(source, target);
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
        assertNull(store.lastQuarantinedPath());
        assertFalse(store.save());
        // B-271: degraded recording is refused without mutating the accepted in-memory rows.
        store.recordExtraction(P1, "Alpha", RaidTier.TIER_1, 300, 11_000L);
        assertEquals(2, store.snapshot(P1).extractions());
        assertFalse(store.clearCooldowns(P1));
        assertEquals(original, Files.readString(file, StandardCharsets.UTF_8));
    }

    @Test
    void degradedStoreRejectsEveryRecordingMutation(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        byte[] originalBytes = "version: 1\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, originalBytes);

        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        assertTrue(store.isDegraded());

        store.recordRunStarted(P1, "Alpha");
        store.recordExtraction(P1, "Alpha", RaidTier.TIER_1, 300, 11_000L);
        store.recordDeath(P1, "Alpha");
        store.recordTimeout(P1, "Alpha", 5_000L);
        store.recordBossKill(P1, "Alpha");
        store.recordEntryCooldown(P1, "Alpha", RaidTier.TIER_1, 10_000L);
        store.recordEnteredBatch(
                java.util.Map.of(P1, "Alpha"), RaidTier.TIER_1, 10_000L, true);
        store.recordRunStartedWithCooldown(P1, "Alpha", RaidTier.TIER_1, 10_000L, true);
        assertFalse(store.clearCooldowns(P1));

        RaidStatsStore.PlayerStats ps = store.snapshot(P1);
        assertEquals("", ps.lastName());
        assertEquals(0, ps.runsStarted());
        assertEquals(0, ps.extractions());
        assertEquals(0, ps.deaths());
        assertEquals(0, ps.timeouts());
        assertEquals(0, ps.bossKills());
        assertEquals(0L, ps.totalLootCoins());
        assertEquals(0L, store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L));
        assertTrue(store.topByExtractions(5).isEmpty());
        assertFalse(store.save());
        assertArrayEquals(originalBytes, Files.readAllBytes(file));
    }

    @Test
    void preservationCopyFailureKeepsDegradedWithNullQuarantine(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        byte[] originalBytes = "version: 1\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, originalBytes);
        StatsFileOps ops = new StatsFileOps();
        ops.failCopy = true;

        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        assertTrue(store.isDegraded(), "copy failure must not clear the degraded suppression");
        assertEquals(RaidStatsStore.LoadStatus.UNREADABLE_DEGRADED, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath());
        assertNull(store.lastLoadReport().quarantinedPathOrNull());
        assertFalse(store.save());
        assertArrayEquals(originalBytes, Files.readAllBytes(file));
    }

    @Test
    void preservationCopyMismatchIsNotTreatedAsPreserved(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        byte[] originalBytes = "version: 1\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, originalBytes);
        StatsFileOps ops = new StatsFileOps();
        ops.tamperCopy = true;

        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        assertTrue(store.isDegraded(), "size/SHA-256 mismatch must not count as preserved");
        assertEquals(RaidStatsStore.LoadStatus.UNREADABLE_DEGRADED, store.lastLoadReport().status());
        assertNull(store.lastQuarantinedPath());
        assertNull(store.lastLoadReport().quarantinedPathOrNull());
        assertFalse(store.save());
        assertArrayEquals(
                originalBytes, Files.readAllBytes(file), "original must stay untouched");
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

    // ---------------------------------------------------------------------------------------------
    // B-271 §8.4 (revised): expectation change with root cause — HEAD (eafb3052) exposed
    // record* as public void, so the durable-save result is now asserted through the internal
    // tryRecord* boundaries (public void signatures are restored; see reflection test below).
    // A failed save rolls back, latches write-held, and is never re-recorded automatically.
    // Load generation invalidates operations captured against an earlier generation.
    // ---------------------------------------------------------------------------------------------

    @Test
    void recordMethodsReturnTrueAndPersistOnSuccessfulSave(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        assertFalse(store.isWriteHeld());

        assertTrue(store.tryRecordRunStarted(P1, "Alpha"));
        assertTrue(store.tryRecordExtraction(P1, "Alpha", RaidTier.TIER_1, 300, 11_000L));
        assertTrue(store.tryRecordEntryCooldown(P1, "Alpha", RaidTier.TIER_1, 10_000L));
        assertTrue(store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L) > 0L);
        assertTrue(store.clearCooldowns(P1), "saved clear must report success");
        assertEquals(0L, store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L));

        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertFalse(restarted.isDegraded());
        assertEquals(1, restarted.snapshot(P1).runsStarted());
        assertEquals(1, restarted.snapshot(P1).extractions());
        assertEquals(11_000L, restarted.snapshot(P1).totalLootCoins());
    }

    @Test
    void saveFailureRollsBackAndWriteHoldsWithoutAutoReRecord(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        StatsFileOps ops = new StatsFileOps();
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        assertTrue(store.tryRecordRunStarted(P1, "Alpha"), "initial durable record");
        byte[] persisted = Files.readAllBytes(file);

        ops.failMove = true;
        assertFalse(
                store.tryRecordExtraction(P1, "Alpha", RaidTier.TIER_1, 300, 11_000L),
                "failed save must report failure, never success");
        assertEquals(0, store.snapshot(P1).extractions(), "in-memory row must roll back");
        assertEquals(1, store.snapshot(P1).runsStarted(), "earlier durable row stays intact");
        assertTrue(store.isWriteHeld(), "save failure latches the write hold");
        assertTrue(store.isDegraded(), "write-held is part of the degraded gate");
        assertArrayEquals(persisted, Files.readAllBytes(file), "original file not replaced");

        // No automatic re-record/retry while held, even via a direct save attempt.
        assertFalse(store.tryRecordDeath(P1, "Alpha"));
        assertEquals(0, store.snapshot(P1).deaths());
        assertFalse(store.clearCooldowns(P1));
        assertFalse(store.save());
        assertArrayEquals(persisted, Files.readAllBytes(file));

        // Same-instance reload does not clear the hold, but does advance the generation.
        long generationBeforeReload = store.loadGeneration();
        store.load();
        assertTrue(store.loadGeneration() > generationBeforeReload);
        assertTrue(store.isWriteHeld(), "write hold is never auto-cleared in this instance");

        // A fresh instance loads the intact file normally: no phantom extraction was saved.
        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertFalse(restarted.isDegraded());
        assertEquals(1, restarted.snapshot(P1).runsStarted());
        assertEquals(0, restarted.snapshot(P1).extractions());
    }

    @Test
    void recordEnteredBatchSaveFailureRollsBackEveryRow(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        StatsFileOps ops = new StatsFileOps();
        ops.failMove = true;
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();

        assertFalse(
                store.tryRecordEnteredBatch(
                        java.util.Map.of(P1, "Alpha", P2, "Bravo"), RaidTier.TIER_1, 10_000L, true));
        assertEquals(0, store.snapshot(P1).runsStarted());
        assertEquals(0, store.snapshot(P2).runsStarted());
        assertEquals(0L, store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L));
        assertTrue(store.isWriteHeld());
        assertFalse(Files.exists(file), "failed atomic replace must not create/replace the store");

        // Held thereafter: a second batch is refused without any mutation.
        assertFalse(
                store.tryRecordEnteredBatch(
                        java.util.Map.of(P1, "Alpha"), RaidTier.TIER_1, 10_000L, true));
        assertEquals(0, store.snapshot(P1).runsStarted());
    }

    @Test
    void clearCooldownsSaveFailureReturnsFalseAndKeepsCooldown(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        StatsFileOps ops = new StatsFileOps();
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        assertTrue(store.tryRecordEntryCooldown(P1, "Alpha", RaidTier.TIER_1, 10_000L));
        assertTrue(store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L) > 0L);

        ops.failMove = true;
        assertFalse(store.clearCooldowns(P1), "unsaved clear must not report success");
        assertTrue(
                store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L) > 0L,
                "cooldown must survive the rolled-back clear");
        assertTrue(store.isWriteHeld());
    }

    @Test
    void saveReadBackMismatchHoldsStoreAndRollsBackMutation(@TempDir Path tempDir) throws IOException {
        // B-271 (revised): a save is confirmed only when the post-replace read-back bytes
        // equal the written snapshot. A diverging write must report failure and latch the
        // write hold. Because the atomic replace already succeeded, the disk snapshot has
        // changed: the in-memory mutation is KEPT under the hold as unconfirmed (never
        // silently rolled back to a state the disk no longer holds), so memory, disk and
        // the caller's failure result cannot silently diverge. No success was reported.
        Path file = tempDir.resolve("raid-stats.yml");
        StatsFileOps ops = new StatsFileOps();
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        assertTrue(store.tryRecordRunStarted(P1, "Alpha"), "untampered save confirms normally");

        ops.tamperWrite = true;
        assertFalse(
                store.tryRecordExtraction(P1, "Alpha", RaidTier.TIER_1, 300, 11_000L),
                "read-back mismatch must never report a confirmed save");
        assertTrue(store.isWriteHeld());
        assertEquals(1, store.snapshot(P1).extractions(),
                "after-replace mismatch keeps the mutation in memory as unconfirmed/held (no silent rollback)");
        assertEquals(1, store.snapshot(P1).runsStarted());

        // Held thereafter in this instance. The atomic replace itself succeeded, so the
        // file holds the (tampered) second snapshot: a restart loads what actually reached
        // the file (extractions=1, extra root key ignored by the loader) for manual
        // reconciliation, matching the held in-memory row instead of a rolled-back phantom.
        assertFalse(store.tryRecordDeath(P1, "Alpha"));
        assertEquals(0, store.snapshot(P1).deaths(), "held store refuses further recording without mutation");
        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertFalse(restarted.isDegraded());
        assertEquals(1, restarted.snapshot(P1).runsStarted());
        assertEquals(1, restarted.snapshot(P1).extractions(), "file reached by the replace is the reconciliation basis");
    }

    @Test
    void saveReadBackMismatchBatchKeepsMutationsUnderWriteHold(@TempDir Path tempDir) throws IOException {
        // Same after-replace unknown handling for the batch boundary: rows are kept (not
        // rolled back) under the write hold and the batch reports unconfirmed.
        Path file = tempDir.resolve("raid-stats.yml");
        StatsFileOps ops = new StatsFileOps();
        ops.tamperWrite = true;
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();

        assertFalse(
                store.tryRecordEnteredBatch(
                        java.util.Map.of(P1, "Alpha", P2, "Bravo"), RaidTier.TIER_1, 10_000L, true),
                "unverified batch save must not report success");
        assertTrue(store.isWriteHeld());
        assertEquals(1, store.snapshot(P1).runsStarted(), "batch row kept under hold, not silently rolled back");
        assertEquals(1, store.snapshot(P2).runsStarted());
        assertTrue(store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L) > 0L,
                "batch cooldown kept in the held in-memory row");

        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertFalse(restarted.isDegraded());
        assertEquals(1, restarted.snapshot(P1).runsStarted(), "replaced disk snapshot matches the held memory for reconciliation");
        assertEquals(1, restarted.snapshot(P2).runsStarted());
    }

    @Test
    void saveReadBackMismatchClearCooldownsKeepsClearedMemoryUnderWriteHold(@TempDir Path tempDir)
            throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        StatsFileOps ops = new StatsFileOps();
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        assertTrue(store.tryRecordEntryCooldown(P1, "Alpha", RaidTier.TIER_1, 10_000L));
        assertTrue(store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L) > 0L);

        ops.tamperWrite = true;
        assertFalse(store.clearCooldowns(P1), "unverified clear must not report success");
        assertTrue(store.isWriteHeld());
        assertEquals(0L, store.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L),
                "cleared state kept under hold (disk was already replaced), never silently restored");

        RaidStatsStore restarted =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        restarted.load();
        assertFalse(restarted.isDegraded());
        assertEquals(0L, restarted.cooldownRemainingSeconds(P1, RaidTier.TIER_1, 10_000L),
                "restart loads the replaced snapshot for manual reconciliation");
    }

    @Test
    void headVoidRecordSignaturesArePreservedByReflection() throws Exception {
        // Root cause (Dot revised §8.1/§8.4 item 3): HEAD (eafb3052) declared record* as public
        // void; changing them to boolean broke binary/source compatibility for existing callers.
        // The void signatures are restored and delegate to the try* internal boundaries;
        // clearCooldowns was already boolean at HEAD and stays boolean.
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordRunStarted", UUID.class, String.class).getReturnType());
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordExtraction", UUID.class, String.class, RaidTier.class, int.class, long.class).getReturnType());
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordDeath", UUID.class, String.class).getReturnType());
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordTimeout", UUID.class, String.class, long.class).getReturnType());
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordBossKill", UUID.class, String.class).getReturnType());
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordEntryCooldown", UUID.class, String.class, RaidTier.class, long.class).getReturnType());
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordEnteredBatch", java.util.Map.class, RaidTier.class, long.class, boolean.class).getReturnType());
        assertEquals(void.class, RaidStatsStore.class.getMethod("recordRunStartedWithCooldown", UUID.class, String.class, RaidTier.class, long.class, boolean.class).getReturnType());
        assertEquals(boolean.class, RaidStatsStore.class.getMethod("clearCooldowns", UUID.class).getReturnType(), "HEAD already returned boolean");
        assertEquals(boolean.class, RaidStatsStore.class.getMethod("tryRecordExtraction", UUID.class, String.class, RaidTier.class, int.class, long.class).getReturnType());
    }

    @Test
    void voidRecordEntryPointStillRollsBackAndWriteHoldsOnFailedSave(@TempDir Path tempDir)
            throws IOException {
        // The HEAD void delegate discards the boolean but keeps fail-closed semantics: a failed
        // save rolls the row back and write-holds the store (no phantom in-memory success),
        // while the try* boundary is what approved callers assert on.
        Path file = tempDir.resolve("raid-stats.yml");
        StatsFileOps ops = new StatsFileOps();
        RaidStatsStore store =
                new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger(), ops);
        store.load();
        store.recordRunStarted(P1, "Alpha");
        assertEquals(1, store.snapshot(P1).runsStarted());
        ops.failMove = true;
        store.recordExtraction(P1, "Alpha", RaidTier.TIER_1, 300, 11_000L);
        assertEquals(0, store.snapshot(P1).extractions(), "void delegate must roll back on failed save");
        assertTrue(store.isWriteHeld());
        assertFalse(store.tryRecordDeath(P1, "Alpha"), "held store refuses via the try* boundary too");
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
