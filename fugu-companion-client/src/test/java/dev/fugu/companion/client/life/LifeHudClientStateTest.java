package dev.fugu.companion.client.life;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.life.LifeHudClientState.ClearReason;
import dev.fugu.companion.client.life.LifeHudClientState.CooldownView;
import dev.fugu.companion.client.life.LifeHudClientState.FloatView;
import dev.fugu.companion.client.life.LifeHudClientState.MainJobView;
import dev.fugu.companion.client.life.LifeHudClientState.PinnedQuestView;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LifeHudClientStateTest {
    private static LifeHudClientState snapshotAt(long now) {
        LifeHudClientState state = new LifeHudClientState();
        state.applySnapshot(
                List.of(MainJobView.of(0, 10, 100, 475), MainJobView.of(2, 25, 0, 800)),
                List.of(CooldownView.of(0, 1, 15_000, 45_000)),
                PinnedQuestView.of(1, 3, 10, 0),
                List.of(FloatView.of(2, 0, 20L)),
                now);
        return state;
    }

    @Test
    void snapshotHoldsAllFieldsAndOpensHud() {
        LifeHudClientState state = snapshotAt(1_000L);
        assertTrue(state.isActive(1_000L));
        assertFalse(state.shouldShowLegacyChip(1_000L));
        assertTrue(state.isSnapshotPresent());
        assertEquals(1_000L, state.snapshotReceivedMonoMs());
        assertEquals(2, state.mains().size());
        assertEquals("採掘師", state.mains().get(0).jobName());
        assertEquals(100.0 / 475.0, state.mains().get(0).xpFraction(), 1e-9);
        assertTrue(state.mainByJob(2).isPresent());
        assertEquals(1_000L, state.cooldown(0, 1).orElseThrow().receivedMonoMs());
        assertTrue(state.pinnedQuest().isPresent());
        assertEquals(3, state.pinnedQuest().orElseThrow().progress());
        assertEquals(1, state.floats().size());
        assertEquals(1_000L, state.floats().get(0).receivedMonoMs());

        // Same job across different fields is normal (§3.6.4 cross-field rule).
        assertEquals("漁師", state.mains().get(1).jobName());
    }

    @Test
    void deltaAppliesMainsCooldownPinnedAndFloatsTogether() {
        LifeHudClientState state = snapshotAt(1_000L);
        state.applyDelta(
                List.of(MainJobView.of(2, 26, 10, 900)),
                List.of(
                        CooldownView.of(0, 1, 0, 0),
                        CooldownView.of(2, 1, 5_000, 30_000)),
                true,
                PinnedQuestView.of(1, 10, 10, 1),
                List.of(FloatView.of(1, 2, 2_500L)),
                2_000L);

        assertEquals(1, state.mains().size());
        assertEquals(26, state.mains().get(0).level());
        assertTrue(state.cooldown(0, 1).isEmpty(), "(0,0) cooldown op deletes");
        assertTrue(state.cooldown(2, 1).isPresent());
        assertEquals(2_000L, state.cooldown(2, 1).orElseThrow().receivedMonoMs());
        assertTrue(state.pinnedQuest().orElseThrow().isComplete());
        assertEquals(2, state.floats().size(), "snapshot float kept, delta float appended");
        assertEquals(2_500L, state.floats().get(1).amountMinorOrXp());
        assertEquals(2_000L, state.snapshotReceivedMonoMs());

        // updatePinned=false leaves the pin untouched; null mains leave mains untouched.
        state.applyDelta(null, null, false, null, null, 3_000L);
        assertEquals(26, state.mains().get(0).level());
        assertTrue(state.pinnedQuest().isPresent());

        // Pinned deletion via explicit flag with null value.
        state.applyDelta(null, null, true, null, null, 4_000L);
        assertTrue(state.pinnedQuest().isEmpty());
    }

    @Test
    void cooldownCountsDownFromReceiveTime() {
        LifeHudClientState state = snapshotAt(1_000L);
        CooldownView cd = state.cooldown(0, 1).orElseThrow();
        assertEquals(15_000, cd.remainingAt(1_000L));
        assertEquals(12_000, cd.remainingAt(4_000L));
        assertEquals(12, cd.remainingSecondsAt(4_000L));
        assertFalse(cd.isReadyAt(15_999L));
        assertTrue(cd.isReadyAt(16_000L));
        assertEquals(0, cd.remainingSecondsAt(16_000L));
        assertEquals(1.0 - 15_000.0 / 45_000.0, cd.progressAt(1_000L), 1e-9);
        assertEquals(1.0, cd.progressAt(46_000L));
    }

    @Test
    void floatsAreFifoCappedAtEight() {
        LifeHudClientState state = new LifeHudClientState();
        state.applySnapshot(List.of(), List.of(), null, List.of(), 0L);
        for (int i = 1; i <= 10; i++) {
            state.appendFloats(List.of(FloatView.of(2, 0, (long) i)), 100L * i);
        }
        assertEquals(LifeHudClientState.MAX_FLOATS, state.floats().size());
        assertEquals(3L, state.floats().get(0).amountMinorOrXp(), "oldest two dropped FIFO");
        assertEquals(10L, state.floats().get(7).amountMinorOrXp());
    }

    @Test
    void floatsExpireAfterDisplayTtl() {
        LifeHudClientState state = snapshotAt(1_000L);
        assertEquals(1, state.visibleFloats(1_000L + LifeHudClientState.DEFAULT_FLOAT_TTL_MS - 1).size());
        assertTrue(
                state.visibleFloats(1_000L + LifeHudClientState.DEFAULT_FLOAT_TTL_MS).isEmpty(),
                "float gone at TTL boundary");
        assertTrue(state.floats().isEmpty(), "expired floats are pruned");
        assertTrue(state.isActive(1_000L + LifeHudClientState.DEFAULT_FLOAT_TTL_MS),
                "float expiry does not close the snapshot");
    }

    @Test
    void snapshotTtlExpiryClearsWhenEnabledAndNeverByDefault() {
        LifeHudClientState expiring = new LifeHudClientState(10_000L, 3_000L);
        expiring.applySnapshot(
                List.of(MainJobView.of(0, 10, 100, 475)), List.of(), null, List.of(), 5_000L);
        assertTrue(expiring.isActive(14_999L));
        assertFalse(expiring.checkTimeout(14_999L));
        assertTrue(expiring.checkTimeout(15_000L), "expires at received + ttl");
        assertFalse(expiring.isActive(15_000L));
        assertTrue(expiring.mains().isEmpty());
        assertEquals(ClearReason.EXPIRED, expiring.lastClearReason().orElseThrow());

        LifeHudClientState forever = snapshotAt(0L);
        assertTrue(forever.isActive(999_999_999L), "default state has no time-based expiry");
    }

    @Test
    void clearClosesHudAndRestoresLegacyChipUntilNextSnapshot() {
        LifeHudClientState state = snapshotAt(1_000L);
        state.applyClearWire(3);
        assertEquals(ClearReason.MODE_COMBAT, state.lastClearReason().orElseThrow());
        assertFalse(state.isActive(2_000L));
        assertTrue(state.shouldShowLegacyChip(2_000L));
        assertTrue(state.mains().isEmpty());
        assertTrue(state.cooldowns().isEmpty());
        assertTrue(state.pinnedQuest().isEmpty());
        assertTrue(state.floats().isEmpty());

        // Delta/append before a fresh snapshot are ignored.
        state.appendFloats(List.of(FloatView.of(2, 0, 99L)), 3_000L);
        state.setPinnedQuest(PinnedQuestView.of(0, 1, 5, 0));
        assertTrue(state.floats().isEmpty());
        assertTrue(state.pinnedQuest().isEmpty());

        state.applySnapshot(List.of(MainJobView.of(1, 3, 0, 200)), List.of(), null, List.of(), 4_000L);
        assertTrue(state.isActive(4_000L));
        assertTrue(state.lastClearReason().isEmpty());

        state.clear();
        assertFalse(state.isActive(5_000L));
        assertTrue(state.shouldShowLegacyChip(5_000L));
    }

    @Test
    void snapshotReplacesPreviousCooldownsAndPin() {
        LifeHudClientState state = snapshotAt(1_000L);
        state.applySnapshot(
                List.of(MainJobView.of(5, 40, 0, 1_500)),
                List.of(CooldownView.of(5, 2, 1_000, 20_000)),
                null,
                List.of(),
                2_000L);
        assertEquals(1, state.mains().size());
        assertTrue(state.cooldown(0, 1).isEmpty(), "old cooldown replaced by snapshot");
        assertTrue(state.cooldown(5, 2).isPresent());
        assertTrue(state.pinnedQuest().isEmpty(), "pin cleared when snapshot has none");
        assertEquals(2_000L, state.snapshotReceivedMonoMs());
    }

    @Test
    void deltaCooldownsStayWithinCapAndValidJobRange() {
        LifeHudClientState state = snapshotAt(1_000L);
        List<CooldownView> ops = new ArrayList<>();
        for (int jobId = 0; jobId <= 9; jobId++) {
            for (int slot = 1; slot <= 2; slot++) {
                ops.add(CooldownView.of(jobId, slot, 1_000, 5_000));
            }
        }
        // 20 distinct keys in (plus the snapshot's), exceeding the 14-entry cap.
        state.applyDelta(null, ops, false, null, null, 2_000L);
        assertEquals(
                LifeHudClientState.MAX_COOLDOWNS,
                state.cooldowns().size(),
                "delta must never hold more than MAX_COOLDOWNS entries");
        for (var key : state.cooldowns().keySet()) {
            assertTrue(key.jobId() >= 0 && key.jobId() <= 6, "jobId out of range: " + key);
            assertTrue(key.slot() >= 1 && key.slot() <= 2, "slot out of range: " + key);
        }
        assertTrue(state.cooldown(9, 1).isEmpty(), "invalid jobId must be dropped");
        assertTrue(state.cooldown(6, 2).isPresent(), "valid boundary key kept");

        // Further invalid deltas still cannot grow the map past the cap.
        state.applyDelta(
                null,
                List.of(CooldownView.of(7, 1, 1_000, 5_000), CooldownView.of(8, 2, 1_000, 5_000)),
                false,
                null,
                null,
                3_000L);
        assertEquals(LifeHudClientState.MAX_COOLDOWNS, state.cooldowns().size());

        // The snapshot path shares the same bound enforcement.
        LifeHudClientState snapped = new LifeHudClientState();
        snapped.applySnapshot(List.of(), ops, null, List.of(), 100L);
        assertEquals(LifeHudClientState.MAX_COOLDOWNS, snapped.cooldowns().size());
        assertTrue(snapped.cooldowns().keySet().stream().allMatch(k -> k.jobId() <= 6));
    }

    @Test
    void clearReasonWireMappingMatchesSpec() {
        assertEquals(ClearReason.DISCONNECT, ClearReason.fromWire(1));
        assertEquals(ClearReason.WORLD_CHANGE, ClearReason.fromWire(2));
        assertEquals(ClearReason.MODE_COMBAT, ClearReason.fromWire(3));
        assertEquals(ClearReason.EXPIRED, ClearReason.fromWire(4));
        assertEquals(ClearReason.UNKNOWN, ClearReason.fromWire(9));
        assertEquals(
                LifeHudClientState.FloatKind.COIN_MINOR,
                LifeHudClientState.FloatKind.fromWire(1));
        assertEquals(
                LifeHudClientState.FloatKind.LEVEL_UP,
                LifeHudClientState.FloatKind.fromWire(3));
    }
}
