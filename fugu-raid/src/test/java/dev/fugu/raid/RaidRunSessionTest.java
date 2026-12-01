package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P4 one-shot run/settlement state machine (patrol P0-03 / P1-03 / P1-04): run lifecycle,
 * ACTIVE -&gt; SETTLING -&gt; terminal no-op re-entry, same-tick extract/timeout races, end-spam and
 * monotonic remaining seconds.
 */
final class RaidRunSessionTest {
    private static final long SECOND = 1_000_000_000L;
    private static final UUID ALICE =
            UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID CAROL =
            UUID.fromString("00000000-0000-0000-0000-00000000000c");

    private static RaidRunSession active(int durationSeconds) {
        RaidRunSession session = new RaidRunSession();
        assertTrue(session.beginStarting("run-1", 42L, 7L));
        assertTrue(session.activate(0L, durationSeconds));
        return session;
    }

    @Test
    void initialStateIsIdle() {
        RaidRunSession session = new RaidRunSession();
        assertEquals(RaidRunState.IDLE, session.state());
        assertFalse(session.isActive());
        assertFalse(session.isStarting());
        assertFalse(session.isBusy());
        assertNull(session.runId());
        assertEquals(0, session.remainingSeconds(0L));
        assertEquals(0, session.participantCount());
        assertTrue(session.activeParticipants().isEmpty());
        assertFalse(session.isExpired(0L));
        assertNull(session.tryBeginFinishing());
    }

    @Test
    void startingActivationAndFinishingFollowTheLifecycle() {
        RaidRunSession session = new RaidRunSession();
        assertTrue(session.beginStarting("run-1", 42L, 7L));
        assertEquals(RaidRunState.STARTING, session.state());
        assertTrue(session.isStarting());
        assertTrue(session.isBusy());
        assertEquals("run-1", session.runId());
        assertEquals(42L, session.seed());
        assertEquals(7L, session.generationId());
        assertFalse(session.isActive());

        assertFalse(session.beginStarting("run-2", 1L, 2L), "double start must be rejected");
        assertEquals("run-1", session.runId());

        assertTrue(session.activate(0L, 30));
        assertEquals(RaidRunState.ACTIVE, session.state());
        assertTrue(session.isActive());
        assertTrue(session.isBusy());
        assertEquals(0L, session.startNanos());
        assertEquals(30 * SECOND, session.deadlineNanos());
        assertEquals(30, session.durationSeconds());
        assertFalse(session.beginStarting("run-3", 3L, 4L));

        RaidRunSession.FinishingSnapshot snapshot = session.tryBeginFinishing();
        assertNotNull(snapshot);
        assertEquals("run-1", snapshot.runId());
        assertEquals(RaidRunState.ACTIVE, snapshot.previousState());
        assertTrue(snapshot.activeParticipants().isEmpty());
        assertEquals(RaidRunState.FINISHING, session.state());
        assertNull(session.tryBeginFinishing(), "second end must be a no-op");

        session.markEnded();
        assertEquals(RaidRunState.ENDED, session.state());
        session.markEnded();
        assertEquals(RaidRunState.ENDED, session.state());
    }

    @Test
    void activationRequiresStartingAndPositiveDuration() {
        RaidRunSession session = new RaidRunSession();
        assertFalse(session.activate(0L, 30), "IDLE cannot activate");
        assertTrue(session.beginStarting("run-1", 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> session.activate(0L, 0));
        assertEquals(RaidRunState.STARTING, session.state(), "failed activation must not mutate");
        assertTrue(session.activate(0L, 1));
        assertEquals(RaidRunState.ACTIVE, session.state());
    }

    @Test
    void participantsSettleExactlyOnce() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        assertFalse(session.addParticipant(ALICE), "duplicate add must be rejected");
        assertTrue(session.isParticipant(ALICE));
        assertEquals(1, session.participantCount());
        assertEquals(List.of(ALICE), session.activeParticipants());

        assertTrue(session.tryBeginSettlement(ALICE));
        assertEquals(RaidParticipantState.SETTLING, session.participantState(ALICE));
        assertFalse(session.isParticipant(ALICE), "SETTLING is no longer ACTIVE");
        assertEquals(0, session.participantCount());
        assertTrue(session.activeParticipants().isEmpty());

        assertFalse(session.tryBeginSettlement(ALICE), "double settlement must be a no-op");
        assertFalse(session.tryBeginSettlement(ALICE, "run-1"));
        assertFalse(session.addParticipant(ALICE), "SETTLING cannot be re-added");

        session.completeSettlement(ALICE, "run-1", RaidParticipantState.EXTRACTED);
        assertEquals(RaidParticipantState.EXTRACTED, session.participantState(ALICE));
        assertFalse(session.tryBeginSettlement(ALICE));
        assertFalse(session.tryBeginSettlement(ALICE, "run-1"));
        session.completeSettlement(ALICE, "run-1", RaidParticipantState.DEAD);
        assertEquals(
                RaidParticipantState.EXTRACTED,
                session.participantState(ALICE),
                "terminal state must not change after settlement");
    }

