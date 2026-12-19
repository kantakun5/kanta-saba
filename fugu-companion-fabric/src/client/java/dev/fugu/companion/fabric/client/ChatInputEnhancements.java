package dev.fugu.companion.fabric.client;

import dev.fugu.companion.fabric.client.mixin.MultilineChatAccessor;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.input.KeyEvent;

/**
 * B-288 wiring for the multiline chat input and Ctrl+V image paste, driven from
 * {@code ChatScreenMixin}. Only the chat screen's main input is enabled (registered in
 * {@link #onChatInit}); every other {@code EditBox} keeps vanilla single-line behaviour
 * via {@link EditBoxMixin}.
 *
 * <p>Key handling runs at the head of {@code ChatScreen.keyPressed}, before the emoji UI
 * and before vanilla (so Shift+Enter cannot be read as send/confirm): (a) Shift+Enter
 * inserts a newline and is consumed even when the 256-char cap refuses the insertion,
 * (b) Up/Down move between lines while a move is possible (Shift extends the selection)
 * and otherwise fall through to the existing autocomplete/history handling, (c) Ctrl+V
 * is handed to {@link FuguCompanionClient#pasteClipboardImageFromChat} and only consumed
 * when a clipboard image was actually taken, so plain text paste stays vanilla. All of
 * this applies only while the main input itself is focused and editable; with the emoji
 * search box focused (or in any other screen) nothing is intercepted.
 */
public final class ChatInputEnhancements {

    private static final Set<EditBox> MULTILINE_INPUTS =
            Collections.newSetFromMap(new WeakHashMap<>());

    private ChatInputEnhancements() {}

    public static boolean isMultilineEnabled(EditBox input) {
        return input != null && MULTILINE_INPUTS.contains(input);
    }

    /** Enables multiline on the chat main input and lays it out for its initial value. */
    public static void onChatInit(ChatScreen screen, EditBox input) {
        if (screen == null || input == null) {
            return;
        }
        MULTILINE_INPUTS.add(input);
        syncLayout(screen, input);
    }

    public static void onChatRemoved(EditBox input) {
        if (input != null) {
            MULTILINE_INPUTS.remove(input);
        }
    }

    /** Recomputes the input Y/height from the current line count (width is left alone). */
    public static void syncLayout(ChatScreen screen, EditBox input) {
        if (screen == null || !isMultilineEnabled(input)) {
            return;
        }
        int lineHeight = lineHeight(screen);
        int totalLines = ChatMultilineText.lineCount(input.getValue());
        int visible = ChatMultilineText.visibleRows(totalLines, screen.height, lineHeight);
        int y = ChatMultilineText.widgetY(screen.height, visible, lineHeight);
        int height = ChatMultilineText.widgetHeight(visible, lineHeight);
        if (input.getY() != y) {
            input.setY(y);
        }
        if (input.getHeight() != height) {
            input.setHeight(height);
        }
    }

    /** Called on every chat edit so the panel follows the line count. */
    public static void onEdited(ChatScreen screen, EditBox input) {
        syncLayout(screen, input);
    }

    /**
     * Draws the extended background above the vanilla strip. Runs at the head of
     * {@code ChatScreen.extractRenderState}; for a single row the vanilla fill already
     * covers the exact same rectangle, so nothing extra is drawn.
     */
    public static void renderBackground(
            ChatScreen screen, EditBox input, GuiGraphicsExtractor graphics) {
        if (screen == null || graphics == null || !isMultilineEnabled(input)) {
            return;
        }
        syncLayout(screen, input);
        int panelTop = input.getY() - ChatMultilineText.PANEL_TOP_PADDING_PX;
        int vanillaTop = screen.height - ChatMultilineText.BASE_WIDGET_HEIGHT_PX - 2;
        if (panelTop >= vanillaTop) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.options == null) {
            return;
        }
        int color = client.options.getBackgroundColor(Integer.MIN_VALUE);
        graphics.fill(2, panelTop, screen.width - 2, screen.height - 2, color);
    }

    /**
     * Head-of-{@code keyPressed} handling for Shift+Enter, multiline Up/Down, and Ctrl+V
     * image paste. Returns {@code true} when the event was consumed here.
     */
    public static boolean onKeyPressed(ChatScreen screen, EditBox input, KeyEvent event) {
        if (screen == null || input == null || event == null) {
            return false;
        }
        // Main input only: with the emoji search box focused the main input is unfocused,
        // and a non-editable input must keep vanilla paste behaviour.
        if (!input.isFocused() || !input.canConsumeInput()) {
            return false;
        }
        if (isShiftEnter(event)) {
            // Consumed even when the cap refuses the newline, so it can never send.
            insertNewline(input);
            return true;
        }
        if (event.isUp() || event.isDown()) {
            return moveVertically(input, event);
        }
        if (event.isPaste()) {
            // True only when a clipboard image was taken over; false lets vanilla paste text.
            return FuguCompanionClient.pasteClipboardImageFromChat(Minecraft.getInstance());
        }
        return false;
    }

    private static boolean isShiftEnter(KeyEvent event) {
        return event.isConfirmation()
                && event.hasShiftDown()
                && !event.hasControlDown()
                && !event.hasAltDown();
    }

    private static boolean moveVertically(EditBox input, KeyEvent event) {
        if (!isMultilineEnabled(input) || event.hasControlDown() || event.hasAltDown()) {
            return false;
        }
        String value = input.getValue();
        if (ChatMultilineText.lineCount(value) <= 1) {
            return false;
        }
        int delta = event.isUp() ? -1 : 1;
        int newCursor = ChatMultilineText.verticalCursorOffset(value, input.getCursorPosition(), delta);
        if (newCursor < 0) {
            // Top/bottom edge: fall through to emoji autocomplete, command suggestions, history.
            return false;
        }
        input.setCursorPosition(newCursor);
        if (!event.hasShiftDown()) {
            input.setHighlightPos(newCursor);
        }
        return true;
    }

    /**
     * Inserts a newline at the selection, honouring the input's own max length. Returns
     * {@code false} (value unchanged) when the insertion would exceed the cap.
     */
    public static boolean insertNewline(EditBox input) {
        if (input == null) {
            return false;
        }
        try {
            MultilineChatAccessor accessor = (MultilineChatAccessor) (Object) input;
            ChatMultilineText.ReplacementResult result =
                    ChatMultilineText.insertNewline(
                            input.getValue(),
                            input.getCursorPosition(),
                            accessor.fugu$highlightPos(),
                            accessor.fugu$maxLength());
            if (result == null) {
                return false;
            }
            accessor.fugu$setValue(result.text());
            input.setCursorPosition(result.cursorPos());
            input.setHighlightPos(result.cursorPos());
            accessor.fugu$onValueChange(result.text());
            return true;
        } catch (Throwable t) {
            InlineThumbs.logFail("multiline newline insert", t);
            return false;
        }
    }

    private static int lineHeight(ChatScreen screen) {
        Font font = screen.getFont();
        return font != null && font.lineHeight > 0
                ? font.lineHeight
                : ChatMultilineText.DEFAULT_LINE_HEIGHT_PX;
    }
}
