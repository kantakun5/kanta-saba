package dev.fugu.qol.feature.dragon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DragonRewardsServiceTest {

    private static final UUID WORLD = UUID.fromString("00000000-0000-0000-0000-0000000000aa");
    private static final UUID DRAGON = UUID.fromString("00000000-0000-0000-0000-0000000000dd");
    private static final UUID PLAYER_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final DragonCorePort.CoreControlContext CTX =
            new DragonCorePort.CoreControlContext("dep-1", 7L);
    private static final DragonCorePort.JvmIdentity JVM = new DragonCorePort.JvmIdentity(4242L, 1000L);

    @TempDir Path tempDir;

    private static final java.util.concurrent.atomic.AtomicInteger SCENARIO_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();

    private static final class FakeCorePort implements DragonCorePort {
        DragonCorePort.ControlStatus status = DragonCorePort.ControlStatus.active(CTX);
        Function<DragonCorePort.PostingRequest, CompletableFuture<DragonCorePort.PostingResponse>> handler =
                request -> CompletableFuture.completedFuture(DragonCorePort.PostingResponse.error("QUEUE_FULL"));
        int postCalls;
        DragonCorePort.PostingRequest lastRequest;
        volatile String statusThreadName;

        @Override
        public DragonCorePort.ControlStatus status() {
            statusThreadName = Thread.currentThread().getName();
            return status;
        }

        @Override
        public CompletableFuture<DragonCorePort.PostingResponse> postSourceRewardAsync(DragonCorePort.PostingRequest request) {
            postCalls++;
            lastRequest = request;
            return handler.apply(request);
        }
    }

    private final class Scenario implements AutoCloseable {
        final QolDatabase db;
        final Path coreFile;
        final FakeCorePort fake = new FakeCorePort();
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        final DragonRewardsService service;
        final String encounterId = "enc-" + UUID.randomUUID();
        final CoreSqliteVerifier verifier;

        Scenario() throws Exception {
            int seq = SCENARIO_SEQ.incrementAndGet();
            db = new QolDatabase(tempDir.resolve("qol-" + seq + ".db"));
            db.open();
            coreFile = tempDir.resolve("fugu-core-" + seq + ".db");
            createCoreSchema(coreFile);
            verifier = new CoreSqliteVerifier(coreFile);
            Clock clock = Clock.fixed(Instant.ofEpochMilli(5000L), ZoneOffset.UTC);
            service = new DragonRewardsService(db, fake, verifier, executor, () -> JVM, clock, null);
        }

        @Override
        public void close() {
            executor.shutdownNow();
            db.onDisable(false);
        }

        DragonSettlement settlementA190Unknown10() {
            DragonSettlement settlement = new DragonSettlement(encounterId, DRAGON, WORLD, 1L, 200.0, 200.0, 1000L);
            settlement.bufferDamage(PLAYER_A, 190.0, 200.0, 10.0, 0.0, 1L, new Object(), "ENTITY_ATTACK");
            settlement.settleTickEnd(10.0, 0.0);
            settlement.bufferDamage(null, 10.0, 10.0, 0.0, 0.0, 2L, new Object(), "ENTITY_ATTACK");
            settlement.settleTickEnd(0.0, 0.0);
            settlement.onDeath(2L, 0.0);
            return settlement;
        }

        DragonSettlement settlementA90Unknown110() {
            DragonSettlement settlement = new DragonSettlement(encounterId, DRAGON, WORLD, 1L, 200.0, 200.0, 1000L);
            settlement.bufferDamage(PLAYER_A, 90.0, 200.0, 110.0, 0.0, 1L, new Object(), "ENTITY_ATTACK");
            settlement.settleTickEnd(110.0, 0.0);
            settlement.bufferDamage(null, 110.0, 110.0, 0.0, 0.0, 2L, new Object(), "ENTITY_ATTACK");
            settlement.settleTickEnd(0.0, 0.0);
            settlement.onDeath(2L, 0.0);
            return settlement;
        }

        DragonRewardsService.FinalizeResult finalize(DragonSettlement settlement) throws Exception {
            service.createEncounter(encounterId, DRAGON, WORLD, 1L, true, false, 200.0, 1000L).get(5, TimeUnit.SECONDS);
            for (DragonSettlement.HitRecord hit : settlement.hits()) {
                service.appendHit(hit).get(5, TimeUnit.SECONDS);
            }
            for (DragonSettlement.CrystalRecord crystal : settlement.crystals()) {
                service.appendCrystal(encounterId, crystal).get(5, TimeUnit.SECONDS);
            }
            return service.finalizeEncounter(encounterId, settlement, WORLD, 1L, 2000L).get(5, TimeUnit.SECONDS);
        }

        String opStatus(String opId) throws Exception {
            return db.call(
                            conn -> {
                                try (PreparedStatement ps = conn.prepareStatement("SELECT status FROM qol_ops WHERE op_id = ?")) {
                                    ps.setString(1, opId);
                                    try (ResultSet rs = ps.executeQuery()) {
                                        return rs.next() ? rs.getString(1) : null;
                                    }
                                }
                            })
                    .get(5, TimeUnit.SECONDS);
        }

        long countSql(String sql) throws Exception {
            return db.call(
                            conn -> {
                                try (Statement st = conn.createStatement();
                                        ResultSet rs = st.executeQuery(sql)) {
                                    return rs.next() ? rs.getLong(1) : -1L;
                                }
                            })
                    .get(5, TimeUnit.SECONDS);
        }
    }

    private static void createCoreSchema(Path coreFile) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + coreFile.toAbsolutePath());
                Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE control_contract(id INTEGER PRIMARY KEY, deployment_id TEXT NOT NULL,"
                    + " control_epoch INTEGER NOT NULL, core_local_state TEXT NOT NULL, updated_at_utc TEXT NOT NULL)");
            st.execute("CREATE TABLE operations(operation_id TEXT PRIMARY KEY, idempotency_key TEXT NOT NULL UNIQUE,"
                    + " payload_hash TEXT NOT NULL, status TEXT NOT NULL, deployment_id TEXT NOT NULL,"
                    + " control_epoch INTEGER NOT NULL, player_id TEXT, created_at_utc TEXT NOT NULL)");
            st.execute("CREATE TABLE postings(posting_id INTEGER PRIMARY KEY AUTOINCREMENT, operation_id TEXT NOT NULL,"
                    + " account_id TEXT NOT NULL, currency_id TEXT NOT NULL, amount_minor INTEGER NOT NULL, leg_kind TEXT NOT NULL)");
            st.execute("INSERT INTO control_contract VALUES (1, 'dep-1', 7, 'ACTIVE', '2026-01-01T00:00:00Z')");
        }
    }

    private static void insertCorePaidRows(Path coreFile, DragonCorePort.PostingRequest request, String operationId) throws Exception {
        String payloadHash = DragonPayoutPlanner.payloadHash(
                request.idempotencyKey(), request.playerUuid(), request.amountMinor(), request.reason());
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + coreFile.toAbsolutePath());
                PreparedStatement op = conn.prepareStatement(
                        "INSERT INTO operations(operation_id, idempotency_key, payload_hash, status, deployment_id,"
                                + " control_epoch, player_id, created_at_utc) VALUES (?, ?, ?, 'COMMITTED', ?, ?, ?, '2026-01-01T00:00:00Z')");
                PreparedStatement posting = conn.prepareStatement(
                        "INSERT INTO postings(operation_id, account_id, currency_id, amount_minor, leg_kind) VALUES (?, ?, 'fugu_coin', ?, ?)")) {
            op.setString(1, operationId);
            op.setString(2, request.idempotencyKey());
            op.setString(3, payloadHash);
            op.setString(4, request.context().deploymentId());
            op.setLong(5, request.context().controlEpoch());
            op.setString(6, request.playerUuid().toString());
            op.executeUpdate();
            posting.setString(1, operationId);
            posting.setString(2, "system:source");
            posting.setLong(3, -request.amountMinor());
            posting.setString(4, "SOURCE");
            posting.executeUpdate();
            posting.setString(2, "player:" + request.playerUuid() + ":fugu_coin");
            posting.setLong(3, request.amountMinor());
            posting.setString(4, "SINK");
            posting.executeUpdate();
        }
    }

    private static void updateCoreContract(Path coreFile, String deploymentId, long epoch) throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + coreFile.toAbsolutePath());
                PreparedStatement ps = conn.prepareStatement(
                        "UPDATE control_contract SET deployment_id = ?, control_epoch = ? WHERE id = 1")) {
            ps.setString(1, deploymentId);
            ps.setLong(2, epoch);
            ps.executeUpdate();
        }
    }

    @Test
    void frozenEncounterPaysAfterCoreReadOnlyVerification() throws Exception {
        try (Scenario scenario = new Scenario()) {
            scenario.fake.handler = request -> {
                try {
                    insertCorePaidRows(scenario.coreFile, request, "core-op-1");
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
                return CompletableFuture.completedFuture(DragonCorePort.PostingResponse.committed("core-op-1"));
            };
            DragonRewardsService.FinalizeResult finalized = scenario.finalize(scenario.settlementA190Unknown10());
            assertTrue(finalized.frozen(), finalized.reason());

            DragonRewardsService.DispatchSummary summary =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS);
            assertEquals(1, summary.payouts().size());
            DragonRewardsService.PayoutSnapshot payout = summary.payouts().get(0);
            assertEquals("PAID", payout.status());
            assertEquals(1, payout.rank());
            assertEquals(300_000L, payout.amountMinor());
            assertEquals("core-op-1", payout.coreOperationId());
            assertEquals(64, payout.verifiedEvidenceHash().length());
            assertEquals("dep-1", payout.coreDeploymentId());
            assertEquals(7L, payout.coreControlEpoch());
            assertEquals("COMMITTED", scenario.opStatus(payout.qolOpId()));

            DragonCorePort.PostingRequest sent = scenario.fake.lastRequest;
            assertEquals(CTX, sent.context(), "the exact status() context instance values must be bound");
            assertEquals(payout.dispatchAttemptId(), sent.dispatchAttemptId());
            assertEquals("fuguqol:dragon_payout:" + scenario.encounterId + ":rank1:" + PLAYER_A, sent.idempotencyKey());
            assertEquals("player:" + PLAYER_A + ":fugu_coin", sent.sinkAccountId());
            assertEquals("fuguqol.dragon_dmg.rank_1", sent.reason());

            DragonRewardsService.DispatchSummary again =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 4000L).get(10, TimeUnit.SECONDS);
            assertEquals(1, again.payouts().size());
            assertEquals(payout.payoutId(), again.payouts().get(0).payoutId());
            assertEquals(1, scenario.fake.postCalls, "second call must never re-send");
        }
    }

    @Test
    void coreInactiveCreatesUnpaidParentChildInOneTxWithoutSending() throws Exception {
        try (Scenario scenario = new Scenario()) {
            scenario.fake.status = DragonCorePort.ControlStatus.inactive("CORE_INACTIVE");
            DragonRewardsService.FinalizeResult finalized = scenario.finalize(scenario.settlementA190Unknown10());
            assertTrue(finalized.frozen(), finalized.reason());

            DragonRewardsService.DispatchSummary summary =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS);
            assertEquals(1, summary.payouts().size());
            DragonRewardsService.PayoutSnapshot payout = summary.payouts().get(0);
            assertEquals("UNPAID_CORE_INACTIVE", payout.status(), "FROZEN is an encounter-only state");
            assertEquals(null, payout.dispatchAttemptId());
            assertEquals(null, payout.coreDeploymentId());
            assertEquals("FAILED_ROLLED_BACK", scenario.opStatus(payout.qolOpId()));
            assertEquals(0, scenario.fake.postCalls, "non-ACTIVE core must never be dispatched to");
            DragonRewardsService.EncounterSnapshot encounter =
                    scenario.service.getEncounter(scenario.encounterId).get(5, TimeUnit.SECONDS);
            assertEquals("FROZEN", encounter.status());
        }
    }

    @Test
    void exceptionalCallbackQuarantinesToUnknownImmediately() throws Exception {
        try (Scenario scenario = new Scenario()) {
            scenario.fake.handler = request ->
                    CompletableFuture.failedFuture(new RuntimeException("core writer exploded"));
            scenario.finalize(scenario.settlementA190Unknown10());
            DragonRewardsService.DispatchSummary summary =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS);
            DragonRewardsService.PayoutSnapshot payout = summary.payouts().get(0);
            assertEquals("UNKNOWN_NEEDS_REVIEW", payout.status());
            assertEquals("REVIEW_REQUIRED", scenario.opStatus(payout.qolOpId()));
        }
    }

    @Test
    void preDispatchRejectionIsSeparatedFromUnknown() throws Exception {
        try (Scenario scenario = new Scenario()) {
            scenario.fake.handler = request ->
                    CompletableFuture.completedFuture(DragonCorePort.PostingResponse.error("QUEUE_FULL"));
            scenario.finalize(scenario.settlementA190Unknown10());
            DragonRewardsService.PayoutSnapshot payout =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS).payouts().get(0);
            assertEquals("PRE_DISPATCH_REJECTED", payout.status());
            assertEquals("QUEUE_FULL", payout.initialResponseCode());
            assertEquals("FAILED_ROLLED_BACK", scenario.opStatus(payout.qolOpId()));
        }
    }

    @Test
    void committedResponseWithoutCoreRowsAndReplayBothQuarantine() throws Exception {
        try (Scenario scenario = new Scenario()) {
            scenario.fake.handler = request ->
                    CompletableFuture.completedFuture(DragonCorePort.PostingResponse.committed("core-op-missing"));
            scenario.finalize(scenario.settlementA190Unknown10());
            DragonRewardsService.PayoutSnapshot payout =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS).payouts().get(0);
            assertEquals("UNKNOWN_NEEDS_REVIEW", payout.status(), "response alone never proves PAID");
        }

        try (Scenario replay = new Scenario()) {
            replay.fake.handler = request -> {
                try {
                    insertCorePaidRows(replay.coreFile, request, "core-op-replay");
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
                return CompletableFuture.completedFuture(new DragonCorePort.PostingResponse(
                        "OK", Optional.of("core-op-replay"), Optional.of("COMMITTED"), true));
            };
            replay.finalize(replay.settlementA190Unknown10());
            DragonRewardsService.PayoutSnapshot payout =
                    replay.service.createPayoutsAndDispatch(replay.encounterId, 3000L).get(10, TimeUnit.SECONDS).payouts().get(0);
            assertEquals("UNKNOWN_NEEDS_REVIEW", payout.status(), "replay=true is not an initial PAID");
        }
    }

    @Test
    void incompleteEncounterCreatesNoPayouts() throws Exception {
        try (Scenario scenario = new Scenario()) {
            DragonRewardsService.FinalizeResult finalized = scenario.finalize(scenario.settlementA90Unknown110());
            assertFalse(finalized.frozen(), finalized.reason());
            assertEquals("INCOMPLETE", finalized.status());
            DragonRewardsService.DispatchSummary summary =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS);
            assertTrue(summary.payouts().isEmpty());
            assertEquals(0L, scenario.countSql("SELECT COUNT(*) FROM dragon_payouts"));
            assertEquals(0L, scenario.countSql("SELECT COUNT(*) FROM qol_ops WHERE op_type = 'DRAGON_PAYOUT'"));
            assertEquals(0, scenario.fake.postCalls);
        }
    }

    /**
     * Builds a settlement whose second hit settles UNKNOWN first (as a same-tick regain flush
     * would persist it), then crystal-chain attribution rewrites it to PLAYER_A in memory.
     * Returns the pre-rewrite hit snapshot that was appended to the DB as UNKNOWN.
     */
    private DragonSettlement.HitRecord[] seedRetroactiveScenario(Scenario scenario, DragonSettlement settlement)
            throws Exception {
        settlement.bufferDamage(PLAYER_A, 180.0, 200.0, 20.0, 0.0, 1L, new Object(), "ENTITY_ATTACK");
        settlement.settleTickEnd(20.0, 0.0);
        settlement.bufferDamage(null, 10.0, 20.0, 10.0, 0.0, 5L, new Object(), "ENTITY_EXPLOSION");
        settlement.settleTickEnd(10.0, 0.0);
        DragonSettlement.HitRecord[] persistedUnknown = settlement.hits().toArray(new DragonSettlement.HitRecord[0]);
        scenario.service.createEncounter(scenario.encounterId, DRAGON, WORLD, 1L, true, false, 200.0, 1000L)
                .get(5, TimeUnit.SECONDS);
        for (DragonSettlement.HitRecord hit : persistedUnknown) {
            scenario.service.appendHit(hit).get(5, TimeUnit.SECONDS);
        }
        UUID crystal = UUID.randomUUID();
        assertTrue(settlement.recordCrystalBreak(crystal, PLAYER_A, 5L));
        assertTrue(settlement.retroactivelyAttributeCrystal(crystal, PLAYER_A, 5L));
        assertEquals(1, settlement.retroactivelyAttributedHits().size());
        assertEquals(2L, settlement.retroactivelyAttributedHits().get(0).hitSeq());
        for (DragonSettlement.CrystalRecord record : settlement.crystals()) {
            scenario.service.appendCrystal(scenario.encounterId, record).get(5, TimeUnit.SECONDS);
        }
        settlement.onDeath(5L, 0.0);
        return persistedUnknown;
    }

    @Test
    void retroactiveAttributionUpdateMakesFinalizeFreezeWithFullRowMatch() throws Exception {
        try (Scenario scenario = new Scenario()) {
            DragonSettlement settlement =
                    new DragonSettlement(scenario.encounterId, DRAGON, WORLD, 1L, 200.0, 200.0, 1000L);
            DragonSettlement.HitRecord[] persistedUnknown = seedRetroactiveScenario(scenario, settlement);
            assertEquals(DragonSettlement.AttributionKind.UNKNOWN_NON_PLAYER, persistedUnknown[1].kind(),
                    "the hit was durably appended as UNKNOWN before the crystal break");
            assertEquals(null, persistedUnknown[1].actorUuid());

            // Listener flush equivalent: UPDATE the rewritten durable row before finalize.
            scenario.service
                    .updateHitAttribution(settlement.retroactivelyAttributedHits().get(0))
                    .get(5, TimeUnit.SECONDS);

            DragonRewardsService.FinalizeResult finalized = scenario.service
                    .finalizeEncounter(scenario.encounterId, settlement, WORLD, 1L, 2000L)
                    .get(5, TimeUnit.SECONDS);
            assertTrue(finalized.frozen(), finalized.reason());
            assertEquals("FROZEN", finalized.status());

            scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS);
            assertNotNull(scenario.fake.statusThreadName);
            assertFalse("fugu-qol-sqlite-writer".equals(scenario.fake.statusThreadName),
                    "safeStatus() must run on the verifier executor, never the SQL writer thread: "
                            + scenario.fake.statusThreadName);
        }
    }

    @Test
    void finalizeRejectsFreezeWhenDurableHitAttributionWasNotUpdated() throws Exception {
        try (Scenario scenario = new Scenario()) {
            DragonSettlement settlement =
                    new DragonSettlement(scenario.encounterId, DRAGON, WORLD, 1L, 200.0, 200.0, 1000L);
            seedRetroactiveScenario(scenario, settlement);

            // No updateHitAttribution: DB row still says UNKNOWN while settlement says PLAYER.
            DragonRewardsService.FinalizeResult finalized = scenario.service
                    .finalizeEncounter(scenario.encounterId, settlement, WORLD, 1L, 2000L)
                    .get(5, TimeUnit.SECONDS);
            assertFalse(finalized.frozen(), "full-row mismatch must never FROZEN: " + finalized.reason());
            assertEquals("INCOMPLETE", finalized.status());
            assertTrue(finalized.reason().contains("durable hit mismatch"), finalized.reason());
            DragonRewardsService.EncounterSnapshot encounter =
                    scenario.service.getEncounter(scenario.encounterId).get(5, TimeUnit.SECONDS);
            assertEquals("INCOMPLETE", encounter.status());
            DragonRewardsService.DispatchSummary summary =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS);
            assertTrue(summary.payouts().isEmpty(), "INCOMPLETE encounters create no payouts");
            assertEquals(0, scenario.fake.postCalls);
        }
    }

    @Test
    void resolveUnpaidVoidRequiresJvmChangeOrEpochAdvance() throws Exception {
        try (Scenario scenario = new Scenario()) {
            scenario.fake.handler = request ->
                    CompletableFuture.failedFuture(new RuntimeException("lost before response"));
            scenario.finalize(scenario.settlementA190Unknown10());
            DragonRewardsService.PayoutSnapshot payout =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS).payouts().get(0);
            assertEquals("UNKNOWN_NEEDS_REVIEW", payout.status());

            DragonRewardsService.ResolveResult rejected = scenario.service.resolvePayout(
                            payout.qolOpId(), payout.payoutId(), payout.dispatchAttemptId(),
                            DragonRewardsService.ResolveDecision.CONFIRMED_UNPAID_VOID, "CONSOLE", "zero rows seen", 6000L)
                    .get(10, TimeUnit.SECONDS);
            assertFalse(rejected.resolved(), "zero rows alone (same JVM, same epoch) must be rejected");
            assertEquals("UNKNOWN_NEEDS_REVIEW",
                    scenario.service.getPayout(payout.payoutId()).get(5, TimeUnit.SECONDS).status());
            assertEquals(0L, scenario.countSql("SELECT COUNT(*) FROM qol_ops_audit"));

            updateCoreContract(scenario.coreFile, "dep-1", 8L);
            DragonRewardsService.ResolveResult resolved = scenario.service.resolvePayout(
                            payout.qolOpId(), payout.payoutId(), payout.dispatchAttemptId(),
                            DragonRewardsService.ResolveDecision.CONFIRMED_UNPAID_VOID, "CONSOLE", "epoch advanced", 7000L)
                    .get(10, TimeUnit.SECONDS);
            assertTrue(resolved.resolved(), resolved.reason());
            assertEquals(64, resolved.evidenceHash().length());
            DragonRewardsService.PayoutSnapshot after =
                    scenario.service.getPayout(payout.payoutId()).get(5, TimeUnit.SECONDS);
            assertEquals("RESOLVED_MANUAL", after.status());
            assertEquals("RESOLVED_MANUAL", scenario.opStatus(payout.qolOpId()));
            assertEquals(1L, scenario.countSql("SELECT COUNT(*) FROM qol_ops_audit WHERE decision = 'CONFIRMED_UNPAID_VOID'"));

            DragonRewardsService.ResolveResult second = scenario.service.resolvePayout(
                            payout.qolOpId(), payout.payoutId(), payout.dispatchAttemptId(),
                            DragonRewardsService.ResolveDecision.CONFIRMED_UNPAID_VOID, "CONSOLE", "again", 8000L)
                    .get(10, TimeUnit.SECONDS);
            assertFalse(second.resolved(), "resolution is exactly once (CAS)");
            assertEquals(1L, scenario.countSql("SELECT COUNT(*) FROM qol_ops_audit"));
        }
    }

    @Test
    void resolveConfirmedPaidUsesCoreRowsEvenAfterDeploymentSwitch() throws Exception {
        try (Scenario scenario = new Scenario()) {
            scenario.fake.handler = request -> {
                try {
                    insertCorePaidRows(scenario.coreFile, request, "core-op-late");
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
                return CompletableFuture.failedFuture(new RuntimeException("response lost after commit"));
            };
            scenario.finalize(scenario.settlementA190Unknown10());
            DragonRewardsService.PayoutSnapshot payout =
                    scenario.service.createPayoutsAndDispatch(scenario.encounterId, 3000L).get(10, TimeUnit.SECONDS).payouts().get(0);
            assertEquals("UNKNOWN_NEEDS_REVIEW", payout.status());

            updateCoreContract(scenario.coreFile, "dep-2", 9L);
            DragonRewardsService.ResolveResult resolved = scenario.service.resolvePayout(
                            payout.qolOpId(), payout.payoutId(), payout.dispatchAttemptId(),
                            DragonRewardsService.ResolveDecision.CONFIRMED_PAID, "CONSOLE", "paid in core", 6000L)
                    .get(10, TimeUnit.SECONDS);
            assertTrue(resolved.resolved(), resolved.reason());
            assertEquals("RESOLVED_MANUAL",
                    scenario.service.getPayout(payout.payoutId()).get(5, TimeUnit.SECONDS).status());
        }
    }

    @Test
    void coreVerifierUsesReadOnlyUrlAndRejectsTamperedPostings() throws Exception {
        Path spacedDir = Files.createDirectories(tempDir.resolve("core dir"));
        Path coreFile = spacedDir.resolve("fugu-core.db");
        createCoreSchema(coreFile);
        UUID player = PLAYER_A;
        String key = DragonPayoutPlanner.idempotencyKey("enc-spaced", 2, player);
        String reason = DragonPayoutPlanner.reasonForRank(2);
        String hash = DragonPayoutPlanner.payloadHash(key, player, 150_000L, reason);
        DragonCorePort.PostingRequest request = new DragonCorePort.PostingRequest(
                key, player, DragonPayoutPlanner.sinkAccountId(player), 150_000L, CTX, reason, "attempt-1");
        insertCorePaidRows(coreFile, request, "core-op-spaced");

        String url = CoreSqliteVerifier.readOnlyJdbcUrl(coreFile);
        assertTrue(url.contains("?mode=ro"), url);
        assertFalse(url.contains("immutable"), url);

        CoreSqliteVerifier verifier = new CoreSqliteVerifier(coreFile);
        CoreSqliteVerifier.Basis basis = new CoreSqliteVerifier.Basis(key, hash, "dep-1", 7L, player, 150_000L, "core-op-spaced");
        assertTrue(verifier.verifyPaid(basis, true).confirmed());

        // Tamper one leg: the exact two-leg set must no longer match.
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + coreFile.toAbsolutePath());
                Statement st = conn.createStatement()) {
            st.execute("UPDATE postings SET amount_minor = amount_minor + 1 WHERE leg_kind = 'SINK'");
        }
        assertFalse(verifier.verifyPaid(basis, true).confirmed());
        CoreSqliteVerifier.UnpaidVoidResult voidResult = verifier.verifyUnpaidVoid(
                basis, "op-1", JVM, new DragonCorePort.JvmIdentity(9999L, 2000L));
        assertFalse(voidResult.confirmed(), "an existing operations row can never be unpaid-void");
        assertNotNull(voidResult.detail());
    }
}
