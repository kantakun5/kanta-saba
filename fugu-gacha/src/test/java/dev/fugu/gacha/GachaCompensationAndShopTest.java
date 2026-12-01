package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for P-007 (reroll stale refund durability) and P-013 (ticket shop save-fail & replay). */
final class GachaCompensationAndShopTest {
    private static final UUID TREASURY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @TempDir File tempDir;

    @Test
    void p007RerollStaleRefundPersistsAcrossCoreFailureAndRestartUntilConfirmedOk() {
        Logger logger = Logger.getLogger("p007-test");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "Alice");
            server.registerPlayer(player.player);

            GachaCompensationStore compStore = new GachaCompensationStore(tempDir, logger);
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
                            compStore,
                            null,
                            (mat, ench, lv) ->
                                    new GachaPrizePool.Prize(
                                            GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                                            "DIAMOND_SWORD",
                                            "sharpness",
                                            lv,
                                            "sharpness"),
                            GachaTestSupport::stubTicket);

            // Simulate Core failing transfer (offline / queue full) when stale reroll refund fires
            long refundAmount = 200_000L;
            OperationId opId = new OperationId("op-reroll-stale-1");
            currency.setBalance(TREASURY, 1_000_000L);
            currency.setBalance(playerId, 0L);
            currency.transferFailuresRemaining = 2;
            currency.transferFailCode = FuguErrorCode.QUEUE_FULL;

            service.refundReroll(currency, control.ctx, playerId, refundAmount, opId);

            // Failed transfer must NOT drop compensation; durable YAML keeps it
            assertEquals(1, compStore.allRefunds().size());
            assertEquals(0L, currency.balance(playerId));
            String expectedKey = "gacha-reroll-refund-" + opId.value();
            assertEquals(expectedKey, compStore.allRefunds().get(0).idempotencyKey());

            // Simulate server restart + Core still returning failure on first retry, then recovering
            GachaCompensationStore reloadedStore = new GachaCompensationStore(tempDir, logger);
            assertEquals(1, reloadedStore.allRefunds().size());
            GachaPullService restartedService =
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
                            reloadedStore,
                            null,
                            (mat, ench, lv) ->
                                    new GachaPrizePool.Prize(
                                            GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                                            "DIAMOND_SWORD",
                                            "sharpness",
                                            lv,
                                            "sharpness"),
                            GachaTestSupport::stubTicket);

            // Second failure still keeps compensation
            int ok1 = restartedService.retryPendingCompensations(currency, control.ctx).join();
            assertEquals(0, ok1);
            assertEquals(1, reloadedStore.allRefunds().size());
            assertEquals(0L, currency.balance(playerId));

            // Core recovers -> retry succeeds and clears durable store with exact same idem key
            int ok2 = restartedService.retryPendingCompensations(currency, control.ctx).join();
            assertEquals(1, ok2);
            assertEquals(0, reloadedStore.allRefunds().size());
            assertEquals(refundAmount, currency.balance(playerId));
            assertEquals(
                    3,
                    currency.transferCalls.stream()
                            .filter(req -> expectedKey.equals(req.idempotencyKey().value()))
                            .count());

            // Reload from disk confirms compensation is cleanly removed
            assertTrue(new GachaCompensationStore(tempDir, logger).allRefunds().isEmpty());
        }
    }

    @Test
    void p007RerollIntentRecoveryRefundsCommittedHoldAfterCrashBeforeSessionUpdate() {
        Logger logger = Logger.getLogger("p007-intent-test");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            currency.setBalance(playerId, 500_000L);
            currency.setBalance(TREASURY, 500_000L);

            // Simulate a reroll hold that was captured on Core right before crash (sessions.yml never got rerollUsed=true)
            currency.seedOpenHold("op-cap-crash", playerId, TREASURY, 150_000L, "gacha_reroll");
            currency.holds.get("op-cap-crash").status = "CAPTURED";

            GachaCompensationStore compStore = new GachaCompensationStore(tempDir, logger);
            assertTrue(
                    compStore.recordRerollIntent(
                            new GachaCompensationStore.RerollIntent(
                                    "op-cap-crash",
                                    playerId,
                                    150_000L,
                                    999L,
                                    "ITEM",
                                    "gacha-reroll-rel-1",
                                    "gacha-reroll-refund-op-cap-crash",
                                    System.currentTimeMillis())));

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

            service.retryPendingCompensations(currency, control.ctx).join();
            assertEquals(650_000L, currency.balance(playerId));
            assertTrue(service.compensations().allRerollIntents().isEmpty());
            assertTrue(service.compensations().allRefunds().isEmpty());
        }
    }

    @Test
    void p013ShopSaveFailureDoesNotDeliverTicketsAndEnqueuesCompensation() {
        Logger logger = Logger.getLogger("p013-savefail-test");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "Bob");
            server.registerPlayer(player.player);
            currency.setBalance(playerId, 100_000L);
            currency.setBalance(TREASURY, 100_000L);

            AtomicBoolean allowShopSave = new AtomicBoolean(false);
            GachaTicketShopStore shopStore =
                    new GachaTicketShopStore(tempDir, logger, allowShopSave::get);
            GachaCompensationStore compStore = new GachaCompensationStore(tempDir, logger);
            GachaPendingStore pendingStore =
                    new GachaPendingStore(
                            tempDir, logger, GachaTestSupport.stubItemCodec(), null);
            GachaPullService service =
                    new GachaPullService(
                            plugin,
                            pendingStore,
                            shopStore,
                            new GachaSessionStore(
                                    tempDir,
                                    logger,
                                    s -> GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                                    GachaTestSupport.stubItemCodec(),
                                    null),
                            compStore,
                            null,
                            (mat, ench, lv) ->
                                    new GachaPrizePool.Prize(
                                            GachaTestSupport.stubItem(Material.DIAMOND_SWORD, 1),
                                            "DIAMOND_SWORD",
                                            "sharpness",
                                            lv,
                                            "sharpness"),
                            GachaTestSupport::stubTicket);

            // Fail refund initially to verify compensation durability too
            currency.transferFailuresRemaining = 1;
            service.buyCommonTicket(player.player, 2);

            // Save failed -> NO tickets delivered, NO pending tickets, shop counter rolled back to 0!
            assertEquals(0, player.countMaterial(Material.PAPER));
            assertEquals(0, pendingStore.size(playerId));
            assertEquals(0, shopStore.boughtToday(playerId, GachaPullService.currentPeriodId()));
            assertEquals(1, compStore.allRefunds().size());
            assertEquals(20_000L, compStore.allRefunds().get(0).amountMinor());

            // Retry compensation -> player gets full 20,000 refund back (80,000 -> 100,000)
            service.retryPendingCompensations(currency, control.ctx).join();
            assertTrue(compStore.allRefunds().isEmpty());
            assertEquals(100_000L, currency.balance(playerId));
        }
    }

    @Test
    void p013ShopCaptureReplayPreventsDuplicateTicketDelivery() {
        Logger logger = Logger.getLogger("p013-replay-test");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "Carol");
            server.registerPlayer(player.player);
            currency.setBalance(playerId, 100_000L);
            currency.setBalance(TREASURY, 0L);

            GachaTicketShopStore shopStore = new GachaTicketShopStore(tempDir, logger);
            GachaPendingStore pendingStore =
                    new GachaPendingStore(
                            tempDir, logger, GachaTestSupport.stubItemCodec(), null);
            GachaPullService service =
                    new GachaPullService(
                            plugin,
                            pendingStore,
                            shopStore,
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

            // Force Core capture to report replay=true (e.g. replayed idem purchase)
            currency.forceCaptureReplay = true;
            service.buyCommonTicket(player.player, 1);

            assertEquals(0, player.countMaterial(Material.PAPER));
            assertEquals(0, pendingStore.size(playerId));
            assertFalse(
                    player.messages.stream().noneMatch(m -> m.contains("重複交付を防止")));
        }
    }

    @Test
    void p029ShopCrashBeforeSaveDataAndReplayRecoversWithoutDuplicate() {
        Logger logger = Logger.getLogger("p029-shop-recovery");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "ShopCrash");
            server.registerPlayer(player.player);
            currency.setBalance(playerId, 50_000L);
            currency.setBalance(TREASURY, 0L);

            GachaPendingStore pendingStore =
                    new GachaPendingStore(
                            tempDir, logger, GachaTestSupport.stubItemCodec(), null);
            GachaTicketShopStore shopStore = new GachaTicketShopStore(tempDir, logger);
            GachaPullService service =
                    new GachaPullService(
                            plugin,
                            pendingStore,
                            shopStore,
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

            // (a) Purchase captures & records counter + pending entry, then saveData() fails before crash.
            player.saveDataFail = true;
            service.buyCommonTicket(player.player, 1);
            assertEquals(1, shopStore.boughtToday(playerId, GachaPullService.currentPeriodId()));
            assertEquals(1, pendingStore.size(playerId));
            assertEquals(0, player.countMaterial(Material.PAPER));

            // Crash/restart -> reload stores & player, then claim delivers once with deterministic token in PDC.
            GachaTestSupport.TestPlayer restartedPlayer = player.simulateCrashRestart();
            server.registerPlayer(restartedPlayer.player);
            GachaPendingStore reloadedPending =
                    new GachaPendingStore(
                            tempDir, logger, GachaTestSupport.stubItemCodec(), null);
            GachaTicketShopStore reloadedShop = new GachaTicketShopStore(tempDir, logger);
            GachaPullService restartedService =
                    new GachaPullService(
                            plugin,
                            reloadedPending,
                            reloadedShop,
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

            assertEquals(1, restartedService.claimPending(restartedPlayer.player));
            assertEquals(1, restartedPlayer.countMaterial(Material.PAPER));
            assertEquals(0, reloadedPending.size(playerId));
            String firstOpId = currency.captureCalls.get(0).holdOperationId().value();
            assertTrue(GachaDeliveryMarker.hasToken(restartedPlayer.player, "ticket-shop:" + firstOpId));

            // (b) Counter+op saved on disk before pending enqueue, then Core replays purchase #2 -> delivers once; subsequent PDC-present replay delivers 0.
            String period = GachaPullService.currentPeriodId();
            String idem2 = "gacha-shop-" + playerId + "-" + period + "-2";
            OperationId op2 = new OperationId("op-shop-replay-2");
            currency.seedOpenHold(op2.value(), playerId, TREASURY, 10_000L, "gacha_ticket_shop");
            currency.holds.get(op2.value()).status = "CAPTURED";
            currency.holds.get(op2.value()).settlementIdem = "gacha-shop-cap-" + idem2;
            currency.idemResults.put("hold:" + idem2, CurrencyService.PostingResult.held(op2, false));
            assertTrue(reloadedShop.recordPurchaseAtomic(playerId, period, 0, op2.value()));

            // First replay with missing PDC token but recorded op -> enqueues & delivers 1 ticket.
            restartedService.buyCommonTicket(restartedPlayer.player, 1);
            assertEquals(2, restartedPlayer.countMaterial(Material.PAPER));
            assertTrue(GachaDeliveryMarker.hasToken(restartedPlayer.player, "ticket-shop:" + op2.value()));

            // Second replay with PDC token already present -> skips cleanly with 0 duplicates.
            restartedService.buyCommonTicket(restartedPlayer.player, 1);
            assertEquals(2, restartedPlayer.countMaterial(Material.PAPER));
        }
    }

    @Test
    void p029DeliverOrPendingSaveDataFailureRollsBackAndRecoversOnRetry() {
        Logger logger = Logger.getLogger("p029-direct-savefail");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "DirectSave");
            server.registerPlayer(player.player);

            GachaPendingStore pendingStore =
                    new GachaPendingStore(
                            tempDir, logger, GachaTestSupport.stubItemCodec(), null);
            GachaPullService service =
                    new GachaPullService(
                            plugin,
                            pendingStore,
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

            player.saveDataFail = true;
            service.deliverOrPending(
                    player.player, GachaTestSupport.stubTicket(GachaTicketItems.Rarity.COMMON, 1));

            // saveData() failed -> inventory rolled back to 0 PAPER, safely stored in pending-prizes.yml.
            assertEquals(0, player.countMaterial(Material.PAPER));
            assertEquals(1, pendingStore.size(playerId));

            // Crash & restart -> saveData recovers -> /gacha claim delivers once with PDC persistence.
            GachaTestSupport.TestPlayer restartedPlayer = player.simulateCrashRestart();
            server.registerPlayer(restartedPlayer.player);
            GachaPendingStore reloadedPending =
                    new GachaPendingStore(
                            tempDir, logger, GachaTestSupport.stubItemCodec(), null);
            GachaPullService restartedService =
                    new GachaPullService(
                            plugin,
                            reloadedPending,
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

            assertEquals(1, restartedService.claimPending(restartedPlayer.player));
            assertEquals(1, restartedPlayer.countMaterial(Material.PAPER));
            assertEquals(0, reloadedPending.size(playerId));
        }
    }

    private static YamlConfiguration baseConfig() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("currency-id", "fugu_coin");
        cfg.set("treasury-player-uuid", TREASURY.toString());
        cfg.set("currency-scale", 2);
        cfg.set("free-spin-chance-percent", 0.0);
        cfg.set("reel-gui-enabled", false);
        return cfg;
    }
}
