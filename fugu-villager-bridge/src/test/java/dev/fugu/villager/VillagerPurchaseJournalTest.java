package dev.fugu.villager;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * e1916442 conditional P1: the purchase journal durably holds every charge as {@code PREPARED}
 * (order id + original charge key + derived refund key) before it is sent, so non-terminal
 * orders survive a restart and keep their player blocked, while terminal orders clear. {@code
 * REFUND_PENDING} stays bound to the original charge key and its fixed derived refund key.
 */
class VillagerPurchaseJournalTest {

    @TempDir Path tempDir;

    private Path dbPath() {
        return tempDir.resolve("purchase-orders.db");
    }

    private static String player() {
        return UUID.randomUUID().toString();
    }

    private static VillagerPurchaseJournal.OrderRecord prepared(
            String orderId, String playerUuid, String chargeKey, long createdAtMs) {
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                playerUuid,
                "fixed",
                "trader-a:item-1",
                500L,
                chargeKey,
                chargeKey + "-refund-0",
                null,
                VillagerPurchaseJournal.State.PREPARED,
                "",
                createdAtMs,
                createdAtMs,
                null,
                "",
                VillagerPurchaseJournal.MaterialReturnState.NONE);
    }

    /**
     * Barter PREPARED record carrying the <em>planned</em> give snapshot + ACQUISITION_PENDING
     * (受付9c895062 P1-1: recorded before any inventory removal; the actual consumed snapshot
     * replaces it only via markAcquiredPendingReturn).
     */
    private static VillagerPurchaseJournal.OrderRecord barterPrepared(
            String orderId, String playerUuid, String chargeKey, String snapshot, long createdAtMs) {
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                playerUuid,
                "barter",
                "villager:v1:0",
                300L,
                chargeKey,
                chargeKey + "-refund-0",
                null,
                VillagerPurchaseJournal.State.PREPARED,
                "",
                createdAtMs,
                createdAtMs,
                null,
                snapshot,
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING);
    }

    /**
     * Coin-0 (item-only) barter PREPARED record: price 0 with unique charge/refund keys, the
     * planned give snapshot and ACQUISITION_PENDING — the durable record item-only settlement
     * commits before any inventory removal (same shape as the charged barter order at price 0;
     * no charge/refund posting is ever sent for it).
     */
    private static VillagerPurchaseJournal.OrderRecord coin0BarterPrepared(
            String orderId, String playerUuid, String chargeKey, String snapshot, long createdAtMs) {
        return new VillagerPurchaseJournal.OrderRecord(
                orderId,
                playerUuid,
                "barter",
                "villager:v1:0",
                0L,
                chargeKey,
                chargeKey + "-refund-0",
                null,
                VillagerPurchaseJournal.State.PREPARED,
                "",
                createdAtMs,
                createdAtMs,
                null,
                snapshot,
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING);
    }

    /**
     * Operator-approved first run: writes the one-time init-approval file explicitly (never a
     * bypass), then calls {@code initializeNew(db, approval)}, which consumes it on success
     * (受付bf019c00 P1-1).
     */
    private static VillagerPurchaseJournal initializeAt(Path db) {
        try {
            writeValidApproval(db);
            return VillagerPurchaseJournal.initializeNew(
                    db, VillagerPurchaseJournal.initApprovalFileFor(db));
        } catch (java.io.IOException ex) {
            throw new AssertionError("test init-approval setup failed for " + db, ex);
        }
    }

    private static Path writeValidApproval(Path db) throws java.io.IOException {
        return writeValidApproval(db, UUID.randomUUID().toString());
    }

    /** Bound V2 approval (environment + purpose + one-time nonce) for exactly {@code db}. */
    private static Path writeValidApproval(Path db, String nonce) throws java.io.IOException {
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        if (approval.getParent() != null) {
            Files.createDirectories(approval.getParent());
        }
        Files.writeString(
                approval, VillagerPurchaseJournal.formatInitApproval(db, nonce), StandardCharsets.UTF_8);
        return approval;
    }

    /** Genuine first run: the only path that creates the journal (受付8ecaa77c P1-1). */
    private VillagerPurchaseJournal initializeJournal() {
        return initializeAt(dbPath());
    }

    // Raw read helpers use immutable=1: a plain mode=ro open of a WAL database leaves an empty
    // -wal/-shm residue that strict openExisting then refuses, polluting the scenario under test.
    private static String queryMetaToken(Path db) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection conn =
                        DriverManager.getConnection(
                                "jdbc:sqlite:" + db.toAbsolutePath().toUri() + "?mode=ro&immutable=1");
                Statement st = conn.createStatement();
                var rs = st.executeQuery("SELECT generation_token FROM purchase_journal_meta")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    private static String queryOrderState(Path db, String orderId) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection conn =
                        DriverManager.getConnection(
                                "jdbc:sqlite:" + db.toAbsolutePath().toUri() + "?mode=ro&immutable=1");
                var ps =
                        conn.prepareStatement(
                                "SELECT state FROM purchase_orders WHERE order_id=?")) {
            ps.setString(1, orderId);
            try (var rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Normal restart: constructor = openExisting, creates nothing. */
    private VillagerPurchaseJournal reopenJournal() {
        return new VillagerPurchaseJournal(dbPath());
    }

    /** Raw-SQLite tampering for foreign generation/schema/user_version scenarios. */
    private static void tamper(Path db, String sql) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
                Statement st = conn.createStatement()) {
            st.execute(sql);
        }
    }

    private static List<String> pendingOrderIds(VillagerPurchaseJournal journal) {
        return journal.listPending().stream()
                .map(VillagerPurchaseJournal.OrderRecord::orderId)
                .toList();
    }

    @Test
    void preparedIsDurablyStoredAndReadableFromNewInstance() {
        String orderId = "order-prepared-1";
        String playerUuid = player();
        String chargeKey = "trader-buy-t1-" + playerUuid + "-1-abc";
        VillagerPurchaseJournal journal = initializeJournal();
        VillagerPurchaseJournal.OrderRecord stored =
                journal.createPrepared(prepared(orderId, playerUuid, chargeKey, 1_000L));
        assertEquals(VillagerPurchaseJournal.State.PREPARED, stored.state());
        assertEquals(null, stored.deliveredAtMsOrNull(), "new orders start undelivered");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord readBack =
                reopened.findById(orderId).orElseThrow();
        assertEquals(playerUuid, readBack.playerUuid());
        assertEquals("fixed", readBack.kind());
        assertEquals("trader-a:item-1", readBack.targetInfo());
        assertEquals(500L, readBack.priceMinor());
        assertEquals(chargeKey, readBack.chargeKey());
        assertEquals(chargeKey + "-refund-0", readBack.refundKey());
        assertEquals(VillagerPurchaseJournal.State.PREPARED, readBack.state());
        assertTrue(readBack.isPending());
        assertFalse(readBack.isTerminal());
        assertEquals(1_000L, readBack.createdAtMs());
        assertEquals(
                readBack,
                reopened.findByChargeKey(chargeKey).orElseThrow(),
                "the original charge key resolves the same durable order");
        reopened.close();
    }

    @Test
    void nonTerminalStatesRemainPendingAfterRestart() {
        String playerUuid = player();
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-prepared", playerUuid, "charge-prepared", 1_000L));

        journal.createPrepared(prepared("order-confirmed", playerUuid, "charge-confirmed", 2_000L));
        assertTrue(journal.markChargeConfirmed("order-confirmed", "charge_confirmed", 2_100L));

        journal.createPrepared(prepared("order-refunding", playerUuid, "charge-refunding", 3_000L));
        assertTrue(journal.markChargeConfirmed("order-refunding", "charge_confirmed", 3_100L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-refunding", "charge-refunding-refund-0", 500L,
                        "trader_buy_refund", 3_200L));
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        List<String> pending = pendingOrderIds(reopened);
        assertEquals(
                List.of("order-prepared", "order-confirmed", "order-refunding"),
                pending,
                "PREPARED/CHARGE_CONFIRMED/REFUND_PENDING all survive as pending");
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                reopened.findById("order-prepared").orElseThrow().state());
        assertEquals(
                VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                reopened.findById("order-confirmed").orElseThrow().state());
        assertEquals(
                VillagerPurchaseJournal.State.REFUND_PENDING,
                reopened.findById("order-refunding").orElseThrow().state());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "the player stays blocked for re-acceptance after restart");
        assertFalse(reopened.hasPendingForPlayer(player()));
        reopened.close();
    }

    @Test
    void terminalStatesClearPendingAfterRestart() {
        String completedPlayer = player();
        String refundedPlayer = player();
        String rejectedPlayer = player();
        VillagerPurchaseJournal journal = initializeJournal();

        journal.createPrepared(prepared("order-completed", completedPlayer, "charge-done", 1_000L));
        assertTrue(journal.markChargeConfirmed("order-completed", "charge_confirmed", 1_100L));
        assertTrue(journal.markCompleted("order-completed", "delivered", 1_200L));

        journal.createPrepared(prepared("order-refunded", refundedPlayer, "charge-ref", 2_000L));
        assertTrue(journal.markChargeConfirmed("order-refunded", "charge_confirmed", 2_100L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-refunded", "charge-ref-refund-0", 500L, "trader_buy_refund", 2_200L));
        assertTrue(journal.markRefunded("order-refunded", "refund_confirmed", 2_300L));

        journal.createPrepared(prepared("order-rejected", rejectedPlayer, "charge-rej", 3_000L));
        assertTrue(
                journal.markRejected(
                        "order-rejected", "rejected_uncharged:VALIDATION_FAILED", 3_100L));
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertTrue(reopened.listPending().isEmpty(), "no terminal order stays pending");
        assertFalse(reopened.hasPendingForPlayer(completedPlayer));
        assertFalse(reopened.hasPendingForPlayer(refundedPlayer));
        assertFalse(reopened.hasPendingForPlayer(rejectedPlayer));
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                reopened.findById("order-completed").orElseThrow().state());
        assertEquals(
                VillagerPurchaseJournal.State.REFUNDED,
                reopened.findById("order-refunded").orElseThrow().state());
        assertEquals(
                VillagerPurchaseJournal.State.REJECTED,
                reopened.findById("order-rejected").orElseThrow().state());
        reopened.close();
    }

    @Test
    void refundPendingBindsOriginalChargeKeyAndFixedRefundKey() {
        String playerUuid = player();
        String chargeKey = "villager-123-0-" + playerUuid + "-xyz";
        String refundKey = chargeKey + "-refund-0";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-refund-bind", playerUuid, chargeKey, 1_000L));
        assertTrue(journal.markChargeConfirmed("order-refund-bind", "charge_confirmed", 1_100L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-refund-bind", refundKey, 500L, "villager_oracle_buy_refund", 1_200L));
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord byId =
                reopened.findById("order-refund-bind").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REFUND_PENDING, byId.state());
        assertEquals(chargeKey, byId.chargeKey(), "refund stays linked to the original charge");
        assertEquals(refundKey, byId.refundKey(), "refund uses the fixed derived key");
        assertEquals(
                VillagerPurchaseService.refundIdempotencyKey(chargeKey, 0), byId.refundKey());
        assertEquals(500L, byId.refundPriceMinorOrNull());
        VillagerPurchaseJournal.OrderRecord byChargeKey =
                reopened.findByChargeKey(chargeKey).orElseThrow();
        assertEquals(byId, byChargeKey);
        assertTrue(reopened.hasPendingForPlayer(playerUuid));
        reopened.close();
    }

    @Test
    void refundPendingLocksFirstKeyAndPriceAgainstRebinding() {
        // P2-1: once REFUND_PENDING, only the same refundKey + same refundPrice succeeds
        // (idempotently); any other key/price is refused with the stored row preserved.
        // The first entry must also keep the PREPARED fixed derived key (index 0), so a
        // companion-style partial refund binds that key with the remaining amount.
        String playerUuid = player();
        String chargeKey = "charge-lock";
        String refundKey = chargeKey + "-refund-0";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-lock", playerUuid, chargeKey, 1_000L));
        assertTrue(journal.markChargeConfirmed("order-lock", "charge_confirmed", 1_100L));

        // First entry with a non-PREPARED key is refused and binds nothing.
        assertFalse(
                journal.transitionToRefundPending(
                        "order-lock", chargeKey + "-refund-1", 500L, "wrong_key", 1_150L));
        VillagerPurchaseJournal.OrderRecord stillConfirmed =
                journal.findById("order-lock").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, stillConfirmed.state());
        assertEquals(refundKey, stillConfirmed.refundKey());
        assertEquals(null, stillConfirmed.refundPriceMinorOrNull());

        // Partial amount (200 of the 500 price) under the fixed PREPARED key binds once.
        assertTrue(
                journal.transitionToRefundPending(
                        "order-lock", refundKey, 200L, "companion_partial_refund", 1_200L));
        VillagerPurchaseJournal.OrderRecord locked =
                journal.findById("order-lock").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REFUND_PENDING, locked.state());
        assertEquals(chargeKey, locked.chargeKey());
        assertEquals(refundKey, locked.refundKey());
        assertEquals(200L, locked.refundPriceMinorOrNull());

        // Same key + same price: idempotent success, stored row preserved exactly.
        assertTrue(
                journal.transitionToRefundPending(
                        "order-lock", refundKey, 200L, "companion_partial_refund_retry", 1_300L));
        assertEquals(locked, journal.findById("order-lock").orElseThrow());

        // Different key, different price, and different both: refused, original kept.
        assertFalse(
                journal.transitionToRefundPending(
                        "order-lock", chargeKey + "-refund-1", 200L, "rebind_key", 1_400L));
        assertFalse(
                journal.transitionToRefundPending(
                        "order-lock", refundKey, 500L, "rebind_price", 1_500L));
        assertFalse(
                journal.transitionToRefundPending(
                        "order-lock", chargeKey + "-refund-9", 500L, "rebind_both", 1_600L));
        assertEquals(
                locked,
                journal.findById("order-lock").orElseThrow(),
                "refused rebinding attempts preserve the locked record");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertEquals(
                locked,
                reopened.findById("order-lock").orElseThrow(),
                "the locked refund obligation survives restart unchanged");
        reopened.close();
    }

    @Test
    void transitionsAreDurableAndTerminalOrdersNeverMove() {
        String playerUuid = player();
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-transitions", playerUuid, "charge-trans", 1_000L));

        // Illegal jump from PREPARED straight to a terminal delivery state is refused.
        assertFalse(journal.markCompleted("order-transitions", "delivered", 1_050L));
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                journal.findById("order-transitions").orElseThrow().state());

        assertTrue(journal.markChargeConfirmed("order-transitions", "charge_confirmed", 1_100L));
        assertTrue(journal.markCompleted("order-transitions", "delivered", 1_200L));
        // Idempotent re-record of the same terminal state succeeds; any other move is refused.
        assertTrue(journal.markCompleted("order-transitions", "delivered", 1_300L));
        assertFalse(journal.markRefunded("order-transitions", "refund_confirmed", 1_400L));
        assertFalse(
                journal.transitionToRefundPending(
                        "order-transitions", "charge-trans-refund-0", 500L, "late", 1_500L));
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord readBack =
                reopened.findById("order-transitions").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.COMPLETED, readBack.state());
        assertEquals(1_000L, readBack.createdAtMs(), "creation time never moves");
        assertEquals("delivered", readBack.reason());
        assertTrue(readBack.updatedAtMs() >= 1_200L, "transition time is durable");
        reopened.close();
    }

    @Test
    void doubleCreationAndRestartAreIdempotent() {
        String playerUuid = player();
        VillagerPurchaseJournal.OrderRecord record =
                prepared("order-idem", playerUuid, "charge-idem", 1_000L);
        VillagerPurchaseJournal first = initializeJournal();
        VillagerPurchaseJournal.OrderRecord created = first.createPrepared(record);
        // Re-creating the identical PREPARED order returns the stored row, never a duplicate.
        assertEquals(created, first.createPrepared(record));
        assertEquals(1, first.listAll().size());

        // A second live instance on the same database (restart overlap) sees and preserves it.
        VillagerPurchaseJournal second = new VillagerPurchaseJournal(dbPath());
        assertEquals(created, second.createPrepared(record));
        assertEquals(1, second.listAll().size());
        second.close();
        second.close(); // close is idempotent
        first.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertEquals(List.of("order-idem"), pendingOrderIds(reopened));
        assertEquals(created, reopened.findById("order-idem").orElseThrow());
        reopened.close();
        // A closed journal fails closed instead of trading against the database.
        assertThrows(IllegalStateException.class, reopened::listPending);
    }

    // 受付8ecaa77c conditional P1-1: a deleted DB must never be silently recreated as an
    // empty journal (which would lose the pending order and allow re-charge/re-acceptance).
    @Test
    void deletedDatabaseFailsClosedWithoutRecreatingOrTouchingOriginals() throws Exception {
        String playerUuid = player();
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-deleted-db", playerUuid, "charge-deleted", 1_000L));
        journal.close();

        Path marker = VillagerPurchaseJournal.markerFileFor(dbPath());
        byte[] markerBefore = Files.readAllBytes(marker);
        Path backup = tempDir.resolve("purchase-orders.db.backup");
        Files.move(dbPath(), backup);

        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(dbPath()),
                "DB missing but marker present is not a first run: fail closed");
        assertThrows(
                IllegalStateException.class,
                () -> new VillagerPurchaseJournal(dbPath()),
                "the plain constructor is openExisting too: it must not recreate the DB");
        assertFalse(Files.exists(dbPath()), "no empty DB was recreated");
        assertArrayEquals(markerBefore, Files.readAllBytes(marker), "marker untouched");
        assertTrue(Files.exists(backup), "the original DB bytes survive at the moved location");
        // Service-equivalent gate: without a usable journal no charge is ever sent.
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, true));
        assertFalse(
                VillagerPurchaseJournal.isUninitialized(dbPath()),
                "marker-present/DB-absent is never a genuine first run");
    }

    @Test
    void corruptDatabaseFailsClosedAndPreservesBytes() throws Exception {
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-corrupt", player(), "charge-corrupt", 1_000L));
        journal.close();

        byte[] garbage = "not a sqlite database at all".getBytes(StandardCharsets.UTF_8);
        Files.write(dbPath(), garbage);
        Path marker = VillagerPurchaseJournal.markerFileFor(dbPath());
        byte[] markerBefore = Files.readAllBytes(marker);

        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(dbPath()));
        assertArrayEquals(garbage, Files.readAllBytes(dbPath()), "corrupt DB bytes unchanged");
        assertArrayEquals(markerBefore, Files.readAllBytes(marker), "marker unchanged");
    }

    @Test
    void missingOrMismatchedMarkerFailsClosedAndPreservesDbBytes() throws Exception {
        // Marker deleted: DB alone is not openable and never "repaired" by a fresh marker.
        Path missingDir = Files.createDirectories(tempDir.resolve("marker-missing"));
        Path missingDb = missingDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal missingJournal = initializeAt(missingDb);
        missingJournal.createPrepared(prepared("order-no-marker", player(), "charge-nm", 1_000L));
        missingJournal.close();
        Files.delete(VillagerPurchaseJournal.markerFileFor(missingDb));
        byte[] dbBeforeMissing = Files.readAllBytes(missingDb);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(missingDb));
        assertArrayEquals(dbBeforeMissing, Files.readAllBytes(missingDb));
        assertFalse(
                Files.exists(VillagerPurchaseJournal.markerFileFor(missingDb)),
                "no marker was recreated");

        // Marker token differs from the DB meta token: another generation, fail closed.
        Path mismatchDir = Files.createDirectories(tempDir.resolve("marker-mismatch"));
        Path mismatchDb = mismatchDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal mismatchJournal =
                initializeAt(mismatchDb);
        mismatchJournal.createPrepared(
                prepared("order-bad-marker", player(), "charge-bm", 1_000L));
        mismatchJournal.close();
        Path mismatchMarker = VillagerPurchaseJournal.markerFileFor(mismatchDb);
        Files.writeString(
                mismatchMarker, UUID.randomUUID() + "\n", StandardCharsets.UTF_8);
        byte[] dbBeforeMismatch = Files.readAllBytes(mismatchDb);
        byte[] markerBeforeMismatch = Files.readAllBytes(mismatchMarker);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(mismatchDb));
        assertArrayEquals(dbBeforeMismatch, Files.readAllBytes(mismatchDb));
        assertArrayEquals(markerBeforeMismatch, Files.readAllBytes(mismatchMarker));
    }

    @Test
    void wrongGenerationUserVersionAndOldSchemaFailClosed() throws Exception {
        // Foreign generation token inside the DB meta table (marker untouched).
        Path genDir = Files.createDirectories(tempDir.resolve("wrong-generation"));
        Path genDb = genDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal genJournal = initializeAt(genDb);
        genJournal.createPrepared(prepared("order-gen", player(), "charge-gen", 1_000L));
        genJournal.close();
        tamper(genDb, "UPDATE purchase_journal_meta SET generation_token='foreign-generation'");
        byte[] genBefore = Files.readAllBytes(genDb);
        assertThrows(
                IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(genDb));
        assertArrayEquals(genBefore, Files.readAllBytes(genDb));

        // Wrong fixed user_version.
        Path verDir = Files.createDirectories(tempDir.resolve("wrong-user-version"));
        Path verDb = verDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal verJournal = initializeAt(verDb);
        verJournal.createPrepared(prepared("order-ver", player(), "charge-ver", 1_000L));
        verJournal.close();
        tamper(verDb, "PRAGMA user_version=99");
        byte[] verBefore = Files.readAllBytes(verDb);
        assertThrows(
                IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(verDb));
        assertArrayEquals(verBefore, Files.readAllBytes(verDb));

        // Old-generation schema (pre-delivered_at_ms/meta), user_version 0, invented marker.
        Path oldDir = Files.createDirectories(tempDir.resolve("old-schema"));
        Path oldDb = oldDir.resolve("purchase-orders.db");
        tamper(
                oldDb,
                "CREATE TABLE purchase_orders (order_id TEXT PRIMARY KEY,"
                        + " player_uuid TEXT NOT NULL, kind TEXT NOT NULL,"
                        + " target_info TEXT NOT NULL DEFAULT '',"
                        + " price_minor INTEGER NOT NULL, charge_key TEXT NOT NULL UNIQUE,"
                        + " refund_key TEXT NOT NULL, refund_price_minor INTEGER,"
                        + " state TEXT NOT NULL, reason TEXT NOT NULL DEFAULT '',"
                        + " created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL)");
        Path oldMarker = VillagerPurchaseJournal.markerFileFor(oldDb);
        Files.writeString(oldMarker, UUID.randomUUID() + "\n", StandardCharsets.UTF_8);
        byte[] oldBefore = Files.readAllBytes(oldDb);
        byte[] oldMarkerBefore = Files.readAllBytes(oldMarker);
        assertThrows(
                IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(oldDb));
        assertArrayEquals(oldBefore, Files.readAllBytes(oldDb), "old DB preserved as-is");
        assertArrayEquals(oldMarkerBefore, Files.readAllBytes(oldMarker));
    }

    @Test
    void isolatedWalOrShmFailsClosedAndPreservesBytes() throws Exception {
        for (String sidecar : new String[] {"-wal", "-shm"}) {
            Path dir = Files.createDirectories(tempDir.resolve("isolated" + sidecar));
            Path db = dir.resolve("purchase-orders.db");
            VillagerPurchaseJournal journal = initializeAt(db);
            journal.createPrepared(prepared("order-iso", player(), "charge-iso", 1_000L));
            journal.close();
            Path stray = dir.resolve("purchase-orders.db" + sidecar);
            byte[] strayBytes = ("isolated" + sidecar).getBytes(StandardCharsets.UTF_8);
            Files.write(stray, strayBytes);
            byte[] dbBefore = Files.readAllBytes(db);
            byte[] markerBefore =
                    Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(db));

            assertThrows(
                    IllegalStateException.class,
                    () -> VillagerPurchaseJournal.openExisting(db),
                    sidecar + " present without any live connection is an unknown state");
            assertArrayEquals(strayBytes, Files.readAllBytes(stray), sidecar + " untouched");
            assertArrayEquals(dbBefore, Files.readAllBytes(db), "DB untouched");
            assertArrayEquals(markerBefore, Files.readAllBytes(markerPath(db)));
        }

        // Sidecar without any DB at all: neither openable nor initializable over.
        Path orphanDir = Files.createDirectories(tempDir.resolve("orphan-wal"));
        Path orphanDb = orphanDir.resolve("purchase-orders.db");
        Path orphanWal = orphanDir.resolve("purchase-orders.db-wal");
        byte[] orphanBytes = "orphan".getBytes(StandardCharsets.UTF_8);
        Files.write(orphanWal, orphanBytes);
        assertFalse(VillagerPurchaseJournal.isUninitialized(orphanDb));
        assertThrows(
                IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(orphanDb));
        // Even with a valid approval: a present WAL piece refuses initialization, unconsumed.
        Path orphanApproval = writeValidApproval(orphanDb);
        byte[] orphanApprovalBefore = Files.readAllBytes(orphanApproval);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(orphanDb, orphanApproval));
        assertArrayEquals(orphanBytes, Files.readAllBytes(orphanWal));
        assertArrayEquals(orphanApprovalBefore, Files.readAllBytes(orphanApproval));
        assertFalse(Files.exists(orphanDb), "still no DB created");
    }

    private static Path markerPath(Path db) {
        return VillagerPurchaseJournal.markerFileFor(db);
    }

    @Test
    void genuineFirstInitializeCreatesMatchingDbAndMarkerAndRefusesExisting() throws Exception {
        assertTrue(VillagerPurchaseJournal.isUninitialized(dbPath()));
        assertFalse(Files.exists(dbPath()));

        // Explicit operator approval: initializeNew succeeds and consumes (deletes) it.
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(dbPath());
        assertFalse(Files.exists(approval));
        VillagerPurchaseJournal journal = initializeJournal();
        assertFalse(Files.exists(approval), "init approval consumed after successful init");
        Path marker = VillagerPurchaseJournal.markerFileFor(dbPath());
        assertTrue(Files.exists(dbPath()));
        assertTrue(Files.exists(marker));
        String markerToken = Files.readString(marker, StandardCharsets.UTF_8).trim();
        assertFalse(markerToken.isBlank());
        assertEquals(markerToken, journal.generationToken());
        // DB meta readback: the same token is committed in the meta table.
        assertEquals(markerToken, queryMetaToken(dbPath()), "DB meta and marker carry the same generation");
        journal.createPrepared(prepared("order-first", player(), "charge-first", 1_000L));
        journal.close();

        byte[] dbBefore = Files.readAllBytes(dbPath());
        byte[] markerBefore = Files.readAllBytes(marker);
        Path approvalAgain = writeValidApproval(dbPath());
        byte[] approvalBefore = Files.readAllBytes(approvalAgain);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(dbPath(), approvalAgain),
                "an existing journal is never re-initialized over");
        assertArrayEquals(dbBefore, Files.readAllBytes(dbPath()));
        assertArrayEquals(markerBefore, Files.readAllBytes(marker));
        assertArrayEquals(
                approvalBefore,
                Files.readAllBytes(approvalAgain),
                "failed re-initialization does not consume the approval file");

        // Marker-only leftover: not a first run, initializeNew refuses and touches nothing.
        Path markerOnlyDir = Files.createDirectories(tempDir.resolve("marker-only"));
        Path markerOnlyDb = markerOnlyDir.resolve("purchase-orders.db");
        Path markerOnlyMarker = VillagerPurchaseJournal.markerFileFor(markerOnlyDb);
        Files.writeString(markerOnlyMarker, "leftover\n", StandardCharsets.UTF_8);
        Path markerOnlyApproval = writeValidApproval(markerOnlyDb);
        assertFalse(VillagerPurchaseJournal.isUninitialized(markerOnlyDb));
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(markerOnlyDb, markerOnlyApproval));
        assertEquals("leftover\n", Files.readString(markerOnlyMarker, StandardCharsets.UTF_8));
        assertTrue(Files.exists(markerOnlyApproval), "approval unconsumed on refusal");
        assertFalse(Files.exists(markerOnlyDb));

        // DB-only leftover: same refusal, DB bytes preserved.
        Path dbOnlyDir = Files.createDirectories(tempDir.resolve("db-only"));
        Path dbOnlyDb = dbOnlyDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal dbOnlyJournal = initializeAt(dbOnlyDb);
        dbOnlyJournal.close();
        Files.delete(VillagerPurchaseJournal.markerFileFor(dbOnlyDb));
        Path dbOnlyApproval = writeValidApproval(dbOnlyDb);
        byte[] dbOnlyBefore = Files.readAllBytes(dbOnlyDb);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(dbOnlyDb, dbOnlyApproval));
        assertArrayEquals(dbOnlyBefore, Files.readAllBytes(dbOnlyDb));
        assertTrue(Files.exists(dbOnlyApproval), "approval unconsumed on refusal");
        assertFalse(Files.exists(VillagerPurchaseJournal.markerFileFor(dbOnlyDb)));
    }

    // 受付8ecaa77c conditional P1-2 (journal side): delivered-but-not-completed survives
    // restart as pending/blocking, distinct from undelivered CHARGE_CONFIRMED.
    @Test
    void deliveredPendingSurvivesRestartAsPendingAndTerminalClearsIt() {
        String playerUuid = player();
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-delivered", playerUuid, "charge-delivered", 1_000L));
        // PREPARED cannot be stamped delivered (delivery only follows a confirmed charge).
        assertFalse(journal.markDeliveredPending("order-delivered", "delivered_pending", 1_050L));
        assertTrue(journal.markChargeConfirmed("order-delivered", "charge_confirmed", 1_100L));
        VillagerPurchaseJournal.OrderRecord undelivered =
                journal.findById("order-delivered").orElseThrow();
        assertEquals(null, undelivered.deliveredAtMsOrNull());
        assertFalse(undelivered.isDeliveredPending());

        assertTrue(journal.markDeliveredPending("order-delivered", "delivered_pending", 2_000L));
        VillagerPurchaseJournal.OrderRecord stamped =
                journal.findById("order-delivered").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, stamped.state());
        assertEquals(2_000L, stamped.deliveredAtMsOrNull());
        assertTrue(stamped.isDeliveredPending());
        assertTrue(stamped.isPending());
        assertEquals(List.of("order-delivered"), pendingOrderIds(journal));
        assertTrue(journal.hasPendingForPlayer(playerUuid));
        // Idempotent retry succeeds and preserves the first delivery stamp.
        assertTrue(journal.markDeliveredPending("order-delivered", "delivered_pending", 2_100L));
        assertEquals(
                2_000L, journal.findById("order-delivered").orElseThrow().deliveredAtMsOrNull());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-delivered").orElseThrow();
        assertEquals(stamped, restored, "delivered-pending row survives restart unchanged");
        assertTrue(restored.isDeliveredPending());
        assertTrue(reopened.hasPendingForPlayer(playerUuid), "still blocking after restart");

        assertTrue(reopened.markCompleted("order-delivered", "delivered", 2_200L));
        VillagerPurchaseJournal.OrderRecord completed =
                reopened.findById("order-delivered").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.COMPLETED, completed.state());
        assertEquals(2_000L, completed.deliveredAtMsOrNull(), "delivery stamp retained as history");
        assertFalse(completed.isDeliveredPending());
        assertTrue(reopened.listPending().isEmpty(), "terminal clears the pending block");
        assertFalse(reopened.hasPendingForPlayer(playerUuid));
        // Terminal rows never move again, delivered stamp included.
        assertFalse(reopened.markDeliveredPending("order-delivered", "late", 2_300L));
        assertEquals(completed, reopened.findById("order-delivered").orElseThrow());
        reopened.close();
    }

    // 受付bf019c00 conditional P1-1: all-absent is NOT a first run for normal startup. An
    // operated folder whose DB/marker/WAL/SHM were all deleted (or a fresh empty/switched save
    // destination) must fail closed as a null journal with no charge sent, never create an
    // empty DB. Initialization requires the one-time operator approval file.
    private static void assertAllJournalFilesAbsent(Path db) {
        assertFalse(Files.exists(db), "no DB created");
        assertFalse(Files.exists(VillagerPurchaseJournal.markerFileFor(db)), "no marker created");
        assertFalse(
                Files.exists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db)),
                "no consumption ledger created");
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(db)), "no WAL created");
        assertFalse(Files.exists(VillagerPurchaseJournal.shmFileFor(db)), "no SHM created");
    }

    @Test
    void allAbsentWithoutApprovalFailsClosedWithoutCreatingEmptyDatabase() throws Exception {
        Path dir = tempDir.resolve("all-absent");
        Path db = dir.resolve("purchase-orders.db");
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        assertTrue(
                VillagerPurchaseJournal.isUninitialized(db),
                "precondition: all four files absent (indistinguishable from genuine first run)");
        assertFalse(
                VillagerPurchaseJournal.isValidInitApproval(db, approval),
                "no approval file present");

        // Normal startup (openExisting / plain constructor) creates nothing and fails closed.
        assertThrows(IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(db));
        assertThrows(IllegalStateException.class, () -> new VillagerPurchaseJournal(db));
        assertAllJournalFilesAbsent(db);
        assertFalse(Files.exists(dir), "normal startup did not even create the folder");

        // Service-equivalent gate: without a usable journal no charge is ever sent.
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, true));

        // Plugin-equivalent startup decision: openExisting failed + all-absent, but approval is
        // absent/invalid, so initializeNew must not be reached (and refuses if called directly).
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(db, approval));
        // The single-arg overload delegates to the default approval location; it is no bypass.
        assertThrows(
                IllegalStateException.class, () -> VillagerPurchaseJournal.initializeNew(db));
        assertAllJournalFilesAbsent(db);
    }

    @Test
    void validApprovalAllAbsentInitializesAndConsumesApproval() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("approved-first-run"));
        Path db = dir.resolve("purchase-orders.db");
        Path approval = writeValidApproval(db);
        assertTrue(VillagerPurchaseJournal.isValidInitApproval(db, approval));

        VillagerPurchaseJournal journal = VillagerPurchaseJournal.initializeNew(db, approval);
        assertFalse(Files.exists(approval), "approval consumed (deleted) after init success");
        assertTrue(Files.exists(db));
        assertTrue(
                Files.exists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db)),
                "independent consumption ledger recorded durably");
        assertFalse(
                VillagerPurchaseJournal.isUninitialized(db),
                "initialized journal (with ledger) is never a first-run candidate");
        Path marker = VillagerPurchaseJournal.markerFileFor(db);
        assertTrue(Files.exists(marker));
        String markerToken = Files.readString(marker, StandardCharsets.UTF_8).trim();
        assertEquals(markerToken, journal.generationToken());
        assertEquals(markerToken, queryMetaToken(db), "DB meta/marker generation agree");
        assertEquals(
                VillagerPurchaseJournal.environmentFor(db),
                journal.journalEnvironment(),
                "consumption bound to this DB environment");
        assertTrue(
                journal.approvalNonceHash().matches("[0-9a-f]{64}"),
                "approval nonce recorded as SHA-256 hash, never the raw nonce");
        assertEquals("CONSUMED", queryApprovalState(db), "meta consumption committed durably");
        journal.createPrepared(prepared("order-approved", player(), "charge-approved", 1_000L));
        journal.close();

        // And the created journal is a normal existing journal from then on.
        VillagerPurchaseJournal reopened = VillagerPurchaseJournal.openExisting(db);
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                reopened.findById("order-approved").orElseThrow().state());
        reopened.close();
    }

    @Test
    void initializedThenAllFilesDeletedFailsClosedWithoutApproval() throws Exception {
        Path db = dbPath();
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-wiped", player(), "charge-wiped", 1_000L));
        journal.close();
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        assertFalse(Files.exists(approval), "approval was consumed at initialization");

        // Wipe every journal file: now indistinguishable from a genuine first run.
        Files.deleteIfExists(db);
        Files.deleteIfExists(VillagerPurchaseJournal.markerFileFor(db));
        Files.deleteIfExists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db));
        Files.deleteIfExists(VillagerPurchaseJournal.walFileFor(db));
        Files.deleteIfExists(VillagerPurchaseJournal.shmFileFor(db));
        assertTrue(VillagerPurchaseJournal.isUninitialized(db));

        // Next normal startup without a fresh operator approval fails closed, recreating nothing.
        assertThrows(IllegalStateException.class, () -> VillagerPurchaseJournal.openExisting(db));
        assertThrows(IllegalStateException.class, () -> new VillagerPurchaseJournal(db));
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(db, approval));
        assertAllJournalFilesAbsent(db);
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
    }

    @Test
    void existingDatabaseOpenDoesNotConsumeApprovalFile() throws Exception {
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-existing", player(), "charge-existing", 1_000L));
        journal.close();

        // A leftover/fresh approval next to a healthy existing DB: normal startup opens the DB
        // and must not consume the approval (consumption happens only on initializeNew success).
        Path approval = writeValidApproval(dbPath());
        byte[] approvalBefore = Files.readAllBytes(approval);
        VillagerPurchaseJournal reopened = VillagerPurchaseJournal.openExisting(dbPath());
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                reopened.findById("order-existing").orElseThrow().state());
        reopened.close();
        assertArrayEquals(
                approvalBefore, Files.readAllBytes(approval), "approval file untouched by openExisting");
    }

    @Test
    void invalidApprovalContentFailsClosedAndPreservesApproval() throws Exception {
        // 受付25e9f50a P1-1: approvals are bound V2 records (environment + purpose + one-time
        // nonce). The legacy fixed one-line token, a wrong header, a foreign environment, a wrong
        // purpose, a non-UUID/non-canonical nonce, and any line-count drift are all rejected with
        // the approval file and every journal file untouched/absent.
        String nonce = UUID.randomUUID().toString();
        for (String[] scenario :
                new String[][] {
                    {"legacy-token", "LEGACY\n"},
                    {"empty", ""},
                    {"wrong-header", "WRONG\n"},
                    {"bad-nonce", "NONCE\n"},
                    {"extra-line", "EXTRA\n"},
                    {"missing-nonce-line", "MISSING\n"}
                }) {
            Path dir = Files.createDirectories(tempDir.resolve("approval-" + scenario[0]));
            Path db = dir.resolve("purchase-orders.db");
            Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
            String valid = VillagerPurchaseJournal.formatInitApproval(db, nonce);
            String content =
                    switch (scenario[0]) {
                        case "legacy-token" ->
                                VillagerPurchaseJournal.INIT_APPROVAL_TOKEN + "\n";
                        case "wrong-header" -> valid.replaceFirst("(?m)^.*$", "WRONG-HEADER");
                        case "bad-nonce" -> valid.replace(nonce, "not-a-uuid");
                        case "extra-line" -> valid + "extra=1\n";
                        case "missing-nonce-line" ->
                                valid.substring(0, valid.indexOf("nonce="));
                        default -> scenario[1];
                    };
            Files.writeString(approval, content, StandardCharsets.UTF_8);
            byte[] before = Files.readAllBytes(approval);
            assertFalse(
                    VillagerPurchaseJournal.isValidInitApproval(db, approval), scenario[0]);
            assertThrows(
                    IllegalStateException.class,
                    () -> VillagerPurchaseJournal.initializeNew(db, approval),
                    scenario[0]);
            assertArrayEquals(before, Files.readAllBytes(approval), scenario[0] + " preserved");
            assertAllJournalFilesAbsent(db);
        }

        // Environment mismatch: a perfectly valid approval minted for ANOTHER db folder.
        Path envDir = Files.createDirectories(tempDir.resolve("approval-env-mismatch"));
        Path envDb = envDir.resolve("purchase-orders.db");
        Path envApproval = VillagerPurchaseJournal.initApprovalFileFor(envDb);
        Files.writeString(
                envApproval,
                VillagerPurchaseJournal.formatInitApproval(
                        tempDir.resolve("somewhere-else/purchase-orders.db"), nonce),
                StandardCharsets.UTF_8);
        byte[] envBefore = Files.readAllBytes(envApproval);
        assertFalse(
                VillagerPurchaseJournal.isValidInitApproval(envDb, envApproval),
                "approval bound to a different environment");
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(envDb, envApproval));
        assertArrayEquals(envBefore, Files.readAllBytes(envApproval));
        assertAllJournalFilesAbsent(envDb);

        // Purpose mismatch: right header/environment/nonce, wrong purpose line.
        Path purposeDir = Files.createDirectories(tempDir.resolve("approval-purpose-mismatch"));
        Path purposeDb = purposeDir.resolve("purchase-orders.db");
        Path purposeApproval = VillagerPurchaseJournal.initApprovalFileFor(purposeDb);
        String wrongPurpose =
                VillagerPurchaseJournal.formatInitApproval(purposeDb, nonce)
                        .replace(VillagerPurchaseJournal.INIT_APPROVAL_PURPOSE, "other-purpose");
        Files.writeString(purposeApproval, wrongPurpose, StandardCharsets.UTF_8);
        byte[] purposeBefore = Files.readAllBytes(purposeApproval);
        assertFalse(
                VillagerPurchaseJournal.isValidInitApproval(purposeDb, purposeApproval),
                "approval bound to a different purpose");
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(purposeDb, purposeApproval));
        assertArrayEquals(purposeBefore, Files.readAllBytes(purposeApproval));
        assertAllJournalFilesAbsent(purposeDb);

        // Unknown tri-state: approval (and DB) under a regular-file "parent" cannot be inspected
        // (NotDirectory) -> presence UNKNOWN -> denied, nothing created.
        Path blocker = tempDir.resolve("approval-blocker");
        Files.writeString(blocker, "not a directory", StandardCharsets.UTF_8);
        Path blockedDb = blocker.resolve("purchase-orders.db");
        Path blockedApproval = VillagerPurchaseJournal.initApprovalFileFor(blockedDb);
        assertFalse(VillagerPurchaseJournal.isValidInitApproval(blockedDb, blockedApproval));
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(blockedDb, blockedApproval));
        assertFalse(Files.exists(blockedDb));
        assertEquals("not a directory", Files.readString(blocker, StandardCharsets.UTF_8));
    }

    @Test
    void nonRegularApprovalDirectoryFailsClosedAndPreservesOriginals() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("approval-directory"));
        Path db = dir.resolve("purchase-orders.db");
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        Files.createDirectories(approval);
        assertFalse(VillagerPurchaseJournal.isValidInitApproval(db, approval));
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(db, approval));
        assertTrue(Files.isDirectory(approval), "directory approval untouched");
        assertAllJournalFilesAbsent(db);
    }

    @Test
    void symlinkApprovalFailsClosedAndPreservesTarget() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("approval-symlink"));
        Path db = dir.resolve("purchase-orders.db");
        Path target = tempDir.resolve("approval-symlink-target.txt");
        Files.writeString(
                target,
                VillagerPurchaseJournal.formatInitApproval(db, UUID.randomUUID().toString()),
                StandardCharsets.UTF_8);
        Path approval = VillagerPurchaseJournal.initApprovalFileFor(db);
        boolean linked = false;
        try {
            Files.createSymbolicLink(approval, target);
            linked = Files.isSymbolicLink(approval);
        } catch (Exception ex) {
            linked = false;
        }
        Assumptions.assumeTrue(linked, "symlink creation unavailable in this environment");
        byte[] targetBefore = Files.readAllBytes(target);
        assertFalse(
                VillagerPurchaseJournal.isValidInitApproval(db, approval), "symlink is never valid");
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.initializeNew(db, approval));
        assertTrue(Files.isSymbolicLink(approval), "symlink itself untouched");
        assertArrayEquals(targetBefore, Files.readAllBytes(target), "link target untouched");
        assertAllJournalFilesAbsent(db);
    }

    // 受付bf019c00 conditional P1-2 (startup schema): openExisting must reject extra
    // view/trigger/index/table objects, tampered index definitions, and table_info/SQL
    // definition mismatches, preserving the tampered originals byte-for-byte.
    @Test
    void openExistingRejectsExtraAndTamperedSchemaObjectsWithoutChangingBytes() throws Exception {
        String[][] scenarios = {
            {"extra-view", "CREATE VIEW evil_view AS SELECT order_id FROM purchase_orders"},
            {
                "extra-trigger",
                "CREATE TRIGGER evil_trigger AFTER INSERT ON purchase_orders"
                        + " BEGIN SELECT 1; END"
            },
            {"extra-index", "CREATE INDEX evil_index ON purchase_orders(kind)"},
            {"extra-table", "CREATE TABLE evil_table (x TEXT)"},
            {"table-info-mismatch", "ALTER TABLE purchase_orders ADD COLUMN extra_col TEXT"}
        };
        for (String[] scenario : scenarios) {
            assertSchemaTamperRejected(scenario[0], scenario[1]);
        }
        // Index-definition tamper under the required index name (drop + recreate differently).
        Path dir = Files.createDirectories(tempDir.resolve("schema-tampered-index"));
        Path db = dir.resolve("purchase-orders.db");
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(prepared("order-schema-idx", player(), "charge-schema-idx", 1_000L));
        journal.close();
        tamper(db, "DROP INDEX idx_purchase_orders_pending_player");
        tamper(
                db,
                "CREATE INDEX idx_purchase_orders_pending_player ON purchase_orders(kind)");
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(db)));
        assertFalse(Files.exists(VillagerPurchaseJournal.shmFileFor(db)));
        byte[] before = Files.readAllBytes(db);
        byte[] markerBefore = Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(db));
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "tampered required-index definition must be rejected");
        assertArrayEquals(before, Files.readAllBytes(db));
        assertArrayEquals(markerBefore, Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(db)));
    }

    private void assertSchemaTamperRejected(String name, String sql) throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("schema-" + name));
        Path db = dir.resolve("purchase-orders.db");
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(prepared("order-schema", player(), "charge-schema", 1_000L));
        journal.close();
        tamper(db, sql);
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(db)), name);
        assertFalse(Files.exists(VillagerPurchaseJournal.shmFileFor(db)), name);
        byte[] before = Files.readAllBytes(db);
        byte[] markerBefore = Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(db));
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                name + " must be rejected");
        assertArrayEquals(before, Files.readAllBytes(db), name + " DB bytes unchanged");
        assertArrayEquals(
                markerBefore,
                Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(db)),
                name + " marker unchanged");
    }

    // 受付bf019c00 conditional P1-2 (post-startup generation boundary): every read/write
    // re-proves the startup generation on its own connection/transaction (writes inside
    // BEGIN IMMEDIATE) plus the marker before/after; tamper/replacement/deletion after startup
    // fails closed without changing bytes or order state.
    @Test
    void operationsAfterMetaGenerationTamperFailClosedAndPreserveState() throws Exception {
        Path db = dbPath();
        String playerUuid = player();
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(prepared("order-gen-live", playerUuid, "charge-gen-live", 1_000L));

        tamper(db, "UPDATE purchase_journal_meta SET generation_token='foreign-after-startup'");
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(db)));
        assertFalse(Files.exists(VillagerPurchaseJournal.shmFileFor(db)));
        byte[] dbAfterTamper = Files.readAllBytes(db);
        byte[] markerBefore = Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(db));

        assertThrows(
                IllegalStateException.class,
                () ->
                        journal.createPrepared(
                                prepared("order-gen-new", playerUuid, "charge-gen-new", 2_000L)));
        assertThrows(
                IllegalStateException.class,
                () -> journal.markChargeConfirmed("order-gen-live", "charge_confirmed", 2_100L));
        assertThrows(IllegalStateException.class, () -> journal.findById("order-gen-live"));
        assertThrows(IllegalStateException.class, journal::listPending);
        assertThrows(IllegalStateException.class, journal::listAll);
        assertThrows(
                IllegalStateException.class, () -> journal.hasPendingForPlayer(playerUuid));

        assertArrayEquals(dbAfterTamper, Files.readAllBytes(db), "tampered DB bytes unchanged");
        assertArrayEquals(markerBefore, Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(db)));
        assertEquals("PREPARED", queryOrderState(db, "order-gen-live"), "order state unchanged");
        assertEquals(null, queryOrderState(db, "order-gen-new"), "no new order was recorded");
        journal.close();
    }

    @Test
    void operationsAfterReplacementWithOtherGenerationFailClosed() throws Exception {
        Path dirA = Files.createDirectories(tempDir.resolve("gen-a"));
        Path dbA = dirA.resolve("purchase-orders.db");
        VillagerPurchaseJournal journalA = initializeAt(dbA);
        String playerA = player();
        journalA.createPrepared(prepared("order-a", playerA, "charge-a", 1_000L));

        Path dirB = Files.createDirectories(tempDir.resolve("gen-b"));
        Path dbB = dirB.resolve("purchase-orders.db");
        VillagerPurchaseJournal journalB = initializeAt(dbB);
        journalB.createPrepared(prepared("order-b", player(), "charge-b", 1_000L));
        journalB.close();

        // Replace A's DB+marker with B's (other generation) while journalA is live.
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(dbA)));
        Files.copy(dbB, dbA, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.copy(
                VillagerPurchaseJournal.markerFileFor(dbB),
                VillagerPurchaseJournal.markerFileFor(dbA),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        byte[] dbAfterCopy = Files.readAllBytes(dbA);
        byte[] markerAfterCopy = Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(dbA));

        assertThrows(
                IllegalStateException.class,
                () ->
                        journalA.createPrepared(
                                prepared("order-a-new", playerA, "charge-a-new", 2_000L)));
        assertThrows(
                IllegalStateException.class,
                () -> journalA.markChargeConfirmed("order-a", "charge_confirmed", 2_100L));
        assertThrows(IllegalStateException.class, () -> journalA.findById("order-a"));
        assertThrows(IllegalStateException.class, journalA::listPending);

        assertArrayEquals(dbAfterCopy, Files.readAllBytes(dbA), "replaced DB bytes unchanged");
        assertArrayEquals(
                markerAfterCopy, Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(dbA)));
        assertEquals("PREPARED", queryOrderState(dbA, "order-b"), "foreign DB content untouched");
        assertEquals(null, queryOrderState(dbA, "order-a"));
        assertEquals(null, queryOrderState(dbA, "order-a-new"));
        journalA.close();
    }

    @Test
    void operationsAfterDatabaseDeletionOrMarkerTamperFailClosedWithoutRecreating() throws Exception {
        // DB deleted after startup (marker remains): no operation recreates it.
        Path delDir = Files.createDirectories(tempDir.resolve("gen-deleted"));
        Path delDb = delDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal delJournal = initializeAt(delDb);
        String delPlayer = player();
        delJournal.createPrepared(prepared("order-del-live", delPlayer, "charge-del-live", 1_000L));
        byte[] delMarkerBefore =
                Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(delDb));
        Files.delete(delDb);
        assertThrows(
                IllegalStateException.class,
                () ->
                        delJournal.createPrepared(
                                prepared("order-del-new", delPlayer, "charge-del-new", 2_000L)));
        assertThrows(IllegalStateException.class, () -> delJournal.findById("order-del-live"));
        assertThrows(IllegalStateException.class, delJournal::listPending);
        assertThrows(
                IllegalStateException.class,
                () -> delJournal.markChargeConfirmed("order-del-live", "charge_confirmed", 2_100L));
        assertFalse(Files.exists(delDb), "deleted DB was not recreated");
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(delDb)));
        assertArrayEquals(
                delMarkerBefore, Files.readAllBytes(VillagerPurchaseJournal.markerFileFor(delDb)));
        delJournal.close();

        // Marker tampered after startup: DB bytes and order state stay exactly as they were.
        Path markDir = Files.createDirectories(tempDir.resolve("gen-marker-tampered"));
        Path markDb = markDir.resolve("purchase-orders.db");
        VillagerPurchaseJournal markJournal = initializeAt(markDb);
        String markPlayer = player();
        markJournal.createPrepared(
                prepared("order-mark-live", markPlayer, "charge-mark-live", 1_000L));
        Path markMarker = VillagerPurchaseJournal.markerFileFor(markDb);
        Files.writeString(markMarker, UUID.randomUUID() + "\n", StandardCharsets.UTF_8);
        byte[] markDbBefore = Files.readAllBytes(markDb);
        byte[] markMarkerBefore = Files.readAllBytes(markMarker);
        assertThrows(
                IllegalStateException.class,
                () ->
                        markJournal.createPrepared(
                                prepared("order-mark-new", markPlayer, "charge-mark-new", 2_000L)));
        assertThrows(IllegalStateException.class, () -> markJournal.findById("order-mark-live"));
        assertThrows(IllegalStateException.class, markJournal::listPending);
        assertThrows(
                IllegalStateException.class,
                () -> markJournal.markChargeConfirmed("order-mark-live", "charge_confirmed", 2_100L));
        assertArrayEquals(markDbBefore, Files.readAllBytes(markDb), "DB bytes unchanged");
        assertArrayEquals(markMarkerBefore, Files.readAllBytes(markMarker), "marker unchanged");
        assertEquals("PREPARED", queryOrderState(markDb, "order-mark-live"), "order state unchanged");
        assertEquals(null, queryOrderState(markDb, "order-mark-new"));
        markJournal.close();
    }

    // 受付25e9f50a conditional P1-1: approval consumption is a durable multi-step sequence
    // (DB PENDING -> marker -> independent ledger -> meta CONSUMED -> re-validate -> approval
    // delete). A failure at the ledger write, the meta consumption commit, or the approval
    // deletion must leave a half-initialised journal that openExisting refuses (purchases stay
    // fail-closed), with the approval file and every created original preserved.
    private static String queryApprovalState(Path db) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection conn =
                        DriverManager.getConnection(
                                "jdbc:sqlite:" + db.toAbsolutePath().toUri() + "?mode=ro&immutable=1");
                Statement st = conn.createStatement();
                var rs = st.executeQuery("SELECT approval_state FROM purchase_journal_meta")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    @Test
    void initLedgerWriteFailureLeavesPendingJournalFailClosed() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("init-fail-ledger"));
        Path db = dir.resolve("purchase-orders.db");
        Path approval = writeValidApproval(db);
        byte[] approvalBefore = Files.readAllBytes(approval);

        VillagerPurchaseJournal.initStepFailureHookForTest =
                step -> {
                    if ("ledger".equals(step)) {
                        throw new IllegalStateException("injected ledger failure");
                    }
                };
        try {
            assertThrows(
                    IllegalStateException.class,
                    () -> VillagerPurchaseJournal.initializeNew(db, approval),
                    "ledger write failure fails this initialization");
        } finally {
            VillagerPurchaseJournal.initStepFailureHookForTest = null;
        }

        assertArrayEquals(approvalBefore, Files.readAllBytes(approval), "approval preserved");
        assertTrue(Files.exists(db), "DB created before the failed step is preserved, not deleted");
        assertTrue(Files.exists(VillagerPurchaseJournal.markerFileFor(db)), "marker preserved");
        assertFalse(
                Files.exists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db)),
                "failed ledger write left no ledger");
        assertEquals("PENDING", queryApprovalState(db), "meta still PENDING");
        byte[] dbBefore = Files.readAllBytes(db);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "PENDING journal without ledger never opens for normal use");
        assertArrayEquals(dbBefore, Files.readAllBytes(db), "failed open changed nothing");
        assertFalse(
                VillagerPurchaseJournal.isUninitialized(db),
                "half-initialised pieces are never a first-run candidate");
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
    }

    @Test
    void initMetaConsumeFailureLeavesPendingWithLedgerFailClosed() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("init-fail-meta-consume"));
        Path db = dir.resolve("purchase-orders.db");
        Path approval = writeValidApproval(db);
        byte[] approvalBefore = Files.readAllBytes(approval);

        VillagerPurchaseJournal.initStepFailureHookForTest =
                step -> {
                    if ("metaConsume".equals(step)) {
                        throw new IllegalStateException("injected meta-consume failure");
                    }
                };
        try {
            assertThrows(
                    IllegalStateException.class,
                    () -> VillagerPurchaseJournal.initializeNew(db, approval),
                    "meta consumption failure fails this initialization");
        } finally {
            VillagerPurchaseJournal.initStepFailureHookForTest = null;
        }

        assertArrayEquals(approvalBefore, Files.readAllBytes(approval), "approval preserved");
        assertTrue(
                Files.exists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db)),
                "ledger written before the failed step is preserved");
        assertEquals("PENDING", queryApprovalState(db), "meta consumption never committed");
        byte[] dbBefore = Files.readAllBytes(db);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "ledger without CONSUMED meta never opens for normal use");
        assertArrayEquals(dbBefore, Files.readAllBytes(db), "failed open changed nothing");
        assertFalse(VillagerPurchaseService.isChargeSendAllowed(null, false));
    }

    @Test
    void initApprovalDeleteFailureLeavesConsumedRemnantFailClosed() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("init-fail-approval-delete"));
        Path db = dir.resolve("purchase-orders.db");
        String nonce = UUID.randomUUID().toString();
        Path approval = writeValidApproval(db, nonce);
        byte[] approvalBefore = Files.readAllBytes(approval);

        VillagerPurchaseJournal.initStepFailureHookForTest =
                step -> {
                    if ("approvalDelete".equals(step)) {
                        throw new IllegalStateException("injected approval-delete failure");
                    }
                };
        try {
            assertThrows(
                    IllegalStateException.class,
                    () -> VillagerPurchaseJournal.initializeNew(db, approval),
                    "approval deletion failure fails this initialization");
        } finally {
            VillagerPurchaseJournal.initStepFailureHookForTest = null;
        }

        // Consumption was recorded (CONSUMED + ledger) but the approval file bearing the consumed
        // nonce still stands: consumption is unsettled, so the journal stays closed until an
        // operator removes that remnant. The old approval can never be re-used as a fresh one.
        assertEquals("CONSUMED", queryApprovalState(db), "consumption committed before delete");
        assertTrue(Files.exists(VillagerPurchaseJournal.initConsumptionLedgerFileFor(db)));
        assertArrayEquals(approvalBefore, Files.readAllBytes(approval), "approval preserved");
        byte[] dbBefore = Files.readAllBytes(db);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "consumed-nonce approval remnant keeps the journal closed");
        assertArrayEquals(dbBefore, Files.readAllBytes(db), "failed open changed nothing");
        assertArrayEquals(approvalBefore, Files.readAllBytes(approval), "remnant untouched");

        Files.delete(approval);
        VillagerPurchaseJournal recovered = VillagerPurchaseJournal.openExisting(db);
        recovered.close();
    }

    @Test
    void consumptionLedgerMissingOrMismatchedFailsClosed() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("ledger-tamper"));
        Path db = dir.resolve("purchase-orders.db");
        VillagerPurchaseJournal journal = initializeAt(db);
        String generation = journal.generationToken();
        journal.createPrepared(prepared("order-ledger", player(), "charge-ledger", 1_000L));
        journal.close();
        Path ledger = VillagerPurchaseJournal.initConsumptionLedgerFileFor(db);
        byte[] ledgerBefore = Files.readAllBytes(ledger);

        Files.delete(ledger);
        byte[] dbBeforeMissing = Files.readAllBytes(db);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "missing consumption ledger never opens");
        assertArrayEquals(dbBeforeMissing, Files.readAllBytes(db));
        assertFalse(Files.exists(ledger), "ledger was not recreated");

        String mismatched =
                new String(ledgerBefore, StandardCharsets.UTF_8)
                        .replace(generation, UUID.randomUUID().toString());
        Files.writeString(ledger, mismatched, StandardCharsets.UTF_8);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "ledger generation mismatch never opens");

        Files.write(ledger, ledgerBefore);
        VillagerPurchaseJournal restored = VillagerPurchaseJournal.openExisting(db);
        assertEquals("order-ledger", restored.listPending().get(0).orderId());
        restored.close();
    }

    @Test
    void pendingApprovalStateTamperFailsClosed() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("pending-meta"));
        Path db = dir.resolve("purchase-orders.db");
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.close();
        tamper(db, "UPDATE purchase_journal_meta SET approval_state='PENDING'");
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(db)));
        byte[] before = Files.readAllBytes(db);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "PENDING meta never opens for normal use");
        assertArrayEquals(before, Files.readAllBytes(db), "tampered originals preserved");
    }

    @Test
    void oldSchemaFmVersionTwoFailsClosedAndPreservesBytes() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("schema-v2"));
        Path db = dir.resolve("purchase-orders.db");
        VillagerPurchaseJournal journal = initializeAt(db);
        journal.createPrepared(prepared("order-v2", player(), "charge-v2", 1_000L));
        journal.close();
        tamper(db, "PRAGMA user_version=2");
        byte[] before = Files.readAllBytes(db);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "schema v2 is a foreign generation for the v4 journal");
        assertArrayEquals(before, Files.readAllBytes(db), "old-schema DB preserved as-is");
    }

    // 受付25e9f50a conditional P1-2 + 受付9c895062 P1-1 (journal side): the planned snapshot +
    // ACQUISITION_PENDING state are durable from PREPARED creation (before removal); no terminal
    // state may commit while acquisition is unresolved or the acquired return obligation is
    // unconfirmed, and both confirm-return and delivered-as-payment discharge it exactly once.
    // The snapshot bytes are opaque to the journal (service-encoded).
    @Test
    void barterMaterialSnapshotAndReturnObligationSurviveRestart() {
        String playerUuid = player();
        String snapshot = "[\"aGVsbG8=\",\"d29ybGQ=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        VillagerPurchaseJournal.OrderRecord created =
                journal.createPrepared(
                        barterPrepared("order-barter-mat", playerUuid, "charge-barter", snapshot, 1_000L));
        assertEquals(snapshot, created.consumedMaterialsSnapshot());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING,
                created.materialReturnState());
        assertFalse(
                created.hasMaterialReturnObligation(),
                "planned snapshot alone is not yet an acquired return obligation");
        assertTrue(created.isMaterialAcquisitionPending());
        assertTrue(created.blocksTerminalTransition());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-barter-mat").orElseThrow();
        assertEquals(created, restored, "planned snapshot + acquisition state survive restart");
        assertTrue(
                restored.isMaterialAcquisitionPending(),
                "restart never downgrades ACQUISITION_PENDING to not-acquired by guess");
        assertFalse(restored.isMaterialNotAcquired());
        assertTrue(restored.isPending());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "acquisition-pending order keeps blocking re-acceptance after restart");

        // Snapshot/obligation consistency at creation is validated.
        VillagerPurchaseJournal.OrderRecord badState =
                new VillagerPurchaseJournal.OrderRecord(
                        "order-bad-state",
                        playerUuid,
                        "barter",
                        "villager:v1:0",
                        300L,
                        "charge-bad-state",
                        "charge-bad-state-refund-0",
                        null,
                        VillagerPurchaseJournal.State.PREPARED,
                        "",
                        2_000L,
                        2_000L,
                        null,
                        snapshot,
                        VillagerPurchaseJournal.MaterialReturnState.NONE);
        assertThrows(IllegalArgumentException.class, () -> reopened.createPrepared(badState));
        VillagerPurchaseJournal.OrderRecord badSnapshot =
                new VillagerPurchaseJournal.OrderRecord(
                        "order-bad-snapshot",
                        playerUuid,
                        "barter",
                        "villager:v1:0",
                        300L,
                        "charge-bad-snapshot",
                        "charge-bad-snapshot-refund-0",
                        null,
                        VillagerPurchaseJournal.State.PREPARED,
                        "",
                        3_000L,
                        3_000L,
                        null,
                        "",
                        VillagerPurchaseJournal.MaterialReturnState.PENDING_RETURN);
        assertThrows(IllegalArgumentException.class, () -> reopened.createPrepared(badSnapshot));
        reopened.close();
    }

    // 受付318939f2 safe-side contract: an inventory addItem success never proves durable owner
    // receipt, so production has no return-confirmation writer at all. The full snapshot stays
    // ACQUIRED_PENDING_RETURN with the fixed material_return_unconfirmed reason, terminal
    // records stay refused, and the order keeps blocking across a restart for authoritative
    // reconciliation on the same order (never auto-re-granted, never claimed received).
    @Test
    void materialReturnUnconfirmedHoldGatesTerminalTransitions() {
        String playerUuid = player();
        String snapshot = "[\"aGVsbG8=\"]";
        VillagerPurchaseJournal journal = initializeJournal();

        // Uncharged-rejection shape: terminal REJECTED is refused while acquisition is pending
        // and while ACQUIRED_PENDING_RETURN; the durable hold re-assert does not discharge it.
        journal.createPrepared(
                barterPrepared("order-barter-reject", playerUuid, "charge-barter-rej", snapshot, 1_000L));
        assertFalse(
                journal.markRejected("order-barter-reject", "rejected_uncharged", 1_050L),
                "terminal refused while acquisition is still pending");
        assertFalse(
                journal.beginMaterialReturn(
                        "order-barter-reject", "material_return_unconfirmed", 1_060L),
                "a merely planned snapshot can never enter the return hold");
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-barter-reject", snapshot, "materials_acquired", 1_070L),
                "actual-consumed record discharges acquisition into the return obligation");
        assertFalse(
                journal.markRejected("order-barter-reject", "rejected_uncharged", 1_100L),
                "terminal refused while material return is unconfirmed");
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                journal.findById("order-barter-reject").orElseThrow().state());
        assertTrue(
                journal.beginMaterialReturn(
                        "order-barter-reject", "material_return_unconfirmed", 1_200L),
                "hold re-assert is durable and idempotent");
        assertTrue(
                journal.beginMaterialReturn(
                        "order-barter-reject", "material_return_unconfirmed", 1_300L));
        assertFalse(
                journal.markRejected("order-barter-reject", "rejected_uncharged", 1_400L),
                "the unconfirmed hold never discharges the obligation");
        assertFalse(
                journal.markRefunded("order-barter-reject", "refund_confirmed", 1_450L),
                "REFUNDED is likewise refused while materials are unconfirmed");
        VillagerPurchaseJournal.OrderRecord held =
                journal.findById("order-barter-reject").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.PREPARED, held.state(), "order stays non-terminal");
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                held.materialReturnState());
        assertEquals(
                snapshot,
                held.consumedMaterialsSnapshot(),
                "full snapshot retained unchanged (no remainder narrowing, nothing excluded)");
        assertEquals("material_return_unconfirmed", held.reason());
        assertTrue(held.hasMaterialReturnObligation());
        assertFalse(held.isMaterialReturnConfirmed(), "held claim is not a confirmed receipt");
        assertTrue(held.isPending());
        assertTrue(journal.hasPendingForPlayer(playerUuid), "hold keeps blocking re-acceptance");

        // Delivered shape: COMPLETED is refused until the materials are recorded delivered.
        journal.createPrepared(
                barterPrepared("order-barter-done", playerUuid, "charge-barter-done", snapshot, 2_000L));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-barter-done", snapshot, "materials_acquired", 2_050L));
        assertTrue(journal.markChargeConfirmed("order-barter-done", "charge_confirmed", 2_100L));
        assertFalse(
                journal.markCompleted("order-barter-done", "delivered", 2_200L),
                "COMPLETED refused while the return obligation is still pending");
        assertTrue(
                journal.markMaterialsDelivered(
                        "order-barter-done", "materials_consumed_delivered", 2_300L));
        assertTrue(journal.markCompleted("order-barter-done", "delivered", 2_400L));
        VillagerPurchaseJournal.OrderRecord completed =
                journal.findById("order-barter-done").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.COMPLETED, completed.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.CONSUMED_DELIVERED,
                completed.materialReturnState());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        // Delivered order cleared; the unconfirmed-return hold survives the restart untouched:
        // still non-terminal, full snapshot + fixed reason intact, player still blocked, and
        // no restart auto-return/confirmation rewrote it (a second reopen reads it identically).
        assertEquals(
                List.of("order-barter-reject"), pendingOrderIds(reopened));
        VillagerPurchaseJournal.OrderRecord restoredHeld =
                reopened.findById("order-barter-reject").orElseThrow();
        assertEquals(held, restoredHeld, "unconfirmed hold survives restart exactly");
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                restoredHeld.materialReturnState());
        assertEquals(snapshot, restoredHeld.consumedMaterialsSnapshot());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "restart restore keeps the unconfirmed hold blocking re-acceptance");
        assertFalse(
                reopened.markRejected("order-barter-reject", "rejected_uncharged", 2_500L),
                "terminal still refused after restart");
        reopened.close();
    }

    // 受付25e9f50a conditional P1-2 (commit boundary): a pre-COMMIT failure is a plain
    // IllegalStateException with the row unchanged, while a post-COMMIT marker failure throws
    // JournalCommitUnknownException (committed=true) with the transition actually durable —
    // callers must hold, never re-send/re-return by guess.
    @Test
    void commitUnknownAfterCommitIsDistinguishedFromPreCommitFailure() throws Exception {
        Path db = dbPath();
        VillagerPurchaseJournal journal = initializeJournal();
        String generation = journal.generationToken();
        journal.createPrepared(prepared("order-commit", player(), "charge-commit", 1_000L));
        Path marker = VillagerPurchaseJournal.markerFileFor(db);
        String markerBefore = Files.readString(marker, StandardCharsets.UTF_8);

        // Pre-commit: generation tamper inside the transaction -> plain failure, row unchanged.
        tamper(db, "UPDATE purchase_journal_meta SET generation_token='foreign-pre-commit'");
        IllegalStateException preCommit =
                assertThrows(
                        IllegalStateException.class,
                        () -> journal.markChargeConfirmed("order-commit", "charge_confirmed", 1_100L));
        assertFalse(
                preCommit instanceof VillagerPurchaseJournal.JournalCommitUnknownException,
                "pre-commit failure is not a commit-unknown outcome");
        assertEquals("PREPARED", queryOrderState(db, "order-commit"), "row unchanged pre-commit");
        tamper(db, "UPDATE purchase_journal_meta SET generation_token='" + generation + "'");
        assertFalse(Files.exists(VillagerPurchaseJournal.walFileFor(db)));

        // Post-commit: COMMIT succeeds, then the marker check fails -> committed-unknown, and the
        // transition really is durable despite the thrown failure.
        VillagerPurchaseJournal.afterCommitHookForTest =
                () -> {
                    VillagerPurchaseJournal.afterCommitHookForTest = null;
                    try {
                        Files.writeString(
                                marker, UUID.randomUUID() + "\n", StandardCharsets.UTF_8);
                    } catch (java.io.IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                };
        try {
            VillagerPurchaseJournal.JournalCommitUnknownException unknown =
                    assertThrows(
                            VillagerPurchaseJournal.JournalCommitUnknownException.class,
                            () -> journal.markChargeConfirmed("order-commit", "charge_confirmed", 1_200L),
                            "post-commit marker failure surfaces as commit-unknown");
            assertTrue(unknown.isCommitted());
            assertTrue(unknown.committed());
            assertTrue(
                    VillagerPurchaseService.isJournalCommitUnknown(unknown),
                    "service classifies it as hold-for-reconciliation, never pre-send release");
        } finally {
            VillagerPurchaseJournal.afterCommitHookForTest = null;
        }
        assertEquals(
                "CHARGE_CONFIRMED",
                queryOrderState(db, "order-commit"),
                "the transition committed even though the marker check then failed");
        assertFalse(
                VillagerPurchaseService.isJournalCommitUnknown(
                        new IllegalStateException("plain pre-commit failure")));

        // Restoring the marker (operator reconciliation of the tampered evidence) reopens the
        // same durable order — no guessed re-transition was needed or performed.
        Files.writeString(marker, markerBefore, StandardCharsets.UTF_8);
        journal.close();
        VillagerPurchaseJournal reopened = reopenJournal();
        assertEquals(
                VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                reopened.findById("order-commit").orElseThrow().state());
        reopened.close();
    }

    // Patrol P1: a COMMIT-unknown PREPARED whose COMMIT actually landed (post-commit check
    // failure) must resolve by read-back of the same record — success without any re-insert,
    // with the barter planned snapshot + ACQUISITION_PENDING intact across restart.
    @Test
    void ensurePreparedReturnsCommittedRowAfterPostCommitCheckFailureWithoutReinsert() {
        String playerUuid = player();
        String snapshot = "[\"aGVsbG8=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        VillagerPurchaseJournal.OrderRecord record =
                barterPrepared(
                        "order-ensure-committed", playerUuid, "charge-ensure-committed", snapshot,
                        1_000L);
        AtomicInteger commits = new AtomicInteger();
        VillagerPurchaseJournal.afterCommitHookForTest =
                () -> {
                    if (commits.incrementAndGet() == 1) {
                        throw new IllegalStateException("injected post-commit check failure");
                    }
                };
        VillagerPurchaseJournal.OrderRecord stored;
        try {
            stored = journal.ensurePrepared(record);
        } finally {
            VillagerPurchaseJournal.afterCommitHookForTest = null;
        }
        assertEquals(record, stored, "read-back returns the committed row unchanged");
        assertEquals(
                2,
                commits.get(),
                "one failed create commit + one read-back commit; no re-insert transaction ran");
        assertEquals(snapshot, stored.consumedMaterialsSnapshot());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING,
                stored.materialReturnState());
        assertTrue(stored.isMaterialAcquisitionPending());
        assertEquals(1, journal.listAll().size(), "exactly one durable order row");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertEquals(
                record,
                reopened.findById("order-ensure-committed").orElseThrow(),
                "snapshot + ACQUISITION_PENDING survive restart after commit-unknown resolution");
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "the resolved order keeps blocking re-acceptance after restart");
        reopened.close();
    }

    // Patrol P1: a COMMIT-unknown PREPARED whose COMMIT actually rolled back (row absent on
    // read-back) must re-insert the identical record durably, so order, planned snapshot,
    // ACQUISITION_PENDING, and the player block all survive a restart.
    @Test
    void ensurePreparedReinsertsSameRecordAfterRolledBackCommitUnknown() {
        String playerUuid = player();
        String snapshot = "[\"aGVsbG8=\",\"d29ybGQ=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        VillagerPurchaseJournal.OrderRecord record =
                barterPrepared(
                        "order-ensure-rolledback",
                        playerUuid,
                        "charge-ensure-rolledback",
                        snapshot,
                        1_000L);
        AtomicInteger commits = new AtomicInteger();
        VillagerPurchaseJournal.beforeCommitHookForTest =
                () -> {
                    if (commits.incrementAndGet() == 1) {
                        throw new IllegalStateException(
                                "injected COMMIT failure (transaction rolled back on close)");
                    }
                };
        VillagerPurchaseJournal.OrderRecord stored;
        try {
            stored = journal.ensurePrepared(record);
        } finally {
            VillagerPurchaseJournal.beforeCommitHookForTest = null;
        }
        assertEquals(record, stored, "the identical record is durably re-inserted and read back");
        assertTrue(
                commits.get() >= 3,
                "failed commit + read-back(s) + successful re-insert all ran, commits="
                        + commits.get());
        assertEquals(snapshot, stored.consumedMaterialsSnapshot());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING,
                stored.materialReturnState());
        assertEquals(1, journal.listAll().size(), "exactly one durable order row after re-insert");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-ensure-rolledback").orElseThrow();
        assertEquals(
                record,
                restored,
                "re-inserted order/snapshot/ACQUISITION_PENDING survive restart unchanged");
        assertTrue(restored.isMaterialAcquisitionPending());
        assertEquals(restored, reopened.findByChargeKey("charge-ensure-rolledback").orElseThrow());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "the re-inserted order keeps blocking re-acceptance after restart");
        assertEquals(
                List.of("order-ensure-rolledback"), pendingOrderIds(reopened));
        reopened.close();
    }

    // Patrol P1: when no durable row can be confirmed (every COMMIT fails commit-unknown and
    // read-back stays impossible), ensurePrepared must stay a held commit-unknown — never a
    // success, never a provably-pre-send release — and nothing may be guessed durable.
    @Test
    void ensurePreparedHoldsCommitUnknownWhenRowCannotBeConfirmedDurably() {
        String playerUuid = player();
        String snapshot = "[\"aGVsbG8=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        VillagerPurchaseJournal.OrderRecord record =
                barterPrepared(
                        "order-ensure-held", playerUuid, "charge-ensure-held", snapshot, 1_000L);
        VillagerPurchaseJournal.beforeCommitHookForTest =
                () -> {
                    throw new IllegalStateException("injected COMMIT failure (always)");
                };
        VillagerPurchaseJournal.JournalCommitUnknownException unknown;
        try {
            unknown =
                    assertThrows(
                            VillagerPurchaseJournal.JournalCommitUnknownException.class,
                            () -> journal.ensurePrepared(record),
                            "unconfirmable PREPARED creation stays commit-unknown (held)");
        } finally {
            VillagerPurchaseJournal.beforeCommitHookForTest = null;
        }
        assertTrue(unknown.isCommitted());
        assertTrue(
                VillagerPurchaseService.isJournalCommitUnknown(unknown),
                "service classifies the unresolved outcome as hold-for-reconciliation");
        assertEquals(
                VillagerPurchaseService.ChargeDispatchDecision.HOLD_UNKNOWN,
                VillagerPurchaseService.chargeDispatchDecision(
                        false || VillagerPurchaseService.isJournalCommitUnknown(unknown), true),
                "unresolved ensurePrepared holds: no pre-send release, material return, or re-send");
        assertTrue(
                journal.findById("order-ensure-held").isEmpty(),
                "no row was guessed durable by order id");
        assertTrue(
                journal.findByChargeKey("charge-ensure-held").isEmpty(),
                "no row was guessed durable by charge key");
        assertTrue(journal.listPending().isEmpty());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertTrue(
                reopened.findById("order-ensure-held").isEmpty(),
                "restart shows no order: nothing was fabricated, returned, or re-sent by guess");
        assertTrue(reopened.listPending().isEmpty());
        reopened.close();
    }

    // 受付9c895062 P1-1 (journal side): explicit empty removal is the only safe exit. A planned
    // ACQUISITION_PENDING order refuses every terminal/confirm/delivered record until removal
    // is explicitly proven empty (NOT_ACQUIRED) — and a restart never proves it by guess.
    @Test
    void explicitNotAcquiredIsTheOnlySafeExitFromAcquisitionPending() {
        String playerUuid = player();
        String planned = "[\"aGVsbG8=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                barterPrepared("order-not-acquired", playerUuid, "charge-not-acq", planned, 1_000L));
        assertFalse(journal.markRejected("order-not-acquired", "rejected_uncharged", 1_050L));
        assertFalse(journal.markCompleted("order-not-acquired", "delivered", 1_050L));
        assertFalse(
                journal.markMaterialsDelivered("order-not-acquired", "materials_delivered", 1_060L));
        assertThrows(
                IllegalArgumentException.class,
                () -> journal.markAcquiredPendingReturn("order-not-acquired", "", "x", 1_070L),
                "a blank actual snapshot never records acquisition");
        // A NOT_ACQUIRED-created planned row advances to ACQUISITION_PENDING explicitly.
        journal.createPrepared(
                new VillagerPurchaseJournal.OrderRecord(
                        "order-acq-step",
                        playerUuid,
                        "barter",
                        "villager:v1:0",
                        300L,
                        "charge-acq-step",
                        "charge-acq-step-refund-0",
                        null,
                        VillagerPurchaseJournal.State.PREPARED,
                        "",
                        900L,
                        900L,
                        null,
                        planned,
                        VillagerPurchaseJournal.MaterialReturnState.NOT_ACQUIRED));
        assertTrue(journal.markAcquisitionPending("order-acq-step", "acquisition_pending", 950L));
        assertTrue(
                journal.findById("order-acq-step").orElseThrow().isMaterialAcquisitionPending());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-not-acquired").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING,
                restored.materialReturnState(),
                "restart leaves acquisition pending (never auto not-acquired)");
        assertEquals(planned, restored.consumedMaterialsSnapshot());
        assertTrue(reopened.hasPendingForPlayer(playerUuid));

        assertTrue(
                reopened.confirmNotAcquired("order-not-acquired", "materials_not_acquired", 1_100L));
        assertTrue(
                reopened.confirmNotAcquired("order-not-acquired", "materials_not_acquired", 1_110L),
                "not-acquired confirmation is idempotent");
        VillagerPurchaseJournal.OrderRecord notAcquired =
                reopened.findById("order-not-acquired").orElseThrow();
        assertTrue(notAcquired.isMaterialNotAcquired());
        assertFalse(notAcquired.blocksTerminalTransition());
        assertTrue(reopened.markRejected("order-not-acquired", "materials_not_acquired", 1_200L));
        assertTrue(reopened.confirmNotAcquired("order-acq-step", "materials_not_acquired", 1_210L));
        assertTrue(reopened.markRejected("order-acq-step", "materials_not_acquired", 1_220L));
        assertTrue(reopened.listPending().isEmpty(), "explicit empty removal terminates safely");
        assertFalse(reopened.hasPendingForPlayer(playerUuid));
        reopened.close();
    }

    // 受付9c895062 P1-1 (journal side): ACQUISITION_UNKNOWN holds across restart (planned
    // snapshot retained, player blocked, no terminal/guessed return), and the same order can
    // later be reconciled to the actual acquired snapshot explicitly.
    @Test
    void acquisitionUnknownSurvivesRestartAndReconcilesOnSameOrder() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\",\"d29ybGQ=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                barterPrepared("order-acq-unknown", playerUuid, "charge-acq-unk", planned, 1_000L));
        assertTrue(journal.markAcquisitionUnknown("order-acq-unknown", "acquisition_unknown", 1_100L));
        assertTrue(
                journal.markAcquisitionUnknown("order-acq-unknown", "acquisition_unknown", 1_110L),
                "unknown marking is idempotent");
        assertFalse(journal.markRejected("order-acq-unknown", "rejected_uncharged", 1_120L));
        assertFalse(
                journal.confirmNotAcquired("order-acq-unknown", "materials_not_acquired", 1_130L),
                "unknown acquisition is never downgraded to not-acquired");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-acq-unknown").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_UNKNOWN,
                restored.materialReturnState());
        assertEquals(planned, restored.consumedMaterialsSnapshot());
        assertTrue(restored.isMaterialAcquisitionUnknown());
        assertTrue(restored.blocksTerminalTransition());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "unknown acquisition keeps blocking after restart");

        // Explicit reconciliation on the same order: actual snapshot -> acquired -> held
        // unconfirmed (受付318939f2: no automatic receipt confirmation exists any more, so the
        // reconciled order holds the full actual snapshot non-terminal for authoritative
        // receipt/claim verification instead of terminating on an addItem outcome).
        assertTrue(
                reopened.markAcquiredPendingReturn(
                        "order-acq-unknown", actual, "materials_acquired", 1_200L));
        assertEquals(
                actual,
                reopened.findById("order-acq-unknown").orElseThrow().consumedMaterialsSnapshot());
        assertTrue(
                reopened.beginMaterialReturn(
                        "order-acq-unknown", "material_return_unconfirmed", 1_300L));
        assertFalse(
                reopened.markRejected("order-acq-unknown", "rejected_uncharged", 1_400L),
                "reconciled-but-unreceived materials still refuse the terminal record");
        VillagerPurchaseJournal.OrderRecord reconciledHeld =
                reopened.findById("order-acq-unknown").orElseThrow();
        assertEquals(actual, reconciledHeld.consumedMaterialsSnapshot(), "full snapshot retained");
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                reconciledHeld.materialReturnState());
        assertTrue(reconciledHeld.isPending());
        reopened.close();

        VillagerPurchaseJournal reopenedAgain = reopenJournal();
        assertEquals(
                reconciledHeld,
                reopenedAgain.findById("order-acq-unknown").orElseThrow(),
                "reconciled unconfirmed hold survives a second restart unchanged (no auto-return)");
        assertTrue(reopenedAgain.hasPendingForPlayer(playerUuid));
        reopenedAgain.close();
    }

    // 受付9c895062 P1-1 (journal side): a COMMIT-unknown actual-acquired record holds either
    // way — rolled back leaves ACQUISITION_PENDING (then explicitly UNKNOWN), landed leaves
    // ACQUIRED_PENDING_RETURN. The service sends no charge in both outcomes (dispatch is
    // sequenced after this record); classification is the held commit-unknown outcome.
    @Test
    void acquiredRecordCommitUnknownHoldsInBothOutcomes() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                barterPrepared("order-acq-rolledback", playerUuid, "charge-acq-rb", planned, 1_000L));
        VillagerPurchaseJournal.beforeCommitHookForTest =
                () -> {
                    throw new IllegalStateException("injected COMMIT failure (rolled back)");
                };
        try {
            VillagerPurchaseJournal.JournalCommitUnknownException unknown =
                    assertThrows(
                            VillagerPurchaseJournal.JournalCommitUnknownException.class,
                            () ->
                                    journal.markAcquiredPendingReturn(
                                            "order-acq-rolledback", actual, "materials_acquired", 1_100L));
            assertTrue(
                    VillagerPurchaseService.isJournalCommitUnknown(unknown),
                    "rolled-back commit-unknown still classifies as hold, never pre-send release");
        } finally {
            VillagerPurchaseJournal.beforeCommitHookForTest = null;
        }
        VillagerPurchaseJournal.OrderRecord stillPending =
                journal.findById("order-acq-rolledback").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_PENDING,
                stillPending.materialReturnState());
        assertEquals(planned, stillPending.consumedMaterialsSnapshot(), "planned snapshot retained");
        assertTrue(journal.markAcquisitionUnknown("order-acq-rolledback", "acquisition_unknown", 1_200L));

        journal.createPrepared(
                barterPrepared("order-acq-landed", playerUuid, "charge-acq-landed", planned, 2_000L));
        VillagerPurchaseJournal.afterCommitHookForTest =
                () -> {
                    VillagerPurchaseJournal.afterCommitHookForTest = null;
                    throw new IllegalStateException("injected post-commit check failure");
                };
        try {
            assertThrows(
                    VillagerPurchaseJournal.JournalCommitUnknownException.class,
                    () ->
                            journal.markAcquiredPendingReturn(
                                    "order-acq-landed", actual, "materials_acquired", 2_100L),
                    "landed-but-unconfirmed acquired record surfaces as commit-unknown (held)");
        } finally {
            VillagerPurchaseJournal.afterCommitHookForTest = null;
        }
        VillagerPurchaseJournal.OrderRecord landed =
                journal.findById("order-acq-landed").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                landed.materialReturnState(),
                "the landed acquired record is durable despite the thrown failure");
        assertEquals(actual, landed.consumedMaterialsSnapshot());
        assertFalse(
                journal.markAcquisitionUnknown("order-acq-landed", "acquisition_unknown", 2_200L),
                "an already-acquired row is never rewritten to unknown");
        assertTrue(landed.blocksTerminalTransition());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_UNKNOWN,
                reopened.findById("order-acq-rolledback").orElseThrow().materialReturnState());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                reopened.findById("order-acq-landed").orElseThrow().materialReturnState());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "both held outcomes keep blocking after restart (no bill/return by guess)");
        reopened.close();
    }

    // 受付318939f2 (journal side): there is no remainder-narrowing writer any more. A partial
    // physical grant or an exception mid-grant can never prove which stacks (if any) durably
    // landed in the owner's inventory, so the full actual snapshot is retained exactly — no
    // unconfirmed range is excluded — and the order holds non-terminal across restarts with
    // no automatic re-grant/double return. String snapshots stand in for real ItemStacks here
    // because this module's tests run without a Bukkit server (see B271BagPurchasePreflightTest,
    // which aborts real-ItemStack cases via Assumptions when no registry is available).
    @Test
    void unconfirmedMaterialReturnRetainsFullSnapshotWithoutNarrowing() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\",\"d29ybGQ=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                barterPrepared("order-remainder", playerUuid, "charge-remainder", planned, 1_000L));
        assertTrue(
                journal.markAcquiredPendingReturn("order-remainder", actual, "materials_acquired", 1_100L));
        assertTrue(
                journal.beginMaterialReturn(
                        "order-remainder", "material_return_unconfirmed", 1_200L));
        VillagerPurchaseJournal.OrderRecord held =
                journal.findById("order-remainder").orElseThrow();
        assertEquals(
                actual,
                held.consumedMaterialsSnapshot(),
                "full snapshot retained: no landed-looking stack is excluded from the obligation");
        assertTrue(held.hasMaterialReturnObligation());
        assertFalse(
                held.isMaterialReturnConfirmed(),
                "an unconfirmed hold is never a confirmed receipt");
        assertFalse(journal.markRejected("order-remainder", "rejected_uncharged", 1_250L));
        assertFalse(journal.markRefunded("order-remainder", "refund_confirmed", 1_260L));
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertEquals(
                held,
                reopened.findById("order-remainder").orElseThrow(),
                "full retained snapshot + fixed hold reason survive restart exactly");
        assertEquals(actual, reopened.findById("order-remainder").orElseThrow().consumedMaterialsSnapshot());
        assertTrue(
                reopened.beginMaterialReturn(
                        "order-remainder", "material_return_unconfirmed", 1_300L),
                "re-asserting the hold after restart is idempotent and grants nothing");
        assertEquals(
                actual,
                reopened.findById("order-remainder").orElseThrow().consumedMaterialsSnapshot(),
                "restart/re-assert never narrows, returns, or confirms by guess");
        assertFalse(reopened.markRejected("order-remainder", "rejected_uncharged", 1_400L));
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "unconfirmed hold keeps blocking re-acceptance after restart");
        reopened.close();
    }

    // 受付318939f2 (journal side): the coin-refund record and the material obligation are
    // separate. REFUND_PENDING (fixed derived key + amount) commits before any coin posting,
    // but while the full material snapshot is held unconfirmed the journal refuses the
    // REFUNDED terminal record: the order stays REFUND_PENDING + ACQUIRED_PENDING_RETURN,
    // blocking, across a restart — and startup restore never re-sends the refund (restore is
    // read-only registration; the same fixed key/amount row is simply what reopens).
    @Test
    void coinRefundPendingStaysSeparateFromUnconfirmedMaterialHold() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\",\"d29ybGQ=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                barterPrepared("order-coin-sep", playerUuid, "charge-coin-sep", planned, 1_000L));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-coin-sep", actual, "materials_acquired", 1_100L));
        assertTrue(journal.markChargeConfirmed("order-coin-sep", "charge_confirmed", 1_150L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-coin-sep", "charge-coin-sep-refund-0", 300L,
                        "villager_barter_refund", 1_200L),
                "REFUND_PENDING record (existing sequence step 1) commits durably");
        assertTrue(
                journal.beginMaterialReturn(
                        "order-coin-sep", "material_return_unconfirmed", 1_250L));
        assertFalse(
                journal.markRefunded("order-coin-sep", "refund_confirmed", 1_300L),
                "coin-refund confirmation cannot terminate while materials are unconfirmed");
        VillagerPurchaseJournal.OrderRecord held =
                journal.findById("order-coin-sep").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REFUND_PENDING, held.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                held.materialReturnState());
        assertEquals(actual, held.consumedMaterialsSnapshot(), "full material snapshot retained");
        assertEquals(Long.valueOf(300L), held.refundPriceMinorOrNull());
        assertEquals("charge-coin-sep-refund-0", held.refundKey());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-coin-sep").orElseThrow();
        assertEquals(held, restored, "separate coin/material hold survives restart exactly");
        assertTrue(restored.isPending());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "restart blocks re-acceptance; nothing is auto-re-posted or auto-returned");
        assertFalse(reopened.markRefunded("order-coin-sep", "refund_confirmed", 1_400L));
        reopened.close();
    }

    // 受付9c895062: a genuine schema-v3 database (v3 CHECK, user_version=3, valid marker/
    // ledger/meta generation) is a foreign generation for the v5 journal: openExisting fails
    // closed, attempts no migration, and preserves every original byte.
    @Test
    void schemaV3DatabaseFailsClosedWithoutMigration() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("schema-v3"));
        Path db = dir.resolve("purchase-orders.db");
        String token = UUID.randomUUID().toString();
        String nonceHash = "a".repeat(64);
        String environment = VillagerPurchaseJournal.environmentFor(db);
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute(
                    "CREATE TABLE purchase_orders (order_id TEXT PRIMARY KEY,"
                            + " player_uuid TEXT NOT NULL, kind TEXT NOT NULL,"
                            + " target_info TEXT NOT NULL DEFAULT '',"
                            + " price_minor INTEGER NOT NULL CHECK(price_minor >= 0),"
                            + " charge_key TEXT NOT NULL UNIQUE, refund_key TEXT NOT NULL,"
                            + " refund_price_minor INTEGER,"
                            + " state TEXT NOT NULL CHECK(state IN ('PREPARED',"
                            + "'CHARGE_CONFIRMED','REFUND_PENDING','COMPLETED','REFUNDED',"
                            + "'REJECTED')), reason TEXT NOT NULL DEFAULT '',"
                            + " created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL,"
                            + " delivered_at_ms INTEGER,"
                            + " consumed_materials_snapshot TEXT NOT NULL DEFAULT '',"
                            + " material_return_state TEXT NOT NULL DEFAULT 'NONE'"
                            + " CHECK(material_return_state IN ('NONE','PENDING_RETURN',"
                            + "'RETURN_CONFIRMED','CONSUMED_DELIVERED')))");
            st.execute(
                    "CREATE TABLE purchase_journal_meta (id INTEGER PRIMARY KEY CHECK(id = 1),"
                            + " generation_token TEXT NOT NULL,"
                            + " approval_state TEXT NOT NULL"
                            + " CHECK(approval_state IN ('PENDING','CONSUMED')),"
                            + " approval_nonce_hash TEXT NOT NULL, environment TEXT NOT NULL,"
                            + " purpose TEXT NOT NULL)");
            st.execute("CREATE INDEX idx_purchase_orders_pending_player"
                    + " ON purchase_orders(player_uuid, state)");
            st.execute("CREATE INDEX idx_purchase_orders_state_created"
                    + " ON purchase_orders(state, created_at_ms)");
            st.execute("PRAGMA user_version=3");
            try (var ps =
                    conn.prepareStatement(
                            "INSERT INTO purchase_journal_meta(id,generation_token,"
                                    + " approval_state,approval_nonce_hash,environment,purpose)"
                                    + " VALUES(1,?,'CONSUMED',?,?,?)")) {
                ps.setString(1, token);
                ps.setString(2, nonceHash);
                ps.setString(3, environment);
                ps.setString(4, VillagerPurchaseJournal.INIT_APPROVAL_PURPOSE);
                ps.executeUpdate();
            }
        }
        Path marker = VillagerPurchaseJournal.markerFileFor(db);
        Files.writeString(marker, token + "\n", StandardCharsets.UTF_8);
        Path ledger = VillagerPurchaseJournal.initConsumptionLedgerFileFor(db);
        Files.writeString(
                ledger,
                "FUGU_PURCHASE_JOURNAL_INIT_CONSUMED_V1\n"
                        + "environment="
                        + environment
                        + "\n"
                        + "purpose="
                        + VillagerPurchaseJournal.INIT_APPROVAL_PURPOSE
                        + "\n"
                        + "generation="
                        + token
                        + "\n"
                        + "approval_nonce_hash="
                        + nonceHash
                        + "\n",
                StandardCharsets.UTF_8);
        // Checkpoint the WAL away so the strict entry absence proof is about the v3 DB itself.
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        Files.deleteIfExists(VillagerPurchaseJournal.walFileFor(db));
        Files.deleteIfExists(VillagerPurchaseJournal.shmFileFor(db));
        byte[] dbBefore = Files.readAllBytes(db);
        byte[] markerBefore = Files.readAllBytes(marker);
        byte[] ledgerBefore = Files.readAllBytes(ledger);
        assertEquals(5, VillagerPurchaseJournal.SCHEMA_VERSION);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "schema v3 fails closed for the v5 journal (no migration)");
        assertArrayEquals(dbBefore, Files.readAllBytes(db), "v3 DB bytes preserved, unmigrated");
        assertArrayEquals(markerBefore, Files.readAllBytes(marker), "marker preserved");
        assertArrayEquals(ledgerBefore, Files.readAllBytes(ledger), "ledger preserved");
    }

    // 受付d62765a7: a genuine schema-v4 database (v4 columns/CHECK, user_version=4, valid
    // marker/ledger/meta generation) is a foreign generation for the v5 journal: openExisting
    // fails closed, attempts no migration, and preserves every original byte.
    @Test
    void schemaV4DatabaseFailsClosedWithoutMigration() throws Exception {
        Path dir = Files.createDirectories(tempDir.resolve("schema-v4"));
        Path db = dir.resolve("purchase-orders.db");
        String token = UUID.randomUUID().toString();
        String nonceHash = "b".repeat(64);
        String environment = VillagerPurchaseJournal.environmentFor(db);
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute(
                    "CREATE TABLE purchase_orders (order_id TEXT PRIMARY KEY,"
                            + " player_uuid TEXT NOT NULL, kind TEXT NOT NULL,"
                            + " target_info TEXT NOT NULL DEFAULT '',"
                            + " price_minor INTEGER NOT NULL CHECK(price_minor >= 0),"
                            + " charge_key TEXT NOT NULL UNIQUE, refund_key TEXT NOT NULL,"
                            + " refund_price_minor INTEGER,"
                            + " state TEXT NOT NULL CHECK(state IN ('PREPARED',"
                            + "'CHARGE_CONFIRMED','REFUND_PENDING','COMPLETED','REFUNDED',"
                            + "'REJECTED')), reason TEXT NOT NULL DEFAULT '',"
                            + " created_at_ms INTEGER NOT NULL, updated_at_ms INTEGER NOT NULL,"
                            + " delivered_at_ms INTEGER,"
                            + " consumed_materials_snapshot TEXT NOT NULL DEFAULT '',"
                            + " material_return_state TEXT NOT NULL DEFAULT 'NONE'"
                            + " CHECK(material_return_state IN ('NONE','NOT_ACQUIRED',"
                            + "'ACQUISITION_PENDING','ACQUISITION_UNKNOWN',"
                            + "'ACQUIRED_PENDING_RETURN','PENDING_RETURN',"
                            + "'RETURN_CONFIRMED','CONSUMED_DELIVERED')))");
            st.execute(
                    "CREATE TABLE purchase_journal_meta (id INTEGER PRIMARY KEY CHECK(id = 1),"
                            + " generation_token TEXT NOT NULL,"
                            + " approval_state TEXT NOT NULL"
                            + " CHECK(approval_state IN ('PENDING','CONSUMED')),"
                            + " approval_nonce_hash TEXT NOT NULL, environment TEXT NOT NULL,"
                            + " purpose TEXT NOT NULL)");
            st.execute("CREATE INDEX idx_purchase_orders_pending_player"
                    + " ON purchase_orders(player_uuid, state)");
            st.execute("CREATE INDEX idx_purchase_orders_state_created"
                    + " ON purchase_orders(state, created_at_ms)");
            st.execute("PRAGMA user_version=4");
            try (var ps =
                    conn.prepareStatement(
                            "INSERT INTO purchase_journal_meta(id,generation_token,"
                                    + " approval_state,approval_nonce_hash,environment,purpose)"
                                    + " VALUES(1,?,'CONSUMED',?,?,?)")) {
                ps.setString(1, token);
                ps.setString(2, nonceHash);
                ps.setString(3, environment);
                ps.setString(4, VillagerPurchaseJournal.INIT_APPROVAL_PURPOSE);
                ps.executeUpdate();
            }
        }
        Path marker = VillagerPurchaseJournal.markerFileFor(db);
        Files.writeString(marker, token + "\n", StandardCharsets.UTF_8);
        Path ledger = VillagerPurchaseJournal.initConsumptionLedgerFileFor(db);
        Files.writeString(
                ledger,
                "FUGU_PURCHASE_JOURNAL_INIT_CONSUMED_V1\n"
                        + "environment="
                        + environment
                        + "\n"
                        + "purpose="
                        + VillagerPurchaseJournal.INIT_APPROVAL_PURPOSE
                        + "\n"
                        + "generation="
                        + token
                        + "\n"
                        + "approval_nonce_hash="
                        + nonceHash
                        + "\n",
                StandardCharsets.UTF_8);
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db);
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
        }
        Files.deleteIfExists(VillagerPurchaseJournal.walFileFor(db));
        Files.deleteIfExists(VillagerPurchaseJournal.shmFileFor(db));
        byte[] dbBefore = Files.readAllBytes(db);
        byte[] markerBefore = Files.readAllBytes(marker);
        byte[] ledgerBefore = Files.readAllBytes(ledger);
        assertEquals(5, VillagerPurchaseJournal.SCHEMA_VERSION);
        assertThrows(
                IllegalStateException.class,
                () -> VillagerPurchaseJournal.openExisting(db),
                "schema v4 fails closed for the v5 journal (no migration)");
        assertArrayEquals(dbBefore, Files.readAllBytes(db), "v4 DB bytes preserved, unmigrated");
        assertArrayEquals(markerBefore, Files.readAllBytes(marker), "marker preserved");
        assertArrayEquals(ledgerBefore, Files.readAllBytes(ledger), "ledger preserved");
    }

    // 受付d62765a7: the coin-refund confirmation is a separate durable state on the same
    // REFUND_PENDING order — strictly bound to order + owner + fixed refund key + refund
    // amount, it survives restart and never discharges the held material obligation (terminal
    // stays refused, state/reason/material state untouched).
    @Test
    void coinRefundConfirmationIsSeparateDurableStateBoundToFixedKeyAndAmount() {
        String playerUuid = player();
        String otherPlayerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\"]";
        String refundKey = "charge-coin-conf-refund-0";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                barterPrepared("order-coin-conf", playerUuid, "charge-coin-conf", planned, 1_000L));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-coin-conf", actual, "materials_acquired", 1_100L));
        assertTrue(journal.markChargeConfirmed("order-coin-conf", "charge_confirmed", 1_200L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-coin-conf", refundKey, 300L, "villager_gone", 1_300L));
        VillagerPurchaseJournal.OrderRecord before =
                journal.findById("order-coin-conf").orElseThrow();
        assertFalse(before.isCoinRefundConfirmed(), "no coin confirmation bound yet");
        assertEquals(null, before.coinRefundConfirmedAtMsOrNull());
        assertEquals("", before.coinRefundConfirmationKey());

        // Wrong amount / wrong key / wrong order / blank key / wrong or blank owner are all
        // refused without a write.
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", playerUuid, refundKey, 301L, 1_400L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf",
                        playerUuid,
                        "charge-coin-conf-refund-9",
                        300L,
                        1_400L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-absent", playerUuid, refundKey, 300L, 1_400L));
        assertFalse(
                journal.markCoinRefundConfirmed("order-coin-conf", playerUuid, "", 300L, 1_400L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", playerUuid, "  ", 300L, 1_400L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", otherPlayerUuid, refundKey, 300L, 1_400L),
                "different owner refuses (SQL player_uuid binding)");
        assertFalse(
                journal.markCoinRefundConfirmed("order-coin-conf", null, refundKey, 300L, 1_400L),
                "null owner refuses");
        assertFalse(
                journal.markCoinRefundConfirmed("order-coin-conf", "", refundKey, 300L, 1_400L),
                "blank owner refuses");
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", "  ", refundKey, 300L, 1_400L),
                "whitespace owner refuses");
        assertEquals(before, journal.findById("order-coin-conf").orElseThrow());

        // Correct owner + fixed key + amount on the REFUND_PENDING row records durably.
        assertTrue(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", playerUuid, refundKey, 300L, 1_700L));
        VillagerPurchaseJournal.OrderRecord after =
                journal.findById("order-coin-conf").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.State.REFUND_PENDING,
                after.state(),
                "coin confirmation never changes the order state");
        assertEquals(before.reason(), after.reason(), "reason untouched");
        assertEquals(before.updatedAtMs(), after.updatedAtMs(), "updated_at untouched");
        assertEquals(
                before.materialReturnState(), after.materialReturnState(), "material state untouched");
        assertEquals(actual, after.consumedMaterialsSnapshot(), "material snapshot untouched");
        assertEquals(Long.valueOf(1_700L), after.coinRefundConfirmedAtMsOrNull());
        assertEquals(refundKey, after.coinRefundConfirmationKey());
        assertTrue(after.isCoinRefundConfirmed(), "strictly bound coin confirmation reads true");
        assertTrue(after.hasMaterialReturnObligation(), "material obligation still held");
        assertTrue(after.blocksTerminalTransition(), "material hold still blocks termination");

        // Idempotent for the same owner/key/amount (first confirmation time preserved); a
        // different owner, key, or amount afterwards is refused and changes nothing.
        assertTrue(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", playerUuid, refundKey, 300L, 1_900L));
        assertEquals(
                Long.valueOf(1_700L),
                journal.findById("order-coin-conf").orElseThrow().coinRefundConfirmedAtMsOrNull());
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf",
                        playerUuid,
                        "charge-coin-conf-refund-9",
                        300L,
                        1_950L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", playerUuid, refundKey, 301L, 1_950L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", otherPlayerUuid, refundKey, 300L, 1_950L),
                "different owner refuses even against an already-confirmed row");
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-conf", null, refundKey, 300L, 1_950L),
                "null owner refuses even against an already-confirmed row");
        assertEquals(after, journal.findById("order-coin-conf").orElseThrow());

        // The material hold still refuses the REFUNDED terminal: coin confirmation and material
        // non-confirmation are not conflated (effective outcome separates them).
        assertFalse(
                journal.markRefunded("order-coin-conf", "refund_confirmed", 2_000L),
                "terminal refused while materials are unconfirmed, despite coin confirmation");
        assertEquals(
                VillagerPurchaseService.RefundOutcome.CONFIRMED,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        true, false, after.blocksTerminalTransition()),
                "coin side confirmed, material side still held");
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        true, false, false),
                "a non-material terminal failure stays UNKNOWN");
        assertEquals(
                VillagerPurchaseService.RefundOutcome.UNKNOWN,
                VillagerPurchaseService.effectiveRefundOutcomeAfterCoinConfirmation(
                        false, true, true),
                "without the durable coin record even a terminal-looking outcome is UNKNOWN");

        // A non-REFUND_PENDING order (PREPARED, then CHARGE_CONFIRMED) can never be bound.
        journal.createPrepared(
                prepared("order-coin-state", playerUuid, "charge-coin-state", 2_100L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-state", playerUuid, "charge-coin-state-refund-0", 500L, 2_200L),
                "PREPARED state refuses");
        assertTrue(journal.markChargeConfirmed("order-coin-state", "charge_confirmed", 2_300L));
        assertFalse(
                journal.markCoinRefundConfirmed(
                        "order-coin-state", playerUuid, "charge-coin-state-refund-0", 500L, 2_400L),
                "CHARGE_CONFIRMED state refuses (REFUND_PENDING only)");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-coin-conf").orElseThrow();
        assertEquals(after, restored, "coin confirmation + material hold survive restart exactly");
        assertTrue(restored.isCoinRefundConfirmed(), "coin confirmation preserved across restart");
        assertTrue(restored.hasMaterialReturnObligation(), "material hold preserved across restart");
        assertFalse(
                reopened.markRefunded("order-coin-conf", "refund_confirmed", 3_000L),
                "terminal still refused after restart (no automatic re-post or release)");
        assertTrue(reopened.hasPendingForPlayer(playerUuid), "order still blocks after restart");
        reopened.close();
    }

    // 受付d62765a7: isCoinRefundConfirmed is strict — only a non-blank owner, a non-null time,
    // a non-blank key equal to the fixed refund key, and a present refund amount count;
    // tampered/mismatched combinations never read as confirmed.
    @Test
    void coinRefundConfirmedPredicateIsStrict() {
        String playerUuid = player();
        VillagerPurchaseJournal.OrderRecord bound =
                new VillagerPurchaseJournal.OrderRecord(
                        "order-pure-coin",
                        playerUuid,
                        "barter",
                        "villager:v1:0",
                        300L,
                        "charge-pure-coin",
                        "charge-pure-coin-refund-0",
                        300L,
                        VillagerPurchaseJournal.State.REFUND_PENDING,
                        "villager_gone",
                        1_000L,
                        1_300L,
                        null,
                        "[\"aGVsbG8=\"]",
                        VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                        1_700L,
                        "charge-pure-coin-refund-0");
        assertTrue(bound.isCoinRefundConfirmed());
        assertFalse(
                new VillagerPurchaseJournal.OrderRecord(
                                bound.orderId(),
                                bound.playerUuid(),
                                bound.kind(),
                                bound.targetInfo(),
                                bound.priceMinor(),
                                bound.chargeKey(),
                                bound.refundKey(),
                                bound.refundPriceMinorOrNull(),
                                bound.state(),
                                bound.reason(),
                                bound.createdAtMs(),
                                bound.updatedAtMs(),
                                bound.deliveredAtMsOrNull(),
                                bound.consumedMaterialsSnapshot(),
                                bound.materialReturnState(),
                                bound.coinRefundConfirmedAtMsOrNull(),
                                "charge-pure-coin-refund-9")
                        .isCoinRefundConfirmed(),
                "confirmation key mismatch is not confirmed");
        assertFalse(
                new VillagerPurchaseJournal.OrderRecord(
                                bound.orderId(),
                                bound.playerUuid(),
                                bound.kind(),
                                bound.targetInfo(),
                                bound.priceMinor(),
                                bound.chargeKey(),
                                bound.refundKey(),
                                bound.refundPriceMinorOrNull(),
                                bound.state(),
                                bound.reason(),
                                bound.createdAtMs(),
                                bound.updatedAtMs(),
                                bound.deliveredAtMsOrNull(),
                                bound.consumedMaterialsSnapshot(),
                                bound.materialReturnState(),
                                bound.coinRefundConfirmedAtMsOrNull(),
                                "")
                        .isCoinRefundConfirmed(),
                "blank confirmation key is not confirmed");
        assertFalse(
                new VillagerPurchaseJournal.OrderRecord(
                                bound.orderId(),
                                bound.playerUuid(),
                                bound.kind(),
                                bound.targetInfo(),
                                bound.priceMinor(),
                                bound.chargeKey(),
                                bound.refundKey(),
                                bound.refundPriceMinorOrNull(),
                                bound.state(),
                                bound.reason(),
                                bound.createdAtMs(),
                                bound.updatedAtMs(),
                                bound.deliveredAtMsOrNull(),
                                bound.consumedMaterialsSnapshot(),
                                bound.materialReturnState(),
                                null,
                                bound.coinRefundConfirmationKey())
                        .isCoinRefundConfirmed(),
                "missing confirmation time is not confirmed");
        assertFalse(
                new VillagerPurchaseJournal.OrderRecord(
                                bound.orderId(),
                                bound.playerUuid(),
                                bound.kind(),
                                bound.targetInfo(),
                                bound.priceMinor(),
                                bound.chargeKey(),
                                bound.refundKey(),
                                null,
                                bound.state(),
                                bound.reason(),
                                bound.createdAtMs(),
                                bound.updatedAtMs(),
                                bound.deliveredAtMsOrNull(),
                                bound.consumedMaterialsSnapshot(),
                                bound.materialReturnState(),
                                bound.coinRefundConfirmedAtMsOrNull(),
                                bound.coinRefundConfirmationKey())
                        .isCoinRefundConfirmed(),
                "missing refund amount is not confirmed");
        assertFalse(
                new VillagerPurchaseJournal.OrderRecord(
                                bound.orderId(),
                                bound.playerUuid(),
                                bound.kind(),
                                bound.targetInfo(),
                                bound.priceMinor(),
                                bound.chargeKey(),
                                "charge-pure-coin-refund-1",
                                bound.refundPriceMinorOrNull(),
                                bound.state(),
                                bound.reason(),
                                bound.createdAtMs(),
                                bound.updatedAtMs(),
                                bound.deliveredAtMsOrNull(),
                                bound.consumedMaterialsSnapshot(),
                                bound.materialReturnState(),
                                bound.coinRefundConfirmedAtMsOrNull(),
                                bound.coinRefundConfirmationKey())
                        .isCoinRefundConfirmed(),
                "refund-key mismatch is not confirmed");
        assertFalse(
                new VillagerPurchaseJournal.OrderRecord(
                                bound.orderId(),
                                "",
                                bound.kind(),
                                bound.targetInfo(),
                                bound.priceMinor(),
                                bound.chargeKey(),
                                bound.refundKey(),
                                bound.refundPriceMinorOrNull(),
                                bound.state(),
                                bound.reason(),
                                bound.createdAtMs(),
                                bound.updatedAtMs(),
                                bound.deliveredAtMsOrNull(),
                                bound.consumedMaterialsSnapshot(),
                                bound.materialReturnState(),
                                bound.coinRefundConfirmedAtMsOrNull(),
                                bound.coinRefundConfirmationKey())
                        .isCoinRefundConfirmed(),
                "blank owner is not confirmed");
        assertFalse(
                new VillagerPurchaseJournal.OrderRecord(
                                bound.orderId(),
                                null,
                                bound.kind(),
                                bound.targetInfo(),
                                bound.priceMinor(),
                                bound.chargeKey(),
                                bound.refundKey(),
                                bound.refundPriceMinorOrNull(),
                                bound.state(),
                                bound.reason(),
                                bound.createdAtMs(),
                                bound.updatedAtMs(),
                                bound.deliveredAtMsOrNull(),
                                bound.consumedMaterialsSnapshot(),
                                bound.materialReturnState(),
                                bound.coinRefundConfirmedAtMsOrNull(),
                                bound.coinRefundConfirmationKey())
                        .isCoinRefundConfirmed(),
                "missing owner is not confirmed");
    }

    // Patrol P1 (journal side): the coin-0 (item-only) order is durable BEFORE any inventory
    // removal (planned snapshot + ACQUISITION_PENDING, price 0, unique charge/refund keys), so
    // an interruption before the removal outcome is recorded restarts blocked on the same
    // order; only an explicitly proven empty removal may confirm NOT_ACQUIRED and terminate.
    @Test
    void itemOnlyCoinZeroOrderDurableBeforeRemovalAndNotAcquiredTerminates() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                coin0BarterPrepared("order-coin0-pending", playerUuid, "charge-coin0-pending", planned, 1_000L));
        assertFalse(
                journal.markRejected("order-coin0-pending", "materials_not_acquired", 1_050L),
                "acquisition-pending blocks any terminal record before the removal outcome");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-coin0-pending").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.PREPARED, restored.state());
        assertEquals(0L, restored.priceMinor(), "coin-0 order carries no charge amount");
        assertEquals("charge-coin0-pending", restored.chargeKey());
        assertEquals("charge-coin0-pending-refund-0", restored.refundKey());
        assertEquals(
                planned, restored.consumedMaterialsSnapshot(), "planned snapshot durable before removal");
        assertTrue(restored.isMaterialAcquisitionPending());
        assertTrue(restored.blocksTerminalTransition());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "restart keeps the pre-removal coin-0 order blocking");
        assertTrue(
                reopened.confirmNotAcquired("order-coin0-pending", "materials_not_acquired", 1_100L));
        assertTrue(reopened.markRejected("order-coin0-pending", "materials_not_acquired", 1_200L));
        assertTrue(reopened.listPending().isEmpty(), "explicit empty removal terminates safely");
        reopened.close();

        VillagerPurchaseJournal again = reopenJournal();
        VillagerPurchaseJournal.OrderRecord terminal =
                again.findById("order-coin0-pending").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REJECTED, terminal.state());
        assertTrue(terminal.isTerminal());
        assertTrue(terminal.isMaterialNotAcquired());
        assertFalse(again.hasPendingForPlayer(playerUuid));
        again.close();
    }

    // Patrol P1 (journal side): a removal exception / partial-consumption possibility on a
    // coin-0 order holds as ACQUISITION_UNKNOWN across restart — planned snapshot retained,
    // player blocked, never downgraded to not-acquired, and restart performs no automatic
    // return (state/snapshot unchanged); reconciliation is explicit on the same order.
    @Test
    void itemOnlyCoinZeroAcquisitionUnknownHoldsAcrossRestartWithoutAutoReturn() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                coin0BarterPrepared("order-coin0-unknown", playerUuid, "charge-coin0-unk", planned, 1_000L));
        assertTrue(journal.markAcquisitionUnknown("order-coin0-unknown", "acquisition_unknown", 1_100L));
        assertTrue(
                journal.markAcquisitionUnknown("order-coin0-unknown", "acquisition_unknown", 1_110L),
                "unknown marking is idempotent while non-terminal");
        assertFalse(journal.markRejected("order-coin0-unknown", "materials_not_acquired", 1_120L));
        assertFalse(
                journal.confirmNotAcquired("order-coin0-unknown", "materials_not_acquired", 1_130L),
                "unknown acquisition is never downgraded to not-acquired by guess");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-coin0-unknown").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUISITION_UNKNOWN,
                restored.materialReturnState());
        assertEquals(planned, restored.consumedMaterialsSnapshot());
        assertTrue(restored.blocksTerminalTransition());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "unknown acquisition keeps blocking after restart");
        assertFalse(
                restored.isMaterialReturnConfirmed(),
                "restart never auto-returns materials by guess (obligation untouched)");
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                restored.state(),
                "restart leaves the held order non-terminal and unchanged");

        assertTrue(
                reopened.markAcquiredPendingReturn(
                        "order-coin0-unknown", actual, "materials_acquired_pending_return", 1_200L),
                "explicit reconciliation on the same order records the actual consumed snapshot");
        assertEquals(
                actual,
                reopened.findById("order-coin0-unknown").orElseThrow().consumedMaterialsSnapshot());
        reopened.close();
    }

    // Patrol P1 (journal side): the coin-0 success lifecycle mirrors charged barter — actual
    // consumed snapshot (ACQUIRED_PENDING_RETURN) durably before delivery, reasoned no-charge
    // CHARGE_CONFIRMED, then CONSUMED_DELIVERED + delivered-pending before the guarded
    // COMPLETED terminal; every held stage survives restart blocked with no automatic return,
    // and no refund amount is ever bound (price 0, no posting).
    @Test
    void itemOnlyCoinZeroDeliveredLifecycleCompletesOnlyAfterDeliveryRecords() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\",\"d29ybGQ=\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                coin0BarterPrepared("order-coin0-delivered", playerUuid, "charge-coin0-del", planned, 1_000L));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-coin0-delivered", actual, "materials_acquired_pending_return", 1_100L));
        assertFalse(
                journal.markCompleted("order-coin0-delivered", "delivered", 1_150L),
                "PREPARED never completes directly");
        assertTrue(
                journal.transition(
                        "order-coin0-delivered",
                        VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                        "item_only_no_charge_confirmed",
                        1_200L),
                "reasoned no-charge confirmation (service mirror)");
        assertFalse(
                journal.markCompleted("order-coin0-delivered", "delivered", 1_250L),
                "unconfirmed material obligation blocks COMPLETED before the delivery record");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord held =
                reopened.findById("order-coin0-delivered").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.CHARGE_CONFIRMED, held.state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.ACQUIRED_PENDING_RETURN,
                held.materialReturnState(),
                "restart-isolated delivery failure keeps the material obligation (no auto-return)");
        assertEquals(actual, held.consumedMaterialsSnapshot());
        assertEquals(null, held.deliveredAtMsOrNull());
        assertTrue(reopened.hasPendingForPlayer(playerUuid), "held coin-0 order blocks after restart");

        assertTrue(
                reopened.markMaterialsDelivered(
                        "order-coin0-delivered", "materials_consumed_delivered", 1_300L));
        assertTrue(reopened.markDeliveredPending("order-coin0-delivered", "delivered_pending", 1_400L));
        VillagerPurchaseJournal.OrderRecord deliveredPending =
                reopened.findById("order-coin0-delivered").orElseThrow();
        assertFalse(deliveredPending.isTerminal(), "delivered-pending stays non-terminal/blocking");
        assertEquals(1_400L, deliveredPending.deliveredAtMsOrNull());
        assertTrue(reopened.markCompleted("order-coin0-delivered", "delivered", 1_500L));
        reopened.close();

        VillagerPurchaseJournal again = reopenJournal();
        VillagerPurchaseJournal.OrderRecord completed =
                again.findById("order-coin0-delivered").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.COMPLETED, completed.state());
        assertTrue(completed.isTerminal());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.CONSUMED_DELIVERED,
                completed.materialReturnState());
        assertEquals(0L, completed.priceMinor());
        assertEquals(
                null,
                completed.refundPriceMinorOrNull(),
                "coin-0 completion binds no refund (no coin posting exists)");
        assertEquals(actual, completed.consumedMaterialsSnapshot());
        assertEquals(1_400L, completed.deliveredAtMsOrNull());
        assertTrue(again.listPending().isEmpty());
        assertFalse(again.hasPendingForPlayer(playerUuid));
        again.close();
    }

    // Patrol P2: markAcquisitionUnknown must never rewrite a terminal row. In particular a
    // NOT_ACQUIRED order terminated as REJECTED (explicit empty removal) stays terminal even
    // if a later failure questions the outcome; COMPLETED/CONSUMED_DELIVERED and REFUNDED
    // terminal rows are likewise immutable.
    @Test
    void acquisitionUnknownNeverRewritesTerminalRows() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        String actual = "[\"aGVsbG8=\"]";
        VillagerPurchaseJournal journal = initializeJournal();

        // A: NOT_ACQUIRED -> REJECTED (coin-0 explicit-empty safe exit).
        journal.createPrepared(
                coin0BarterPrepared("order-term-rejected", playerUuid, "charge-term-rej", planned, 1_000L));
        assertTrue(journal.confirmNotAcquired("order-term-rejected", "materials_not_acquired", 1_100L));
        assertTrue(journal.markRejected("order-term-rejected", "materials_not_acquired", 1_200L));
        VillagerPurchaseJournal.OrderRecord rejectedBefore =
                journal.findById("order-term-rejected").orElseThrow();
        assertFalse(
                journal.markAcquisitionUnknown("order-term-rejected", "acquisition_unknown", 1_300L),
                "terminal NOT_ACQUIRED row is never rewritten to UNKNOWN");
        assertEquals(
                rejectedBefore,
                journal.findById("order-term-rejected").orElseThrow(),
                "REJECTED/NOT_ACQUIRED terminal row untouched (state/material/reason/snapshot)");

        // B: COMPLETED with CONSUMED_DELIVERED materials.
        journal.createPrepared(
                coin0BarterPrepared("order-term-completed", playerUuid, "charge-term-comp", planned, 2_000L));
        assertTrue(
                journal.markAcquiredPendingReturn(
                        "order-term-completed", actual, "materials_acquired_pending_return", 2_100L));
        assertTrue(
                journal.transition(
                        "order-term-completed",
                        VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                        "item_only_no_charge_confirmed",
                        2_200L));
        assertTrue(
                journal.markMaterialsDelivered(
                        "order-term-completed", "materials_consumed_delivered", 2_300L));
        assertTrue(journal.markDeliveredPending("order-term-completed", "delivered_pending", 2_400L));
        assertTrue(journal.markCompleted("order-term-completed", "delivered", 2_500L));
        VillagerPurchaseJournal.OrderRecord completedBefore =
                journal.findById("order-term-completed").orElseThrow();
        assertFalse(
                journal.markAcquisitionUnknown("order-term-completed", "acquisition_unknown", 2_600L),
                "terminal COMPLETED row is never rewritten to UNKNOWN");
        assertEquals(completedBefore, journal.findById("order-term-completed").orElseThrow());

        // C: REFUNDED terminal (refund-bound, NOT_ACQUIRED material).
        journal.createPrepared(
                coin0BarterPrepared("order-term-refunded", playerUuid, "charge-term-ref", planned, 3_000L));
        assertTrue(journal.confirmNotAcquired("order-term-refunded", "materials_not_acquired", 3_100L));
        assertTrue(
                journal.transition(
                        "order-term-refunded",
                        VillagerPurchaseJournal.State.CHARGE_CONFIRMED,
                        "charge_confirmed",
                        3_200L));
        assertTrue(
                journal.transitionToRefundPending(
                        "order-term-refunded", "charge-term-ref-refund-0", 0L, "refund_pending", 3_300L));
        assertTrue(journal.markRefunded("order-term-refunded", "refunded", 3_400L));
        VillagerPurchaseJournal.OrderRecord refundedBefore =
                journal.findById("order-term-refunded").orElseThrow();
        assertFalse(
                journal.markAcquisitionUnknown("order-term-refunded", "acquisition_unknown", 3_500L),
                "terminal REFUNDED row is never rewritten to UNKNOWN");
        assertEquals(refundedBefore, journal.findById("order-term-refunded").orElseThrow());
        assertTrue(journal.listPending().isEmpty(), "all three terminal rows stay terminal");
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        assertEquals(
                VillagerPurchaseJournal.State.REJECTED,
                reopened.findById("order-term-rejected").orElseThrow().state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.NOT_ACQUIRED,
                reopened.findById("order-term-rejected").orElseThrow().materialReturnState());
        assertEquals(
                VillagerPurchaseJournal.State.COMPLETED,
                reopened.findById("order-term-completed").orElseThrow().state());
        assertEquals(
                VillagerPurchaseJournal.MaterialReturnState.CONSUMED_DELIVERED,
                reopened.findById("order-term-completed").orElseThrow().materialReturnState());
        assertEquals(
                VillagerPurchaseJournal.State.REFUNDED,
                reopened.findById("order-term-refunded").orElseThrow().state());
        reopened.close();
    }

    // 追加P2 (journal side): an explicitly empty removal confirms NOT_ACQUIRED; if the terminal
    // REJECTED record then fails to commit, the service hold path
    // (holdBarterAcquisitionUnknown -> markAcquisitionUnknown) must NOT overwrite that proof
    // with ACQUISITION_UNKNOWN. The non-terminal NOT_ACQUIRED row stays untouched and blocking,
    // awaiting the REJECTED retry/reconciliation, in PREPARED and CHARGE_CONFIRMED alike.
    @Test
    void notAcquiredProofSurvivesFailedRejectedRecordEquivalent() {
        String playerUuid = player();
        String planned = "[\"cGxhbm5lZA==\"]";
        VillagerPurchaseJournal journal = initializeJournal();
        journal.createPrepared(
                barterPrepared("order-na-retry", playerUuid, "charge-na-retry", planned, 1_000L));
        // Explicit empty removal (service mirror): NOT_ACQUIRED is the proven outcome.
        assertTrue(
                journal.confirmNotAcquired("order-na-retry", "materials_not_acquired", 1_100L));
        VillagerPurchaseJournal.OrderRecord proven =
                journal.findById("order-na-retry").orElseThrow();
        assertTrue(proven.isMaterialNotAcquired());
        assertFalse(proven.blocksTerminalTransition());

        // REJECTED record failure equivalent: the terminal record does not commit, then the
        // hold path attempts the acquisition-unknown marking. It must refuse and leave the
        // proven row (state, material state, reason, snapshot, timestamps) untouched.
        assertFalse(
                journal.markAcquisitionUnknown("order-na-retry", "acquisition_unknown", 1_200L),
                "proven NOT_ACQUIRED is never downgraded to UNKNOWN (non-terminal too)");
        assertEquals(
                proven,
                journal.findById("order-na-retry").orElseThrow(),
                "NOT_ACQUIRED proof untouched by the failed-REJECTED hold equivalent");

        // The same retention holds for a CHARGE_CONFIRMED non-terminal NOT_ACQUIRED row.
        journal.createPrepared(
                barterPrepared(
                        "order-na-confirmed", playerUuid, "charge-na-conf", planned, 2_000L));
        assertTrue(
                journal.confirmNotAcquired(
                        "order-na-confirmed", "materials_not_acquired", 2_100L));
        assertTrue(
                journal.markChargeConfirmed("order-na-confirmed", "charge_confirmed", 2_200L));
        VillagerPurchaseJournal.OrderRecord confirmedBefore =
                journal.findById("order-na-confirmed").orElseThrow();
        assertFalse(
                journal.markAcquisitionUnknown(
                        "order-na-confirmed", "acquisition_unknown", 2_300L),
                "CHARGE_CONFIRMED NOT_ACQUIRED is likewise retained, never unknownized");
        assertEquals(
                confirmedBefore, journal.findById("order-na-confirmed").orElseThrow());
        journal.close();

        VillagerPurchaseJournal reopened = reopenJournal();
        VillagerPurchaseJournal.OrderRecord restored =
                reopened.findById("order-na-retry").orElseThrow();
        assertEquals(
                VillagerPurchaseJournal.State.PREPARED,
                restored.state(),
                "failed REJECTED record leaves the order non-terminal, awaiting retry");
        assertTrue(restored.isMaterialNotAcquired(), "not-acquired proof survives restart");
        assertFalse(
                restored.isMaterialAcquisitionUnknown(),
                "never rewritten to ACQUISITION_UNKNOWN by the hold");
        assertFalse(
                restored.blocksTerminalTransition(),
                "retained proof still permits the terminal REJECTED retry");
        assertEquals(planned, restored.consumedMaterialsSnapshot());
        assertEquals("materials_not_acquired", restored.reason());
        assertTrue(
                reopened.hasPendingForPlayer(playerUuid),
                "still blocking while the REJECTED record retry is pending");

        assertTrue(
                reopened.markRejected("order-na-retry", "materials_not_acquired", 1_300L),
                "REJECTED retry commits from the retained NOT_ACQUIRED proof");
        VillagerPurchaseJournal.OrderRecord terminal =
                reopened.findById("order-na-retry").orElseThrow();
        assertEquals(VillagerPurchaseJournal.State.REJECTED, terminal.state());
        assertTrue(terminal.isTerminal());
        assertTrue(terminal.isMaterialNotAcquired());
        reopened.close();
    }
}
