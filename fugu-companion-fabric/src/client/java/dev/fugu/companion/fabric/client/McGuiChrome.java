package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.ui.McUiPalette;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Reusable Minecraft 26.2 {@link GuiGraphicsExtractor} chrome primitives and widgets implementing
 * the Plan C {@code /menu}-faithful design system ({@code docs/design/MINECRAFT-UI-DESIGN-SYSTEM.md}).
 */
public final class McGuiChrome {
    public static final Identifier STONE_BLOCK_TEX =
            Identifier.withDefaultNamespace("textures/block/stone.png");
    public static final Identifier SPRUCE_PLANKS_TEX =
            Identifier.withDefaultNamespace("textures/block/spruce_planks.png");
    public static final Identifier DARK_OAK_PLANKS_TEX =
            Identifier.withDefaultNamespace("textures/block/dark_oak_planks.png");
    public static final Identifier OAK_PLANKS_TEX =
            Identifier.withDefaultNamespace("textures/block/oak_planks.png");

    public static final Identifier SLOT_SPRITE =
            Identifier.withDefaultNamespace("container/slot");
    public static final Identifier SLOT_HL_BACK_SPRITE =
            Identifier.withDefaultNamespace("container/bundle/slot_highlight_back");
    public static final Identifier SLOT_HL_FRONT_SPRITE =
            Identifier.withDefaultNamespace("container/bundle/slot_highlight_front");
    public static final Identifier VILLAGER_XP_BG_SPRITE =
            Identifier.withDefaultNamespace("container/villager/experience_bar_background");
    public static final Identifier VILLAGER_XP_CUR_SPRITE =
            Identifier.withDefaultNamespace("container/villager/experience_bar_current");

    private static final ItemStack LANTERN_STACK = new ItemStack(Items.LANTERN);
    private static final ItemStack EMERALD_STACK = new ItemStack(Items.EMERALD);

    private McGuiChrome() {}

    public static void drawScreenBackdrop(GuiGraphicsExtractor g, int width, int height) {
        if (width <= 0 || height <= 0) {
            return;
        }
        g.fillGradient(0, 0, width, height, McUiPalette.SCREEN_DIM_TOP, McUiPalette.SCREEN_DIM_BOTTOM);
    }

    public static void drawTiledBlock(
            GuiGraphicsExtractor g,
            Identifier tex,
            int x,
            int y,
            int w,
            int h,
            int tileSize,
            int tintArgb) {
        if (w <= 0 || h <= 0 || tileSize <= 0) {
            return;
        }
        for (int ty = 0; ty < h; ty += tileSize) {
            int ch = Math.min(tileSize, h - ty);
            for (int tx = 0; tx < w; tx += tileSize) {
                int cw = Math.min(tileSize, w - tx);
                g.blit(
                        RenderPipelines.GUI_TEXTURED,
                        tex,
                        x + tx,
                        y + ty,
                        0.0f,
                        0.0f,
                        cw,
                        ch,
                        tileSize,
                        tileSize,
                        tintArgb);
            }
        }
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

    public static void drawTexturedContainerPanel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        drawContainerPanel(g, x, y, w, h);
        if (w > 6 && h > 6) {
            drawTiledBlock(g, STONE_BLOCK_TEX, x + 3, y + 3, w - 6, h - 6, 16, McUiPalette.STONE_GRAIN_TINT);
        }
    }

