package dev.fugu.companion.client.voice;

import dev.fugu.companion.client.voice.VoiceMessageScreenModel.Overlay;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.OverlayState;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.State;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Single pure layout function for the dedicated voice-message screen
 * (B-296 L1). Rendering, hit-testing, focus and scrolling in L4 all
 * consume the same {@link Result} so the drawn rect, hit rect and focus
 * rect cannot diverge.
 *
 * <p>Geometry: a stone panel with margin {@value #PANEL_MARGIN}, capped at
 * {@value #PANEL_MAX_WIDTH} logical width and centered. Content is always
 * a vertical stack (title, status, waveform, notices, buttons); when the
 * content exceeds the panel height it scrolls — elements outside the
 * viewport are not visible and not hittable. At 320×240 in IDLE with
 * scroll 0 the start-recording button is guaranteed visible and hittable
 * (addendum §14.1/§15.4 completion condition).</p>
 *
 * <p>Effective insufficiency is {@code layoutInsufficient || width < 320 ||
 * height < 240} (defensive: the size check is re-applied here). While
 * insufficient, start/play/send/resend/re-record are disabled; stop,
 * cancel-starting, re-check, hold-close, discard-confirm and return stay
 * enabled.</p>
 */
public final class VoiceMessageScreenLayout {

    private VoiceMessageScreenLayout() {
    }

    public static final int PANEL_MARGIN = 8;
    public static final int PANEL_MAX_WIDTH = 400;
    public static final int CONTENT_PADDING = 8;
    public static final int TITLE_HEIGHT = 14;
    public static final int STATUS_HEIGHT = 14;
    public static final int WAVEFORM_HEIGHT = 28;
    public static final int NOTICE_HEIGHT = 12;
    public static final int BUTTON_HEIGHT = 20;
    public static final int BUTTON_GAP = 6;
    public static final int SECTION_GAP = 6;
    public static final int OVERLAY_PANEL_MAX_WIDTH = 280;
    public static final int OVERLAY_PANEL_HEIGHT = 82;

    /** Layout elements. Button elements are the focusable/hittable ones unless disabled/modal-blocked. */
    public enum Element {
        TITLE,
        STATUS,
        WAVEFORM,
        NOTICE,
        HELD_NOTICE,
        START_RECORDING,
        STOP_RECORDING,
        CANCEL_STARTING,
        PLAY_PREVIEW,
        STOP_PREVIEW,
        SEND,
        RESEND,
        RE_RECORD,
        DISCARD,
        RECHECK,
        HOLD_CLOSE,
        RETURN,
        OVERLAY_PANEL,
        OVERLAY_CONFIRM,
        OVERLAY_CANCEL
    }

    /** Axis-aligned logical rect. */
    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }

        public boolean contains(int px, int py) {
            return px >= x && px < right() && py >= y && py < bottom();
        }

        /** Intersection, or an empty rect anchored at this rect's origin when disjoint. */
        public Rect intersect(Rect other) {
            int nx = Math.max(x, other.x);
            int ny = Math.max(y, other.y);
            int nr = Math.min(right(), other.right());
            int nb = Math.min(bottom(), other.bottom());
            if (nr <= nx || nb <= ny) {
                return new Rect(nx, ny, 0, 0);
            }
            return new Rect(nx, ny, nr - nx, nb - ny);
        }
    }

    /**
     * One placed element. {@code rect} is the unscrolled screen rect;
     * {@code visibleRect} is {@code rect} shifted by the clamped scroll and
     * clipped to the panel viewport — drawing and hit-testing use
     * {@code visibleRect} identically. {@code focusIndex} is -1 when the
     * element is not in the focus order.
     */
    public record PlacedElement(Element element, Rect rect, Rect visibleRect, boolean visible,
                                boolean hitTestable, boolean enabled, boolean focusable, int focusIndex) {
    }

    /** Shared layout result for drawing / hit / focus / scroll. */
    public record Result(int width, int height, State state, boolean layoutInsufficient,
                         Overlay overlay, State overlayReturnTo, Rect panelRect,
                         int contentHeight, int viewportHeight, int clampedScroll,
                         List<PlacedElement> elements) {

        public Result {
            Objects.requireNonNull(state, "state");
            if (overlay == null) {
                overlay = Overlay.NONE;
            }
            elements = elements == null ? List.of() : List.copyOf(elements);
        }

        public int maxScroll() {
            return Math.max(0, contentHeight - viewportHeight);
        }

        public Optional<PlacedElement> element(Element element) {
            for (PlacedElement placed : elements) {
                if (placed.element() == element) {
                    return Optional.of(placed);
                }
            }
            return Optional.empty();
        }

        public boolean isVisible(Element element) {
            return element(element).map(PlacedElement::visible).orElse(false);
        }

        public boolean isHitTestable(Element element) {
            return element(element).map(PlacedElement::hitTestable).orElse(false);
        }

        public boolean isEnabled(Element element) {
            return element(element).map(PlacedElement::enabled).orElse(false);
        }

        /** Visible, enabled, focusable elements in Tab order (top to bottom). */
        public List<Element> focusOrder() {
            List<PlacedElement> focusable = new ArrayList<>();
            for (PlacedElement placed : elements) {
                if (placed.focusable() && placed.focusIndex() >= 0) {
                    focusable.add(placed);
                }
            }
            focusable.sort((a, b) -> Integer.compare(a.focusIndex(), b.focusIndex()));
            List<Element> order = new ArrayList<>(focusable.size());
            for (PlacedElement placed : focusable) {
                order.add(placed.element());
            }
            return List.copyOf(order);
        }

        /**
         * Initial focus: the overlay cancel button (「やめる」) whenever a
         * confirmation is open, otherwise the first focusable element.
         */
        public Optional<Element> initialFocus() {
            if (overlay != Overlay.NONE) {
                return element(Element.OVERLAY_CANCEL).map(PlacedElement::element);
            }
            List<Element> order = focusOrder();
            return order.isEmpty() ? Optional.empty() : Optional.of(order.get(0));
        }

        /** Topmost hittable element at a point (overlay buttons win over the base screen). */
        public Optional<Element> hitTest(int mouseX, int mouseY) {
            for (int i = elements.size() - 1; i >= 0; i--) {
                PlacedElement placed = elements.get(i);
                if (placed.hitTestable() && placed.visibleRect().contains(mouseX, mouseY)) {
                    return Optional.of(placed.element());
                }
            }
            return Optional.empty();
        }
    }

    public static boolean isLayoutInsufficient(int width, int height) {
        return VoiceMessageScreenModel.isLayoutInsufficient(width, height);
    }

    /** Primary entry point (no overlay, no held-block, no SEND_FAILED playing sub-state). */
    public static Result computeLayout(int width, int height, State state,
                                       boolean layoutInsufficient, int scrollOffset) {
        return computeLayout(width, height, state, layoutInsufficient, scrollOffset,
                OverlayState.none(state), false, false);
    }

    /**
     * Full entry point.
     *
     * @param overlay          open confirmation overlay (or {@code OverlayState.none(state)})
     * @param heldBlocksSend   a held clip exists, so SEND/RESEND are disabled
     *                         and {@link Element#HELD_NOTICE} is shown
     * @param playingSubstate  SEND_FAILED is playing back (STOP_PREVIEW instead of PLAY_PREVIEW)
     */
    public static Result computeLayout(int width, int height, State state,
                                       boolean layoutInsufficient, int scrollOffset,
                                       OverlayState overlay, boolean heldBlocksSend,
                                       boolean playingSubstate) {
        Objects.requireNonNull(state, "state");
        if (overlay == null) {
            overlay = OverlayState.none(state);
        }
        boolean insufficient = layoutInsufficient || isLayoutInsufficient(width, height);
        boolean overlayOpen = overlay.isConfirmOpen();

        int panelY = Math.max(0, Math.min(PANEL_MARGIN, height / 2));
        int panelHeight = Math.max(0, height - 2 * panelY);
        int panelWidth = Math.max(0, Math.min(Math.max(0, width - 2 * PANEL_MARGIN), PANEL_MAX_WIDTH));
        int panelX = Math.max(0, (width - panelWidth) / 2);
        Rect panel = new Rect(panelX, panelY, panelWidth, panelHeight);
        int contentX = panelX + CONTENT_PADDING;
        int contentWidth = Math.max(0, panelWidth - 2 * CONTENT_PADDING);

        // Content stack (content-relative Y), top to bottom.
        record Slot(Element element, int y, int height, boolean button) {
        }
        List<Slot> slots = new ArrayList<>();
        int cursor = CONTENT_PADDING;
        if (state != State.TERMINATED) {
            slots.add(new Slot(Element.TITLE, cursor, TITLE_HEIGHT, false));
            cursor += TITLE_HEIGHT + SECTION_GAP;
            slots.add(new Slot(Element.STATUS, cursor, STATUS_HEIGHT, false));
            cursor += STATUS_HEIGHT + SECTION_GAP;
            slots.add(new Slot(Element.WAVEFORM, cursor, WAVEFORM_HEIGHT, false));
            cursor += WAVEFORM_HEIGHT + SECTION_GAP;
            if (insufficient) {
                slots.add(new Slot(Element.NOTICE, cursor, NOTICE_HEIGHT, false));
                cursor += NOTICE_HEIGHT + SECTION_GAP;
            }
            if (heldBlocksSend) {
                slots.add(new Slot(Element.HELD_NOTICE, cursor, NOTICE_HEIGHT, false));
                cursor += NOTICE_HEIGHT + SECTION_GAP;
            }
            for (Element button : buttonsFor(state, playingSubstate)) {
                slots.add(new Slot(button, cursor, BUTTON_HEIGHT, true));
                cursor += BUTTON_HEIGHT + BUTTON_GAP;
            }
            if (!slots.isEmpty() && slots.get(slots.size() - 1).button()) {
                cursor -= BUTTON_GAP;
            }
        }
        int contentHeight = cursor + CONTENT_PADDING;
        if (state == State.TERMINATED) {
            contentHeight = 0;
        }
        int maxScroll = Math.max(0, contentHeight - panelHeight);
        int clamped = Math.max(0, Math.min(scrollOffset, maxScroll));

        Rect viewport = panel;
        List<PlacedElement> placed = new ArrayList<>();
        int focusIndex = 0;
        for (Slot slot : slots) {
            Rect unscrolled = new Rect(contentX, panelY + slot.y(), contentWidth, slot.height());
            Rect shifted = new Rect(unscrolled.x(), unscrolled.y() - clamped,
                    unscrolled.width(), unscrolled.height());
            Rect visibleRect = shifted.intersect(viewport);
            boolean visible = !visibleRect.isEmpty();
            boolean enabled = isEnabled(slot.element(), insufficient, heldBlocksSend) && !overlayOpen;
            boolean focusable = slot.button() && enabled;
            boolean hitTestable = visible && enabled;
            placed.add(new PlacedElement(slot.element(), unscrolled, visibleRect, visible,
                    hitTestable, enabled, focusable, focusable ? focusIndex++ : -1));
        }

        if (overlayOpen && state != State.TERMINATED) {
            int ovWidth = Math.min(Math.max(0, width - 2 * PANEL_MARGIN), OVERLAY_PANEL_MAX_WIDTH);
            ovWidth = Math.min(ovWidth, Math.max(0, panelWidth));
            int ovX = Math.max(0, (width - ovWidth) / 2);
            int ovY = Math.max(0, (height - OVERLAY_PANEL_HEIGHT) / 2);
            Rect ovPanel = new Rect(ovX, ovY, ovWidth, OVERLAY_PANEL_HEIGHT);
            int ovButtonX = ovX + CONTENT_PADDING;
            int ovButtonWidth = Math.max(0, ovWidth - 2 * CONTENT_PADDING);
            int confirmY = ovY + CONTENT_PADDING + NOTICE_HEIGHT + SECTION_GAP;
            int cancelY = confirmY + BUTTON_HEIGHT + BUTTON_GAP;
            Rect confirm = new Rect(ovButtonX, confirmY, ovButtonWidth, BUTTON_HEIGHT);
            Rect cancel = new Rect(ovButtonX, cancelY, ovButtonWidth, BUTTON_HEIGHT);
            // Focus order: cancel (やめる) first — it is always the initial focus.
            placed.add(new PlacedElement(Element.OVERLAY_PANEL, ovPanel, ovPanel, true, false, true, false, -1));
            placed.add(new PlacedElement(Element.OVERLAY_CANCEL, cancel, cancel, !cancel.isEmpty(),
                    !cancel.isEmpty(), true, true, 0));
            placed.add(new PlacedElement(Element.OVERLAY_CONFIRM, confirm, confirm, !confirm.isEmpty(),
                    !confirm.isEmpty(), true, true, 1));
        }

        return new Result(width, height, state, insufficient, overlay.overlay(), overlay.returnTo(),
                panel, contentHeight, panelHeight, clamped, placed);
    }

    private static List<Element> buttonsFor(State state, boolean playingSubstate) {
        return switch (state) {
            case IDLE -> List.of(Element.START_RECORDING, Element.RETURN);
            case STARTING -> List.of(Element.CANCEL_STARTING);
            case RECORDING -> List.of(Element.STOP_RECORDING);
            case ENCODING -> List.of();
            case PREVIEW -> List.of(Element.PLAY_PREVIEW, Element.SEND, Element.RE_RECORD,
                    Element.DISCARD, Element.RETURN);
            case PREVIEW_PLAYING -> List.of(Element.STOP_PREVIEW, Element.SEND,
                    Element.DISCARD, Element.RETURN);
            case SEND_FAILED -> playingSubstate
                    ? List.of(Element.STOP_PREVIEW, Element.RESEND, Element.RE_RECORD,
                            Element.DISCARD, Element.RETURN)
                    : List.of(Element.PLAY_PREVIEW, Element.RESEND, Element.RE_RECORD,
                            Element.DISCARD, Element.RETURN);
            case SENDING -> List.of();
            case SEND_UNKNOWN -> List.of(Element.RECHECK, Element.HOLD_CLOSE);
            case SEND_RECHECKING -> List.of();
            case TERMINATED -> List.of();
        };
    }

    private static boolean isEnabled(Element element, boolean insufficient, boolean heldBlocksSend) {
        return switch (element) {
            case START_RECORDING, PLAY_PREVIEW, RE_RECORD -> !insufficient;
            case SEND, RESEND -> !insufficient && !heldBlocksSend;
            default -> true;
        };
    }

    /**
     * Focus movement for Tab/Shift+Tab and arrow keys (all move through the
     * same focus order). Wraps around at both ends; a null/unknown current
     * element starts from the first (forward) or last (backward) element.
     */
    public static Optional<Element> moveFocus(Result result, Element current, int delta) {
        Objects.requireNonNull(result, "result");
        List<Element> order = result.focusOrder();
        if (order.isEmpty()) {
            return Optional.empty();
        }
        int index = current == null ? -1 : order.indexOf(current);
        if (index < 0) {
            index = delta < 0 ? 0 : -1;
        }
        int next = Math.floorMod(index + delta, order.size());
        return Optional.of(order.get(next));
    }

    /**
     * Smallest clamped scroll offset (from the result's current offset) that
     * makes {@code element} fully visible inside the viewport. Used for
     * focus-driven ensureVisible; recompute the layout with the returned
     * offset to obtain updated rects.
     */
    public static int scrollOffsetToReveal(Result result, Element element) {
        Objects.requireNonNull(result, "result");
        Objects.requireNonNull(element, "element");
        Optional<PlacedElement> found = result.element(element);
        if (found.isEmpty()) {
            return result.clampedScroll();
        }
        Rect rect = found.get().rect();
        int contentTop = rect.y() - result.panelRect().y();
        int contentBottom = contentTop + rect.height();
        int target = result.clampedScroll();
        if (contentTop < target) {
            target = contentTop;
        } else if (contentBottom > target + result.viewportHeight()) {
            target = contentBottom - result.viewportHeight();
        }
        return Math.max(0, Math.min(target, result.maxScroll()));
    }
}
