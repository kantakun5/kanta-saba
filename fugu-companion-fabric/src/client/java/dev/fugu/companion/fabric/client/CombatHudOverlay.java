package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.CombatStatsSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummySnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.SkillSlotState;
import dev.fugu.companion.client.combat.CombatStateSnapshot.TargetSnapshot;
import dev.fugu.companion.client.combat.SkillIconCatalog;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 60fps Combat HUD overlay: life-mode chip, customizable soul/combo/7-slot skill bar, keybind
 * hint panel, and training dummy DPS card.
 */
public final class CombatHudOverlay {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-companion");
    private static final Identifier HUD_ID = Identifier.fromNamespaceAndPath("fugu", "combat_hud");
    private static final int SKILL_SLOT_W = 36;
    private static final int SKILL_SLOT_GAP = 3;
    private static final int SKILL_BAR_W = SKILL_SLOT_W * 7 + SKILL_SLOT_GAP * 6;
    private static final int SKILL_SLOT_H = 34;
    private static final int SKILL_BASE_W = SKILL_BAR_W + 8;
    private static final int SKILL_BASE_H = 56;
    static final int TARGET_BAR_BASE_W = 192;
    static final int TARGET_BAR_BASE_H = 34;
    private static final long ACTIVE_CAST_HIGHLIGHT_MS = 450L;
    private static final Object ANIM_LOCK = new Object();
    private static final long[] LAST_CD_START_MS = new long[6];
    private static final long[] PREV_CD_MS = new long[6];
    private static String lastTargetKey = "";
    private static double targetDisplayHp;
    private static double targetTrailHp;
    private static long targetLastAnimMs;
    private static boolean renderErrorLogged;

