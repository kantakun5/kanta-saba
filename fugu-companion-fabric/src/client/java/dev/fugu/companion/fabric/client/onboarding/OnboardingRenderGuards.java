package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import java.util.List;
import net.minecraft.client.Minecraft;

/**
 * Shared live-client suppression checks for the onboarding HUD overlays, mirroring the
 * existing overlay conventions ({@code MarketNewsToastOverlay} / {@code LifeHudOverlay}):
 * hidden HUD, cut-in and open screens short-circuit before any drawing.
 */
final class OnboardingRenderGuards {

    private OnboardingRenderGuards() {}

    static boolean isRaidActive() {
        try {
            return RaidHudState.get().snapshot().active();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isBossPresent(long nowMs) {
        try {
            return BossRenderClientState.get().sample(nowMs).isPresent();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isCutinHiding() {
        try {
            return CombatStudioOverlay.isCutinHidingOtherHud();
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isHudHidden(Minecraft client) {
        return client == null || client.gui == null || client.gui.hud.isHidden();
    }

    static boolean isScreenOpen(Minecraft client) {
        return client != null && client.gui != null && client.gui.screen() != null;
    }

    static boolean isMarketToastActive(long nowMs) {
        try {
            return !MarketClientState.get().activeToasts(nowMs).isEmpty();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Bottom edge of the live market-toast stack, or {@code -1} when none is showing.
     * Placement itself is owned by {@link OnboardingStackLayoutResolver} so the mini-HUD
     * and the first-action toast can never independently shift onto the same rectangle.
     */
    static int marketStackBottom(int screenW, int screenH, long nowMs) {
        List<MarketClientState.ActiveToast> toasts;
        try {
            toasts = MarketClientState.get().activeToasts(nowMs);
        } catch (Throwable t) {
            return -1;
        }
        if (toasts.isEmpty()) {
            return -1;
        }
        List<MarketLayoutMath.Rect> marketRects =
                MarketLayoutMath.computeToastRects(screenW, screenH, toasts.size(), false, false);
        int bottom = -1;
        for (MarketLayoutMath.Rect market : marketRects) {
            bottom = Math.max(bottom, market.bottom());
        }
        return bottom;
    }
}
