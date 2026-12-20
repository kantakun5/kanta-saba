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
import dev.fugu.cooking.db.CookingOperationJournal;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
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
            // B-271追加修正: refund requires GENERATE DENIED/AI_FAILED proof, not charge OK alone.
            seedAiFailedGeneration(db, nonce, chargeKey, refundKey, player.toString(), now);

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
            seedAiFailedGeneration(db, nonce, chargeKey, refundKey, player.toString(), now);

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
            seedAiFailedGeneration(db, nonce, chargeKey, refundKey, player.toString(), now);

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

    /**
     * B-271追加修正: seeds the authoritative generation-failure proof
     * (charge parent begun/processing when absent, GENERATE child recorded
     * DENIED/{@code AI_FAILED}) that reconciliation now requires before any refund.
     */
    private static void seedAiFailedGeneration(
            CookingDatabase db, UUID nonce, String chargeKey, String refundKey,
            String playerUuid, long now) {
        CookingOperationJournal journal = db.operationJournal();
        if (journal.readRecordedOperation(nonce.toString()).isEmpty()) {
            assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                    chargeKey, refundKey, playerUuid, "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(nonce.toString()));
        }
        String generateOpId = CookingOperationJournal.stageOpId(nonce.toString(), "GENERATE");
        if (journal.readRecordedOperation(generateOpId).isEmpty()) {
            assertTrue(journal.beginOperation(generateOpId, nonce.toString(), "GENERATE",
                    "GENERATE", "-", "-", nonce.toString(), playerUuid,
                    "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(generateOpId));
        }
        assertTrue(journal.markOperationDenied(generateOpId, "AI_FAILED"));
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
    void reconcileAndRetryRefuseBeforeAnyLedgerSideEffectWhenJournalIncomplete() throws Exception {
        // B-271 (LCO01): seed a corrupt (newline-closed) journal line before the DB opens so
        // startup compaction must refuse and the load stays incomplete. Reconcile/retry must
        // then stop before the first ledger call — no replay charge, no refund, no deletes.
        Path dbDir = temp.resolve("reconcile-incomplete-journal");
        java.nio.file.Files.createDirectories(dbDir);
        Path journalPath = dbDir.resolve("cooking-durability-journal.jsonl");
        java.nio.file.Files.writeString(journalPath, "UNKNOWN_TYPE\tfoo\n",
                java.nio.charset.StandardCharsets.UTF_8);
        byte[] journalBefore = java.nio.file.Files.readAllBytes(journalPath);

        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;

        try (CookingDatabase db = new CookingDatabase(dbDir.resolve("cooking.db"))) {
            assertTrue(db.durabilityJournal().isLoadIncomplete());
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, 1_700_000_500_000L));
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    "cook-refund-ai_overflow-pending", player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, 1_700_000_500_001L));

            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                    "incomplete journal: reconcile resolves nothing");
            assertEquals(0, economy.retryPendingRefundsAsync(db, player).join(),
                    "incomplete journal: refund retry re-issues nothing");

            assertTrue(currency.ops.isEmpty(),
                    "no ledger replay charge or refund posting may fire: " + currency.ops);
            assertEquals(100_000L, currency.balanceMinor);
            assertEquals(1, db.listAllPendingAiCharges().size(), "charge row kept for retry");
            assertEquals(1, db.listAllPendingRefunds().size(), "refund row kept for retry");
            assertFalse(db.compactDurabilityJournal(), "startup-style compaction stays refused");
            assertArrayEquals(journalBefore, java.nio.file.Files.readAllBytes(journalPath),
                    "the corrupt journal bytes must never be rewritten");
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
    void reconcileUnknownChargeRetainsOperationUnknownAcrossRestartThenDeniesUncharged() throws Exception {
        // B-271 §8.3/§8.7 boundary (c): charge outcome unknown -> pending row + OP_UNKNOWN
        // retained (no auto re-charge under a new key); after restart the same-key replay
        // is the only reconciliation, and a definitive uncharged verdict denies the op.
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        long now = 1_700_001_100_000L;
        Path dbPath = temp.resolve("reconcile-op-restart.db");

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));
            // B-271 revised §8.3: operation records live in the separate operation journal.
            assertTrue(db.operationJournal().beginOperation(nonce.toString(), "AI_CHARGE",
                    chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(db.operationJournal().markOperationProcessing(nonce.toString()));

            currency.sinkUnknown = true; // ledger never confirms nor definitively rejects
            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(1, db.listAllPendingAiCharges().size(), "unknown keeps the pending row");
            assertEquals(100_000L, currency.balanceMinor, "no charge landed");
            var ops = db.operationJournal().findOperationsByChargeKey(chargeKey);
            assertEquals(1, ops.size());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN, ops.get(0).status());
            assertEquals("COMMIT_UNKNOWN", ops.get(0).reasonCode());
            assertTrue(db.operationJournal().isOperationUnknownRecorded(nonce.toString()));
        }

        // Restart: UNKNOWN is preserved (startup compaction must not drop it). The ledger
        // now definitively rejects the same-key replay (insufficient funds): no refund is
        // minted, the row resolves, and the operation ends DENIED/UNCHARGED.
        currency.sinkUnknown = false;
        currency.balanceMinor = 5_000L;
        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            var ops = reopened.operationJournal().findOperationsByChargeKey(chargeKey);
            assertEquals(1, ops.size(), "operation record survives restart compaction");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN, ops.get(0).status());

            assertEquals(1, economy.reconcilePendingChargesAsync(reopened, player).join());
            assertEquals(5_000L, currency.balanceMinor, "never charged and never refunded");
            assertTrue(reopened.listAllPendingAiCharges().isEmpty());
            assertTrue(reopened.listAllPendingRefunds().isEmpty());
            assertFalse(currency.ops.contains(refundKey), "no refund is issued for an uncharged charge");
            var resolved = reopened.operationJournal().findOperationsByChargeKey(chargeKey);
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.DENIED, resolved.get(0).status());
            assertEquals("UNCHARGED", resolved.get(0).reasonCode());
        }
    }

    @Test
    void retryRefundsHoldsCommitUnknownButRetriesDefinitiveFailure() throws Exception {
        // B-271 §8.3/§8.7: retryPendingRefundsOnlyAsync re-issues only definitive
        // (explicit) failures under the same key. A REFUND_UNKNOWN operation is held
        // with its pending row kept — no second refund posting is attempted.
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        long now = 1_700_001_200_000L;
        String definitiveKey = "cook-refund-ai_overflow-definitive";
        String unknownKey = "cook-refund-ai_overflow-unknown";
        UUID definitiveOp = UUID.randomUUID();
        UUID unknownOp = UUID.randomUUID();

        try (CookingDatabase db = new CookingDatabase(temp.resolve("retry-op-hold.db"))) {
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    definitiveKey, player.toString(), 100L, "cooking_ai_overflow_refund", now));
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    unknownKey, player.toString(), 100L, "cooking_ai_overflow_refund", now + 1));
            var journal = db.operationJournal();
            assertTrue(journal.beginOperation(definitiveOp.toString(), "REFUND", "-", definitiveKey,
                    player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(definitiveOp.toString()));
            assertTrue(journal.markOperationUnknown(definitiveOp.toString(), "REFUND_FAILED"));
            assertTrue(journal.beginOperation(unknownOp.toString(), "REFUND", "-", unknownKey,
                    player.toString(), "ai_overflow", 100L, now + 1));
            assertTrue(journal.markOperationProcessing(unknownOp.toString()));
            assertTrue(journal.markOperationUnknown(unknownOp.toString(), "REFUND_UNKNOWN"));

            currency.failSource = true; // definitive (explicit) ledger failure
            assertEquals(0, economy.retryPendingRefundsAsync(db, player).join());
            assertEquals(1, currency.sourceCalls,
                    "only the definitive-failure refund is attempted; REFUND_UNKNOWN is held");
            assertEquals(2, db.listAllPendingRefunds().size(), "both pending rows kept");
            assertEquals(100_000L, currency.balanceMinor);

            currency.failSource = false;
            assertEquals(1, economy.retryPendingRefundsAsync(db, player).join(),
                    "the definitive failure drains on recovery");
            assertEquals(2, currency.sourceCalls, "the unknown refund is still never re-issued");
            assertEquals(110_000L, currency.balanceMinor, "exactly one refund landed");
            assertEquals(1, db.listAllPendingRefunds().size(), "unknown refund row kept pending");
            assertEquals(unknownKey, db.listAllPendingRefunds().get(0).idempotencyKey());
            assertFalse(currency.ops.contains(unknownKey));
            var confirmed = journal.findOperationsByRefundKey(definitiveKey);
            assertEquals(1, confirmed.size());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.CONFIRMED, confirmed.get(0).status());
            var held = journal.findOperationsByRefundKey(unknownKey);
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN, held.get(0).status());
            assertEquals("REFUND_UNKNOWN", held.get(0).reasonCode());
        }
    }

    @Test
    void reconcileConfirmedChargeWithoutAiFailedProofNeverRefundsAcrossUnknownStates() throws Exception {
        // B-271追加修正: a same-key charge replay OK alone never refunds. Only a recorded
        // GENERATE DENIED/AI_FAILED (generation authoritatively failed, nothing delivered)
        // unlocks the refund. CONFIRM_FAILED / GENERATION_UNKNOWN / AI_PATH_FAILED /
        // still-PROCESSING / missing generation records all hold the pending charge row
        // and the UNKNOWN operations with zero refund postings.
        String[] scenarios = {
                "missing-ops", "missing-generate", "confirm-failed",
                "generation-unknown", "ai-path-failed", "generate-confirmed"};
        long now = 1_700_001_500_000L;
        for (String scenario : scenarios) {
            FakeCurrencyService currency = new FakeCurrencyService(100_000L);
            CookingEconomy economy = economyWith(currency);
            UUID player = UUID.randomUUID();
            UUID nonce = UUID.randomUUID();
            String chargeKey = "cook-sink-ai_overflow-" + nonce;
            String refundKey = "cook-refund-ai_overflow-" + nonce;
            assertTrue(economy.chargeSinkWithKeyAsync(player, 100L, chargeKey,
                    CookingEconomy.SINK_REASON).join().ok(), scenario);
            assertEquals(90_000L, currency.balanceMinor, scenario);

            try (CookingDatabase db = new CookingDatabase(
                    temp.resolve("reconcile-hold-" + scenario + ".db"))) {
                db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                        chargeKey, refundKey, player.toString(), 100L,
                        CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));
                CookingOperationJournal journal = db.operationJournal();
                String generateOp = CookingOperationJournal.stageOpId(nonce.toString(), "GENERATE");
                switch (scenario) {
                    case "missing-ops" -> {
                        // No operation records at all: nothing proves generation failed.
                    }
                    case "missing-generate" -> {
                        assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                                chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(nonce.toString()), scenario);
                    }
                    case "confirm-failed" -> {
                        assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                                chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(nonce.toString()), scenario);
                        assertTrue(journal.markOperationUnknown(nonce.toString(), "CONFIRM_FAILED"), scenario);
                        assertTrue(journal.beginOperation(generateOp, nonce.toString(), "GENERATE",
                                "GENERATE", "-", "-", nonce.toString(), player.toString(),
                                "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(generateOp), scenario);
                    }
                    case "generation-unknown" -> {
                        assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                                chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(nonce.toString()), scenario);
                        assertTrue(journal.markOperationUnknown(nonce.toString(), "GENERATION_UNKNOWN"), scenario);
                        assertTrue(journal.beginOperation(generateOp, nonce.toString(), "GENERATE",
                                "GENERATE", "-", "-", nonce.toString(), player.toString(),
                                "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(generateOp), scenario);
                        assertTrue(journal.markOperationUnknown(generateOp, "AI_PATH_FAILED"), scenario);
                    }
                    case "ai-path-failed" -> {
                        assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                                chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(nonce.toString()), scenario);
                        assertTrue(journal.markOperationUnknown(nonce.toString(), "AI_PATH_FAILED"), scenario);
                        assertTrue(journal.beginOperation(generateOp, nonce.toString(), "GENERATE",
                                "GENERATE", "-", "-", nonce.toString(), player.toString(),
                                "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(generateOp), scenario);
                        assertTrue(journal.markOperationUnknown(generateOp, "AI_PATH_FAILED"), scenario);
                    }
                    case "generate-confirmed" -> {
                        assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                                chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(nonce.toString()), scenario);
                        assertTrue(journal.markOperationUnknown(nonce.toString(), "CONFIRM_FAILED"), scenario);
                        assertTrue(journal.beginOperation(generateOp, nonce.toString(), "GENERATE",
                                "GENERATE", "-", "-", nonce.toString(), player.toString(),
                                "ai_overflow", 100L, now), scenario);
                        assertTrue(journal.markOperationProcessing(generateOp), scenario);
                        assertTrue(journal.markOperationConfirmed(generateOp), scenario);
                    }
                    default -> throw new IllegalArgumentException(scenario);
                }

                assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                        scenario + ": charge replay OK alone must not refund");
                assertEquals(90_000L, currency.balanceMinor, scenario + ": charge stands");
                assertFalse(currency.ops.contains(refundKey), scenario + ": no refund posted");
                assertEquals(1, db.listAllPendingAiCharges().size(),
                        scenario + ": pendingAiCharge retained");
                assertTrue(db.listAllPendingRefunds().isEmpty(), scenario);
                if (!"missing-ops".equals(scenario)) {
                    var chargeOps = journal.findOperationsByChargeKey(chargeKey);
                    assertEquals(1, chargeOps.size(), scenario);
                    assertEquals(CookingOperationJournal.OperationStatus.UNKNOWN,
                            chargeOps.get(0).status(), scenario + ": charge op retained UNKNOWN");
                }
                if ("missing-generate".equals(scenario)) {
                    assertEquals("GENERATION_UNKNOWN",
                            journal.findOperationsByChargeKey(chargeKey).get(0).reasonCode(),
                            scenario + ": held charge op marked GENERATION_UNKNOWN");
                }
                if ("generate-confirmed".equals(scenario)) {
                    assertEquals(CookingOperationJournal.OperationStatus.CONFIRMED,
                            journal.readOperation(generateOp).orElseThrow().status(),
                            scenario + ": confirmed generation stage is never overwritten");
                    assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                            scenario + ": proven generation still never refunds");
                    assertEquals(90_000L, currency.balanceMinor, scenario);
                    assertEquals(1, db.listAllPendingAiCharges().size(), scenario);
                } else {
                    // The single unlocking condition: GENERATE recorded DENIED/AI_FAILED.
                    seedAiFailedGeneration(db, nonce, chargeKey, refundKey, player.toString(), now);
                    assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join(),
                            scenario + ": AI_FAILED proof unlocks exactly one refund");
                    assertEquals(100_000L, currency.balanceMinor, scenario);
                    assertTrue(db.listAllPendingAiCharges().isEmpty(), scenario);
                    assertEquals(1, currency.ops.stream().filter(refundKey::equals).count(), scenario);
                }
            }
        }
    }

    @Test
    void retryPendingRefundsHeldWhileRelatedGenerationUnknown() throws Exception {
        // B-271追加修正: a pending refund whose related charge/generation ops remain UNKNOWN
        // with AI_PATH_FAILED (generation outcome unknown) is never blindly re-issued, even
        // when the refund child itself looks retryable (REFUND_FAILED). Only the authoritative
        // GENERATE DENIED/AI_FAILED resolution makes the legitimate retry proceed.
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        String generateOp = CookingOperationJournal.stageOpId(nonce.toString(), "GENERATE");
        String refundChildId = CookingOperationJournal.refundCompensationOpId(refundKey);
        long now = 1_700_001_600_000L;

        try (CookingDatabase db = new CookingDatabase(temp.resolve("retry-generation-unknown.db"))) {
            db.insertPendingRefund(new CookingDatabase.PendingRefundRow(
                    refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));
            CookingOperationJournal journal = db.operationJournal();
            assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                    chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(nonce.toString()));
            assertTrue(journal.markOperationUnknown(nonce.toString(), "AI_PATH_FAILED"));
            assertTrue(journal.beginOperation(generateOp, nonce.toString(), "GENERATE",
                    "GENERATE", "-", "-", nonce.toString(), player.toString(),
                    "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(generateOp));
            assertTrue(journal.markOperationUnknown(generateOp, "AI_PATH_FAILED"));
            assertTrue(journal.beginOperation(refundChildId, nonce.toString(), "REFUND", "REFUND",
                    "-", refundKey, refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(refundChildId));
            assertTrue(journal.markOperationUnknown(refundChildId, "REFUND_FAILED"));

            assertEquals(0, economy.retryPendingRefundsAsync(db, player).join(),
                    "generation unknown: pending refund is held, never re-issued");
            assertEquals(0, currency.sourceCalls,
                    "no refund posting attempted while generation is UNKNOWN");
            assertEquals(100_000L, currency.balanceMinor);
            assertEquals(1, db.listAllPendingRefunds().size(), "pending refund row retained");

            // Authoritative AI_FAILED resolution: the legitimate same-key retry now drains.
            assertTrue(journal.markOperationDenied(generateOp, "AI_FAILED"));
            assertEquals(1, economy.retryPendingRefundsAsync(db, player).join(),
                    "AI_FAILED proof restores the legitimate REFUND_FAILED retry");
            assertEquals(110_000L, currency.balanceMinor, "exactly one refund landed");
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count());
        }
    }

    @Test
    void reconcileConfirmedChargeRefundsViaCompensationChildAndCompensatesParent() throws Exception {
        // B-271 revised §8.3/§8.7: reconcile replays the charge by the SAME key; only after
        // the charge is ledger-confirmed does it refund, via a separate compensation child
        // (deterministic id, parent link, fixed refund key, durable REFUND_PENDING before
        // the single send). Only the child's CONFIRMED records COMPENSATED on the parent —
        // expectation updated from the pre-revision CONFIRMED because §8.1 COMPENSATED is
        // the parent result after a confirmed compensation and must not erase the charge.
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        long now = 1_700_001_250_000L;

        assertTrue(economy.chargeSinkWithKeyAsync(player, 100L, chargeKey, CookingEconomy.SINK_REASON).join().ok());
        assertEquals(90_000L, currency.balanceMinor);

        try (CookingDatabase db = new CookingDatabase(temp.resolve("reconcile-compensated.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));
            assertTrue(db.operationJournal().beginOperation(nonce.toString(), "AI_CHARGE",
                    chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(db.operationJournal().markOperationProcessing(nonce.toString()));
            // B-271追加修正: COMPENSATEDへの解決もAI_FAILED証明を前提とする。
            seedAiFailedGeneration(db, nonce, chargeKey, refundKey, player.toString(), now);

            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(100_000L, currency.balanceMinor, "confirmed charge refunded to net zero");
            assertTrue(db.listAllPendingAiCharges().isEmpty());
            assertTrue(db.listAllPendingRefunds().isEmpty());
            assertEquals(1, currency.ops.stream().filter(chargeKey::equals).count(),
                    "charge replayed by same key only, posted once");
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count(),
                    "refund posted exactly once, by the compensation child");

            var byCharge = db.operationJournal().findOperationsByChargeKey(chargeKey);
            assertEquals(1, byCharge.size(), "only the parent charge op carries the charge key");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.COMPENSATED,
                    byCharge.get(0).status(),
                    "revised §8.1: parent result is COMPENSATED after the compensation child confirms");
            var children = db.operationJournal().findChildren(nonce.toString());
            assertEquals(2, children.size(),
                    "GENERATE (seeded AI_FAILED) and REFUND compensation children");
            assertTrue(children.stream().anyMatch(child -> "GENERATE".equals(child.kind())
                            && child.status() == dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.DENIED
                            && "AI_FAILED".equals(child.reasonCode())),
                    "seeded GENERATE child remains DENIED/AI_FAILED");
            var refundChildren = children.stream()
                    .filter(child -> "REFUND".equals(child.kind()))
                    .toList();
            assertEquals(1, refundChildren.size(), "exactly one compensation child");
            var refundChild = refundChildren.get(0);
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.refundCompensationOpId(refundKey),
                    refundChild.opId());
            assertEquals("REFUND", refundChild.kind());
            assertEquals(refundKey, refundChild.fixedKey());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.CONFIRMED,
                    refundChild.status());
        }
    }

    @Test
    void reconcileCompensatedHeldUnknownWhileRelatedGenerateStageUnresolved() throws Exception {
        // §8.1 revised (Dot 442df3e2) + B-271追加修正: while a related stage (GENERATE) is
        // still UNKNOWN (AI_PATH_FAILED), reconciliation must not send any refund at all —
        // charge replay OK alone is not proof generation never happened. The parent stays
        // UNKNOWN and the charge row is kept; only after GENERATE is authoritatively
        // DENIED/AI_FAILED does the same-key retry refund exactly once and record
        // COMPENSATED on the parent, never overwriting any confirmed stage.
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        String generateOp = dev.fugu.cooking.db.CookingOperationJournal.stageOpId(
                nonce.toString(), "GENERATE");
        String refundChildId = dev.fugu.cooking.db.CookingOperationJournal
                .refundCompensationOpId(refundKey);
        long now = 1_700_001_350_000L;
        Path dbPath = temp.resolve("reconcile-compensated-unresolved.db");

        assertTrue(economy.chargeSinkWithKeyAsync(player, 100L, chargeKey,
                CookingEconomy.SINK_REASON).join().ok());
        assertEquals(90_000L, currency.balanceMinor);

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));
            var journal = db.operationJournal();
            assertTrue(journal.beginOperation(nonce.toString(), "AI_CHARGE",
                    chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(nonce.toString()));
            assertTrue(journal.beginOperation(generateOp, nonce.toString(), "GENERATE",
                    "GENERATE", "-", "-", nonce.toString(), player.toString(),
                    "ai_overflow", 100L, now));
            assertTrue(journal.markOperationProcessing(generateOp));
            assertTrue(journal.markOperationUnknown(generateOp, "AI_PATH_FAILED"));

            // Pass 1: charge replay is OK, but GENERATE is unresolved (AI_PATH_FAILED), so
            // no refund is sent at all; the parent is retained UNKNOWN and the row is kept.
            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join(),
                    "unresolved related stage: nothing resolves, nothing refunds");
            assertEquals(90_000L, currency.balanceMinor,
                    "no refund landed while generation outcome is unknown");
            assertEquals(0, currency.ops.stream().filter(refundKey::equals).count(),
                    "no refund posting without AI_FAILED proof");
            assertEquals(1, db.listAllPendingAiCharges().size(), "charge row kept for retry");
            var heldParent = journal.findOperationsByChargeKey(chargeKey);
            assertEquals(1, heldParent.size());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    heldParent.get(0).status(),
                    "parent stays UNKNOWN while GENERATE is unresolved");
            assertEquals("GENERATION_UNKNOWN", heldParent.get(0).reasonCode());
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN,
                    journal.readOperation(generateOp).orElseThrow().status(),
                    "the unresolved stage itself is preserved, never overwritten");
            assertEquals("AI_PATH_FAILED",
                    journal.readOperation(generateOp).orElseThrow().reasonCode(),
                    "the recorded unknown reason is preserved, not overwritten");
            assertTrue(journal.readOperation(refundChildId).isEmpty(),
                    "no compensation child is even begun without AI_FAILED proof");

            // Pass 2: same-key retry still sends nothing while the stage is unresolved.
            assertEquals(0, economy.reconcilePendingChargesAsync(db, player).join());
            assertEquals(0, currency.ops.stream().filter(refundKey::equals).count(),
                    "no refund posting while the stage is unresolved");
            assertEquals(90_000L, currency.balanceMinor);
            assertEquals(1, db.listAllPendingAiCharges().size());

            // Authoritative resolution of the related stage, then the retry completes:
            // the refund lands exactly once via the compensation child and the parent
            // records COMPENSATED.
            assertTrue(journal.markOperationDenied(generateOp, "AI_FAILED"));
            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join(),
                    "AI_FAILED proof + compensation CONFIRMED resolves the row");
            assertEquals(100_000L, currency.balanceMinor, "the single refund landed once");
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count(),
                    "still exactly one refund posting in total");
            assertTrue(db.listAllPendingAiCharges().isEmpty());
            var compensated = journal.findOperationsByChargeKey(chargeKey);
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.COMPENSATED,
                    compensated.get(0).status());
            assertEquals(refundChildId, compensated.get(0).compensatedBy());
            assertEquals(chargeKey, compensated.get(0).chargeKey(),
                    "the original charge effect is not erased");
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.DENIED,
                    journal.readOperation(generateOp).orElseThrow().status());
        }

        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            assertFalse(reopened.operationJournal().isDegraded(),
                    "the gated history reloads cleanly after restart");
            var parent = reopened.operationJournal().findOperationsByChargeKey(chargeKey);
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.COMPENSATED,
                    parent.get(0).status());
        }
    }

    @Test
    void reconcileRefundCommitUnknownMigratesToPendingAndHoldsOperationUnknown() throws Exception {
        // B-271 §8.3/§8.7 boundary: the charge is ledger-confirmed, the refund commits
        // but its response is lost (COMMIT_UNKNOWN). Reconcile migrates the obligation
        // to pending_refunds, retains the operation UNKNOWN/REFUND_UNKNOWN, and the
        // refund retry must not post it a second time or count it as refunded.
        FakeCurrencyService currency = new FakeCurrencyService(100_000L);
        CookingEconomy economy = economyWith(currency);
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        String chargeKey = "cook-sink-ai_overflow-" + nonce;
        String refundKey = "cook-refund-ai_overflow-" + nonce;
        long now = 1_700_001_300_000L;

        assertTrue(economy.chargeSinkWithKeyAsync(player, 100L, chargeKey, CookingEconomy.SINK_REASON).join().ok());
        assertEquals(90_000L, currency.balanceMinor);

        try (CookingDatabase db = new CookingDatabase(temp.resolve("reconcile-refund-unknown.db"))) {
            db.insertPendingAiCharge(new CookingDatabase.PendingAiChargeRow(
                    chargeKey, refundKey, player.toString(), 100L,
                    CookingEconomy.AI_OVERFLOW_REFUND_REASON, now));
            // B-271 revised §8.3: operation records live in the separate operation journal.
            assertTrue(db.operationJournal().beginOperation(nonce.toString(), "AI_CHARGE",
                    chargeKey, refundKey, player.toString(), "ai_overflow", 100L, now));
            assertTrue(db.operationJournal().markOperationProcessing(nonce.toString()));
            seedAiFailedGeneration(db, nonce, chargeKey, refundKey, player.toString(), now);

            currency.sourceUnknownAfterCommit = true;
            assertEquals(1, economy.reconcilePendingChargesAsync(db, player).join(),
                    "charge row migrates to a pending refund under the same refund key");
            assertEquals(100_000L, currency.balanceMinor, "the (silently committed) refund landed once");
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count());
            assertTrue(db.listAllPendingAiCharges().isEmpty());
            assertEquals(1, db.listAllPendingRefunds().size());
            var ops = db.operationJournal().findOperationsByChargeKey(chargeKey);
            assertEquals(dev.fugu.cooking.db.CookingOperationJournal.OperationStatus.UNKNOWN, ops.get(0).status());
            assertEquals("REFUND_UNKNOWN", ops.get(0).reasonCode());

            int sourceCallsBefore = currency.sourceCalls;
            assertEquals(0, economy.retryPendingRefundsAsync(db, player).join(),
                    "commit-unknown refund is held, never blindly re-issued or counted");
            assertEquals(sourceCallsBefore, currency.sourceCalls, "no second refund posting attempted");
            assertEquals(1, db.listAllPendingRefunds().size(), "pending refund row retained");
            assertEquals(100_000L, currency.balanceMinor);
            assertEquals(1, currency.ops.stream().filter(refundKey::equals).count(),
                    "refund posted exactly once across the whole incident");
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

    @Test
    void bridgeQueuePendingDeliveryFallsBackToDurabilityJournalWhenDbInsertFails() throws Exception {
        // B-271追加修正 regression: CookingCompanionBridge.queuePendingDeliverySafe must not
        // drop a paid delivery when the pending_deliveries INSERT fails; the obligation
        // retires to the durability journal instead. Prod static path, real DB, and a
        // SQLite trigger fault injected on a second connection (same pattern as the
        // pending_ai_charges trigger tests in CookingAiAndServiceTest). The bridge method
        // is package-private in dev.fugu.cooking.companion, so it is invoked reflectively.
        UUID player = UUID.randomUUID();
        UUID nonce = UUID.randomUUID();
        Path dbPath = temp.resolve("bridge-queue-fallback.db");
        var queueMethod = Class.forName("dev.fugu.cooking.companion.CookingCompanionBridge")
                .getDeclaredMethod("queuePendingDeliverySafe", CookingDatabase.class, Logger.class,
                        UUID.class, UUID.class, String.class, String.class, long.class);
        queueMethod.setAccessible(true);
        Logger logger = Logger.getLogger(CookingEconomyTest.class.getName());

        try (CookingDatabase db = new CookingDatabase(dbPath)) {
            executeSql(db, "CREATE TRIGGER fail_pending_delivery_insert BEFORE INSERT "
                    + "ON pending_deliveries BEGIN SELECT RAISE(ABORT, 'disk full (injected)'); END");
            queueMethod.invoke(null, db, logger, player, nonce, "seasoning", "secret_dashi", 100L);

            assertEquals(0L, queryCount(db, "SELECT COUNT(*) FROM pending_deliveries WHERE id = '"
                    + nonce + "'"), "DB INSERT really failed");
            var fallbacks = db.durabilityJournal().readPendingDeliveryFallbacks(player);
            assertEquals(1, fallbacks.size(), "paid delivery retired to the durability journal");
            var row = fallbacks.get(0);
            assertEquals(nonce.toString(), row.id());
            assertEquals(player.toString(), row.playerUuid());
            assertEquals("seasoning", row.itemKind());
            assertEquals("secret_dashi", row.itemId());
            assertEquals(1, row.amount());
            assertEquals(100L, row.coinsPaid());

            // Fault clears: the normal pending_deliveries path queues again, no new fallback.
            executeSql(db, "DROP TRIGGER IF EXISTS fail_pending_delivery_insert");
            UUID nonce2 = UUID.randomUUID();
            queueMethod.invoke(null, db, logger, player, nonce2, "seed", "rice", 100L);
            assertEquals(1L, queryCount(db, "SELECT COUNT(*) FROM pending_deliveries WHERE id = '"
                    + nonce2 + "'"), "recovered DB path queues normally again");
            assertEquals(1, db.durabilityJournal().readPendingDeliveryFallbacks(player).size(),
                    "no new fallback after recovery");
        }

        try (CookingDatabase reopened = new CookingDatabase(dbPath)) {
            var fallbacks = reopened.durabilityJournal().readPendingDeliveryFallbacks(player);
            assertEquals(1, fallbacks.size(), "journal fallback survives restart");
            assertEquals(nonce.toString(), fallbacks.get(0).id());
            assertEquals(2, reopened.listPendingDeliveries(player).size(),
                    "merged delivery view carries the DB row plus the journal fallback");
        }
    }

    @Test
    void bridgeSeedAndSeasoningSyncDispatchFailureRetainsUnknownOperation() throws Exception {
        // B-271追加修正 regression: a synchronous throw from the seed/seasoning charge
        // dispatch (economy.chargeSeedAsync / chargeSeasoningAsync throwing before any
        // future is returned) must retain the ONLINE_PURCHASE op as recorded
        // UNKNOWN/CHARGE_DISPATCH_FAILED with the 確認中 notice -- never stranded
        // PROCESSING, never the plain ERROR refusal. Prod handler path
        // (CookingCompanionBridge.handleShopBuy, invoked reflectively from this package)
        // on a real DB + operation journal. The lightweight test-constructor bridge has a
        // null economy, so the dispatch dereference throws synchronously at exactly the
        // guarded call; the fake player is offline so snapshot pushes are no-ops in the
        // unit environment while dispatch, journaling, and the catch block run for real.
        UUID player = UUID.randomUUID();
        try (CookingDatabase db = new CookingDatabase(temp.resolve("bridge-sync-dispatch.db"))) {
            Object bridge = newBridge(openGateConfig(), db);
            Object st = newSessionState(bridge);
            Player fakePlayer = fakePlayerOffline(player);

            invokeHandleShopBuy(bridge, fakePlayer, st, "seed:rice");
            invokeHandleShopBuy(bridge, fakePlayer, st, "seasoning:secret_dashi");

            var ops = db.operationJournal().readOperations().stream()
                    .filter(op -> "ONLINE_PURCHASE".equals(op.kind()))
                    .toList();
            assertEquals(2, ops.size(), "one begun op per purchase attempt: " + ops);
            assertTrue(ops.stream().allMatch(op ->
                    op.status() == CookingOperationJournal.OperationStatus.UNKNOWN
                            && "CHARGE_DISPATCH_FAILED".equals(op.reasonCode())
                            && player.toString().equals(op.playerUuid())
                            && op.coins() == 100L), "both ops retained UNKNOWN/CHARGE_DISPATCH_FAILED: " + ops);
            assertTrue(ops.stream().allMatch(op ->
                    db.operationJournal().readRecordedOperation(op.opId()).orElseThrow().status()
                            == CookingOperationJournal.OperationStatus.UNKNOWN),
                    "UNKNOWN is recorded durably, not only effective: " + ops);
            assertEquals(Set.of("seed_rice", "seasoning_secret_dashi"),
                    ops.stream().map(CookingOperationJournal.OperationRecord::itemKey)
                            .collect(java.util.stream.Collectors.toUnmodifiableSet()));
            assertTrue(db.listPendingDeliveries(player).isEmpty(),
                    "nothing is handed over or queued on a dispatch failure");

            var noticeField = st.getClass().getDeclaredField("notice");
            noticeField.setAccessible(true);
            assertTrue(String.valueOf(noticeField.get(st)).contains("確認中"),
                    "pending-confirmation notice, distinct from the pre-charge ERROR refusal");
        }
    }

    private static Object newBridge(CookingConfig cfg, CookingDatabase db) throws Exception {
        var bridgeClass = Class.forName("dev.fugu.cooking.companion.CookingCompanionBridge");
        var ctor = bridgeClass.getDeclaredConstructor(CookingConfig.class, CookingDatabase.class);
        ctor.setAccessible(true);
        return ctor.newInstance(cfg, db);
    }

    private static Object newSessionState(Object bridge) throws Exception {
        var sessionClass = Class.forName(bridge.getClass().getName() + "$SessionState");
        var ctor = sessionClass.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    private static void invokeHandleShopBuy(Object bridge, Player player, Object st, String sku)
            throws Exception {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("sku", sku);
        var method = bridge.getClass().getDeclaredMethod(
                "handleShopBuy", Player.class, st.getClass(), Map.class);
        method.setAccessible(true);
        method.invoke(bridge, player, st, msg);
    }

    private static Player fakePlayerOffline(UUID uuid) {
        return (Player) Proxy.newProxyInstance(
                CookingEconomyTest.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getUniqueId":
                            return uuid;
                        case "getName":
                            return "Tester";
                        case "isOnline":
                            return false;
                        case "isOp":
                        case "hasPermission":
                        case "isDead":
                            return false;
                        case "toString":
                            return "FakePlayer";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return args != null && args.length > 0 && proxy == args[0];
                        default:
                            Class<?> type = method.getReturnType();
                            if (!type.isPrimitive()) {
                                return null;
                            }
                            if (type == boolean.class) {
                                return false;
                            }
                            if (type == char.class) {
                                return '\0';
                            }
                            if (type == long.class) {
                                return 0L;
                            }
                            if (type == double.class) {
                                return 0.0d;
                            }
                            if (type == float.class) {
                                return 0.0f;
                            }
                            return 0;
                    }
                });
    }

    private static CookingConfig openGateConfig() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("shop.require-food-trader-unlock", false);
        return CookingConfig.fromConfig(yaml);
    }

    private static long queryCount(CookingDatabase db, String sql) throws Exception {
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + db.dbFile());
             java.sql.Statement st = conn.createStatement();
             java.sql.ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next(), "count query returns a row");
            return rs.getLong(1);
        }
    }

    private static final class FakeCurrencyService implements CurrencyService {
        long balanceMinor;
        boolean failSource;
        boolean sinkUnknown;
        /** B-271 §8.7: commit the source refund but report COMMIT_UNKNOWN (response loss). */
        boolean sourceUnknownAfterCommit;
        int sourceCalls;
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
            sourceCalls++;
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
            if (sourceUnknownAfterCommit) {
                return PostingResult.error(FuguErrorCode.COMMIT_UNKNOWN);
            }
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
