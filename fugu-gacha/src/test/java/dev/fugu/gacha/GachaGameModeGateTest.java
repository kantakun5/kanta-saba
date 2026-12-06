package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-133 wiring: coin pulls and common-ticket buys are survival / adventure only. */
final class GachaGameModeGateTest {
    private static final UUID TREASURY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @TempDir File tempDir;

    @Test
    void pullCommonRejectsCreativeBeforeCharging() {
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            Harness harness = harness(server, GameMode.CREATIVE, 100_000L);

            harness.service.pullCommon(harness.player.player);

            assertTrue(
                    harness.player.messages.contains(GachaPullService.GAME_MODE_REJECT_MESSAGE));
            assertEquals(0, harness.currency.holdCalls.size());
            assertEquals(100_000L, harness.currency.balance(harness.playerId));
        }
    }

    @Test
    void buyCommonTicketRejectsSpectatorAndStillRunsCallback() {
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            Harness harness = harness(server, GameMode.SPECTATOR, 100_000L);
            AtomicBoolean afterRan = new AtomicBoolean(false);

            harness.service.buyCommonTicket(harness.player.player, 1, () -> afterRan.set(true));

            assertTrue(
                    harness.player.messages.contains(GachaPullService.GAME_MODE_REJECT_MESSAGE));
            assertTrue(afterRan.get());
            assertEquals(0, harness.currency.holdCalls.size());
        }
    }

    @Test
    void survivalCoinPullStillCharges() {
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            Harness harness = harness(server, GameMode.SURVIVAL, 100_000L);

            harness.service.pullCommon(harness.player.player);

            assertEquals(1, harness.currency.holdCalls.size());
            assertEquals(90_000L, harness.currency.balance(harness.playerId));
        }
    }

    private Harness harness(
            GachaTestSupport.ServerHandle server, GameMode gameMode, long balanceMinor) {
        Logger logger = Logger.getLogger("b133-gamemode-" + gameMode.name());
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("currency-id", "fugu_coin");
        cfg.set("treasury-player-uuid", TREASURY.toString());
        cfg.set("currency-scale", 2);
        cfg.set("free-spin-chance-percent", 0.0);
        cfg.set("reel-gui-enabled", false);
        Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
        GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
        GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
        server.registerService(CurrencyService.class, currency, plugin);
        server.registerService(ControlPlaneService.class, control, plugin);

        UUID playerId = UUID.randomUUID();
        GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "Gate");
        player.gameMode = gameMode;
        server.registerPlayer(player.player);
        currency.setBalance(playerId, balanceMinor);
        currency.setBalance(TREASURY, 0L);

        GachaPullService service =
                new GachaPullService(
                        plugin,
                        new GachaPendingStore(
                                tempDir, logger, GachaTestSupport.stubItemCodec(), null),
                        new GachaTicketShopStore(tempDir, logger),
                        new GachaSessionStore(
                                tempDir,
                                logger,
                                s -> GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                                GachaTestSupport.stubItemCodec(),
                                null),
                        new GachaCompensationStore(tempDir, logger),
                        null,
                        (mat, ench, lv) ->
                                new GachaPrizePool.Prize(
                                        GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                                        "DIAMOND_SWORD",
                                        "sharpness",
                                        lv,
                                        "sharpness"),
                        GachaTestSupport::stubTicket);
        return new Harness(service, currency, player, playerId);
    }

    private record Harness(
            GachaPullService service,
            GachaTestSupport.TestCurrencyService currency,
            GachaTestSupport.TestPlayer player,
            UUID playerId) {}
}
