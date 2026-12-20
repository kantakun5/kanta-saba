package dev.fugu.companion.fabric.client.voice;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.client.voice.VoiceMessageScreenLayout;
import dev.fugu.companion.client.voice.VoiceMessageScreenLayout.Element;
import dev.fugu.companion.client.voice.VoiceMessageScreenLayout.PlacedElement;
import dev.fugu.companion.client.voice.VoiceMessageScreenLayout.Rect;
import dev.fugu.companion.client.voice.VoiceMessageScreenLayout.Result;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.Action;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.Overlay;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.OverlayState;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.State;
import dev.fugu.companion.client.voice.VoiceMessageScreenModel.VoiceSignals;
import dev.fugu.companion.client.voice.VoiceOggEncoder;
import dev.fugu.companion.client.voice.VoiceSessionModel;
import dev.fugu.companion.client.voice.VoiceTime;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.EnumSet;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * B-296 dedicated voice-message screen (minimal composition: title, state
 * label, elapsed/waveform, operation buttons, back).
 *
 * <p>Rendering, hit-testing, focus and scrolling all consume the single
 * {@link VoiceMessageScreenLayout#computeLayout} result computed from the
 * adapter snapshot ({@link ChatVoiceUi#currentSignalsForScreen}); the screen
 * holds no voice-session state of its own beyond scroll/focus and the
 * close-handled guard. Resize only recomputes layout and clamps
 * scroll/focus — session state is never reset here (a recording that shrinks
 * below 320x240 is stopped into ENCODING -> PREVIEW by the adapter).</p>
 */
public final class VoiceMessageScreen extends Screen {
    private static final int SCROLL_STEP_PX = 24;

    private final long screenInstanceId;
    private boolean closeHandled;
    private int scrollOffset;
    private Element focusedElement;
    private Result lastLayout;
    private Result lastHitLayout;

    public VoiceMessageScreen() {
        super(Component.literal("音声メッセージ"));
        this.screenInstanceId = ChatVoiceUi.registerVoiceScreen(this);
    }

    public long screenInstanceId() {
        return screenInstanceId;
    }

    boolean isCloseHandled() {
        return closeHandled;
    }

    void markCloseHandled() {
        closeHandled = true;
    }

    // --- Layout ---------------------------------------------------------------

    private Result currentLayout() {
        VoiceSignals signals = ChatVoiceUi.currentSignalsForScreen(width, height);
        State state = VoiceMessageScreenModel.resolve(signals);
        OverlayState overlay = ChatVoiceUi.overlayState();
        boolean heldBlocksSend = signals.hasHeld();
        boolean playingSubstate = signals.playing() && state == State.SEND_FAILED;
        Result result =
                VoiceMessageScreenLayout.computeLayout(
                        width,
                        height,
                        state,
                        signals.layoutInsufficient(),
                        scrollOffset,
                        overlay,
                        heldBlocksSend,
                        playingSubstate);
        scrollOffset = result.clampedScroll();
        return result;
    }

    private void clampFocus(Result layout) {
        if (focusedElement == null || !layout.focusOrder().contains(focusedElement)) {
            focusedElement = layout.initialFocus().orElse(null);
        }
    }

    // --- Screen lifecycle -------------------------------------------------------

    @Override
    protected void init() {
        super.init();
        Result layout = currentLayout();
        lastLayout = layout;
        clampFocus(layout);
        // Shrink while recording: stop capture only (ENCODING -> PREVIEW);
        // never auto-send or discard (adapter owns the transition).
        if (ChatVoiceUi.isRecordingForScreen()
                && VoiceMessageScreenModel.isLayoutInsufficient(width, height)) {
            ChatVoiceUi.stopRecordingFromScreen(Minecraft.getInstance());
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        McGuiChrome.drawScreenBackdrop(g, width, height);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        Result layout = currentLayout();
        lastLayout = layout;
        clampFocus(layout);
        Rect panel = layout.panelRect();
        if (panel.width() > 0 && panel.height() > 0) {
            McGuiChrome.drawTexturedContainerPanel(g, panel.x(), panel.y(), panel.width(), panel.height());
        }
        for (PlacedElement placed : layout.elements()) {
            if (!placed.visible() || placed.visibleRect().isEmpty()) {
                continue;
            }
            Rect rect = placed.visibleRect();
            switch (placed.element()) {
                case TITLE -> drawCentered(g, rect, "音声メッセージ", McUiPalette.TEXT_TITLE);
                case STATUS -> drawLeft(g, rect, statusText(layout), McUiPalette.TEXT_PRIMARY);
                case WAVEFORM -> drawWaveform(g, rect);
                case NOTICE -> drawLeft(g, rect, VoiceMessageScreenModel.LAYOUT_TOO_SMALL_NOTICE, McUiPalette.TEXT_SECONDARY);
                case HELD_NOTICE -> drawLeft(g, rect, VoiceMessageScreenModel.HELD_SEND_BLOCKED_NOTICE, McUiPalette.TEXT_PRIMARY);
                case OVERLAY_PANEL -> {
                    if (panel.width() > 0 && panel.height() > 0) {
                        g.fill(panel.x(), panel.y(), panel.right(), panel.bottom(), 0x55000000);
                    }
                    McGuiChrome.drawTexturedContainerPanel(g, rect.x(), rect.y(), rect.width(), rect.height());
                    drawLeft(g, new Rect(rect.x() + 4, rect.y() + 3, Math.max(0, rect.width() - 8), 12), overlayQuestion(layout), McUiPalette.TEXT_PRIMARY);
                }
                case OVERLAY_CONFIRM, OVERLAY_CANCEL -> drawButton(
                        g, rect, labelFor(placed.element(), layout), hovered(rect, mouseX, mouseY), placed.enabled(), focusedElement == placed.element());
                default -> drawButton(
                        g, rect, labelFor(placed.element(), layout), hovered(rect, mouseX, mouseY), placed.enabled(), focusedElement == placed.element());
            }
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubled) {
        if (event.button() != 0) {
            return super.mouseClicked(event, doubled);
        }
        Result layout = currentLayout();
        lastHitLayout = layout;
        clampFocus(layout);
        Optional<Element> hit = layout.hitTest((int) Math.floor(event.x()), (int) Math.floor(event.y()));
        if (hit.isEmpty()) {
            return false;
        }
        Element element = hit.get();
        if (element == Element.HELD_NOTICE) {
            ChatVoiceUi.onHeldNoticeClicked(Minecraft.getInstance());
            return true;
        }
        boolean focusable = layout.element(element).map(PlacedElement::focusable).orElse(false);
        if (focusable) {
            focusedElement = element;
        }
        return executeElement(element, layout);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0.0) {
            return false;
        }
        Result layout = currentLayout();
        if (layout.maxScroll() <= 0) {
            return false;
        }
        int step = Math.max(1, (int) Math.round(Math.abs(scrollY))) * SCROLL_STEP_PX;
        int delta = scrollY > 0.0 ? -step : step;
        scrollOffset = Math.max(0, Math.min(layout.maxScroll(), layout.clampedScroll() + delta));
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int key = event.key();
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            ChatVoiceUi.handleBackFromScreen(Minecraft.getInstance());
            return true;
        }
        if (key == GLFW.GLFW_KEY_TAB) {
            moveFocus(event.hasShiftDown() ? -1 : 1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_UP) {
            moveFocus(-1);
            return true;
        }
        if (key == GLFW.GLFW_KEY_DOWN) {
            moveFocus(1);
            return true;
        }
        Result layout = currentLayout();
        lastLayout = layout;
        clampFocus(layout);
        if (key == GLFW.GLFW_KEY_PAGE_UP) {
            scrollBy(-Math.max(1, layout.viewportHeight()));
            return true;
        }
        if (key == GLFW.GLFW_KEY_PAGE_DOWN) {
            scrollBy(Math.max(1, layout.viewportHeight()));
            return true;
        }
        if (event.isConfirmation() || key == GLFW.GLFW_KEY_SPACE) {
            if (focusedElement != null) {
                lastHitLayout = layout;
                executeElement(focusedElement, layout);
            }
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        // Esc == Back (L1 resolveBack): may be rejected in ENCODING/SENDING.
        ChatVoiceUi.handleBackFromScreen(Minecraft.getInstance());
    }

    @Override
    public void removed() {
        // Unregister idempotently before the closeHandled guard, then fall
        // back to OTHER_SCREEN termination when nobody closed us properly.
        ChatVoiceUi.unregisterVoiceScreen(this);
        if (!closeHandled && !ChatVoiceUi.isTerminated()) {
            ChatVoiceUi.terminateExternal(VoiceMessageScreenModel.CloseReason.OTHER_SCREEN);
        }
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // --- Input dispatch -----------------------------------------------------------

    private void moveFocus(int delta) {
        Result layout = currentLayout();
        lastLayout = layout;
        clampFocus(layout);
        Optional<Element> next = VoiceMessageScreenLayout.moveFocus(layout, focusedElement, delta);
        if (next.isEmpty()) {
            return;
        }
        focusedElement = next.get();
        int reveal = VoiceMessageScreenLayout.scrollOffsetToReveal(layout, next.get());
        if (reveal != layout.clampedScroll()) {
            scrollOffset = reveal;
        }
    }

    private void scrollBy(int delta) {
        Result layout = currentLayout();
        scrollOffset = Math.max(0, Math.min(layout.maxScroll(), layout.clampedScroll() + delta));
    }

    private boolean executeElement(Element element, Result layout) {
        Minecraft client = Minecraft.getInstance();
        VoiceSignals signals = ChatVoiceUi.currentSignalsForScreen(width, height);
        State state = VoiceMessageScreenModel.resolve(signals);
        OverlayState overlay = ChatVoiceUi.overlayState();
        EnumSet<Action> allowed = VoiceMessageScreenModel.allowedActions(state, overlay, signals);
        if (element == Element.RETURN) {
            // Back resolution (not the raw RETURN action): preview-family
            // RETURN opens DISCARD_CONFIRM, SEND_UNKNOWN opens HOLD_CONFIRM.
            return ChatVoiceUi.handleBackFromScreen(client);
        }
        Action action = actionFor(element, overlay);
        if (action != null && !allowed.contains(action)) {
            return true;
        }
        switch (element) {
            case START_RECORDING -> {
                Result atZero =
                        VoiceMessageScreenLayout.computeLayout(
                                width,
                                height,
                                State.IDLE,
                                signals.layoutInsufficient(),
                                0,
                                OverlayState.none(State.IDLE),
                                signals.hasHeld(),
                                false);
                if (VoiceMessageScreenModel.canStartRecording(signals, atZero.isVisible(Element.START_RECORDING))) {
                    ChatVoiceUi.startFromScreen(client);
                }
            }
            case STOP_RECORDING -> ChatVoiceUi.stopRecordingFromScreen(client);
            case CANCEL_STARTING -> ChatVoiceUi.cancelStartingFromScreen();
            case PLAY_PREVIEW -> ChatVoiceUi.playPreviewFromScreen(client);
            case STOP_PREVIEW -> ChatVoiceUi.stopPreviewFromScreen();
            case SEND, RESEND -> ChatVoiceUi.sendFromScreen(client);
            case RE_RECORD -> ChatVoiceUi.rerecordFromScreen(client);
            case DISCARD -> {
                ChatVoiceUi.openDiscardConfirmFromScreen();
                focusedElement = Element.OVERLAY_CANCEL;
            }
            case RECHECK -> ChatVoiceUi.recheckFromScreen(client);
            case HOLD_CLOSE -> {
                ChatVoiceUi.openHoldConfirmFromScreen();
                focusedElement = Element.OVERLAY_CANCEL;
            }
            case RETURN -> ChatVoiceUi.handleBackFromScreen(client);
            case OVERLAY_CANCEL -> {
                ChatVoiceUi.cancelOverlayFromScreen();
                focusedElement = null;
                clampFocus(currentLayout());
            }
            case OVERLAY_CONFIRM -> {
                if (overlay.overlay() == Overlay.DISCARD_CONFIRM) {
                    ChatVoiceUi.confirmDiscardFromScreen(client);
                } else if (overlay.overlay() == Overlay.HOLD_CONFIRM) {
                    ChatVoiceUi.confirmHoldCloseFromScreen();
                }
            }
            default -> {
                // Non-button elements are not executable.
            }
        }
        return true;
    }

    private static Action actionFor(Element element, OverlayState overlay) {
        return switch (element) {
            case START_RECORDING -> Action.START_RECORDING;
            case STOP_RECORDING -> Action.STOP_RECORDING;
            case CANCEL_STARTING -> Action.CANCEL_STARTING;
            case PLAY_PREVIEW -> Action.PLAY_PREVIEW;
            case STOP_PREVIEW -> Action.STOP_PREVIEW;
            case SEND -> Action.SEND;
            case RESEND -> Action.RESEND;
            case RE_RECORD -> Action.RE_RECORD;
            case DISCARD -> Action.OPEN_DISCARD_CONFIRM;
            case RECHECK -> Action.RECHECK;
            case HOLD_CLOSE -> Action.OPEN_HOLD_CONFIRM;
            case RETURN -> Action.RETURN;
            case OVERLAY_CONFIRM -> overlay.overlay() == Overlay.HOLD_CONFIRM
                    ? Action.HOLD_CLOSE_CONFIRMED
                    : Action.DISCARD_CONFIRMED;
            case OVERLAY_CANCEL -> Action.CANCEL_OVERLAY;
            default -> null;
        };
    }

    // --- Drawing --------------------------------------------------------------------

    private String statusText(Result layout) {
        String notice = ChatVoiceUi.localNoticeForScreen();
        if (notice != null && !notice.isBlank()) {
            return notice;
        }
        return switch (layout.state()) {
            case IDLE -> "録音を押して開始";
            case STARTING -> "準備中…";
            case RECORDING -> "録音中 "
                    + ChatVoiceUi.recordingTimeLabelForScreen()
                    + " / "
                    + VoiceTime.format(VoiceSessionModel.MAX_DURATION_MS);
            case ENCODING -> "変換中…";
            case PREVIEW -> "プレビュー " + VoiceTime.format(Math.max(0L, ChatVoiceUi.previewDurationMsForTest()));
            case PREVIEW_PLAYING -> "試聴中 " + VoiceTime.format(Math.max(0L, ChatVoiceUi.previewDurationMsForTest()));
            case SENDING -> "送信中…";
            case SEND_FAILED -> "送信に失敗しました（未送信）";
            case SEND_UNKNOWN -> "送信結果を確認できません（未送信の可能性）";
            case SEND_RECHECKING -> "状態を確認中…";
            case TERMINATED -> "";
        };
    }

    private String overlayQuestion(Result layout) {
        return layout.overlay() == Overlay.HOLD_CONFIRM
                ? "未送信の可能性がある音声を保留して閉じますか？"
                : "未送信の音声を破棄しますか？";
    }

    private String labelFor(Element element, Result layout) {
        return switch (element) {
            case START_RECORDING -> "録音開始";
            case STOP_RECORDING -> "停止";
            case CANCEL_STARTING -> "開始取消";
            case PLAY_PREVIEW -> "試聴";
            case STOP_PREVIEW -> "試聴停止";
            case SEND -> "送信";
            case RESEND -> "再送信";
            case RE_RECORD -> "再録音";
            case DISCARD -> "破棄";
            case RECHECK -> "状態を再確認";
            case HOLD_CLOSE -> "保留して閉じる";
            case RETURN -> "戻る";
            case OVERLAY_CONFIRM -> layout.overlay() == Overlay.HOLD_CONFIRM ? "保留して閉じる" : "破棄する";
            case OVERLAY_CANCEL -> "やめる";
            default -> "";
        };
    }

    private void drawWaveform(GuiGraphicsExtractor g, Rect well) {
        if (well.width() <= 0 || well.height() <= 0) {
            return;
        }
        McGuiChrome.drawDarkCounter(g, well.x(), well.y(), well.width(), well.height());
        byte[] wave = ChatVoiceUi.previewWaveformForScreen();
        int bins = VoiceOggEncoder.WAVEFORM_BINS;
        int slotW = Math.max(1, well.width() / bins);
        int centerY = well.y() + well.height() / 2;
        int maxHalf = Math.max(1, well.height() / 2 - 1);
        for (int i = 0; i < bins; i++) {
            int value = wave != null && i < wave.length ? wave[i] & 0xFF : 0;
            int half = 1 + (int) Math.round(value / 255.0 * maxHalf);
            int x = well.x() + i * slotW;
            int barW = Math.max(1, slotW - 1);
            if (x + barW > well.right() - 1) {
                break;
            }
            g.fill(x, centerY - half, x + barW, centerY + half, McUiPalette.BAR_GOOD);
        }
        if (ChatVoiceUi.isRecordingForScreen()) {
            String elapsed = ChatVoiceUi.recordingTimeLabelForScreen();
            int tx = well.x() + Math.max(2, (well.width() - font.width(elapsed)) / 2);
            g.text(font, elapsed, tx, well.y() + Math.max(1, (well.height() - 8) / 2), McUiPalette.TEXT_PRIMARY, false);
        }
    }

    private void drawButton(GuiGraphicsExtractor g, Rect rect, String label, boolean hovered, boolean enabled, boolean focused) {
        if (rect.width() <= 0 || rect.height() <= 0) {
            return;
        }
        int bg;
        int outline;
        int textColor;
        if (!enabled) {
            bg = McUiPalette.DISABLED_BTN_BG;
            outline = McUiPalette.DISABLED_BTN_OUTLINE;
            textColor = McUiPalette.DISABLED_BTN_TEXT;
        } else {
            bg = hovered ? McUiPalette.SLOT_TILE_HOVER : McUiPalette.SLOT_TILE_BG;
            outline = hovered ? McUiPalette.CARD_OUTLINE_HOVER : McUiPalette.CARD_OUTLINE;
            textColor = McUiPalette.TEXT_PRIMARY;
        }
        g.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), bg);
        g.outline(rect.x(), rect.y(), rect.width(), rect.height(), outline);
        if (focused) {
            g.outline(rect.x() - 1, rect.y() - 1, rect.width() + 2, rect.height() + 2, McUiPalette.TEXT_TITLE);
        }
        String shown = trimToWidth(label, Math.max(8, rect.width() - 4));
        int tx = rect.x() + Math.max(1, (rect.width() - font.width(shown)) / 2);
        int ty = rect.y() + Math.max(1, (rect.height() - 8) / 2);
        g.text(font, shown, tx, ty, textColor, false);
    }

    private void drawCentered(GuiGraphicsExtractor g, Rect rect, String text, int color) {
        String shown = trimToWidth(text, Math.max(8, rect.width() - 4));
        int tx = rect.x() + Math.max(1, (rect.width() - font.width(shown)) / 2);
        int ty = rect.y() + Math.max(1, (rect.height() - 8) / 2);
        g.text(font, shown, tx, ty, color, false);
    }

    private void drawLeft(GuiGraphicsExtractor g, Rect rect, String text, int color) {
        String shown = trimToWidth(text, Math.max(8, rect.width() - 4));
        g.text(font, shown, rect.x() + 2, rect.y() + Math.max(1, (rect.height() - 8) / 2), color, false);
    }

    private String trimToWidth(String text, int maxWidth) {
        if (text == null || font == null || maxWidth <= 0 || font.width(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    private static boolean hovered(Rect rect, int mouseX, int mouseY) {
        return rect.contains(mouseX, mouseY);
    }

    // --- Test hooks (L5) ------------------------------------------------------------

    /** Last layout actually rendered (single source for draw/hit/focus rects). */
    public Result lastLayoutForTest() {
        return lastLayout;
    }

    /** Visible rect used for drawing in the last render, for {@code element}. */
    public Optional<Rect> lastRenderRectForTest(Element element) {
        return rectOf(lastLayout, element);
    }

    /** Visible rect of the focused element in the last render. */
    public Optional<Rect> lastRenderRectForTest() {
        return rectOf(lastLayout, focusedElement);
    }

    /** Visible rect used for hit-testing at the last click/key execution, for {@code element}. */
    public Optional<Rect> lastHitRectForTest(Element element) {
        return rectOf(lastHitLayout, element);
    }

    /** Visible rect of the focused element at the last hit test. */
    public Optional<Rect> lastHitRectForTest() {
        return rectOf(lastHitLayout, focusedElement);
    }

    /** Visible rect of the focused element in the last rendered layout. */
    public Optional<Rect> lastFocusRectForTest() {
        return rectOf(lastLayout, focusedElement);
    }

    /** Visible rect for {@code element} in the last rendered layout. */
    public Optional<Rect> lastFocusRectForTest(Element element) {
        return rectOf(lastLayout, element);
    }

    public Element focusedElementForTest() {
        return focusedElement;
    }

    public int scrollOffsetForTest() {
        return scrollOffset;
    }

    public long screenInstanceIdForTest() {
        return screenInstanceId;
    }

    private static Optional<Rect> rectOf(Result result, Element element) {
        if (result == null || element == null) {
            return Optional.empty();
        }
        return result.element(element).map(PlacedElement::visibleRect).filter(rect -> !rect.isEmpty());
    }
}
