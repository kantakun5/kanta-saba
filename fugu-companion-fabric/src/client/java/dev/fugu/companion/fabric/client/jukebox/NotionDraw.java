package dev.fugu.companion.fabric.client.jukebox;

import dev.fugu.jukebox.core.model.NotionPalette;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

/**
 * Notion White UI drawing primitives adhering strictly to {@link NotionPalette} and DESIGN.md.
 */
public final class NotionDraw {
    private NotionDraw() {}

    public static void fillRoundedRect(GuiGraphicsExtractor g, int x, int y, int w, int h, int radius, int argb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        int r = Math.min(radius, Math.min(w / 2, h / 2));
        if (r <= 0) {
            g.fill(x, y, x + w, y + h, argb);
            return;
        }
        // Center body
        g.fill(x, y + r, x + w, y + h - r, argb);
        // Stepped rounded top & bottom caps
        for (int i = 0; i < r; i++) {
            int dy = r - i;
            int inset = Math.max(0, r - (int) Math.round(Math.sqrt((double) r * r - (double) dy * dy)));
            g.fill(x + inset, y + i, x + w - inset, y + i + 1, argb);
            g.fill(x + inset, y + h - 1 - i, x + w - inset, y + h - i, argb);
        }
    }

    public static void drawCard(
            GuiGraphicsExtractor g, int x, int y, int w, int h, int radius, int fillArgb, int borderArgb) {
        fillRoundedRect(g, x, y, w, h, radius, borderArgb);
        if (w > 2 && h > 2) {
            fillRoundedRect(g, x + 1, y + 1, w - 2, h - 2, Math.max(0, radius - 1), fillArgb);
        }
    }

    public static void drawPill(
            GuiGraphicsExtractor g,
            Font font,
            int x,
            int y,
            int w,
            int h,
            String label,
            int fillArgb,
            int borderArgb,
            int textArgb) {
        drawCard(g, x, y, w, h, Math.min(NotionPalette.SMALL_RADIUS, h / 2), fillArgb, borderArgb);
        String clipped = trim(font, label, Math.max(0, w - 8));
        int tw = font.width(clipped);
        int tx = x + Math.max(4, (w - tw) / 2);
        int ty = y + Math.max(1, (h - font.lineHeight) / 2);
        g.text(font, clipped, tx, ty, textArgb, false);
    }

    public static void drawCover(
            GuiGraphicsExtractor g, Font font, Identifier textureId, int x, int y, int size) {
        g.fill(x - 1, y - 1, x + size + 1, y + size + 1, NotionPalette.HAIRLINE);
        if (textureId != null) {
            g.fill(x, y, x + size, y + size, NotionPalette.CANVAS);
            g.blit(
                    RenderPipelines.GUI_TEXTURED,
                    textureId,
                    x,
                    y,
                    0f,
                    0f,
                    size,
                    size,
                    size,
                    size,
                    size,
                    size);
        } else {
            g.fill(x, y, x + size, y + size, NotionPalette.SKY_TINT);
            if (font != null && size >= 12) {
                String note = "♪";
                int tw = font.width(note);
                g.text(
                        font,
                        note,
                        x + (size - tw) / 2,
                        y + (size - font.lineHeight) / 2,
                        NotionPalette.ACCENT_BLUE,
                        false);
            }
        }
    }

    public static void drawProgressBar(
            GuiGraphicsExtractor g, int x, int y, int w, int h, float progress, int trackArgb, int fillArgb) {
        if (w <= 0 || h <= 0) {
            return;
        }
        float clamped = Math.max(0f, Math.min(1f, Float.isFinite(progress) ? progress : 0f));
        g.fill(x, y, x + w, y + h, trackArgb);
        int fillW = Math.round(w * clamped);
        if (fillW > 0) {
            g.fill(x, y, x + fillW, y + h, fillArgb);
        }
    }

    public static void drawVisualizerBars(
            GuiGraphicsExtractor g,
            int x,
            int y,
            int w,
            int h,
            float[] levels,
            int count,
            int baseArgb,
            int peakArgb) {
        if (w <= 0 || h <= 0 || levels == null || count <= 0) {
            return;
        }
        int gap = count <= 8 ? 1 : 2;
        int barW = Math.max(1, (w - gap * (count - 1)) / count);
        int usedW = barW * count + gap * (count - 1);
        int startX = x + Math.max(0, (w - usedW) / 2);
        for (int i = 0; i < count; i++) {
            float level = i < levels.length && Float.isFinite(levels[i]) ? levels[i] : 0f;
            level = Math.max(0.05f, Math.min(1f, level));
            int barH = Math.max(1, Math.round(h * level));
            int bx = startX + i * (barW + gap);
            int by = y + h - barH;
            int color = level > 0.72f ? peakArgb : baseArgb;
            g.fill(bx, by, bx + barW, y + h, color);
        }
    }

    public static String trim(Font font, String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }
        if (font == null || font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

    public static String formatDuration(long ms) {
        long totalSec = Math.max(0L, ms / 1000L);
        long min = totalSec / 60L;
        long sec = totalSec % 60L;
        return min + ":" + (sec < 10 ? "0" : "") + sec;
    }
}
