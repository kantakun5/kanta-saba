package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.fabric.client.CombatStudioOverlay;
import dev.fugu.companion.fabric.client.FuguHudGate;
import java.util.List;
import net.minecraft.client.Minecraft;

/**
 * Shared live-client suppression checks for the onboarding HUD overlays. The common
 * screen / hidden-HUD / cut-in gate is applied at each overlay entrance via
 * {@link FuguHudGate} (which is also the only probe choke point); this class keeps the
 * onboarding-only additional conditions: raid active, boss present, and live market
 * toasts. No probe counting happens inside this class.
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
        return client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden();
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
     * Same perf-line visibility condition {@code MarketNewsToastOverlay} uses for its
     * real rendering: display enabled in settings <em>and</em> a performance sample
     * currently visible. (Perf mode starts the market stack 12px lower.)
     */
    static boolean isPerformanceVisible() {
        try {
            CompanionHudState hud = CompanionHudState.get();
            return hud.isPerformanceDisplayEnabled() && hud.model().isPerformanceVisible();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Bottom edge of the live market-toast stack, or {@code -1} when none is showing.
     * Uses the exact {@code raidActive}/{@code perfVisible} inputs the market overlay
     * itself renders with, so the estimate cannot drift from the actual rectangles
     * (perf mode shifts the stack down 12px). Placement itself is owned by
     * {@link OnboardingStackLayoutResolver} so the mini-HUD and the first-action toast
     * can never independently shift onto the same rectangle.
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
        return computeMarketStackBottom(
                screenW, screenH, toasts.size(), isRaidActive(), isPerformanceVisible());
    }

    /** Pure bottom-edge computation with the renderer's own layout inputs (testable). */
    static int computeMarketStackBottom(
            int screenW, int screenH, int count, boolean raidActive, boolean perfVisible) {
        if (count <= 0) {
            return -1;
        }
        List<MarketLayoutMath.Rect> marketRects =
                MarketLayoutMath.computeToastRects(screenW, screenH, count, raidActive, perfVisible);
        int bottom = -1;
        for (MarketLayoutMath.Rect market : marketRects) {
            bottom = Math.max(bottom, market.bottom());
        }
        return bottom;
    }
}
