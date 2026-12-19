package dev.fugu.companion.fabric.client;

import java.util.Random;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Monochrome 8x8 pixel icons for the chat input buttons (B-276): a
 * microphone for the voice button and one of five round faces for the emoji
 * button. Pixels are drawn with {@code fill} in the caller's single colour,
 * so no font or texture is involved.
 */
public final class ChatInputIcons {
    public static final int ICON_SIZE = 8;

    // Capsule head with side holder arms and a base bar.
    private static final String[] MIC_ROWS = {
        "...##...",
        "..####..",
        "..####..",
        "..####..",
        "#.####.#",
        "#.####.#",
        "#..##..#",
        ".######.",
    };

    // 0: SMILE, 1: GRIN, 2: WINK, 3: SURPRISED, 4: TONGUE.
    private static final String[][] FACE_ROWS = {
        {
            ".######.",
            "#......#",
            "#.#..#.#",
            "#......#",
            "#......#",
            "#.#..#.#",
            "#..##..#",
            ".######.",
        },
        {
            ".######.",
            "#......#",
            "#.#..#.#",
            "#......#",
            "#.####.#",
            "#.####.#",
            "#......#",
            ".######.",
        },
        {
            ".######.",
            "#......#",
            "#.#.##.#",
            "#......#",
            "#......#",
            "#..##..#",
            "#......#",
            ".######.",
        },
        {
            ".######.",
            "#......#",
            "#.#..#.#",
            "#.#..#.#",
            "#..##..#",
            "#..##..#",
            "#......#",
            ".######.",
        },
        {
            ".######.",
            "#......#",
            "#.#..#.#",
            "#......#",
            "#......#",
            "#.####.#",
            "#..##..#",
            ".######.",
        },
    };

    private ChatInputIcons() {}

    public static int iconSize() {
        return ICON_SIZE;
    }

    public static int faceCount() {
        return FACE_ROWS.length;
    }

    public static String[] micRows() {
        return MIC_ROWS.clone();
    }

    public static String[] faceRows(int index) {
        return FACE_ROWS[normalizeFaceIndex(index)].clone();
    }

    public static int clampFaceIndex(int index) {
        return Math.max(0, Math.min(index, FACE_ROWS.length - 1));
    }

    public static int pickFaceIndex(Random random) {
        return random == null ? 0 : random.nextInt(FACE_ROWS.length);
    }

    public static void drawMic(GuiGraphicsExtractor g, int x, int y, int width, int height, int argb) {
        drawRows(g, MIC_ROWS, x, y, width, height, argb);
    }

    public static void drawFace(
            GuiGraphicsExtractor g, int faceIndex, int x, int y, int width, int height, int argb) {
        drawRows(g, FACE_ROWS[normalizeFaceIndex(faceIndex)], x, y, width, height, argb);
    }

    private static int normalizeFaceIndex(int index) {
        return Math.floorMod(index, FACE_ROWS.length);
    }

    private static void drawRows(
            GuiGraphicsExtractor g, String[] rows, int x, int y, int width, int height, int argb) {
        if (g == null || width <= 0 || height <= 0) {
            return;
        }
        int ox = x + (width - ICON_SIZE) / 2;
        int oy = y + (height - ICON_SIZE) / 2;
        for (int r = 0; r < rows.length; r++) {
            String row = rows[r];
            for (int c = 0; c < row.length(); c++) {
                if (row.charAt(c) == '#') {
                    g.fill(ox + c, oy + r, ox + c + 1, oy + r + 1, argb);
                }
            }
        }
    }
}
