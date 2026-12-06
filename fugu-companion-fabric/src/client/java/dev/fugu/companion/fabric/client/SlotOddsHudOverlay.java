package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.HudLayoutCalculator;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * Seated slot odds, left-center of the HUD — same family as the inventory enchant panel.
 */
public final class SlotOddsHudOverlay {
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "slot_odds_hud");
    private static final int GOLD = 0xFFE8A838;
    private static final int BODY = 0xFFB8E0FF;
    private static final int MUTED = 0xFF8A8A8A;
    private static final int JACKPOT = 0xFFFFD24A;
    private static final float TEXT_SCALE = 0.7f;
    private static final int MARGIN = 4;

    private SlotOddsHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, SlotOddsHudOverlay::extractRenderState);
    }

    public record SlotPanel(int width, int height, List<String> wrappedLines) {}

    public static Optional<SlotPanel> measureIfVisible(Minecraft client) {
        if (client == null || client.gui == null || client.gui.screen() != null) {
            return Optional.empty();
        }
        List<String> lines = CompanionHudState.get().slotOddsLines();
        if (lines.isEmpty()) {
            return Optional.empty();
        }
        Font font = client.font;
        int sw = client.getWindow().getGuiScaledWidth();
        int maxWidth = Math.max(64, Math.min(sw / 3, 220));
        int maxCharsPx = (int) (maxWidth / TEXT_SCALE);
        List<String> wrapped = wrap(font, lines, maxCharsPx);
        int rowH = 10;
        int panelH = Math.round(wrapped.size() * rowH * TEXT_SCALE);
        int maxLineW = 0;
        for (String line : wrapped) {
            maxLineW = Math.max(maxLineW, font.width(line));
        }
        int panelW = Math.min(maxWidth, Math.max(24, Math.round(maxLineW * TEXT_SCALE)));
        return Optional.of(new SlotPanel(panelW, panelH, wrapped));
    }

    private static void extractRenderState(GuiGraphicsExtractor context, DeltaTracker tickCounter) {
        Minecraft client = Minecraft.getInstance();
        Optional<SlotPanel> panelOpt = measureIfVisible(client);
        if (panelOpt.isEmpty()) {
            return;
        }
        SlotPanel panel = panelOpt.get();
        Font font = client.font;
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();
        HudLayoutCalculator.Layout layout =
                HudLayoutCalculator.compute(sw, sh, false, false, true, panel.width(), panel.height());
        int x = layout.slotOdds().x();
        int y = layout.slotOdds().y();
        int rowH = 10;

        var pose = context.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(TEXT_SCALE, TEXT_SCALE);
        int row = 0;
        for (String line : panel.wrappedLines()) {
            context.text(font, line, 0, row, colorFor(line), true);
            row += rowH;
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
        if (line.startsWith("スロット") || line.startsWith("RTP")) {
            return GOLD;
        }
        if (line.startsWith("—") || line.startsWith("※")) {
            return MUTED;
        }
        if (line.startsWith("トーテム") || line.startsWith("金")) {
            return JACKPOT;
        }
        return BODY;
    }
}
