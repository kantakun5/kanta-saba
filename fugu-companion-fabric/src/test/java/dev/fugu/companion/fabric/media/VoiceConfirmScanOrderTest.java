package dev.fugu.companion.fabric.media;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-296 L4: {@link VoiceMessages#scanConfirm} two-pass order — an own confirm
 * line anywhere in the scan range wins over any rejection line, entries
 * outside the range (behind the anchor) are invisible to both passes.
 * Per Dot addendum note 1, a confirm hit is only candidate identification;
 * production keeps UNKNOWN and must not treat it as definitive SENT.
 */
class VoiceConfirmScanOrderTest {
    private static final String ASSET = "123e4567-e89b-12d3-a456-426614174000";
    private static final String OTHER = "123e4567-e89b-12d3-a456-426614174001";
    private static final String REJECTION = "ボイス送信の間隔が短すぎます。しばらく待ってから再送してください";

    private static VoiceMessages.ConfirmEntry ownLine(String assetId) {
        return new VoiceMessages.ConfirmEntry("[ボイス] fugubot1 ▶ 0:02", "media voice show " + assetId);
    }

    private static VoiceMessages.ConfirmEntry rejection(String text) {
        return new VoiceMessages.ConfirmEntry(text, null);
    }

    private static VoiceMessages.ConfirmEntry plain() {
        return new VoiceMessages.ConfirmEntry("hello", null);
    }

    @Test
    void newerRejectionLosesToOlderOwnLineWithinRange() {
        // Newest-first: rejection is newer, own line is older, both in range.
        List<VoiceMessages.ConfirmEntry> history = List.of(rejection(REJECTION), plain(), ownLine(ASSET));
        VoiceMessages.ConfirmResult result =
                VoiceMessages.scanConfirm(history, history.size(), ASSET);
        assertTrue(result.confirmed(), "own line wins even when a rejection is newer");
        assertNull(result.rejectionText());
    }

    @Test
    void rejectionReturnedWhenNoOwnLineInRange() {
        List<VoiceMessages.ConfirmEntry> history = List.of(plain(), rejection(REJECTION), plain());
        VoiceMessages.ConfirmResult result =
                VoiceMessages.scanConfirm(history, history.size(), ASSET);
        assertFalse(result.confirmed());
        assertEquals(REJECTION, result.rejectionText());
    }

    @Test
    void newestRejectionWinsWhenSeveralRejections() {
        String older = "ボイスメッセージは無効です";
        List<VoiceMessages.ConfirmEntry> history = List.of(rejection(REJECTION), rejection(older));
        VoiceMessages.ConfirmResult result =
                VoiceMessages.scanConfirm(history, history.size(), ASSET);
        assertFalse(result.confirmed());
        assertEquals(REJECTION, result.rejectionText(), "pass 2 returns the newest rejection first");
    }

    @Test
    void entriesBehindTheAnchorAreInvisibleToBothPasses() {
        // Own line only behind the anchor: no confirmation.
        List<VoiceMessages.ConfirmEntry> oldOwnOnly = List.of(plain(), ownLine(ASSET));
        int anchorScan = VoiceMessages.confirmScanCount(oldOwnOnly.size(), 1);
        assertEquals(
                VoiceMessages.ConfirmResult.NONE,
                VoiceMessages.scanConfirm(oldOwnOnly, anchorScan, ASSET));
        // Rejection only behind the anchor: no rejection either.
        List<VoiceMessages.ConfirmEntry> oldRejectionOnly = List.of(plain(), rejection(REJECTION));
        assertEquals(
                VoiceMessages.ConfirmResult.NONE,
                VoiceMessages.scanConfirm(
                        oldRejectionOnly, VoiceMessages.confirmScanCount(oldRejectionOnly.size(), 1), ASSET));
        // Rejection in range, own line behind the anchor: rejection is reported,
        // the out-of-range own line must not flip the result to SENT.
        List<VoiceMessages.ConfirmEntry> mixed = List.of(rejection(REJECTION), ownLine(ASSET));
        VoiceMessages.ConfirmResult result =
                VoiceMessages.scanConfirm(mixed, VoiceMessages.confirmScanCount(mixed.size(), 1), ASSET);
        assertFalse(result.confirmed());
        assertEquals(REJECTION, result.rejectionText());
    }

    @Test
    void contradictoryLinePrefersOwnConfirm() {
        // One line carrying both a rejection phrase and our own confirm command:
        // pass 1 (own line) decides before pass 2 (rejection) ever runs.
        var contradictory =
                new VoiceMessages.ConfirmEntry(
                        "[ボイス] fugubot1 ▶ 0:02（" + REJECTION + "）", "media voice show " + ASSET);
        List<VoiceMessages.ConfirmEntry> history = List.of(contradictory);
        VoiceMessages.ConfirmResult result =
                VoiceMessages.scanConfirm(history, history.size(), ASSET);
        assertTrue(result.confirmed());
        assertNull(result.rejectionText());
    }

    @Test
    void assetIdMismatchNeverConfirms() {
        List<VoiceMessages.ConfirmEntry> history = List.of(ownLine(OTHER), plain());
        assertEquals(
                VoiceMessages.ConfirmResult.NONE,
                VoiceMessages.scanConfirm(history, history.size(), ASSET));
        // A different asset's line plus a rejection: rejection surfaces, no SENT.
        List<VoiceMessages.ConfirmEntry> withRejection = List.of(ownLine(OTHER), rejection(REJECTION));
        VoiceMessages.ConfirmResult result =
                VoiceMessages.scanConfirm(withRejection, withRejection.size(), ASSET);
        assertFalse(result.confirmed());
        assertEquals(REJECTION, result.rejectionText());
    }

    @Test
    void nullEmptyAndNonPositiveInputsYieldNone() {
        List<VoiceMessages.ConfirmEntry> history = List.of(ownLine(ASSET));
        assertEquals(VoiceMessages.ConfirmResult.NONE, VoiceMessages.scanConfirm(null, 3, ASSET));
        assertEquals(VoiceMessages.ConfirmResult.NONE, VoiceMessages.scanConfirm(List.of(), 3, ASSET));
        assertEquals(VoiceMessages.ConfirmResult.NONE, VoiceMessages.scanConfirm(history, 0, ASSET));
        assertEquals(VoiceMessages.ConfirmResult.NONE, VoiceMessages.scanConfirm(history, -1, ASSET));
        assertEquals(VoiceMessages.ConfirmResult.NONE, VoiceMessages.scanConfirm(history, 1, null));
    }

    @Test
    void nullAndBlankEntriesAreSkipped() {
        List<VoiceMessages.ConfirmEntry> history = new ArrayList<>();
        history.add(null);
        history.add(new VoiceMessages.ConfirmEntry(null, "media voice show " + ASSET));
        history.add(new VoiceMessages.ConfirmEntry("  ", null));
        history.add(ownLine(ASSET));
        VoiceMessages.ConfirmResult result =
                VoiceMessages.scanConfirm(history, history.size(), ASSET);
        assertTrue(result.confirmed());
        // Oversized scanCount is clamped to the history size.
        assertTrue(VoiceMessages.scanConfirm(history, 999, ASSET).confirmed());
    }
}
