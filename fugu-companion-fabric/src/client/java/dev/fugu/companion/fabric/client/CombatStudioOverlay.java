package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.VfxDensity;
import dev.fugu.companion.client.combat.motion.MotionTimeline;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.PixelVfxMath;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Cinema letterbox cut-in overlay and top-left Studio playback/hot-reload badge. */
public final class CombatStudioOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static boolean renderErrorLogged;

    private CombatStudioOverlay() {}

    public static void register() {
        List<Identifier> hiddenVanillaElements =
                List.of(
                        VanillaHudElements.CROSSHAIR,
                        VanillaHudElements.HOTBAR,
                        VanillaHudElements.ARMOR_BAR,
                        VanillaHudElements.HEALTH_BAR,
                        VanillaHudElements.FOOD_BAR,
                        VanillaHudElements.AIR_BAR,
                        VanillaHudElements.MOUNT_HEALTH,
                        VanillaHudElements.INFO_BAR,
                        VanillaHudElements.EXPERIENCE_LEVEL,
                        VanillaHudElements.HELD_ITEM_TOOLTIP,
                        VanillaHudElements.MOB_EFFECTS,
                        VanillaHudElements.BOSS_BAR,
                        VanillaHudElements.SCOREBOARD,
                        VanillaHudElements.OVERLAY_MESSAGE,
                        VanillaHudElements.TITLE_AND_SUBTITLE,
                        VanillaHudElements.CHAT,
                        VanillaHudElements.SUBTITLES);
        for (Identifier id : hiddenVanillaElements) {
            wrapVanillaElement(id);
        }
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath("fugu", "combat_studio"),
                CombatStudioOverlay::extractRenderState);
    }

    private static void wrapVanillaElement(Identifier id) {
        try {
            HudElementRegistry.replaceElement(
                    id,
                    orig ->
                            (graphics, delta) -> {
                                if (!isCutinHidingOtherHud()) {
                                    orig.extractRenderState(graphics, delta);
                                }
                            });
        } catch (Throwable t) {
            LOG.debug("Failed to wrap vanilla HUD element {}", id, t);
        }
    }

    public static boolean shouldHideOtherHud(boolean hasOpenScreen, CutinEvent activeCutin) {
        return shouldHideOtherHud(hasOpenScreen, activeCutin, VfxDensity.FULL);
    }

    public static boolean shouldHideOtherHud(
            boolean hasOpenScreen, CutinEvent activeCutin, VfxDensity density) {
        return !hasOpenScreen && activeCutin != null && density == VfxDensity.FULL;
    }

    public static boolean isCutinHidingOtherHud() {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.gui == null) {
            return false;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        settings.ensureLoaded(client.gameDirectory == null ? null : client.gameDirectory.toPath());
        return shouldHideOtherHud(
                client.gui.screen() != null,
                CombatMotionRuntime.get().localActiveCutin(client),
                settings.vfxDensity());
    }

    private static final float[] IMPACT_VIGNETTE_STEP_WEIGHTS = {1.0f, 0.55f, 0.24f};

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            Path gameDir =
                    (client == null || client.gameDirectory == null)
                            ? null
                            : client.gameDirectory.toPath();
            CombatClientSettings settings = CombatClientSettings.get();
            settings.ensureLoaded(gameDir);
            VfxDensity density = settings.vfxDensity();
            CombatStudioController ctrl = CombatStudioController.get();
            CombatMotionRuntime runtime = CombatMotionRuntime.get();
            CutinEvent cutin = density == VfxDensity.LOW ? null : runtime.localActiveCutin(client);
            PixelVfxMath.ImpactFlash flash =
                    density == VfxDensity.FULL
                            ? runtime.localImpactFlash(client)
                            : PixelVfxMath.ImpactFlash.NONE;
            boolean showFlash = flash != null && flash.alpha() > 0.005f;
            boolean showBadge = ctrl.isStudioMode() || ctrl.isPlaying();
            if (cutin == null && !showBadge && !showFlash) {
                return;
            }
            // Dedicated studio branch (cut-in subject): stops only on hidden HUD (F1),
            // never on its own cut-in state or an open screen. Probe sits after the
            // content-empty check above, per contract §13.2.
            if (!FuguHudGate.studioAllowLiveHud(FuguHudGate.ID_COMBAT_STUDIO, client)) {
                return;
            }
            Font font = client.font;
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();

            boolean reduceMotion = false;
            if (cutin != null || showFlash) {
                FovClientSettings.ensureLoaded(gameDir);
                reduceMotion = FovClientSettings.reduceMotion();
            }
            if (showFlash) {
                renderImpactFlash(graphics, flash, sw, sh, reduceMotion);
            }
            if (cutin != null) {
                boolean compactBannerOnly = reduceMotion || density != VfxDensity.FULL;
                renderCutin(graphics, font, cutin, sw, sh, compactBannerOnly);
            }
            if (showBadge) {
                renderStudioBadge(graphics, font, ctrl, sw);
            }
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("CombatStudioOverlay render failed", t);
            }
        }
    }

    public static void renderImpactFlash(
            GuiGraphicsExtractor graphics,
            PixelVfxMath.ImpactFlash flash,
            int sw,
            int sh,
            boolean reduceMotion) {
        if (graphics == null
                || reduceMotion
                || flash == null
                || !Float.isFinite(flash.alpha())
                || flash.alpha() <= 0.005f
                || sw <= 0
                || sh <= 0) {
            return;
        }
        float outerAlpha = Math.min(0.18f, Math.max(0f, flash.alpha()));
        int rgb = flash.rgb() & 0xFFFFFF;
        int stepX = Math.max(4, Math.min(Math.round(sw * 0.032f), Math.max(4, sw / 10)));
        int stepY = Math.max(4, Math.min(Math.round(sh * 0.038f), Math.max(4, sh / 10)));

        for (int i = 0; i < IMPACT_VIGNETTE_STEP_WEIGHTS.length; i++) {
            int aByte = Math.max(0, Math.min(46, Math.round(outerAlpha * IMPACT_VIGNETTE_STEP_WEIGHTS[i] * 255f)));
            if (aByte <= 0) {
                continue;
            }
            int ox0 = i * stepX;
            int oy0 = i * stepY;
            int ox1 = sw - i * stepX;
            int oy1 = sh - i * stepY;
            int ix0 = (i + 1) * stepX;
            int iy0 = (i + 1) * stepY;
            int ix1 = sw - (i + 1) * stepX;
            int iy1 = sh - (i + 1) * stepY;
            if (ix0 >= ix1 || iy0 >= iy1) {
                break;
            }
            int argb = (aByte << 24) | rgb;
            // Non-overlapping 4-strip edge frame leaves the center viewport completely clear.
            graphics.fill(ox0, oy0, ox1, iy0, argb);
            graphics.fill(ox0, iy1, ox1, oy1, argb);
            graphics.fill(ox0, iy0, ix0, iy1, argb);
            graphics.fill(ix1, iy0, ox1, iy1, argb);
        }
    }

    private static void renderCutin(
            GuiGraphicsExtractor graphics,
            Font font,
            CutinEvent cutin,
            int sw,
            int sh,
            boolean reduceMotion) {
        float ratio = effectiveBarRatio(cutin.barRatio(), reduceMotion);
        int barH = ratio <= 0f ? 0 : Math.max(12, Math.round(sh * ratio));
        int accent = parseHexColor(cutin.accentColor(), 0xFFFFB830);
        int accentMuted = (0x88 << 24) | (accent & 0x00FFFFFF);

        // Top and bottom cinema letterbox bars (omitted when reduceMotion is active)
        if (barH > 0) {
            graphics.fill(0, 0, sw, barH, 0xEC04060A);
            graphics.fill(0, sh - barH, sw, sh, 0xEC04060A);
            graphics.fill(0, barH - 2, sw, barH, accent);
            graphics.fill(0, sh - barH, sw, sh - barH + 2, accent);
        }

        // Sleek stepped diagonal accent banner inside lower-center cinema region (static/compact under reduceMotion)
        String title = cutin.title() == null ? "" : cutin.title();
        String subtitle = cutin.subtitle() == null ? "" : cutin.subtitle();
        int textW = Math.max(font.width(title), font.width(subtitle));
        int bannerW = Math.min(sw - 32, Math.max(160, textW + 44));
        int bannerH = subtitle.isEmpty() ? 22 : 34;
        int bx = (sw - bannerW) / 2;
        int by = reduceMotion
                ? Math.max(26, sh - bannerH - 18)
                : Math.max(barH + 6, sh - barH - bannerH - 8);

        graphics.fill(bx, by, bx + bannerW, by + bannerH, 0xDC0B101B);
        if (!reduceMotion) {
            for (int s = 0; s < 6; s++) {
                int yLine = by + s * (bannerH / 6);
                int yNext = Math.min(by + bannerH, yLine + (bannerH / 6) + 1);
                graphics.fill(bx - 6 + s, yLine, bx + 4 + s, yNext, accent);
                graphics.fill(bx + bannerW - 4 - s, yLine, bx + bannerW + 6 - s, yNext, accentMuted);
            }
        }
        graphics.outline(bx, by, bannerW, bannerH, accent);

        if (!title.isEmpty()) {
            graphics.centeredText(font, title, sw / 2, by + 6, 0xFFF8FAFC);
        }
        if (!subtitle.isEmpty()) {
            graphics.centeredText(font, subtitle, sw / 2, by + 19, accent);
        }
    }

    static float effectiveBarRatio(float barRatio, boolean reduceMotion) {
        if (reduceMotion) {
            return 0f;
        }
        return Float.isFinite(barRatio) ? Math.max(0.05f, Math.min(0.28f, barRatio)) : 0.14f;
    }

    private static void renderStudioBadge(
            GuiGraphicsExtractor graphics, Font font, CombatStudioController ctrl, int sw) {
        MotionTimeline clip = ctrl.activeClip();
        String clipName =
                clip == null
                        ? "待機中"
                        : (clip.name().isEmpty() ? clip.id() : clip.name());
        int cur = (int) Math.round(ctrl.currentFrame());
        int total = clip == null ? 0 : clip.totalFrames();
        String badge =
                String.format(
                        Locale.ROOT,
                        "[STUDIO] %s  F %d/%d  %.2fx  [Reloads:%d]",
                        clipName,
                        cur,
                        total,
                        ctrl.playbackSpeed(),
                        ctrl.reloadCount());
        int maxW = Math.max(80, sw - 160);
        String text = trim(font, badge, maxW - 10);
        int w = font.width(text) + 10;
        int x = 8;
        int y = 8;
        graphics.fill(x, y, x + w, y + 14, 0xD80A101A);
        graphics.outline(x, y, w, 14, 0xFF38BDF8);
        graphics.text(font, text, x + 5, y + 3, 0xFFE2E8F0, true);
    }

    static int parseHexColor(String hex, int fallback) {
        if (hex == null || hex.isBlank()) {
            return fallback;
        }
        String clean = hex.trim();
        if (clean.startsWith("#")) {
            clean = clean.substring(1);
        }
        if ((clean.length() != 6 && clean.length() != 8) || !isAllHexDigits(clean)) {
            return fallback;
        }
        try {
            int parsed = Integer.parseUnsignedInt(clean, 16);
            return clean.length() == 6 ? (0xFF000000 | parsed) : parsed;
        } catch (NumberFormatException ignored) {
            // fall back
        }
        return fallback;
    }

    private static boolean isAllHexDigits(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean hex =
                    (c >= '0' && c <= '9')
                            || (c >= 'a' && c <= 'f')
                            || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static String trim(Font font, String text, int maxWidth) {
        if (text == null || maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int limit = maxWidth - font.width(ellipsis);
        if (limit <= 0) {
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }
}
