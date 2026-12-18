package dev.fugu.companion.fabric.media;

import dev.fugu.companion.client.emoji.EmojiPickerLayout;
import dev.fugu.companion.client.emoji.EmojiPickerLayout.Rect;

/**
 * Pure geometry for the chat voice button/panel (B-261). The voice button
 * (22x12, same size as the emoji button) sits immediately left of the emoji
 * button; the chat input is narrowed by the same amount so nothing overlaps.
 * On screens too narrow to fit both buttons plus a minimum input, the voice
 * button is hidden (zero-size rect) instead of overlapping anything.
 * The panel floats above the input on the left side, away from the emoji
 * picker (right side) and the autocomplete popup area.
 */
public final class VoiceUiLayout {
    public static final int BUTTON_WIDTH = EmojiPickerLayout.CHAT_BUTTON_WIDTH; // 22
    public static final int BUTTON_HEIGHT = EmojiPickerLayout.CHAT_BUTTON_HEIGHT; // 12
    public static final int BUTTON_GAP = 4; // voice button <-> emoji button
    public static final int INPUT_GAP = 6; // input right edge <-> voice button
    public static final int MIN_INPUT_WIDTH = 40;
    public static final int PANEL_WIDTH = 196;
    public static final int RECORDING_PANEL_HEIGHT = 34;
    public static final int PREVIEW_PANEL_HEIGHT = 46;
    private static final int PANEL_X = 4;
    private static final int INPUT_X = 4;
    private static final int PANEL_BUTTON_WIDTH = 44;
    private static final int PANEL_BUTTON_HEIGHT = 12;
    private static final int PANEL_BUTTON_GAP = 4;

    /** Full layout for one chat screen; {@code preview} selects the panel variant. */
    public record Geometry(
            Rect button,
            Rect input,
            Rect panel,
            Rect waveform,
            Rect stop,
            Rect cancel,
            Rect play,
            Rect send,
            Rect discard) {}

    private VoiceUiLayout() {}

    /** Full layout for one chat screen; {@code preview} selects the panel variant. */
    public static Geometry geometry(int screenWidth, int screenHeight, boolean preview) {
        return geometry(screenWidth, screenHeight, preview, false);
    }

    /**
     * Full layout aware of the emoji picker: when it is open, the panel is
     * narrowed so it never overlaps the picker panel, even on narrow screens.
     */
    public static Geometry geometry(int screenWidth, int screenHeight, boolean preview, boolean emojiPickerOpen) {
        Rect button = voiceButtonRect(screenWidth, screenHeight);
        Rect input = chatInputRect(screenWidth, screenHeight);
        Rect panel = panelRect(screenWidth, screenHeight, preview, emojiPickerOpen);
        return new Geometry(
                button,
                input,
                panel,
                waveformRect(panel),
                stopRect(panel),
                cancelRect(panel),
                playRect(panel),
                sendRect(panel),
                discardRect(panel));
    }

    public static Rect voiceButtonRect(int screenWidth, int screenHeight) {
        Rect emoji = EmojiPickerLayout.chatEmojiButtonRect(screenWidth, screenHeight);
        int x = emoji.x() - BUTTON_GAP - BUTTON_WIDTH;
        int minX = INPUT_X + MIN_INPUT_WIDTH + INPUT_GAP;
        if (x < minX) {
            return new Rect(0, 0, 0, 0);
        }
        return new Rect(x, emoji.y(), BUTTON_WIDTH, BUTTON_HEIGHT);
    }

    public static boolean voiceButtonVisible(int screenWidth, int screenHeight) {
        return voiceButtonRect(screenWidth, screenHeight).width() > 0;
    }

    /** Input width narrowed for the voice button when it is visible; original width otherwise. */
    public static int chatInputWidth(int screenWidth, int screenHeight) {
        int base = EmojiPickerLayout.chatInputWidth(screenWidth);
        if (!voiceButtonVisible(screenWidth, screenHeight)) {
            return base;
        }
        return Math.max(MIN_INPUT_WIDTH, base - BUTTON_WIDTH - BUTTON_GAP);
    }

    public static Rect chatInputRect(int screenWidth, int screenHeight) {
        int y = Math.max(2, screenHeight - 14);
        return new Rect(INPUT_X, y, chatInputWidth(screenWidth, screenHeight), 14);
    }

