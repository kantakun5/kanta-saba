package dev.fugu.companion.fabric.client.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.fabric.client.gacha.GachaNetworking.SelectSendResult;
import dev.fugu.companion.fabric.client.gacha.GachaNetworking.SendResult;
import org.junit.jupiter.api.Test;

/**
 * B-279 B-6 / C-03: {@link SendResult} is pure logic (success check + Japanese failure
 * wording for the notice strip), so it is pinned here without any Minecraft runtime state.
 * The screen sounds only on {@code isOk()} and shows {@code noticeJa()} otherwise. Fix-5
 * adds the {@link SelectSendResult} record contract and the pure deferred-open drain match
 * ({@code GachaNetworking.pendingOpenSnapshotMatches}).
 */
class GachaSendResultTest {

    @Test
    void okIsTheOnlySuccessAndHasNoNotice() {
        assertTrue(SendResult.OK.isOk());
        assertEquals("", SendResult.OK.noticeJa());
    }

    @Test
    void everyFailureIsNotOkWithItsJapaneseNotice() {
        assertFalse(SendResult.NOT_ACTIONABLE.isOk());
        assertEquals("応答待ちです", SendResult.NOT_ACTIONABLE.noticeJa());

        assertFalse(SendResult.LOCKED.isOk());
        assertEquals("応答待ちです（処理中）", SendResult.LOCKED.noticeJa());

        assertFalse(SendResult.INVALID.isOk());
        assertEquals("操作できません", SendResult.INVALID.noticeJa());

        assertFalse(SendResult.ERROR.isOk());
        assertEquals("送信に失敗しました", SendResult.ERROR.noticeJa());
    }

    @Test
    void sendResultEnumHasExactlyFiveValues() {
        assertEquals(5, SendResult.values().length);
    }

    // ---- Fix-5 B-1: SelectSendResult record contract ----

    @Test
    void selectSendResultCarriesResultAndRequestId() {
        SelectSendResult ok = new SelectSendResult(SendResult.OK, "req-1");
        assertEquals(SendResult.OK, ok.result());
        assertTrue(ok.result().isOk());
        assertEquals("req-1", ok.requestId());

        SelectSendResult notActionable = new SelectSendResult(SendResult.NOT_ACTIONABLE, "");
        assertFalse(notActionable.result().isOk());
        assertEquals("", notActionable.requestId());
    }

    @Test
    void selectSendResultNormalizesNulls() {
        SelectSendResult nullId = new SelectSendResult(SendResult.INVALID, null);
        assertEquals("", nullId.requestId());
        SelectSendResult nullResult = new SelectSendResult(null, "req-1");
        assertEquals(SendResult.ERROR, nullResult.result());
        assertFalse(nullResult.result().isOk());
    }

    // ---- Fix-5 B-5: deferred open drained only for the exact pending snapshot ----

    @Test
    void pendingOpenMatchesOnlyExactLatestSnapshot() {
        // Pending triple (epoch 7, gen 3, seq 42) vs the identical current snapshot.
        assertTrue(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 42L, true, true));
        // Older or newer current snapshots are not the retained one: latest only.
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 41L, true, true));
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 43L, true, true));
    }

    @Test
    void pendingOpenRejectsClosedUnsetAndMismatchedSnapshots() {
        // No pending open at all.
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        false, 7L, 3L, 42L, 7L, 3L, 42L, true, true));
        // Current snapshot no longer requests an open (open=false discards the pending).
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 42L, false, true));
        // Epoch / generation / seq mismatches (stale or foreign pending).
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 8L, 3L, 42L, true, true));
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 4L, 42L, true, true));
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 99L, true, true));
        // Not actionable (still establishing / disconnected): never drain.
        // Fix-5 B-5 (patrol): this pure helper returning false for non-actionable does NOT
        // mean the tick drain discards the pending open. The tick drain checks
        // isActionable() before this helper and retains the pending open for the next tick
        // while non-actionable; discard happens only on epoch/gen/seq mismatch, open=false,
        // or disconnect.
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 42L, true, false));
    }

    @Test
    void pendingOpenExactTripleSurvivesNonActionableTickUntilActionable() {
        // Same exact triple: non-actionable tick must not drain (and, per the tick drain,
        // retains the pending open instead of discarding it as a mismatch)...
        assertFalse(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 42L, true, false));
        // ...so once actionable again the identical retained triple drains. Only a real
        // epoch/gen/seq mismatch or open=false (asserted above) discards the pending open.
        assertTrue(
                GachaNetworking.pendingOpenSnapshotMatches(
                        true, 7L, 3L, 42L, 7L, 3L, 42L, true, true));
    }
}
