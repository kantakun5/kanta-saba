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
import dev.fugu.companion.fabric.client.HitFeedbackRuntime.ReticleMarkerView;
import dev.fugu.companion.fabric.client.life.LifeClientState;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvents;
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
    static final int TARGET_BAR_HP_Y = 13;
    static final int TARGET_BAR_HP_H = 10;
    static final int TARGET_DEBUFF_ROW_Y = 25;
    static final int TARGET_DEBUFF_POP_OUTLINE_H = 10;
    static final int TARGET_BAR_BASE_H = 35;
    static final int TARGET_BAR_STANCE_BAR_H = 2;
    private static final long ACTIVE_CAST_HIGHLIGHT_MS = 450L;
    static final long CD_READY_FLASH_MS = 260L;
    static final long CD_READY_AUDIO_DEBOUNCE_MS = 80L;
    static final long DEBUFF_POP_TTL_MS = 240L;
    static final long DEBUFF_POP_LIFT_MS = 100L;
    private static final Object ANIM_LOCK = new Object();
    private static final long[] LAST_CD_START_MS = new long[6];
    private static final long[] LAST_CD_READY_MS = new long[6];
    private static final long[] PREV_CD_MS = new long[6];
    private static final String[] LAST_CD_SKILL_IDS = new String[6];
    private static String lastCdJob = "";
    private static long lastReadyAudioMs;
    private static String lastTargetKey = "";
    private static String lastDebuffTargetKey = "";
    private static final Map<String, Long> TARGET_DEBUFF_FIRST_SEEN_MS = new HashMap<>();
    private static double targetDisplayHp;
    private static double targetTrailHp;
    private static long targetLastAnimMs;
    private static boolean renderErrorLogged;

    record RectBounds(int x1, int y1, int x2, int y2) {
        boolean overlaps(RectBounds other) {
            return other != null
                    && x1 < other.x2
                    && x2 > other.x1
                    && y1 < other.y2
                    && y2 > other.y1;
        }

        boolean overlaps(ScreenRect other) {
            return other != null
                    && x1 < other.x() + other.width()
                    && x2 > other.x()
                    && y1 < other.y() + other.height()
                    && y2 > other.y();
        }
    }

    record ReticleGeometry(
            int cx,
            int cy,
            RectBounds crosshairBox,
            RectBounds[] markerTicks,
            RectBounds comboArcBounds,
            RectBounds justDodgePipBounds) {}

    record CooldownTransition(long castElapsedMs, long readyElapsedMs, boolean justBecameReady) {}

    private CombatHudOverlay() {}

    private static boolean isUsableRect(ScreenRect rect) {
        return rect != null && rect.width() > 0 && rect.height() > 0;
    }

    public static void register() {
        HudElementRegistry.addLast(HUD_ID, CombatHudOverlay::extractRenderState);
    }

    private static void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker tickCounter) {
        try {
            Minecraft client = Minecraft.getInstance();
            if (!FuguHudGate.allowLiveHud(
                    FuguHudGate.ID_COMBAT, client, CombatStudioOverlay.isCutinHidingOtherHud(), false)) {
                return;
            }
            // Pure rendering from here: session/cooldown/target state advances only in
            // advanceLiveState (client tick), never during drawing.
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
            // B-297: one shared solved layout for this frame (dummy/target avoidances).
            var solved = LiveHudLayoutCoordinator.resolveLive(client, now);

            if (!snap.isCombatMode()) {
                // FLH1 received: LifeHudOverlay draws instead of the legacy chip.
                // Unreceived / cleared / disconnected: legacy chip returns. (The common
                // gate above already hides this in any open screen, incl. chat.)
                if (!LifeClientState.get().isHudOpen()) {
                    renderLifeChip(graphics, font, sw, sh, snap);
                }
                if (snap.dummy().active()) {
                    ScreenRect solvedDummy = solved.dummyRect();
                    if (isUsableRect(solvedDummy)) {
                        int[] dummyBase = measureDummyPanelBase(font, snap.dummy());
                        float dummyScale =
                                CombatHudLayout.computeViewportFitRect(
                                                sw,
                                                sh,
                                                dummyBase[0],
                                                dummyBase[1],
                                                settings.hudLayout(HudPart.DUMMY_PANEL))
                                        .effectiveScale();
                        renderDummyPanelAt(
                                graphics,
                                font,
                                sw,
                                sh,
                                snap.dummy(),
                                settings.hudLayout(HudPart.DUMMY_PANEL),
                                solvedDummy,
                                dummyScale);
                    } else {
                        renderDummyPanelAt(
                                graphics,
                                font,
                                sw,
                                sh,
                                snap.dummy(),
                                settings.hudLayout(HudPart.DUMMY_PANEL));
                    }
                }
                return;
            }

            ScreenRect skillRect = renderSkillBarAt(
                    graphics,
                    font,
                    state,
                    snap,
                    sw,
                    sh,
                    now,
                    settings.hudLayout(HudPart.SKILL_BAR),
                    true);
            renderHintPanelAt(
                    graphics,
                    font,
                    sw,
                    sh,
                    settings.hintMode(),
                    settings.hudLayout(HudPart.HINT_PANEL),
                    false,
                    skillRect);
            if (settings.showReticleHud()) {
                renderPeripheralReticle(graphics, state, snap, sw, sh, now);
            }
            if (snap.target().active() && !solved.targetBarSuppressed()) {
                ScreenRect solvedTarget = solved.targetBarRect();
                if (isUsableRect(solvedTarget)) {
                    int[] targetBase = measureTargetBarBase();
                    float targetScale =
                            CombatHudLayout.computeViewportFitRect(
                                            sw,
                                            sh,
                                            targetBase[0],
                                            targetBase[1],
                                            settings.hudLayout(HudPart.TARGET_BAR))
                                    .effectiveScale();
                    renderTargetBarAt(
                            graphics,
                            font,
                            sw,
                            sh,
                            snap.target(),
                            settings.hudLayout(HudPart.TARGET_BAR),
                            now,
                            true,
                            solvedTarget,
                            targetScale);
                } else {
                    renderTargetBarAt(
                            graphics,
                            font,
                            sw,
                            sh,
                            snap.target(),
                            settings.hudLayout(HudPart.TARGET_BAR),
                            now,
                            true);
                }
            }
            if (snap.dummy().active()) {
                ScreenRect solvedDummy = solved.dummyRect();
                if (isUsableRect(solvedDummy)) {
                    int[] dummyBase = measureDummyPanelBase(font, snap.dummy());
                    float dummyScale =
                            CombatHudLayout.computeViewportFitRect(
                                            sw,
                                            sh,
                                            dummyBase[0],
                                            dummyBase[1],
                                            settings.hudLayout(HudPart.DUMMY_PANEL))
                                    .effectiveScale();
                    renderDummyPanelAt(
                            graphics,
                            font,
                            sw,
                            sh,
                            snap.dummy(),
                            settings.hudLayout(HudPart.DUMMY_PANEL),
                            solvedDummy,
                            dummyScale);
                } else {
                    renderDummyPanelAt(
                            graphics,
                            font,
                            sw,
                            sh,
                            snap.dummy(),
                            settings.hudLayout(HudPart.DUMMY_PANEL));
                }
            }
        } catch (Throwable t) {
            if (!renderErrorLogged) {
                renderErrorLogged = true;
                LOG.warn("CombatHudOverlay render failed", t);
            }
        }
    }

    private static void renderLifeChip(
            GuiGraphicsExtractor graphics, Font font, int sw, int sh, CombatStateSnapshot snap) {
        String modeKey = CombatKeyBindings.keyLabel(CombatKeyBindings.combatModeKey(), "G");
        String label = "[生活] [" + modeKey + "] 戦闘へ";
        int w = font.width(label) + 10;
        int x = 6;
        int y = sh - 20;
        // Narrow screens: the centered 182px vanilla hotbar reaches the left edge
        // (e.g. 320px -> hotbarLeft=69), so lift the chip above it instead of
        // overlapping hotbar slot 1. Wide screens keep y = sh - 20.
        if (x + w > (sw - 182) / 2 - 4) {
            y = Math.max(4, sh - 38);
        }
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

    /**
     * Draws the skill bar. {@code live=true} reads interpolated remainders from {@code state}
     * and the tick-advanced transition stamps (see {@link #advanceLiveState}); {@code live=false}
     * (layout preview) draws the snapshot values directly and mutates nothing.
     */
    static ScreenRect renderSkillBarAt(
            GuiGraphicsExtractor g,
            Font font,
            CombatHudState state,
            CombatStateSnapshot snap,
            int sw,
            int sh,
            long now,
            HudPartConfig cfg,
            boolean live) {
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.SKILL_BAR.defaultConfig();
        CombatStateSnapshot safeSnap = snap != null ? snap : previewSnapshot();
        int[] base = measureSkillBarBase();
        // B-297 HEUI06: viewport-fitted rect/scale apply to live and preview alike.
        var fit = CombatHudLayout.computeViewportFitRect(sw, sh, base[0], base[1], safeCfg);
        ScreenRect rect = fit.rect();
        float op = safeCfg.opacity();
        live = live && state != null;

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(fit.effectiveScale(), fit.effectiveScale());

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

    static CooldownTransition recordCooldownTransition(int slotIndex, long rem, long nowMs) {
        return recordCooldownTransition(slotIndex, "", "__slot_" + slotIndex, rem, nowMs);
    }

    static CooldownTransition recordCooldownTransition(
            int slotIndex, String job, String skillId, long rem, long nowMs) {
        if (slotIndex < 0 || slotIndex >= LAST_CD_START_MS.length) {
            return new CooldownTransition(Long.MAX_VALUE, Long.MAX_VALUE, false);
        }
        String safeJob = job == null ? "" : job;
        String safeSkillId = skillId == null ? "" : skillId;
        synchronized (ANIM_LOCK) {
            if (!safeJob.equals(lastCdJob)) {
                lastCdJob = safeJob;
                for (int i = 0; i < PREV_CD_MS.length; i++) {
                    PREV_CD_MS[i] = 0L;
                    LAST_CD_START_MS[i] = 0L;
                    LAST_CD_READY_MS[i] = 0L;
                    LAST_CD_SKILL_IDS[i] = null;
                }
            }
            String prevSkillId = LAST_CD_SKILL_IDS[slotIndex];
            if (prevSkillId == null || !safeSkillId.equals(prevSkillId)) {
                LAST_CD_SKILL_IDS[slotIndex] = safeSkillId;
                PREV_CD_MS[slotIndex] = rem;
                LAST_CD_START_MS[slotIndex] = 0L;
                LAST_CD_READY_MS[slotIndex] = 0L;
                return new CooldownTransition(Long.MAX_VALUE, Long.MAX_VALUE, false);
            }
            long prev = PREV_CD_MS[slotIndex];
            if (rem > 0L && (prev <= 0L || rem > prev + 250L)) {
                LAST_CD_START_MS[slotIndex] = nowMs;
            }
            boolean justBecameReady = false;
            if (prev > 0L && rem <= 0L) {
                LAST_CD_READY_MS[slotIndex] = nowMs;
                justBecameReady = true;
            } else if (rem > 0L) {
                LAST_CD_READY_MS[slotIndex] = 0L;
            }
            PREV_CD_MS[slotIndex] = rem;
            long started = LAST_CD_START_MS[slotIndex];
            long castElapsed = (started <= 0L || nowMs < started) ? Long.MAX_VALUE : (nowMs - started);
            long readyAt = LAST_CD_READY_MS[slotIndex];
            long readyElapsed =
                    (readyAt <= 0L || nowMs < readyAt || rem > 0L) ? Long.MAX_VALUE : (nowMs - readyAt);
            return new CooldownTransition(castElapsed, readyElapsed, justBecameReady);
        }
    }

    /**
     * Read-only elapsed computation over the stamps written by {@link #recordCooldownTransition}
     * (tick side). Never mutates tracking state, so drawing and preview cannot advance it.
     */
    static CooldownTransition peekCooldownTransition(int slotIndex, long rem, long nowMs) {
        if (slotIndex < 0 || slotIndex >= LAST_CD_START_MS.length) {
            return new CooldownTransition(Long.MAX_VALUE, Long.MAX_VALUE, false);
        }
        synchronized (ANIM_LOCK) {
            if (LAST_CD_SKILL_IDS[slotIndex] == null) {
                return new CooldownTransition(Long.MAX_VALUE, Long.MAX_VALUE, false);
            }
            long started = LAST_CD_START_MS[slotIndex];
            long castElapsed = (started <= 0L || nowMs < started) ? Long.MAX_VALUE : (nowMs - started);
            long readyAt = LAST_CD_READY_MS[slotIndex];
            long readyElapsed =
                    (readyAt <= 0L || nowMs < readyAt || rem > 0L) ? Long.MAX_VALUE : (nowMs - readyAt);
            return new CooldownTransition(castElapsed, readyElapsed, false);
        }
    }

    /** Tick entry (via {@code FuguHudStateTicker}): derives suppression for the ready sound now. */
    public static void advanceLiveState(Minecraft client) {
        if (client == null) {
            return;
        }
        if (client.gameDirectory != null) {
            CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
            FovClientSettings.ensureLoaded(client.gameDirectory.toPath());
        }
        CombatHudState state = CombatHudState.get();
        CombatStateSnapshot snap = state.snapshot().orElse(null);
        long now = System.currentTimeMillis();
        // Ready-audio suppression is judged at the moment the transition is consumed.
        boolean readyAudioAllowed =
                FuguHudGate.allowLiveHud(client, CombatStudioOverlay.isCutinHidingOtherHud(), false);
        advanceLiveState(snap, state, now, readyAudioAllowed, FovClientSettings.reduceMotion());
    }

    /**
     * Tick-side live-state advance: cooldown transition recording, empty-slot tracking
     * clears, target HP animation, and debuff first-seen tracking. Rendering and preview
     * only read the results. A ready transition consumed while suppressed is gone for
     * good — it never replays its sound after suppression lifts.
     */
    static void advanceLiveState(
            CombatStateSnapshot snap,
            CombatHudState state,
            long nowMs,
            boolean readyAudioAllowed,
            boolean reduceMotion) {
        if (snap == null || state == null || !snap.isCombatMode()) {
            resetSessionState();
            return;
        }
        for (int visual = 0; visual < 7; visual++) {
            if (visual == 5) {
                continue; // dodge slot: no cooldown-transition tracking (unchanged)
            }
            int slotIndex = visual == 6 ? 5 : visual;
            SkillSlotState s = snap.slot(slotIndex).orElse(null);
            if (s == null || s.name().isEmpty()) {
                clearSlotCooldownTracking(slotIndex);
                continue;
            }
            long rem = state.remainingCdMs(slotIndex, nowMs);
            CooldownTransition transition =
                    recordCooldownTransition(slotIndex, snap.job(), s.id(), rem, nowMs);
            if (transition.justBecameReady() && readyAudioAllowed) {
                playCdReadyAudioIfEnabled(nowMs);
            }
        }
        TargetSnapshot target = snap.target();
        if (target == null || !target.active()) {
            resetTargetTracking();
            return;
        }
        double maxHp = Math.max(1.0, target.maxHp());
        double hp = Math.max(0.0, Math.min(maxHp, target.hp()));
        String key = target.name() + "|" + Math.round(maxHp * 10.0) + "|" + target.boss();
        updateTargetDebuffPopIns(key, true, target.debuffs(), nowMs);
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
        }
    }

    private static void clearSlotCooldownTracking(int slotIndex) {
        if (slotIndex < 0 || slotIndex >= PREV_CD_MS.length) {
            return;
        }
        synchronized (ANIM_LOCK) {
            PREV_CD_MS[slotIndex] = 0L;
            LAST_CD_START_MS[slotIndex] = 0L;
            LAST_CD_READY_MS[slotIndex] = 0L;
            LAST_CD_SKILL_IDS[slotIndex] = null;
        }
    }

    static boolean tryConsumeCdReadyAudioDebounce(long nowMs) {
        synchronized (ANIM_LOCK) {
            if (lastReadyAudioMs > 0L
                    && nowMs >= lastReadyAudioMs
                    && (nowMs - lastReadyAudioMs) < CD_READY_AUDIO_DEBOUNCE_MS) {
                return false;
            }
            lastReadyAudioMs = nowMs;
            return true;
        }
    }

    private static void playCdReadyAudioIfEnabled(long nowMs) {
        if (!CombatClientSettings.get().cdReadyAudio()) {
            return;
        }
        try {
            Minecraft client = Minecraft.getInstance();
            if (client == null || client.getSoundManager() == null) {
                return;
            }
            if (client.gui != null && client.gui.screen() != null) {
                return;
            }
            if (tryConsumeCdReadyAudioDebounce(nowMs)) {
                client.getSoundManager()
                        .play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK.value(), 1.65f, 0.22f));
            }
        } catch (Throwable ignored) {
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
            // Empty-slot tracking clear happens in advanceLiveState (tick), never here.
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
        // Read-only peek of the tick-recorded transition: drawing (live or preview)
        // never records transitions and never plays the ready sound.
        CooldownTransition cdTransition =
                live
                        ? peekCooldownTransition(slotIndex, rem, now)
                        : new CooldownTransition(Long.MAX_VALUE, Long.MAX_VALUE, false);
        long castElapsed = cdTransition.castElapsedMs();
        long cdReadyElapsed = cdTransition.readyElapsedMs();
        boolean activeCast = castElapsed >= 0L && castElapsed <= ACTIVE_CAST_HIGHLIGHT_MS;
        boolean cdReadyFlash = rem <= 0L && cdReadyElapsed >= 0L && cdReadyElapsed <= CD_READY_FLASH_MS;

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
        if (cdReadyFlash) {
            double readyFade = reduceMotion ? 0.75 : Math.max(0.0, 1.0 - (cdReadyElapsed / (double) CD_READY_FLASH_MS));
            int readyAlpha = Math.max(24, Math.min(255, (int) Math.round(235.0 * readyFade * CombatHudLayout.clampOpacity(op))));
            int glintRgb = isUlt ? 0xFDE047 : 0x86EFAC;
            g.outline(x, y, w, h, (readyAlpha << 24) | glintRgb);
            int coreAlpha = Math.max(32, Math.min(255, (int) Math.round(255.0 * readyFade * CombatHudLayout.clampOpacity(op))));
            int coreColor = (coreAlpha << 24) | 0xFFFFFF;
            g.fill(x + 1, y + 1, x + 5, y + 2, coreColor);
            g.fill(x + 1, y + 1, x + 2, y + 4, coreColor);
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
        return renderHintPanelAt(g, font, sw, sh, hintMode, cfg, forcePreview, null);
    }

    static ScreenRect renderHintPanelAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            HintMode hintMode,
            HudPartConfig cfg,
            boolean forcePreview,
            ScreenRect liveSkillBarRect) {
        List<String> lines = hintLines(hintMode, forcePreview);
        if (lines.isEmpty()) {
            return null;
        }
        int[] base = measureHintPanelBase(font, hintMode, forcePreview);
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.HINT_PANEL.defaultConfig();
        // B-297 HEUI06: viewport-fitted rect/scale apply to live and preview alike.
        var fit = CombatHudLayout.computeViewportFitRect(sw, sh, base[0], base[1], safeCfg);
        ScreenRect rect = fit.rect();
        float op = safeCfg.opacity();
        int drawY = rect.y();
        if (!forcePreview) {
            // Small live screens: keep the hint panel clear of the centered vanilla
            // hotbar (and, on tiny screens, the skill-bar's bottom strip).
            int hotbarLeft = (sw - 182) / 2;
            int hotbarRight = hotbarLeft + 182;
            int hotbarTop = sh - 23;
            boolean overlapsHotbar = rect.bottom() > hotbarTop
                    && rect.right() > hotbarLeft - 2
                    && rect.x() < hotbarRight + 2;
            boolean smallScreenOverlap = sw < 440
                    && rect.bottom() > sh - 24
                    && rect.right() > hotbarLeft - 2
                    && rect.x() < hotbarRight + 2;
            boolean tinyScreenHint = sw <= 360
                    && hintMode != null
                    && hintMode != HintMode.OFF
                    && overlapsHotbar;
            if (smallScreenOverlap || tinyScreenHint) {
                drawY = Math.max(4, sh - 25 - rect.height());
            }
            // Keep clear of the centered vanilla bottom HUD band (hotbar plus the
            // hearts/hunger/XP rows above it), not just the hotbar slots themselves.
            int vanillaBottomHudTop = sh - 40;
            if (rect.right() > hotbarLeft - 2
                    && rect.x() < hotbarRight + 2
                    && drawY + rect.height() > vanillaBottomHudTop) {
                drawY = Math.max(4, vanillaBottomHudTop - 2 - rect.height());
            }
            // And keep clear of the live skill bar: park 4px above it when overlapping.
            if (liveSkillBarRect != null
                    && !liveSkillBarRect.isEmpty()
                    && rect.x() < liveSkillBarRect.right()
                    && rect.right() > liveSkillBarRect.x()
                    && drawY < liveSkillBarRect.bottom()
                    && drawY + rect.height() > liveSkillBarRect.y()) {
                int aboveSkill = liveSkillBarRect.y() - 4 - rect.height();
                if (aboveSkill >= 4) {
                    drawY = aboveSkill;
                }
            }
        }

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), drawY);
            pose.scale(fit.effectiveScale(), fit.effectiveScale());
            g.fill(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xEA0D111A, op));
            g.outline(0, 0, base[0], base[1], CombatHudLayout.applyOpacity(0xFF3B4861, op));
            int lineColor = CombatHudLayout.applyOpacity(0xFFE2E8F0, op);
            for (int i = 0; i < lines.size(); i++) {
                g.text(font, trim(font, lines.get(i), Math.max(1, base[0] - 8)), 4, 4 + i * 10, lineColor, true);
            }
        } finally {
            pose.popMatrix();
        }
        return drawY != rect.y()
                ? new ScreenRect(rect.x(), drawY, rect.width(), rect.height())
                : rect;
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
        var fit = CombatHudLayout.computeViewportFitRect(sw, sh, base[0], base[1], safeCfg);
        return renderDummyPanelAt(g, font, sw, sh, dummy, cfg, fit.rect(), fit.effectiveScale());
    }

    /**
     * B-297 live overload: draws at the solver-resolved dummy rect/scale. The existing
     * preview signature above is unchanged and delegates here with a viewport-fitted rect.
     */
    static ScreenRect renderDummyPanelAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            DummySnapshot dummy,
            HudPartConfig cfg,
            ScreenRect resolvedRect,
            float resolvedScale) {
        DummySnapshot safeDummy = dummy != null ? dummy : DummySnapshot.EMPTY;
        int[] base = measureDummyPanelBase(font, safeDummy);
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.DUMMY_PANEL.defaultConfig();
        ScreenRect rect =
                isUsableRect(resolvedRect)
                        ? resolvedRect
                        : CombatHudLayout.computeViewportFitRect(
                                        sw, sh, base[0], base[1], safeCfg)
                                .rect();
        float drawScale = resolvedScale > 0.0f ? resolvedScale : safeCfg.scale();
        float op = safeCfg.opacity();
        List<String> lines = dummyLines(safeDummy);

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(drawScale, drawScale);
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

    /**
     * Draws the target bar. {@code live=true} reads the HP animation and debuff ages advanced
     * by {@link #advanceLiveState}; {@code live=false} (layout preview) draws current values
     * directly and mutates nothing (inactive targets never reset live tracking here).
     */
    static ScreenRect renderTargetBarAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            TargetSnapshot target,
            HudPartConfig cfg,
            long nowMs,
            boolean live) {
        TargetSnapshot safeTarget = target != null ? target : TargetSnapshot.EMPTY;
        if (!safeTarget.active()) {
            return null;
        }
        int[] base = measureTargetBarBase();
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.TARGET_BAR.defaultConfig();
        var fit = CombatHudLayout.computeViewportFitRect(sw, sh, base[0], base[1], safeCfg);
        return renderTargetBarAt(g, font, sw, sh, target, cfg, nowMs, live, fit.rect(), fit.effectiveScale());
    }

    /**
     * B-297 live overload: draws at the solver-resolved target rect/scale (live entrance
     * already applied the Ashvald duplicate suppression). The existing preview signature
     * above is unchanged and delegates here with a viewport-fitted rect.
     */
    static ScreenRect renderTargetBarAt(
            GuiGraphicsExtractor g,
            Font font,
            int sw,
            int sh,
            TargetSnapshot target,
            HudPartConfig cfg,
            long nowMs,
            boolean live,
            ScreenRect resolvedRect,
            float resolvedScale) {
        TargetSnapshot safeTarget = target != null ? target : TargetSnapshot.EMPTY;
        if (!safeTarget.active()) {
            return null;
        }
        int[] base = measureTargetBarBase();
        HudPartConfig safeCfg = cfg != null ? cfg : HudPart.TARGET_BAR.defaultConfig();
        ScreenRect rect =
                isUsableRect(resolvedRect)
                        ? resolvedRect
                        : CombatHudLayout.computeViewportFitRect(
                                        sw, sh, base[0], base[1], safeCfg)
                                .rect();
        float drawScale = resolvedScale > 0.0f ? resolvedScale : safeCfg.scale();
        float op = safeCfg.opacity();
        int w = base[0];
        int h = base[1];
        double maxHp = Math.max(1.0, safeTarget.maxHp());
        double hp = Math.max(0.0, Math.min(maxHp, safeTarget.hp()));
        double animDisplayHp;
        double animTrailHp;
        boolean reduceMotion = FovClientSettings.reduceMotion();
        String key = safeTarget.name() + "|" + Math.round(maxHp * 10.0) + "|" + safeTarget.boss();
        Map<String, Long> debuffAges =
                live ? peekTargetDebuffAges(key, safeTarget.debuffs(), nowMs) : Map.of();
        synchronized (ANIM_LOCK) {
            if (!live || !key.equals(lastTargetKey) || targetLastAnimMs <= 0L) {
                animDisplayHp = hp;
                animTrailHp = hp;
            } else {
                animDisplayHp = targetDisplayHp;
                animTrailHp = targetTrailHp;
            }
        }

        var pose = g.pose();
        pose.pushMatrix();
        try {
            pose.translate(rect.x(), rect.y());
            pose.scale(drawScale, drawScale);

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
            int barY = TARGET_BAR_HP_Y;
            int barW = w - 8;
            int barH = TARGET_BAR_HP_H;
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

            // B-275 §2.6: 弱点・体勢ゲージ（既存矩形内・サーバー値のみ使用し残り時間は推測しない）。
            // F9 低モーション時も点滅・脈動は行わず静止表示する。弱点も体勢も無ければ従来描画と完全同一。
            int debuffRowX = 4;
            boolean stanceBarDrawn = hasBossStanceInfo(safeTarget) && safeTarget.stanceMax() > 0.0;
            if (hasBossStanceInfo(safeTarget)) {
                if (safeTarget.stanceMax() > 0.0) {
                    int stanceBarY = TARGET_BAR_HP_Y + TARGET_BAR_HP_H;
                    int stanceBarH = TARGET_BAR_STANCE_BAR_H;
                    g.fill(barX, stanceBarY, barX + barW, stanceBarY + stanceBarH, CombatHudLayout.applyOpacity(0xD8070B12, op));
                    int stanceFillW =
                            Math.max(0, Math.min(innerW, (int) Math.round(innerW * bossStanceRatio(safeTarget))));
                    if (stanceFillW > 0) {
                        g.fill(
                                barX + 1,
                                stanceBarY,
                                barX + 1 + stanceFillW,
                                stanceBarY + stanceBarH,
                                CombatHudLayout.applyOpacity(bossStanceBarColorArgb(safeTarget), op));
                    }
                }
                debuffRowX = drawBossWeaknessAndStanceChips(g, font, safeTarget, w, op);
            }

            List<String> debuffs = safeTarget.debuffs();
            if (!debuffs.isEmpty()) {
                int cx = debuffRowX;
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
                    long popElapsed = debuffAges.getOrDefault(code, Long.MAX_VALUE);
                    // P3-1: 体勢細バーを描く対象ではポップリフト/輪郭を止め、既存デバフ行へ固定する
                    //（細バーとの1px重なり防止。F9時と同様に静止表示）。
                    boolean popping =
                            popElapsed >= 0L && popElapsed <= DEBUFF_POP_TTL_MS && !stanceBarDrawn;
                    int chipY = targetDebuffChipYFor(popElapsed, reduceMotion, stanceBarDrawn);
                    g.fill(cx, chipY, cx + chipW, chipY + 8, CombatHudLayout.applyOpacity(0x90141B29, op));
                    CombatSkillIcons.drawDebuff(g, code, cx + 1, chipY, 8, op);
                    g.text(
                            font,
                            label,
                            cx + 10,
                            chipY,
                            CombatHudLayout.applyOpacity(0xFF000000 | rgb, op),
                            true);
                    if (popping) {
                        double popFade =
                                reduceMotion ? 0.8 : Math.max(0.0, 1.0 - (popElapsed / (double) DEBUFF_POP_TTL_MS));
                        int popAlpha =
                                Math.max(24, Math.min(255, (int) Math.round(235.0 * popFade * CombatHudLayout.clampOpacity(op))));
                        int brightRgb = brightenRgb(rgb);
                        g.outline(
                                cx - 1,
                                chipY - 1,
                                chipW + 2,
                                TARGET_DEBUFF_POP_OUTLINE_H,
                                (popAlpha << 24) | (brightRgb & 0xFFFFFF));
                    }
                    cx += chipW + 2;
                }
            }
        } finally {
            pose.popMatrix();
        }
        return rect;
    }

    /**
     * 弱点チップと体勢状態チップを既存デバフ行（{@link #TARGET_DEBUFF_ROW_Y}）へ描画し、
     * デバフチップの開始 X を返す（B-275 §2.6）。矩形サイズ・レイアウトは変えない。
     */
    private static int drawBossWeaknessAndStanceChips(
            GuiGraphicsExtractor g, Font font, TargetSnapshot target, int w, float op) {
        int cx = 4;
        int rowY = TARGET_DEBUFF_ROW_Y;
        String weaknessLabel = bossWeaknessLabelJa(target.weakness());
        if (!weaknessLabel.isEmpty()) {
            int chipW = 10 + font.width(weaknessLabel);
            if (cx + chipW <= w - 4) {
                int elementColor = bossElementColorArgb(target.weakness());
                g.fill(cx, rowY, cx + chipW, rowY + 8, CombatHudLayout.applyOpacity(0x90141B29, op));
                // 小さな元素記号（菱形）の簡易形状。色は既存パレット系の落ち着いた色のみ。
                g.fill(cx + 3, rowY + 1, cx + 5, rowY + 2, CombatHudLayout.applyOpacity(elementColor, op));
                g.fill(cx + 2, rowY + 2, cx + 6, rowY + 4, CombatHudLayout.applyOpacity(elementColor, op));
                g.fill(cx + 3, rowY + 4, cx + 5, rowY + 5, CombatHudLayout.applyOpacity(elementColor, op));
                g.text(
                        font,
                        weaknessLabel,
                        cx + 8,
                        rowY,
                        CombatHudLayout.applyOpacity(elementColor, op),
                        true);
                cx += chipW + 2;
            }
        }
        String statusLabel = bossStanceStatusLabel(target);
        if (!statusLabel.isEmpty() && cx < w - 4) {
            int chipW = 6 + font.width(statusLabel);
            if (cx + chipW <= w - 4) {
                int statusColor = target.stanceBroken() ? 0xFFFFD84D : 0xFFCBD5E1;
                g.fill(cx, rowY, cx + chipW, rowY + 8, CombatHudLayout.applyOpacity(0x90141B29, op));
                g.text(
                        font,
                        statusLabel,
                        cx + 3,
                        rowY,
                        CombatHudLayout.applyOpacity(statusColor, op),
                        true);
                cx += chipW + 2;
            }
        }
        return cx;
    }

    /** 弱点・体勢の追加情報があるか（無ければ従来描画と完全同一にする）。 */
    static boolean hasBossStanceInfo(TargetSnapshot target) {
        return target != null
                && (!target.weakness().isBlank() || target.stanceMax() > 0.0);
    }

    /** 体勢ゲージ比率（0..1）。上限が無効なら 0。 */
    static double bossStanceRatio(TargetSnapshot target) {
        if (target == null || !Double.isFinite(target.stanceMax()) || target.stanceMax() <= 0.0) {
            return 0.0;
        }
        double stance = Double.isFinite(target.stance()) ? target.stance() : 0.0;
        return Math.max(0.0, Math.min(1.0, stance / target.stanceMax()));
    }

    /** 弱点ラベル（例: 「弱点 雷」）。弱点なしは空文字、未知コードはコード併記。 */
    static String bossWeaknessLabelJa(String weakness) {
        if (weakness == null || weakness.isBlank()) {
            return "";
        }
        String code = weakness.trim().toUpperCase(Locale.ROOT);
        String ja =
                switch (code) {
                    case "FIRE" -> "炎";
                    case "ICE" -> "氷";
                    case "LIGHTNING" -> "雷";
                    case "NATURE" -> "自然";
                    case "LIGHT" -> "光";
                    case "DARK" -> "闇";
                    default -> null;
                };
        return ja == null ? "弱点 " + code : "弱点 " + ja;
    }

    /** 元素別の落ち着いた表示色（非ネオン・既存パレット系）。 */
    static int bossElementColorArgb(String weakness) {
        if (weakness == null || weakness.isBlank()) {
            return 0xFFCBD5E1;
        }
        return switch (weakness.trim().toUpperCase(Locale.ROOT)) {
            case "FIRE" -> 0xFFB85C38;
            case "ICE" -> 0xFF5E8FB8;
            case "LIGHTNING" -> 0xFFD69B24;
            case "NATURE" -> 0xFF62A84F;
            case "LIGHT" -> 0xFFF0D98A;
            case "DARK" -> 0xFF9A7BC0;
            default -> 0xFFCBD5E1;
        };
    }

    /** 体勢バーの色（崩し中は既存ボス金、ロック中は控えめな灰青、通常は元素色）。 */
    static int bossStanceBarColorArgb(TargetSnapshot target) {
        if (target != null && target.stanceBroken()) {
            return 0xFFFFD84D;
        }
        if (target != null && target.stanceLockedMs() > 0L) {
            return 0xFF8E9AAF;
        }
        return bossElementColorArgb(target == null ? "" : target.weakness());
    }

    /**
     * 体勢状態ラベル。サーバー送信の残り時間をそのまま表示し、クライアントで推測・減算しない。
     * 崩し中が優先され、どちらでもなければ空文字。
     */
    static String bossStanceStatusLabel(TargetSnapshot target) {
        if (target == null) {
            return "";
        }
        if (target.stanceBroken()) {
            return target.staggerRemainMs() > 0L
                    ? "崩し中 " + formatRemainSec(target.staggerRemainMs())
                    : "崩し中";
        }
        if (target.stanceLockedMs() > 0L) {
            return "体勢ロック中 " + formatRemainSec(target.stanceLockedMs());
        }
        return "";
    }

    private static String formatRemainSec(long remainMs) {
        return String.format(Locale.ROOT, "%.1f", Math.max(0L, remainMs) / 1000.0) + "秒";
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

    static ReticleGeometry computeReticleGeometry(
            int sw, int sh, float markerScale, boolean reduceMotion) {
        int cx = sw / 2;
        int cy = sh / 2;
        RectBounds crosshairBox = new RectBounds(cx - 4, cy - 4, cx + 5, cy + 5);
        int[] radii = computeMarkerRadii(markerScale, reduceMotion);
        int rInner = radii[0];
        int maxR = radii[1] + 2;
        RectBounds[] ticks =
                new RectBounds[] {
                    new RectBounds(cx - maxR, cy - maxR, cx - rInner + 1, cy - rInner + 1),
                    new RectBounds(cx + rInner, cy - maxR, cx + maxR + 1, cy - rInner + 1),
                    new RectBounds(cx - maxR, cy + rInner, cx - rInner + 1, cy + maxR + 1),
                    new RectBounds(cx + rInner, cy + rInner, cx + maxR + 1, cy + maxR + 1)
                };
        RectBounds comboArcBounds = new RectBounds(cx - 19, cy + 12, cx + 19, cy + 18);
        RectBounds justDodgePipBounds = new RectBounds(cx - 2, cy - 17, cx + 3, cy - 12);
        return new ReticleGeometry(
                cx, cy, crosshairBox, ticks, comboArcBounds, justDodgePipBounds);
    }

    private static int[] computeMarkerRadii(float markerScale, boolean reduceMotion) {
        float effScale =
                reduceMotion || !Float.isFinite(markerScale)
                        ? 1.0f
                        : Math.max(1.0f, Math.min(1.35f, markerScale));
        int rInner = Math.max(5, Math.round(5.0f * effScale));
        int rOuter = Math.max(rInner + 4, Math.round(9.5f * effScale));
        return new int[] {rInner, rOuter};
    }

    private static void renderPeripheralReticle(
            GuiGraphicsExtractor g,
            CombatHudState state,
            CombatStateSnapshot snap,
            int sw,
            int sh,
            long now) {
        if (snap == null || !snap.isCombatMode()) {
            return;
        }
        boolean reduceMotion = FovClientSettings.reduceMotion();
        ReticleMarkerView marker = HitFeedbackRuntime.get().snapshotReticleMarker(now);
        float markerScale = marker != null ? marker.scale() : 1.0f;
        ReticleGeometry geom = computeReticleGeometry(sw, sh, markerScale, reduceMotion);
        int cx = geom.cx();
        int cy = geom.cy();

        if (marker != null && marker.alpha() > 0.02f) {
            renderReticleHitMarker(g, cx, cy, marker, reduceMotion);
        }

        long comboRemain = state != null ? state.comboRemainMs(now) : snap.comboRemainMs();
        long justDodgeRemain = state != null ? state.justDodgeRemainMs(now) : snap.justDodgeMs();
        boolean showCombo = snap.comboIndex() > 0 && comboRemain > 0L;
        boolean showJustDodge = justDodgeRemain > 0L;
        if (!showCombo && !showJustDodge) {
            return;
        }

        int jobAccent = jobAccentColor(snap.job());
        if (showJustDodge) {
            double pulse = reduceMotion ? 1.0 : (0.72 + 0.28 * Math.sin(now * 0.015));
            int alpha = Math.max(96, Math.min(255, (int) Math.round(245.0 * pulse)));
            int gold = (alpha << 24) | 0xFFD84D;
            int cyan = (alpha << 24) | 0x67E8F9;
            int core = (alpha << 24) | 0xE0FFFF;
            int py = cy - 15;
            g.fill(cx, py - 2, cx + 1, py - 1, gold);
            g.fill(cx - 1, py - 1, cx + 2, py, gold);
            g.fill(cx, py - 1, cx + 1, py, cyan);
            g.fill(cx - 2, py, cx + 3, py + 1, gold);
            g.fill(cx - 1, py, cx + 2, py + 1, cyan);
            g.fill(cx, py, cx + 1, py + 1, core);
            g.fill(cx - 1, py + 1, cx + 2, py + 2, gold);
            g.fill(cx, py + 1, cx + 1, py + 2, cyan);
            g.fill(cx, py + 2, cx + 1, py + 3, gold);
        }

        if (showCombo) {
            int pipW = 10;
            int pipH = 2;
            int pipGap = 3;
            int totalW = pipW * 3 + pipGap * 2;
            int leftX = cx - totalW / 2;
            int pipY = cy + 13;
            int litPips = Math.max(0, Math.min(3, snap.comboIndex()));
            boolean heavyReady = snap.comboIndex() >= 2;
            double heavyPulse = reduceMotion ? 0.9 : (0.68 + 0.32 * Math.sin(now * 0.012));
            int goldAlpha = Math.max(110, Math.min(255, (int) Math.round(240.0 * heavyPulse)));
            int goldBorder = (goldAlpha << 24) | 0xFFD84D;

            for (int i = 0; i < 3; i++) {
                int px = leftX + i * (pipW + pipGap);
                if (i < litPips) {
                    if (heavyReady) {
                        g.fill(px - 1, pipY - 1, px + pipW + 1, pipY + pipH + 1, goldBorder);
                    }
                    g.fill(px, pipY, px + pipW, pipY + pipH, jobAccent);
                } else {
                    g.fill(px, pipY, px + pipW, pipY + pipH, 0x90080C14);
                }
            }

            int barY = cy + 17;
            g.fill(leftX, barY, leftX + totalW, barY + 1, 0x90080C14);
            long maxMs = snap.comboMaxMs();
            if (maxMs > 0L) {
                double ratio = Math.max(0.0, Math.min(1.0, comboRemain / (double) maxMs));
                int fillW = Math.max(0, Math.min(totalW, (int) Math.round(totalW * ratio)));
                if (fillW > 0) {
                    int fillColor = heavyReady ? 0xFFFFD84D : jobAccent;
                    g.fill(leftX, barY, leftX + fillW, barY + 1, fillColor);
                }
            }
        }
    }

    private static void renderReticleHitMarker(
            GuiGraphicsExtractor g, int cx, int cy, ReticleMarkerView marker, boolean reduceMotion) {
        float alpha = Math.max(0.0f, Math.min(1.0f, marker.alpha()));
        int a = Math.max(16, Math.min(255, Math.round(240.0f * alpha)));
        int[] radii = computeMarkerRadii(marker.scale(), reduceMotion);
        int rInner = radii[0];
        int rOuter = radii[1];

        if (marker.heal()) {
            int emerald = (a << 24) | 0x55FF88;
            int softTip = (Math.max(16, Math.round(a * 0.85f)) << 24) | 0xCCFFEE;
            drawDiagonalTicks(g, cx, cy, rInner, rInner + 3, emerald);
            drawDiagonalTicks(g, cx, cy, rInner, rInner, softTip);
            return;
        }
        if (marker.crit()) {
            int innerGold = (a << 24) | 0xFFF3B0;
            int outerGold = (Math.max(16, Math.round(a * 0.90f)) << 24) | 0xFFD84D;
            drawDiagonalTicks(g, cx, cy, rInner, rInner + 3, innerGold);
            drawDiagonalTicks(g, cx, cy, rOuter, rOuter + 2, outerGold);
            return;
        }
        if (marker.reaction()) {
            int cyan = (a << 24) | 0x66EEFF;
            int tip = (a << 24) | 0xE0FFFF;
            drawDiagonalTicks(g, cx, cy, rInner, rOuter, cyan);
            drawDiagonalTicks(g, cx, cy, rInner, rInner + 1, tip);
            return;
        }
        if (marker.backstab()) {
            int rgb = (marker.rgb() & 0x00FFFFFF) != 0 ? (marker.rgb() & 0x00FFFFFF) : 0xFF7B54;
            int mainColor = (a << 24) | rgb;
            int violetCore = (a << 24) | 0xD8B4FE;
            drawDiagonalTicks(g, cx, cy, rInner, rOuter, mainColor);
            drawDiagonalTicks(g, cx, cy, rInner, rInner + 1, violetCore);
            return;
        }
        int white = (a << 24) | 0xFFFFFF;
        drawDiagonalTicks(g, cx, cy, rInner, rOuter, white);
    }

    private static void drawDiagonalTicks(
            GuiGraphicsExtractor g, int cx, int cy, int rStart, int rEnd, int argb) {
        for (int d = rStart; d <= rEnd; d++) {
            g.fill(cx - d, cy - d, cx - d + 1, cy - d + 1, argb);
            g.fill(cx + d, cy - d, cx + d + 1, cy - d + 1, argb);
            g.fill(cx - d, cy + d, cx - d + 1, cy + d + 1, argb);
            g.fill(cx + d, cy + d, cx + d + 1, cy + d + 1, argb);
        }
    }

    static void resetTargetTracking() {
        synchronized (ANIM_LOCK) {
            lastTargetKey = "";
            targetDisplayHp = 0.0;
            targetTrailHp = 0.0;
            targetLastAnimMs = 0L;
            lastDebuffTargetKey = "";
            TARGET_DEBUFF_FIRST_SEEN_MS.clear();
        }
    }

    /**
     * デバフチップ Y（純 Java 補助）。体勢細バー描画時はポップリフトを無効化して既存行へ固定する。
     */
    static int targetDebuffChipYFor(long popElapsedMs, boolean reduceMotion, boolean stanceBarDrawn) {
        return targetDebuffChipY(popElapsedMs, reduceMotion || stanceBarDrawn);
    }

    static int targetDebuffChipY(long popElapsedMs, boolean reduceMotion) {
        boolean popping = popElapsedMs >= 0L && popElapsedMs <= DEBUFF_POP_TTL_MS;
        int liftY = (popping && !reduceMotion && popElapsedMs <= DEBUFF_POP_LIFT_MS) ? -1 : 0;
        return TARGET_DEBUFF_ROW_Y + liftY;
    }

    /** Resets all session-scoped HUD cooldown, audio debounce, and target tracking state. */
    public static void resetSessionState() {
        synchronized (ANIM_LOCK) {
            for (int i = 0; i < PREV_CD_MS.length; i++) {
                PREV_CD_MS[i] = 0L;
                LAST_CD_START_MS[i] = 0L;
                LAST_CD_READY_MS[i] = 0L;
                LAST_CD_SKILL_IDS[i] = null;
            }
            lastCdJob = "";
            lastReadyAudioMs = 0L;
        }
        resetTargetTracking();
    }

    static void resetAnimationStateForTests() {
        resetSessionState();
    }

    /** Read-only debuff ages from tick-recorded first-seen stamps; inserts/clears nothing. */
    static Map<String, Long> peekTargetDebuffAges(String targetKey, List<String> debuffs, long nowMs) {
        if (targetKey == null || targetKey.isEmpty() || debuffs == null || debuffs.isEmpty()) {
            return Map.of();
        }
        synchronized (ANIM_LOCK) {
            if (!targetKey.equals(lastDebuffTargetKey)) {
                return Map.of();
            }
            Map<String, Long> ages = new HashMap<>();
            for (String code : debuffs) {
                if (code == null || code.isEmpty()) {
                    continue;
                }
                Long firstSeen = TARGET_DEBUFF_FIRST_SEEN_MS.get(code);
                if (firstSeen != null) {
                    ages.put(code, nowMs >= firstSeen ? (nowMs - firstSeen) : 0L);
                }
            }
            return ages;
        }
    }

    static Map<String, Long> updateTargetDebuffPopIns(
            String targetKey, boolean active, List<String> debuffs, long nowMs) {
        if (!active || targetKey == null || targetKey.isEmpty()) {
            synchronized (ANIM_LOCK) {
                lastDebuffTargetKey = "";
                TARGET_DEBUFF_FIRST_SEEN_MS.clear();
            }
            return Map.of();
        }
        synchronized (ANIM_LOCK) {
            if (!targetKey.equals(lastDebuffTargetKey)) {
                lastDebuffTargetKey = targetKey;
                TARGET_DEBUFF_FIRST_SEEN_MS.clear();
            }
            if (debuffs == null || debuffs.isEmpty()) {
                TARGET_DEBUFF_FIRST_SEEN_MS.clear();
                return Map.of();
            }
            int limit = Math.min(TargetSnapshot.MAX_DEBUFFS, debuffs.size());
            Set<String> present = new HashSet<>(limit);
            for (int i = 0; i < limit; i++) {
                String code = debuffs.get(i);
                if (code != null && !code.isEmpty()) {
                    present.add(code);
                    TARGET_DEBUFF_FIRST_SEEN_MS.putIfAbsent(code, nowMs);
                }
            }
            TARGET_DEBUFF_FIRST_SEEN_MS.keySet().retainAll(present);
            Map<String, Long> ages = new HashMap<>(present.size());
            for (String code : present) {
                long firstSeen = TARGET_DEBUFF_FIRST_SEEN_MS.getOrDefault(code, nowMs);
                ages.put(code, nowMs >= firstSeen ? (nowMs - firstSeen) : 0L);
            }
            return ages;
        }
    }

    private static int brightenRgb(int rgb) {
        int r = Math.min(255, ((rgb >>> 16) & 0xFF) + 64);
        int g = Math.min(255, ((rgb >>> 8) & 0xFF) + 64);
        int b = Math.min(255, (rgb & 0xFF) + 64);
        return (r << 16) | (g << 8) | b;
    }
}
