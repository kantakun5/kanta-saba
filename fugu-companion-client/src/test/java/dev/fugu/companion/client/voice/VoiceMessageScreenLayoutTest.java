package dev.fugu.companion.client.voice;

import dev.fugu.companion.client.voice.VoiceMessageScreenLayout.*;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.Overlay;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.OverlayState;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.State;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VoiceMessageScreenLayoutTest {

    private static Result layout(int w, int h, State state) {
        return VoiceMessageScreenLayout.computeLayout(w, h, state,
                VoiceMessageScreenModel.isLayoutInsufficient(w, h), 0);
    }

    private static int centerX(PlacedElement p) {
        return p.visibleRect().x() + p.visibleRect().width() / 2;
    }

    private static int centerY(PlacedElement p) {
        return p.visibleRect().y() + p.visibleRect().height() / 2;
    }

    // ---------------------------------------------------------------
    // 320x240 IDLE initial layout: start button visible + hittable
    // ---------------------------------------------------------------

    @Test
    void idleAtMinimumSizeStartButtonVisibleAndHittable() {
        Result r = layout(320, 240, State.IDLE);
        assertFalse(r.layoutInsufficient());
        assertEquals(0, r.clampedScroll());

        PlacedElement start = r.element(Element.START_RECORDING).orElseThrow();
        assertTrue(start.visible());
        assertTrue(start.hitTestable());
        assertTrue(start.enabled());
        assertTrue(start.focusable());

        // Fully inside the panel viewport.
        Rect panel = r.panelRect();
        assertTrue(start.visibleRect().x() >= panel.x());
        assertTrue(start.visibleRect().y() >= panel.y());
        assertTrue(start.visibleRect().right() <= panel.right());
        assertTrue(start.visibleRect().bottom() <= panel.bottom());
        assertEquals(start.rect(), start.visibleRect());

        assertEquals(Element.START_RECORDING,
                r.hitTest(centerX(start), centerY(start)).orElseThrow());
        assertEquals(Element.START_RECORDING, r.initialFocus().orElseThrow());
        assertEquals(List.of(Element.START_RECORDING, Element.RETURN), r.focusOrder());
    }

    @Test
    void belowMinimumSizeDisablesStartButKeepsReturn() {
        for (int[] size : new int[][]{{319, 240}, {320, 239}, {319, 239}, {200, 150}}) {
            Result r = layout(size[0], size[1], State.IDLE);
            assertTrue(r.layoutInsufficient(), size[0] + "x" + size[1]);
            PlacedElement start = r.element(Element.START_RECORDING).orElseThrow();
            assertFalse(start.enabled(), size[0] + "x" + size[1]);
            assertFalse(start.hitTestable(), size[0] + "x" + size[1]);
            assertFalse(r.focusOrder().contains(Element.START_RECORDING));
            assertTrue(r.isEnabled(Element.RETURN));
        }
        // Even if the caller passes layoutInsufficient=false, size is re-checked.
        Result lying = VoiceMessageScreenLayout.computeLayout(319, 240, State.IDLE, false, 0);
        assertTrue(lying.layoutInsufficient());
        assertFalse(lying.isEnabled(Element.START_RECORDING));

        Result ok = layout(321, 241, State.IDLE);
        assertFalse(ok.layoutInsufficient());
        assertTrue(ok.isEnabled(Element.START_RECORDING));
    }

    // ---------------------------------------------------------------
    // Vertical stacking
    // ---------------------------------------------------------------

    @Test
    void buttonsStackVerticallyInFocusOrder() {
        Result r = layout(320, 240, State.PREVIEW);
        List<Element> order = r.focusOrder();
        assertEquals(List.of(Element.PLAY_PREVIEW, Element.SEND, Element.RE_RECORD,
                Element.DISCARD, Element.RETURN), order);

        int previousBottom = -1;
        int previousX = -1;
        for (Element element : order) {
            PlacedElement p = r.element(element).orElseThrow();
            assertEquals(VoiceMessageScreenLayout.BUTTON_HEIGHT, p.rect().height(), element.name());
            assertTrue(p.rect().y() >= previousBottom, element.name() + " must stack below previous");
            if (previousX >= 0) {
                assertEquals(previousX, p.rect().x(), element.name() + " must share the column");
            }
            previousBottom = p.rect().bottom();
            previousX = p.rect().x();
        }
    }

    @Test
    void wideScreenCentersCappedPanel() {
        Result r = layout(640, 360, State.IDLE);
        assertTrue(r.panelRect().x() > VoiceMessageScreenLayout.PANEL_MARGIN);
        assertEquals(VoiceMessageScreenLayout.PANEL_MAX_WIDTH, r.panelRect().width());
        assertTrue(r.isHitTestable(Element.START_RECORDING));
        // Buttons still stack vertically (minimal screen).
        PlacedElement start = r.element(Element.START_RECORDING).orElseThrow();
        PlacedElement back = r.element(Element.RETURN).orElseThrow();
        assertEquals(start.rect().x(), back.rect().x());
        assertTrue(back.rect().y() > start.rect().y());
    }

    // ---------------------------------------------------------------
    // Scrolling / visibility / hit-testing
    // ---------------------------------------------------------------

    @Test
    void overflowScrollsAndBelowFoldIsNotHittable() {
        Result r = layout(320, 200, State.PREVIEW);
        assertTrue(r.layoutInsufficient());
        assertTrue(r.contentHeight() > r.viewportHeight());
        assertTrue(r.maxScroll() > 0);

        PlacedElement back = r.element(Element.RETURN).orElseThrow();
        assertFalse(r.isVisible(Element.RETURN));
        assertFalse(back.hitTestable());
        // Clicking where the (unscrolled) center would be hits nothing.
        assertTrue(r.hitTest(back.rect().x() + back.rect().width() / 2,
                back.rect().y() + back.rect().height() / 2).isEmpty());

        int reveal = VoiceMessageScreenLayout.scrollOffsetToReveal(r, Element.RETURN);
        assertTrue(reveal > 0);
        Result scrolled = VoiceMessageScreenLayout.computeLayout(320, 200, State.PREVIEW,
                true, reveal);
        assertEquals(reveal, scrolled.clampedScroll());
        assertTrue(scrolled.isVisible(Element.RETURN));
        assertTrue(scrolled.isHitTestable(Element.RETURN));
        PlacedElement revealed = scrolled.element(Element.RETURN).orElseThrow();
        assertEquals(Element.RETURN,
                scrolled.hitTest(centerX(revealed), centerY(revealed)).orElseThrow());
    }

    @Test
    void scrollOffsetIsClamped() {
        Result r = VoiceMessageScreenLayout.computeLayout(320, 200, State.PREVIEW, true, 9999);
        assertEquals(r.maxScroll(), r.clampedScroll());
        Result negative = VoiceMessageScreenLayout.computeLayout(320, 200, State.PREVIEW, true, -50);
        assertEquals(0, negative.clampedScroll());
    }

    @Test
    void hitTestUsesVisibleRectOnly() {
        Result r = layout(320, 240, State.PREVIEW);
        PlacedElement send = r.element(Element.SEND).orElseThrow();
        assertEquals(Element.SEND, r.hitTest(centerX(send), centerY(send)).orElseThrow());

        // One pixel above the button hits nothing (gap/title area).
        assertTrue(r.hitTest(centerX(send), send.visibleRect().y() - 1).isEmpty());
        // Outside the panel entirely.
        assertTrue(r.hitTest(2, 2).isEmpty());
        assertTrue(r.hitTest(319, 239).isEmpty());
    }

    // ---------------------------------------------------------------
    // Enabled matrix: insufficient size / held blocks send
    // ---------------------------------------------------------------

    @Test
    void insufficientSizeDisablesPlaySendAndRerecordButNotExits() {
        Result preview = layout(320, 200, State.PREVIEW);
        assertFalse(preview.isEnabled(Element.PLAY_PREVIEW));
        assertFalse(preview.isEnabled(Element.SEND));
        assertFalse(preview.isEnabled(Element.RE_RECORD));
        assertTrue(preview.isEnabled(Element.DISCARD));
        assertTrue(preview.isEnabled(Element.RETURN));
        assertEquals(List.of(Element.DISCARD, Element.RETURN), preview.focusOrder());

        Result recording = layout(320, 200, State.RECORDING);
        assertTrue(recording.isEnabled(Element.STOP_RECORDING));

        Result unknown = layout(320, 200, State.SEND_UNKNOWN);
        assertTrue(unknown.isEnabled(Element.RECHECK));
        assertTrue(unknown.isEnabled(Element.HOLD_CLOSE));
        assertEquals(List.of(Element.RECHECK, Element.HOLD_CLOSE), unknown.focusOrder());
    }

    @Test
    void heldBlocksSendButtonAndShowsNotice() {
        Result r = VoiceMessageScreenLayout.computeLayout(320, 240, State.PREVIEW,
                false, 0, OverlayState.none(State.PREVIEW), true, false);
        assertTrue(r.isVisible(Element.HELD_NOTICE));
        assertFalse(r.isEnabled(Element.SEND));
        assertFalse(r.isHitTestable(Element.SEND));
        assertFalse(r.focusOrder().contains(Element.SEND));
        assertEquals(Element.PLAY_PREVIEW, r.focusOrder().get(0));
        assertTrue(r.isEnabled(Element.PLAY_PREVIEW));

        Result free = layout(320, 240, State.PREVIEW);
        assertFalse(free.isVisible(Element.HELD_NOTICE));
        assertTrue(free.isEnabled(Element.SEND));
    }

    @Test
    void sendFailedPlayingSubstateShowsStopInsteadOfPlay() {
        Result playing = VoiceMessageScreenLayout.computeLayout(320, 240, State.SEND_FAILED,
                false, 0, OverlayState.none(State.SEND_FAILED), false, true);
        assertEquals(List.of(Element.STOP_PREVIEW, Element.RESEND, Element.RE_RECORD,
                Element.DISCARD, Element.RETURN), playing.focusOrder());

        Result stopped = layout(320, 240, State.SEND_FAILED);
        assertEquals(Element.PLAY_PREVIEW, stopped.focusOrder().get(0));
        assertTrue(stopped.isEnabled(Element.RESEND));
    }

    @Test
    void busyAndTerminatedStatesHaveNoButtons() {
        for (State state : new State[]{State.ENCODING, State.SENDING, State.SEND_RECHECKING}) {
            Result r = layout(320, 240, state);
            assertTrue(r.focusOrder().isEmpty(), state.name());
            assertTrue(r.initialFocus().isEmpty(), state.name());
        }
        Result terminated = layout(320, 240, State.TERMINATED);
        assertTrue(terminated.elements().isEmpty());
        assertTrue(terminated.hitTest(160, 120).isEmpty());
    }

    // ---------------------------------------------------------------
    // Focus movement
    // ---------------------------------------------------------------

    @Test
    void moveFocusWrapsAndHandlesNullCurrent() {
        Result r = layout(320, 240, State.PREVIEW);
        assertEquals(Element.SEND, VoiceMessageScreenLayout.moveFocus(r, Element.PLAY_PREVIEW, 1).orElseThrow());
        assertEquals(Element.PLAY_PREVIEW, VoiceMessageScreenLayout.moveFocus(r, Element.SEND, -1).orElseThrow());
        // Wrap-around at both ends (Tab past last, Shift+Tab before first).
        assertEquals(Element.PLAY_PREVIEW, VoiceMessageScreenLayout.moveFocus(r, Element.RETURN, 1).orElseThrow());
        assertEquals(Element.RETURN, VoiceMessageScreenLayout.moveFocus(r, Element.PLAY_PREVIEW, -1).orElseThrow());
        // Null current: forward starts at first, backward at last.
        assertEquals(Element.PLAY_PREVIEW, VoiceMessageScreenLayout.moveFocus(r, null, 1).orElseThrow());
        assertEquals(Element.RETURN, VoiceMessageScreenLayout.moveFocus(r, null, -1).orElseThrow());
        // No focusable elements.
        Result busy = layout(320, 240, State.SENDING);
        assertTrue(VoiceMessageScreenLayout.moveFocus(busy, null, 1).isEmpty());
    }

    @Test
    void scrollToRevealAlreadyVisibleKeepsOffset() {
        Result r = layout(320, 240, State.PREVIEW);
        assertEquals(0, VoiceMessageScreenLayout.scrollOffsetToReveal(r, Element.SEND));
        assertEquals(0, VoiceMessageScreenLayout.scrollOffsetToReveal(r, Element.TITLE));
    }

    // ---------------------------------------------------------------
    // Confirmation overlay
    // ---------------------------------------------------------------

    @Test
    void overlayFocusStartsOnCancelAndIsModal() {
        OverlayState overlay = OverlayState.discard(State.PREVIEW);
        Result r = VoiceMessageScreenLayout.computeLayout(320, 240, State.PREVIEW,
                false, 0, overlay, false, false);

        assertEquals(Overlay.DISCARD_CONFIRM, r.overlay());
        assertEquals(State.PREVIEW, r.overlayReturnTo());
        assertEquals(List.of(Element.OVERLAY_CANCEL, Element.OVERLAY_CONFIRM), r.focusOrder());
        assertEquals(Element.OVERLAY_CANCEL, r.initialFocus().orElseThrow());

        PlacedElement cancel = r.element(Element.OVERLAY_CANCEL).orElseThrow();
        PlacedElement confirm = r.element(Element.OVERLAY_CONFIRM).orElseThrow();
        assertTrue(cancel.hitTestable());
        assertTrue(confirm.hitTestable());
        assertEquals(Element.OVERLAY_CANCEL, r.hitTest(centerX(cancel), centerY(cancel)).orElseThrow());
        assertEquals(Element.OVERLAY_CONFIRM, r.hitTest(centerX(confirm), centerY(confirm)).orElseThrow());

        // Base screen is visible behind the overlay but not focusable/hittable.
        PlacedElement play = r.element(Element.PLAY_PREVIEW).orElseThrow();
        assertTrue(play.visible());
        assertFalse(play.focusable());
        assertFalse(play.hitTestable());
        assertTrue(r.hitTest(centerX(play), centerY(play)).isEmpty());
    }

    @Test
    void holdOverlayReturnsToSendUnknown() {
        Result r = VoiceMessageScreenLayout.computeLayout(320, 240, State.SEND_UNKNOWN,
                false, 0, OverlayState.hold(State.SEND_UNKNOWN), false, false);
        assertEquals(Overlay.HOLD_CONFIRM, r.overlay());
        assertEquals(State.SEND_UNKNOWN, r.overlayReturnTo());
        assertEquals(Element.OVERLAY_CANCEL, r.initialFocus().orElseThrow());
        assertEquals(List.of(Element.OVERLAY_CANCEL, Element.OVERLAY_CONFIRM), r.focusOrder());
    }

    // ---------------------------------------------------------------
    // Rect sanity
    // ---------------------------------------------------------------

    @Test
    void rectHelpers() {
        Rect a = new Rect(10, 10, 20, 10);
        assertEquals(30, a.right());
        assertEquals(20, a.bottom());
        assertTrue(a.contains(10, 10));
        assertTrue(a.contains(29, 19));
        assertFalse(a.contains(30, 10));
        assertFalse(a.contains(10, 20));
        Rect overlap = a.intersect(new Rect(25, 15, 20, 10));
        assertEquals(new Rect(25, 15, 5, 5), overlap);
        assertTrue(a.intersect(new Rect(100, 100, 5, 5)).isEmpty());
    }
}
