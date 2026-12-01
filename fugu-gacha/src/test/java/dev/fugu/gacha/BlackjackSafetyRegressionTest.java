package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import java.io.File;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for BUG-002 & P-024 (Blackjack concurrency lock & real settlement failure chain). */
final class BlackjackSafetyRegressionTest {
    private static final UUID TREASURY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @TempDir File tempDir;

    @Test
    void uniqueIdemKeysNeverCollideInSameMillisecond() {
        UUID playerId = UUID.randomUUID();
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            keys.add(BlackjackService.uniqueIdemKey("bj-deal", playerId));
        }
        assertEquals(1000, keys.size());
    }

    @Test
    void requireOkRejectsNullAndNonOkErrorCodes() {
        CurrencyService.PostingResult ok =
                new CurrencyService.PostingResult(
                        FuguErrorCode.OK,
                        Optional.of(new OperationId("op-1")),
                        Optional.empty(),
                        false);
        assertDoesNotThrow(() -> BlackjackService.requireOk(ok, "release"));

        CurrencyService.PostingResult failed =
                new CurrencyService.PostingResult(
                        FuguErrorCode.INTERNAL, Optional.empty(), Optional.empty(), false);
        assertThrows(
                IllegalStateException.class, () -> BlackjackService.requireOk(failed, "release"));
        assertThrows(
                IllegalStateException.class, () -> BlackjackService.requireOk(null, "capture"));
    }

    @Test
    void concurrentSecondDealIsRejectedWhileFirstDealHoldIsInFlight() {
        Logger logger = Logger.getLogger("bj-concurrent-deal");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = bjConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
            CasinoWagerGate gate = testGate(book);
            BlackjackService bj = new BlackjackService(plugin, gate);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "BjPlayer");
            server.registerPlayer(player.player);

            CompletableFuture<CurrencyService.PostingResult> pendingHold = new CompletableFuture<>();
            currency.holdOverride = () -> pendingHold;

            bj.deal(player.player, "10.00");
            assertEquals(1, currency.holdCalls.size());

            // 2nd concurrent deal while 1st hold is still in-flight MUST be rejected immediately
            bj.deal(player.player, "10.00");
            assertEquals(1, currency.holdCalls.size());
            assertTrue(player.messages.stream().anyMatch(m -> m.contains("BJ 開始処理中です")));
            assertEquals(1_000L, book.wagered(playerId.toString(), gate.quote(playerId).dayKey()));

            // Complete 1st hold -> single session established & persisted (or immediately settled on natural BJ)
            currency.holdOverride = null;
            currency.seedOpenHold("bj-hold-1", playerId, TREASURY, 1_000L, "blackjack");
            pendingHold.complete(CurrencyService.PostingResult.held(new OperationId("bj-hold-1"), false));
            assertTrue(
                    bj.store().get(playerId) != null
                            || !currency.releaseCalls.isEmpty()
                            || !currency.captureCalls.isEmpty());
        }
    }

    @Test
    void settlementFailureStopsPayoutTransferWhenReleaseFailsAndRetainsSettlingOnTransferFailure() {
        Logger logger = Logger.getLogger("bj-settle-fail");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = bjConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
            CasinoWagerGate gate = testGate(book);
            BlackjackService bj = new BlackjackService(plugin, gate);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "BjWinner");
            server.registerPlayer(player.player);
            currency.setBalance(TREASURY, 100_000L);

            // 1) Release failure must NOT invoke win transferAsync at all
            OperationId hold1 = new OperationId("bj-op-relfail");
            currency.seedOpenHold(hold1.value(), playerId, TREASURY, 1_000L, "blackjack");
            currency.releaseFailuresRemaining = 1;
            currency.releaseFailCode = FuguErrorCode.INTERNAL;

            BlackjackService.Session s1 =
                    new BlackjackService.Session(
                            playerId,
                            1_000L,
                            hold1,
                            List.of(),
                            List.of(
                                    new BlackjackMath.Card(10, BlackjackMath.Suit.S),
                                    new BlackjackMath.Card(10, BlackjackMath.Suit.H)),
                            List.of(
                                    new BlackjackMath.Card(10, BlackjackMath.Suit.D),
                                    new BlackjackMath.Card(8, BlackjackMath.Suit.C)),
                            1L);
            bj.finish(
                    player.player,
                    new BlackjackService.ActiveEconomy(currency, control.ctx),
                    s1,
                    BlackjackMath.Outcome.PLAYER_WIN);

            assertTrue(currency.transferCalls.isEmpty());
            assertEquals(0L, currency.balance(playerId));
            assertFalse(player.messages.stream().anyMatch(m -> m.contains("受け取り +")));
            assertTrue(player.messages.stream().anyMatch(m -> m.contains("精算エラー")));
            assertNotNull(bj.store().get(playerId));
            assertTrue(bj.store().get(playerId).settling());

            // 2) Transfer failure after release succeeds: keeps SETTLING with stakeHoldDone=true, winTransferDone=false, no payout message
            player.messages.clear();
            currency.transferFailuresRemaining = 1;
            currency.transferFailCode = FuguErrorCode.QUEUE_FULL;
            assertEquals(0, bj.retryPendingSettlements(currency, control.ctx).join());
            assertEquals("RELEASED", currency.holds.get(hold1.value()).status);
            assertEquals(1_000L, currency.balance(playerId)); // only stake returned, profit not yet paid
            assertFalse(player.messages.stream().anyMatch(m -> m.contains("受け取り +")));
            BlackjackSessionStore.StoredSession stored = bj.store().get(playerId);
            assertNotNull(stored);
            assertTrue(stored.stakeHoldDone());
            assertFalse(stored.winTransferDone());

            // 3) Retry succeeds -> profit paid, store cleared
            assertEquals(1, bj.retryPendingSettlements(currency, control.ctx).join());
            assertEquals(2_000L, currency.balance(playerId));
            assertTrue(bj.store().all().isEmpty());
        }
    }

    private static YamlConfiguration bjConfig() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("currency-id", "fugu_coin");
        cfg.set("treasury-player-uuid", TREASURY.toString());
        cfg.set("currency-scale", 2);
        cfg.set("blackjack-enabled", true);
        return cfg;
    }

    private static CasinoWagerGate testGate(CasinoWagerBook book) {
        return new CasinoWagerGate(
                book,
                new CasinoWagerGate.JobsGrossSource() {
                    @Override
                    public String dayKey(Instant instant) {
                        return CasinoDay.dayKey(instant);
                    }

                    @Override
                    public long grossMinor(String playerId, String dayKey) {
                        return 0L;
                    }
                },
                new CasinoWagerGate.LimitSettings() {
                    @Override
                    public long minCoins() {
                        return 1000L;
                    }

                    @Override
                    public int scale() {
                        return 2;
                    }

                    @Override
                    public double jobsRatio() {
                        return 1.0;
                    }
                },
                Instant::now);
    }
}
