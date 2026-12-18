package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.McGuiChrome;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Independent B-239 first-action toast overlay (6 seconds, parchment). Suppression at
 * offer time is decided in {@link OnboardingClientController}; this overlay additionally
 * hides itself live while a raid/boss/cut-in/screen/hidden-HUD state is active, and avoids
 * the live market-news toast stack. {@code reduceMotion} disables slide/fade (static text).
 */
public final class FirstActionToastOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID =
            Identifier.fromNamespaceAndPath("fugu", "onboarding_toast");
    private static final long SLIDE_IN_MS = 240L;
    private static final long FADE_OUT_MS = 600L;
    private static boolean errorLogged;

    private FirstActionToastOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, FirstActionToastOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (client == null || OnboardingRenderGuards.isHudHidden(client)) {
                return;
            }
            if (OnboardingRenderGuards.isScreenOpen(client)
                    || OnboardingRenderGuards.isCutinHiding()
                    || OnboardingRenderGuards.isRaidActive()) {
                return;
            }
            long nowMs = System.currentTimeMillis();
            if (OnboardingRenderGuards.isBossPresent(nowMs)) {
                return;
            }
            // While market toasts are showing, first-action toasts stay suppressed
            // (offer-time gate decides the ack; this is the render-time counterpart).
            if (OnboardingRenderGuards.isMarketToastActive(nowMs)) {
                return;
            }
            var active = OnboardingClientController.get().activeToast(nowMs);
            if (active.isEmpty()) {
                return;
            }
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            OnboardingStackLayoutResolver.Resolved resolved =
                    OnboardingStackLayoutResolver.resolve(
                            OnboardingLayoutBridge.computeMiniHud(sw, sh),
                            OnboardingLayoutBridge.computeToast(sw, sh),
                            sw,
                            sh,
                            OnboardingRenderGuards.marketStackBottom(sw, sh, nowMs));
            OnboardingLayoutBridge.Rect rect = resolved.toast();
            if (rect.isEmpty()) {
                return;
            }
            boolean reduceMotion = FovClientSettings.reduceMotion();
            render(graphics, client.font, rect, active.get(), nowMs, reduceMotion);
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("FirstActionToastOverlay render failed", t);
            }
        }
    }

    private static void render(
            GuiGraphicsExtractor g,
            Font font,
            OnboardingLayoutBridge.Rect base,
            OnboardingClientController.ActiveToast toast,
            long nowMs,
            boolean reduceMotion) {
        long elapsed = Math.max(0L, nowMs - toast.startedAtMs());
        float alpha = 1.0f;
        if (!reduceMotion) {
            long remaining = toast.remainingMsAt(nowMs);
            if (remaining < FADE_OUT_MS) {
                alpha = Math.max(0.0f, remaining / (float) FADE_OUT_MS);
            }
        }
        if (alpha <= 0.05f) {
            return;
        }
        int slideOffset = 0;
        if (!reduceMotion && elapsed < SLIDE_IN_MS) {
            float progress = elapsed / (float) SLIDE_IN_MS;
            float inv = 1.0f - progress;
            float eased = 1.0f - inv * inv * inv;
            slideOffset = Math.round((1.0f - eased) * (base.width() + 14));
        }
        int x = base.x() + slideOffset;
        int y = base.y();
        int w = base.width();
        int h = base.height();
        McGuiChrome.drawTexturedContainerPanel(g, x, y, w, h);

        int ix = x + 4;
        int iy = y + 4;
        int iw = Math.max(24, w - 8);
        int ih = Math.max(12, h - 8);
        g.fill(ix + 1, iy + 1, ix + iw - 1, iy + ih - 1, applyAlpha(McUiPalette.PARCHMENT_BG, alpha));
        g.fill(ix + 1, iy + 1, ix + iw - 2, iy + 2, applyAlpha(McUiPalette.PARCHMENT_LIGHT, alpha));
        g.fill(ix + 2, iy + ih - 2, ix + iw - 1, iy + ih - 1, applyAlpha(McUiPalette.PARCHMENT_SHADOW, alpha));
        g.outline(ix, iy, iw, ih, applyAlpha(McUiPalette.PARCHMENT_BORDER, alpha));
        g.fill(ix + 1, iy + 1, ix + 3, iy + ih - 1, applyAlpha(McUiPalette.TAB_ACTIVE_GOLD, alpha));

        int tx = ix + 6;
        int maxW = Math.max(24, iw - 10);
        // 0.8 scale (like MarketNewsToastOverlay) so 3 wrapped lines fit the 38px toast.
        float scale = 0.8f;
        List<String> lines = wrap(font, toast.text(), Math.round(maxW / scale));
        int ty = iy + 3;
        int linePitch = Math.max(6, Math.round((font.lineHeight + 1) * scale));
        for (String line : lines) {
            if (ty + linePitch > iy + ih - 1) {
                break;
            }
            var pose = g.pose();
            pose.pushMatrix();
            try {
                pose.translate(tx, ty);
                pose.scale(scale, scale);
                g.text(font, line, 0, 0, applyAlpha(McUiPalette.PARCHMENT_TEXT, alpha), false);
            } finally {
                pose.popMatrix();
            }
            ty += linePitch;
        }
    }

    private static List<String> wrap(Font font, String text, int maxWidth) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        String rest = text.trim();
        while (!rest.isEmpty() && out.size() < 3) {
            if (font.width(rest) <= maxWidth) {
                out.add(rest);
                break;
            }
            int take = Math.max(1, font.plainSubstrByWidth(rest, maxWidth, false).length());
            out.add(rest.substring(0, Math.min(take, rest.length())));
            rest = rest.substring(Math.min(take, rest.length())).trim();
        }
        return out;
    }

    private static int applyAlpha(int argb, float alpha) {
        int origA = (argb >>> 24) & 0xFF;
        int nextA = Math.max(8, Math.min(255, Math.round(origA * alpha)));
        return (nextA << 24) | (argb & 0x00FFFFFF);
    }
}
