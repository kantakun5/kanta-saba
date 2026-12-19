package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.state.OperationStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpgradeServiceTest {

    @TempDir Path tempDir;

    private static final UUID PLAYER = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final long INDIVIDUAL = 42L;
    private static final int LOCATION_ID = 7;
    private static final String LOC_KEY = "world,10,64,10";

    /** Fake ports with recording; apply tasks can be deferred to simulate crash windows. */
    static final class FakePorts implements UpgradeService.Ports {
        boolean enabled = true;
        boolean jarOk = true;
        boolean moneyOk = true;
        boolean economyOk = true;
        boolean online = true;
        boolean permission = true;
        boolean sessionOk = true;
        long sessionGenerationValue = 5L;
        long generation = 3L;
        boolean deferApply;
        final ArrayList<Runnable> pendingApply = new ArrayList<>();
        final ArrayList<CurrencyService.PostingRequest> chargeRequests = new ArrayList<>();
        final ArrayList<String> events = new ArrayList<>();
        AxMinionPlatform.DbRow row =
                new AxMinionPlatform.DbRow(
                        (int) INDIVIDUAL, 1, 10_000L, PLAYER.toString(), "miner", LOCATION_ID);
        int casResult = 1;
        boolean readbackMismatch;
        boolean reflectOk = true;
        CurrencyService.PostingResult chargeResult =
                CurrencyService.PostingResult.committed(new OperationId("op-1"), false);
        RuntimeException chargeError;
        CurrencyService.ChargeLookupResult lookupResult =
                CurrencyService.ChargeLookupResult.found(
                        new OperationId("op-1"), OperationStatus.COMMITTED);
        ChainedLedger evidence;
        RestoreCoordinator.Gate gate;

        @Override
        public boolean featureEnabled() {
            return enabled;
        }

        @Override
        public boolean jarOk() {
            return jarOk;
        }

        @Override
        public boolean moneyScheduleOk() {
            return moneyOk;
        }

        @Override
        public boolean economyOk() {
            return economyOk;
        }

        @Override
        public boolean pluginEnabled() {
            return true;
        }

        @Override
        public boolean axEnabled() {
            return true;
        }

        @Override
        public ControlContext controlContext() {
            return new ControlContext(new DeploymentId("dep-test"), 1L);
        }

        @Override
        public boolean playerOnline(UUID playerId) {
            return online;
        }

        @Override
        public boolean hasSellPermission(UUID playerId) {
            return permission;
        }

        @Override
        public boolean verifySession(UUID playerId, long generation) {
            return sessionOk && generation == sessionGenerationValue;
        }

        @Override
        public long currentSessionGeneration(UUID playerId) {
            return sessionOk ? sessionGenerationValue : -1L;
        }

        @Override
        public java.util.concurrent.Executor executor() {
            return Runnable::run;
        }

        @Override
        public long currentGeneration(String locKey) {
            return generation;
        }

        @Override
        public boolean submitApply(Runnable body) {
            return submitApply(body, null);
        }

        @Override
        public boolean submitApply(Runnable body, Runnable onDropped) {
            if (deferApply) {
                pendingApply.add(body);
                return true;
            }
            body.run();
            return true;
        }

        void drainApply() {
            ArrayList<Runnable> copy = new ArrayList<>(pendingApply);
            pendingApply.clear();
            copy.forEach(Runnable::run);
        }

        @Override
        public boolean gateOpen() {
            return true;
        }

        @Override
        public long nextApplyTaskSeq() {
            return 1L;
        }

        @Override
        public CompletableFuture<CurrencyService.PostingResult> postSinkCharge(
                CurrencyService.PostingRequest request) {
            chargeRequests.add(request);
            events.add("charge");
            if (chargeError != null) {
                return CompletableFuture.failedFuture(chargeError);
            }
            return CompletableFuture.completedFuture(chargeResult);
        }

        @Override
        public CompletableFuture<CurrencyService.ChargeLookupResult> lookupSinkCharge(
                CurrencyService.ChargeLookupRequest request) {
            events.add("lookup");
            return CompletableFuture.completedFuture(lookupResult);
        }

        @Override
        public Optional<AxMinionPlatform.DbRow> selectByLocationId(int locationId) {
            events.add("select");
            return Optional.ofNullable(row);
        }

        @Override
        public int casLevel(int id, int locationId, int fromLevel, int toLevel) {
            events.add("cas");
            if (casResult == 1) {
                row =
                        new AxMinionPlatform.DbRow(
                                row.id(),
                                readbackMismatch ? fromLevel : toLevel,
                                row.actions(),
                                row.ownerId(),
                                row.typeId(),
                                row.locationId());
            }
            return casResult;
        }

        @Override
        public boolean reflectLiveLevel(int locationId, int level) {
            events.add("reflect");
            return reflectOk;
        }

        @Override
        public void touchLiveMinion(int locationId) {
            events.add("touch");
        }

        @Override
        public void runOnMain(Runnable task) {
            task.run();
        }

        @Override
        public void notifyPlayer(UUID playerId, String message) {
            events.add("notify");
        }

        @Override
        public ChainedLedger evidenceLedger() {
            return evidence;
        }

        @Override
        public RestoreCoordinator.Gate restoreGate() {
            return gate;
        }

        @Override
        public Logger logger() {
            return Logger.getLogger("test-upgrade");
        }
    }

    private record Fixture(UpgradeService service, FakePorts ports, UpgradeIntentStore store, String genId) {}

    private Fixture newFixture(String name) throws Exception {
        Path dir = tempDir.resolve(name);
        RestoreCoordinator coordinator =
                new RestoreCoordinator(dir, dir.resolve("anchor/restore-anchor.jsonl"), new FakeExternalProbes());
        coordinator.init();
        coordinator.refreshExternalGenerations();
        String genId = coordinator.generationId();
        ChainedLedger evidence = new ChainedLedger(dir.resolve("upgrades/apply-evidence.jsonl"), genId);
        evidence.reload();
        coordinator.registerStore("upgrade-evidence", evidence);
        FakePorts ports = new FakePorts();
        ports.evidence = evidence;
        ports.gate = coordinator.gate();
        UpgradeIntentStore store = new UpgradeIntentStore(dir.resolve("upgrades"), genId);
        UpgradeService service = new UpgradeService(ports, store, genId, 2);
        service.recoverAll();
        return new Fixture(service, ports, store, genId);
    }

    private UpgradeService.StartRequest request() {
        return new UpgradeService.StartRequest(
                PLAYER, 5L, INDIVIDUAL, 3L, LOC_KEY, LOCATION_ID, "miner", 1, 2, 100_000L, "fugu_coin", 2, 500L, 10_000L);
    }

    private UpgradeIntent onlyIntent(Fixture fixture) {
        var loaded = fixture.store().loadAll();
        assertEquals(1, loaded.intents().size(), "expected exactly one intent");
        assertTrue(loaded.corruptFiles().isEmpty());
        return loaded.intents().get(0);
    }

    @Test
    void happyPathChargeThenApplyVerified() throws Exception {
        Fixture f = newFixture("happy");
        assertEquals(UpgradeService.StartOutcome.STARTED, f.service().start(request()));
        UpgradeIntent intent = onlyIntent(f);
        assertEquals(UpgradeIntent.State.APPLIED_VERIFIED, intent.state);
        assertEquals(2, f.ports().row.level());
        assertEquals(
                List.of("select", "charge", "select", "cas", "select", "reflect", "touch", "notify"),
                f.ports().events);
        assertEquals(1, f.ports().chargeRequests.size());
        var charge = f.ports().chargeRequests.get(0);
        assertEquals("minion_upgrade", charge.reason());
        assertEquals(intent.idempotencyKey(), charge.idempotencyKey().value());
        assertEquals(100_000L, charge.amount().amountMinor());
        // Evidence ledger holds the apply receipt.
        var evidence = f.ports().evidence.verify();
        assertTrue(evidence.ok());
        assertEquals(1, evidence.entries().size());
        assertTrue(evidence.entries().get(0).payloadJson().contains(intent.intentId));
    }

    @Test
    void definiteChargeFailureNeverApplies() throws Exception {
        Fixture f = newFixture("nsf");
        f.ports().chargeResult = CurrencyService.PostingResult.error(FuguErrorCode.VALIDATION_FAILED);
        assertEquals(UpgradeService.StartOutcome.STARTED, f.service().start(request()));
        UpgradeIntent intent = onlyIntent(f);
        assertEquals(UpgradeIntent.State.FAILED_DEFINITE, intent.state);
        assertEquals(1, f.ports().row.level());
        assertTrue(f.ports().events.stream().noneMatch(e -> e.equals("cas")));
    }

    @Test
    void precheckSessionFailureNeverCharges() throws Exception {
        Fixture f = newFixture("precheck");
        f.ports().sessionOk = false;
        assertEquals(UpgradeService.StartOutcome.REJECTED_PRECHECK, f.service().start(request()));
        assertTrue(f.ports().chargeRequests.isEmpty());
        assertTrue(f.store().loadAll().intents().isEmpty());
    }

    @Test
    void applyTimeReauthFailureHoldsChargedIntent() throws Exception {
        Fixture f = newFixture("heldauth");
        f.ports().deferApply = true;
        assertEquals(UpgradeService.StartOutcome.STARTED, f.service().start(request()));
        assertEquals(UpgradeIntent.State.COMMITTED, onlyIntent(f).state);
        f.ports().sessionOk = false;
        f.ports().drainApply();
        assertEquals(UpgradeIntent.State.CHARGED_HELD_AUTH, onlyIntent(f).state);
        assertEquals(1, f.ports().row.level());
    }

    @Test
    void dbMismatchAtPreChargeProbeFailsPrecheckWithoutCharge() throws Exception {
        Fixture f = newFixture("mismatch");
        f.ports().row =
                new AxMinionPlatform.DbRow((int) INDIVIDUAL, 2, 10_000L, PLAYER.toString(), "miner", LOCATION_ID);
        f.service().start(request());
        assertEquals(UpgradeIntent.State.FAILED_PRECHECK, onlyIntent(f).state);
        assertTrue(f.ports().chargeRequests.isEmpty(), "panel snapshot alone must never start a charge");
        assertTrue(f.ports().events.stream().noneMatch(e -> e.equals("cas")));
    }

    @Test
    void generationMismatchQuarantines() throws Exception {
        Fixture f = newFixture("gen");
        f.ports().generation = 99L;
        // Precheck compares request.generation (3) with current (99): rejected before charge.
        assertEquals(UpgradeService.StartOutcome.REJECTED_PRECHECK, f.service().start(request()));
        assertTrue(f.ports().chargeRequests.isEmpty());
    }

    @Test
    void casZeroRowsQuarantines() throws Exception {
        Fixture f = newFixture("cas0");
        f.ports().casResult = 0;
        f.service().start(request());
        assertEquals(UpgradeIntent.State.QUARANTINED_MISMATCH, onlyIntent(f).state);
    }

    @Test
    void readbackMismatchQuarantines() throws Exception {
        Fixture f = newFixture("readback");
        f.ports().readbackMismatch = true;
        f.service().start(request());
        assertEquals(UpgradeIntent.State.QUARANTINED_MISMATCH, onlyIntent(f).state);
        assertTrue(f.ports().events.stream().noneMatch(e -> e.equals("reflect")));
    }

    @Test
    void evidenceFailureHoldsUnverifiedReceipt() throws Exception {
        Fixture f = newFixture("evidence");
        Path blocker = tempDir.resolve("evidence/blocker");
        Files.createDirectories(blocker.getParent());
        Files.writeString(blocker, "not a dir");
        f.ports().evidence = new ChainedLedger(blocker.resolve("apply-evidence.jsonl"), f.genId());
        f.service().start(request());
        assertEquals(UpgradeIntent.State.APPLIED_UNVERIFIED_RECEIPT, onlyIntent(f).state);
        // DB was updated by CAS, but no success is claimed.
        assertEquals(2, f.ports().row.level());
    }

    @Test
    void duplicateActiveIntentRejected() throws Exception {
        Fixture f = newFixture("dup");
        f.ports().deferApply = true;
        assertEquals(UpgradeService.StartOutcome.STARTED, f.service().start(request()));
        assertEquals(UpgradeService.StartOutcome.REJECTED_DUPLICATE_ACTIVE, f.service().start(request()));
        assertEquals(1, f.ports().chargeRequests.size());
    }

    @Test
    void recoveryResumesCommittedWithoutRecharge() throws Exception {
        Fixture f = newFixture("recover");
        f.ports().deferApply = true;
        f.service().start(request());
        assertEquals(1, f.ports().chargeRequests.size());
        String intentId = onlyIntent(f).intentId;
        // Crash: new service over the same store/evidence; apply now runs inline.
        f.ports().deferApply = false;
        UpgradeService restarted = new UpgradeService(f.ports(), f.store(), f.genId(), 2);
        restarted.recoverAll();
        assertEquals(1, f.ports().chargeRequests.size(), "recovery must not re-charge");
        var loaded = f.store().load(intentId);
        assertEquals(UpgradeIntent.State.APPLIED_VERIFIED, loaded.state);
        assertEquals(2, f.ports().row.level());
    }

    @Test
    void unknownChargeOutcomeReconcilesByLookup() throws Exception {
        Fixture f = newFixture("lookup");
        f.ports().chargeError = new RuntimeException("timeout");
        assertEquals(UpgradeService.StartOutcome.STARTED, f.service().start(request()));
        UpgradeIntent intent = onlyIntent(f);
        assertEquals(UpgradeIntent.State.APPLIED_VERIFIED, intent.state);
        assertTrue(f.ports().events.contains("lookup"));
        assertNotEquals(0, f.ports().chargeRequests.size());
        assertEquals(2, f.ports().row.level());
    }

    @Test
    void featureOffRejectsEverything() throws Exception {
        Fixture f = newFixture("off");
        f.ports().enabled = false;
        assertEquals(UpgradeService.StartOutcome.REJECTED_FEATURE_OFF, f.service().start(request()));
        assertTrue(f.ports().chargeRequests.isEmpty());
    }

    @Test
    void chargedHeldAuthResumesAfterSessionRebindWithoutRecharge() throws Exception {
        Fixture f = newFixture("heldresume");
        f.ports().deferApply = true;
        assertEquals(UpgradeService.StartOutcome.STARTED, f.service().start(request()));
        f.ports().sessionOk = false;
        f.ports().drainApply();
        assertEquals(UpgradeIntent.State.CHARGED_HELD_AUTH, onlyIntent(f).state);
        // Player reconnects with a NEW session generation; resume must rebind and apply, never re-charge.
        f.ports().sessionOk = true;
        f.ports().sessionGenerationValue = 9L;
        f.ports().deferApply = false;
        f.service().recoverActive();
        assertEquals(UpgradeIntent.State.APPLIED_VERIFIED, onlyIntent(f).state);
        assertEquals(1, f.ports().chargeRequests.size());
        assertEquals(2, f.ports().row.level());
    }

    @Test
    void corruptIntentFileBlocksAllStarts() throws Exception {
        Fixture f = newFixture("corrupt");
        Path upgradesDir = tempDir.resolve("corrupt/upgrades");
        Files.createDirectories(upgradesDir);
        Files.writeString(upgradesDir.resolve("broken.json"), "not json");
        f.service().recoverAll();
        assertEquals(UpgradeService.StartOutcome.REJECTED_PRECHECK, f.service().start(request()));
        assertTrue(f.ports().chargeRequests.isEmpty());
    }

    private UpgradeIntent manualIntent(Fixture f, UpgradeIntent.State state) throws Exception {
        UpgradeIntent intent =
                new UpgradeIntent(
                        UUID.randomUUID().toString(),
                        PLAYER,
                        5L,
                        INDIVIDUAL,
                        3L,
                        LOC_KEY,
                        LOCATION_ID,
                        "miner",
                        1,
                        2,
                        100_000L,
                        "fugu_coin",
                        2,
                        500L,
                        10_000L,
                        System.currentTimeMillis());
        intent.header = ChainedRecordFile.genesis(f.genId());
        intent.state = state;
        f.store().save(intent);
        return intent;
    }

    @Test
    void stopUnresolvedNeverChargedReturnsToPreparedAndChargesFirst() throws Exception {
        Fixture f = newFixture("stopuncharged");
        UpgradeIntent intent = manualIntent(f, UpgradeIntent.State.STOP_UNRESOLVED);
        f.ports().lookupResult = CurrencyService.ChargeLookupResult.notFound();
        f.service().recoverAll();
        var loaded = f.store().load(intent.intentId);
        assertEquals(UpgradeIntent.State.APPLIED_VERIFIED, loaded.state);
        assertEquals(1, f.ports().chargeRequests.size(), "first (and only) charge happens after precheck");
        int chargeIdx = f.ports().events.indexOf("charge");
        int casIdx = f.ports().events.indexOf("cas");
        assertTrue(chargeIdx >= 0 && casIdx > chargeIdx, "apply must never precede the charge: " + f.ports().events);
    }

    @Test
    void stopUnresolvedLookupUnavailableHoldsWithoutApply() throws Exception {
        Fixture f = newFixture("stophold");
        UpgradeIntent intent = manualIntent(f, UpgradeIntent.State.STOP_UNRESOLVED);
        f.ports().lookupResult = CurrencyService.ChargeLookupResult.error();
        f.service().recoverAll();
        assertEquals(UpgradeIntent.State.STOP_UNRESOLVED, f.store().load(intent.intentId).state);
        assertTrue(f.ports().events.stream().noneMatch(e -> e.equals("cas")));
        assertTrue(f.ports().chargeRequests.isEmpty());
    }

    @Test
    void committedCrashAfterEvidenceRecoversVerifiedWithoutReapply() throws Exception {
        Fixture f = newFixture("crashevidence");
        UpgradeIntent intent = manualIntent(f, UpgradeIntent.State.COMMITTED);
        // DB already at toLevel; actions grew since the crash (immutable evidence digest must still match).
        AxMinionPlatform.DbRow row =
                new AxMinionPlatform.DbRow((int) INDIVIDUAL, 2, 999_999L, PLAYER.toString(), "miner", LOCATION_ID);
        f.ports().row = row;
        String evidencePayload =
                new JsonMini.Obj()
                        .put("type", "APPLY_EVIDENCE")
                        .put("intentId", intent.intentId)
                        .putLong("individualId", INDIVIDUAL)
                        .putLong("taskSeq", 1L)
                        .put("dbSha", row.snapshotSha())
                        .putLong("levelFrom", 1L)
                        .putLong("levelTo", 2L)
                        .putBool("reflected", true)
                        .build();
        f.ports().evidence.append(evidencePayload);
        f.service().recoverAll();
        assertEquals(UpgradeIntent.State.APPLIED_VERIFIED, f.store().load(intent.intentId).state);
        assertTrue(f.ports().events.stream().noneMatch(e -> e.equals("cas")), "no re-apply after evidence proof");
        assertTrue(f.ports().chargeRequests.isEmpty());
    }

    @Test
    void doubleApplySubmitIsSuppressedWhileInFlight() throws Exception {
        Fixture f = newFixture("doubleapply");
        f.ports().deferApply = true;
        f.service().start(request());
        // Recovery cycles must not queue a second apply task for the same intent.
        f.service().recoverActive();
        f.service().recoverActive();
        assertEquals(1, f.ports().pendingApply.size());
        f.ports().drainApply();
        assertEquals(UpgradeIntent.State.APPLIED_VERIFIED, onlyIntent(f).state);
    }
}
