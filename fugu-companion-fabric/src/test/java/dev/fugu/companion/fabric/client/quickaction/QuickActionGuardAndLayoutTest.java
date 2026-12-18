package dev.fugu.companion.fabric.client.quickaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.quickaction.QuickActionProtocolCodec;
import org.junit.jupiter.api.Test;

/**
 * Pure-logic coverage for the B-239 quick-action local guard (every reject condition),
 * panel layout geometry and RESULT feedback mapping. No Minecraft classes are touched.
 */
class QuickActionGuardAndLayoutTest {

    private static QuickActionGuard.Inputs base() {
        return inputs(true, false, "minecraft:overworld", false, false, false, false, true, true,
                false, true, 9.0, 10_000L, 0L);
    }

    private static QuickActionGuard.Inputs inputs(
            boolean synced, boolean combat, String dimension, boolean screen,
            boolean spectator, boolean passenger, boolean using, boolean shift,
            boolean mainHandEmpty, boolean holdingPet, boolean hitOther,
            double distanceSqr, long nowMs, long lastRequestMs) {
        return new QuickActionGuard.Inputs(
                synced, combat, dimension, screen, spectator, passenger, using, shift,
                mainHandEmpty, holdingPet, hitOther, distanceSqr, nowMs, lastRequestMs);
    }

    private static void assertRejects(QuickActionGuard.Reject expected, QuickActionGuard.Inputs in) {
        QuickActionGuard.Decision decision = QuickActionGuard.decide(in);
        assertFalse(decision.allowed(), "expected rejection " + expected);
        assertEquals(expected, decision.reject());
    }

    @Test
    void guardAllowsTheCanonicalCaseAndBoundaries() {
        assertTrue(QuickActionGuard.decide(base()).allowed());
        // Distance exactly 5.0m (25.0 squared blocks) is allowed.
        assertTrue(QuickActionGuard.decide(inputs(true, false, "minecraft:overworld", false, false,
                false, false, true, true, false, true, 25.0, 10_000L, 0L)).allowed());
        // Cooldown exactly 300ms after the previous request is allowed.
        assertTrue(QuickActionGuard.decide(inputs(true, false, "minecraft:overworld", false, false,
                false, false, true, true, false, true, 9.0, 10_300L, 10_000L)).allowed());
        // Restricted-dimension helper: raid prefix and exact hunt arena only.
        assertTrue(QuickActionGuard.isRestrictedDimension("fugu_raid"));
        assertTrue(QuickActionGuard.isRestrictedDimension("fugu_raid_floor2"));
        assertTrue(QuickActionGuard.isRestrictedDimension("fugu_hunt_arena"));
        assertFalse(QuickActionGuard.isRestrictedDimension("fugu_hunt"));
        assertFalse(QuickActionGuard.isRestrictedDimension("minecraft:the_nether"));
        assertFalse(QuickActionGuard.isRestrictedDimension(null));
    }

