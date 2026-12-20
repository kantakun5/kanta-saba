package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.boss.AshvaldHudLayoutMath;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.hud.HudOverlapSolver;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.raid.RaidHudSnapshot;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.fabric.client.map.MapNavHudOverlay;
import dev.fugu.companion.fabric.client.map.MinimapHudOverlay;
import dev.fugu.companion.fabric.client.raid.RaidHudOverlay;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.BossHealthOverlay;

/**
 * B-297 Lane L2: builds the live {@link HudOverlapSolver.SolverInput} from the current
 * client singletons and solves it, so every live HUD entrance in a frame shares one
 * identical, drawing-order-independent result. This class only reads state already
 * loaded by the overlay entrances; it never gates rendering itself (each entrance keeps
 * its B-296 {@code FuguHudGate.allowLiveHud} decision) and it never mutates settings.
 */
public final class LiveHudLayoutCoordinator {
    /** Mirrors {@code MoneyHudOverlay.TEXT_SCALE} for update/perf width measurement. */
    private static final float MONEY_TEXT_SCALE = 0.75f;

    private static volatile Integer testVanillaBossBarCountOverride;

    private record CachedSolve(HudOverlapSolver.SolverInput input, HudOverlapSolver.SolvedHudLayout layout) {}

    private static volatile CachedSolve lastSolved;

    private static final Field BOSS_EVENTS_FIELD = findBossEventsField();

    private LiveHudLayoutCoordinator() {}

    /** Solves the current live HUD layout; any failure degrades to an empty solved layout. */
    public static HudOverlapSolver.SolvedHudLayout resolveLive(Minecraft client, long nowMs) {
        try {
            HudOverlapSolver.SolverInput input = buildLiveInput(client, nowMs);
            // P3-3: skip a duplicate solve within the same frame/request when the
            // value-equal input is unchanged (the key prevents stale layouts).
            CachedSolve cached = lastSolved;
            if (cached != null && cached.input().equals(input)) {
                return cached.layout();
            }
            HudOverlapSolver.SolvedHudLayout solved = HudOverlapSolver.solve(input);
            lastSolved = new CachedSolve(input, solved);
            return solved;
        } catch (Throwable t) {
            return HudOverlapSolver.solve(emptyInput(client));
        }
    }

