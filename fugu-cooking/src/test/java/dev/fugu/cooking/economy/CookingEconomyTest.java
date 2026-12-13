package dev.fugu.cooking.economy;

import static org.junit.jupiter.api.Assertions.*;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CookingEconomyTest {
    @TempDir
    Path temp;

    private static CookingEconomy economyWith(FakeCurrencyService currency) {
        ControlContext ctx = new ControlContext(new DeploymentId("test-deploy"), 1L);
        CookingEconomy.LedgerGateway gateway = new CookingEconomy.LedgerGateway() {
            @Override
            public Optional<CurrencyService> currencyService() {
                return Optional.of(currency);
            }

            @Override
            public Optional<ControlContext> activeControlContext() {
                return Optional.of(ctx);
            }
        };
        return new CookingEconomy(CookingConfig.defaults(), gateway);
    }

    @Test
    void sinkChargesForSeasoningsSkilletAndAllFiveUtensils() {
        FakeCurrencyService currency = new FakeCurrencyService(1_000_000L); // 10,000 coins at scale 2
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();

        // Buy special spice (200 coins = 20_000 minor) and skillet (500 coins = 50_000 minor)
        CookingEconomy.TxResult spice = economy.chargeSeasoningAsync(player, SeasoningType.SPECIAL_SPICE, UUID.randomUUID()).join();
        assertTrue(spice.ok());
        assertEquals(980_000L, currency.balanceMinor);

        CookingEconomy.TxResult skillet = economy.chargeSkilletAsync(player, UUID.randomUUID()).join();
        assertTrue(skillet.ok());
        assertEquals(930_000L, currency.balanceMinor);

        // Every placeable utensil charges its configured price under cook-sink-<utensilId>-<nonce>.
        for (UtensilType type : UtensilType.values()) {
            UUID nonce = UUID.randomUUID();
            long before = currency.balanceMinor;
            CookingEconomy.TxResult res = economy.chargeUtensilAsync(player, type, nonce).join();
            assertTrue(res.ok(), type.name());
            long expectedMinor = CookingConfig.defaults().utensilPriceCoins(type) * 100L;
            assertEquals(before - expectedMinor, currency.balanceMinor, "price for " + type);
            assertTrue(
                    currency.ops.stream().anyMatch(k -> k.equals("cook-sink-" + type.id() + "-" + nonce)),
                    "sink key for " + type);
            assertEquals(type.defaultPriceCoins(), CookingConfig.defaults().utensilPriceCoins(type), type.name());
        }

        // Insufficient funds -> VALIDATION_FAILED (nsf=true), balance untouched.
        FakeCurrencyService poor = new FakeCurrencyService(30_000L); // 300 coins
        CookingEconomy poorEconomy = economyWith(poor);
        CookingEconomy.TxResult nsf = poorEconomy.chargeSeasoningAsync(player, SeasoningType.GOLD_LEAF, UUID.randomUUID()).join();
        assertFalse(nsf.ok());
        assertTrue(nsf.nsf());
        assertEquals(30_000L, poor.balanceMinor);
    }

    @Test
    void aiOverflowChargeAndIdempotentRefund() {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L); // 1,000 coins
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();

        CookingEconomy.TxResult charge = economy.chargeAiOverflowAsync(player, nonce).join();
        assertTrue(charge.ok());
        assertEquals(90_000L, currency.balanceMinor, "100C SINK charged");
        assertTrue(currency.ops.contains("cook-sink-ai_overflow-" + nonce));

        CookingEconomy.TxResult refund = economy.refundAiOverflowAsync(player, nonce).join();
        assertTrue(refund.ok());
        assertEquals(100_000L, currency.balanceMinor, "100C refunded");
        assertTrue(currency.ops.contains("cook-refund-ai_overflow-" + nonce));

        // Same-key refund retry is idempotent at the ledger (no double credit).
        CookingEconomy.TxResult again = economy.refundAiOverflowAsync(player, nonce).join();
        assertTrue(again.ok());
        assertEquals(100_000L, currency.balanceMinor);

        assertFalse(economy.refundAiOverflowAsync(player, null).join().ok(), "null nonce cannot refund");
        assertEquals(100L, CookingConfig.defaults().aiOverflowCostCoins());
    }

    @Test
    void retryPendingRefundsDeletesOnlyOnSuccessAndKeepsRowOnFailure() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        long now = 1_700_000_000_000L;

        try (CookingDatabase db = new CookingDatabase(temp.resolve("retry.db"))) {
            db.insertPendingRefund("cook-refund-ai_overflow-r1", p1, 100L, "cooking_ai_overflow_refund", now);
            db.insertPendingRefund("cook-refund-ai_overflow-r2", p2, 100L, "cooking_ai_overflow_refund", now + 1);

            // Ledger failing: nothing is deleted, rows remain retryable.
            currency.failSource = true;
            assertEquals(0, economy.retryPendingRefundsAsync(db, p1).join());
            assertEquals(2, db.listAllPendingRefunds().size(), "failed refunds stay persisted");
            assertEquals(100_000L, currency.balanceMinor);

            // Ledger recovered: only the requested player's row is retried and deleted first.
            currency.failSource = false;
            assertEquals(1, economy.retryPendingRefundsAsync(db, p1).join());
            assertEquals(110_000L, currency.balanceMinor);
            assertTrue(db.listPendingRefundsForPlayer(p1).isEmpty());
            assertEquals(1, db.listPendingRefundsForPlayer(p2).size());

            // All-players overload finishes the rest.
            assertEquals(1, economy.retryPendingRefundsAsync(db).join());
            assertEquals(120_000L, currency.balanceMinor);
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertEquals(0, economy.retryPendingRefundsAsync(db, null).join());
        }
    }

    @Test
    void txResultClassifiesCommitUnknownAndDefinitiveUncharged() {
        CookingEconomy.TxResult unknown = CookingEconomy.TxResult.error(FuguErrorCode.COMMIT_UNKNOWN);
        assertTrue(unknown.isCommitUnknown());
        assertFalse(unknown.isDefinitiveUncharged());

        CookingEconomy.TxResult nsf = CookingEconomy.TxResult.error(FuguErrorCode.VALIDATION_FAILED);
        assertFalse(nsf.isCommitUnknown());
        assertTrue(nsf.isDefinitiveUncharged(), "NSF is definitively uncharged");
        assertTrue(nsf.nsf());

        CookingEconomy.TxResult maintenance =
                CookingEconomy.TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED);
        assertFalse(maintenance.isCommitUnknown());
        assertFalse(maintenance.isDefinitiveUncharged(), "maintenance is never definitive");

        CookingEconomy.TxResult ok = CookingEconomy.TxResult.ok("op-1");
        assertFalse(ok.isCommitUnknown());
        assertFalse(ok.isDefinitiveUncharged());
    }

    @Test
    void reconcileCommittedChargeRefundsAndDeletesPendingRow() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        long now = 1_700_000_000_000L;

        // The original charge committed (100C deducted exactly once).
        assertTrue(economy.chargeSinkWithKeyAsync(player, 100L, chargeKey, CookingEconomy.SINK_REASON).join().ok());
        assertEquals(90_000L, currency.balanceMinor);

        try (CookingDatabase db = new CookingDatabase(temp.resolve("reconcile-ok.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));

            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor,
                    "same-key replay is idempotent, then the charge is refunded to net zero");
            assertTrue(db.listAllPendingAiCharges().isEmpty(), "resolved charge row deleted");
            assertTrue(db.listAllPendingRefunds().isEmpty(), "successful refund leaves no pending refund");
            assertEquals(1, currency.ops.stream().filter(chargeKey::equals).count(),
                    "charge posted to the ledger exactly once");
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count(),
                    "refund posted exactly once");
        }
    }

    @Test
    void reconcileCommittedChargeWithFailingRefundMigratesToPendingRefunds() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        long now = 1_700_000_100_000L;

        assertTrue(economy.chargeSinkWithKeyAsync(player, 100L, chargeKey, CookingEconomy.SINK_REASON).join().ok());
        assertEquals(90_000L, currency.balanceMinor);

        try (CookingDatabase db = new CookingDatabase(temp.resolve("reconcile-migrate.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));

            currency.failSource = true; // refund cannot complete
            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(90_000L, currency.balanceMinor, "charge stands until the refund succeeds");
            assertTrue(db.listAllPendingAiCharges().isEmpty(), "charge row deleted after migration");
            List<CookingDatabase.PendingRefundRow> migrated = db.listAllPendingRefunds();
            assertEquals(1, migrated.size(), "obligation migrated to pending_refunds");
            assertEquals(refundKey, migrated.get(0).idempotencyKey());
            assertEquals(player.toString(), migrated.get(0).playerUuid());
            assertEquals(100L, migrated.get(0).coins());
            assertEquals(CookingEconomy.AI_OVERFLOW_REFUND_REASON, migrated.get(0).reason());

            // retryPendingRefundsAsync drains the migrated obligation under the same refund key.
            currency.failSource = false;
            assertEquals(1, economy.retryPendingRefundsAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor, "migrated refund completes exactly once");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count());
        }
    }

    @Test
    void reconcileDoubleFailureFallsBackToJournalThenRetryRecovers() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        long now = 1_700_000_400_000L;

        // The original charge committed (100C deducted exactly once).
        assertTrue(economy.chargeSinkWithKeyAsync(player, 100L, chargeKey, CookingEconomy.SINK_REASON).join().ok());
        assertEquals(90_000L, currency.balanceMinor);

        try (CookingDatabase db = new CookingDatabase(temp.resolve("reconcile-double-fail.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));

            // Double failure: the refund itself fails AND the pending_refunds INSERT fails.
            currency.failSource = true;
            executeSql(db, "CREATE TRIGGER fail_pending_refund_insert_ec BEFORE INSERT "
                    + "ON pending_refunds BEGIN SELECT RAISE(ABORT, 'disk full (injected)'); END");

            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join(),
                    "charge resolves via the journal fallback even when both writes fail");
            assertEquals(90_000L, currency.balanceMinor, "charge stands until the refund succeeds");
            assertTrue(db.listAllPendingAiCharges().isEmpty(), "charge row deleted after migration");
            assertTrue(db.listAllPendingRefunds().isEmpty(), "DB migration INSERT really failed");
            assertTrue(db.durabilityJournal().readUnresolvedAiCharges().isEmpty(),
                    "journal charge marked resolved");
            List<CookingDatabase.PendingRefundRow> journaled =
                    db.durabilityJournal().readUnresolvedRefunds();
            assertEquals(1, journaled.size(), "obligation retired to the durability journal");
            assertEquals(refundKey, journaled.get(0).idempotencyKey());
            assertEquals(player.toString(), journaled.get(0).playerUuid());
            assertEquals(100L, journaled.get(0).coins());

            // Both faults clear: retry drains the journaled obligation under the same key.
            executeSql(db, "DROP TRIGGER IF EXISTS fail_pending_refund_insert_ec");
            currency.failSource = false;
            assertEquals(1, economy.retryPendingRefundsAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor, "double-failure refund completes exactly once");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertTrue(db.durabilityJournal().readUnresolvedRefunds().isEmpty(),
                    "journal refund marked resolved after recovery");
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count());
        }
    }

    /** Runs DDL (triggers) on a second connection to the same DB file, like an external fault. */
    private static void executeSql(CookingDatabase db, String sql) throws Exception {
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db.dbFile());
             java.sql.Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    @Test
    void reconcileDefinitivelyUnchargedDeletesWithoutRefund() throws Exception {
        FakeCurrencyService poor = new FakeCurrencyService(5_000L); // 50 coins < 100C charge
        CookingEconomy economy = economyWith(poor);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;

        try (CookingDatabase db = new CookingDatabase(temp.resolve("reconcile-nsf.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, 1_700_000_200_000L));

            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(5_000L, poor.balanceMinor, "never charged and never refunded: no coin minting");
            assertFalse(poor.ops.contains(refundKey), "no refund is issued for an uncharged charge");
            assertTrue(db.listAllPendingAiCharges().isEmpty(), "definitively uncharged row deleted");
            assertTrue(db.listAllPendingRefunds().isEmpty());
        }
    }

    @Test
    void reconcileCommitUnknownKeepsPendingRowForNextRetry() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        currency.sinkUnknown = true;
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;

        try (CookingDatabase db = new CookingDatabase(temp.resolve("reconcile-unknown.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, 1_700_000_300_000L));

            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(1, db.listAllPendingAiCharges().size(), "unknown outcome keeps the row");
            assertEquals(100_000L, currency.balanceMinor);
            assertTrue(db.listAllPendingRefunds().isEmpty());

            // Other-player filter does not touch this player's row.
            assertEquals(0, economy.reconcilePendingChargesAsync(db, UUID.randomUUID()).join());
            assertEquals(1, db.listAllPendingAiCharges().size());
        }
    }

    @Test
    @SuppressWarnings("deprecation")
    void deprecatedMilestoneMethodsEmitZeroCoins() throws Exception {
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();

        for (CookingEconomy.MilestoneTier tier : CookingEconomy.MilestoneTier.values()) {
            assertEquals(0L, tier.rewardCoins(CookingConfig.defaults()), tier.name());
        }

        CookingEconomy.TxResult reward = economy.rewardMilestoneAsync(player, CookingEconomy.MilestoneTier.DEX_10).join();
        assertTrue(reward.ok(), "deprecated stub reports ok but posts nothing");
        assertEquals(100_000L, currency.balanceMinor, "not a single coin is issued");
        assertTrue(currency.ops.isEmpty(), "no ledger posting for deprecated milestone reward");

        try (CookingDatabase db = new CookingDatabase(temp.resolve("deprecated.db"))) {
            db.getOrCreateProfile(player, 1_000L);
            List<CookingEconomy.MilestoneTier> claimed =
                    economy.checkAndClaimMilestonesAsync(player, db, 2_000L).join();
            assertTrue(claimed.isEmpty());
            assertEquals(100_000L, currency.balanceMinor);
            assertFalse(db.getOrCreateProfile(player, 3_000L).hasClaimedMilestone("dex_10"),
                    "deprecated stub does not mark milestones claimed");
        }
    }

    @Test
    void balanceMinorReturnsLedgerBalanceAndZeroWhenDisconnected() {
        UUID player = UUID.randomUUID();
        FakeCurrencyService currency = new FakeCurrencyService(123_456L);
        assertEquals(123_456L, economyWith(currency).balanceMinor(player), "connected ledger balance");
        assertEquals(0L, economyWith(currency).balanceMinor(null), "null player is safe zero");

        CookingEconomy.LedgerGateway disconnected = new CookingEconomy.LedgerGateway() {
            @Override
            public Optional<CurrencyService> currencyService() {
                return Optional.empty();
            }

            @Override
            public Optional<ControlContext> activeControlContext() {
                return Optional.empty();
            }
        };
        CookingEconomy offline = new CookingEconomy(CookingConfig.defaults(), disconnected);
        assertEquals(0L, offline.balanceMinor(player), "unconnected ledger returns safe zero");
    }

    private static final class FakeCurrencyService implements CurrencyService {
        long balanceMinor;
        boolean failSource;
        boolean sinkUnknown;
        final Map<String, PostingResult> seen = new HashMap<>();
        final List<String> ops = new ArrayList<>();

        FakeCurrencyService(long initialMinor) {
            this.balanceMinor = initialMinor;
        }

        @Override
        public BalanceResult getBalance(BalanceRequest request) {
            return BalanceResult.ok(dev.fugu.contracts.money.Money.ofMinor(new CurrencyId("fugu_coin"), balanceMinor));
        }

        @Override
        public PostingResult postSourceReward(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            if (failSource) {
                return PostingResult.error(FuguErrorCode.MAINTENANCE_REQUIRED);
            }
            balanceMinor += request.amount().amountMinor();
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }

        @Override
        public PostingResult postSinkCharge(PostingRequest request) {
            String key = request.idempotencyKey().value();
            if (seen.containsKey(key)) {
                return seen.get(key);
            }
            if (sinkUnknown) {
                return PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN);
            }
            long amt = request.amount().amountMinor();
            if (balanceMinor < amt) {
                return PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
            }
            balanceMinor -= amt;
            ops.add(key);
            PostingResult res = PostingResult.committed(new OperationId("op-" + ops.size()), false);
            seen.put(key, res);
            return res;
        }
    }
}
