package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.InventoryOverlayLayout;
import dev.fugu.companion.client.InventoryOverlayLayout.Input;
import dev.fugu.companion.client.InventoryOverlayLayout.Plan;
import dev.fugu.companion.client.InventoryOverlayLayout.RunePlacement;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatRuneTreeState;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.mixin.AbstractContainerScreenAccessor;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;

/**
 * Active rune buff/drawback summary rendered to the right of the survival/creative inventory,
 * pairing cleanly with {@link InventoryEnchantOverlay} on the left.
 */
public final class InventoryRuneBuffOverlay {
    private static final float TEXT_SCALE = 1.0f;
    private static final int LINE_ADVANCE = 9;
    private static final int INV_WIDTH = 176;
    private static final int INV_HEIGHT = 166;
    private static final int PAD_X = InventoryOverlayLayout.RUNE_PAD_X;
    private static final int PAD_Y = InventoryOverlayLayout.RUNE_PAD_Y;

    private record StyledLine(String text, int color) {}

    private InventoryRuneBuffOverlay() {}

    public static void register() {
        ScreenEvents.AFTER_INIT.register(
                (client, screen, scaledWidth, scaledHeight) -> {
                    if (!InventoryEnchantOverlay.isPlayerInventory(screen)) {
                        return;
                    }
                    ScreenEvents.afterExtract(screen)
                            .register(InventoryRuneBuffOverlay::afterExtract);
                });
    }

    static Plan planLayout(Screen screen, Minecraft client, Font font, int sw, int sh) {
        return InventoryOverlayLayout.solve(
                buildLayoutInput(
                        screen,
                        client,
                        font,
                        sw,
                        sh,
                        CombatRuneTreeState.get().summaryLines()));
    }

    static int resolveInvLeft(Screen screen, int sw) {
        if (screen instanceof AbstractContainerScreenAccessor acc) {
            return acc.fugu$leftPos();
        }
        return (sw - INV_WIDTH) / 2;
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
        List<String> lines = CombatRuneTreeState.get().summaryLines();
        if (!hasNonBlankLines(lines)) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.font == null) {
            return;
        }
        Font font = client.font;
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();