    /** Builds the solver input from live settings/snapshots (all sections degrade safely). */
    public static HudOverlapSolver.SolverInput buildLiveInput(Minecraft client, long nowMs) {
        int sw = 0;
        int sh = 0;
        Font font = null;
        if (client != null) {
            try {
                font = client.font;
            } catch (Throwable ignored) {
                font = null;
            }
            try {
                if (client.getWindow() != null) {
                    sw = client.getWindow().getGuiScaledWidth();
                    sh = client.getWindow().getGuiScaledHeight();
                }
            } catch (Throwable ignored) {
                sw = 0;
                sh = 0;
            }
            try {
                if (client.gameDirectory != null) {
                    CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
                    MapClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
                }
            } catch (Throwable ignored) {
                // In-memory defaults remain usable.
            }
        }

        int updateNoticeWidth = 0;
        try {
            String update = CompanionHudState.get().clientUpdateNotice();
            if (font != null && update != null && !update.isEmpty()) {
                updateNoticeWidth = Math.round(font.width(update) * MONEY_TEXT_SCALE);
            }
        } catch (Throwable ignored) {
            updateNoticeWidth = 0;
        }

        int perfLineWidth = 0;
        try {
            CompanionHudState hud = CompanionHudState.get();
            if (font != null && hud.isPerformanceDisplayEnabled() && hud.model().isPerformanceVisible()) {
                String perfText = hud.model().performanceText();
                if (perfText != null && !perfText.isEmpty()) {
                    perfLineWidth = Math.round(font.width(perfText) * MONEY_TEXT_SCALE);
                }
            }
        } catch (Throwable ignored) {
            perfLineWidth = 0;
        }

        int vanillaBossBarCount = countVisibleVanillaBossBars(client);

        boolean mapNavActive = false;
        ScreenRect mapNavDesired = HudOverlapSolver.EMPTY_RECT;
        try {
            if (MapClientState.get().navigation().isPresent()) {
                HudPartConfig cfg = CombatClientSettings.get().hudLayout(HudPart.MAP_NAV_HUD);
                int[] base = MapNavHudOverlay.measureBaseSize();
                mapNavDesired = fitRect(sw, sh, base[0], base[1], cfg);
                mapNavActive = isUsable(mapNavDesired);
            }
        } catch (Throwable ignored) {
            mapNavActive = false;
            mapNavDesired = HudOverlapSolver.EMPTY_RECT;
        }

        boolean ashvaldActive = false;
        ScreenRect ashvaldBasePlateRect = HudOverlapSolver.EMPTY_RECT;
        try {
            BossRenderClientState bossState = BossRenderClientState.get();
            Optional<BossRenderClientState.RenderSample> optSample = bossState.sample(nowMs);
            if (optSample.isPresent()) {
                BossRenderClientState.RenderSample sample = optSample.get();
                AshvaldHudLayoutMath.HudLayout baseLayout =
                        AshvaldHudLayoutMath.compute(
                                sw,
                                sh,
                                sample.currentHp(),
                                sample.maxHp(),
                                sample.trailHp(),
                                sample.recentDamage(),
                                sample.phase(),
                                true,
                                0);
                if (baseLayout.visible()) {
                    boolean showStance = bossState.maxStance() > 0.0f || bossState.isStanceBroken();
                    String subtitle =
                            sample.snapshot() == null ? "" : sample.snapshot().subtitle();
                    boolean hasSeparateWarning = subtitle != null && subtitle.contains("⚠");
                    ScreenRect plate =
                            AshvaldHudLayoutMath.estimatePlateRect(
                                    sw, sh, baseLayout, showStance, hasSeparateWarning);
                    if (isUsable(plate)) {
                        ashvaldBasePlateRect = plate;
                        ashvaldActive = true;
                    }
                }
            }
        } catch (Throwable ignored) {
            ashvaldActive = false;
            ashvaldBasePlateRect = HudOverlapSolver.EMPTY_RECT;
        }

        boolean raidActive = false;
        ScreenRect raidHudDesired = HudOverlapSolver.EMPTY_RECT;
        boolean raidBannerActive = false;
        ScreenRect raidBannerDesired = HudOverlapSolver.EMPTY_RECT;
        try {
            RaidHudSnapshot snap = RaidHudState.get().snapshot();
            if (snap != null && snap.active()) {
                raidActive = true;
                int[] panelBase = RaidHudOverlay.measureRightPanelBase(sw, sh, snap);
                raidHudDesired =
                        fitRect(
                                sw,
                                sh,
                                panelBase[0],
                                panelBase[1],
                                CombatClientSettings.get().hudLayout(HudPart.RAID_HUD));
                boolean bannerShown =
                        snap.bossActive()
                                || snap.extractState() != RaidHudSnapshot.EXTRACT_NONE
                                || snap.downed();
                if (bannerShown) {
                    int[] bannerBase = RaidHudOverlay.measureBannerBase(sw, sh, snap);
                    if (bannerBase[0] > 0 && bannerBase[1] > 0) {
                        raidBannerDesired =
                                fitRect(
                                        sw,
                                        sh,
                                        bannerBase[0],
                                        bannerBase[1],
                                        CombatClientSettings.get().hudLayout(HudPart.RAID_BANNER));
                        raidBannerActive = isUsable(raidBannerDesired);
                    }
                }
            }
        } catch (Throwable ignored) {
            raidActive = false;
            raidHudDesired = HudOverlapSolver.EMPTY_RECT;
            raidBannerActive = false;
            raidBannerDesired = HudOverlapSolver.EMPTY_RECT;
        }

        boolean minimapConfiguredVisible = false;
        ScreenRect minimapDesired = HudOverlapSolver.EMPTY_RECT;
        try {
            minimapConfiguredVisible = MapClientSettings.get().minimapVisible();
            if (minimapConfiguredVisible) {
                int[] base = MinimapHudOverlay.measureBaseSize(client);
                minimapDesired =
                        fitRect(
                                sw,
                                sh,
                                base[0],
                                base[1],
                                CombatClientSettings.get().hudLayout(HudPart.MINIMAP_HUD));
            }
        } catch (Throwable ignored) {
            minimapConfiguredVisible = false;
            minimapDesired = HudOverlapSolver.EMPTY_RECT;
        }

        boolean targetActive = false;
        boolean targetBoss = false;
        String targetName = "";
        ScreenRect targetDesired = HudOverlapSolver.EMPTY_RECT;
        boolean dummyActive = false;
        ScreenRect dummyDesired = HudOverlapSolver.EMPTY_RECT;
        try {
            CombatStateSnapshot snap = CombatHudState.get().snapshot().orElse(null);
            if (snap != null) {
                CombatStateSnapshot.TargetSnapshot target = snap.target();
                if (target != null && target.active()) {
                    int[] base = CombatHudOverlay.measureTargetBarBase();
                    targetDesired =
                            fitRect(
                                    sw,
                                    sh,
                                    base[0],
                                    base[1],
                                    CombatClientSettings.get().hudLayout(HudPart.TARGET_BAR));
                    if (isUsable(targetDesired)) {
                        targetActive = true;
                        targetBoss = target.boss();
                        targetName = target.name() == null ? "" : target.name();
                    }
                }
                CombatStateSnapshot.DummySnapshot dummy = snap.dummy();
                if (dummy != null && dummy.active()) {
                    int[] base =
                            font != null
                                    ? CombatHudOverlay.measureDummyPanelBase(font, dummy)
                                    : new int[] {96, 36};
                    dummyDesired =
                            fitRect(
                                    sw,
                                    sh,
                                    base[0],
                                    base[1],
                                    CombatClientSettings.get().hudLayout(HudPart.DUMMY_PANEL));
                    dummyActive = isUsable(dummyDesired);
                }
            }
        } catch (Throwable ignored) {
            targetActive = false;
            targetDesired = HudOverlapSolver.EMPTY_RECT;
            dummyActive = false;
            dummyDesired = HudOverlapSolver.EMPTY_RECT;
        }

        int marketToastCount = 0;
        try {
            marketToastCount = MarketClientState.get().activeToasts(nowMs).size();
        } catch (Throwable ignored) {
            marketToastCount = 0;
        }

        boolean petPettingActive = false;
        try {
            petPettingActive = PetPettingHudOverlay.isGaugeCurrentlyVisible(client);
        } catch (Throwable ignored) {
            petPettingActive = false;
        }

        return new HudOverlapSolver.SolverInput(
                sw,
                sh,
                updateNoticeWidth,
                vanillaBossBarCount,
                perfLineWidth,
                mapNavActive,
                mapNavDesired,
                ashvaldActive,
                ashvaldBasePlateRect,
                raidActive,
                raidHudDesired,
                raidBannerActive,
                raidBannerDesired,
                minimapConfiguredVisible,
                minimapDesired,
                targetActive,
                targetBoss,
                targetName,
                targetDesired,
                dummyActive,
                dummyDesired,
                marketToastCount,
                petPettingActive);
    }

