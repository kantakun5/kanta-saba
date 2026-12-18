package dev.fugu.blocks.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ShortFenceGate: external-unconfirmed inclusion, ACTIVE-on-UNKNOWN, mutual exclusion (design 2.2.3). */
class ShortFenceGateTest {
    @TempDir
    Path tempDir;

    @Test
    void shortFenceExclusionAndAwaitingLifecycle() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");

            ShortFenceGate.Fence first = ShortFenceGate.acquireShortTerm(
                    c, "fence-1", "def:def1", "ORDER", "o1", "o1", "bnd-1", 0L);
            assertEquals(ShortFenceGate.STATE_ACTIVE, first.fenceState());
            assertTrue(ShortFenceGate.isBlocking(first, false));
            assertEquals(1L, ShortFenceGate.countBlockingShortTerm(c, "def:def1"));

            // Second acquire on same resource (even different owner) hits the partial unique index.
            assertThrows(SQLException.class, () -> ShortFenceGate.acquireShortTerm(
                    c, "fence-2", "def:def1", "DEF_LIFECYCLE", "del-1", null, "bnd-2", 0L));

            // Normal terminal: ACTIVE -> COMMITTED_AWAITING_ANCHOR still blocks and still excludes.
            ShortFenceGate.markCommittedAwaitingAnchor(c, "fence-1", "bnd-1");
            ShortFenceGate.Fence awaiting = ShortFenceGate.requireFence(c, "fence-1");
            assertEquals(ShortFenceGate.STATE_AWAITING, awaiting.fenceState());
            assertTrue(ShortFenceGate.isBlocking(awaiting, false), "unproven awaiting must block");
            assertFalse(ShortFenceGate.isBlocking(awaiting, true), "externally proved awaiting must not block");
            assertEquals(1L, ShortFenceGate.countBlockingShortTerm(c, "def:def1"));
            assertThrows(SQLException.class, () -> ShortFenceGate.acquireShortTerm(
                    c, "fence-3", "def:def1", "DEF_LIFECYCLE", "del-1", null, "bnd-3", 0L));

            // Release without external proof is refused and leaves the fence untouched.
            assertThrows(IllegalStateException.class,
                    () -> ShortFenceGate.releaseCommittedAwaitingAnchor(c, "fence-1", false));
            assertEquals(ShortFenceGate.STATE_AWAITING,
                    ShortFenceGate.requireFence(c, "fence-1").fenceState());

