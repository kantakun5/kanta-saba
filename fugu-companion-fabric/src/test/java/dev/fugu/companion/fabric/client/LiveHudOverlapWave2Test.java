package dev.fugu.companion.fabric.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.companion.client.BalanceDeltaAnimator;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.hud.HudOverlapSolver;
import dev.fugu.companion.client.tab.NormalTabLayout;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * B-297 Lane L2 wiring contracts (source-level, same pattern as B296L4) plus pure
 * solver/animator/layout checks for the live avoidance the coordinator feeds.
 * Live drawing itself needs a game instance and is covered by the real-client
 * scenario; here we pin the exact §4 API usages so a lane slip cannot silently
 * drop a wire.
 */
class LiveHudOverlapWave2Test {

    private static String readClientSource(String relative) {
        Path moduleRelative = Path.of("src/client/java/" + relative);
        Path path =
                Files.exists(moduleRelative)
                        ? moduleRelative
                        : Path.of("fugu-companion-fabric/src/client/java/" + relative);
        assertTrue(Files.exists(path), "client source missing: " + path);
        try {
            return Files.readString(path, StandardCharsets.UTF_8).replace("\r\n", "\n");
        } catch (IOException e) {
            throw new AssertionError("Failed to read " + path, e);
        }
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    // ---------------------------------------------------------------- coordinator

    @Test
    void coordinatorExposesExactSection4Api() {
        String coordinator =
                readClientSource("dev/fugu/companion/fabric/client/LiveHudLayoutCoordinator.java");
        assertTrue(
                coordinator.contains(
                        "public static HudOverlapSolver.SolvedHudLayout resolveLive(Minecraft client, long nowMs)"));
        assertTrue(
                coordinator.contains(
                        "public static HudOverlapSolver.SolverInput buildLiveInput(Minecraft client, long nowMs)"));
        assertTrue(
                coordinator.contains(
                        "public static int countVisibleVanillaBossBars(Minecraft client)"));
        assertTrue(
                coordinator.contains(
                        "public static void setTestVanillaBossBarCountOverride(Integer countOverride)"));
        // Boss-bar count is reflective with a 0 fallback and an override escape hatch.
        assertTrue(coordinator.contains("BossHealthOverlay.class.getDeclaredField(\"events\")"));
        assertTrue(coordinator.contains("testVanillaBossBarCountOverride"));
        // P3-3: identical value-equal inputs reuse the last solve (never a stale one).
        assertTrue(
                coordinator.contains(
                        "private record CachedSolve(HudOverlapSolver.SolverInput input, HudOverlapSolver.SolvedHudLayout layout) {}"));
        assertTrue(coordinator.contains("private static volatile CachedSolve lastSolved;"));
        assertTrue(coordinator.contains("CachedSolve cached = lastSolved;"));
        assertTrue(coordinator.contains("cached.input().equals(input)"));
        assertTrue(coordinator.contains("lastSolved = new CachedSolve(input, solved);"));
    }

    @Test
    void coordinatorBuildsInputFromLiveSingletons() {
        String coordinator =
                readClientSource("dev/fugu/companion/fabric/client/LiveHudLayoutCoordinator.java");
        assertTrue(coordinator.contains("clientUpdateNotice()"), "update notice width source");
        assertTrue(coordinator.contains("isPerformanceDisplayEnabled()"), "perf line width source");
        assertTrue(coordinator.contains("navigation().isPresent()"), "map-nav active source");
        assertTrue(coordinator.contains("AshvaldHudLayoutMath.estimatePlateRect("));
        assertTrue(coordinator.contains("RaidHudState.get().snapshot()"));
        assertTrue(coordinator.contains("minimapVisible()"));
        assertTrue(coordinator.contains("CombatHudState.get().snapshot()"));
        assertTrue(coordinator.contains("MarketClientState.get().activeToasts(nowMs)"));
        assertTrue(
                coordinator.contains("PetPettingHudOverlay.isGaugeCurrentlyVisible(client)"),
                "pet-petting gauge feeds damage-popup avoidance");
        assertTrue(
                coordinator.contains("CombatHudLayout.computeViewportFitRect("),
                "desired rects are viewport-fitted before solving");
    }

    // ---------------------------------------------------------------- per-HUD wires

    @Test
    void minimapSkipsDrawingWhenSolverSuppressesDuringRaid() {
        String minimap =
                readClientSource(
                        "dev/fugu/companion/fabric/client/map/MinimapHudOverlay.java");
        // B-296 gate stays the entrance decision; suppression is a post-gate skip.
        assertTrue(minimap.contains("FuguHudGate.ID_MINIMAP"));
        assertTrue(minimap.contains("solved.minimapSuppressed()"));
        assertTrue(minimap.contains("solved.minimapRect()"));
        // Preview entry point signature is unchanged for the layout editor.
        assertTrue(
                minimap.contains(
                        "public static void renderAt(\n            GuiGraphicsExtractor gui, Minecraft mc, int x, int y, float scale, float opacity, boolean preview)"));
    }

    @Test
    void mapNavUsesSolvedYInsteadOfFixedBossBarShift() {
        String mapNav =
                readClientSource("dev/fugu/companion/fabric/client/map/MapNavHudOverlay.java");
        assertTrue(mapNav.contains("FuguHudGate.ID_MAP_NAV"));
        assertTrue(mapNav.contains("solved.mapNavRect()"));
        assertFalse(
                mapNav.contains("drawY = y + BOSS_BAR_CLEARANCE_PX"),
                "fixed +30px shift must be gone (solver already accounts boss bars)");
    }

    @Test
    void combatSkillAndHintUseViewportFitAndTargetUsesSolvedRect() {
        String combat = readClientSource("dev/fugu/companion/fabric/client/CombatHudOverlay.java");
        assertTrue(combat.contains("FuguHudGate.ID_COMBAT"));
        assertEquals(
                2,
                occurrences(combat, "pose.scale(fit.effectiveScale(), fit.effectiveScale())"),
                "skill bar and hint panel both draw at the fitted scale");
        assertTrue(combat.contains("solved.targetBarSuppressed()"));
        assertTrue(combat.contains("solved.targetBarRect()"));
        assertTrue(combat.contains("solved.dummyRect()"));
        // Existing preview signatures remain for CombatHudLayoutScreen.
        assertTrue(combat.contains("static ScreenRect renderSkillBarAt("));
        assertTrue(combat.contains("static ScreenRect renderHintPanelAt("));
        assertTrue(combat.contains("static ScreenRect renderDummyPanelAt("));
        assertTrue(combat.contains("static ScreenRect renderTargetBarAt("));
    }

    @Test
    void raidPanelsUseSolvedRectsAndKeepPreviewSignatures() {
        String raid =
                readClientSource("dev/fugu/companion/fabric/client/raid/RaidHudOverlay.java");
        assertTrue(raid.contains("FuguHudGate.ID_RAID"));
        assertTrue(raid.contains("solved.raidHudRect()"));
        assertTrue(raid.contains("solved.raidBannerRect()"));
        assertTrue(raid.contains("public static ScreenRect renderRightPanelPreviewAt("));
        assertTrue(raid.contains("public static ScreenRect renderBannerPreviewAt("));
        assertTrue(raid.contains("public static ScreenRect renderRightPanelAt("));
        assertTrue(raid.contains("public static ScreenRect renderBannerAt("));
    }

    @Test
    void ashvaldUsesSolvedTopOffsetWithNineArgCompute() {
        String ashvald =
                readClientSource(
                        "dev/fugu/companion/fabric/client/boss/AshvaldBossHudOverlay.java");
        assertTrue(ashvald.contains("FuguHudGate.ID_ASHVALD_BOSS"));
        assertTrue(ashvald.contains("AshvaldHudLayoutMath.compute("));
        assertTrue(ashvald.contains("solved.ashvaldTopOffsetY()"));
    }

    @Test
    void moneyUsesSolvedNoticeYDeltaPitchAndDamageY() {
        String money = readClientSource("dev/fugu/companion/fabric/client/MoneyHudOverlay.java");
        assertTrue(money.contains("FuguHudGate.ID_MONEY"));
        assertTrue(money.contains("solved.updateNoticeRect().y()"));
        assertTrue(money.contains("BalanceDeltaAnimator.resolveNonOverlappingLocalYs("));
        assertTrue(money.contains("FovClientSettings.reduceMotion()"));
        assertTrue(money.contains("FLOAT_BASE_OFFSET, 10)"));
        assertTrue(money.contains("(float) solved.damagePopupY()"));
        // P3-2: deltaLines() is fetched once and shared by pitch solving + drawing.
        assertEquals(1, occurrences(money, "hud.deltaLines()"));
        assertTrue(money.contains("var deltaLines = hud.deltaLines();"));
        assertTrue(money.contains("deltaLines, now, reduceMotion, TEXT_SCALE, FLOAT_BASE_OFFSET, 10"));
    }

    @Test
    void petPettingExposesSafeVisibilityProbeForCoordinator() {
        String pet = readClientSource("dev/fugu/companion/fabric/client/PetPettingHudOverlay.java");
        assertTrue(pet.contains("FuguHudGate.ID_PET_PETTING"));
        assertTrue(pet.contains("public static boolean isGaugeCurrentlyVisible(Minecraft client)"));
    }

    @Test
    void marketToastsUseSolvedRects() {
        String market =
                readClientSource("dev/fugu/companion/fabric/client/MarketNewsToastOverlay.java");
        assertTrue(market.contains("FuguHudGate.ID_MARKET_NEWS_TOAST"));
        assertTrue(market.contains("solved.marketToastRects()"));
        assertTrue(market.contains("if (rects == null || rects.isEmpty())"));
        assertTrue(market.contains("return;"));
        // P2-1: an empty solver result must not resurrect legacy toast rects.
        assertFalse(
                market.contains("MarketLayoutMath.computeToastRects"),
                "legacy fallback must stay removed (empty solver result = do not render)");
    }

    @Test
    void onboardingStackIntegratesSolverRightColumnBottom() {
        String guards =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/OnboardingRenderGuards.java");
        assertTrue(guards.contains("rightColumnBottomForOnboarding()"));
        // P2-2: public helper for external obstacle consumers (Jukebox), no gate probe.
        assertTrue(guards.contains("public final class OnboardingRenderGuards"));
        assertTrue(
                guards.contains(
                        "public static OnboardingStackLayoutResolver.Resolved resolveLiveEffective("));
        assertTrue(guards.contains("OnboardingLayoutBridge.computeMiniHud(screenW, screenH)"));
        assertTrue(guards.contains("OnboardingLayoutBridge.computeToast(screenW, screenH)"));
        assertFalse(guards.contains("FuguHudGate.allowLiveHud"));
        String mini =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/OnboardingMiniHudOverlay.java");
        String toast =
                readClientSource(
                        "dev/fugu/companion/fabric/client/onboarding/FirstActionToastOverlay.java");
        assertTrue(mini.contains("resolvedRightColumnBottom(client, nowMs)"));
        assertTrue(toast.contains("resolvedRightColumnBottom(client, nowMs)"));
        String resolver =
                readClientSource(
                                "dev/fugu/companion/fabric/client/onboarding/OnboardingStackLayoutResolver.java")
                        .replaceAll("\\s+", " ");
        // Existing 5-arg resolve stays; the 6-arg form unions both bottoms.
        assertTrue(resolver.contains("int marketBottom, int rightColumnBottom"));
        assertTrue(resolver.contains("Math.max(marketBottom, rightColumnBottom)"));
    }

    @Test
    void jukeboxLivePathPassesEffectiveObstaclesToSevenArgCompute() {
        String jukebox =
                readClientSource(
                        "dev/fugu/companion/fabric/client/jukebox/JukeboxNowPlayingHud.java");
        assertTrue(jukebox.contains("FuguHudGate.ID_JUKEBOX"));
        assertTrue(jukebox.contains("LiveHudLayoutCoordinator.resolveLive(client, nowMs)"));
        assertTrue(
                jukebox.contains(
                        "JukeboxHudLayout.computeStyled(ctx, style, showCover, showViz, customPos, partCfg, obstacles)"));
        assertTrue(jukebox.contains("solved.minimapRect()"));
        assertTrue(jukebox.contains("solved.ashvaldPlateRect()"));
        assertTrue(jukebox.contains("HudPart.PET_HUD"));
        assertTrue(jukebox.contains("HudPart.LIFE_HUD"));
        // P2-2 / Patrol D P3-3: solved market toasts and the effective onboarding
        // stack are obstacles; the old direct bridge calls must not return.
        assertTrue(jukebox.contains("solved.marketToastRects()"));
        assertTrue(
                jukebox.contains("OnboardingRenderGuards.resolveLiveEffective(client, sw, sh, nowMs)"));
        assertTrue(jukebox.contains("resolved.miniHud()"));
        assertTrue(jukebox.contains("resolved.toast()"));
        assertFalse(jukebox.contains("OnboardingLayoutBridge.computeMiniHud"));
        assertFalse(jukebox.contains("OnboardingLayoutBridge.computeToast"));
        // ClientBot measures the live panel through this public helper.
        assertTrue(
                jukebox.contains(
                        "public static ScreenRect computeLivePanelRect(Minecraft client, long nowMs)"));
        assertTrue(jukebox.contains("HudOverlapSolver.EMPTY_RECT"));
        // Preview entry point keeps the 6-arg form (empty obstacles via delegation).
        assertTrue(jukebox.contains("public static ScreenRect renderPreviewAt("));
    }

    @Test
    void normalTabPassesReservedRightAndReservedTopToTwelveArgCompute() {
        String renderer =
                readClientSource(
                        "dev/fugu/companion/fabric/client/tab/NormalTabHudRenderer.java");
        // B-215R/B-296-era contract strings must survive untouched.
        assertTrue(renderer.contains("resolveMinimapReservedRight(safeScreenWidth, screenHeight)"));
        assertTrue(renderer.contains("MapClientSettings.get().minimapVisible()"));
        assertTrue(
                renderer.contains(
                        "CombatClientSettings.get().hudLayout(CombatHudLayout.HudPart.MINIMAP_HUD)"));
        assertTrue(renderer.contains("MinimapHudOverlay.measureBaseSize()"));
        assertTrue(renderer.contains("CombatHudLayout.computeRect("));
        assertFalse(renderer.contains("Files."));
        // B-297 additions.
        assertTrue(renderer.contains("LiveHudLayoutCoordinator.resolveLive(client,"));
        assertTrue(renderer.contains("solved.topCenterReservedBottom()"));
        assertTrue(renderer.contains("reservedTop"));
        // P3-4: while raiding / minimap-suppressed the old minimap width must not linger.
        assertTrue(renderer.contains("if (raidPanelShown || solved.minimapSuppressed())"));
        assertTrue(renderer.contains("reservedRight = solvedReservedRight;"));
        int layoutStart = renderer.indexOf("NormalTabLayout.Layout layout =");
        int paintStart = renderer.indexOf("paintPanel(", layoutStart);
        assertTrue(layoutStart >= 0 && paintStart > layoutStart, "layout call site must exist");
        String callSite = renderer.substring(layoutStart, paintStart);
        assertTrue(callSite.contains("NormalTabLayout.compute("));
        assertTrue(callSite.contains("reservedRight"));
        assertTrue(callSite.contains("reservedTop"));
    }

    // ---------------------------------------------------------------- pure behaviour

    private static HudOverlapSolver.SolverInput baseInput(
            boolean raidActive, boolean petPettingActive) {
        ScreenRect empty = HudOverlapSolver.EMPTY_RECT;
        return new HudOverlapSolver.SolverInput(
                640,
                360,
                0,
                0,
                0,
                false,
                empty,
                false,
                empty,
                raidActive,
                new ScreenRect(522, 4, 112, 200),
                false,
                empty,
                true,
                new ScreenRect(522, 4, 112, 120),
                false,
                false,
                "",
                empty,
                false,
                empty,
                0,
                petPettingActive);
    }

    @Test
    void solverSuppressesMinimapOnlyWhileRaidActive() {
        var raiding = HudOverlapSolver.solve(baseInput(true, false));
        assertTrue(raiding.minimapSuppressed(), "raid active must hide the minimap");
        assertTrue(raiding.raidHudRect().width() > 0);
        var roaming = HudOverlapSolver.solve(baseInput(false, false));
        assertFalse(roaming.minimapSuppressed(), "minimap returns after the raid ends");
        assertTrue(roaming.minimapRect().width() > 0);
    }

    @Test
    void solverMovesDamagePopupBelowPettingGauge() {
        assertEquals(
                360 / 2 + 16, HudOverlapSolver.solve(baseInput(false, false)).damagePopupY());
        assertEquals(
                360 / 2 + 16 + 22 + 4,
                HudOverlapSolver.solve(baseInput(false, true)).damagePopupY());
    }

    @Test
    void deltaLinesNeverShareAYUnderReduceMotion() {
        long now = 100_000L;
        List<BalanceDeltaAnimator.Line> lines = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            lines.add(new BalanceDeltaAnimator.Line("+1.00", true, false, now - 900L, now + 1_100L));
        }
        int[] ys =
                BalanceDeltaAnimator.resolveNonOverlappingLocalYs(
                        lines, now, true, 0.75f, 10, 10);
        assertEquals(4, ys.length);
        for (int i = 0; i + 1 < ys.length; i++) {
            assertTrue(
                    ys[i] <= ys[i + 1] - 10,
                    "older line " + i + " must clear the newer line by >=10px: " + ys[i]);
        }
    }