    /**
     * Number of vanilla BossBars currently shown, read from the cached reflective
     * {@code BossHealthOverlay.events} field. Exceptions and nulls fall back to {@code 0}.
     * The test/bot override (when set) wins over the reflective read.
     */
    public static int countVisibleVanillaBossBars(Minecraft client) {
        Integer override = testVanillaBossBarCountOverride;
        if (override != null) {
            return Math.max(0, override);
        }
        try {
            if (client == null
                    || client.gui == null
                    || client.gui.hud == null
                    || BOSS_EVENTS_FIELD == null) {
                return 0;
            }
            BossHealthOverlay overlay = client.gui.hud.getBossOverlay();
            if (overlay == null) {
                return 0;
            }
            Object events = BOSS_EVENTS_FIELD.get(overlay);
            return events instanceof Map<?, ?> eventsMap ? eventsMap.size() : 0;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    /** Test / ClientBot override for {@link #countVisibleVanillaBossBars}; default {@code null}. */
    public static void setTestVanillaBossBarCountOverride(Integer countOverride) {
        testVanillaBossBarCountOverride = countOverride;
    }

    private static HudOverlapSolver.SolverInput emptyInput(Minecraft client) {
        int sw = 0;
        int sh = 0;
        try {
            if (client != null && client.getWindow() != null) {
                sw = client.getWindow().getGuiScaledWidth();
                sh = client.getWindow().getGuiScaledHeight();
            }
        } catch (Throwable ignored) {
            sw = 0;
            sh = 0;
        }
        ScreenRect empty = HudOverlapSolver.EMPTY_RECT;
        return new HudOverlapSolver.SolverInput(
                sw, sh, 0, 0, 0,
                false, empty,
                false, empty,
                false, empty,
                false, empty,
                false, empty,
                false, false, "", empty,
                false, empty,
                0, false);
    }

    private static ScreenRect fitRect(int sw, int sh, int baseW, int baseH, HudPartConfig cfg) {
        if (sw <= 0 || sh <= 0 || baseW <= 0 || baseH <= 0) {
            return HudOverlapSolver.EMPTY_RECT;
        }
        try {
            CombatHudLayout.ViewportFitRect fit =
                    CombatHudLayout.computeViewportFitRect(sw, sh, baseW, baseH, cfg);
            return fit != null && fit.rect() != null ? fit.rect() : HudOverlapSolver.EMPTY_RECT;
        } catch (Throwable ignored) {
            return HudOverlapSolver.EMPTY_RECT;
        }
    }

    static boolean isUsable(ScreenRect rect) {
        return rect != null && rect.width() > 0 && rect.height() > 0;
    }

    private static Field findBossEventsField() {
        try {
            Field field = BossHealthOverlay.class.getDeclaredField("events");
            field.setAccessible(true);
            return field;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
