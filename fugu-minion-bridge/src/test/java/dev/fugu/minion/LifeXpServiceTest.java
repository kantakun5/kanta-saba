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
            if (nextStatus == AttributedActivityResult.Status.CONFIRMED) {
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
                                Map.of()));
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

    private record Fixture(LifeXpService service, FakeLife life, FakeQuery query, LifeXpJournal journal, String genId) {}

    private Fixture newFixture(String name) throws Exception {
        Path dir = tempDir.resolve(name);
        RestoreCoordinator coordinator = new RestoreCoordinator(dir, dir.resolve("anchor/restore-anchor.jsonl"));
        coordinator.init();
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
        return new Fixture(service, life, query, journal, genId);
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
        Fixture restarted = new Fixture(f.service(), f.life(), f.query(), f.journal(), f.genId());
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
        assertEquals(100L, f.journal().replay().cursorsByIndividual().get(IND).lastAction());
    }
}
