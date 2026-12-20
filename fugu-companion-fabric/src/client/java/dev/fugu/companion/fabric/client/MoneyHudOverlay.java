package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.BalanceDeltaAnimator;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.DamagePopupDisplay;
import dev.fugu.companion.client.HudRendererModel;
import dev.fugu.companion.client.MoneyHudDisplay;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/**
 * Always-on money HUD on the right side (D-044: near hunger/XP, right-aligned).
 * Combat ATK/DEF/REG sits just under the yen line.
 */
public final class MoneyHudOverlay {
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "money_hud");
    private static final int GOLD = 0xFFE8A838;
    private static final int STATS = 0xFF7EC8E3;
    private static final int DELTA_POS = 0xFF55FF55;
    private static final int DELTA_NEG = 0xFFFF5555;
    private static final int PERF_GRAY = 0xFFAAAAAA;
    private static final int MARGIN = 6;
    private static final int FLOAT_BASE_OFFSET = 10;
    /** Above vanilla hunger / armor / air (those sit near height-39..59). */
    private static final int BALANCE_FROM_BOTTOM = 72;

    private static final float TEXT_SCALE = 0.75f;

    private MoneyHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, MoneyHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor context, DeltaTracker tickCounter) {
        Minecraft client = Minecraft.getInstance();
        if (!FuguHudGate.allowLiveHud(
                FuguHudGate.ID_MONEY, client, CombatStudioOverlay.isCutinHidingOtherHud(), false)) {
            return;
        }
        // Live expiry/queue state advances in FuguHudStateTicker, never here, so opening a
        // screen cannot freeze deadlines or replay stale deltas on return.
        CompanionHudState hud = CompanionHudState.get();
        Font font = client.font;
        long now = System.currentTimeMillis();
        int sw = client.getWindow().getGuiScaledWidth();
        int sh = client.getWindow().getGuiScaledHeight();
        int balanceY = sh - BALANCE_FROM_BOTTOM;
        String stats = hud.combatStatsLine(now);
        boolean money = hud.isMoneyEnabled();
        boolean showMoney = money && hud.hasMoneyAmount();
        HudRendererModel model = hud.model();
        boolean perf = hud.isPerformanceDisplayEnabled() && model.isPerformanceVisible();
        String hit = hud.lastDamagePopup(now);
        String update = hud.clientUpdateNotice();
        if (!showMoney && stats.isEmpty() && !perf && hit.isEmpty() && update.isEmpty()) {
            return;
        }
        // B-297: shared solved layout (notice Y, delta pitch, damage-popup Y).
        var solved = LiveHudLayoutCoordinator.resolveLive(client, now);

        var pose = context.pose();
        if (!update.isEmpty()) {
            int noticeColor = 0xFFFFD24A;
            int noticeWidth = Math.round(font.width(update) * TEXT_SCALE);
            pose.pushMatrix();
            pose.translate((sw - noticeWidth) / 2f, solved.updateNoticeRect().y());
            pose.scale(TEXT_SCALE, TEXT_SCALE);
            context.text(font, update, 0, 0, noticeColor, true);
            pose.popMatrix();
        }
        if (showMoney) {
            boolean reduceMotion = FovClientSettings.reduceMotion();
            String balanceLine = MoneyHudDisplay.formatBalanceLine(model.balanceText());
            int balanceWidth = Math.round(font.width(balanceLine) * TEXT_SCALE);
            int balanceX = sw - MARGIN - balanceWidth;
            pose.pushMatrix();
            pose.translate(balanceX, balanceY);
            pose.scale(TEXT_SCALE, TEXT_SCALE);
            // B-297 HUD13: guarantee a minimum pitch between simultaneous delta lines.
            var deltaLines = hud.deltaLines();
            int[] deltaYs =
                    BalanceDeltaAnimator.resolveNonOverlappingLocalYs(
                            deltaLines, now, reduceMotion, TEXT_SCALE, FLOAT_BASE_OFFSET, 10);
            int deltaCount = Math.min(deltaLines.size(), deltaYs.length);
            for (int i = 0; i < deltaCount; i++) {
                BalanceDeltaAnimator.Line line = deltaLines.get(i);
                float progress = line.progress(now);
                int baseRgb =
                        line.rainbow()
                                ? BalanceDeltaAnimator.rainbowRgb(now)
                                : (line.positive() ? DELTA_POS : DELTA_NEG);
                int alpha = BalanceDeltaAnimator.floatAlpha(progress, reduceMotion, line.rainbow());
                int color = BalanceDeltaAnimator.colorWithAlpha(baseRgb, alpha);
                int lineWidth = font.width(line.text());
                int x = font.width(balanceLine) - lineWidth;
                int y = deltaYs[i];
                context.text(font, line.text(), x, y, color, true);
            }
            context.text(font, balanceLine, 0, 0, GOLD, true);
            pose.popMatrix();
        }

        if (!stats.isEmpty()) {
            int statsWidth = Math.round(font.width(stats) * TEXT_SCALE);
            pose.pushMatrix();
            pose.translate(sw - MARGIN - statsWidth, balanceY + (money ? 10 : 0));
            pose.scale(TEXT_SCALE, TEXT_SCALE);
            context.text(font, stats, 0, 0, STATS, true);
            pose.popMatrix();
        }

        if (perf) {
            String perfText = model.performanceText();
            int perfWidth = Math.round(font.width(perfText) * TEXT_SCALE);
            pose.pushMatrix();
            pose.translate(sw - MARGIN - perfWidth, MARGIN);
            pose.scale(TEXT_SCALE, TEXT_SCALE);
            context.text(font, perfText, 0, 0, PERF_GRAY, true);
            pose.popMatrix();
        }

        if (!hit.isEmpty()) {
            String shown = DamagePopupDisplay.format(hit);
            if (!shown.isEmpty()) {
                float scale = DamagePopupDisplay.hudScale(hit);
                int hitColor = DamagePopupDisplay.hudArgb(hit);
                int hitWidth = Math.round(font.width(shown) * scale);
                pose.pushMatrix();
                pose.translate((sw - hitWidth) / 2f, (float) solved.damagePopupY());
                pose.scale(scale, scale);
                context.text(font, shown, 0, 0, hitColor, true);
                pose.popMatrix();
            }
        }
    }
}
