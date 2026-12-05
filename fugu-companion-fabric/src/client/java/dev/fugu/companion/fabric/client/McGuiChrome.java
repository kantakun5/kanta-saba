package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.ui.McUiPalette;
import net.minecraft.client.gui.GuiGraphicsExtractor;

/**
 * Reusable Minecraft 26.2 {@link GuiGraphicsExtractor} chrome primitives implementing the vanilla
 * {@code /menu} ({@code generic_54.png}) stone container, 18x18 slots, stone cards, 3D stage
 * well, and parchment speech box specification from {@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md}.
 */
public final class McGuiChrome {
    private McGuiChrome() {}

    public static void drawScreenBackdrop(GuiGraphicsExtractor g, int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        g.fillGradient(0, 0, width, height, McUiPalette.SCREEN_DIM_TOP, McUiPalette.SCREEN_DIM_BOTTOM);
    }

    public static void drawContainerPanel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w < 8 || h < 8) {
            g.fill(x, y, x + w, y + h, McUiPalette.PANEL_BG);
            g.outline(x, y, w, h, McUiPalette.PANEL_OUTLINE);
            return;
        }
        // Interior stone fill
        g.fill(x + 3, y + 3, x + w - 3, y + h - 3, McUiPalette.PANEL_BG);

        // 2px top & left white bevel + inner top-left corner dot
        g.fill(x + 2, y + 1, x + w - 3, y + 3, McUiPalette.PANEL_BEVEL_LIGHT);
        g.fill(x + 1, y + 2, x + 3, y + h - 3, McUiPalette.PANEL_BEVEL_LIGHT);
        g.fill(x + 3, y + 3, x + 4, y + 4, McUiPalette.PANEL_BEVEL_LIGHT);

        // 2px bottom & right dark gray bevel + inner bottom-right corner dot
        g.fill(x + 3, y + h - 3, x + w - 2, y + h - 1, McUiPalette.PANEL_BEVEL_DARK);
        g.fill(x + w - 3, y + 3, x + w - 1, y + h - 2, McUiPalette.PANEL_BEVEL_DARK);
        g.fill(x + w - 4, y + h - 4, x + w - 3, y + h - 3, McUiPalette.PANEL_BEVEL_DARK);

        // Top-right and bottom-left neutral bevel transition seams
        g.fill(x + w - 3, y + 2, x + w - 2, y + 3, McUiPalette.PANEL_BG);
        g.fill(x + 2, y + h - 3, x + 3, y + h - 2, McUiPalette.PANEL_BG);

        // Outer 1px #000000 cut-corner border
        g.fill(x + 2, y, x + w - 3, y + 1, McUiPalette.PANEL_OUTLINE);
        g.fill(x + 3, y + h - 1, x + w - 2, y + h, McUiPalette.PANEL_OUTLINE);
        g.fill(x, y + 2, x + 1, y + h - 3, McUiPalette.PANEL_OUTLINE);
        g.fill(x + w - 1, y + 3, x + w, y + h - 2, McUiPalette.PANEL_OUTLINE);

        // 6 cut-corner diagonal pixels matching generic_54.png
        g.fill(x + 1, y + 1, x + 2, y + 2, McUiPalette.PANEL_OUTLINE);
        g.fill(x + w - 3, y + 1, x + w - 2, y + 2, McUiPalette.PANEL_OUTLINE);
        g.fill(x + w - 2, y + 2, x + w - 1, y + 3, McUiPalette.PANEL_OUTLINE);
        g.fill(x + 1, y + h - 3, x + 2, y + h - 2, McUiPalette.PANEL_OUTLINE);
        g.fill(x + 2, y + h - 2, x + 3, y + h - 1, McUiPalette.PANEL_OUTLINE);
        g.fill(x + w - 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.PANEL_OUTLINE);
    }

    public static void drawInsetWell(GuiGraphicsExtractor g, int x, int y, int w, int h, int fillArgb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w < 3 || h < 3) {
            g.fill(x, y, x + w, y + h, fillArgb);
            return;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fillArgb);
        g.fill(x, y, x + w - 1, y + 1, McUiPalette.SLOT_SHADOW);
        g.fill(x, y + 1, x + 1, y + h - 1, McUiPalette.SLOT_SHADOW);
        g.fill(x + 1, y + h - 1, x + w, y + h, McUiPalette.SLOT_LIGHT);
        g.fill(x + w - 1, y + 1, x + w, y + h - 1, McUiPalette.SLOT_LIGHT);
        g.fill(x + w - 1, y, x + w, y + 1, fillArgb);
        g.fill(x, y + h - 1, x + 1, y + h, fillArgb);
    }

    public static void drawItemSlot(GuiGraphicsExtractor g, int x, int y, boolean hovered) {
        drawInsetWell(g, x, y, 18, 18, McUiPalette.WELL_BG);
        if (hovered) {
            g.fill(x + 1, y + 1, x + 17, y + 17, McUiPalette.SLOT_HOVER_OVERLAY);
        }
    }

    public static void drawStoneCard(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            boolean hovered,
            boolean disabled,
            int accentRibbonArgb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int bg =
                disabled
                        ? McUiPalette.CARD_BG_DISABLED
                        : (hovered ? McUiPalette.CARD_BG_HOVER : McUiPalette.CARD_BG);
        int outline =
                (hovered && !disabled)
                        ? McUiPalette.CARD_OUTLINE_HOVER
                        : McUiPalette.CARD_OUTLINE;
        if (w < 4 || h < 4) {
            g.fill(x, y, x + w, y + h, bg);
            g.outline(x, y, w, h, outline);
            return;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        if (!disabled) {
            g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.CARD_BEVEL_LIGHT);
            g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.CARD_BEVEL_LIGHT);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.CARD_BEVEL_DARK);
            g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.CARD_BEVEL_DARK);
        }
        g.outline(x, y, w, h, outline);
        if (accentRibbonArgb != McUiPalette.ACCENT_NONE && w >= 8 && h >= 6) {
            g.fill(x + 2, y + 2, x + 4, y + h - 2, accentRibbonArgb);
        }
    }

    public static void drawStageWell(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w < 3 || h < 3) {
            g.fillGradient(x, y, x + w, y + h, McUiPalette.STAGE_BG_TOP, McUiPalette.STAGE_BG_BOTTOM);
            return;
        }
        drawInsetWell(g, x, y, w, h, McUiPalette.STAGE_BG_TOP);
        g.fillGradient(
                x + 1,
                y + 1,
                x + w - 1,
                y + h - 1,
                McUiPalette.STAGE_BG_TOP,
                McUiPalette.STAGE_BG_BOTTOM);
        if (w >= 24 && h >= 28) {
            int cx = x + w / 2;
            int rx = Math.max(10, w / 4);
            int floorY = y + h - 16;
            if (floorY > y + 4) {
                g.fill(cx - rx, floorY - 2, cx + rx, floorY + 2, McUiPalette.STAGE_FLOOR_SHADOW);
                int rxInner = Math.max(6, rx * 2 / 3);
                g.fill(
                        cx - rxInner,
                        floorY - 1,
                        cx + rxInner,
                        floorY + 1,
                        McUiPalette.STAGE_FLOOR_SHADOW);
            }
        }
    }

    public static void drawParchmentSpeechBox(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int pointerX, boolean highlighted) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int border = highlighted ? McUiPalette.PARCHMENT_THINKING : McUiPalette.PARCHMENT_BORDER;
        if (w < 6 || h < 6) {
            g.fill(x, y, x + w, y + h, McUiPalette.PARCHMENT_BG);
            g.outline(x, y, w, h, border);
            return;
        }
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, McUiPalette.PARCHMENT_BG);
        g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.PARCHMENT_LIGHT);
        g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.PARCHMENT_LIGHT);
        g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.PARCHMENT_SHADOW);
        g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.PARCHMENT_SHADOW);
        g.outline(x, y, w, h, border);

        if (w >= 15) {
            int px = Math.max(x + 7, Math.min(x + w - 8, pointerX));
            g.fill(px, y - 4, px + 1, y - 3, border);
            g.fill(px - 1, y - 3, px, y - 2, border);
            g.fill(px, y - 3, px + 1, y - 2, McUiPalette.PARCHMENT_LIGHT);
            g.fill(px + 1, y - 3, px + 2, y - 2, border);
            g.fill(px - 2, y - 2, px - 1, y - 1, border);
            g.fill(px - 1, y - 2, px + 2, y - 1, McUiPalette.PARCHMENT_BG);
            g.fill(px + 2, y - 2, px + 3, y - 1, border);
            g.fill(px - 3, y - 1, px - 2, y, border);
            g.fill(px - 2, y - 1, px + 3, y, McUiPalette.PARCHMENT_BG);
            g.fill(px + 3, y - 1, px + 4, y, border);
            // Seamlessly open pointer into the parchment body top edge
            g.fill(px - 2, y, px + 3, y + 2, McUiPalette.PARCHMENT_BG);
        }
    }

    public static void drawDarkCounter(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        drawInsetWell(g, x, y, w, h, McUiPalette.COUNTER_BG);
    }

    public static void drawProgressBar(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float ratio, int fillArgb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        drawInsetWell(g, x, y, w, h, McUiPalette.BAR_TRACK);
        int innerW = w - 2;
        int innerH = h - 2;
        if (innerW > 0 && innerH > 0) {
            float clamped = Math.max(0.0f, Math.min(1.0f, ratio));
            int fillW = Math.round(innerW * clamped);
            if (fillW > 0) {
                g.fill(x + 1, y + 1, x + 1 + fillW, y + h - 1, fillArgb);
                g.fill(x + 1, y + 1, x + 1 + fillW, y + 2, McUiPalette.BAR_HIGHLIGHT);
            }
        }
    }

    public static void drawActiveTabMarker(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) {
            return;
        }
        g.outline(x - 1, y - 1, w + 2, h + 2, McUiPalette.CARD_OUTLINE_HOVER);
        if (w >= 4 && h >= 4) {
            g.fill(x + 1, y + 1, x + w - 1, y + 2, McUiPalette.TAB_ACTIVE_LIGHT);
            g.fill(x, y + h - 2, x + w, y + h, McUiPalette.TAB_ACTIVE_GOLD);
        }
    }

    public static void drawDividerVertical(GuiGraphicsExtractor g, int x, int y, int h) {
        if (h <= 0) {
            return;
        }
        g.fill(x, y, x + 1, y + h, McUiPalette.DIVIDER_DARK);
        g.fill(x + 1, y, x + 2, y + h, McUiPalette.DIVIDER_LIGHT);
    }

    public static void drawDividerHorizontal(GuiGraphicsExtractor g, int x, int y, int w) {
        if (w <= 0) {
            return;
        }
        g.fill(x, y, x + w, y + 1, McUiPalette.DIVIDER_DARK);
        g.fill(x, y + 1, x + w, y + 2, McUiPalette.DIVIDER_LIGHT);
    }
}