        Input input = buildLayoutInput(screen, client, font, sw, sh, lines);
        Plan plan = InventoryOverlayLayout.solve(input);
        if (plan.runePlacement() == RunePlacement.NONE
                || plan.runeMaxWidthPx() < InventoryOverlayLayout.MIN_PANEL_WIDTH) {
            return;
        }
        int maxLines =
                InventoryOverlayLayout.maxLinesForHeight(
                        plan.runeAvailHeightPx(), input.padY(), input.scaledStep());
        if (maxLines <= 0) {
            return;
        }
        int innerMaxPx = Math.max(24, (int) ((plan.runeMaxWidthPx() - PAD_X * 2) / TEXT_SCALE));
        List<StyledLine> wrapped = wrap(font, lines, innerMaxPx);
        if (wrapped.isEmpty()) {
            return;
        }
        List<StyledLine> rendered = truncateLines(wrapped, maxLines);
        int panelW = computePanelWidth(font, rendered, plan.runeMaxWidthPx(), PAD_X);
        int panelH = rendered.size() * input.scaledStep() + PAD_Y * 2;
        int x = InventoryOverlayLayout.resolveRuneX(input, plan, panelW);
        renderPanel(context, font, rendered, x, plan.runeY(), panelW, panelH, PAD_X, PAD_Y);
    }

    private static Input buildLayoutInput(
            Screen screen, Minecraft client, Font font, int sw, int sh, List<String> lines) {
        int invLeft;
        int invRight;
        int invTop;
        int invHeight;
        if (screen instanceof AbstractContainerScreenAccessor acc) {
            invLeft = acc.fugu$leftPos();
            invRight = acc.fugu$leftPos() + acc.fugu$imageWidth();
            invTop = acc.fugu$topPos();
            invHeight = acc.fugu$imageHeight();
        } else {
            invLeft = (sw - INV_WIDTH) / 2;
            invRight = (sw + INV_WIDTH) / 2;
            invTop = (sh - INV_HEIGHT) / 2;
            invHeight = INV_HEIGHT;
        }

        boolean recipeBookOpen = invLeft > (sw - INV_WIDTH) / 2 + 12;
        // Count ALL active effects because Vanilla EffectsInInventory renders every MobEffectInstance even with hideParticles=true.
        int activeEffects = client.player == null ? 0 : client.player.getActiveEffects().size();
        int scaledStep = Math.max(1, Math.round(LINE_ADVANCE * TEXT_SCALE));

        boolean showStats = CombatClientSettings.get().showInventoryStatsOverlay();
        int enchantHeightPx = showStats ? InventoryEnchantOverlay.renderedHeightPx(font, sw, invLeft) : 0;
        boolean hasEnchant = showStats && enchantHeightPx > 0;

        boolean hasRune = showStats && hasNonBlankLines(lines);
        int runeRightHeightPx = 0;
        int runeLeftHeightPx = 0;
        if (hasRune) {
            int rightMaxW = sw - invRight - 10;
            if (rightMaxW >= InventoryOverlayLayout.MIN_PANEL_WIDTH) {
                int innerMaxPx = Math.max(24, (int) ((rightMaxW - PAD_X * 2) / TEXT_SCALE));
                runeRightHeightPx = wrap(font, lines, innerMaxPx).size() * scaledStep + PAD_Y * 2;
            }
            int leftMaxW = invLeft - InventoryOverlayLayout.LEFT_PANEL_MARGIN_TOTAL;
            if (!recipeBookOpen && leftMaxW >= InventoryOverlayLayout.LEFT_MIN_WIDTH) {
                int innerMaxPx = Math.max(24, (int) ((leftMaxW - PAD_X * 2) / TEXT_SCALE));
                runeLeftHeightPx = wrap(font, lines, innerMaxPx).size() * scaledStep + PAD_Y * 2;
            }
        }

        return new Input(
                sw,
                sh,
                invLeft,
                invRight,
                invTop,
                invHeight,
                recipeBookOpen,
                activeEffects,
                hasEnchant,
                enchantHeightPx,
                hasRune,
                runeRightHeightPx,
                runeLeftHeightPx,
                PAD_Y,
                scaledStep);
    }

    private static boolean hasNonBlankLines(List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return false;
        }
        for (String line : lines) {
            if (line != null && !line.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private static List<StyledLine> truncateLines(List<StyledLine> wrapped, int maxLines) {
        if (wrapped.size() <= maxLines) {
            return wrapped;
        }
        if (maxLines >= 2) {
            int keep = maxLines - 1;
            List<StyledLine> rendered = new ArrayList<>(maxLines);
            rendered.addAll(wrapped.subList(0, keep));
            rendered.add(new StyledLine("...他 " + (wrapped.size() - keep) + " 件", McUiPalette.TEXT_TITLE));
            return rendered;
        }
        return List.of(new StyledLine("...他 " + wrapped.size() + " 件", McUiPalette.TEXT_TITLE));
    }

    private static int computePanelWidth(Font font, List<StyledLine> rendered, int panelMaxWidth, int padX) {
        int maxTextPx = 0;
        for (StyledLine line : rendered) {
            maxTextPx = Math.max(maxTextPx, font.width(line.text()));
        }
        return Math.min(
                panelMaxWidth,
                Math.max(InventoryOverlayLayout.MIN_PANEL_WIDTH, (int) Math.ceil(maxTextPx * TEXT_SCALE) + padX * 2));
    }

    private static void renderPanel(
            GuiGraphicsExtractor context,
            Font font,
            List<StyledLine> rendered,
            int x,
            int y,
            int panelW,
            int panelH,
            int padX,
            int padY) {
        McGuiChrome.drawContainerPanel(context, x, y, panelW, panelH);
        int row = 0;
        for (StyledLine line : rendered) {
            context.text(font, line.text(), x + padX, y + padY + row, line.color(), false);
            row += LINE_ADVANCE;
        }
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
            if (line.contains(" / ")) {
                wrapSegmentedLine(font, line, cap, lineColor, out);
                continue;
            }
            appendCodepointWrapped(font, line, cap, lineColor, out);
        }
        return out;
    }

    private static void wrapSegmentedLine(
            Font font, String line, int cap, int lineColor, List<StyledLine> out) {
        String[] segments = line.split(" / ", -1);
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            String seg = segments[i];
            if (i == 0) {
                if (font.width(seg) <= cap) {
                    cur.append(seg);
                } else {
                    appendCodepointWrapped(font, seg, cap, lineColor, out);
                }
                continue;
            }
            if (!cur.isEmpty()) {
                String joined = cur + " / " + seg;
                if (font.width(joined) <= cap) {
                    cur.append(" / ").append(seg);
                    continue;
                }
                out.add(new StyledLine(cur.toString(), lineColor));
                cur.setLength(0);
            }
            String continued = "  " + seg;
            if (font.width(continued) <= cap) {
                cur.append(continued);
            } else if (font.width(seg) <= cap) {
                cur.append(seg);
            } else {
                appendCodepointWrapped(font, seg, cap, lineColor, out);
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
        if (line.startsWith("ルーン効果")) {
            return McUiPalette.TEXT_TITLE;
        }
        if (line.startsWith("★")) {
            return McUiPalette.TEXT_PRICE_GOLD;
        }
        if (line.startsWith("+")) {
            return McUiPalette.TEXT_SELL_GREEN;
        }
        if (line.startsWith("-")) {
            return McUiPalette.TEXT_DANGER;
        }
        if (line.startsWith("※")
                || line.startsWith("—")
                || line.startsWith("（")
                || line.startsWith("...")) {
            return McUiPalette.TEXT_TITLE;
        }
        return McUiPalette.TEXT_PRIMARY;
    }
}
