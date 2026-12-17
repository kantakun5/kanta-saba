package dev.fugu.companion.fabric.client.life;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.life.LifeHudClientState;
import dev.fugu.companion.client.life.LifeHudLayoutMath;
import dev.fugu.companion.client.life.LifeHudLayoutMath.HudRects;
import dev.fugu.companion.client.life.LifeScreenModel;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import dev.fugu.companion.client.ui.McUiPalette;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.FuguCompanionClient;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Life-mode HUD (FLH1): main-job badge + slim XP bar, two life-skill slots with
 * dynamic key labels and cooldowns, and a pinned-quest/sonar one-line chip.
 * Shown only outside combat mode while {@link LifeClientState#isHudOpen()} holds;
 * {@code CombatHudOverlay} falls back to the legacy life chip otherwise.
 */
public final class LifeHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "life_hud");
    // 200 (not 224) so the default LIFE_HUD config (scale 0.85) ends before the
    // hotbar start (x=180) on a 542-wide logical screen: right edge ≈177-178.
    public static final int LIFE_HUD_BASE_W = 200;
    public static final int LIFE_HUD_BASE_H = 46;

    private static boolean errorLogged;

    private LifeHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, LifeHudOverlay::extractRenderState);
    }

    public static int[] measureBase() {
        return new int[] {LIFE_HUD_BASE_W, LIFE_HUD_BASE_H};
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
                return;
            }
            if (client.gui.screen() instanceof CombatHudLayoutScreen) {
                return;
            }
            LifeClientState state = LifeClientState.get();
            if (!state.isHudOpen()) {
                return;
            }
            if (client.gameDirectory != null) {
                CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
            }
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            renderAt(
                    graphics,
                    client.font,
                    sw,
                    sh,
                    CombatClientSettings.get().hudLayout(HudPart.LIFE_HUD),
                    state,
                    LifeClientState.monoMsNow(),
                    false);
        } catch (Throwable t) {
            if (!errorLogged) {
                errorLogged = true;
                LOG.warn("LifeHudOverlay render failed", t);
            }
        }
    }

    /** Layout-editor preview: live HUD data when held, otherwise a fixed sample. */
    public static ScreenRect renderPreviewAt(
            GuiGraphicsExtractor g, Font font, int sw, int sh, HudPartConfig cfg) {
        return renderAt(g, font, sw, sh, cfg, LifeClientState.get(), LifeClientState.monoMsNow(), true);
    }

    static ScreenRect renderAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            HudPartConfig cfg,
            LifeClientState state,
            long nowMonoMs,
            boolean preview) {
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.LIFE_HUD.defaultConfig();
        ScreenRect rect = CombatHudLayout.computeRect(sw, sh, LIFE_HUD_BASE_W, LIFE_HUD_BASE_H, safeCfg);
        float opacity = safeCfg.opacity();
        LifeHudClientState hud = state.hudClient();
        List<LifeHudClientState.MainJobView> mains = hud.mains();
        boolean sample = preview && !hud.isSnapshotPresent();
        LifeHudClientState.MainJobView main =
                sample
                        ? new LifeHudClientState.MainJobView(0, 10, 100L, 475L)
                        : mains.isEmpty() ? null : mains.get(0);
        boolean reduceMotion = FovClientSettings.reduceMotion();

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(safeCfg.scale(), safeCfg.scale());
            Rect base = new Rect(0, 0, LIFE_HUD_BASE_W, LIFE_HUD_BASE_H);
            HudRects parts = LifeHudLayoutMath.subdivide(base);

            int bg = CombatHudLayout.applyOpacity(McUiPalette.MICRO_TAG_BG, opacity);
            int outline = CombatHudLayout.applyOpacity(McUiPalette.CARD_OUTLINE, opacity);
            g.fill(0, 0, LIFE_HUD_BASE_W, LIFE_HUD_BASE_H, bg);
            g.outline(0, 0, LIFE_HUD_BASE_W, LIFE_HUD_BASE_H, outline);

            // Main badge + level.
            Rect badge = parts.mainBadge();
            if (main != null) {
                g.fill(
                        badge.x(), badge.y(), badge.right(), badge.bottom(),
                        CombatHudLayout.applyOpacity(McUiPalette.STAGE_CHIP_HOVER_BG, opacity));
                String label = main.jobName().isEmpty() ? "生活" : main.jobName();
                int labelW = font.width(label);
                g.text(
                        font,
                        trim(font, label, Math.max(12, badge.width() - 4)),
                        badge.x() + Math.max(2, (badge.width() - labelW) / 2),
                        badge.y() + 2,
                        CombatHudLayout.applyOpacity(McUiPalette.DARK_TEXT_PRIMARY, opacity),
                        true);
                String lv = "Lv" + main.level() + (mains.size() > 1 && !sample ? " 他" + (mains.size() - 1) + "職" : "");
                g.text(
                        font,
                        trim(font, lv, Math.max(12, badge.width() - 4)),
                        badge.x() + 2,
                        badge.y() + 11,
                        CombatHudLayout.applyOpacity(McUiPalette.DARK_GOLD, opacity),
                        true);
            }

            // Slim XP bar under the badge.
            Rect xpBar = parts.xpBar();
            g.fill(xpBar.x(), xpBar.y(), xpBar.right(), xpBar.bottom(), CombatHudLayout.applyOpacity(McUiPalette.BAR_TRACK, opacity));
            if (main != null) {
                Rect fill = LifeHudLayoutMath.xpFillRect(xpBar, main.xpFraction());
                if (fill.width() > 0) {
                    g.fill(fill.x(), fill.y(), fill.right(), fill.bottom(), CombatHudLayout.applyOpacity(McUiPalette.BAR_GOOD, opacity));
                }
            }

            // Skill slots 1/2 with dynamic key labels and cooldown seconds.
            renderSkillSlot(g, font, parts.skillSlot1(), 1, main, hud, state, nowMonoMs, opacity, preview);
            renderSkillSlot(g, font, parts.skillSlot2(), 2, main, hud, state, nowMonoMs, opacity, preview);

            // Pinned quest or sonar/wand note, one line.
            Rect line = parts.pinnedLine();
            String lineText = pinnedLineText(state, hud, nowMonoMs, preview);
            if (!lineText.isBlank()) {
                g.text(
                        font,
                        trim(font, lineText, Math.max(16, line.width() - 6)),
                        line.x() + 3,
                        line.y() + 1,
                        CombatHudLayout.applyOpacity(McUiPalette.DARK_TEXT_PRIMARY, opacity),
                        true);
            }

            // Floating gains above the box (static when reduce-motion is on). The pose
            // is translated to the box origin, so the float area must be computed in
            // local coordinates (negative y above the box) — parts.floatArea() is a
            // screen-coordinate rect and collapses to height 1 for a local (0,0) box.
            if (!sample) {
                List<LifeHudClientState.FloatView> floats = hud.visibleFloats(nowMonoMs);
                Rect area = LifeHudFloatLayoutMath.floatAreaForLocalBox(base);
                for (LifeHudFloatLayoutMath.Placement placement :
                        LifeHudFloatLayoutMath.placements(area, floats, nowMonoMs, reduceMotion)) {
                    LifeHudClientState.FloatView f = floats.get(placement.index());
                    String text = floatText(f);
                    if (!text.isBlank()) {
                        g.text(
                                font,
                                trim(font, text, Math.max(16, area.width() - 4)),
                                placement.x(),
                                placement.y(),
                                CombatHudLayout.applyOpacity(floatColor(f), opacity),
                                true);
                    }
                }
            }
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    private static void renderSkillSlot(
            GuiGraphicsExtractor g,
            Font font,
            Rect r,
            int slot,
            LifeHudClientState.MainJobView main,
            LifeHudClientState hud,
            LifeClientState state,
            long nowMonoMs,
            float opacity,
            boolean preview) {
        String keyLabel = FuguCompanionClient.jobSkillKeyLabel(slot);
        g.fill(r.x(), r.y(), r.right(), r.bottom(), CombatHudLayout.applyOpacity(McUiPalette.COUNTER_BG, opacity));
        g.outline(r.x(), r.y(), r.width(), r.height(), CombatHudLayout.applyOpacity(McUiPalette.BAR_TRACK, opacity));
        g.text(font, "[" + keyLabel + "]", r.x() + 2, r.y() + 1, CombatHudLayout.applyOpacity(McUiPalette.DARK_TEXT_PRIMARY, opacity), true);

        String skillName = "―";
        if (main != null) {
            LifeScreenModel model = state.screenModel();
            skillName =
                    model.skillSlotsForJob(main.jobId()).stream()
                            .filter(s -> s.slot() == slot)
                            .map(s -> LifeSkillLabels.skillName(
                                    LifeSkillLabels.resolvedSkillId(s.jobId(), s.skillOrdinal())))
                            .findFirst()
                            .orElse("―");
        } else if (preview) {
            skillName = LifeSkillLabels.skillNameForSlot(0, slot);
        }
        g.text(
                font,
                trim(font, skillName, Math.max(12, r.width() - 4)),
                r.x() + 2,
                r.y() + 10,
                CombatHudLayout.applyOpacity(McUiPalette.DARK_TEXT_MUTED, opacity),
                true);

        LifeHudClientState.CooldownView cd =
                LifeHudCooldownMath.findExactForMain(hud.cooldowns().values(), main, slot)
                        .orElse(null);
        if (cd != null && !cd.isReadyAt(nowMonoMs)) {
            String cdText = cd.remainingSecondsAt(nowMonoMs) + "s";
            int tw = font.width(cdText);
            g.text(
                    font,
                    cdText,
                    r.right() - 2 - tw,
                    r.y() + 1,
                    CombatHudLayout.applyOpacity(McUiPalette.DARK_CORAL_RED, opacity),
                    true);
            int curtainW = (int) Math.round(r.width() * Math.max(0.0, Math.min(1.0, cd.progressAt(nowMonoMs))));
            if (curtainW > 0) {
                g.fill(r.x() + 1, r.bottom() - 3, r.x() + 1 + curtainW, r.bottom() - 1, CombatHudLayout.applyOpacity(McUiPalette.BAR_GOOD, opacity));
            }
        } else {
            g.fill(r.x() + 1, r.y() + 1, r.right() - 1, r.y() + 2, CombatHudLayout.applyOpacity(McUiPalette.BAR_GOOD, opacity));
        }
    }

    private static String pinnedLineText(
            LifeClientState state, LifeHudClientState hud, long nowMonoMs, boolean preview) {
        var pinned = hud.pinnedQuest();
        if (pinned.isPresent()) {
            LifeHudClientState.PinnedQuestView p = pinned.get();
            String status =
                    p.statusEnum() == null ? "依頼" : p.statusEnum().label();
            return "依頼 " + p.progress() + "/" + p.goal() + " " + status;
        }
        if (state.vfxPreview().sonarVisible(nowMonoMs)) {
            return "鉱脈ソナー反応あり";
        }
        if (state.vfxPreview().wandVisible(nowMonoMs)) {
            return "ワンドゴースト表示中";
        }
        if (preview) {
            return "依頼 ―";
        }
        return "";
    }

    private static String floatText(LifeHudClientState.FloatView f) {
        return switch (f.floatKind()) {
            case COIN_MINOR -> "+" +trimAmount(f.amountMinorOrXp() / 100L) + " C";
            case JOB_XP -> "+" + f.amountMinorOrXp() + " XP";
            case LEVEL_UP -> "レベルアップ！";
            case UNKNOWN -> "";
        };
    }

    private static String trimAmount(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    private static int floatColor(LifeHudClientState.FloatView f) {
        return switch (f.floatKind()) {
            case COIN_MINOR -> McUiPalette.DARK_GOLD;
            case JOB_XP -> McUiPalette.DARK_GREEN;
            case LEVEL_UP -> McUiPalette.DARK_YELLOW;
            case UNKNOWN -> McUiPalette.DARK_TEXT_PRIMARY;
        };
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
            return font.plainSubstrByWidth(text, maxWidth, false);
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }

}
