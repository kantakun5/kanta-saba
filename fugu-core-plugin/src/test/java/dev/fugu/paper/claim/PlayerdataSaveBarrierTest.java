package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PlayerdataSaveBarrierTest {
    @Test
    void requiresTheMtimeToAdvance() {
        assertTrue(PlayerdataSaveBarrier.advanced(1000L, 1001L));
        assertTrue(PlayerdataSaveBarrier.advanced(-1L, 1000L));
        assertFalse(PlayerdataSaveBarrier.advanced(1000L, 1000L));
    }

    @Test
    void unreadableMtimeFailsClosed() {
        assertFalse(PlayerdataSaveBarrier.advanced(1000L, -1L));
        assertFalse(PlayerdataSaveBarrier.advanced(-1L, -1L));
    }

    @Test
    void observedChangeDetectsSameMillisecondContentRewriteAndFailsClosedOnNoop(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp) throws Exception {
        java.nio.file.Path dat = temp.resolve("player.dat");
        assertFalse(PlayerdataSaveBarrier.observedChange(null, null));

        // First-save creation observed even when before snapshot was null.
        java.nio.file.Files.writeString(dat, "inventory-v1");
        var v1 = PlayerdataSaveBarrier.readSnapshot(dat);
        assertTrue(PlayerdataSaveBarrier.observedChange(null, v1));

        // Unchanged file fails closed.
        assertFalse(PlayerdataSaveBarrier.observedChange(v1, PlayerdataSaveBarrier.readSnapshot(dat)));

        // BUG-133: Rewrite same length with identical mtime -> SHA-256 change STILL observed!
        var fixedTime = java.nio.file.attribute.FileTime.from(v1.mtime());
        java.nio.file.Files.writeString(dat, "inventory-v2");
        java.nio.file.Files.setLastModifiedTime(dat, fixedTime);
        var v2 = PlayerdataSaveBarrier.readSnapshot(dat);
        assertTrue(PlayerdataSaveBarrier.observedChange(v1, v2));
    }
}
