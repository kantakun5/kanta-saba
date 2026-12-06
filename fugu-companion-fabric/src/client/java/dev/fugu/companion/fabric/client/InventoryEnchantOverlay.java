package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.InventoryOverlayLayout;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.ui.McUiPalette;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import java.util.ArrayList;
import java.util.List;

/**
 * Equipped-enchant readout in the empty space left of the survival/creative inventory.
 * Content is pushed by Paper ({@code equip_enchants}) so true PDC levels show, not the 255 cap.
 */
public final class InventoryEnchantOverlay {
    private static final float TEXT_SCALE = 1.0f;
    private static final int LINE_ADVANCE = 9;
    private static final int PAD_X = InventoryOverlayLayout.ENCHANT_PAD_X;
    private static final int PAD_Y = InventoryOverlayLayout.ENCHANT_PAD_Y;
    private static final int INV_WIDTH = 176;
    private static final String CAPPED_LEGEND = "* = 頭打ち";

    private record StyledLine(String text, int color) {}

    private InventoryEnchantOverlay() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register(
                (client, screen, scaledWidth, scaledHeight) -> {
                    if (!isPlayerInventory(screen)) {
                        return;
                    }
                    ScreenEvents.afterExtract(screen)
                            .register(InventoryEnchantOverlay::afterExtract);
                });
    }

    private static void afterExtract(
            Screen screen,
            GuiGraphicsExtractor context,
            int mouseX,
            int mouseY,
            float tickProgress) {
        if (!CombatClientSettings.get().showInventoryStatsOverlay()) {
            return;
        }
        List<String> lines = CompanionHudState.get().equipPanelLines();
        if (lines.isEmpty()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.font == null) {
            return;
        }
        Font font = client.font;
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();
        InventoryOverlayLayout.Plan plan =
                InventoryRuneBuffOverlay.planLayout(screen, client, font, sw, sh);
        if (plan.enchantY() < 0 || plan.enchantMaxHeightPx() <= 0) {
            return;
        }
        int invLeft = InventoryRuneBuffOverlay.resolveInvLeft(screen, sw);
        int panelMaxW = invLeft - InventoryOverlayLayout.LEFT_PANEL_MARGIN_TOTAL;
        int innerMaxW = panelMaxW - PAD_X * 2;
        if (innerMaxW < InventoryOverlayLayout.ENCHANT_MIN_WIDTH) {
            return;
        }

        int x = InventoryOverlayLayout.LEFT_PANEL_X;
        int y = plan.enchantY();
        List<StyledLine> wrapped = wrap(font, lines, innerMaxW);
        if (wrapped.isEmpty()) {
            return;
        }
        int maxRows =
                InventoryOverlayLayout.maxLinesForHeight(
                        plan.enchantMaxHeightPx(), PAD_Y, LINE_ADVANCE);
        if (hasAsterisk(lines)) {
            List<StyledLine> legendLines = wrap(font, List.of(CAPPED_LEGEND), innerMaxW);
            if (!legendLines.isEmpty() && wrapped.size() + legendLines.size() <= maxRows) {
                wrapped.addAll(legendLines);
            }
        }
        List<StyledLine> fitted =
                fitLinesToMaxHeight(wrapped, plan.enchantMaxHeightPx(), font, innerMaxW);
        if (fitted.isEmpty()) {
            return;
        }
        List<StyledLine> rendered = new ArrayList<>(fitted.size());
        int maxTextPx = 0;
        for (StyledLine line : fitted) {
            String clamped = clampToWidth(font, line.text(), innerMaxW);
            rendered.add(new StyledLine(clamped, line.color()));
            maxTextPx = Math.max(maxTextPx, font.width(clamped));
        }
        int panelW =
                Math.min(
                        panelMaxW,
                        Math.max(InventoryOverlayLayout.MIN_PANEL_WIDTH, maxTextPx + PAD_X * 2));
        int panelH = panelHeightPx(rendered.size());

        McGuiChrome.drawContainerPanel(context, x, y, panelW, panelH);
        int row = 0;
        for (StyledLine line : rendered) {
            context.text(font, line.text(), x + PAD_X, y + PAD_Y + row, line.color(), false);
            row += LINE_ADVANCE;
        }
    }

    static int renderedHeightPx(Font font, int sw) {
        return renderedHeightPx(font, sw, (sw - INV_WIDTH) / 2);
    }

    static int renderedHeightPx(Font font, int sw, int invLeft) {
        if (!CombatClientSettings.get().showInventoryStatsOverlay() || font == null) {
            return 0;
        }
        List<String> lines = CompanionHudState.get().equipPanelLines();
        if (lines.isEmpty()) {
            return 0;
        }
        int panelMaxW = invLeft - InventoryOverlayLayout.LEFT_PANEL_MARGIN_TOTAL;
        int innerMaxW = panelMaxW - PAD_X * 2;
        if (innerMaxW < InventoryOverlayLayout.ENCHANT_MIN_WIDTH) {
            return 0;
        }
        List<StyledLine> wrapped = wrap(font, lines, innerMaxW);
        if (wrapped.isEmpty()) {
            return 0;
        }
        int totalLines = wrapped.size();
        if (hasAsterisk(lines)) {
            totalLines += wrap(font, List.of(CAPPED_LEGEND), innerMaxW).size();
        }
        return panelHeightPx(totalLines);
    }

    private static int panelHeightPx(int lineCount) {
        return InventoryOverlayLayout.enchantPanelHeightPx(
                lineCount, LINE_ADVANCE, TEXT_SCALE, PAD_Y);
    }

    private static List<StyledLine> fitLinesToMaxHeight(
            List<StyledLine> wrapped, int maxHeightPx, Font font, int innerMaxW) {
        return InventoryOverlayLayout.fitLines(
                wrapped,
                line -> line.color() == McUiPalette.TEXT_DANGER,
                line ->
                        InventoryOverlayLayout.isCurseLine(line.text())
                                && line.text().startsWith("—"),
                hidden ->
                        new StyledLine(
                                InventoryOverlayLayout.formatOverflowNotice(
                                        hidden, innerMaxW, font::width),
                                McUiPalette.TEXT_TITLE),
                maxHeightPx,
                LINE_ADVANCE,
                TEXT_SCALE,
                PAD_Y);
    }

    private static boolean hasAsterisk(List<String> lines) {
        for (String line : lines) {
            if (line != null && line.contains("*")) {
                return true;
            }
        }
        return false;
    }

    private static String clampToWidth(Font font, String text, int maxWidthPx) {
        if (text == null || text.isEmpty() || maxWidthPx <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidthPx) {
            return text;
        }
        return font.plainSubstrByWidth(text, maxWidthPx);
    }

    private static List<StyledLine> wrap(Font font, List<String> lines, int maxFontPx) {
        List<StyledLine> out = new ArrayList<>();
        int cap = Math.max(24, maxFontPx);
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            int lineColor = colorFor(line);
            if (font.width(line) <= cap) {
                out.add(new StyledLine(line, lineColor));
                continue;
            }
            if (line.contains("  ")) {
                wrapDoubleSpaceLine(font, line, cap, lineColor, out);
                continue;
            }
            appendCodepointWrapped(font, line, cap, lineColor, out);
        }
        return out;
    }

    private static void wrapDoubleSpaceLine(
            Font font, String line, int cap, int lineColor, List<StyledLine> out) {
        String[] tokens = line.split("  ", -1);
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i];
            if (tok.isEmpty()) {
                continue;
            }
            if (cur.isEmpty()) {
                if (i == 0) {
                    if (font.width(tok) <= cap) {
                        cur.append(tok);
                    } else {
                        appendCodepointWrapped(font, tok, cap, lineColor, out);
                    }
                    continue;
                }
                String continued = "  " + tok;
                if (font.width(continued) <= cap) {
                    cur.append(continued);
                } else if (font.width(tok) <= cap) {
                    cur.append(tok);
                } else {
                    appendCodepointWrapped(font, tok, cap, lineColor, out);
                }
                continue;
            }
            String joined = cur + "  " + tok;
            if (font.width(joined) <= cap) {
                cur.append("  ").append(tok);
            } else {
                out.add(new StyledLine(cur.toString(), lineColor));
                cur.setLength(0);
                String continued = "  " + tok;
                if (font.width(continued) <= cap) {
                    cur.append(continued);
                } else if (font.width(tok) <= cap) {
                    cur.append(tok);
                } else {
                    appendCodepointWrapped(font, tok, cap, lineColor, out);
                }
            }
        }
        if (!cur.isEmpty()) {
            out.add(new StyledLine(cur.toString(), lineColor));
        }
    }

    private static void appendCodepointWrapped(
            Font font, String text, int cap, int lineColor, List<StyledLine> out) {
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            String ch = new String(Character.toChars(cp));
            if (!cur.isEmpty() && font.width(cur.toString() + ch) > cap) {
                out.add(new StyledLine(cur.toString(), lineColor));
                cur.setLength(0);
            }
            cur.append(ch);
            i += Character.charCount(cp);
        }
        if (!cur.isEmpty()) {
            out.add(new StyledLine(cur.toString(), lineColor));
        }
    }

    private static int colorFor(String line) {
        if (InventoryOverlayLayout.isCurseLine(line)) {
            return McUiPalette.TEXT_DANGER;
        }
        if (line.startsWith("直前") || line.startsWith("実効")) {
            return McUiPalette.TEXT_PRICE_GOLD;
        }
        if (line.startsWith("—")
                || line.startsWith("※")
                || line.startsWith("（")
                || line.startsWith("...")
                || line.startsWith("…")
                || line.startsWith("* =")) {
            return McUiPalette.TEXT_TITLE;
        }
        if (line.startsWith("防護") || line.contains("耐性") || line.startsWith("棘")) {
            return McUiPalette.TEXT_SELL_GREEN;
        }
        if (line.startsWith("宝釣り") || line.startsWith("入れ食い")) {
            return McUiPalette.TEXT_ACCENT_BLUE;
        }
        return McUiPalette.TEXT_PRIMARY;
    }

    static boolean isPlayerInventory(Screen screen) {
        if (screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen) {
            return true;
        }
        String name = screen.getClass().getSimpleName();
        return "InventoryScreen".equals(name) || "CreativeModeInventoryScreen".equals(name);
    }
}
