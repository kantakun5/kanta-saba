package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.OperationId;
import java.io.File;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for P-008 (unlimited durable slot payout retry) & P-009 (BJ/CF/Slot persistence & all-reason orphan recovery). */
final class CasinoHoldRecoveryTest {
    private static final UUID TREASURY = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @TempDir File tempDir;

    @Test
    void p008SlotWinTransferExceedingThreeFailuresPersistsAcrossRestartAndPaysOnceWithSameIdemKey() {
        Logger logger = Logger.getLogger("p008-test");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            currency.setBalance(TREASURY, 1_000_000L);
            currency.setBalance(playerId, 0L);

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
            CasinoWagerGate gate = testGate(book);
            SlotService slot = new SlotService(plugin, null, null, gate);

            // Fail 5 consecutive transfer attempts (exceeds old 3-attempt cap!)
            currency.transferFailuresRemaining = 5;
            currency.transferFailCode = FuguErrorCode.QUEUE_FULL;
            OperationId holdOp = new OperationId("slot-hold-win-1");
            long extraPay = 9_000L;

            slot.retryWinTransfer(
                    new SlotService.ActiveEconomy(currency, control.ctx), playerId, holdOp, extraPay);
            assertEquals(1, slot.store().allPayouts().size());
            assertEquals(0L, currency.balance(playerId));

            // 3 more failures still leave payout persisted
            for (int i = 0; i < 3; i++) {
                assertEquals(0, slot.retryPendingSpinsAndPayouts(currency, control.ctx).join());
            }
            assertEquals(1, slot.store().allPayouts().size());
            assertEquals(0L, currency.balance(playerId));

            // Simulate server restart: reload SlotService from disk; 5th failure happens, then 6th succeeds
            SlotService restarted = new SlotService(plugin, null, null, gate);
            assertEquals(1, restarted.store().allPayouts().size());
            assertEquals(0, restarted.retryPendingSpinsAndPayouts(currency, control.ctx).join());
            assertEquals(1, restarted.store().allPayouts().size());

            // 6th attempt succeeds!
            assertEquals(1, restarted.retryPendingSpinsAndPayouts(currency, control.ctx).join());
            assertTrue(restarted.store().allPayouts().isEmpty());
            assertEquals(extraPay, currency.balance(playerId));

            String expectedKey = SlotService.payoutIdemKey(playerId, holdOp);
            assertEquals(
                    6,
                    currency.transferCalls.stream()
                            .filter(req -> expectedKey.equals(req.idempotencyKey().value()))
                            .count());
        }
    }

    @Test
    void p009OrphanRecoveryCoversAllFiveReasonsWithoutTouchingTrackedSessions() {
        Logger logger = Logger.getLogger("p009-all-reasons");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            UUID otherId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "PlayerA");
            server.registerPlayer(player.player);

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
            CasinoWagerGate gate = testGate(book);
            BlackjackService bj = new BlackjackService(plugin, gate);
            CoinflipService cf = new CoinflipService(plugin, gate);
            SlotService slot = new SlotService(plugin, null, null, gate);

            // Seed 5 untracked orphan holds across ALL 5 casino reasons + 1 unrelated hold + 1 tracked BJ hold
            currency.seedOpenHold("orphan-slot", playerId, TREASURY, 1_000L, "slot");
            currency.seedOpenHold("orphan-bj", playerId, TREASURY, 2_000L, "blackjack");
            currency.seedOpenHold("orphan-bj-ins", playerId, TREASURY, 1_000L, "blackjack_insurance");
            currency.seedOpenHold("orphan-bj-dbl", playerId, TREASURY, 2_000L, "blackjack_double");
            currency.seedOpenHold("orphan-cf", playerId, otherId, 3_000L, "coinflip");
            currency.seedOpenHold("unrelated-hold", playerId, TREASURY, 500L, "sign_shop");
            currency.seedOpenHold("tracked-bj-hold", playerId, TREASURY, 4_000L, "blackjack");

            // Track "tracked-bj-hold" in BlackjackSessionStore
            assertTrue(
                    bj.store()
                            .put(
                                    new BlackjackSessionStore.StoredSession(
                                            playerId,
                                            4_000L,
                                            "tracked-bj-hold",
                                            null,
                                            null,
                                            0L,
                                            List.of(new BlackjackMath.Card(10, BlackjackMath.Suit.S)),
                                            List.of(new BlackjackMath.Card(10, BlackjackMath.Suit.H)),
                                            List.of(new BlackjackMath.Card(9, BlackjackMath.Suit.D)),
                                            false,
                                            true,
                                            false,
                                            false,
                                            null,
                                            false,
                                            false,
                                            false,
                                            false,
                                            false,
                                            1L)));

            // Attach orphan-bj in wager book to verify voidHold returns daily budget
            CasinoWagerGate.Attempt wager = gate.begin(playerId, 2_000L);
            assertTrue(wager.accepted());
            gate.attach(wager, "orphan-bj");
            assertEquals(2_000L, book.wagered(playerId.toString(), gate.quote(playerId).dayKey()));

            CasinoHoldRecovery recovery =
                    new CasinoHoldRecovery(
                            plugin,
                            gate,
                            2,
                            opId ->
                                    slot.isTrackedHold(opId)
                                            || bj.isTrackedHold(opId)
                                            || cf.isTrackedHold(opId));

            int released = recovery.recoverPlayerOrphans(playerId, currency, control.ctx).join();
            assertEquals(5, released);
            assertEquals(9_000L, currency.balance(playerId)); // 1000+2000+1000+2000+3000
            assertEquals("HELD", currency.holds.get("tracked-bj-hold").status);
            assertEquals("HELD", currency.holds.get("unrelated-hold").status);
            assertEquals(0L, book.wagered(playerId.toString(), gate.quote(playerId).dayKey()));
        }
    }

    @Test
    void p009BlackjackAndCoinflipWriteAheadSettlingRecoversAfterCrash() {
        Logger logger = Logger.getLogger("p009-bj-cf-recover");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID p1 = UUID.randomUUID();
            UUID p2 = UUID.randomUUID();
            currency.setBalance(TREASURY, 100_000L);

            // Seed BJ SETTLING session (player won with double + insurance loss, stake already released before crash, double release & win transfer still pending)
            currency.seedOpenHold("bj-stake-1", p1, TREASURY, 1_000L, "blackjack");
            currency.holds.get("bj-stake-1").status = "RELEASED";
            currency.holds.get("bj-stake-1").settlementIdem = "bj-rel-bj-stake-1";
            currency.seedOpenHold("bj-dbl-1", p1, TREASURY, 1_000L, "blackjack_double");
            currency.seedOpenHold("bj-ins-1", p1, TREASURY, 500L, "blackjack_insurance");

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
            CasinoWagerGate gate = testGate(book);
            BlackjackSessionStore bjStore = new BlackjackSessionStore(tempDir, logger);
            assertTrue(
                    bjStore.put(
                            new BlackjackSessionStore.StoredSession(
                                    p1,
                                    1_000L,
                                    "bj-stake-1",
                                    "bj-dbl-1",
                                    "bj-ins-1",
                                    500L,
                                    List.of(),
                                    List.of(
                                            new BlackjackMath.Card(10, BlackjackMath.Suit.S),
                                            new BlackjackMath.Card(10, BlackjackMath.Suit.H)),
                                    List.of(
                                            new BlackjackMath.Card(10, BlackjackMath.Suit.D),
                                            new BlackjackMath.Card(8, BlackjackMath.Suit.C)),
                                    true,
                                    false,
                                    false,
                                    true,
                                    BlackjackMath.Outcome.PLAYER_WIN,
                                    true,
                                    false,
                                    false,
                                    false,
                                    false,
                                    100L)));

            // Seed Coinflip pending settlement (challenger won; capture already done before crash, release still pending)
            currency.seedOpenHold("cf-c-1", p1, p2, 2_500L, "coinflip");
            currency.seedOpenHold("cf-t-1", p2, p1, 2_500L, "coinflip");
            currency.holds.get("cf-t-1").status = "CAPTURED";
            currency.holds.get("cf-t-1").settlementIdem = "cf-1-cap";
            currency.setBalance(p1, 2_500L);

            CoinflipSettlementStore cfStore = new CoinflipSettlementStore(tempDir, logger);
            assertTrue(
                    cfStore.put(
                            new CoinflipSettlementStore.PendingCoinflip(
                                    "cf-1",
                                    p1,
                                    p2,
                                    2_500L,
                                    "cf-c-1",
                                    "cf-t-1",
                                    true,
                                    "cf-1-cap",
                                    "cf-1-rel",
                                    true,
                                    false,
                                    100L)));

            // Simulate restart: new services reload from YAML and resume settlements
            BlackjackService bjRestarted = new BlackjackService(plugin, gate);
            CoinflipService cfRestarted = new CoinflipService(plugin, gate);

            assertEquals(1, bjRestarted.retryPendingSettlements(currency, control.ctx).join());
            assertEquals(1, cfRestarted.retryPendingSettlements(currency, control.ctx).join());

            assertTrue(bjRestarted.store().all().isEmpty());
            assertTrue(cfRestarted.store().all().isEmpty());
            // p1 had 2500 (from captured loser cf-t-1) + 2500 (released winner cf-c-1) + 1000 (released bj-dbl-1) + 2000 (bj 1:1 profit on 2000 totalStake) = 8000
            assertEquals(8_000L, currency.balance(p1));
            assertEquals("RELEASED", currency.holds.get("bj-dbl-1").status);
            assertEquals("CAPTURED", currency.holds.get("bj-ins-1").status);
            assertEquals("RELEASED", currency.holds.get("cf-c-1").status);
        }
    }

    @Test
    void p008SlotPayoutSaveFailurePreventsRemoveSpinAndTransferUntilSaveRecoversAndRestartPaysOnce() {
        Logger logger = Logger.getLogger("p008-savefail-test");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            currency.setBalance(TREASURY, 1_000_000L);
            currency.setBalance(playerId, 0L);
            currency.seedOpenHold("slot-savefail-1", playerId, TREASURY, 1_000L, "slot");
            currency.holds.get("slot-savefail-1").status = "RELEASED";
            currency.holds.get("slot-savefail-1").settlementIdem = "slot-rel-slot-savefail-1";

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
            CasinoWagerGate gate = testGate(book);
            AtomicBoolean allowSlotSave = new AtomicBoolean(true);
            SlotPendingPayoutStore slotStore =
                    new SlotPendingPayoutStore(tempDir, logger, allowSlotSave::get);
            assertTrue(
                    slotStore.putSpin(
                            new SlotPendingPayoutStore.PendingSpinRecord(
                                    "slot-savefail-1",
                                    playerId,
                                    1_000L,
                                    10L,
                                    true,
                                    9_000L,
                                    true,
                                    true,
                                    1L)));
            SlotService slot = new SlotService(plugin, null, null, gate, slotStore);

            // Fail slot-pending.yml saves -> spin must NOT be removed and attemptPayout/transferAsync must NOT run.
            allowSlotSave.set(false);
            OperationId holdOp = new OperationId("slot-savefail-1");
            slot.retryWinTransfer(
                    new SlotService.ActiveEconomy(currency, control.ctx), playerId, holdOp, 9_000L);
            assertEquals(0, currency.transferCalls.size());
            assertEquals(0L, currency.balance(playerId));
            assertTrue(slotStore.allPayouts().isEmpty());
            assertEquals(1, slotStore.allSpins().size());

            assertEquals(0, slot.retryPendingSpinsAndPayouts(currency, control.ctx).join());
            assertEquals(0, currency.transferCalls.size());
            assertTrue(slotStore.allPayouts().isEmpty());
            assertEquals(1, slotStore.allSpins().size());

            // Restore disk save + simulate restart -> persisted spin transitions to payout and pays once.
            allowSlotSave.set(true);
            SlotService restarted = new SlotService(plugin, null, null, gate);
            assertEquals(1, restarted.store().allSpins().size());
            assertEquals(1, restarted.retryPendingSpinsAndPayouts(currency, control.ctx).join());
            assertEquals(9_000L, currency.balance(playerId));
            assertTrue(restarted.store().allSpins().isEmpty());
            assertTrue(restarted.store().allPayouts().isEmpty());
            String expectedKey = SlotService.payoutIdemKey(playerId, holdOp);
            assertEquals(
                    1,
                    currency.transferCalls.stream()
                            .filter(req -> expectedKey.equals(req.idempotencyKey().value()))
                            .count());
        }
    }

    @Test
    void p009BlackjackFinishWriteAheadSaveFailureDefersSettlementUntilPersisted() {
        Logger logger = Logger.getLogger("p009-finish-savefail");
        try (GachaTestSupport.ServerHandle server = new GachaTestSupport.ServerHandle()) {
            YamlConfiguration cfg = baseConfig();
            Plugin plugin = GachaTestSupport.stubPlugin(tempDir, cfg, server.server());
            GachaTestSupport.TestCurrencyService currency = new GachaTestSupport.TestCurrencyService();
            GachaTestSupport.TestControlPlane control = new GachaTestSupport.TestControlPlane();
            server.registerService(CurrencyService.class, currency, plugin);
            server.registerService(ControlPlaneService.class, control, plugin);

            UUID playerId = UUID.randomUUID();
            GachaTestSupport.TestPlayer player = new GachaTestSupport.TestPlayer(playerId, "BjPlayer");
            server.registerPlayer(player.player);
            currency.setBalance(TREASURY, 100_000L);
            currency.seedOpenHold("bj-finish-fail-1", playerId, TREASURY, 2_000L, "blackjack");

            CasinoWagerBook book = new CasinoWagerBook(new File(tempDir, "casino-wagers.yml"), logger);
            CasinoWagerGate gate = testGate(book);
            AtomicBoolean allowBjSave = new AtomicBoolean(true);
            BlackjackSessionStore bjStore =
                    new BlackjackSessionStore(tempDir, logger, allowBjSave::get);
            BlackjackService bj = new BlackjackService(plugin, gate, bjStore);

            BlackjackService.Session session =
                    new BlackjackService.Session(
                            playerId,
                            2_000L,
                            new OperationId("bj-finish-fail-1"),
                            List.of(),
                            List.of(
                                    new BlackjackMath.Card(10, BlackjackMath.Suit.S),
                                    new BlackjackMath.Card(10, BlackjackMath.Suit.H)),
                            List.of(
                                    new BlackjackMath.Card(10, BlackjackMath.Suit.D),
                                    new BlackjackMath.Card(8, BlackjackMath.Suit.C)),
                            1L);

            // Fail write-ahead SETTLING save in finish() -> ZERO Core hold/transfer calls, hold remains tracked.
            allowBjSave.set(false);
            bj.finish(
                    player.player,
                    new BlackjackService.ActiveEconomy(currency, control.ctx),
                    session,
                    BlackjackMath.Outcome.PLAYER_WIN);

            assertEquals(0, currency.releaseCalls.size());
            assertEquals(0, currency.captureCalls.size());
            assertEquals(0, currency.transferCalls.size());
            assertEquals("HELD", currency.holds.get("bj-finish-fail-1").status);
            assertTrue(bj.isTrackedHold(new OperationId("bj-finish-fail-1")));
            assertEquals(0, bj.retryPendingSettlements(currency, control.ctx).join());
            assertEquals(0, currency.releaseCalls.size());
            assertEquals(0, currency.transferCalls.size());

            // Recover save -> retry persists SETTLING first and completes release + payout once.
            allowBjSave.set(true);
            assertEquals(1, bj.retryPendingSettlements(currency, control.ctx).join());
            assertEquals("RELEASED", currency.holds.get("bj-finish-fail-1").status);
            assertEquals(4_000L, currency.balance(playerId));
            assertTrue(bjStore.all().isEmpty());
            assertEquals(1, currency.releaseCalls.size());
            assertEquals(1, currency.transferCalls.size());
        }
    }

    private static YamlConfiguration baseConfig() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("currency-id", "fugu_coin");
        cfg.set("treasury-player-uuid", TREASURY.toString());
        cfg.set("currency-scale", 2);
        cfg.set("blackjack-enabled", true);
        cfg.set("coinflip-enabled", true);
        cfg.set("slot-enabled", true);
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