    private CombatHudOverlay() {}

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, CombatHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            if (CombatStudioOverlay.isCutinHidingOtherHud()) {
                return;
            }
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.gui == null || client.gui.hud == null || client.gui.hud.isHidden()) {
                return;
            }
            if (client.gui.screen() instanceof CombatHudLayoutScreen) {
                return;
            }
            CombatHudState state = CombatHudState.get();
            CombatStateSnapshot snap = state.snapshot().orElse(null);
            if (snap == null) {
                return;
            }
            if (client.gameDirectory != null) {
                CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
                FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
            }
            CombatClientSettings settings = CombatClientSettings.get();
            Font font = client.font;
            int sw = client.getWindow().getGuiScaledWidth();
            int sh = client.getWindow().getGuiScaledHeight();
            long now = System.currentTimeMillis();

            if (!snap.isCombatMode()) {
                if (!(client.gui.screen() instanceof ChatScreen)) {
                    renderLifeChip(graphics, font, sh, snap);
                }
                if (snap.dummy().active()) {
                    renderDummyPanelAt(
                            graphics,
                            font,
                            sw,
                            sh,
                            snap.dummy(),
                            settings.hudLayout(HudPart.DUMMY_PANEL));
                }
                return;
            }

            renderSkillBarAt(
                    graphics,
                    font,
                    state,
                    snap,
                    sw,
                    sh,
                    now,
                    settings.hudLayout(HudPart.SKILL_BAR));
            renderHintPanelAt(
                    graphics,
                    font,
                    sw,
                    sh,
                    settings.hintMode(),
                    settings.hudLayout(HudPart.HINT_PANEL),
                    false);
            if (snap.target().active()) {
                renderTargetBarAt(
                        graphics,
                        font,
                        sw,
                        sh,
                        snap.target(),
                        settings.hudLayout(HudPart.TARGET_BAR),
                        now);
            }
            if (snap.dummy().active()) {
                renderDummyPanelAt(
                        graphics,
                        font,
                        sw,
                        sh,
                        snap.dummy(),
                        settings.hudLayout(HudPart.DUMMY_PANEL));
            }
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("CombatHudOverlay render failed", t);
            }
        }
    }

    private static void renderLifeChip(
            GuiGraphicsExtractor graphics, Font font, int sh, CombatStateSnapshot snap) {
        String modeKey = CombatKeyBindings.keyLabel(CombatKeyBindings.combatModeKey(), "G");
        String label = "[生活] [" + modeKey + "] 戦闘へ";
        int w = font.width(label) + 10;
        int x = 6;
        int y = sh - 20;
        int accent = jobAccentColor(snap == null ? "" : snap.job());
        graphics.fill(x, y, x + w, y + 14, 0x90101620);
        graphics.fill(x + 1, y + 1, x + 3, y + 13, accent);
        graphics.outline(x, y, w, 14, accent);
        graphics.text(font, label, x + 5, y + 3, 0xFFA7F3D0, true);
    }

    static int[] measureSkillBarBase() {
        return new int[] {SKILL_BASE_W, SKILL_BASE_H};
    }

    static int[] measureTargetBarBase() {
        return new int[] {TARGET_BAR_BASE_W, TARGET_BAR_BASE_H};
    }

    static int[] measureHintPanelBase(Font font, HintMode hintMode, boolean forcePreview) {
        List<String> lines = hintLines(hintMode, forcePreview);
        if (lines.isEmpty()) {
            return new int[] {0, 0};
        }
        int textW = 0;
        for (String line : lines) {
            textW = Math.max(textW, font.width(line));
        }
        int panelW = Math.max(96, textW + 8);
        int panelH = lines.size() * 10 + 6;
        return new int[] {panelW, panelH};
    }

    static int[] measureDummyPanelBase(Font font, DummySnapshot dummy) {
        List<String> lines = dummyLines(dummy);
        int maxTextW = 0;
        for (String line : lines) {
            maxTextW = Math.max(maxTextW, font.width(line));
        }
        int panelW = Math.max(96, maxTextW + 10);
        int panelH = lines.size() * 10 + 6;
        return new int[] {panelW, panelH};
    }

    static ScreenRect renderSkillBarAt(
            GuiGraphicsExtractor g,
            Font font,
            CombatHudState state,
            CombatStateSnapshot snap,
            int sw,
            int sh,
            long now,
            HudPartConfig cfg) {
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.SKILL_BAR.defaultConfig();
        CombatStateSnapshot safeSnap = snap != null ? snap : previewSnapshot();
        int[] base = measureSkillBarBase();
        ScreenRect rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], safeCfg);
        float op = safeCfg.opacity();
        boolean live = state != null && state.snapshot().orElse(null) == safeSnap;

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(safeCfg.scale(), safeCfg.scale());

            int barX = 4;
            int headerY = 3;
            int slotsTop = 18;

            if (!safeSnap.notice().isEmpty()) {
                int noticeY = rect.y() < 16 ? base[1] + 3 : -11;
                g.centeredText(
                        font,
                        trim(font, safeSnap.notice(), SKILL_BAR_W + 40),
                        base[0] / 2,
                        noticeY,
                        CombatHudLayout.applyOpacity(0xFFFDE68A, op));
            }

            int jobAccent = jobAccentColor(safeSnap.job());
            g.fill(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xEE0B101A, op));
            g.fill(1, 1, base[0] - 1, 2, CombatHudLayout.applyOpacity(jobAccent, op));
            g.outline(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xFF283548, op));

            int soulW = Math.max(70, SKILL_BAR_W / 2 - 4);
            int soulCap = Math.max(1, safeSnap.soulCap());
            double soulRatio = Math.max(0.0, Math.min(1.0, safeSnap.souls() / (double) soulCap));
            g.fill(barX, headerY, barX + soulW, headerY + 11, CombatHudLayout.applyOpacity(0xB80E1420, op));
            g.fill(
                    barX + 1,
                    headerY + 1,
                    barX + 1 + (int) Math.round((soulW - 2) * soulRatio),
                    headerY + 10,
                    CombatHudLayout.applyOpacity(0xFF0284C7, op));
            g.outline(barX, headerY, soulW, 11, CombatHudLayout.applyOpacity(0xFF38BDF8, op));
            String soulText = "魂 " + safeSnap.souls() + "/" + safeSnap.soulCap();
            g.text(font, soulText, barX + 4, headerY + 2, CombatHudLayout.applyOpacity(0xFFF8FAFC, op), true);

            long comboRemain = live ? state.comboRemainMs(now) : safeSnap.comboRemainMs();
            long justDodge = live ? state.justDodgeRemainMs(now) : safeSnap.justDodgeMs();
            int comboX = barX + soulW + 6;
            int comboW = barX + SKILL_BAR_W - comboX;
            if (justDodge > 0L) {
                g.fill(comboX, headerY, comboX + comboW, headerY + 11, CombatHudLayout.applyOpacity(0xC83B2A06, op));
                g.outline(comboX, headerY, comboW, 11, CombatHudLayout.applyOpacity(0xFFFBBF24, op));
                g.centeredText(
                        font,
                        "⚡ジャスト回避",
                        comboX + comboW / 2,
                        headerY + 2,
                        CombatHudLayout.applyOpacity(0xFFFDE047, op));
            } else if (comboRemain > 0L && safeSnap.comboMaxMs() > 0L) {
                double cRatio = Math.max(0.0, Math.min(1.0, comboRemain / (double) safeSnap.comboMaxMs()));
                g.fill(comboX, headerY, comboX + comboW, headerY + 11, CombatHudLayout.applyOpacity(0xB8181410, op));
                g.fill(
                        comboX + 1,
                        headerY + 1,
                        comboX + 1 + (int) Math.round((comboW - 2) * cRatio),
                        headerY + 10,
                        CombatHudLayout.applyOpacity(0xFFD97706, op));
                g.outline(comboX, headerY, comboW, 11, CombatHudLayout.applyOpacity(0xFFF59E0B, op));
                String comboText =
                        String.format(Locale.ROOT, "COMBO x%d %.1fs", safeSnap.comboIndex(), comboRemain / 1000.0);
                g.text(
                        font,
                        trim(font, comboText, comboW - 6),
                        comboX + 3,
                        headerY + 2,
                        CombatHudLayout.applyOpacity(0xFFFFFBEB, op),
                        true);
            } else {
                String jobName = safeSnap.jobDisplay().isEmpty() ? safeSnap.job() : safeSnap.jobDisplay();
                if (!jobName.isEmpty()) {
                    g.fill(comboX, headerY, comboX + comboW, headerY + 11, CombatHudLayout.applyOpacity(0xE80A0F1A, op));
                    g.fill(comboX + 1, headerY + 1, comboX + 3, headerY + 10, CombatHudLayout.applyOpacity(jobAccent, op));
                    g.outline(comboX, headerY, comboW, 11, CombatHudLayout.applyOpacity(jobAccent, op));
                    CombatSkillIcons.drawJobCrest(g, safeSnap.job(), comboX + 5, headerY + 1, 9, op);
                    g.centeredText(
                            font,
                            trim(font, jobName, comboW - 20),
                            comboX + 15 + Math.max(0, (comboW - 17) / 2),
                            headerY + 2,
                            CombatHudLayout.applyOpacity(jobHeaderTextColor(safeSnap.job()), op));
                }
            }

            for (int visual = 0; visual < 7; visual++) {
                int x = barX + visual * (SKILL_SLOT_W + SKILL_SLOT_GAP);
                if (visual == 5) {
                    long dodgeRem = live ? state.dodgeRemainMs(now) : safeSnap.dodgeCdMs();
                    renderDodgeSlot(
                            g,
                            font,
                            safeSnap,
                            dodgeRem,
                            x,
                            slotsTop,
                            SKILL_SLOT_W,
                            SKILL_SLOT_H,
                            op);
                } else {
                    int slotIndex = visual == 6 ? 5 : visual;
                    long rem =
                            live
                                    ? state.remainingCdMs(slotIndex, now)
                                    : safeSnap.slot(slotIndex).map(SkillSlotState::cdMs).orElse(0L);
                    renderSkillSlot(
                            g,
                            font,
                            safeSnap,
                            slotIndex,
                            rem,
                            now,
                            live,
                            x,
                            slotsTop,
                            SKILL_SLOT_W,
                            SKILL_SLOT_H,
                            op);
                }
            }
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    private static long recordCooldownTransition(int slotIndex, long rem, long nowMs) {
        if (slotIndex < 0 || slotIndex >= LAST_CD_START_MS.length) {
            return Long.MAX_VALUE;
        }
        synchronized (ANIM_LOCK) {
            long prev = PREV_CD_MS[slotIndex];
            if (rem > 0L && (prev <= 0L || rem > prev + 250L)) {
                LAST_CD_START_MS[slotIndex] = nowMs;
            }
            PREV_CD_MS[slotIndex] = rem;
            long started = LAST_CD_START_MS[slotIndex];
            if (started <= 0L || nowMs < started) {
                return Long.MAX_VALUE;
            }
            return nowMs - started;
        }
    }

    private static void renderSkillSlot(
            GuiGraphicsExtractor g,
            Font font,
            CombatStateSnapshot snap,
            int slotIndex,
            long rem,
            long now,
            boolean live,
            int x,
            int y,
            int w,
            int h,
            float op) {
        SkillSlotState s = snap.slot(slotIndex).orElse(null);
        String key = CombatKeyBindings.skillKeyLabel(slotIndex);
        if (s == null || s.name().isEmpty()) {
            if (live) {
                recordCooldownTransition(slotIndex, 0L, now);
            }
            g.fill(x, y, x + w, y + h, CombatHudLayout.applyOpacity(0xE80E131D, op));
            g.outline(x, y, w, h, CombatHudLayout.applyOpacity(0xFF334155, op));
            g.text(font, key, x + 2, y + 2, CombatHudLayout.applyOpacity(0xFF94A3B8, op), true);
            g.centeredText(font, "--", x + w / 2, y + h / 2 - 3, CombatHudLayout.applyOpacity(0xFF64748B, op));
            return;
        }

        boolean lowSoul = snap.souls() < s.soulCost();
        boolean ready = rem <= 0L && !lowSoul;
        boolean isUlt = s.ult() || slotIndex == 5;
        boolean ultReadyPulse = isUlt && ready;
        long castElapsed = live ? recordCooldownTransition(slotIndex, rem, now) : Long.MAX_VALUE;
        boolean activeCast = castElapsed >= 0L && castElapsed <= ACTIVE_CAST_HIGHLIGHT_MS;

        int border = CombatHudLayout.applyOpacity(rarityColor(s.rarity(), s.ult()), op);
        int bg = CombatHudLayout.applyOpacity(lowSoul && rem <= 0L ? 0xF02A1215 : 0xF0111827, op);
        g.fill(x, y, x + w, y + h, bg);

        int iconX = x + (w - 16) / 2;
        int iconY = y + 6;
        if (rem > 0L || lowSoul) {
            CombatSkillIcons.drawSkillTinted(
                    g,
                    s.id(),
                    snap.job(),
                    s.element(),
                    slotIndex,
                    iconX,
                    iconY,
                    16,
                    CombatHudLayout.applyOpacity(0xFF8C9BB0, op));
        } else {
            CombatSkillIcons.drawSkill(
                    g, s.id(), snap.job(), s.element(), slotIndex, iconX, iconY, 16, op);
        }

        if (rem > 0L && s.cdMaxMs() > 0L) {
            double ratio = Math.max(0.0, Math.min(1.0, rem / (double) s.cdMaxMs()));
            int curtainH = Math.max(1, (int) Math.round(h * ratio));
            g.fill(x + 1, y + h - curtainH, x + w - 1, y + h - 1, CombatHudLayout.applyOpacity(0xB405070B, op));
        } else if (ready) {
            g.fill(x + 1, y + 1, x + w - 1, y + 2, CombatHudLayout.applyOpacity(0xFF4ADE80, op));
        }
        g.outline(x, y, w, h, border);

        boolean reduceMotion = FovClientSettings.reduceMotion();
        if (ultReadyPulse) {
            double pulse = reduceMotion ? 1.0 : (0.55 + 0.45 * Math.sin(now * 0.0065));
            int pulseAlpha = Math.max(96, Math.min(255, (int) Math.round(255 * pulse * CombatHudLayout.clampOpacity(op))));
            int goldOuter = (pulseAlpha << 24) | 0xFFD84D;
            int goldInner = CombatHudLayout.applyOpacity(0xFFFFD84D, op);
            g.outline(x - 1, y - 1, w + 2, h + 2, goldOuter);
            g.outline(x, y, w, h, goldInner);
            CombatSkillIcons.drawUltCrown(g, x + w - 10, y + 1, 9, op);
        }
        if (activeCast) {
            double castFade = reduceMotion ? 0.85 : Math.max(0.0, 1.0 - (castElapsed / (double) ACTIVE_CAST_HIGHLIGHT_MS));
            int jobAccent = jobAccentColor(snap.job());
            int castAlpha = Math.max(64, Math.min(255, (int) Math.round(255 * castFade * CombatHudLayout.clampOpacity(op))));
            g.outline(x - 1, y - 1, w + 2, h + 2, (castAlpha << 24) | (jobAccent & 0xFFFFFF));
            g.outline(x, y, w, h, (castAlpha << 24) | 0xFFFFFF);
        }

        g.text(font, key, x + 2, y + 2, CombatHudLayout.applyOpacity(0xFFE2E8F0, op), true);
        if (s.soulCost() > 0) {
            String cost = String.valueOf(s.soulCost());
            int cw = font.width(cost);
            int costX = ultReadyPulse ? (x + w - cw - 11) : (x + w - cw - 2);
            g.text(
                    font,
                    cost,
                    costX,
                    y + 2,
                    CombatHudLayout.applyOpacity(lowSoul ? 0xFFF87171 : 0xFF38BDF8, op),
                    true);
        }

        if (rem > 0L) {
            String cdText = String.format(Locale.ROOT, "%.1f", rem / 1000.0);
            g.centeredText(font, cdText, x + w / 2, y + 10, CombatHudLayout.applyOpacity(0xFFFEE2E2, op));
            g.centeredText(font, trim(font, s.name(), w - 4), x + w / 2, y + 24, CombatHudLayout.applyOpacity(0xFF94A3B8, op));
        } else if (lowSoul) {
            g.centeredText(font, "魂不足", x + w / 2, y + 24, CombatHudLayout.applyOpacity(0xFFF87171, op));
        } else {
            String shortName = trim(font, s.name(), w - 4);
            g.centeredText(
                    font,
                    shortName,
                    x + w / 2,
                    y + 24,
                    CombatHudLayout.applyOpacity(s.evolved() ? 0xFFFDE047 : 0xFFF8FAFC, op));
        }
    }

    private static void renderDodgeSlot(
            GuiGraphicsExtractor g,
            Font font,
            CombatStateSnapshot snap,
            long rem,
            int x,
            int y,
            int w,
            int h,
            float op) {
        String key = CombatKeyBindings.keyLabel(CombatKeyBindings.combatDodgeKey(), "F");
        g.fill(x, y, x + w, y + h, CombatHudLayout.applyOpacity(0xF0101C1A, op));
        int iconX = x + (w - 16) / 2;
        int iconY = y + 6;
        if (rem > 0L) {
            CombatSkillIcons.drawDodgeTinted(g, iconX, iconY, 16, CombatHudLayout.applyOpacity(0xFF8C9BB0, op));
        } else {
            CombatSkillIcons.drawDodge(g, iconX, iconY, 16, op);
        }
        if (rem > 0L && snap.dodgeMaxMs() > 0L) {
            double ratio = Math.max(0.0, Math.min(1.0, rem / (double) snap.dodgeMaxMs()));
            int curtainH = Math.max(1, (int) Math.round(h * ratio));
            g.fill(x + 1, y + h - curtainH, x + w - 1, y + h - 1, CombatHudLayout.applyOpacity(0xB405070B, op));
        } else {
            g.fill(x + 1, y + 1, x + w - 1, y + 2, CombatHudLayout.applyOpacity(0xFF34D399, op));
        }
        g.outline(x, y, w, h, CombatHudLayout.applyOpacity(0xFF34D399, op));
        g.text(font, key, x + 2, y + 2, CombatHudLayout.applyOpacity(0xFFE2E8F0, op), true);
        if (rem > 0L) {
            g.centeredText(
                    font,
                    String.format(Locale.ROOT, "%.1f", rem / 1000.0),
                    x + w / 2,
                    y + 10,
                    CombatHudLayout.applyOpacity(0xFFFEE2E2, op));
            g.centeredText(font, "回避", x + w / 2, y + 24, CombatHudLayout.applyOpacity(0xFF94A3B8, op));
        } else {
            g.centeredText(font, "回避", x + w / 2, y + 24, CombatHudLayout.applyOpacity(0xFFA7F3D0, op));
        }
    }

    static ScreenRect renderHintPanelAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            HintMode hintMode,
            HudPartConfig cfg,
            boolean forcePreview) {
        List<String> lines = hintLines(hintMode, forcePreview);
        if (lines.isEmpty()) {
            return null;
        }
        int[] base = measureHintPanelBase(font, hintMode, forcePreview);
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.HINT_PANEL.defaultConfig();
        ScreenRect rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], safeCfg);
        float op = safeCfg.opacity();

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(safeCfg.scale(), safeCfg.scale());
            g.fill(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xEA0D111A, op));
            g.outline(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xFF3B4861, op));
            int lineColor = CombatHudLayout.applyOpacity(0xFFE2E8F0, op);
            for (int i = 0; i < lines.size(); i++) {
                g.text(font, trim(font, lines.get(i), Math.max(1, base[0] - 8)), 4, 4 + i * 10, lineColor, true);
            }
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    static ScreenRect renderDummyPanelAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            DummySnapshot dummy,
            HudPartConfig cfg) {
        DummySnapshot safeDummy = dummy != null ? dummy : DummySnapshot.EMPTY;
        int[] base = measureDummyPanelBase(font, safeDummy);
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.DUMMY_PANEL.defaultConfig();
        ScreenRect rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], safeCfg);
        float op = safeCfg.opacity();
        List<String> lines = dummyLines(safeDummy);

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(safeCfg.scale(), safeCfg.scale());
            g.fill(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xEE0E1420, op));
            g.outline(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xFFF59E0B, op));
            for (int i = 0; i < lines.size(); i++) {
                int rawColor = i == 0 ? 0xFFFBBF24 : (i == 1 ? 0xFF4ADE80 : 0xFFE2E8F0);
                g.text(font, lines.get(i), 5, 4 + i * 10, CombatHudLayout.applyOpacity(rawColor, op), true);
            }
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    static ScreenRect renderTargetBarAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            TargetSnapshot target,
            HudPartConfig cfg,
            long nowMs) {
        TargetSnapshot safeTarget = target != null ? target : TargetSnapshot.EMPTY;
        if (!safeTarget.active()) {
            return null;
        }
        int[] base = measureTargetBarBase();
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.TARGET_BAR.defaultConfig();
        ScreenRect rect = CombatHudLayout.computeRect(sw, sh, base[0], base[1], safeCfg);
        float op = safeCfg.opacity();
        int w = base[0];
        int h = base[1];
        double maxHp = Math.max(1.0, safeTarget.maxHp());
        double hp = Math.max(0.0, Math.min(maxHp, safeTarget.hp()));
        double animDisplayHp;
        double animTrailHp;
        boolean reduceMotion = FovClientSettings.reduceMotion();
        String key = safeTarget.name() + "|" + Math.round(maxHp * 10.0) + "|" + safeTarget.boss();
        synchronized (ANIM_LOCK) {
            if (!key.equals(lastTargetKey) || targetLastAnimMs <= 0L || reduceMotion) {
                lastTargetKey = key;
                targetDisplayHp = hp;
                targetTrailHp = hp;
                targetLastAnimMs = nowMs;
            } else {
                double dt = Math.max(0.0, Math.min(0.25, (nowMs - targetLastAnimMs) / 1000.0));
                targetLastAnimMs = nowMs;
                double fillAlpha = 1.0 - Math.exp(-18.0 * dt);
                targetDisplayHp += (hp - targetDisplayHp) * fillAlpha;
                if (targetTrailHp < targetDisplayHp) {
                    targetTrailHp = targetDisplayHp;
                } else {
                    double trailAlpha = 1.0 - Math.exp(-4.5 * dt);
                    targetTrailHp += (targetDisplayHp - targetTrailHp) * trailAlpha;
                }
            }
            animDisplayHp = targetDisplayHp;
            animTrailHp = targetTrailHp;
        }

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(safeCfg.scale(), safeCfg.scale());

            boolean boss = safeTarget.boss();
            int topAccent = boss ? 0xFFFFB830 : 0xFFFF6B57;
            int border = boss ? 0xFFFFD84D : 0xFF334155;
            g.fill(0, 0, w, h, CombatHudLayout.applyOpacity(0xEC0B101A, op));
            g.fill(1, 1, w - 1, 2, CombatHudLayout.applyOpacity(topAccent, op));
            g.outline(0, 0, w, h, CombatHudLayout.applyOpacity(border, op));

            if (boss) {
                CombatSkillIcons.drawBossSkull(g, 4, 2, 10, op);
            } else {
                CombatSkillIcons.drawTargetReticle(g, 4, 2, 10, op);
            }

            String distText = String.format(Locale.ROOT, "%.1fm", safeTarget.dist());
            int distW = font.width(distText);
            String nameText = trim(font, safeTarget.name().isEmpty() ? "ターゲット" : safeTarget.name(), Math.max(20, w - distW - 22));
            g.text(
                    font,
                    nameText,
                    16,
                    3,
                    CombatHudLayout.applyOpacity(boss ? 0xFFFFD85A : 0xFFF8FAFC, op),
                    true);
            g.text(
                    font,
                    distText,
                    w - 4 - distW,
                    3,
                    CombatHudLayout.applyOpacity(0xFFCBD5E1, op),
                    true);

            int barX = 4;
            int barY = 13;
            int barW = w - 8;
            int barH = 10;
            g.fill(barX, barY, barX + barW, barY + barH, CombatHudLayout.applyOpacity(0xD8070B12, op));
            g.outline(barX, barY, barW, barH, CombatHudLayout.applyOpacity(0xFF1E293B, op));

            int innerW = Math.max(1, barW - 2);
            double fillRatio = Math.max(0.0, Math.min(1.0, animDisplayHp / maxHp));
            double trailRatio = Math.max(fillRatio, Math.min(1.0, animTrailHp / maxHp));
            int fillW = Math.max(0, Math.min(innerW, (int) Math.round(innerW * fillRatio)));
            int trailW = Math.max(fillW, Math.min(innerW, (int) Math.round(innerW * trailRatio)));
            if (trailW > fillW) {
                g.fill(barX + 1 + fillW, barY + 1, barX + 1 + trailW, barY + barH - 1, CombatHudLayout.applyOpacity(0xD8F8FAFC, op));
            }
            if (fillW > 0) {
                int fillColor = boss ? 0xFFD93848 : 0xFFE14B5A;
                int hiColor = boss ? 0xFFFFB830 : 0xFFFF8A80;
                g.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + barH - 1, CombatHudLayout.applyOpacity(fillColor, op));
                g.fill(barX + 1, barY + 1, barX + 1 + fillW, barY + 2, CombatHudLayout.applyOpacity(hiColor, op));
            }
            String hpText = formatHp(hp) + " / " + formatHp(maxHp);
            g.centeredText(font, hpText, w / 2, barY + 1, CombatHudLayout.applyOpacity(0xFFF8FAFC, op));

            List<String> debuffs = safeTarget.debuffs();
            if (!debuffs.isEmpty()) {
                int cx = 4;
                int cy = 24;
                int count = Math.min(TargetSnapshot.MAX_DEBUFFS, debuffs.size());
                for (int i = 0; i < count; i++) {
                    String code = debuffs.get(i);
                    String label = SkillIconCatalog.debuffLabelJa(code);
                    int rgb = SkillIconCatalog.debuffColorRgb(code);
                    int labelW = font.width(label);
                    int chipW = 12 + labelW;
                    if (cx + chipW > w - 4) {
                        break;
                    }
                    g.fill(cx, cy, cx + chipW, cy + 8, CombatHudLayout.applyOpacity(0x90141B29, op));
                    CombatSkillIcons.drawDebuff(g, code, cx + 1, cy, 8, op);
                    g.text(
                            font,
                            label,
                            cx + 10,
                            cy,
                            CombatHudLayout.applyOpacity(0xFF000000 | rgb, op),
                            true);
                    cx += chipW + 2;
                }
            }
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    private static String formatHp(double value) {
        double rounded = Math.round(value * 10.0) / 10.0;
        if (Math.abs(rounded - Math.rint(rounded)) < 0.05) {
            return String.valueOf((long) Math.rint(rounded));
        }
        return String.format(Locale.ROOT, "%.1f", rounded);
    }

    static CombatStateSnapshot previewSnapshot() {
        List<SkillSlotState> slots =
                List.of(
                        new SkillSlotState(0, "hunter_rain", "矢雨", false, 3, "RARE", "WIND", 15, 0L, 4000L, false, true),
                        new SkillSlotState(1, "hunter_trap", "罠", false, 2, "COMMON", "POISON", 10, 1800L, 6000L, false, false),
                        new SkillSlotState(2, "hunter_blast", "爆発矢", false, 4, "EPIC", "FIRE", 20, 0L, 5000L, false, true),
                        new SkillSlotState(3, "hunter_mark", "標的", false, 2, "RARE", "SHADOW", 15, 0L, 8000L, false, true),
                        new SkillSlotState(4, "hunter_rapid", "連射", true, 5, "LEGENDARY", "LIGHTNING", 25, 0L, 7000L, false, true),
                        new SkillSlotState(5, "hunter_ult", "百獣の斉射", true, 1, "LEGENDARY", "WIND", 60, 0L, 25000L, true, true));
        return new CombatStateSnapshot(
                1,
                "hunter",
                "ハンター",
                "CROSSBOW",
                "COMBAT",
                85,
                100,
                3,
                2400L,
                4000L,
                12,
                4,
                0L,
                2500L,
                0L,
                slots,
                8,
                0,
                CombatStatsSnapshot.EMPTY,
                previewDummy(),
                "",
                previewTarget(),
                List.of());
    }

    static DummySnapshot previewDummy() {
        return new DummySnapshot(true, 148.5, 2970.0, 420.0, 12, "通常");
    }

    static TargetSnapshot previewTarget() {
        return new TargetSnapshot(true, "訓練かかし", 14.5, 20.0, 4.2, false, List.of("BURN", "MARK"));
    }

    private static List<String> hintLines(HintMode hintMode, boolean forcePreview) {
        HintMode mode = hintMode != null ? hintMode : HintMode.FULL;
        if (mode == HintMode.OFF && !forcePreview) {
            return List.of();
        }
        String kMode = CombatKeyBindings.keyLabel(CombatKeyBindings.combatModeKey(), "G");
        String kDodge = CombatKeyBindings.keyLabel(CombatKeyBindings.combatDodgeKey(), "F");
        String kMacro = CombatKeyBindings.keyLabel(CombatKeyBindings.combatMacroKey(), "C");
        String kMenu = CombatKeyBindings.keyLabel(CombatKeyBindings.combatMenuKey(), "I");
        String kPersp = CombatKeyBindings.keyLabel(CombatKeyBindings.combatPerspectiveKey(), "K");
        String kShoulder = CombatKeyBindings.keyLabel(CombatKeyBindings.combatShoulderKey(), "L");
        boolean compact = mode == HintMode.COMPACT || mode == HintMode.OFF;
        return compact
                ? List.of(
                        "[" + kMode + "]生活 [" + kDodge + "]回避 [" + kMenu + "]画面",
                        "[右]重撃 [" + kPersp + "]視点")
                : List.of(
                        "[" + kMode + "]生活 [" + kDodge + "]回避 [右]重撃",
                        "[" + kMacro + "]コンボ [" + kMenu + "]戦闘画面",
                        "[" + kPersp + "]視点 [" + kShoulder + "]肩左右");
    }

    private static List<String> dummyLines(DummySnapshot dummy) {
        DummySnapshot safe = dummy != null ? dummy : DummySnapshot.EMPTY;
        String profile = safe.profile().isEmpty() ? "通常" : safe.profile();
        return List.of(
                "訓練かかし [" + profile + "]",
                String.format(Locale.ROOT, "5s DPS: %.1f", safe.dps5s()),
                String.format(Locale.ROOT, "累計: %.0f  最大: %.0f", safe.total(), safe.maxHit()),
                "ヒット数: " + safe.hits());
    }

    public static int jobAccentColor(String jobId) {
        if (jobId == null) {
            return 0xFF38BDF8;
        }
        return switch (jobId.toLowerCase(Locale.ROOT)) {
            case "hunter" -> 0xFF38BDF8;
            case "warrior" -> 0xFFF97316;
            case "mage" -> 0xFF60A5FA;
            case "assassin" -> 0xFFC084FC;
            case "priest" -> 0xFFFDE047;
            case "necromancer" -> 0xFF34D399;
            default -> 0xFF38BDF8;
        };
    }

    public static int jobHeaderTextColor(String jobId) {
        if (jobId == null) {
            return 0xFFE8F8FF;
        }
        return switch (jobId.toLowerCase(Locale.ROOT)) {
            case "warrior" -> 0xFFFFEFE0;
            case "mage" -> 0xFFE6F4FF;
            case "assassin" -> 0xFFF8ECFF;
            case "hunter" -> 0xFFE0FAFF;
            case "priest" -> 0xFFFFFBE0;
            case "necromancer" -> 0xFFE0FFF2;
            default -> 0xFFE8F8FF;
        };
    }

    private static int rarityColor(String rarity, boolean ult) {
        String r = rarity == null ? "" : rarity.toUpperCase(Locale.ROOT);
        return switch (r) {
            case "LEGENDARY" -> 0xFFFFB830;
            case "EPIC" -> 0xFFC055FF;
            case "RARE" -> 0xFF38BDF8;
            default -> ult ? 0xFFFF6B35 : 0xFF94A3B8;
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
            return ellipsis;
        }
        return font.plainSubstrByWidth(text, limit, false) + ellipsis;
    }
}
