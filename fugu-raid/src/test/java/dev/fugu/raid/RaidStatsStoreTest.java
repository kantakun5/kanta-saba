package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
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
    void corruptStoreIsQuarantinedCleanly(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("raid-stats.yml");
        Files.writeString(file, ":::not_valid_yaml:::\n\t[unclosed_bracket", StandardCharsets.UTF_8);

        RaidStatsStore store = new RaidStatsStore(file, RaidLootTagVanillaTest.PaperRuntime.silentLogger());
        store.load();
        assertNotNull(store.lastQuarantinedPath());
        assertTrue(Files.exists(store.lastQuarantinedPath()));
        try (Stream<Path> files = Files.list(tempDir)) {
            assertTrue(files.anyMatch(p -> p.getFileName().toString().contains(".corrupt-")));
        }

        store.recordExtraction(P1, "Survivor", RaidTier.TIER_1, 300, 11_000L);
        assertTrue(Files.exists(file), "new clean store must save cleanly after quarantine");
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