    @Test
    void settlementRequiresMatchingRunIdAndActiveParticipant() {
        RaidRunSession idle = new RaidRunSession();
        assertFalse(idle.tryBeginSettlement(ALICE, "run-1"));

        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        assertFalse(session.tryBeginSettlement(ALICE, "other-run"));
        assertFalse(session.tryBeginSettlement(CAROL, "run-1"));
        assertEquals(RaidParticipantState.ACTIVE, session.participantState(ALICE));

        assertThrows(
                IllegalArgumentException.class,
                () ->
                        session.completeSettlement(
                                ALICE, "run-1", RaidParticipantState.ACTIVE));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        session.completeSettlement(
                                ALICE, "run-1", RaidParticipantState.SETTLING));

        // Completing a participant that is still ACTIVE is a silent no-op.
        session.completeSettlement(ALICE, "run-1", RaidParticipantState.DEAD);
        assertEquals(RaidParticipantState.ACTIVE, session.participantState(ALICE));

        assertTrue(session.tryBeginSettlement(ALICE));
        session.completeSettlement(ALICE, "other-run", RaidParticipantState.DEAD);
        assertEquals(
                RaidParticipantState.SETTLING,
                session.participantState(ALICE),
                "wrong runId must not complete settlement");
        session.completeSettlement(ALICE, "run-1", RaidParticipantState.DEAD);
        assertEquals(RaidParticipantState.DEAD, session.participantState(ALICE));
    }

    @Test
    void finishingSnapshotOnlyCapturesRemainingActiveParticipants() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        assertTrue(session.addParticipant(BOB));

        assertTrue(session.tryBeginSettlement(ALICE));

        RaidRunSession.FinishingSnapshot snapshot = session.tryBeginFinishing();
        assertNotNull(snapshot);
        assertEquals(RaidRunState.ACTIVE, snapshot.previousState());
        assertEquals(List.of(BOB), snapshot.activeParticipants());
        assertEquals(RaidRunState.FINISHING, session.state());

        // FINISHING can still settle the remaining player for timeout.
        assertTrue(session.tryBeginSettlement(BOB));
        session.completeSettlement(BOB, "run-1", RaidParticipantState.TIMED_OUT);
        assertEquals(RaidParticipantState.TIMED_OUT, session.participantState(BOB));
        assertFalse(session.addParticipant(CAROL), "FINISHING rejects new participants");
    }

    @Test
    void sameTickExtractionAndTimeoutDoNotDoubleSettle() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        assertTrue(session.addParticipant(BOB));

        // ALICE completes extraction at the same tick the run timer fires.
        assertTrue(session.tryBeginSettlement(ALICE));
        RaidRunSession.FinishingSnapshot snapshot = session.tryBeginFinishing();
        assertNotNull(snapshot);
        assertEquals(List.of(BOB), snapshot.activeParticipants());

        assertTrue(session.tryBeginSettlement(BOB));
        session.completeSettlement(ALICE, "run-1", RaidParticipantState.EXTRACTED);
        session.completeSettlement(BOB, "run-1", RaidParticipantState.TIMED_OUT);
        assertEquals(RaidParticipantState.EXTRACTED, session.participantState(ALICE));
        assertEquals(RaidParticipantState.TIMED_OUT, session.participantState(BOB));

        assertFalse(session.tryBeginSettlement(ALICE));
        assertFalse(session.tryBeginSettlement(BOB));
        assertNull(session.tryBeginFinishing());
        session.markEnded();
        session.finishToIdle();
        assertEquals(RaidRunState.IDLE, session.state());
    }

    @Test
    void endSpamDeathAndQuitRacesAreNoOps() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        assertTrue(session.addParticipant(BOB));

        // ALICE dies while BOB quits in the same tick.
        assertTrue(session.tryBeginSettlement(ALICE));
        assertFalse(session.tryBeginSettlement(ALICE), "death re-entry");
        session.completeSettlement(ALICE, "run-1", RaidParticipantState.DEAD);

        assertTrue(session.tryBeginSettlement(BOB));
        assertFalse(session.tryBeginSettlement(BOB), "quit re-entry");
        session.completeSettlement(BOB, "run-1", RaidParticipantState.QUIT);

        RaidRunSession.FinishingSnapshot first = session.tryBeginFinishing();
        assertNotNull(first);
        assertTrue(first.activeParticipants().isEmpty());
        assertNull(session.tryBeginFinishing(), "repeated /raid end must be a no-op");
        assertFalse(session.tryBeginSettlement(CAROL));
    }

    @Test
    void remainingSecondsUsesCeilingAndAMonotonicClock() {
        RaidRunSession session = active(30);
        assertEquals(30, session.remainingSeconds(0L));
        assertEquals(30, session.remainingSeconds(1L), "fractional remainder rounds up");
        assertEquals(30, session.remainingSeconds(SECOND - 1));
        assertEquals(29, session.remainingSeconds(SECOND));
        assertEquals(1, session.remainingSeconds(29 * SECOND));
        assertEquals(0, session.remainingSeconds(30 * SECOND));
        assertEquals(0, session.remainingSeconds(31 * SECOND));

        assertFalse(session.isExpired(30 * SECOND - 1));
        assertTrue(session.isExpired(30 * SECOND));

        session.finishToIdle();
        assertEquals(0, session.remainingSeconds(0L), "inactive runs report zero");
    }

    @Test
    void finishToIdleClearsRunDataAndAllowsANewRun() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        assertTrue(session.tryBeginSettlement(ALICE));
        session.completeSettlement(ALICE, "run-1", RaidParticipantState.LEFT);

        session.finishToIdle();
        assertEquals(RaidRunState.IDLE, session.state());
        assertNull(session.runId());
        assertEquals(0L, session.seed());
        assertEquals(0L, session.generationId());
        assertNull(session.participantState(ALICE));
        assertEquals(0, session.participantCount());
        assertEquals(0, session.remainingSeconds(0L));

        assertTrue(session.beginStarting("run-2", 99L, 12L));
        assertEquals("run-2", session.runId());
        assertEquals(99L, session.seed());
        assertEquals(12L, session.generationId());
    }

    @Test
    void pendingStartersQueueOnlyWhileStartingAndDrainOnce() {
        RaidRunSession session = new RaidRunSession();
        assertFalse(session.enqueuePendingStarter(ALICE), "IDLE must not queue");

        assertTrue(session.beginStarting("run-1", 1L, 1L));
        assertTrue(session.enqueuePendingStarter(ALICE));
        assertFalse(session.enqueuePendingStarter(ALICE), "set semantics");
        assertTrue(session.enqueuePendingStarter(BOB));

        session.updateStartingGeneration(5L, 6L);
        assertEquals(5L, session.seed());
        assertEquals(6L, session.generationId());

        assertEquals(List.of(ALICE, BOB), session.drainPendingStarters());
        assertTrue(session.drainPendingStarters().isEmpty());
        assertTrue(session.enqueuePendingStarter(CAROL));
        assertTrue(session.removePendingStarter(CAROL));
        assertFalse(session.removePendingStarter(CAROL));
        assertFalse(session.removePendingStarter(null));

        assertTrue(session.activate(0L, 60));
        assertFalse(session.enqueuePendingStarter(CAROL), "ACTIVE must not queue starters");
        session.updateStartingGeneration(9L, 9L);
        assertEquals(5L, session.seed(), "generation update only applies while STARTING");
    }

    @Test
    void beginStartingRejectsBlankRunIds() {
        RaidRunSession session = new RaidRunSession();
        assertThrows(IllegalArgumentException.class, () -> session.beginStarting("", 1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> session.beginStarting(null, 1L, 1L));
        assertEquals(RaidRunState.IDLE, session.state());
    }

    @Test
    void nullArgumentsAreHandledWithoutCorruptingState() {
        RaidRunSession session = active(60);
        assertThrows(NullPointerException.class, () -> session.addParticipant(null));
        assertThrows(NullPointerException.class, () -> session.enqueuePendingStarter(null));
        assertFalse(session.tryBeginSettlement(null));
        assertNull(session.participantState(null));
        assertFalse(session.isParticipant(null));
        session.completeSettlement(null, "run-1", RaidParticipantState.DEAD);
        assertEquals(0, session.participantCount());
    }

    @Test
    void terminalParticipantsCannotBeReAddedOrOverwritten() {
        for (RaidParticipantState terminal :
                new RaidParticipantState[] {
                    RaidParticipantState.EXTRACTED,
                    RaidParticipantState.DEAD,
                    RaidParticipantState.TIMED_OUT,
                    RaidParticipantState.LEFT,
                    RaidParticipantState.QUIT
                }) {
            RaidRunSession session = active(60);
            assertTrue(session.addParticipant(ALICE), terminal + ": initial add");
            assertTrue(session.tryBeginSettlement(ALICE), terminal + ": begin settlement");
            session.completeSettlement(ALICE, "run-1", terminal);

            assertEquals(terminal, session.participantState(ALICE));
            assertTrue(session.hasParticipated(ALICE), terminal + ": seen UUID must stay seen");
            assertFalse(session.isParticipant(ALICE), terminal + ": no longer ACTIVE");
            assertEquals(0, session.participantCount(), terminal + ": terminal is not a participant");
            assertTrue(session.activeParticipants().isEmpty(), terminal + ": no active participants");

            assertFalse(
                    session.addParticipant(ALICE),
                    terminal + ": a terminal UUID must never be re-added in the same run");
            assertEquals(
                    terminal,
                    session.participantState(ALICE),
                    terminal + ": addParticipant must not overwrite the terminal state");
            assertTrue(session.hasParticipated(ALICE));

            assertTrue(
                    session.addParticipant(BOB), terminal + ": a fresh UUID is still accepted");
            assertEquals(RaidParticipantState.ACTIVE, session.participantState(BOB));
        }
    }

    @Test
    void hasParticipatedTracksEverySeenUuidAcrossSettlement() {
        RaidRunSession session = active(60);
        assertFalse(session.hasParticipated(null));
        assertFalse(session.hasParticipated(ALICE));
        assertNull(session.participantState(ALICE));

        assertTrue(session.addParticipant(ALICE));
        assertTrue(session.hasParticipated(ALICE));
        assertEquals(RaidParticipantState.ACTIVE, session.participantState(ALICE));

        assertTrue(session.tryBeginSettlement(ALICE));
        assertTrue(session.hasParticipated(ALICE));
        assertEquals(RaidParticipantState.SETTLING, session.participantState(ALICE));

        session.completeSettlement(ALICE, "run-1", RaidParticipantState.DEAD);
        assertTrue(session.hasParticipated(ALICE));
        assertEquals(RaidParticipantState.DEAD, session.participantState(ALICE));
        assertFalse(session.hasParticipated(BOB));
        assertNull(session.participantState(BOB));
    }

    @Test
    void rollbackSettlingToActiveOnlyRevertsSettlingParticipants() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));

        // ACTIVE is already active: nothing to roll back.
        assertFalse(session.rollbackSettlingToActive(ALICE));
        assertEquals(RaidParticipantState.ACTIVE, session.participantState(ALICE));
        assertFalse(session.rollbackSettlingToActive(BOB), "unknown UUIDs are a no-op");
        assertFalse(session.rollbackSettlingToActive(null));
        assertFalse(session.rollbackSettlingToActive(ALICE, null));
        assertFalse(session.rollbackSettlingToActive(ALICE, "other-run"));

        // SETTLING is the only state that may be reverted, and it allows a later retry.
        assertTrue(session.tryBeginSettlement(ALICE));
        assertEquals(RaidParticipantState.SETTLING, session.participantState(ALICE));
        assertTrue(session.rollbackSettlingToActive(ALICE));
        assertEquals(RaidParticipantState.ACTIVE, session.participantState(ALICE));
        assertTrue(session.isParticipant(ALICE));
        assertTrue(session.hasParticipated(ALICE));
        assertTrue(session.tryBeginSettlement(ALICE), "rollback must permit a retry");

        // A terminal state is final.
        session.completeSettlement(ALICE, "run-1", RaidParticipantState.DEAD);
        assertFalse(session.rollbackSettlingToActive(ALICE));
        assertEquals(RaidParticipantState.DEAD, session.participantState(ALICE));
        assertFalse(session.rollbackSettlingToActive(ALICE, "run-1"));
        assertEquals(RaidParticipantState.DEAD, session.participantState(ALICE));
    }

    @Test
    void rollbackIsRejectedOnceTheRunIsFinishing() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        assertTrue(session.tryBeginSettlement(ALICE));
        assertNotNull(session.tryBeginFinishing());
        assertEquals(RaidRunState.FINISHING, session.state());

        assertFalse(
                session.rollbackSettlingToActive(ALICE),
                "timeout/end settlement must not be rolled back to ACTIVE");
        assertEquals(RaidParticipantState.SETTLING, session.participantState(ALICE));
    }

    @Test
    void participantSnapshotsAreImmutable() {
        RaidRunSession session = active(60);
        assertTrue(session.addParticipant(ALICE));
        List<UUID> active = session.activeParticipants();
        assertThrows(UnsupportedOperationException.class, () -> active.add(BOB));
        assertEquals(List.of(ALICE), active);
    }
}
