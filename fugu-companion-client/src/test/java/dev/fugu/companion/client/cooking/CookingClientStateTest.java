package dev.fugu.companion.client.cooking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class CookingClientStateTest {

    private static CookingVisualData visual(String key, int revision) {
        return new CookingVisualData(
                key, revision, "ai", "uuid-1", "テスト料理", "", 24, 24, "plate", "#E6DFD3", "#B8AD9E", "", "");
    }

    private static CookingSnapshot snapshot(long generation) {
        return new CookingSnapshot(
                true, generation, CookingSnapshot.TAB_CLASSIC, "", CookingSnapshot.TONE_INFO,
                CookingSnapshot.PlayerState.EMPTY,
                CookingSnapshot.DailySpecial.EMPTY,
                CookingSnapshot.ClassicDex.EMPTY,
                CookingSnapshot.ChefJournal.EMPTY,
                CookingSnapshot.AiDex.EMPTY,
                CookingSnapshot.ChefConsult.EMPTY,
                CookingSnapshot.Studio.EMPTY,
                CookingSnapshot.Shop.EMPTY,
                CookingSnapshot.Settings.EMPTY);
    }

    @Test
    void tombstoneBlocksDelayedVisualDataAtOrBelowDeletedRevision() {
        CookingClientState state = new CookingClientState();
        assertTrue(state.applyVisualData(visual("ai:hash1", 1)));
        assertEquals(1, state.visual("ai:hash1").revision());

        assertTrue(state.applyVisualDelete(new CookingVisualDelete("ai:hash1", 2, "moderation")));
        assertNull(state.visual("ai:hash1"));
        assertEquals(2, state.deletedRevision("ai:hash1"));
        assertTrue(state.isDeleted("ai:hash1"));

        // Delayed redelivery of the deleted (or older) revision must never resurrect it.
        assertFalse(state.applyVisualData(visual("ai:hash1", 1)));
        assertFalse(state.applyVisualData(visual("ai:hash1", 2)));
        assertNull(state.visual("ai:hash1"));

        // A genuinely newer revision (re-creation) is accepted again.
        assertTrue(state.applyVisualData(visual("ai:hash1", 3)));
        assertEquals(3, state.visual("ai:hash1").revision());

        // Unknown keys are not tombstoned.
        assertEquals(-1, state.deletedRevision("ai:missing"));
        assertFalse(state.applyVisualData(null));
        assertFalse(state.applyVisualData(visual("  ", 1)));
        assertFalse(state.applyVisualDelete(null));
    }

    @Test
    void regeneratedVisualClearsTombstoneAndIsDeleted() {
        CookingClientState state = new CookingClientState();
        assertTrue(state.applyVisualData(visual("ai:regen", 1)));
        assertTrue(state.applyVisualDelete(new CookingVisualDelete("ai:regen", 2, "moderation")));
        assertTrue(state.isDeleted("ai:regen"));

        // Re-creation at a higher revision clears the tombstone instead of leaving it
        // permanently resident (which would block re-requests after an LRU eviction).
        assertTrue(state.applyVisualData(visual("ai:regen", 3)));
        assertFalse(state.isDeleted("ai:regen"));
        assertEquals(-1, state.deletedRevision("ai:regen"));
        assertEquals(3, state.visual("ai:regen").revision());
        assertFalse(state.isDeleted("ai:never-seen"));
        assertFalse(state.isDeleted(null));
    }

    @Test
    void staleVisualDeleteDoesNotPolluteTombstoneForNewerCachedVisual() {
        CookingClientState state = new CookingClientState();
        assertTrue(state.applyVisualData(visual("ai:stale-delete", 5)));

        // A delayed delete for an older revision must be rejected outright: it must not
        // record a tombstone that would block re-requests after LRU eviction.
        assertFalse(state.applyVisualDelete(new CookingVisualDelete("ai:stale-delete", 3, "moderation")));
        assertEquals(5, state.visual("ai:stale-delete").revision());
        assertEquals(-1, state.deletedRevision("ai:stale-delete"));
        assertFalse(state.isDeleted("ai:stale-delete"));

        // Evict the cached rev=5 copy through the LRU cap; without tombstone pollution
        // the key is still not deleted and can be re-acquired.
        for (int i = 0; i < CookingClientState.MAX_VISUAL_ENTRIES; i++) {
            assertTrue(state.applyVisualData(visual("ai:filler" + i, 1)));
        }
        assertNull(state.visual("ai:stale-delete"));
        assertFalse(state.isDeleted("ai:stale-delete"));
        assertEquals(-1, state.deletedRevision("ai:stale-delete"));
        assertTrue(state.applyVisualData(visual("ai:stale-delete", 5)));
        assertEquals(5, state.visual("ai:stale-delete").revision());
    }

    @Test
    void applyPacketBytesReportsStaleSnapshotAndVisualData() {
        CookingClientState state = new CookingClientState();

        CookingClientState.ApplyResult snap = state.applyPacketBytes(CookingProtocolCodec.encodeSnapshotS2C(snapshot(10L)));
        assertTrue(snap.accepted());
        assertEquals(10L, snap.activeSnapshot().generation());
        assertTrue(snap.packet() instanceof CookingProtocolCodec.SnapshotPacket);

        CookingClientState.ApplyResult staleSnap =
                state.applyPacketBytes(CookingProtocolCodec.encodeSnapshotS2C(snapshot(9L)));
        assertFalse(staleSnap.accepted(), "older-generation SNAPSHOT must be rejected");
        assertEquals(10L, staleSnap.activeSnapshot().generation(), "active snapshot stays at the latest");
        assertEquals(10L, state.snapshot().generation());
        // Backward-compatible onPacketBytes still surfaces the decoded packet itself.
        assertTrue(
                state.onPacketBytes(CookingProtocolCodec.encodeSnapshotS2C(snapshot(9L)))
                        instanceof CookingProtocolCodec.SnapshotPacket);

        CookingClientState.ApplyResult visual =
                state.applyPacketBytes(CookingProtocolCodec.encodeVisualDataS2C(visual("ai:wire", 5)));
        assertTrue(visual.accepted());
        assertEquals(10L, visual.activeSnapshot().generation());

        assertFalse(state.applyPacketBytes(CookingProtocolCodec.encodeVisualDataS2C(visual("ai:wire", 5))).accepted());
        assertFalse(state.applyPacketBytes(CookingProtocolCodec.encodeVisualDataS2C(visual("ai:wire", 4))).accepted());
        assertEquals(5, state.visual("ai:wire").revision());

        CookingClientState.ApplyResult deleted =
                state.applyPacketBytes(
                        CookingProtocolCodec.encodeVisualDeleteS2C(new CookingVisualDelete("ai:wire", 6, "moderation")));
        assertTrue(deleted.accepted());
        assertTrue(state.isDeleted("ai:wire"));
        // Duplicate/stale deletions change nothing further.
        assertFalse(
                state.applyPacketBytes(
                                CookingProtocolCodec.encodeVisualDeleteS2C(new CookingVisualDelete("ai:wire", 6, "moderation")))
                        .accepted());
        assertFalse(
                state.applyPacketBytes(
                                CookingProtocolCodec.encodeVisualDeleteS2C(new CookingVisualDelete("ai:wire", 5, "moderation")))
                        .accepted());
        // Tombstoned redelivery over the wire is rejected too.
        assertFalse(state.applyPacketBytes(CookingProtocolCodec.encodeVisualDataS2C(visual("ai:wire", 6))).accepted());
        assertTrue(state.applyPacketBytes(CookingProtocolCodec.encodeVisualDataS2C(visual("ai:wire", 7))).accepted());
        assertFalse(state.isDeleted("ai:wire"));
    }

    @Test
    void tombstoneMapCapsAt512Entries() {
        CookingClientState state = new CookingClientState();
        for (int i = 0; i < CookingClientState.MAX_DELETED_REVISIONS + 1; i++) {
            assertTrue(state.applyVisualDelete(new CookingVisualDelete("ai:gone" + i, 1, "moderation")));
        }
        assertEquals(512, CookingClientState.MAX_DELETED_REVISIONS);
        assertEquals(CookingClientState.MAX_DELETED_REVISIONS, state.deletedRevisions().size());
        assertEquals(-1, state.deletedRevision("ai:gone0"), "oldest tombstone is evicted past the cap");
        assertFalse(state.isDeleted("ai:gone0"));
        assertEquals(1, state.deletedRevision("ai:gone1"));
        assertTrue(state.isDeleted("ai:gone512"));
    }

    @Test
    void staleVisualRevisionsDoNotDowngradeCachedCopy() {
        CookingClientState state = new CookingClientState();
        assertTrue(state.applyVisualData(visual("ai:hash2", 5)));
        assertFalse(state.applyVisualData(visual("ai:hash2", 5)));
        assertFalse(state.applyVisualData(visual("ai:hash2", 4)));
        assertTrue(state.applyVisualData(visual("ai:hash2", 6)));
        assertEquals(6, state.visual("ai:hash2").revision());
    }

    @Test
    void lruCacheCapsAt256Entries() {
        CookingClientState state = new CookingClientState();
        for (int i = 0; i < 300; i++) {
            assertTrue(state.applyVisualData(visual("ai:key" + i, 1)));
        }
        assertEquals(CookingClientState.MAX_VISUAL_ENTRIES, state.visualCount());
        assertEquals(256, state.visualCount());
        assertNull(state.visual("ai:key0"));
        assertNull(state.visual("ai:key43"));
        // key44 is the oldest surviving entry (300 inserted - 256 retained).
        assertEquals(1, state.visual("ai:key44").revision());
        assertEquals(1, state.visual("ai:key299").revision());
    }

    @Test
    void clearResetsSnapshotVisualsAndTombstones() {
        CookingClientState state = new CookingClientState();
        state.applySnapshot(snapshot(9L));
        state.applyVisualData(visual("ai:hash3", 1));
        state.applyVisualDelete(new CookingVisualDelete("ai:hash3", 2, "x"));
        assertTrue(state.hasSnapshot());

        state.clear();
        assertFalse(state.hasSnapshot());
        assertEquals(CookingSnapshot.empty(), state.snapshot());
        assertEquals(0, state.visualCount());
        assertEquals(-1, state.deletedRevision("ai:hash3"));
        assertTrue(state.deletedRevisions().isEmpty());
        assertEquals(0L, state.revision());
        // After a full reset the tombstone no longer blocks redelivery.
        assertTrue(state.applyVisualData(visual("ai:hash3", 1)));
    }

    @Test
    void wireBytesDriveSnapshotVisualAndDelete() {
        CookingClientState state = new CookingClientState();
        CookingSnapshot snap = snapshot(3L);
        CookingProtocolCodec.S2cPacket first = state.onPacketBytes(CookingProtocolCodec.encodeSnapshotS2C(snap));
        assertEquals(snap, ((CookingProtocolCodec.SnapshotPacket) first).snapshot());
        assertEquals(snap, state.onSnapshotBytes(CookingProtocolCodec.encodeSnapshotS2C(snap)));

        state.onPacketBytes(CookingProtocolCodec.encodeVisualDataS2C(visual("ai:hash4", 1)));
        assertTrue(state.containsVisual("ai:hash4"));

        state.onPacketBytes(
                CookingProtocolCodec.encodeVisualDeleteS2C(new CookingVisualDelete("ai:hash4", 2, "op-delete")));
        assertFalse(state.containsVisual("ai:hash4"));

        // Delayed visual arriving after the delete over the wire is still blocked.
        state.onPacketBytes(CookingProtocolCodec.encodeVisualDataS2C(visual("ai:hash4", 1)));
        assertFalse(state.containsVisual("ai:hash4"));
        assertEquals(List.of(), state.visualKeys());
    }

    @Test
    void staleSnapshotGenerationIsIgnored() {
        CookingClientState state = new CookingClientState();
        state.applySnapshot(snapshot(10L));
        CookingSnapshot stale = snapshot(9L);
        CookingSnapshot result = state.applySnapshot(stale);
        assertEquals(10L, result.generation());
        assertEquals(10L, state.snapshot().generation());

        state.applySnapshot(snapshot(11L));
        assertEquals(11L, state.snapshot().generation());
    }
}