    public static void drawWoodHeaderBar(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int accentDyeArgb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w > 2 && h > 2) {
            drawTiledBlock(
                    g,
                    SPRUCE_PLANKS_TEX,
                    x + 1,
                    y + 1,
                    w - 2,
                    h - 2,
                    16,
                    McUiPalette.WOOD_HEADER_TINT);
        } else {
            g.fill(x, y, x + w, y + h, McUiPalette.WOOD_BEVEL_DARK);
        }
        if (w >= 4 && h >= 4) {
            g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.WOOD_BEVEL_LIGHT);
            g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.WOOD_BEVEL_LIGHT);
            g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.WOOD_BEVEL_DARK);
            g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.WOOD_BEVEL_DARK);
        }
        g.outline(x, y, w, h, McUiPalette.WOOD_BORDER_DARK);
        if (accentDyeArgb != McUiPalette.ACCENT_NONE && w >= 10 && h >= 8) {
            g.fill(x + 4, y + 3, x + 6, y + h - 3, accentDyeArgb);
        }
    }

    public static void drawLanternWoodStall(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w < 6 || h < 6) {
            drawStageWell(g, x, y, w, h);
            return;
        }
        int ix = x + 1;
        int iy = y + 1;
        int iw = w - 2;
        int ih = h - 2;

        // Back wall: dark oak planks
        drawTiledBlock(g, DARK_OAK_PLANKS_TEX, ix, iy, iw, ih, 16, McUiPalette.STALL_WALL_TINT);

        // Top awning beam: spruce planks
        int awningH = Math.min(10, Math.max(4, h / 6));
        drawTiledBlock(g, SPRUCE_PLANKS_TEX, ix, iy, iw, awningH, 16, McUiPalette.STALL_AWNING_TINT);
        if (iy + awningH < y + h - 1) {
            g.fill(ix, iy + awningH, ix + iw, iy + awningH + 1, McUiPalette.WOOD_BORDER_DARK);
        }

        // Bottom counter shelf: oak planks
        int counterH = Math.min(15, Math.max(6, h / 5));
        int counterY = y + h - 1 - counterH;
        if (counterY > iy + awningH + 2) {
            drawTiledBlock(g, OAK_PLANKS_TEX, ix, counterY, iw, counterH, 16, McUiPalette.STALL_COUNTER_TINT);
            g.fill(ix, counterY - 1, ix + iw, counterY, McUiPalette.WOOD_BORDER_DARK);
            g.fill(ix, counterY, ix + iw, counterY + 1, McUiPalette.WOOD_BEVEL_LIGHT);
        }

        // Hanging lantern + subtle warm amber glow (non-neon)
        if (w >= 64 && h >= 54) {
            int lx = x + 5;
            int ly = iy + awningH + 2;
            g.fill(lx + 7, iy + awningH + 1, lx + 9, ly + 2, McUiPalette.WOOD_BORDER_DARK);
            int glowTop = iy + awningH + 1;
            int glowBot = Math.max(glowTop + 1, counterY - 1);
            int lcx = lx + 8;
            int lcy = ly + 8;
            int[][] glowSteps = {
                {18, 13, 18, withAlpha(McUiPalette.STALL_LANTERN_GLOW_OUTER, 0x08)},
                {15, 11, 15, withAlpha(McUiPalette.STALL_LANTERN_GLOW_OUTER, 0x0C)},
                {12, 9, 12, withAlpha(McUiPalette.STALL_LANTERN_GLOW_OUTER, 0x10)},
                {9, 7, 9, withAlpha(McUiPalette.STALL_LANTERN_GLOW_INNER, 0x16)},
                {6, 5, 7, withAlpha(McUiPalette.STALL_LANTERN_GLOW_INNER, 0x1E)}
            };
            for (int[] step : glowSteps) {
                int gx0 = Math.max(ix, lcx - step[0]);
                int gy0 = Math.max(glowTop, lcy - step[1]);
                int gx1 = Math.min(ix + iw, lcx + step[0]);
                int gy1 = Math.min(glowBot, lcy + step[2]);
                if (gx0 < gx1 && gy0 < gy1) {
                    g.fill(gx0, gy0, gx1, gy1, step[3]);
                }
            }
            g.item(LANTERN_STACK, lx, ly);
        }

        // Grounded floor shadow on oak counter top
        if (w >= 24 && h >= 28) {
            int cx = x + w / 2;
            int rx = Math.max(10, w / 4);
            int shadowY = Math.max(iy + awningH + 4, counterY + 1);
            if (shadowY + 2 < y + h - 1) {
                g.fill(cx - rx, shadowY, cx + rx, shadowY + 2, McUiPalette.STAGE_FLOOR_SHADOW);
                int rxInner = Math.max(6, rx * 2 / 3);
                g.fill(cx - rxInner, shadowY, cx + rxInner, shadowY + 1, McUiPalette.STAGE_FLOOR_SHADOW);
            }
        }

        // Dark wood inset frame
        g.outline(x, y, w, h, McUiPalette.WOOD_BORDER_DARK);
        if (w >= 4 && h >= 4) {
            g.fill(ix, iy, ix + iw, iy + 1, McUiPalette.WOOD_BEVEL_LIGHT);
            g.fill(ix, y + h - 2, ix + iw, y + h - 1, McUiPalette.WOOD_BEVEL_DARK);
        }
    }

    public static void drawVillagerMoodBar(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float ratio, int mood) {
        if (w <= 0 || h <= 0) {
            return;
        }
        g.blitSprite(RenderPipelines.GUI_TEXTURED, VILLAGER_XP_BG_SPRITE, x, y, w, h);
        float clamped = Math.max(0.0f, Math.min(1.0f, ratio));
        int fillW = Math.round(w * clamped);
        if (fillW > 0) {
            int tint = mood >= 65 ? 0xFFFFFFFF : (mood >= 35 ? 0xFFFFD866 : 0xFFFF7A7A);
            g.enableScissor(x, y, x + fillW, y + h);
            try {
                g.blitSprite(RenderPipelines.GUI_TEXTURED, VILLAGER_XP_CUR_SPRITE, x, y, w, h, tint);
            } finally {
                g.disableScissor();
            }
        }
    }

    public static void drawVanillaItemSlot(
            GuiGraphicsExtractor g, int x, int y, boolean hovered, boolean locked) {
        if (hovered) {
            g.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_HL_BACK_SPRITE, x - 2, y - 2, 22, 22);
        }
        int tint = locked ? 0xFFC8C8C8 : 0xFFFFFFFF;
        g.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_SPRITE, x, y, 18, 18, tint);
    }

    public static void drawVanillaItemSlotOverlay(GuiGraphicsExtractor g, int x, int y, boolean hovered) {
        if (!hovered) {
            return;
        }
        g.fill(x + 1, y + 1, x + 17, y + 17, McUiPalette.SLOT_HOVER_OVERLAY);
        g.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT_HL_FRONT_SPRITE, x - 2, y - 2, 22, 22);
    }

    public static void drawDenseSlotTile(
            GuiGraphicsExtractor g, int x, int y, int w, int h, boolean hovered, boolean locked) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int bg = hovered
                ? McUiPalette.SLOT_TILE_HOVER
                : (locked ? McUiPalette.SLOT_TILE_LOCKED : McUiPalette.SLOT_TILE_BG);
        int outline = hovered
                ? McUiPalette.CARD_OUTLINE_HOVER
                : (locked ? McUiPalette.SLOT_TILE_LOCKED_OUTLINE : McUiPalette.SLOT_TILE_OUTLINE);
        g.fill(x, y, x + w, y + h, bg);
        g.outline(x, y, w, h, outline);
    }

    public static void drawMicroPriceTag(
            GuiGraphicsExtractor g,
            Font font,
            int x,
            int y,
            int w,
            int h,
            String text,
            int textArgb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        if (w >= 3 && h >= 3) {
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, McUiPalette.MICRO_TAG_BG);
            g.fill(x, y, x + w - 1, y + 1, McUiPalette.MICRO_TAG_SHADOW);
            g.fill(x, y + 1, x + 1, y + h - 1, McUiPalette.MICRO_TAG_SHADOW);
            g.fill(x + 1, y + h - 1, x + w, y + h, McUiPalette.MICRO_TAG_LIGHT);
            g.fill(x + w - 1, y + 1, x + w, y + h - 1, McUiPalette.MICRO_TAG_LIGHT);
            g.fill(x + w - 1, y, x + w, y + 1, McUiPalette.MICRO_TAG_BG);
            g.fill(x, y + h - 1, x + 1, y + h, McUiPalette.MICRO_TAG_BG);
        } else {
            g.fill(x, y, x + w, y + h, McUiPalette.MICRO_TAG_BG);
        }
        String safeText = text == null ? "" : text;
        int maxW = Math.max(4, w - 4);
        int textW = font.width(safeText);
        if (textW <= maxW) {
            int tx = x + Math.max(1, (w - textW) / 2);
            int ty = y + Math.max(1, (h - 7) / 2);
            g.text(font, safeText, tx, ty, textArgb, true);
            return;
        }
        float scale = Math.max(0.72f, (w - 4.0f) / textW);
        String shown =
                textW * scale <= maxW
                        ? safeText
                        : trimText(font, safeText, Math.max(4, (int) Math.floor(maxW / scale)));
        float scaledW = font.width(shown) * scale;
        float scaledH = 7.0f * scale;
        float tx = x + Math.max(1.0f, (w - scaledW) * 0.5f);
        float ty = y + Math.max(1.0f, (h - scaledH) * 0.5f);
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(tx, ty);
            pose.scale(scale, scale);
            g.text(font, shown, 0, 0, textArgb, true);
        } finally {
            pose.popMatrix();
        }
    }

    public static void drawBalancePillWithEmerald(
            GuiGraphicsExtractor g, Font font, int x, int y, int w, int h, String text) {
        if (w < 12 || h < 6) {
            return;
        }
        drawDarkCounter(g, x, y, w, h);
        int iconSize = 10;
        int ix = x + 3;
        int iy = y + Math.max(1, (h - iconSize) / 2);
        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(ix, iy);
            pose.scale(0.625f, 0.625f);
            g.item(EMERALD_STACK, 0, 0);
        } finally {
            pose.popMatrix();
        }
        int textLeft = ix + iconSize + 2;
        int maxTextW = Math.max(4, x + w - 3 - textLeft);
        String shown = trimText(font, text, maxTextW);
        int tx = x + w - 3 - font.width(shown);
        int ty = y + Math.max(1, (h - 8) / 2);
        g.text(font, shown, tx, ty, McUiPalette.DARK_GOLD, true);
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
        drawParchmentSpeechBox(g, x, y, w, h, pointerX, highlighted, true);
    }

    public static void drawParchmentSpeechBox(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            int pointerX,
            boolean highlighted,
            boolean showPointer) {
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

        if (showPointer && w >= 15) {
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

    private static int withAlpha(int argb, int alpha) {
        return ((alpha & 0xFF) << 24) | (argb & 0x00FFFFFF);
    }

    private static String trimText(Font font, String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    /**
     * Mojang Creative-Inventory top-attached stone tab button. Selected tab rises 2px and fuses
     * seamlessly 3px over the chest tray's top border with a warm oak gold trim.
     */
    public static final class McCreativeTabButton extends Button {
        private final BooleanSupplier selectedSupplier;

        public McCreativeTabButton(
                int x,
                int y,
                int width,
                int height,
                Component message,
                OnPress onPress,
                BooleanSupplier selectedSupplier) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
            this.selectedSupplier = selectedSupplier != null ? selectedSupplier : () -> false;
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            boolean selected = selectedSupplier.getAsBoolean();
            boolean hovered = this.active && this.isHoveredOrFocused();
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w < 6 || h < 6) {
                return;
            }
            Font font = Minecraft.getInstance().font;
            String label = trimLabel(font, getMessage().getString(), Math.max(8, w - 4));
            if (selected) {
                int ty = y - 2;
                int th = h + 5;
                g.fill(x + 1, ty + 1, x + w - 1, ty + th, McUiPalette.PANEL_BG);
                // Cut-corner outer border (open bottom so it fuses with rightPane top bevel)
                g.fill(x + 2, ty, x + w - 2, ty + 1, McUiPalette.PANEL_OUTLINE);
                g.fill(x + 1, ty + 1, x + 2, ty + 2, McUiPalette.PANEL_OUTLINE);
                g.fill(x + w - 2, ty + 1, x + w - 1, ty + 2, McUiPalette.PANEL_OUTLINE);
                g.fill(x, ty + 2, x + 1, y + h, McUiPalette.PANEL_OUTLINE);
                g.fill(x + w - 1, ty + 2, x + w, y + h, McUiPalette.PANEL_OUTLINE);
                // Warm oak gold top trim + light inner highlight + side bevel
                g.fill(x + 2, ty + 1, x + w - 2, ty + 2, McUiPalette.CREATIVE_TAB_GOLD);
                g.fill(x + 1, ty + 2, x + w - 2, ty + 3, McUiPalette.TAB_ACTIVE_LIGHT);
                g.fill(x + 1, ty + 3, x + 2, y + h, McUiPalette.PANEL_BEVEL_LIGHT);
                g.fill(x + w - 2, ty + 2, x + w - 1, y + h, McUiPalette.PANEL_BEVEL_DARK);

                int tx = x + Math.max(2, (w - font.width(label)) / 2);
                int labelY = ty + Math.max(2, (h + 2 - 8) / 2);
                g.text(font, label, tx, labelY, McUiPalette.TEXT_PRIMARY, false);
            } else {
                int bg =
                        !this.active
                                ? McUiPalette.DISABLED_BTN_BG
                                : (hovered ? McUiPalette.CREATIVE_TAB_HOVER : McUiPalette.CREATIVE_TAB_INACTIVE);
                g.fill(x + 1, y + 1, x + w - 1, y + h, bg);
                g.fill(x + 2, y, x + w - 2, y + 1, McUiPalette.PANEL_OUTLINE);
                g.fill(x + 1, y + 1, x + 2, y + 2, McUiPalette.PANEL_OUTLINE);
                g.fill(x + w - 2, y + 1, x + w - 1, y + 2, McUiPalette.PANEL_OUTLINE);
                g.fill(x, y + 2, x + 1, y + h, McUiPalette.PANEL_OUTLINE);
                g.fill(x + w - 1, y + 2, x + w, y + h, McUiPalette.PANEL_OUTLINE);
                g.fill(
                        x + 2,
                        y + 1,
                        x + w - 2,
                        y + 2,
                        hovered ? McUiPalette.CARD_BEVEL_LIGHT : McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 1, y + 2, x + 2, y + h, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + w - 2, y + 2, x + w - 1, y + h, McUiPalette.CARD_BEVEL_DARK);

                int tx = x + Math.max(2, (w - font.width(label)) / 2);
                int labelY = y + Math.max(2, (h - 8) / 2);
                int col = this.active ? McUiPalette.TEXT_TITLE : McUiPalette.DISABLED_BTN_TEXT;
                g.text(font, label, tx, labelY, col, false);
            }
        }
    }

    /**
     * Vanilla button whose disabled state renders as a gentle light-stone button on {@code #C6C6C6}
     * instead of Mojang's heavy near-black disabled slab.
     */
    public static final class McLightDisabledButton extends Button {
        public McLightDisabledButton(
                int x, int y, int width, int height, Component message, OnPress onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
            if (this.active) {
                this.extractDefaultSprite(g);
                this.extractDefaultLabel(
                        g.textRendererForWidget(this, GuiGraphicsExtractor.HoveredTextEffects.NONE));
                return;
            }
            int x = getX();
            int y = getY();
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) {
                return;
            }
            g.fill(x, y, x + w, y + h, McUiPalette.DISABLED_BTN_BG);
            g.outline(x, y, w, h, McUiPalette.DISABLED_BTN_OUTLINE);
            if (w >= 4 && h >= 4) {
                g.fill(x + 1, y + 1, x + w - 2, y + 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 1, y + 2, x + 2, y + h - 2, McUiPalette.DISABLED_BTN_LIGHT);
                g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, McUiPalette.DISABLED_BTN_DARK);
                g.fill(x + w - 2, y + 2, x + w - 1, y + h - 2, McUiPalette.DISABLED_BTN_DARK);
            }
            Font font = Minecraft.getInstance().font;
            String label = trimLabel(font, getMessage().getString(), Math.max(8, w - 4));
            int tx = x + Math.max(2, (w - font.width(label)) / 2);
            int ty = y + Math.max(1, (h - 8) / 2);
            g.text(font, label, tx, ty, McUiPalette.DISABLED_BTN_TEXT, false);
        }
    }

    private static String trimLabel(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        int ellW = font.width("…");
        if (maxWidth <= ellW) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, maxWidth - ellW) + "…";
    }
}
