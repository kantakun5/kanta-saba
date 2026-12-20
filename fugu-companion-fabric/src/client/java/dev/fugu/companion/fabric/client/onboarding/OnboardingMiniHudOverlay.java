package dev.fugu.companion.fabric.client.onboarding;

import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.FuguHudGate;
import dev.fugu.companion.fabric.client.McGuiChrome;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Independent B-239 mini-HUD overlay ("最初の一歩" 3-step checklist). Registered as its own
 * HUD element — the existing 11-part layout contract is intentionally untouched.
 * Layout comes from the companion-client {@link OnboardingLayoutBridge}; suppressed while
 * a raid HUD, boss presentation, cut-in, another screen or a hidden HUD is active.
 */
public final class OnboardingMiniHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID =
            Identifier.fromNamespaceAndPath("fugu", "onboarding_mini_hud");
    private static boolean errorLogged;

    private OnboardingMiniHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, OnboardingMiniHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (!FuguHudGate.allowLiveHud(
                    FuguHudGate.ID_ONBOARDING_MINI, client, OnboardingRenderGuards.isCutinHiding(), false)) {
                return;
            }
            if (OnboardingRenderGuards.isRaidActive()) {
                return;
            }
            long nowMs = System.currentTimeMillis();
            if (OnboardingRenderGuards.isBossPresent(nowMs)) {
                return;
            }
            OnboardingSnapshotView view =
                    OnboardingClientController.get().snapshot().orElse(OnboardingSnapshotView.empty());
            if (!view.isMiniHudVisible()) {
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
                            OnboardingRenderGuards.marketStackBottom(sw, sh, nowMs),
                            OnboardingRenderGuards.resolvedRightColumnBottom(client, nowMs));
            OnboardingLayoutBridge.Rect rect = resolved.miniHud();
            if (rect.isEmpty()) {
                return;
            }
            // reduceMotion: the checklist is drawn completely static (no slide/fade),
            // so the setting needs no branch here beyond never animating.
            render(graphics, client.font, rect, view);
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("OnboardingMiniHudOverlay render failed", t);
            }
        }
    }

    private static void render(
            GuiGraphicsExtractor g,
            Font font,
            OnboardingLayoutBridge.Rect rect,
            OnboardingSnapshotView view) {
        McGuiChrome.drawTexturedContainerPanel(g, rect.x(), rect.y(), rect.width(), rect.height());
        int ix = rect.x() + 4;
        int iy = rect.y() + 4;
        int iw = Math.max(24, rect.width() - 8);
        int ih = Math.max(16, rect.height() - 8);
        // Parchment inner card (light surface: dark ink, no shadow).
        McGuiChrome.drawParchmentSpeechBox(g, ix, iy, iw, ih, ix + 10, false, false);

        int tx = ix + 5;
        int maxW = Math.max(24, iw - 10);
        int y = iy + 3;
        g.text(font, trim(font, "最初の一歩", maxW), tx, y, McUiPalette.PARCHMENT_THINKING, false);
        y += font.lineHeight + 2;
        String[] lines = {
            hubStepText(),
            "街の商人を1人解放",
            combatStepText()
        };
        for (int i = 0; i < lines.length; i++) {
            if (y + font.lineHeight > iy + ih - 1) {
                break;
            }
            boolean done = view.stepDone(i);
            String mark = done ? "✓ " : "□ ";
            int color = done ? McUiPalette.TEXT_SELL_GREEN : McUiPalette.PARCHMENT_TEXT;
            g.text(font, trim(font, mark + lines[i], maxW), tx, y, color, false);
            y += font.lineHeight + 1;
        }
    }

    /**
     * Step texts follow the player's real bindings. An unbound key never falls back to a
     * stale fixed glyph: it states the unbound condition (full guidance is on the
     * welcome screen: 設定 → 操作設定).
     */
    private static String hubStepText() {
        return HubClientMod.isHubMenuKeyBound()
                ? HubClientMod.hubMenuKeyLabel() + "でふぐメニュー"
                : "ふぐメニュー：キー未割当";
    }

    private static String combatStepText() {
        var key = CombatKeyBindings.combatModeKey();
        if (key == null || key.isUnbound()) {
            return "戦闘モード：キー未割当";
        }
        String label = CombatKeyBindings.keyLabel(key, "");
        return label == null || label.isBlank()
                ? "戦闘モード：キー未割当"
                : "職を選び" + label + "で戦闘モード";
    }

    private static String trim(Font font, String text, int maxWidth) {
        if (text == null || maxWidth <= 4 || font.width(text) <= maxWidth) {
            return text == null ? "" : text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }
}
