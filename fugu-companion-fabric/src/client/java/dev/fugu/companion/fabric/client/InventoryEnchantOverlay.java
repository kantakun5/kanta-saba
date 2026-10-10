package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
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
    private static final int MUTED = 0xFF8A8A8A;
    private static final float TEXT_SCALE = 0.7f;
    private static final int INV_WIDTH = 176;
    private static final int INV_HEIGHT = 166;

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
        Font font = client.font;
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();
        int invLeft = (sw - INV_WIDTH) / 2;
        int invTop = (sh - INV_HEIGHT) / 2;
        int maxWidth = invLeft - 10;
        if (maxWidth < 48) {
            return;
        }

        int x = 4;
        int y = Math.max(4, invTop);
        int maxCharsPx = (int) (maxWidth / TEXT_SCALE);
        List<String> wrapped = wrap(font, lines, maxCharsPx);

        var pose = context.pose();
        pose.pushMatrix();
        pose.translate(x + 4, y + 3);
        pose.scale(TEXT_SCALE, TEXT_SCALE);
        int row = 0;
        for (String line : wrapped) {
            context.text(font, line, 0, row, colorFor(line), true);
            row += 10;
        }
        pose.popMatrix();
    }

    private static List<String> wrap(Font font, List<String> lines, int maxFontPx) {
        List<String> out = new ArrayList<>();
        int cap = Math.max(24, maxFontPx);
        for (String line : lines) {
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
        if (line.startsWith("※") || line.startsWith("（")) {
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