    public static Rect panelRect(int screenWidth, int screenHeight, boolean preview) {
        return panelRect(screenWidth, screenHeight, preview, false);
    }

    public static Rect panelRect(int screenWidth, int screenHeight, boolean preview, boolean emojiPickerOpen) {
        int inputY = chatInputRect(screenWidth, screenHeight).y();
        int wanted = preview ? PREVIEW_PANEL_HEIGHT : RECORDING_PANEL_HEIGHT;
        int avail = Math.max(0, inputY - 4);
        int h = Math.min(wanted, avail);
        // Clamp to the screen: never wider than the screen minus margins, so
        // narrow widths (320/360 and below) cannot overflow the right edge.
        int w = Math.min(PANEL_WIDTH, Math.max(1, screenWidth - 8));
        if (emojiPickerOpen) {
            int pickerX = EmojiPickerLayout.pickerLayout(screenWidth, screenHeight).panel().x();
            int cap = pickerX - PANEL_X - 4;
            if (cap >= 24) {
                w = Math.min(w, cap);
            }
        }
        int x = Math.max(0, Math.min(PANEL_X, Math.max(0, screenWidth - w)));
        int y = h > 0 ? inputY - h - 4 : 4;
        if (y < 4) {
            y = 4;
        }
        return new Rect(x, y, w, h);
    }

    public static Rect waveformRect(Rect panel) {
        if (panel.width() <= 0 || panel.height() <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        int h = Math.min(14, Math.max(0, panel.height() - 24));
        return new Rect(panel.x() + 6, panel.y() + 4, Math.max(0, panel.width() - 12), h);
    }

    /** Recording panel: stop button (second from right). */
    public static Rect stopRect(Rect panel) {
        return recordingButton(panel, 1);
    }

    /** Recording panel: cancel button (far right). */
    public static Rect cancelRect(Rect panel) {
        return recordingButton(panel, 0);
    }

    /** Preview panel: play/stop button (leftmost). */
    public static Rect playRect(Rect panel) {
        return previewButton(panel, 0);
    }

    /** Preview panel: send button (middle). */
    public static Rect sendRect(Rect panel) {
        return previewButton(panel, 1);
    }

    /** Preview panel: discard button (rightmost of the three). */
    public static Rect discardRect(Rect panel) {
        return previewButton(panel, 2);
    }

    /** Button width fitting {@code count} buttons inside the panel (shrinks on narrow panels). */
    private static int panelButtonWidth(Rect panel, int count) {
        int avail = panel.width() - 12 - (count - 1) * PANEL_BUTTON_GAP;
        if (avail <= 0) {
            return 0;
        }
        return Math.max(1, Math.min(PANEL_BUTTON_WIDTH, avail / count));
    }

    private static int panelButtonHeight(Rect panel) {
        return Math.min(PANEL_BUTTON_HEIGHT, Math.max(1, panel.height()));
    }

    private static Rect recordingButton(Rect panel, int fromRight) {
        if (panel.width() <= 0 || panel.height() <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        int bw = panelButtonWidth(panel, 2);
        if (bw <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        int bh = panelButtonHeight(panel);
        int x = panel.right() - 6 - bw - fromRight * (bw + PANEL_BUTTON_GAP);
        int y = panel.y() + Math.max(0, (panel.height() - bh) / 2);
        return new Rect(Math.max(panel.x(), x), y, bw, bh);
    }

    private static Rect previewButton(Rect panel, int index) {
        if (panel.width() <= 0 || panel.height() <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        int bw = panelButtonWidth(panel, 3);
        if (bw <= 0) {
            return new Rect(0, 0, 0, 0);
        }
        int bh = panelButtonHeight(panel);
        int x = panel.x() + 6 + index * (bw + PANEL_BUTTON_GAP);
        int y = Math.max(panel.y(), panel.bottom() - 6 - bh);
        return new Rect(x, y, bw, bh);
    }

    public static boolean intersects(Rect a, Rect b) {
        if (a == null || b == null || a.width() <= 0 || a.height() <= 0 || b.width() <= 0 || b.height() <= 0) {
            return false;
        }
        return a.x() < b.right() && b.x() < a.right() && a.y() < b.bottom() && b.y() < a.bottom();
    }
}
