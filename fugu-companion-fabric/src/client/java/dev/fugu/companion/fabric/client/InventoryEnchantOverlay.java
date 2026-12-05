package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.InventoryOverlayLayout;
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
    private static final int GOLD = 0xFFE8A838;
    private static final int BODY = 0xFFB8E0FF;
    private static final int MUTED = 0xFF94A3B8;
    private static final int PANEL_BG = 0xCC111827;
    private static final int PANEL_BORDER = 0xFF334155;
    private static final float TEXT_SCALE = 0.7f;
    private static final int LINE_ADVANCE = 10;
    private static final int PAD_X = InventoryOverlayLayout.ENCHANT_PAD_X;
    private static final int PAD_Y = InventoryOverlayLayout.ENCHANT_PAD_Y;
    private static final int INV_WIDTH = 176;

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

        int x = 6;
        int y = plan.enchantY();
        int maxCharsPx = (int) (innerMaxW / TEXT_SCALE);
        List<String> wrapped = wrap(font, lines, maxCharsPx);
        if (wrapped.isEmpty()) {
            return;
        }
        List<String> rendered = fitLinesToMaxHeight(wrapped, plan.enchantMaxHeightPx());
        if (rendered.isEmpty()) {
            return;
        }

        int maxTextPx = 0;
        for (String line : rendered) {
            maxTextPx = Math.max(maxTextPx, font.width(line));
        }
        int panelW =
                Math.min(
                        panelMaxW,
                        Math.max(
                                InventoryOverlayLayout.MIN_PANEL_WIDTH,
                                (int) Math.ceil(maxTextPx * TEXT_SCALE) + PAD_X * 2));
        int panelH = panelHeightPx(rendered.size());

        context.fill(x, y, x + panelW, y + panelH, PANEL_BG);
        context.outline(x, y, panelW, panelH, PANEL_BORDER);

        var pose = context.pose();
        pose.pushMatrix();
        try {
            pose.translate(x + PAD_X, y + PAD_Y);
            pose.scale(TEXT_SCALE, TEXT_SCALE);
            int row = 0;
            for (String line : rendered) {
                context.text(font, line, 0, row, colorFor(line), true);
                row += LINE_ADVANCE;
            }
        } finally {
            pose.popMatrix();
        }
    }

    static int renderedHeightPx(Font font, int sw) {
        return renderedHeightPx(font, sw, (sw - INV_WIDTH) / 2);
    }

    static int renderedHeightPx(Font font, int sw, int invLeft) {
        if (font == null) {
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
        int maxCharsPx = (int) (innerMaxW / TEXT_SCALE);
        List<String> wrapped = wrap(font, lines, maxCharsPx);
        if (wrapped.isEmpty()) {
            return 0;
        }
        return panelHeightPx(wrapped.size());
    }

    private static int panelHeightPx(int lineCount) {
        return InventoryOverlayLayout.enchantPanelHeightPx(
                lineCount, LINE_ADVANCE, TEXT_SCALE, PAD_Y);
    }

    private static List<String> fitLinesToMaxHeight(List<String> wrapped, int maxHeightPx) {
        return InventoryOverlayLayout.fitEnchantLines(
                wrapped, maxHeightPx, LINE_ADVANCE, TEXT_SCALE, PAD_Y);
    }

    private static List<String> wrap(Font font, List<String> lines, int maxFontPx) {
        List<String> out = new ArrayList<>();
        int cap = Math.max(24, maxFontPx);
        for (String line : lines) {
            if (line == null || line.isBlank()) {
                continue;
            }
            if (font.width(line) <= cap) {
                out.add(line);
                continue;
            }
            StringBuilder cur = new StringBuilder();
            for (int i = 0; i < line.length(); ) {
                int cp = line.codePointAt(i);
                String ch = new String(Character.toChars(cp));
                if (!cur.isEmpty() && font.width(cur.toString() + ch) > cap) {
                    out.add(cur.toString());
                    cur.setLength(0);
                }
                cur.append(ch);
                i += Character.charCount(cp);
            }
            if (!cur.isEmpty()) {
                out.add(cur.toString());
            }
        }
        return out;
    }

    private static int colorFor(String line) {
        if (line.startsWith("直前") || line.startsWith("実効")) {
            return GOLD;
        }
        if (line.startsWith("—")) {
            return MUTED;
        }
        if (line.startsWith("※") || line.startsWith("（") || line.startsWith("...")) {
            return MUTED;
        }
        if (line.startsWith("防護") || line.contains("耐性") || line.startsWith("棘")) {
            return 0xFF88FF88;
        }
        if (line.startsWith("宝釣り") || line.startsWith("入れ食い")) {
            return 0xFF7EC8E3;
        }
        return BODY;
    }

    static boolean isPlayerInventory(Screen screen) {
        if (screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen) {
            return true;
        }
        String name = screen.getClass().getSimpleName();
        return "InventoryScreen".equals(name) || "CreativeModeInventoryScreen".equals(name);
    }
}