    @Test
    void guardRejectsEverySingleCondition() {
        assertRejects(QuickActionGuard.Reject.NOT_SYNCED, inputs(false, false, "minecraft:overworld",
                false, false, false, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.COMBAT_MODE, inputs(true, true, "minecraft:overworld",
                false, false, false, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.RESTRICTED_DIMENSION, inputs(true, false, "fugu_raid1",
                false, false, false, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.RESTRICTED_DIMENSION, inputs(true, false, "fugu_hunt_arena",
                false, false, false, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.RESTRICTED_DIMENSION, inputs(true, false, "",
                false, false, false, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.SCREEN_OPEN, inputs(true, false, "minecraft:overworld",
                true, false, false, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.SPECTATOR, inputs(true, false, "minecraft:overworld",
                false, true, false, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.PASSENGER, inputs(true, false, "minecraft:overworld",
                false, false, true, false, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.USING_ITEM, inputs(true, false, "minecraft:overworld",
                false, false, false, true, true, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.NOT_SHIFTING, inputs(true, false, "minecraft:overworld",
                false, false, false, false, false, true, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.MAIN_HAND_NOT_EMPTY, inputs(true, false, "minecraft:overworld",
                false, false, false, false, true, false, false, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.HOLDING_PET, inputs(true, false, "minecraft:overworld",
                false, false, false, false, true, true, true, true, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.NO_OTHER_PLAYER_TARGET, inputs(true, false, "minecraft:overworld",
                false, false, false, false, true, true, false, false, 9.0, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.TOO_FAR, inputs(true, false, "minecraft:overworld",
                false, false, false, false, true, true, false, true, 25.000001, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.TOO_FAR, inputs(true, false, "minecraft:overworld",
                false, false, false, false, true, true, false, true, Double.NaN, 10_000L, 0L));
        assertRejects(QuickActionGuard.Reject.COOLDOWN, inputs(true, false, "minecraft:overworld",
                false, false, false, false, true, true, false, true, 9.0, 10_299L, 10_000L));
        assertEquals(QuickActionGuard.Reject.NOT_SYNCED, QuickActionGuard.decide(null).reject());
    }

    @Test
    void layoutPanelStaysOnScreenAndButtonsStackInsidePanel() {
        for (int[] size : new int[][] {{854, 480}, {1280, 720}, {640, 360}, {320, 200}, {100, 80}}) {
            QuickActionLayoutMath.Layout layout = QuickActionLayoutMath.compute(size[0], size[1]);
            QuickActionLayoutMath.Rect panel = layout.panel();
            assertTrue(panel.x() >= 0 && panel.y() >= 0
                    && panel.right() <= size[0] && panel.bottom() <= size[1],
                    "panel off screen at " + size[0] + "x" + size[1]);
            assertEquals(5, layout.buttons().size());
            int previousBottom = -1;
            for (QuickActionLayoutMath.Rect button : layout.buttons()) {
                assertTrue(button.x() >= panel.x() && button.right() <= panel.right(),
                        "button escapes panel horizontally");
                assertTrue(button.y() >= previousBottom, "buttons must stack without overlap");
                assertTrue(button.bottom() <= layout.footer().y(), "button escapes into footer");
                previousBottom = button.bottom();
            }
            for (int i = 0; i < layout.buttons().size(); i++) {
                for (int j = i + 1; j < layout.buttons().size(); j++) {
                    assertFalse(
                            layout.buttons().get(i).intersects(layout.buttons().get(j)),
                            "buttons " + i + "/" + j + " overlap at " + size[0] + "x" + size[1]);
                }
            }
            assertTrue(layout.header().x() >= panel.x() && layout.header().right() <= panel.right());
            assertFalse(layout.face().isEmpty());
        }
        QuickActionLayoutMath.Layout regular = QuickActionLayoutMath.compute(854, 480);
        assertEquals(QuickActionLayoutMath.PANEL_W, regular.panel().width());
        assertEquals(QuickActionLayoutMath.PANEL_H, regular.panel().height());
    }

    @Test
    void feedbackMapsEveryResultCodeAndMatchesCodecConstants() {
        assertEquals(QuickActionProtocolCodec.RESULT_EXECUTED, QuickActionFeedback.RESULT_EXECUTED);
        assertEquals(QuickActionProtocolCodec.RESULT_UNAVAILABLE, QuickActionFeedback.RESULT_UNAVAILABLE);
        assertEquals(QuickActionProtocolCodec.RESULT_TOO_FAR, QuickActionFeedback.RESULT_TOO_FAR);
        assertEquals(QuickActionProtocolCodec.RESULT_BLOCKED, QuickActionFeedback.RESULT_BLOCKED);
        assertEquals(QuickActionProtocolCodec.RESULT_COMBAT, QuickActionFeedback.RESULT_COMBAT);
        assertEquals(QuickActionProtocolCodec.RESULT_RESTRICTED, QuickActionFeedback.RESULT_RESTRICTED);
        assertEquals(QuickActionProtocolCodec.RESULT_EXPIRED, QuickActionFeedback.RESULT_EXPIRED);
        assertEquals(QuickActionProtocolCodec.CAP_CHINCHIRO, QuickActionFeedback.CAP_CHINCHIRO);
        assertEquals(QuickActionProtocolCodec.CAP_COINTOSS, QuickActionFeedback.CAP_COINTOSS);
        assertEquals(QuickActionProtocolCodec.CAP_TRADE, QuickActionFeedback.CAP_TRADE);
        assertEquals(QuickActionProtocolCodec.CAP_PAY, QuickActionFeedback.CAP_PAY);
        assertEquals(QuickActionProtocolCodec.CAP_PARTY_INVITE, QuickActionFeedback.CAP_PARTY_INVITE);
        assertEquals(QuickActionProtocolCodec.ACTION_PAY, QuickActionFeedback.ACTION_PAY);

        assertTrue(QuickActionFeedback.isSuccess(0));
        for (int code = 1; code <= 6; code++) {
            assertFalse(QuickActionFeedback.isSuccess(code), "code " + code + " must not be success");
            assertFalse(QuickActionFeedback.messageFor(code).isBlank());
        }
        assertFalse(QuickActionFeedback.isSuccess(99));
        assertFalse(QuickActionFeedback.messageFor(99).isBlank());
        assertTrue(QuickActionFeedback.messageFor(4).contains("戦闘モード"));
        assertTrue(QuickActionFeedback.hasCapability(0b10001, QuickActionFeedback.CAP_PARTY_INVITE));
        assertFalse(QuickActionFeedback.hasCapability(0b10001, QuickActionFeedback.CAP_TRADE));
    }
}