    @Test
    void smallViewportFitClampsSkillBarInsideScreen() {
        var cfg = new CombatHudLayout.HudPartConfig(1.30f, 0.92f, 0.50f, 0.775f);
        var fit = CombatHudLayout.computeViewportFitRect(320, 240, 278, 56, cfg);
        assertTrue(fit.effectiveScale() < 1.30f, "130% must clamp on 320x240");
        assertTrue(fit.rect().x() >= 0 && fit.rect().x() + fit.rect().width() <= 320);
        assertTrue(fit.rect().y() >= 0 && fit.rect().y() + fit.rect().height() <= 240);
    }

    @Test
    void normalTabReservedTopPushesPanelBelowTopCenterStack() {
        var legacy =
                NormalTabLayout.compute(640, 360, 4, 44, 28, false, 120, 60, 80, 120, 0);
        var pushed =
                NormalTabLayout.compute(640, 360, 4, 44, 28, false, 120, 60, 80, 120, 0, 90);
        assertTrue(
                pushed.panelY() >= 90,
                "panel must start at/below reservedTop, was " + pushed.panelY());
        assertTrue(pushed.panelY() > legacy.panelY());
        assertTrue(pushed.panelBottom() <= 360);
    }

    @Test
    void skillBarDefaultConfigStillMatchesEditorDefaults() {
        // Guardrail: B-297 must not rewrite saved/default part ratios.
        assertTrue(HudPart.SKILL_BAR.defaultConfig().scale() == 0.85f);
        assertTrue(HudPart.MINIMAP_HUD.defaultConfig().xRatio() == 0.992f);
    }
}