            // Proved release frees the resource for the next boundary's acquire.
            ShortFenceGate.releaseCommittedAwaitingAnchor(c, "fence-1", true);
            assertEquals(0L, ShortFenceGate.countBlockingShortTerm(c, "def:def1"));
            ShortFenceGate.acquireShortTerm(c, "fence-4", "def:def1", "DEF_LIFECYCLE", "del-1", null, "bnd-4", 0L);
            assertEquals(1L, ShortFenceGate.countBlockingShortTerm(c, "def:def1"));
        }
    }

    @Test
    void unknownOutcomesKeepActiveFence() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            ShortFenceGate.acquireShortTerm(
                    c, "fence-u", "drop:p1:1", "DROP", "p1", null, "drp:p1:1:a1", 0L);
            // UNKNOWN path: fence stays ACTIVE (assert helper passes, state unchanged).
            ShortFenceGate.Fence fence = ShortFenceGate.assertUnknownKeepsActive(c, "fence-u");
            assertEquals(ShortFenceGate.STATE_ACTIVE, fence.fenceState());
            // UNKNOWN can never be released as awaiting, nor via the awaiting transition guard misused:
            assertThrows(IllegalStateException.class,
                    () -> ShortFenceGate.releaseCommittedAwaitingAnchor(c, "fence-u", true));
            assertEquals(ShortFenceGate.STATE_ACTIVE,
                    ShortFenceGate.requireFence(c, "fence-u").fenceState());
            assertTrue(ShortFenceGate.isBlocking(fence, true), "ACTIVE blocks even with external proof flag");

            // If a buggy path moved the fence to AWAITING, the UNKNOWN assert must trip.
            ShortFenceGate.acquireShortTerm(
                    c, "fence-u2", "brk:p1:1", "BREAK_SCRIPT", "p1", null, "brk-vm:p1:1:a1", 0L);
            ShortFenceGate.markCommittedAwaitingAnchor(c, "fence-u2", "brk-vm:p1:1:a1");
            assertThrows(IllegalStateException.class,
                    () -> ShortFenceGate.assertUnknownKeepsActive(c, "fence-u2"));
        }
    }

    @Test
    void longTermFenceLifecycle() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            ShortFenceGate.acquireLongTerm(c, "long-1", "order:o1", "ORDER", "o1", "o1", "pay:o1:0:a1", 0L);
            // Same owner+resource long fence excluded while ACTIVE.
            assertThrows(SQLException.class, () -> ShortFenceGate.acquireLongTerm(
                    c, "long-2", "order:o1", "ORDER", "o1", "o1", "pay:o1:1:a2", 1L));
            // Long fences never move to COMMITTED_AWAITING_ANCHOR (DDL CHECK + gate guard).
            assertThrows(IllegalStateException.class,
                    () -> ShortFenceGate.markCommittedAwaitingAnchor(c, "long-1", "pay:o1:0:a1"));
            ShortFenceGate.releaseLongTerm(c, "long-1");
            assertEquals(ShortFenceGate.STATE_RELEASED, ShortFenceGate.requireFence(c, "long-1").fenceState());
            // ORDER owner must carry order_id == owner_id.
            assertThrows(IllegalArgumentException.class, () -> ShortFenceGate.acquireShortTerm(
                    c, "bad-1", "order:o9", "ORDER", "o9", null, "b9", 0L));
            assertThrows(IllegalArgumentException.class, () -> ShortFenceGate.acquireShortTerm(
                    c, "bad-2", "def:def1", "DEF_LIFECYCLE", "del-9", "o1", "b10", 0L));
        }
    }

    @Test
    void logicalDeleteSixConditions() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            ShortFenceGate.acquireShortTerm(c, "del-fence", "def:def1", "DEF_LIFECYCLE", "del-op-1", null,
                    "del:def1:0:a1", 0L);

            // Clean def + only own fence + matching revision -> allowed.
            ShortFenceGate.LogicalDeleteCheck clean = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:0:a1", 0L);
            assertTrue(clean.allowed(), clean.toString());
            assertEquals(1L, clean.ownDefFenceCount());
            assertEquals(0L, clean.foreignDefFenceCount());

            // Nonterminal order blocks condition 1.
            BlocksDbTestSupport.insertQuoteAndOrder(c, "q1", "o1", "def1");
            ShortFenceGate.LogicalDeleteCheck blocked = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:0:a1", 0L);
            assertFalse(blocked.condition1NoNonterminalOrders());
            assertFalse(blocked.allowed());

            // Wrong expected revision blocks condition 6 even after orders finish.
            BlocksDbTestSupport.exec(c,
                    "UPDATE block_orders SET order_status = 'DELIVERED' WHERE order_id = 'o1'");
            ShortFenceGate.LogicalDeleteCheck wrongRev = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:0:a1", 99L);
            assertTrue(wrongRev.condition1NoNonterminalOrders());
            assertFalse(wrongRev.condition6FenceExclusivityAndRevision());
            assertFalse(wrongRev.revisionMatches());
            assertFalse(wrongRev.allowed());

            // A foreign ACTIVE long-term fence on the def blocks condition 6.
            ShortFenceGate.acquireLongTerm(c, "long-def", "def:def1", "ORDER", "o1", "o1", "pay:o1", 0L);
            ShortFenceGate.LogicalDeleteCheck foreign = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:0:a1", 0L);
            assertTrue(foreign.foreignDefFenceCount() >= 1L, foreign.toString());
            assertFalse(foreign.condition6FenceExclusivityAndRevision());
        }
    }

    @Test
    void logicalDeleteBlockedByUnresolvedBreakAndPlacementFence() throws Exception {
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            ShortFenceGate.acquireShortTerm(c, "del-fence", "def:def1", "DEF_LIFECYCLE", "del-op-1", null,
                    "del:def1:0:a1", 0L);
            BlocksDbTestSupport.insertIntent(c, "i1", "b1", "BREAK");
            BlocksDbTestSupport.exec(c, "INSERT INTO drop_ledger VALUES ('i1', NULL, 'p1', 1, 'def1', '{}', 'SKIP')");
            BlocksDbTestSupport.exec(c, "INSERT INTO break_script_audit VALUES"
                    + " ('i1', 'brk-close:p1:1:a1', 'p1', 1, 'def1', 1, 'ACTIVE', ?, 0, 0, 0, ?, 'tok', 'OBSERVED',"
                    + " 'UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY', 'r', 100)",
                    BlocksDbTestSupport.WORLD1, BlocksDbTestSupport.UUID1);
            ShortFenceGate.LogicalDeleteCheck check = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:0:a1", null);
            assertFalse(check.condition5NoUnresolvedBreakScripts(),
                    "UNKNOWN_PARTIAL break audit must block deletion (R04)");
            assertFalse(check.allowed());

            // Related placement fence (drop:p1:1 ACTIVE) also counts against condition 6.
            ShortFenceGate.acquireShortTerm(c, "drop-fence", "drop:p1:1", "DROP", "p1", null, "drp:p1:1:a1", 0L);
            ShortFenceGate.LogicalDeleteCheck check2 = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:0:a1", null);
            assertTrue(check2.relatedPlacementFenceCount() >= 1L, check2.toString());
            assertFalse(check2.condition6FenceExclusivityAndRevision());
        }
    }

    @Test
    void logicalDeleteIgnoresReleasedBreakFences() throws Exception {
        // Regression (P1-1): countPlacementFences SQL AND/OR precedence. A RELEASED
        // brk:/brk-reconcile: fence must NOT count; only ACTIVE /
        // COMMITTED_AWAITING_ANCHOR fences on the def's placements block.
        try (BlocksDatabase db = BlocksDbTestSupport.openFresh(tempDir)) {
            Connection c = db.connection();
            BlocksDbTestSupport.insertTexture(c, BlocksDbTestSupport.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
            BlocksDbTestSupport.insertBlockDef(c, "def1");
            ShortFenceGate.acquireShortTerm(c, "del-fence", "def:def1", "DEF_LIFECYCLE", "del-op-1", null,
                    "del:def1:0:a1", 0L);
            BlocksDbTestSupport.insertIntent(c, "i2", "b2", "BREAK");
            // SKIP drop row only (terminal, does not block condition 4 by itself).
            BlocksDbTestSupport.exec(c, "INSERT INTO drop_ledger VALUES ('i2', NULL, 'p9', 1, 'def1', '{}', 'SKIP')");

            // brk: fence moved ACTIVE -> COMMITTED_AWAITING_ANCHOR -> RELEASED.
            ShortFenceGate.acquireShortTerm(c, "brk-fence", "brk:p9:1", "BREAK_SCRIPT", "p9", null, "brk-vm:p9:1:a1", 0L);
            ShortFenceGate.acquireShortTerm(c, "brk-rec-fence", "brk-reconcile:p9:1", "BREAK_SCRIPT", "p9", null,
                    "brk-rec:p9:1:a1", 0L);
            ShortFenceGate.LogicalDeleteCheck blockedWhileActive =
                    ShortFenceGate.checkLogicalDeleteSixConditions(c, "def1", "del-op-1", "del:def1:0:a1", null);
            assertTrue(blockedWhileActive.relatedPlacementFenceCount() >= 1L,
                    "ACTIVE brk fences must block: " + blockedWhileActive);
            assertFalse(blockedWhileActive.allowed());

            ShortFenceGate.markCommittedAwaitingAnchor(c, "brk-fence", "brk-vm:p9:1:a1");
            ShortFenceGate.markCommittedAwaitingAnchor(c, "brk-rec-fence", "brk-rec:p9:1:a1");
            ShortFenceGate.releaseCommittedAwaitingAnchor(c, "brk-fence", true);
            ShortFenceGate.releaseCommittedAwaitingAnchor(c, "brk-rec-fence", true);
            ShortFenceGate.LogicalDeleteCheck released = ShortFenceGate.checkLogicalDeleteSixConditions(
                    c, "def1", "del-op-1", "del:def1:0:a1", null);
            assertEquals(0L, released.relatedPlacementFenceCount(),
                    "RELEASED brk/brk-reconcile fences must not count: " + released);
            assertTrue(released.allowed(), "def must be logically deletable after brk fence release: " + released);
        }
    }
}
