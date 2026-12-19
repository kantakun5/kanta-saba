package dev.fugu.life.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class LifeStatePageAssemblerTest {
    private static final UUID WORLD_A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID WORLD_B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private static LifeWireCodec.StatePage page1(long session, long worldGen, long version) {
        LifeWireCodec.StatePage golden = LifeWireCodecTest.goldenStatePage1();
        return new LifeWireCodec.StatePage(session, worldGen, version, golden.pageIndex(), golden.pageCount(),
                golden.entries());
    }

    private static LifeWireCodec.StatePage page2(long session, long worldGen, long version) {
        LifeWireCodec.StatePage golden = LifeWireCodecTest.goldenStatePage2();
        return new LifeWireCodec.StatePage(session, worldGen, version, golden.pageIndex(), golden.pageCount(),
                golden.entries());
    }

    private static LifeStatePageAssembler syncedAssembler() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 1_000L));
        assertTrue(assembler.onStatePage(page2(1L, 1L, 3L), 1_001L));
        return assembler;
    }

    @Test
    void initialSentinelsAndAdoption() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assertEquals(0L, assembler.currentSessionGen());
        assertEquals(-1L, assembler.appliedStateVersion());
        assertEquals(-1L, assembler.observedLatestStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.AWAITING_FULL_STATE, assembler.syncState());
        assertFalse(assembler.isDisplayOpen());

        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 100L)); // fragment only
        assertEquals(3L, assembler.assemblingStateVersion());
        assertFalse(assembler.isDisplayOpen());
        assertTrue(assembler.onStatePage(page2(1L, 1L, 3L), 200L));
        assertEquals(3L, assembler.appliedStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.SYNCED, assembler.syncState());
        assertTrue(assembler.isDisplayOpen());
        assertTrue(assembler.isInputOpen());
        assertEquals(4, assembler.appliedSections().size());
    }

    @Test
    void pagesMayArriveOutOfOrder() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page2(1L, 1L, 3L), 100L));
        assertTrue(assembler.onStatePage(page1(1L, 1L, 3L), 200L));
        assertEquals(3L, assembler.appliedStateVersion());
    }

    @Test
    void firstFrameOfNewSessionForcesUnknownWorld() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        // No onWorldChanged yet: session 1 > 0 is a session switch, world forced unknown.
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 100L));
        assertEquals(1L, assembler.currentSessionGen());
        assertEquals(1L, assembler.currentWorldTransitionGen());
        assertNull(assembler.activeWorldId());
        assertEquals(3L, assembler.observedLatestStateVersion());
        assertEquals(3L, assembler.resyncMinStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertFalse(assembler.isDisplayOpen());

        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertEquals(WORLD_A, assembler.activeWorldId());
        assertFalse(assembler.isDisplayOpen()); // still RESYNC_REQUIRED until a full set arrives
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 200L));
        assertTrue(assembler.onStatePage(page2(1L, 1L, 3L), 300L));
        assertTrue(assembler.isDisplayOpen());
    }

    @Test
    void oldSessionWorldNotificationDoesNotReopenNewSession() {
        LifeStatePageAssembler assembler = syncedAssembler();
        // New session leading frame (session 2, worldTransitionGen reset to 1 by server).
        assertFalse(assembler.onStatePage(page1(2L, 1L, 0L), 5_000L));
        assertEquals(2L, assembler.currentSessionGen());
        assertEquals(1L, assembler.currentWorldTransitionGen());
        assertNull(assembler.activeWorldId());
        // Stale notification from the old session must be ignored (R4).
        assembler.onWorldChanged(1L, WORLD_A, 9L);
        assertNull(assembler.activeWorldId());
        assertEquals(1L, assembler.currentWorldTransitionGen());
        assertFalse(assembler.isDisplayOpen());
        // The matching new-session notification reopens the gate (display still closed).
        assembler.onWorldChanged(2L, WORLD_B, 1L);
        assertEquals(WORLD_B, assembler.activeWorldId());
        assertFalse(assembler.isDisplayOpen());
    }

    @Test
    void worldChangeClosesAndKeepsLowerBound() {
        LifeStatePageAssembler assembler = syncedAssembler();
        assembler.onWorldChanged(1L, WORLD_B, 2L);
        assertEquals(WORLD_B, assembler.activeWorldId());
        assertEquals(-1L, assembler.appliedStateVersion());
        assertEquals(3L, assembler.resyncMinStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertFalse(assembler.isDisplayOpen());
        // v3 is now below the kept lower bound and must not be re-adopted.
        assertFalse(assembler.onStatePage(page1(1L, 2L, 3L), 6_000L));
        assertEquals(-1L, assembler.appliedStateVersion());
        // v4 full set recovers.
        assertFalse(assembler.onStatePage(page1(1L, 2L, 4L), 6_100L));
        assertTrue(assembler.onStatePage(page2(1L, 2L, 4L), 6_200L));
        assertEquals(4L, assembler.appliedStateVersion());
        assertTrue(assembler.isDisplayOpen());
    }

    @Test
    void staleWorldFrameAndLeadingNewWorldFrameAreBlocked() {
        LifeStatePageAssembler assembler = syncedAssembler();
        // Leading new-world frame arrives before the local onWorldChanged.
        assertFalse(assembler.onStatePage(page1(1L, 2L, 9L), 7_000L));
        assertEquals(2L, assembler.currentWorldTransitionGen());
        assertNull(assembler.activeWorldId());
        assertFalse(assembler.isDisplayOpen());
        // A->B->A: an old A frame (gen 1) with a higher version is still dropped.
        assertFalse(assembler.onStatePage(page1(1L, 1L, 99L), 7_100L));
        assertEquals(9L, assembler.observedLatestStateVersion());
        // Stale world notification (gen 1) must not reopen anything.
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertNull(assembler.activeWorldId());
        // Matching notification (same session/generation, world was unknown) is accepted.
        assembler.onWorldChanged(1L, WORLD_B, 2L);
        assertEquals(WORLD_B, assembler.activeWorldId());
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
    }

    @Test
    void syncedDuplicateSameVersionIsIgnoredNotResync() {
        LifeStatePageAssembler assembler = syncedAssembler();
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 8_000L));
        assertEquals(LifeStatePageAssembler.SyncState.SYNCED, assembler.syncState());
        assertTrue(assembler.isDisplayOpen());
        assertEquals(3L, assembler.appliedStateVersion());
    }

    @Test
    void timeoutFailsAssemblyAndKeepsLowerBound() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page1(1L, 1L, 5L), 1_000L));
        assertEquals(5L, assembler.assemblingStateVersion());
        assertFalse(assembler.checkTimeout(6_000L)); // exactly 5000ms: not yet
        assertTrue(assembler.checkTimeout(6_001L));
        assertEquals(-1L, assembler.assemblingStateVersion());
        assertEquals(5L, assembler.observedLatestStateVersion());
        assertEquals(5L, assembler.resyncMinStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        // An old v4 set can no longer sneak back in.
        assertFalse(assembler.onStatePage(page1(1L, 1L, 4L), 7_000L));
        assertFalse(assembler.onStatePage(page2(1L, 1L, 4L), 7_001L));
        assertEquals(-1L, assembler.appliedStateVersion());
        // Fresh v5 set recovers.
        assertFalse(assembler.onStatePage(page1(1L, 1L, 5L), 8_000L));
        assertTrue(assembler.onStatePage(page2(1L, 1L, 5L), 8_100L));
        assertEquals(5L, assembler.appliedStateVersion());
    }

    @Test
    void pageTimeoutDuringAssemblyFails() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 1_000L));
        assertFalse(assembler.onStatePage(page2(1L, 1L, 3L), 6_001L)); // 5001ms later
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertEquals(-1L, assembler.appliedStateVersion());
    }

    @Test
    void duplicatePageIdenticalIgnoredConflictingFails() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        byte[] raw1 = LifeWireCodecTest.goldenBytes(LifeWireCodecTest.GOLDEN_2A1_STATE_PAGE_1);
        assertFalse(assembler.onStatePage(raw1, 100L));
        assertFalse(assembler.onStatePage(raw1, 101L)); // identical resend: idempotent ignore
        assertEquals(3L, assembler.assemblingStateVersion());
        // A conflicting pageIndex=0 payload (sections swapped) pollutes the assembly.
        LifeWireCodec.StatePage golden = LifeWireCodecTest.goldenStatePage1();
        LifeWireCodec.StatePage swapped = new LifeWireCodec.StatePage(1L, 1L, 3L, 0, 2,
                java.util.List.of(golden.entries().get(1), golden.entries().get(0)));
        assertFalse(assembler.onStatePage(swapped, 102L));
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertEquals(-1L, assembler.assemblingStateVersion());
        assertEquals(3L, assembler.observedLatestStateVersion());
    }

    @Test
    void assemblingRawBytesAboveCapFailsAssembly() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        java.util.List<LifeWireCodec.MilestoneRow> rows = new java.util.ArrayList<>();
        for (int job = 0; job <= 6; job++) {
            for (int level : new int[] {10, 25, 40, 60, 80, 100}) {
                rows.add(new LifeWireCodec.MilestoneRow(job, level, 150_000L, 0));
            }
        }
        java.util.List<LifeWireCodec.SectionEntry> entries = new java.util.ArrayList<>();
        for (int i = 0; i < 32; i++) {
            entries.add(new LifeWireCodec.SectionEntry(5, new LifeWireCodec.MilestoneList(rows)));
        }
        // Each frame is ~16KB raw; the 17th page pushes the assembly over 262,144B.
        for (int page = 0; page <= 16; page++) {
            LifeWireCodec.StatePage message =
                    new LifeWireCodec.StatePage(1L, 1L, 9L, page, 32, entries);
            assertFalse(assembler.onStatePage(message, 1_000L + page));
        }
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertEquals(-1L, assembler.assemblingStateVersion());
        assertEquals(9L, assembler.observedLatestStateVersion());
        assertEquals(9L, assembler.resyncMinStateVersion());
        assertEquals(0, assembler.assemblingRawBytes());
    }

    @Test
    void missingRequiredSectionFailsAssembly() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        LifeWireCodec.StatePage golden = LifeWireCodecTest.goldenStatePage1();
        LifeWireCodec.StatePage onlyProfileAndSettings = new LifeWireCodec.StatePage(
                1L, 1L, 3L, 0, 1, golden.entries());
        assertFalse(assembler.onStatePage(onlyProfileAndSettings, 100L));
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertEquals(-1L, assembler.appliedStateVersion());
    }

    @Test
    void pageCountMismatchFailsAssembly() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 100L));
        LifeWireCodec.StatePage wrongCount = new LifeWireCodec.StatePage(1L, 1L, 3L, 1, 3,
                LifeWireCodecTest.goldenStatePage2().entries());
        assertFalse(assembler.onStatePage(wrongCount, 200L));
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertEquals(-1L, assembler.assemblingStateVersion());
    }

    @Test
    void actionResultRaisesLowerBoundAndClosesInput() {
        LifeStatePageAssembler assembler = syncedAssembler();
        LifeWireCodec.ActionResult result = new LifeWireCodec.ActionResult(1L, 1L, "req-9", 1, "OK", 7L, false, null);
        assertTrue(assembler.onActionResult(result));
        assertEquals(7L, assembler.observedLatestStateVersion());
        assertEquals(7L, assembler.resyncMinStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertFalse(assembler.isInputOpen());
        // v3 fragments are below the raised bound and are discarded.
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 9_000L));
        assertEquals(3L, assembler.appliedStateVersion()); // value retained, display closed
        assertFalse(assembler.isDisplayOpen());
    }

    @Test
    void actionResultDuringAssemblyOfSameVersionKeepsBufferButCloses() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 100L));
        LifeWireCodec.ActionResult result = new LifeWireCodec.ActionResult(1L, 1L, "req-9", 1, "OK", 3L, false, null);
        assertTrue(assembler.onActionResult(result));
        assertEquals(LifeStatePageAssembler.SyncState.RESYNC_REQUIRED, assembler.syncState());
        assertEquals(3L, assembler.assemblingStateVersion()); // buffer kept (>= latest)
        // Completing the same version still adopts through the final guard.
        assertTrue(assembler.onStatePage(page2(1L, 1L, 3L), 200L));
        assertEquals(LifeStatePageAssembler.SyncState.SYNCED, assembler.syncState());
    }

    @Test
    void actionResultNewerThanAssemblyDiscardsBuffer() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        assertFalse(assembler.onStatePage(page1(1L, 1L, 3L), 100L));
        LifeWireCodec.ActionResult result = new LifeWireCodec.ActionResult(1L, 1L, "req-9", 1, "OK", 4L, false, null);
        assertTrue(assembler.onActionResult(result));
        assertEquals(-1L, assembler.assemblingStateVersion());
        // The remaining v3 page is now a continuation-less stale fragment below the bound.
        assertFalse(assembler.onStatePage(page2(1L, 1L, 3L), 200L));
        assertEquals(-1L, assembler.appliedStateVersion());
    }

    @Test
    void actionResultSessionSwitchResetsObservedBound() {
        LifeStatePageAssembler assembler = syncedAssembler();
        LifeWireCodec.ActionResult result = new LifeWireCodec.ActionResult(2L, 1L, "req-1", 1, "OK", 0L, false, null);
        assertTrue(assembler.onActionResult(result));
        assertEquals(2L, assembler.currentSessionGen());
        assertNull(assembler.activeWorldId());
        assertEquals(0L, assembler.observedLatestStateVersion());
        assertEquals(0L, assembler.resyncMinStateVersion());
        assertFalse(assembler.isDisplayOpen());
    }

    @Test
    void consentFramesDoNotChangeAssemblyButRespectGates() {
        LifeStatePageAssembler assembler = syncedAssembler();
        LifeWireCodec.ConsentStatus status = LifeWireCodecTest.goldenConsentStatus();
        assertTrue(assembler.onConsentStatus(status));
        assertEquals(3L, assembler.appliedStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.SYNCED, assembler.syncState());
        LifeWireCodec.ConsentStatus staleWorld = new LifeWireCodec.ConsentStatus(1L, 0L, "con-1", 1L, 1L,
                status.casterUuid(), status.beneficiaryUuid(), 3, 2, 7, 1L, 2, 1_800_000_000_000L, 0L);
        // worldTransitionGen=0 is below current (1): codec would reject such a frame;
        // the assembler gate drops it regardless.
        assertFalse(assembler.onConsentStatus(staleWorld));
    }

    @Test
    void sections789AdoptedWhenPresent() {
        LifeStatePageAssembler assembler = new LifeStatePageAssembler();
        assembler.onWorldChanged(1L, WORLD_A, 1L);
        java.util.List<LifeWireCodec.SectionEntry> page1Entries = new java.util.ArrayList<>(page1(1L, 1L, 3L).entries());
        page1Entries.add(new LifeWireCodec.SectionEntry(7, LifeWireCodecTest.validMasteryList()));
        page1Entries.add(new LifeWireCodec.SectionEntry(8, LifeWireCodecTest.validTrialList()));
        page1Entries.add(new LifeWireCodec.SectionEntry(9, LifeWireCodecTest.validCodexList()));
        LifeWireCodec.StatePage withNew = new LifeWireCodec.StatePage(1L, 1L, 3L, 0, 2, page1Entries);
        assertFalse(assembler.onStatePage(withNew, 100L)); // fragment only
        assertTrue(assembler.onStatePage(page2(1L, 1L, 3L), 200L));
        assertEquals(3L, assembler.appliedStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.SYNCED, assembler.syncState());
        assertEquals(7, assembler.appliedSections().size());
    }

    @Test
    void sections789OmittedKeepsLegacyPageValid() {
        // Legacy full set (sections 1/2/3/6 only) must still validate and adopt unchanged.
        java.util.List<LifeWireCodec.SectionEntry> legacy = new java.util.ArrayList<>();
        legacy.addAll(LifeWireCodecTest.goldenStatePage1().entries());
        legacy.addAll(LifeWireCodecTest.goldenStatePage2().entries());
        assertTrue(LifeStatePageAssembler.validateAggregate(legacy));
    }

    @Test
    void duplicateNewSectionRejectedByAggregate() {
        java.util.List<LifeWireCodec.SectionEntry> entries = new java.util.ArrayList<>();
        entries.addAll(LifeWireCodecTest.goldenStatePage1().entries());
        entries.addAll(LifeWireCodecTest.goldenStatePage2().entries());
        entries.add(new LifeWireCodec.SectionEntry(7, LifeWireCodecTest.validMasteryList()));
        assertTrue(LifeStatePageAssembler.validateAggregate(entries));
        entries.add(new LifeWireCodec.SectionEntry(7, LifeWireCodecTest.validMasteryList()));
        assertFalse(LifeStatePageAssembler.validateAggregate(entries));
    }

    @Test
    void unknownSectionRejectedByAggregate() {
        java.util.List<LifeWireCodec.SectionEntry> entries = new java.util.ArrayList<>();
        entries.addAll(LifeWireCodecTest.goldenStatePage1().entries());
        entries.addAll(LifeWireCodecTest.goldenStatePage2().entries());
        entries.add(new LifeWireCodec.SectionEntry(10, LifeWireCodecTest.validCodexList()));
        assertFalse(LifeStatePageAssembler.validateAggregate(entries));
    }

    @Test
    void nonStatePageFrameRejectedWithoutStateChangeOrCast() {
        LifeStatePageAssembler assembler = syncedAssembler();
        byte[] frame = LifeWireCodec.encode(new LifeWireCodec.HudSnapshot(2L, 1L, 99L,
                java.util.List.of(), java.util.List.of(), false, null, java.util.List.of()));
        assertFalse(assembler.onStatePage(frame, 12_000L));
        assertEquals(1L, assembler.currentSessionGen());
        assertEquals(1L, assembler.currentWorldTransitionGen());
        assertEquals(WORLD_A, assembler.activeWorldId());
        assertEquals(3L, assembler.appliedStateVersion());
        assertEquals(LifeStatePageAssembler.SyncState.SYNCED, assembler.syncState());
        assertTrue(assembler.isDisplayOpen());
        assertEquals(4, assembler.appliedSections().size());
    }
}
