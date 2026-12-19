package dev.fugu.qol.feature.concrete.frames;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.qol.QolDatabase;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InvisibleFrameLogicTest {

    @TempDir Path tempDir;

    private static InvisibleFrameLogic.ToggleInput input(
            boolean sneaking, boolean mainHand, String held, boolean managed, boolean unbreakable,
            boolean hasItem, boolean visible) {
        return new InvisibleFrameLogic.ToggleInput(sneaking, mainHand, held, managed, unbreakable, true, hasItem, visible);
    }

    @Test
    void toggleGates() {
        assertNull(InvisibleFrameLogic.rejectReason(input(true, true, "SHEARS", false, false, true, true)));
        assertEquals(
                InvisibleFrameLogic.ToggleReject.NOT_SNEAKING,
                InvisibleFrameLogic.rejectReason(input(false, true, "SHEARS", false, false, true, true)));
        assertEquals(
                InvisibleFrameLogic.ToggleReject.NOT_MAIN_HAND,
                InvisibleFrameLogic.rejectReason(input(true, false, "SHEARS", false, false, true, true)));
        assertEquals(
                InvisibleFrameLogic.ToggleReject.NOT_SHEARS,
                InvisibleFrameLogic.rejectReason(input(true, true, "DIAMOND_SWORD", false, false, true, true)));
        assertEquals(
                InvisibleFrameLogic.ToggleReject.MANAGED_FRAME,
                InvisibleFrameLogic.rejectReason(input(true, true, "SHEARS", true, false, true, true)));
        assertEquals(
                InvisibleFrameLogic.ToggleReject.UNBREAKABLE_HELD,
                InvisibleFrameLogic.rejectReason(input(true, true, "SHEARS", false, true, true, true)));
        assertEquals(
                InvisibleFrameLogic.ToggleReject.NO_ITEM_INSIDE_TO_HIDE,
                InvisibleFrameLogic.rejectReason(input(true, true, "SHEARS", false, false, false, true)));
        // showing an invisible empty frame is allowed
        assertNull(InvisibleFrameLogic.rejectReason(input(true, true, "SHEARS", false, false, false, false)));
        assertTrue(InvisibleFrameLogic.isShears("SHEARS"));
        assertFalse(InvisibleFrameLogic.isShears("TRIDENT"));
    }

    @Test
    void durabilityOutcomes() {
        assertTrue(InvisibleFrameLogic.consumesDurability(false));
        assertFalse(InvisibleFrameLogic.consumesDurability(true));
        assertTrue(InvisibleFrameLogic.isAppliedDurabilityOutcome(1, 0, true));
        assertTrue(InvisibleFrameLogic.isAppliedDurabilityOutcome(5, 4, false));
        assertFalse(InvisibleFrameLogic.isAppliedDurabilityOutcome(5, 5, false));
        assertFalse(InvisibleFrameLogic.isAppliedDurabilityOutcome(5, 6, false));
    }

    @Test
    void durabilityOutcomeCountsDamageIncreaseForSingleShears() {
        // amount=1 normal shears: damage increases but amount stays 1 -> applied evidence
        assertTrue(InvisibleFrameLogic.isAppliedDurabilityOutcome(1, 0, 1, 1, false));
        assertTrue(InvisibleFrameLogic.isAppliedDurabilityOutcome(1, 238, 1, 239, false));
        // broken at max damage -> AIR
        assertTrue(InvisibleFrameLogic.isAppliedDurabilityOutcome(1, 237, 0, -1, true));
        // no damage change and no resize -> not applied (must not quarantine-miss)
        assertFalse(InvisibleFrameLogic.isAppliedDurabilityOutcome(1, 10, 1, 10, false));
        assertFalse(InvisibleFrameLogic.isAppliedDurabilityOutcome(1, -1, 1, -1, false));
        assertFalse(InvisibleFrameLogic.isAppliedDurabilityOutcome(1, 10, 1, 9, false));
        // amount decrease still counts without damage info
        assertTrue(InvisibleFrameLogic.isAppliedDurabilityOutcome(3, -1, 2, -1, false));
    }

    @Test
    void autoShowMatrix() {
        var ok =
                new InvisibleFrameLogic.AutoShowInput(
                        InvisibleFrameLogic.AutoShowTrigger.PLAYER_ITEM_FRAME_CHANGE_REMOVE, true, false, true, false, true);
        assertTrue(InvisibleFrameLogic.shouldAutoShow(ok));
        var withItem =
                new InvisibleFrameLogic.AutoShowInput(
                        InvisibleFrameLogic.AutoShowTrigger.PLAYER_ITEM_FRAME_CHANGE_REMOVE, true, true, true, false, true);
        assertFalse(InvisibleFrameLogic.shouldAutoShow(withItem));
        var noMarker =
                new InvisibleFrameLogic.AutoShowInput(
                        InvisibleFrameLogic.AutoShowTrigger.NON_PLAYER_ENTITY_DAMAGE, false, false, true, false, true);
        assertFalse(InvisibleFrameLogic.shouldAutoShow(noMarker));
        var hangingBreak =
                new InvisibleFrameLogic.AutoShowInput(
                        InvisibleFrameLogic.AutoShowTrigger.NON_PLAYER_ENTITY_DAMAGE, true, false, true, true, true);
        assertFalse(InvisibleFrameLogic.shouldAutoShow(hangingBreak));
        var disabled =
                new InvisibleFrameLogic.AutoShowInput(
                        InvisibleFrameLogic.AutoShowTrigger.NON_PLAYER_ENTITY_DAMAGE, true, false, true, false, false);
        assertFalse(InvisibleFrameLogic.shouldAutoShow(disabled));
        assertEquals(
                "SYSTEM_NON_PLAYER",
                InvisibleFrameLogic.actorFor(InvisibleFrameLogic.AutoShowTrigger.NON_PLAYER_ENTITY_DAMAGE, "whoever"));
        assertEquals(
                "player-1",
                InvisibleFrameLogic.actorFor(InvisibleFrameLogic.AutoShowTrigger.PLAYER_ITEM_FRAME_CHANGE_REMOVE, "player-1"));
    }

    @Test
    void storeDatStates() throws Exception {
        QolDatabase db = new QolDatabase(tempDir.resolve("frames.db"));
        db.open();
        try {
            var store = new InvisibleFramesStore(db);
            store.insertToggleTx("op-toggle", "actor", null, "frame:f1", "world", 1, 1, 1, 100)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(
                    "PENDING",
                    db.querySync(
                            conn -> {
                                try (var ps = conn.prepareStatement("SELECT player_dat_state FROM qol_ops WHERE op_id='op-toggle'");
                                        var rs = ps.executeQuery()) {
                                    return rs.next() ? rs.getString(1) : null;
                                }
                            }));
            int rows = store.markToggleLiveAppliedTx("op-toggle", 200).get(5, TimeUnit.SECONDS);
            assertEquals(1, rows);

            store.insertAutoShowTx("op-show", "SYSTEM_NON_PLAYER", "frame:f1", "world", 1, 2, 2, 300)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(
                    "NOT_APPLICABLE",
                    db.querySync(
                            conn -> {
                                try (var ps = conn.prepareStatement("SELECT player_dat_state FROM qol_ops WHERE op_id='op-show'");
                                        var rs = ps.executeQuery()) {
                                    return rs.next() ? rs.getString(1) : null;
                                }
                            }));
            assertEquals(1, store.markAutoShowLiveAppliedTx("op-show", 400).get(5, TimeUnit.SECONDS));

            store.insertToggleTx("op-q", "actor", null, "frame:f2", "world", 1, 3, 3, 500)
                    .get(5, TimeUnit.SECONDS);
            assertEquals(1, store.quarantineTx("op-q", "test", 600).get(5, TimeUnit.SECONDS));
        } finally {
            db.onDisable(false);
        }
    }
}
