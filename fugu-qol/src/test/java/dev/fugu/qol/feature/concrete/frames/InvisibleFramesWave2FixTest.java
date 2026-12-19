package dev.fugu.qol.feature.concrete.frames;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolDatabase;
import dev.fugu.qol.feature.concrete.ConcreteMixerPorts;
import dev.fugu.qol.recovery.ApplyStartedRegistry;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * B-243a Wave 2 final-fix evidence for Q-11: login-session predicates, bounded/TTL-managed
 * hanging-break tracking (no leak), and ApplyStartedRegistry mark/clear (failure residue)
 * through the listener helpers.
 */
class InvisibleFramesWave2FixTest {

    @TempDir Path tempDir;

    private final List<QolDatabase> openDbs = new ArrayList<>();

    @AfterEach
    void closeDbs() {
        for (QolDatabase db : openDbs) {
            try {
                db.onDisable(false);
            } catch (Throwable ignored) {
                // best effort cleanup for the temp-dir deletion
            }
        }
        openDbs.clear();
    }

    private InvisibleFramesListener newListener(
            String dbName, java.util.function.Function<UUID, UUID> sessionSupplier, ApplyStartedRegistry registry)
            throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve(dbName));
        db.open();
        openDbs.add(db);
        return new InvisibleFramesListener(
                null,
                new InvisibleFramesStore(db),
                ConcreteMixerPorts.Ports.failClosed(),
                () -> false,
                () -> false,
                () -> false,
                InvisibleFramesListener.FrameDatVerificationPort.FAIL_CLOSED,
                () -> false,
                () -> 1L,
                sessionSupplier,
                registry);
    }

    @Test
    void sessionBindingRequiresPresentEqualSessionIds() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertTrue(InvisibleFramesListener.sessionMatches(a, a));
        assertFalse(InvisibleFramesListener.sessionMatches(a, b));
        assertFalse(InvisibleFramesListener.sessionMatches(null, a));
        assertFalse(InvisibleFramesListener.sessionMatches(a, null));
        assertFalse(InvisibleFramesListener.sessionMatches(null, null));
    }

    @Test
    void sessionSupplierIsPlumbedAndNullSafe() throws Exception {
        UUID session = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        var listener = newListener("sess.db", id -> session, null);
        assertEquals(session, listener.currentSessionId(player));
        assertNull(listener.currentSessionId(null));
        var unbound = newListener("sess2.db", null, null);
        assertNull(unbound.currentSessionId(player), "no supplier must fail closed (null session)");
    }

    @Test
    void hangingBreakObservationsExpireByTtlAndAreConsumedOnce() throws Exception {
        var listener = newListener("hang.db", id -> id, null);
        UUID frame = UUID.randomUUID();
        listener.noteHangingBreak(frame, 100L);
        assertEquals(1, listener.hangingBreakFrameCount());
        assertTrue(listener.consumeHangingBreak(frame, 150L), "within TTL is live");
        assertEquals(0, listener.hangingBreakFrameCount(), "consume removes the entry");
        assertFalse(listener.consumeHangingBreak(frame, 151L), "second consume finds nothing");

        listener.noteHangingBreak(frame, 100L);
        assertFalse(listener.consumeHangingBreak(frame, 100L + InvisibleFramesListener.HANGING_BREAK_TTL_TICKS + 1),
                "past TTL is expired, never live");
        assertEquals(0, listener.hangingBreakFrameCount());
    }

    @Test
    void hangingBreakPruneDropsStaleEntriesAndCapBoundsGrowth() throws Exception {
        var listener = newListener("hang2.db", id -> id, null);
        UUID stale = UUID.randomUUID();
        listener.noteHangingBreak(stale, 0L);
        listener.pruneHangingBreakFrames(10_000L);
        assertEquals(0, listener.hangingBreakFrameCount(), "unconsumed stale entries must not leak");

        int overflow = InvisibleFramesListener.MAX_HANGING_BREAK_FRAMES + 37;
        for (int i = 0; i < overflow; i++) {
            listener.noteHangingBreak(UUID.randomUUID(), 5_000L + i);
        }
        assertTrue(
                listener.hangingBreakFrameCount() <= InvisibleFramesListener.MAX_HANGING_BREAK_FRAMES,
                "tracking must stay bounded, was " + listener.hangingBreakFrameCount());
    }

    @Test
    void registryMarksApplyStartedAndClearsOnlyAfterDurableSuccess() throws Exception {
        var registry = new ApplyStartedRegistry();
        var listener = newListener("reg.db", id -> UUID.randomUUID(), registry);
        listener.beginApply("op-durable");
        assertTrue(registry.hasApplyStarted("op-durable"));
        listener.completeApplyDurable("op-durable");
        assertFalse(registry.hasApplyStarted("op-durable"), "durable success clears the mark");
        listener.beginApply("op-failed");
        assertTrue(registry.hasApplyStarted("op-failed"), "failed apply must keep its mark");
        assertEquals(Set.of("op-failed"), registry.snapshot());
    }

    @Test
    void registrySetterWiringIsNullSafe() throws Exception {
        var listener = newListener("reg2.db", null, null);
        listener.beginApply("op-x");
        listener.completeApplyDurable("op-x");
        var registry = new ApplyStartedRegistry();
        listener.setApplyStartedRegistry(registry);
        listener.beginApply("op-y");
        assertTrue(registry.hasApplyStarted("op-y"));
    }
}
