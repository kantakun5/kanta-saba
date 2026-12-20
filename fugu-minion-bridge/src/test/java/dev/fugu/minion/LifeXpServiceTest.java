package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.life.AttributedActivityRequest;
import dev.fugu.api.life.AttributedActivityResult;
import dev.fugu.api.life.LifeActivityAcceptanceQuery;
import dev.fugu.api.skill.LifeSkillService;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LifeXpServiceTest {

    @TempDir Path tempDir;

    private static final UUID OWNER = UUID.fromString("55555555-5555-5555-5555-555555555555");
    private static final String IND = "42";
    private static final String DAY1 = "2026-12-20";
    private static final String DAY2 = "2026-12-21";

    static final class FakeLife implements LifeSkillService {
        final Map<String, LifeActivityAcceptanceQuery.AcceptanceReceipt> accepted = new HashMap<>();
        AttributedActivityResult.Status nextStatus = AttributedActivityResult.Status.CONFIRMED;
        int calls;
        AttributedActivityRequest lastRequest;

        @Override
        public AttributedActivityResult recordAttributedActivity(AttributedActivityRequest request) {
            calls++;
            lastRequest = request;
            if (nextStatus == AttributedActivityResult.Status.CONFIRMED
                    || nextStatus == AttributedActivityResult.Status.DUPLICATE
                    || nextStatus == AttributedActivityResult.Status.DUPLICATE_CROSS_SOURCE) {
                accepted.put(
                        request.operationId(),
                        new LifeActivityAcceptanceQuery.AcceptanceReceipt(
                                request.parentId().canonicalString(),
                                request.sourceId(),
                                request.operationId(),
                                request.playerId(),
                                request.job(),
                                request.actionKey(),
                                request.count(),
                                request.evidenceDigest(),
                                request.attributionDayKey(),
                                "ACTIVE",
                                Map.of(
                                        LifeSkillService.RewardBranch.JOB_XP,
                                        new LifeSkillService.BranchOutcome(
                                                LifeSkillService.RewardBranch.JOB_XP,
                                                LifeSkillService.BranchState.COMPLETED,
                                                "r1"))));
            }
            return new AttributedActivityResult(
                    nextStatus,
                    switch (nextStatus) {
                        case CONFIRMED -> "OK";
                        case DAY_MISMATCH -> "DAY_MISMATCH";
                        case REJECTED -> "INVALID";
                        default -> nextStatus.name();
                    },
                    request.parentId().canonicalString(),
                    nextStatus == AttributedActivityResult.Status.CONFIRMED
                            ? request.attributionDayKey()
                            : null,
                    Map.of());
        }
    }

    static final class FakeQuery implements LifeActivityAcceptanceQuery {
        final FakeLife life;
        boolean unavailable;

        FakeQuery(FakeLife life) {
            this.life = life;
        }

        @Override
        public LookupResult find(String sourceId, String operationId) {
            if (unavailable) {
                return LookupResult.unavailable();
            }
            var receipt = life.accepted.get(operationId);
            return receipt == null ? LookupResult.notFound() : LookupResult.found(receipt);
        }
    }

    private record Fixture(
            LifeXpService service,
            FakeLife life,
            FakeQuery query,
            LifeXpJournal journal,
            String genId,
            RestoreCoordinator coordinator,
            LifeXpService.Ports ports) {}

    private Fixture newFixture(String name) throws Exception {
        Path dir = tempDir.resolve(name);
        RestoreCoordinator coordinator =
                new RestoreCoordinator(dir, dir.resolve("anchor/restore-anchor.jsonl"), new FakeExternalProbes());
        coordinator.init();
        coordinator.refreshExternalGenerations();
        String genId = coordinator.generationId();
        ChainedLedger ledger = new ChainedLedger(dir.resolve("life-xp-journal.jsonl"), genId);
        ledger.reload();
        coordinator.registerStore("life-xp-journal", ledger);
        LifeXpJournal journal = new LifeXpJournal(ledger);
        FakeLife life = new FakeLife();
        FakeQuery query = new FakeQuery(life);
        LifeXpService.Ports ports =
                new LifeXpService.Ports() {
                    @Override
                    public Logger logger() {
                        return Logger.getLogger("test-xp");
                    }

                    @Override
                    public boolean featureEnabled() {
                        return true;
                    }

                    @Override
                    public LifeSkillService lifeService() {
                        return life;
                    }

                    @Override
                    public LifeActivityAcceptanceQuery acceptanceQuery() {
                        return query;
                    }

                    @Override
                    public RestoreCoordinator.Gate restoreGate() {
                        return coordinator.gate();
                    }

                    @Override
                    public long callTimeoutMillis() {
                        return 5_000L;
                    }
                };
        LifeXpService service = new LifeXpService(ports, journal);
        service.recover();
        return new Fixture(service, life, query, journal, genId, coordinator, ports);
    }

    private static LifeXpService.Observation obsFor(
            String individual, long generation, UUID owner, long action, String dayKey) {
        return new LifeXpService.Observation(
                individual, generation, owner, "miner", "minion_action_miner",
                LifeSkillService.LifeJobKey.MINER, action, dayKey, Instant.now());
    }

    private static LifeXpService.Observation obs(long action, String dayKey) {
        return new LifeXpService.Observation(
                IND, 3L, OWNER, "miner", "minion_action_miner", LifeSkillService.LifeJobKey.MINER, action, dayKey, Instant.now());
    }

    @Test
    void firstObservationIsBaselineNoGrant() throws Exception {
        Fixture f = newFixture("baseline");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        assertEquals(0, f.life().calls);
        var replay = f.journal().replay();
        assertTrue(replay.ok());
        assertEquals(100L, replay.cursorsByIndividual().get(IND).lastAction());
        assertEquals(0, f.service().usedBaseXp(OWNER, DAY1));
    }

    @Test
    void normalWindowGrantsDeltaWithFixedIdentity() throws Exception {
        Fixture f = newFixture("grant");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(107, DAY1)), "run-1");
        assertEquals(1, f.life().calls);
        var req = f.life().lastRequest;
        assertEquals(7, req.count());
        assertTrue(req.operationId().startsWith("minion-xp-"));
        assertEquals("fugu_minions", req.sourceId());
        assertEquals(DAY1, req.attributionDayKey());
        assertEquals(64, req.evidenceDigest().length());
        assertEquals("minion", req.parentId().domain());
        assertEquals("xp", req.parentId().entityKind());
        assertEquals(List.of(OWNER.toString(), IND + "_3", req.operationId().substring("minion-xp-".length(), "minion-xp-".length() + 32)), req.parentId().components());
        assertEquals(7, f.service().usedBaseXp(OWNER, DAY1));
        assertEquals(107L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
    }

    @Test
    void capPartialGrantDiscardsExcess() throws Exception {
        Fixture f = newFixture("cap");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(590, DAY1)), "run-1"); // delta 490
        assertEquals(490, f.life().lastRequest.count());
        f.service().processBatch(List.of(obs(605, DAY1)), "run-1"); // delta 15, remaining 10
        assertEquals(2, f.life().calls);
        assertEquals(10, f.life().lastRequest.count(), "only the remaining frame may be granted");
        assertEquals(500, f.service().usedBaseXp(OWNER, DAY1));
        assertEquals(605L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
        // Frame exhausted: further delta is NO_GRANT without a Life call.
        f.service().processBatch(List.of(obs(700, DAY1)), "run-1");
        assertEquals(2, f.life().calls);
        assertEquals(700L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
    }

    @Test
    void dayChangeAndRunEpochChangeAreBaseline() throws Exception {
        Fixture f = newFixture("daychange");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(150, DAY2)), "run-1");
        assertEquals(0, f.life().calls, "new-day first observation must not grant");
        f.service().processBatch(List.of(obs(160, DAY2)), "run-1");
        assertEquals(1, f.life().calls);
        assertEquals(DAY2, f.life().lastRequest.attributionDayKey());
        f.service().processBatch(List.of(obs(200, DAY2)), "run-2");
        assertEquals(1, f.life().calls, "restart first observation must not grant");
    }

    @Test
    void dayMismatchHoldsReservationAndStopsPlayer() throws Exception {
        Fixture f = newFixture("mismatch");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.life().nextStatus = AttributedActivityResult.Status.DAY_MISMATCH;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertEquals(1, f.life().calls);
        assertTrue(f.service().playerStopped(OWNER));
        assertEquals(10, f.service().usedBaseXp(OWNER, DAY1), "held reservation keeps consuming the frame");
        assertEquals(100L, f.journal().replay().cursorsByIndividual().get(IND).lastAction(), "cursor frozen");
        f.service().processBatch(List.of(obs(120, DAY1)), "run-1");
        assertEquals(1, f.life().calls, "stopped player observations stay frozen");
    }

    @Test
    void confirmedWithoutAcceptanceProofIsNotConfirmed() throws Exception {
        Fixture f = newFixture("unverified");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.query().unavailable = true;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertEquals(100L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
        assertTrue(f.service().playerStopped(OWNER));
        assertEquals(10, f.service().usedBaseXp(OWNER, DAY1));
    }

    @Test
    void rejectedQuarantinesAndStops() throws Exception {
        Fixture f = newFixture("rejected");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.life().nextStatus = AttributedActivityResult.Status.REJECTED;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertTrue(f.service().playerStopped(OWNER));
        var replay = f.journal().replay();
        assertEquals(
                LifeXpJournal.ReservationState.QUARANTINED,
                replay.reservationsByEvent().values().iterator().next().state());
    }

    @Test
    void restartReconcilesPendingThenBaselines() throws Exception {
        Fixture f = newFixture("restart");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.query().unavailable = true;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertTrue(f.service().playerStopped(OWNER));
        // Restart: query now proves the acceptance recorded by the fake Life.
        f.query().unavailable = false;
        Fixture restarted =
                new Fixture(
                        f.service(), f.life(), f.query(), f.journal(), f.genId(), f.coordinator(), f.ports());
        restarted.service().recover();
        assertFalse(restarted.service().playerStopped(OWNER));
        assertEquals(10, restarted.service().usedBaseXp(OWNER, DAY1));
        assertEquals(110L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
        int callsBefore = f.life().calls;
        // First observation after unfreeze is BASELINE (no retroactive grant for the frozen window).
        restarted.service().processBatch(List.of(obs(150, DAY1)), "run-2");
        assertEquals(callsBefore, f.life().calls);
        restarted.service().processBatch(List.of(obs(155, DAY1)), "run-2");
        assertEquals(callsBefore + 1, f.life().calls);
        assertEquals(5, f.life().lastRequest.count());
    }

    @Test
    void zeroDeltaRecordsNoGrantWithoutLifeCall() throws Exception {
        Fixture f = newFixture("zero");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        assertEquals(0, f.life().calls);
        assertTrue(f.life().accepted.isEmpty(), "NO_GRANT must never write to Life");
        assertEquals(100L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
    }

    @Test
    void duplicateOutcomeConfirmsViaAcceptanceQuery() throws Exception {
        Fixture f = newFixture("duplicate");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.life().nextStatus = AttributedActivityResult.Status.DUPLICATE;
        f.service().processBatch(List.of(obs(107, DAY1)), "run-1");
        assertEquals(7, f.service().usedBaseXp(OWNER, DAY1));
        assertEquals(107L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
    }

    @Test
    void temporarilyBlockedResendsIdenticalOperationAfterNotFoundProof() throws Exception {
        Fixture f = newFixture("tempblocked");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.life().nextStatus = AttributedActivityResult.Status.TEMPORARILY_BLOCKED;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertTrue(f.service().playerStopped(OWNER));
        String firstOp = f.life().lastRequest.operationId();
        int firstCount = f.life().lastRequest.count();
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertEquals(2, f.life().calls);
        assertEquals(firstOp, f.life().lastRequest.operationId(), "resend must reuse the fixed operation");
        assertEquals(firstCount, f.life().lastRequest.count(), "resend must reuse the fixed count");
        f.life().nextStatus = AttributedActivityResult.Status.CONFIRMED;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertEquals(3, f.life().calls);
        assertEquals(10, f.service().usedBaseXp(OWNER, DAY1));
    }

    @Test
    void unsupportedStaysPendingNotQuarantined() throws Exception {
        Fixture f = newFixture("unsupported");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.life().nextStatus = AttributedActivityResult.Status.UNSUPPORTED;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        var replay = f.journal().replay();
        assertEquals(
                LifeXpJournal.ReservationState.PENDING,
                replay.reservationsByEvent().values().iterator().next().state());
        assertTrue(f.service().playerStopped(OWNER));
    }

    @Test
    void generationChangeIsBaseline() throws Exception {
        Fixture f = newFixture("genchange");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obsFor(IND, 4L, OWNER, 150, DAY1)), "run-1");
        assertEquals(0, f.life().calls);
        f.service().processBatch(List.of(obsFor(IND, 4L, OWNER, 160, DAY1)), "run-1");
        assertEquals(1, f.life().calls);
        assertTrue(f.life().lastRequest.parentId().components().contains(IND + "_4"));
    }

    @Test
    void ownerChangeIsBaseline() throws Exception {
        Fixture f = newFixture("ownerchange");
        UUID other = UUID.fromString("77777777-7777-7777-7777-777777777777");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obsFor(IND, 3L, other, 150, DAY1)), "run-1");
        assertEquals(0, f.life().calls);
    }

    @Test
    void sameRunUnfreezeBaselinesFirstObservation() throws Exception {
        Fixture f = newFixture("sameunfreeze");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.query().unavailable = true;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertTrue(f.service().playerStopped(OWNER));
        f.query().unavailable = false;
        // Same runEpoch: reconcile confirms, next observation must baseline (no retroactive grant).
        f.service().processBatch(List.of(obs(120, DAY1)), "run-1");
        assertEquals(1, f.life().calls);
        f.service().processBatch(List.of(obs(125, DAY1)), "run-1");
        assertEquals(2, f.life().calls);
        assertEquals(5, f.life().lastRequest.count());
    }

    @Test
    void multipleIndividualsShareDailyFrame() throws Exception {
        Fixture f = newFixture("multi");
        String indB = "43";
        f.service().processBatch(List.of(obs(100, DAY1), obsFor(indB, 3L, OWNER, 0, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(500, DAY1), obsFor(indB, 3L, OWNER, 200, DAY1)), "run-1");
        // A granted 400; B may only receive the remaining 100 of the shared 500 frame.
        assertEquals(500, f.service().usedBaseXp(OWNER, DAY1));
        assertEquals(2, f.life().calls);
    }

    @Test
    void oldPrefixJournalIsBlockedByRestoreGate() throws Exception {
        Fixture f = newFixture("oldprefix");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertEquals(1, f.life().calls);
        Path journalFile = tempDir.resolve("oldprefix/life-xp-journal.jsonl");
        var lines = java.nio.file.Files.readAllLines(journalFile, java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.write(
                journalFile, List.of(lines.get(0)), java.nio.charset.StandardCharsets.UTF_8);
        ChainedLedger truncated = new ChainedLedger(journalFile, f.genId());
        LifeXpService rolled = new LifeXpService(f.ports(), new LifeXpJournal(truncated));
        rolled.recover();
        assertEquals(0, rolled.usedBaseXp(OWNER, DAY1), "prefix journal undercounts usage (the hazard)");
        rolled.processBatch(List.of(obs(150, DAY1)), "run-1");
        assertEquals(1, f.life().calls, "restore gate must block new grants on a rolled-back journal");
    }

    @Test
    void siblingIndividualBaselinesAfterOwnerUnfreeze() throws Exception {
        Fixture f = newFixture("sibling");
        String indB = "43";
        f.service().processBatch(List.of(obs(100, DAY1), obsFor(indB, 3L, OWNER, 0, DAY1)), "run-1");
        f.query().unavailable = true;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1"); // A unknown -> owner stopped
        assertTrue(f.service().playerStopped(OWNER));
        f.service().processBatch(List.of(obsFor(indB, 3L, OWNER, 50, DAY1)), "run-1"); // B frozen too
        assertEquals(1, f.life().calls);
        f.query().unavailable = false;
        // Reconcile confirms A; B's first post-unfreeze observation must baseline, not grant the frozen window.
        f.service().processBatch(
                List.of(obs(110, DAY1), obsFor(indB, 3L, OWNER, 60, DAY1)), "run-1");
        assertEquals(1, f.life().calls, "both siblings must baseline after owner unfreeze");
        f.service().processBatch(
                List.of(obs(115, DAY1), obsFor(indB, 3L, OWNER, 65, DAY1)), "run-1");
        assertEquals(3, f.life().calls, "normal windows grant again from the new baseline");
    }

    @Test
    void noGrantOrphanResolvesOnlyWithJournalEntry() throws Exception {
        Fixture f = newFixture("orphanok");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        String realOp = "xp-nogrant:" + OWNER + ":" + IND + ":100:100:" + DAY1 + ":BASELINE_NO_GRANT";
        assertTrue(
                f.coordinator()
                        .gate()
                        .anchorPending(
                                realOp,
                                LifeXpService.ROUTE_NOGRANT,
                                Hashes.sha256Hex("xp-nogrant|" + realOp),
                                "fugu"));
        String fakeOp = "xp-nogrant:" + OWNER + ":" + IND + ":100:999:" + DAY1 + ":NO_GRANT";
        assertTrue(
                f.coordinator()
                        .gate()
                        .anchorPending(
                                fakeOp,
                                LifeXpService.ROUTE_NOGRANT,
                                Hashes.sha256Hex("xp-nogrant|" + fakeOp),
                                "fugu"));
        LifeXpService recovered = new LifeXpService(f.ports(), f.journal());
        recovered.recover();
        var snapshot = f.coordinator().gate().snapshot();
        assertFalse(snapshot.unresolvedByKey().containsKey(LifeXpService.ROUTE_NOGRANT + "|" + realOp));
        assertTrue(snapshot.unresolvedByKey().containsKey(LifeXpService.ROUTE_NOGRANT + "|" + fakeOp));
        assertTrue(f.coordinator().gate().blockReason(LifeXpService.ROUTE_NOGRANT).isPresent());
    }

    @Test
    void noGrantOrphanWithRolledBackJournalStaysBlocked() throws Exception {
        Fixture f = newFixture("orphanrollback");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        Path journalFile = tempDir.resolve("orphanrollback/life-xp-journal.jsonl");
        var lines = java.nio.file.Files.readAllLines(journalFile, java.nio.charset.StandardCharsets.UTF_8);
        // Roll back to the baseline-only prefix, then orphan a NO_GRANT pending for the lost window.
        java.nio.file.Files.write(journalFile, List.of(lines.get(0)), java.nio.charset.StandardCharsets.UTF_8);
        String op = "xp-nogrant:" + OWNER + ":" + IND + ":110:150:" + DAY1 + ":NO_GRANT";
        assertTrue(
                f.coordinator()
                        .gate()
                        .anchorPending(
                                op,
                                LifeXpService.ROUTE_NOGRANT,
                                Hashes.sha256Hex("xp-nogrant|" + op),
                                "fugu"));
        LifeXpService recovered = new LifeXpService(f.ports(), new LifeXpJournal(new ChainedLedger(journalFile, f.genId())));
        recovered.recover();
        var snapshot = f.coordinator().gate().snapshot();
        assertTrue(
                snapshot.unresolvedByKey().containsKey(LifeXpService.ROUTE_NOGRANT + "|" + op),
                "rolled-back journal must not resolve the orphan or lower the high-water");
    }

    @Test
    void releaseWithNotFoundProofFreesFrameAndBaselines() throws Exception {
        Fixture f = newFixture("releaseok");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.life().nextStatus = AttributedActivityResult.Status.DAY_MISMATCH;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        assertTrue(f.service().playerStopped(OWNER));
        String eventId = f.journal().replay().reservationsByEvent().keySet().iterator().next();
        assertTrue(f.service().releaseReservation(eventId, "ops-manual-day-mismatch"));
        assertEquals(0, f.service().usedBaseXp(OWNER, DAY1));
        assertFalse(f.service().playerStopped(OWNER));
        int calls = f.life().calls;
        f.service().processBatch(List.of(obs(150, DAY1)), "run-1");
        assertEquals(calls, f.life().calls, "first observation after release must baseline");
    }

    @Test
    void releaseRefusedWhenAuthorityHasAcceptance() throws Exception {
        Fixture f = newFixture("releasefound");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.life().nextStatus = AttributedActivityResult.Status.DAY_MISMATCH;
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        var reservation = f.journal().replay().reservationsByEvent().values().iterator().next();
        f.life().accepted.put(
                reservation.operationId(),
                new LifeActivityAcceptanceQuery.AcceptanceReceipt(
                        reservation.parentCanonical(),
                        "fugu_minions",
                        reservation.operationId(),
                        OWNER,
                        reservation.job(),
                        reservation.actionKey(),
                        reservation.count(),
                        reservation.evidenceDigest(),
                        DAY1,
                        "ACTIVE",
                        Map.of(
                                LifeSkillService.RewardBranch.JOB_XP,
                                new LifeSkillService.BranchOutcome(
                                        LifeSkillService.RewardBranch.JOB_XP,
                                        LifeSkillService.BranchState.COMPLETED,
                                        "r1"))));
        assertFalse(f.service().releaseReservation(reservation.eventId(), "ops-test"));
        assertTrue(f.service().playerStopped(OWNER));
    }

    @Test
    void crashAfterConfirmCompletesCursorOnRecover() throws Exception {
        Fixture f = newFixture("crashcursor");
        f.service().processBatch(List.of(obs(100, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(110, DAY1)), "run-1");
        Path journalFile = tempDir.resolve("crashcursor/life-xp-journal.jsonl");
        var lines = java.nio.file.Files.readAllLines(journalFile, java.nio.charset.StandardCharsets.UTF_8);
        // BASELINE, RESERVATION, RES_STATE remain; the CURSOR append is lost in the crash window.
        java.nio.file.Files.write(
                journalFile, lines.subList(0, 3), java.nio.charset.StandardCharsets.UTF_8);
        LifeXpService recovered = new LifeXpService(f.ports(), new LifeXpJournal(new ChainedLedger(journalFile, f.genId())));
        recovered.recover();
        assertEquals(110L, recoveredJournalCursor(recovered, f));
    }

    private long recoveredJournalCursor(LifeXpService service, Fixture f) {
        LifeXpJournal.Replay replay = f.journal().replay();
        return replay.cursorsByIndividual().get(IND).lastAction();
    }

    @Test
    void noGrantAnchorFailureFreezesCursor() throws Exception {
        Fixture f = newFixture("nograntfreeze");
        RestoreCoordinator.Gate realGate = f.coordinator().gate();
        RestoreCoordinator.Gate failingGate =
                new RestoreCoordinator.Gate() {
                    @Override
                    public java.util.Optional<String> blockReason(String route) {
                        return realGate.blockReason(route);
                    }

                    @Override
                    public java.util.Optional<String> blockReasonExcluding(String route, String opId) {
                        return realGate.blockReasonExcluding(route, opId);
                    }

                    @Override
                    public boolean anchorPending(String opId, String route, String digest, String stores) {
                        return realGate.anchorPending(opId, route, digest, stores);
                    }

                    @Override
                    public boolean anchorConfirmed(
                            String opId, String route, String digest, String store, long seq, String hash, String detail) {
                        if (LifeXpService.ROUTE_NOGRANT.equals(route)) {
                            return false;
                        }
                        return realGate.anchorConfirmed(opId, route, digest, store, seq, hash, detail);
                    }

                    @Override
                    public RestoreAnchor.Snapshot snapshot() {
                        return realGate.snapshot();
                    }
                };
        LifeXpService.Ports ports =
                new LifeXpService.Ports() {
                    @Override
                    public java.util.logging.Logger logger() {
                        return Logger.getLogger("test-xp-nogrant");
                    }

                    @Override
                    public boolean featureEnabled() {
                        return true;
                    }

                    @Override
                    public LifeSkillService lifeService() {
                        return f.life();
                    }

                    @Override
                    public LifeActivityAcceptanceQuery acceptanceQuery() {
                        return f.query();
                    }

                    @Override
                    public RestoreCoordinator.Gate restoreGate() {
                        return failingGate;
                    }

                    @Override
                    public long callTimeoutMillis() {
                        return 5_000L;
                    }
                };
        LifeXpService service = new LifeXpService(ports, f.journal());
        service.recover();
        service.processBatch(List.of(obs(100, DAY1)), "run-1");
        assertTrue(service.playerStopped(OWNER), "anchor failure must freeze, not advance the cursor");
        long entries = f.journal().ledger().verify().entries().size();
        service.processBatch(List.of(obs(100, DAY1)), "run-1");
        assertEquals(entries, f.journal().ledger().verify().entries().size(), "frozen owner writes nothing more");
        assertEquals(0, f.life().calls);
    }

    @Test
    void capFullNoGrantWritesNothingToLife() throws Exception {
        Fixture f = newFixture("capfull");
        f.service().processBatch(List.of(obs(0, DAY1)), "run-1");
        f.service().processBatch(List.of(obs(500, DAY1)), "run-1");
        assertEquals(1, f.life().calls);
        f.service().processBatch(List.of(obs(600, DAY1)), "run-1");
        assertEquals(1, f.life().calls, "CAP_FULL must be NO_GRANT without a Life call");
        assertEquals(1, f.journal().replay().reservationsByEvent().size());
    }
}
