package dev.fugu.companion.bot;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.bridge.CompanionHudContracts;
import dev.fugu.companion.client.BalanceDeltaAnimator;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderSnapshot;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPartConfig;
import dev.fugu.companion.client.combat.CombatHudLayout.ScreenRect;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.CombatStateSnapshot.DummySnapshot;
import dev.fugu.companion.client.hud.HudOverlapSolver;
import dev.fugu.companion.client.map.MapClientSettings;
import dev.fugu.companion.client.map.MapClientState;
import dev.fugu.companion.client.market.MarketClientState;
import dev.fugu.companion.client.market.MarketLayoutMath;
import dev.fugu.companion.client.market.MarketToast;
import dev.fugu.companion.client.onboarding.OnboardingClientState;
import dev.fugu.companion.client.onboarding.OnboardingLayoutMath;
import dev.fugu.companion.client.onboarding.OnboardingProtocolCodec;
import dev.fugu.companion.client.pet.PetClientState;
import dev.fugu.companion.client.pet.PetEmoteCodec;
import dev.fugu.companion.client.pet.PetEmoteState;
import dev.fugu.companion.client.pet.PetHudSnapshot;
import dev.fugu.companion.client.pet.PetLayoutMath;
import dev.fugu.companion.client.pet.PetProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudProtocolCodec;
import dev.fugu.companion.client.raid.RaidHudSnapshot;
import dev.fugu.companion.client.raid.RaidHudState;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.FovClientSettings;
import dev.fugu.companion.fabric.client.LiveHudLayoutCoordinator;
import dev.fugu.companion.fabric.client.PetPettingInputController;
import dev.fugu.companion.fabric.client.PetStatusHudOverlay;
import dev.fugu.companion.fabric.client.jukebox.JukeboxClientMod;
import dev.fugu.companion.fabric.client.jukebox.JukeboxNowPlayingHud;
import dev.fugu.companion.fabric.client.onboarding.OnboardingClientController;
import dev.fugu.companion.fabric.client.onboarding.OnboardingSnapshotBridge;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.ClientJukeboxSession;
import dev.fugu.companion.fabric.jukebox.JukeboxClientState.SessionMode;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.companion.protocol.StateS2C;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.map.core.protocol.MapStateCodec;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-297 Wave 2 real-client scenario ({@code ui-overlap-wave2}): deterministic Cut 01-06
 * verification of live HUD mutual avoidance (top-right stack, raid minimap suppression /
 * restore, top-center vertical stack + Ashvald duplicate-HP suppression, Jukebox x pet /
 * money-delta row separation / petting x damage-popup separation, small-window skill-bar
 * viewport fit, and the HUD editor show-all + overlap-warning preview).
 *
 * <p>All client state is injected in-memory only (no server commands, no external
 * MediaGateway / Discord traffic, bot user {@code fugubot1} assumed). The bot single-owns
 * {@code outDir/report.json}; screenshots go to {@code outDir/screenshots/}. Every injection
 * is rolled back in {@link #cleanupQuietly} (including
 * {@code LiveHudLayoutCoordinator.setTestVanillaBossBarCountOverride(null)}).</p>
 */
public final class UiOverlapWave2BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final java.util.Set<String> ALLOWED_BOT_USERS =
            java.util.Set.of("fugubot1", "fugubot2", "fugubot3");
    /** Bot hard timeout (300s): shorter than the PS 360s so a report always survives. */
    private static final long HARD_TIMEOUT_MS = 300_000L;
    private static final int MAX_WAIT_TICKS = 1200;
    private static final int SETUP_TICKS = 8;

    private static final String[] EXPECTED_SCREENSHOTS = {
        "01-topright-nonraid.png",
        "02a-raid-minimap-hidden.png",
        "02b-raid-ended-minimap-restored.png",
        "03a-topcenter-ashvald-suppresses-boss-target.png",
        "03b-topcenter-4stack-add-target.png",
        "04-jukebox-pet-moneydelta-petting.png",
        "05-small-320x240-skillbar-130.png",
        "06a-editor-raid-preview.png",
        "06b-editor-showall-warnings.png"
    };

    private static final UUID B297_BOSS_UUID = UUID.fromString("29700000-0000-4000-8000-000000000297");
    private static final String B297_PET_UUID = "29700000-0000-4000-8000-000000000298";
    private static final String B297_JUKEBOX_SESSION_ID = "b297sess1";

    private static volatile UiOverlapWave2BotScenario activeInstance;
    private static boolean preHudHookRegistered;

    private enum Phase {
        WAIT_JOIN,
        WINDOW_640,
        CUT01_SETUP,
        CUT01_MEASURE,
        CUT02A_SETUP,
        CUT02A_MEASURE,
        CUT02B_SETUP,
        CUT02B_MEASURE,
        CUT03A_SETUP,
        CUT03A_MEASURE,
        CUT03B_SETUP,
        CUT03B_MEASURE,
        CUT04_SETUP,
        CUT04_MEASURE,
        CUT05_SETUP,
        CUT05_MEASURE,
        CUT05_RESTORE,
        CUT06_OPEN,
        CUT06A_MEASURE,
        CUT06B_MEASURE,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail) {}

    private record ScreenshotRecord(String name, String file, long bytes) {}

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final String runId;
    private final long startedAtMs = System.currentTimeMillis();

    private Phase phase = Phase.WAIT_JOIN;
    private int tickWait;
    private int subTicks;
    private int subStep;
    private boolean finished;
    private int failFlushTicks = -1;
    private int fuguErrors;

    private final List<StepResult> steps = new ArrayList<>();
    private final List<String> failures = new ArrayList<>();
    private final Map<String, Boolean> checks = new java.util.LinkedHashMap<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();
    private final JsonObject cutsJson = new JsonObject();

    // Originals captured at join (restored in cleanup).
    private int initialPhysicalW = -1;
    private int initialPhysicalH = -1;
    private int initialGuiScale = -1;
    private boolean origMinimapVisible = true;
    private boolean origPerfEnabled = true;
    private boolean origMoneyEnabled = true;
    private String origUpdateNotice = "";
    private boolean origJukeboxCustomPosition = false;
    private HudPartConfig origSkillBarConfig;
    private final EnumMap<HudPart, HudPartConfig> origHudConfigs = new EnumMap<>(HudPart.class);
    private boolean origPetHudEnabled = true;
    private boolean cut04JukeboxInjected;
    private boolean cut06bShowAllClicked;
    private String cut06bShowAllButtonDetail = "";

    private long moneySeq = 800_000L;
    private long navGen = 900_000L;
    private ScreenRect cut01MinimapRect;
    private int guiScale640 = 2;
    private boolean window320Settled;
    private CombatHudLayoutScreen editorScreen;

    public UiOverlapWave2BotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
        String envRun = System.getenv("FUGU_BOT_RUN_ID");
        String propRun = System.getProperty("fugu.bot.runId");
        this.runId = envRun != null && !envRun.isBlank()
                ? envRun.trim()
                : propRun != null && !propRun.isBlank() ? propRun.trim() : "unknown";
        if (!preHudHookRegistered) {
            preHudHookRegistered = true;
            net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.addFirst(
                    net.minecraft.resources.Identifier.fromNamespaceAndPath("fugu-bot", "b297_pre_hud_pin"),
                    (graphics, tickCounter) -> {
                        UiOverlapWave2BotScenario inst = activeInstance;
                        if (inst != null) {
                            inst.onPreHudRender(Minecraft.getInstance());
                        }
                    });
        }
        activeInstance = this;
    }

    public void onEndTick(Minecraft client) {
        if (failFlushTicks >= 0) {
            if (failFlushTicks == 0) {
                failFlushTicks = -1;
                shutdownClient(client);
            } else {
                failFlushTicks--;
            }
            return;
        }
        if (finished) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                throw new IllegalStateException(
                        "Hard timeout exceeded (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            maintainPinnedStateForCurrentPhase(client, now);
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"ui-overlap-wave2".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (user == null || !ALLOWED_BOT_USERS.contains(user)) {
                throw new IllegalArgumentException(
                        "Disallowed bot username for ui-overlap-wave2: " + user);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            fuguErrors++;
            failAndStop(client, t);
        }
    }

    /**
     * Last-moment pin fired by the head HUD element, i.e. after Minecraft.runTick's
     * runAllTasks() drain (which can run queued CombatNetworking S2C applies) and
     * immediately before CombatHudOverlay draws in the same Gui.render pass.
     */
    private void onPreHudRender(Minecraft client) {
        if (finished || failFlushTicks >= 0 || client == null) {
            return;
        }
        maintainPinnedStateForCurrentPhase(client, System.currentTimeMillis());
    }

    /**
     * Re-pins the current cut's in-memory state every tick, before the tickWait early
     * return. END_CLIENT_TICK runs after server S2C handling and just before
     * gameRenderer.render(), and takeScreenshot reads the previous frame's render
     * target, so this keeps every rendered frame (including tickWait frames) in the
     * intended state instead of a server-overwritten LIFE-mode frame.
     */
    private void maintainPinnedStateForCurrentPhase(Minecraft client, long now) {
        switch (phase) {
            case CUT01_SETUP, CUT01_MEASURE -> {
                MapClientSettings.get().setMinimapVisible(true);
                CombatHudState.get().onState(
                        combatSnapshot(true, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
                injectOnboarding();
            }
            case CUT02A_SETUP, CUT02A_MEASURE -> {
                MapClientSettings.get().setMinimapVisible(true);
                RaidHudState.get().onPayloadBytes(
                        RaidHudProtocolCodec.encodeS2C(raidSnapshot(true)));
            }
            case CUT02B_SETUP, CUT02B_MEASURE -> {
                RaidHudState.get().reset();
                MapClientSettings.get().setMinimapVisible(true);
                CombatHudState.get().onState(
                        combatSnapshot(true, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
                injectOnboarding();
            }
            case CUT03A_SETUP, CUT03A_MEASURE -> {
                CompanionHudState.get().setClientUpdateNotice("B297-NOTICE");
                CombatHudState.get().onState(combatSnapshot(false, bossTarget()), now);
                injectAshvald(client, now);
                if (MapClientState.get().navigation().isEmpty()) {
                    applyNavTarget(client);
                }
            }
            case CUT03B_SETUP, CUT03B_MEASURE -> {
                CompanionHudState.get().setClientUpdateNotice("B297-NOTICE");
                CombatHudState.get().onState(combatSnapshot(false, mobTarget()), now);
                injectAshvald(client, now);
                if (MapClientState.get().navigation().isEmpty()) {
                    applyNavTarget(client);
                }
            }
            case CUT04_SETUP, CUT04_MEASURE -> {
                CombatHudState.get().onState(
                        combatSnapshot(false, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
                if (subStep >= 4 || phase == Phase.CUT04_MEASURE) {
                    injectDamagePopup();
                    injectPetting(client);
                    injectPets();
                }
            }
            case CUT05_SETUP, CUT05_MEASURE -> {
                CombatHudState.get().onState(
                        combatSnapshot(false, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
            }
            default -> {
                // WAIT_JOIN / WINDOW_640 / CUT05_RESTORE / CUT06_* / FINISH: nothing pinned.
            }
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        fuguErrors++;
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case WINDOW_640 -> tickWindow640(client, now);
            case CUT01_SETUP -> tickCut01Setup(client, now);
            case CUT01_MEASURE -> tickCut01Measure(client, now);
            case CUT02A_SETUP -> tickCut02aSetup(client, now);
            case CUT02A_MEASURE -> tickCut02aMeasure(client, now);
            case CUT02B_SETUP -> tickCut02bSetup(client, now);
            case CUT02B_MEASURE -> tickCut02bMeasure(client, now);
            case CUT03A_SETUP -> tickCut03aSetup(client, now);
            case CUT03A_MEASURE -> tickCut03aMeasure(client, now);
            case CUT03B_SETUP -> tickCut03bSetup(client, now);
            case CUT03B_MEASURE -> tickCut03bMeasure(client, now);
            case CUT04_SETUP -> tickCut04Setup(client, now);
            case CUT04_MEASURE -> tickCut04Measure(client, now);
            case CUT05_SETUP -> tickCut05Setup(client, now);
            case CUT05_MEASURE -> tickCut05Measure(client, now);
            case CUT05_RESTORE -> tickCut05Restore(client, now);
            case CUT06_OPEN -> tickCut06Open(client, now);
            case CUT06A_MEASURE -> tickCut06aMeasure(client, now);
            case CUT06B_MEASURE -> tickCut06bMeasure(client, now);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    private void enter(Phase next) {
        phase = next;
        subTicks = 0;
        subStep = 0;
    }

    // --- Join / window -----------------------------------------------------------

    private void tickWaitJoin(Minecraft client, long now) {
        if (user == null || !ALLOWED_BOT_USERS.contains(user)) {
            throw new IllegalArgumentException(
                    "Disallowed bot username for ui-overlap-wave2: " + user);
        }
        if (client.level == null || client.player == null || client.gui.screen() != null) {
            subTicks++;
            if (subTicks > MAX_WAIT_TICKS) {
                throw new IllegalStateException("Timed out waiting to join the world");
            }
            return;
        }
        clearVanillaToasts(client);
        clearClientChat(client);
        if (client.gui.hud != null && client.gui.hud.isHidden()) {
            client.gui.hud.toggle();
        }
        Window window = client.getWindow();
        if (window != null) {
            initialPhysicalW = window.getScreenWidth();
            initialPhysicalH = window.getScreenHeight();
            initialGuiScale = window.getGuiScale();
        }
        guiScale640 = resolveInitialScale640(window);
        if (client.gameDirectory != null) {
            CombatClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
            MapClientSettings.get().ensureLoaded(client.gameDirectory.toPath());
            PetClientState.get().ensureLoaded(client.gameDirectory.toPath());
        }
        origMinimapVisible = MapClientSettings.get().minimapVisible();
        origPerfEnabled = CompanionHudState.get().isPerformanceDisplayEnabled();
        origMoneyEnabled = CompanionHudState.get().isMoneyEnabled();
        origUpdateNotice = CompanionHudState.get().clientUpdateNotice();
        origJukeboxCustomPosition = CombatClientSettings.get().jukeboxHudCustomPosition();
        origSkillBarConfig = CombatClientSettings.get().hudLayout(HudPart.SKILL_BAR);
        origHudConfigs.clear();
        for (HudPart part : HudPart.values()) {
            HudPartConfig cfg = CombatClientSettings.get().hudLayout(part);
            if (cfg != null) {
                origHudConfigs.put(part, cfg);
            }
        }
        origPetHudEnabled = PetClientState.get().hudLocallyEnabled();
        recordPass("join", "user=" + user, now);
        subTicks = 0;
        tickWait = 2;
        enter(Phase.WINDOW_640);
    }

    /**
     * Picks the initial guiScale for the 640x360 target from the primary monitor size.
     * Physical 1280x720 (scale 2) is clamped by WM_GETMINMAXINFO on small/portrait
     * monitors (e.g. 1080x1920), so those start at scale 1 (physical 640x360).
     */
    private int resolveInitialScale640(Window window) {
        try {
            long monitor = GLFW.glfwGetPrimaryMonitor();
            if (monitor == 0L) {
                return 1;
            }
            int[] wx = new int[1], wy = new int[1], ww = new int[1], wh = new int[1];
            GLFW.glfwGetMonitorWorkarea(monitor, wx, wy, ww, wh);
            if (ww[0] < 1320 || wh[0] < 760) {
                return 1;
            }
            return 2;
        } catch (Throwable t) {
            return 1;
        }
    }

    /** Runtime fallback: scale 2 still clamped (framebuffer narrower than 1280) -> scale 1. */
    private void fallbackGuiScale640IfClamped(Minecraft client) {
        if (guiScale640 == 2 && subTicks >= 12) {
            Window window = client.getWindow();
            if (window != null && window.getWidth() < 1280) {
                guiScale640 = 1;
            }
        }
    }

    /** Applies the target logical size/scale; returns true once the window reports it settled. */
    private boolean applyWindowTick(Minecraft client, int logicalW, int logicalH, int guiScale) {
        Window window = client.getWindow();
        if (window == null) {
            return false;
        }
        int physW = logicalW * guiScale;
        int physH = logicalH * guiScale;
        boolean physMatches = window.getScreenWidth() == physW
                && window.getScreenHeight() == physH
                && window.getWidth() == physW
                && window.getHeight() == physH;
        if (!physMatches) {
            // Only re-send resize requests periodically; spamming setWindowed every tick
            // can keep the OS window from ever settling.
            if (subTicks == 0 || subTicks % 10 == 0) {
                window.setWindowed(physW, physH);
            }
        } else if (window.getGuiScale() != guiScale) {
            // Physical size already matches: a GLFW resize event may have recomputed the
            // guiScale from options.txt via resizeDisplay(), so re-apply immediately
            // (next tick, no thinning) instead of waiting for a % 10 tick.
            window.setGuiScale(guiScale);
            if (client.gui != null && client.gui.screen() != null) {
                client.gui.screen().resize(logicalW, logicalH);
            }
        }
        return physMatches
                && window.getGuiScale() == guiScale
                && window.getGuiScaledWidth() == logicalW
                && window.getGuiScaledHeight() == logicalH;
    }

    private String windowDetail(Minecraft client) {
        Window window = client.getWindow();
        if (window == null) {
            return "window=null";
        }
        return "gui=" + window.getGuiScaledWidth() + "x" + window.getGuiScaledHeight()
                + "@" + window.getGuiScale()
                + " phys=" + window.getScreenWidth() + "x" + window.getScreenHeight()
                + " fb=" + window.getWidth() + "x" + window.getHeight();
    }

    private void tickWindow640(Minecraft client, long now) {
        fallbackGuiScale640IfClamped(client);
        boolean settled = applyWindowTick(client, 640, 360, guiScale640);
        if (!settled) {
            if (++subTicks <= 80) {
                tickWait = 1;
                return;
            }
            check("window_640x360_settled", false, windowDetail(client));
            throw new IllegalStateException("Window size did not settle: " + windowDetail(client));
        }
        check("window_640x360_settled", settled, windowDetail(client));
        subTicks = 0;
        tickWait = 2;
        enter(Phase.CUT01_SETUP);
    }

    // --- Cut 01: non-raid top-right composite --------------------------------------

    private void tickCut01Setup(Minecraft client, long now) {
        if (subStep == 0) {
            CompanionHudState.get().setMoneyEnabled(true);
            CompanionHudState.get().setPerformanceDisplayEnabled(true);
            CompanionHudState.get().setClientUpdateNotice("");
            applyBalance(123_456L);
            MarketClientState.get().clearToasts();
            pushMarketToasts(2, 297_001L, now);
            subStep = 1;
        }
        MapClientSettings.get().setMinimapVisible(true);
        CombatHudState.get().onState(combatSnapshot(true, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
        injectOnboarding();
        if (++subTicks >= SETUP_TICKS) {
            tickWait = 2;
            enter(Phase.CUT01_MEASURE);
            return;
        }
        tickWait = 1;
    }

    private void tickCut01Measure(Minecraft client, long now) {
        // Re-apply in-memory state right before measuring: a periodic server S2C during
        // tickWait may have overwritten it since setup.
        MapClientSettings.get().setMinimapVisible(true);
        CombatHudState.get().onState(combatSnapshot(true, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
        injectOnboarding();
        if (MarketClientState.get().activeToasts(now).size() < 2) {
            MarketClientState.get().clearToasts();
            pushMarketToasts(2, 297_001L, now);
        }
        if (subStep == 0) {
            subStep = 1;
            tickWait = 2;
            return;
        }
        HudOverlapSolver.SolvedHudLayout solved = solvedNow(client);
        require(solved != null, "resolveLive returned null at cut01");
        int sw = guiWidth(client);
        int sh = guiHeight(client);
        List<ScreenRect> toasts = toScreenRects(solved.marketToastRects());
        boolean onboardingLiveFlag = OnboardingClientController.get().snapshot()
                .map(v -> v.isMiniHudVisible()).orElse(false);
        var onboardingResolved = dev.fugu.companion.fabric.client.onboarding.OnboardingRenderGuards
                .resolveLiveEffective(client, sw, sh, now);
        ScreenRect onboardingEff =
                onboardingResolved == null || onboardingResolved.miniHud() == null
                        ? null
                        : new ScreenRect(
                                onboardingResolved.miniHud().x(),
                                onboardingResolved.miniHud().y(),
                                onboardingResolved.miniHud().width(),
                                onboardingResolved.miniHud().height());
        List<ScreenRect> named = new ArrayList<>();
        named.add(solved.perfLineRect());
        named.add(solved.minimapRect());
        named.add(solved.dummyRect());
        named.addAll(toasts);
        named.add(onboardingEff);
        int overlaps = countOverlaps(named);

        check("cut01_minimap_not_suppressed", !solved.minimapSuppressed(),
                "minimapSuppressed=" + solved.minimapSuppressed());
        check("cut01_perf_line_visible", nonEmpty(solved.perfLineRect()),
                "perf=" + rectStr(solved.perfLineRect()));
        check("cut01_minimap_visible", nonEmpty(solved.minimapRect()),
                "minimap=" + rectStr(solved.minimapRect()));
        check("cut01_dummy_visible", nonEmpty(solved.dummyRect()),
                "dummy=" + rectStr(solved.dummyRect()));
        check("cut01_market_toasts_2", toasts.size() == 2, "count=" + toasts.size());
        check("cut01_onboarding_visible", onboardingLiveFlag && nonEmpty(onboardingEff),
                "liveFlag=" + onboardingLiveFlag + " eff=" + rectStr(onboardingEff));
        check("cut01_all_pairwise_non_overlapping", overlaps == 0,
                "overlapPairs=" + overlaps + " minimap=" + rectStr(solved.minimapRect())
                        + " dummy=" + rectStr(solved.dummyRect()));
        boolean cutOk = !solved.minimapSuppressed() && nonEmpty(solved.perfLineRect())
                && nonEmpty(solved.minimapRect()) && nonEmpty(solved.dummyRect())
                && toasts.size() == 2 && onboardingLiveFlag && nonEmpty(onboardingEff) && overlaps == 0;
        cut01MinimapRect = solved.minimapRect();

        JsonObject cut = baseCutJson(client, "01-topright-nonraid.png", cutOk);
        cut.add("perfLineRect", rectJson(solved.perfLineRect()));
        cut.add("minimapRect", rectJson(solved.minimapRect()));
        cut.add("dummyRect", rectJson(solved.dummyRect()));
        cut.add("marketToastRects", rectArray(toasts));
        cut.addProperty("onboardingLiveFlag", onboardingLiveFlag);
        cut.add("onboardingEffectiveRect", rectJson(onboardingEff));
        cut.addProperty("minimapSuppressed", solved.minimapSuppressed());
        cut.addProperty("overlapPairs", overlaps);
        cutsJson.add("cut01", cut);

        captureScreenshot(client, "01-topright-nonraid.png");
        tickWait = 3;
        enter(Phase.CUT02A_SETUP);
    }

    // --- Cut 02: raid minimap suppression / restore --------------------------------

    private void tickCut02aSetup(Minecraft client, long now) {
        if (subStep == 0) {
            MarketClientState.get().clearToasts();
            pushMarketToasts(2, 297_101L, now);
            subStep = 1;
        }
        MapClientSettings.get().setMinimapVisible(true);
        RaidHudState.get().onPayloadBytes(RaidHudProtocolCodec.encodeS2C(raidSnapshot(true)));
        if (++subTicks >= SETUP_TICKS) {
            tickWait = 2;
            enter(Phase.CUT02A_MEASURE);
            return;
        }
        tickWait = 1;
    }

    private void tickCut02aMeasure(Minecraft client, long now) {
        MapClientSettings.get().setMinimapVisible(true);
        RaidHudState.get().onPayloadBytes(RaidHudProtocolCodec.encodeS2C(raidSnapshot(true)));
        if (MarketClientState.get().activeToasts(now).isEmpty()) {
            MarketClientState.get().clearToasts();
            pushMarketToasts(2, 297_101L, now);
        }
        if (subStep == 0) {
            subStep = 1;
            tickWait = 2;
            return;
        }
        HudOverlapSolver.SolvedHudLayout solved = solvedNow(client);
        require(solved != null, "resolveLive returned null at cut02a");
        List<ScreenRect> toasts = toScreenRects(solved.marketToastRects());
        List<ScreenRect> named = new ArrayList<>();
        named.add(solved.raidHudRect());
        named.add(solved.raidBannerRect());
        named.addAll(toasts);
        int overlaps = countOverlaps(named);

        check("cut02a_minimap_suppressed", solved.minimapSuppressed(),
                "minimapSuppressed=" + solved.minimapSuppressed()
                        + " minimapRect=" + rectStr(solved.minimapRect()));
        check("cut02a_raid_hud_visible", nonEmpty(solved.raidHudRect()),
                "raidHud=" + rectStr(solved.raidHudRect()));
        check("cut02a_raid_banner_visible", nonEmpty(solved.raidBannerRect()),
                "raidBanner=" + rectStr(solved.raidBannerRect()));
        check("cut02a_market_toasts_present", !toasts.isEmpty(), "count=" + toasts.size());
        check("cut02a_all_pairwise_non_overlapping", overlaps == 0 && nonEmpty(solved.raidHudRect())
                        && nonEmpty(solved.raidBannerRect()) && !toasts.isEmpty(),
                "overlapPairs=" + overlaps + " raidHud=" + rectStr(solved.raidHudRect())
                        + " banner=" + rectStr(solved.raidBannerRect()) + " toasts=" + toasts.size());
        boolean cutOk = solved.minimapSuppressed() && nonEmpty(solved.raidHudRect())
                && nonEmpty(solved.raidBannerRect()) && !toasts.isEmpty() && overlaps == 0;

        JsonObject cut = baseCutJson(client, "02a-raid-minimap-hidden.png", cutOk);
        cut.add("raidHudRect", rectJson(solved.raidHudRect()));
        cut.add("raidBannerRect", rectJson(solved.raidBannerRect()));
        cut.add("marketToastRects", rectArray(toasts));
        cut.add("minimapRect", rectJson(solved.minimapRect()));
        cut.addProperty("minimapSuppressed", solved.minimapSuppressed());
        cut.addProperty("overlapPairs", overlaps);
        cutsJson.add("cut02a", cut);

        captureScreenshot(client, "02a-raid-minimap-hidden.png");
        tickWait = 3;
        enter(Phase.CUT02B_SETUP);
    }

    private void tickCut02bSetup(Minecraft client, long now) {
        if (subStep == 0) {
            RaidHudState.get().reset();
            subStep = 1;
        }
        MapClientSettings.get().setMinimapVisible(true);
        CombatHudState.get().onState(combatSnapshot(true, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
        if (++subTicks >= 6) {
            tickWait = 2;
            enter(Phase.CUT02B_MEASURE);
            return;
        }
        tickWait = 1;
    }

    private void tickCut02bMeasure(Minecraft client, long now) {
        RaidHudState.get().reset();
        MapClientSettings.get().setMinimapVisible(true);
        CombatHudState.get().onState(combatSnapshot(true, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
        injectOnboarding();
        if (subStep == 0) {
            subStep = 1;
            tickWait = 2;
            return;
        }
        HudOverlapSolver.SolvedHudLayout solved = solvedNow(client);
        require(solved != null, "resolveLive returned null at cut02b");
        boolean restoredToCut01 = cut01MinimapRect != null && nonEmpty(solved.minimapRect())
                && solved.minimapRect().x() == cut01MinimapRect.x()
                && solved.minimapRect().y() == cut01MinimapRect.y()
                && solved.minimapRect().width() == cut01MinimapRect.width()
                && solved.minimapRect().height() == cut01MinimapRect.height();

        check("cut02b_minimap_restored", !solved.minimapSuppressed() && nonEmpty(solved.minimapRect()),
                "minimapSuppressed=" + solved.minimapSuppressed()
                        + " minimap=" + rectStr(solved.minimapRect()));
        check("cut02b_minimap_back_at_cut01_position", restoredToCut01,
                "cut01=" + rectStr(cut01MinimapRect) + " cut02b=" + rectStr(solved.minimapRect()));
        boolean cutOk = !solved.minimapSuppressed() && restoredToCut01;

        JsonObject cut = baseCutJson(client, "02b-raid-ended-minimap-restored.png", cutOk);
        cut.add("minimapRect", rectJson(solved.minimapRect()));
        cut.add("cut01MinimapRect", rectJson(cut01MinimapRect));
        cut.addProperty("minimapSuppressed", solved.minimapSuppressed());
        cut.addProperty("restoredToCut01Position", restoredToCut01);
        cutsJson.add("cut02b", cut);

        captureScreenshot(client, "02b-raid-ended-minimap-restored.png");
        tickWait = 3;
        enter(Phase.CUT03A_SETUP);
    }

    // --- Cut 03: top-center stack + Ashvald duplicate suppression -------------------

    private CombatStateSnapshot.TargetSnapshot bossTarget() {
        return new CombatStateSnapshot.TargetSnapshot(
                true, "灰燼の覇王・アシュヴァルド", 7500.0, 10000.0, 12.0, true, List.of());
    }

    private CombatStateSnapshot.TargetSnapshot mobTarget() {
        return new CombatStateSnapshot.TargetSnapshot(
                true, "灰の眷属", 40.0, 100.0, 8.0, false, List.of());
    }

    private void injectAshvald(Minecraft client, long now) {
        double px = client.player != null ? client.player.getX() : 0.0;
        double py = client.player != null ? client.player.getY() : 64.0;
        double pz = client.player != null ? client.player.getZ() : 0.0;
        BossRenderSnapshot snapshot = new BossRenderSnapshot(
                true, B297_BOSS_UUID, "ashvald", "灰燼の覇王・アシュヴァルド", "B297SUB",
                px + 6.0, py, pz, 0.0f, 0.0f,
                7500.0, 10000.0, 1, BossRenderSnapshot.MOTION_IDLE, 0, 0,
                px + 6.0, py, pz, 0.0f, 0, 1, 40.0f, 100.0f);
        BossRenderClientState.get().acceptSnapshot(snapshot, now);
    }

    private void tickCut03aSetup(Minecraft client, long now) {
        if (subStep == 0) {
            LiveHudLayoutCoordinator.setTestVanillaBossBarCountOverride(1);
            BossRenderClientState.get().clear();
            subStep = 1;
        }
        CompanionHudState.get().setClientUpdateNotice("B297-NOTICE");
        CombatHudState.get().onState(combatSnapshot(false, bossTarget()), now);
        injectAshvald(client, now);
        applyNavTarget(client);
        if (++subTicks >= SETUP_TICKS) {
            tickWait = 2;
            enter(Phase.CUT03A_MEASURE);
            return;
        }
        tickWait = 1;
    }

    private void tickCut03aMeasure(Minecraft client, long now) {
        CompanionHudState.get().setClientUpdateNotice("B297-NOTICE");
        CombatHudState.get().onState(combatSnapshot(false, bossTarget()), now);
        injectAshvald(client, now);
        applyNavTarget(client);
        if (subStep == 0) {
            subStep = 1;
            tickWait = 2;
            return;
        }
        HudOverlapSolver.SolvedHudLayout solved = solvedNow(client);
        require(solved != null, "resolveLive returned null at cut03a");
        List<ScreenRect> named = new ArrayList<>();
        named.add(solved.updateNoticeRect());
        named.add(solved.vanillaBossRect());
        named.add(solved.mapNavRect());
        named.add(solved.ashvaldPlateRect());
        int overlaps = countOverlaps(named);
        boolean stacked = nonEmpty(solved.updateNoticeRect()) && nonEmpty(solved.vanillaBossRect())
                && nonEmpty(solved.mapNavRect()) && nonEmpty(solved.ashvaldPlateRect())
                && solved.updateNoticeRect().bottom() <= solved.vanillaBossRect().y()
                && solved.vanillaBossRect().bottom() <= solved.mapNavRect().y()
                && solved.mapNavRect().bottom() <= solved.ashvaldPlateRect().y();

        check("cut03a_target_bar_suppressed_for_ashvald", solved.targetBarSuppressed(),
                "targetBarSuppressed=" + solved.targetBarSuppressed()
                        + " targetBarRect=" + rectStr(solved.targetBarRect()));
        check("cut03a_top3_stack_visible", stacked,
                "update=" + rectStr(solved.updateNoticeRect())
                        + " vanilla=" + rectStr(solved.vanillaBossRect())
                        + " mapNav=" + rectStr(solved.mapNavRect())
                        + " ashvald=" + rectStr(solved.ashvaldPlateRect()));
        check("cut03a_all_pairwise_non_overlapping", overlaps == 0 && stacked,
                "overlapPairs=" + overlaps);
        boolean cutOk = solved.targetBarSuppressed() && stacked && overlaps == 0;

        JsonObject cut = baseCutJson(client, "03a-topcenter-ashvald-suppresses-boss-target.png", cutOk);
        cut.add("updateNoticeRect", rectJson(solved.updateNoticeRect()));
        cut.add("vanillaBossRect", rectJson(solved.vanillaBossRect()));
        cut.add("mapNavRect", rectJson(solved.mapNavRect()));
        cut.add("ashvaldPlateRect", rectJson(solved.ashvaldPlateRect()));
        cut.add("targetBarRect", rectJson(solved.targetBarRect()));
        cut.addProperty("targetBarSuppressed", solved.targetBarSuppressed());
        cut.addProperty("ashvaldTopOffsetY", solved.ashvaldTopOffsetY());
        cut.addProperty("vanillaBossBarOverride", 1);
        cut.addProperty("overlapPairs", overlaps);
        cutsJson.add("cut03a", cut);

        captureScreenshot(client, "03a-topcenter-ashvald-suppresses-boss-target.png");
        tickWait = 3;
        enter(Phase.CUT03B_SETUP);
    }

    private void tickCut03bSetup(Minecraft client, long now) {
        CompanionHudState.get().setClientUpdateNotice("B297-NOTICE");
        CombatHudState.get().onState(combatSnapshot(false, mobTarget()), now);
        injectAshvald(client, now);
        applyNavTarget(client);
        if (++subTicks >= SETUP_TICKS) {
            tickWait = 2;
            enter(Phase.CUT03B_MEASURE);
            return;
        }
        tickWait = 1;
    }

    private void tickCut03bMeasure(Minecraft client, long now) {
        CompanionHudState.get().setClientUpdateNotice("B297-NOTICE");
        CombatHudState.get().onState(combatSnapshot(false, mobTarget()), now);
        injectAshvald(client, now);
        applyNavTarget(client);
        if (subStep == 0) {
            subStep = 1;
            tickWait = 2;
            return;
        }
        HudOverlapSolver.SolvedHudLayout solved = solvedNow(client);
        require(solved != null, "resolveLive returned null at cut03b");
        List<ScreenRect> named = new ArrayList<>();
        named.add(solved.updateNoticeRect());
        named.add(solved.vanillaBossRect());
        named.add(solved.mapNavRect());
        named.add(solved.ashvaldPlateRect());
        named.add(solved.targetBarRect());
        int overlaps = countOverlaps(named);
        boolean fourthRow = !solved.targetBarSuppressed() && nonEmpty(solved.targetBarRect())
                && nonEmpty(solved.ashvaldPlateRect())
                && solved.targetBarRect().y() >= solved.ashvaldPlateRect().bottom();

        check("cut03b_target_bar_shown_for_mob", fourthRow,
                "targetBarSuppressed=" + solved.targetBarSuppressed()
                        + " targetBar=" + rectStr(solved.targetBarRect())
                        + " ashvald=" + rectStr(solved.ashvaldPlateRect()));
        check("cut03b_all_pairwise_non_overlapping", overlaps == 0 && fourthRow,
                "overlapPairs=" + overlaps + " targetBar=" + rectStr(solved.targetBarRect()));
        boolean cutOk = fourthRow && overlaps == 0;

        JsonObject cut = baseCutJson(client, "03b-topcenter-4stack-add-target.png", cutOk);
        cut.add("updateNoticeRect", rectJson(solved.updateNoticeRect()));
        cut.add("vanillaBossRect", rectJson(solved.vanillaBossRect()));
        cut.add("mapNavRect", rectJson(solved.mapNavRect()));
        cut.add("ashvaldPlateRect", rectJson(solved.ashvaldPlateRect()));
        cut.add("targetBarRect", rectJson(solved.targetBarRect()));
        cut.addProperty("targetBarSuppressed", solved.targetBarSuppressed());
        cut.addProperty("overlapPairs", overlaps);
        cutsJson.add("cut03b", cut);

        captureScreenshot(client, "03b-topcenter-4stack-add-target.png");
        tickWait = 3;
        enter(Phase.CUT04_SETUP);
    }

    // --- Cut 04: Jukebox x pets, money-delta rows, petting x damage popup ------------

    private void tickCut04Setup(Minecraft client, long now) {
        // Prepare pets / jukebox / petting / damage popup first, then inject the
        // four balance deltas in consecutive tickWait=1 steps right before measuring
        // so the 2000ms delta lifetime cannot expire on a slow client (P2-3).
        switch (subStep) {
            case 0 -> {
                LiveHudLayoutCoordinator.setTestVanillaBossBarCountOverride(null);
                BossRenderClientState.get().clear();
                RaidHudState.get().reset();
                CompanionHudState.get().setClientUpdateNotice("");
                CombatHudState.get().onState(
                        combatSnapshot(false, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
                MarketClientState.get().clearToasts();
                CompanionHudState.get().reset();
                CompanionHudState.get().setMoneyEnabled(true);
                CompanionHudState.get().tick();
                applyBalance(100_000L);
                injectPets();
                PetClientState.get().setHudLocallyEnabled(true);
                CombatClientSettings.get().setJukeboxHudCustomPosition(false);
                cut04JukeboxInjected = injectJukeboxSession(client, now);
                injectDamagePopup();
                injectPetting(client);
                subStep = 1;
                tickWait = 1;
            }
            case 1 -> {
                applyBalance(100_250L);
                injectDamagePopup();
                injectPetting(client);
                subStep = 2;
                tickWait = 1;
            }
            case 2 -> {
                applyBalance(99_900L);
                injectDamagePopup();
                injectPetting(client);
                subStep = 3;
                tickWait = 1;
            }
            case 3 -> {
                applyBalance(100_400L);
                injectDamagePopup();
                injectPetting(client);
                subStep = 4;
                tickWait = 1;
            }
            case 4 -> {
                applyBalance(99_950L);
                injectDamagePopup();
                injectPetting(client);
                injectPets();
                subStep = 5;
                subTicks = 0;
                tickWait = 1;
            }
            case 5 -> {
                injectDamagePopup();
                injectPetting(client);
                injectPets();
                if (++subTicks >= 2) {
                    tickWait = 1;
                    enter(Phase.CUT04_MEASURE);
                    return;
                }
                tickWait = 1;
            }
            default -> throw new IllegalStateException("bad cut04 subStep " + subStep);
        }
    }

    private void tickCut04Measure(Minecraft client, long now) {
        injectDamagePopup();
        injectPetting(client);
        injectPets();
        if (JukeboxNowPlayingHud.selectPrimarySession(client, JukeboxClientMod.state()) == null) {
            cut04JukeboxInjected = injectJukeboxSession(client, now);
        }
        if (subStep == 0) {
            subStep = 1;
            tickWait = 2;
            return;
        }
        int sw = guiWidth(client);
        int sh = guiHeight(client);
        HudOverlapSolver.SolvedHudLayout solved = solvedNow(client);
        require(solved != null, "resolveLive returned null at cut04");

        // P2-3: top up any delta lines that already expired (2000ms lifetime) so a
        // slow client cannot flake the 4-line check; the sequence always alternates.
        List<BalanceDeltaAnimator.Line> liveLines = CompanionHudState.get().deltaLines();
        if (liveLines.size() < 4) {
            for (long balance : new long[] {100_250L, 99_900L, 100_400L, 99_950L}) {
                applyBalance(balance);
            }
            now = System.currentTimeMillis();
            liveLines = CompanionHudState.get().deltaLines();
        }
        int[] liveYs = BalanceDeltaAnimator.resolveNonOverlappingLocalYs(
                liveLines, now, FovClientSettings.reduceMotion(), 0.75f, 10, 10);
        check("cut04_live_delta_lines_4", liveLines.size() == 4,
                "liveDeltaLines=" + liveLines.size());
        check("cut04_live_delta_adjacent_pitch_ge_10", adjacentPitchOk(liveYs),
                "ys=" + java.util.Arrays.toString(liveYs));

        List<BalanceDeltaAnimator.Line> synthetic = syntheticDeltaLines(now);
        int[] synthYsReduce = BalanceDeltaAnimator.resolveNonOverlappingLocalYs(
                synthetic, now, true, 0.75f, 10, 10);
        int[] synthYsNormal = BalanceDeltaAnimator.resolveNonOverlappingLocalYs(
                synthetic, now, false, 0.75f, 10, 10);
        check("cut04_synthetic_delta_adjacent_pitch_ge_10",
                adjacentPitchOk(synthYsReduce) && adjacentPitchOk(synthYsNormal),
                "reduceYs=" + java.util.Arrays.toString(synthYsReduce)
                        + " normalYs=" + java.util.Arrays.toString(synthYsNormal));

        check("cut04_damage_popup_below_petting_gauge",
                nonEmpty(solved.petPettingRect())
                        && solved.damagePopupY() > solved.petPettingRect().bottom(),
                "petPetting=" + rectStr(solved.petPettingRect())
                        + " damagePopupY=" + solved.damagePopupY());

        check("cut04_jukebox_session_injected", cut04JukeboxInjected,
                "cut04JukeboxInjected=" + cut04JukeboxInjected);

        // Actual PET_HUD rect exactly as the live jukebox obstacle builder derives it:
        // PetStatusHudOverlay.measureBase(sw, sh, 3) size through the viewport fit.
        int[] petBase = PetStatusHudOverlay.measureBase(sw, sh, 3);
        ScreenRect petUnion = CombatHudLayout.computeViewportFitRect(
                        sw, sh, petBase[0], petBase[1],
                        CombatClientSettings.get().hudLayout(HudPart.PET_HUD))
                .rect();
        List<PetLayoutMath.Rect> petCards = PetLayoutMath.computeHudRects(sw, sh, 3);
        ScreenRect petCardsUnion = petCards.isEmpty() ? null
                : new ScreenRect(
                        petCards.get(0).x(),
                        petCards.get(0).y(),
                        petCards.get(0).width(),
                        petCards.get(petCards.size() - 1).bottom() - petCards.get(0).y());

        ScreenRect livePanel = null;
        boolean liveSession = false;
        Throwable jukeboxError = null;
        try {
            liveSession = JukeboxNowPlayingHud.selectPrimarySession(
                    client, JukeboxClientMod.state()) != null;
            livePanel = JukeboxNowPlayingHud.computeLivePanelRect(client, now);
        } catch (Throwable t) {
            jukeboxError = t;
            liveSession = false;
            livePanel = null;
        }
        boolean petDisjoint = jukeboxError == null && nonEmpty(livePanel)
                && nonEmpty(petUnion) && !livePanel.intersects(petUnion);
        check("cut04_jukebox_auto_position_avoids_pet_hud", petDisjoint,
                "livePanel=" + rectStr(livePanel) + " petUnion=" + rectStr(petUnion)
                        + " error=" + jukeboxError);
        check("cut04_jukebox_live_session_present", jukeboxError == null && liveSession,
                "selectPrimarySession=" + (liveSession ? "present" : "null")
                        + " error=" + jukeboxError);

        boolean cutOk = liveLines.size() == 4 && adjacentPitchOk(liveYs)
                && adjacentPitchOk(synthYsReduce) && adjacentPitchOk(synthYsNormal)
                && nonEmpty(solved.petPettingRect())
                && solved.damagePopupY() > solved.petPettingRect().bottom()
                && cut04JukeboxInjected && petDisjoint && liveSession;

        JsonObject cut = baseCutJson(client, "04-jukebox-pet-moneydelta-petting.png", cutOk);
        cut.add("petPettingRect", rectJson(solved.petPettingRect()));
        cut.addProperty("damagePopupY", solved.damagePopupY());
        cut.add("petHudUnionRect", rectJson(petUnion));
        cut.add("petHudCardsUnionRect", rectJson(petCardsUnion));
        cut.add("jukeboxPanelRect", rectJson(livePanel));
        cut.addProperty("liveDeltaLineCount", liveLines.size());
        cut.add("liveDeltaResolvedYs", intArray(liveYs));
        cut.add("syntheticDeltaResolvedYsReduceMotion", intArray(synthYsReduce));
        cut.add("syntheticDeltaResolvedYsNormal", intArray(synthYsNormal));
        cut.addProperty("jukeboxLiveSessionPresent", liveSession);
        cut.addProperty("jukeboxSessionInjected", cut04JukeboxInjected);
        cut.addProperty("jukeboxLiveError", jukeboxError == null ? "" : String.valueOf(jukeboxError));
        cutsJson.add("cut04", cut);

        captureScreenshot(client, "04-jukebox-pet-moneydelta-petting.png");
        tickWait = 3;
        enter(Phase.CUT05_SETUP);
    }

    private static List<BalanceDeltaAnimator.Line> syntheticDeltaLines(long now) {
        return List.of(
                new BalanceDeltaAnimator.Line("+1.00", true, false, now - 100L, now + 2_000L),
                new BalanceDeltaAnimator.Line("-2.00", false, false, now - 100L, now + 2_000L),
                new BalanceDeltaAnimator.Line("+3.00", true, true, now - 100L, now + 20_000L),
                new BalanceDeltaAnimator.Line("-4.00", false, false, now - 100L, now + 2_000L));
    }

    private static boolean adjacentPitchOk(int[] ys) {
        if (ys == null || ys.length < 2) {
            return false;
        }
        for (int i = 1; i < ys.length; i++) {
            if (ys[i] - ys[i - 1] < 10) {
                return false;
            }
        }
        return true;
    }

    // --- Cut 05: small window skill-bar viewport fit ---------------------------------

    private void tickCut05Setup(Minecraft client, long now) {
        if (subStep == 0) {
            // Clear Cut 01-04 leftovers so only the skill bar is visible at 320x240.
            // (Join-time originals are still restored in cleanupQuietly as before.)
            removeJukeboxSessionQuietly();
            PetClientState.get().clear();
            PetPettingInputController.get().reset();
            MapClientState.get().reset();
            MapClientSettings.get().setMinimapVisible(false);
            MarketClientState.get().clearToasts();
            OnboardingClientState.get().reset();
            OnboardingClientController.get().onSnapshot(
                    OnboardingSnapshotBridge.from(OnboardingProtocolCodec.OnboardingSnapshot.EMPTY));
            CompanionHudState.get().reset();
            CompanionHudState.get().setPerformanceDisplayEnabled(false);
            HudPartConfig current = CombatClientSettings.get().hudLayout(HudPart.SKILL_BAR);
            CombatClientSettings.get().setHudLayout(HudPart.SKILL_BAR, current.withScale(1.30f));
            subStep = 1;
            subTicks = 0;
        }
        if (subStep == 1) {
            boolean settled = applyWindowTick(client, 320, 240, 1);
            CombatHudState.get().onState(
                    combatSnapshot(false, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
            if (!settled && ++subTicks <= 80) {
                tickWait = 1;
                return;
            }
            if (!settled) {
                check("window_320x240_settled", false, windowDetail(client));
                throw new IllegalStateException(
                        "Window size did not settle: " + windowDetail(client));
            }
            window320Settled = settled;
            check("window_320x240_settled", settled, windowDetail(client));
            subStep = 2;
            subTicks = 0;
            tickWait = 2;
            return;
        }
        CombatHudState.get().onState(
                combatSnapshot(false, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
        if (++subTicks >= 4) {
            tickWait = 2;
            enter(Phase.CUT05_MEASURE);
            return;
        }
        tickWait = 1;
    }

    private void tickCut05Measure(Minecraft client, long now) {
        CombatHudState.get().onState(combatSnapshot(false, CombatStateSnapshot.TargetSnapshot.EMPTY), now);
        if (subStep == 0) {
            subStep = 1;
            tickWait = 2;
            return;
        }
        int sw = guiWidth(client);
        int sh = guiHeight(client);
        HudPartConfig cfg130 = CombatClientSettings.get().hudLayout(HudPart.SKILL_BAR);
        CombatHudLayout.ViewportFitRect fit =
                CombatHudLayout.computeViewportFitRect(sw, sh, 278, 56, cfg130);
        ScreenRect rect = fit.rect();
        boolean contained = rect != null && rect.x() >= 4 && rect.right() <= sw - 4
                && rect.width() <= Math.max(0, sw - 8);
        check("cut05_skillbar130_fully_contained", contained && window320Settled,
                "rect=" + rectStr(rect) + " sw=" + sw + " sh=" + sh
                        + " effectiveScale=" + fit.effectiveScale() + " settled=" + window320Settled);
        check("cut05_effective_scale_clamped", fit.effectiveScale() <= 1.30f + 0.001f,
                "effectiveScale=" + fit.effectiveScale() + " desired=" + cfg130.scale());
        boolean combatModeLive = CombatHudState.get().isCombatMode();
        boolean hudGateLive = dev.fugu.companion.fabric.client.FuguHudGate
                .allowLiveHud(client, false, false);
        check("cut05_combat_hud_live_active", combatModeLive && hudGateLive,
                "isCombatMode=" + combatModeLive + " allowLiveHud=" + hudGateLive);
        boolean cutOk = contained && window320Settled && fit.effectiveScale() <= 1.30f + 0.001f
                && combatModeLive && hudGateLive;

        JsonObject cut = baseCutJson(client, "05-small-320x240-skillbar-130.png", cutOk);
        cut.add("fitRect", rectJson(rect));
        cut.addProperty("effectiveScale", fit.effectiveScale());
        cut.addProperty("desiredScale", cfg130.scale());
        cut.addProperty("windowSettled320x240", window320Settled);
        cut.addProperty("combatModeLive", combatModeLive);
        cut.addProperty("hudGateLive", hudGateLive);
        cutsJson.add("cut05", cut);

        captureScreenshot(client, "05-small-320x240-skillbar-130.png");
        tickWait = 3;
        enter(Phase.CUT05_RESTORE);
    }

    private void tickCut05Restore(Minecraft client, long now) {
        if (subStep == 0) {
            if (origSkillBarConfig != null) {
                CombatClientSettings.get().setHudLayout(HudPart.SKILL_BAR, origSkillBarConfig);
            }
            boolean restored = origSkillBarConfig == null
                    || origSkillBarConfig.equals(
                            CombatClientSettings.get().hudLayout(HudPart.SKILL_BAR));
            check("cut05_skillbar_config_restored", restored,
                    "skillBar=" + CombatClientSettings.get().hudLayout(HudPart.SKILL_BAR));
            subStep = 1;
            subTicks = 0;
        }
        fallbackGuiScale640IfClamped(client);
        boolean settled = applyWindowTick(client, 640, 360, guiScale640);
        if (!settled && ++subTicks <= 80) {
            tickWait = 1;
            return;
        }
        if (!settled) {
            check("window_640x360_restored", false, windowDetail(client));
            throw new IllegalStateException("Window size did not settle: " + windowDetail(client));
        }
        check("window_640x360_restored", settled, windowDetail(client));
        tickWait = 2;
        enter(Phase.CUT06_OPEN);
    }

    // --- Cut 06: HUD editor raid preview + show-all overlap warnings -------------------

    private void tickCut06Open(Minecraft client, long now) {
        if (subStep == 0) {
            for (HudPart part : HudPart.values()) {
                CombatClientSettings.get().setHudLayout(part, part.defaultConfig());
            }
            MapClientSettings.get().setMinimapVisible(true);
            CombatClientSettings.get().setJukeboxHudCustomPosition(false);
            CombatHudState.get().reset();
            editorScreen = new CombatHudLayoutScreen(null, HudPart.RAID_HUD);
            client.gui.setScreen(editorScreen);
            subStep = 1;
            subTicks = 0;
            tickWait = 2;
            return;
        }
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)) {
            if (++subTicks > 100) {
                throw new IllegalStateException("CombatHudLayoutScreen did not open");
            }
            tickWait = 2;
            return;
        }
        editorScreen = editor;
        if (++subTicks >= 6) {
            tickWait = 2;
            enter(Phase.CUT06A_MEASURE);
            return;
        }
        tickWait = 1;
    }

    private CombatHudLayoutScreen requireEditor(Minecraft client) {
        if (client.gui.screen() instanceof CombatHudLayoutScreen editor) {
            editorScreen = editor;
            return editor;
        }
        throw new IllegalStateException("CombatHudLayoutScreen is not open");
    }

    private void tickCut06aMeasure(Minecraft client, long now) {
        CombatHudLayoutScreen editor = requireEditor(client);
        if (subStep == 0) {
            editor.selectPart(HudPart.RAID_HUD);
            subStep = 1;
            subTicks = 0;
            tickWait = 4;
            return;
        }
        ScreenRect minimap = editor.partRect(HudPart.MINIMAP_HUD);
        ScreenRect target = editor.partRect(HudPart.TARGET_BAR);
        ScreenRect mapNav = editor.partRect(HudPart.MAP_NAV_HUD);
        ScreenRect raidHud = editor.partRect(HudPart.RAID_HUD);
        ScreenRect raidBanner = editor.partRect(HudPart.RAID_BANNER);
        boolean minimapHidden = minimap == null;
        boolean othersVisible = nonEmpty(target) && nonEmpty(mapNav)
                && nonEmpty(raidHud) && nonEmpty(raidBanner);
        boolean staticRule = !CombatHudLayoutScreen.isPartVisibleInPreview(
                        HudPart.MINIMAP_HUD, HudPart.RAID_HUD, false)
                && CombatHudLayoutScreen.isPartVisibleInPreview(
                        HudPart.MINIMAP_HUD, HudPart.RAID_HUD, true)
                && CombatHudLayoutScreen.isPartVisibleInPreview(
                        HudPart.TARGET_BAR, HudPart.RAID_HUD, false)
                && CombatHudLayoutScreen.isPartVisibleInPreview(
                        HudPart.MAP_NAV_HUD, HudPart.RAID_HUD, false);

        check("cut06a_minimap_only_hidden_in_raid_preview", minimapHidden && staticRule,
                "minimapRect=" + rectStr(minimap) + " staticRule=" + staticRule);
        check("cut06a_other_parts_visible_together", othersVisible,
                "target=" + rectStr(target) + " mapNav=" + rectStr(mapNav)
                        + " raidHud=" + rectStr(raidHud) + " raidBanner=" + rectStr(raidBanner));
        boolean cutOk = minimapHidden && othersVisible && staticRule;

        JsonObject cut = baseCutJson(client, "06a-editor-raid-preview.png", cutOk);
        cut.add("minimapRect", rectJson(minimap));
        cut.add("targetBarRect", rectJson(target));
        cut.add("mapNavRect", rectJson(mapNav));
        cut.add("raidHudRect", rectJson(raidHud));
        cut.add("raidBannerRect", rectJson(raidBanner));
        cut.addProperty("staticPreviewRuleOk", staticRule);
        cutsJson.add("cut06a", cut);

        captureScreenshot(client, "06a-editor-raid-preview.png");
        tickWait = 3;
        enter(Phase.CUT06B_MEASURE);
    }

    private void tickCut06bMeasure(Minecraft client, long now) {
        CombatHudLayoutScreen editor = requireEditor(client);
        if (subStep == 0) {
            Button showAllButton = null;
            for (AbstractWidget widget : Screens.getWidgets(editor)) {
                if (widget instanceof Button button && button.visible && button.active) {
                    String label = button.getMessage().getString();
                    if (label != null && label.startsWith("全表示")) {
                        showAllButton = button;
                        break;
                    }
                }
            }
            boolean buttonInBounds = showAllButton != null
                    && showAllButton.getX() >= 0
                    && showAllButton.getY() >= 0
                    && showAllButton.getX() + showAllButton.getWidth() <= guiWidth(client)
                    && showAllButton.getY() + showAllButton.getHeight() <= guiHeight(client);
            boolean clicked = false;
            if (buttonInBounds) {
                double cx = showAllButton.getX() + showAllButton.getWidth() * 0.5;
                double cy = showAllButton.getY() + showAllButton.getHeight() * 0.5;
                clicked = editor.mouseClicked(
                        new net.minecraft.client.input.MouseButtonEvent(
                                cx, cy, new net.minecraft.client.input.MouseButtonInfo(0, 0)),
                        false);
            }
            cut06bShowAllClicked = clicked && editor.isShowAllPartsPreview();
            cut06bShowAllButtonDetail = "button=" + (showAllButton == null
                    ? "null"
                    : showAllButton.getMessage().getString()
                            + "@" + showAllButton.getX() + "," + showAllButton.getY()
                            + " " + showAllButton.getWidth() + "x" + showAllButton.getHeight())
                    + " inBounds=" + buttonInBounds
                    + " clicked=" + clicked
                    + " showAll=" + editor.isShowAllPartsPreview();
            subStep = 1;
            subTicks = 0;
            tickWait = 1;
            return;
        }
        // Poll (max 30 ticks) until a rendered frame shows all 11 parts with overlaps.
        boolean allRectsPresent = true;
        for (HudPart part : HudPart.values()) {
            if (!nonEmpty(editor.partRect(part))) {
                allRectsPresent = false;
                break;
            }
        }
        boolean ready = editor.isShowAllPartsPreview() && allRectsPresent
                && editor.currentOverlapPairCount() > 0;
        if (!ready && subTicks < 30) {
            subTicks++;
            tickWait = 1;
            return;
        }

        boolean allPresent = editor.isShowAllPartsPreview();
        StringBuilder missing = new StringBuilder();
        for (HudPart part : HudPart.values()) {
            ScreenRect rect = editor.partRect(part);
            if (!nonEmpty(rect)) {
                allPresent = false;
                if (missing.length() > 0) {
                    missing.append(',');
                }
                missing.append(part.name());
            }
        }
        int pairCount = editor.currentOverlapPairCount();
        Map<HudPart, List<HudPart>> overlaps = editor.currentOverlaps();
        boolean warnings = pairCount > 0 && overlaps != null && !overlaps.isEmpty();

        check("cut06b_show_all_button_clicked", cut06bShowAllClicked,
                cut06bShowAllButtonDetail);
        check("cut06b_all_11_parts_visible", allPresent,
                "showAll=" + editor.isShowAllPartsPreview() + " missing=" + missing
                        + " polledTicks=" + subTicks);
        check("cut06b_overlap_warnings_detected", warnings,
                "pairCount=" + pairCount + " overlappedParts=" + (overlaps == null ? -1 : overlaps.size()));
        boolean cutOk = cut06bShowAllClicked && allPresent && warnings;

        JsonObject cut = baseCutJson(client, "06b-editor-showall-warnings.png", cutOk);
        cut.addProperty("showAllPartsPreview", editor.isShowAllPartsPreview());
        cut.addProperty("showAllButtonClicked", cut06bShowAllClicked);
        cut.addProperty("overlapPairCount", pairCount);
        JsonArray overlapped = new JsonArray();
        if (overlaps != null) {
            for (HudPart part : overlaps.keySet()) {
                overlapped.add(part.name());
            }
        }
        cut.add("overlappedParts", overlapped);
        JsonObject partRects = new JsonObject();
        for (HudPart part : HudPart.values()) {
            partRects.add(part.name(), rectJson(editor.partRect(part)));
        }
        cut.add("partRects", partRects);
        cutsJson.add("cut06b", cut);

        captureScreenshot(client, "06b-editor-showall-warnings.png");
        tickWait = 3;
        enter(Phase.FINISH);
    }

    // --- Injections --------------------------------------------------------------------

    private void applyBalance(long balanceMinor) {
        CompanionHudState.get().onStateBytes(new StateS2C(
                        ++moneySeq, 20.0, 10.0, CompanionHudContracts.CURRENCY_ID,
                        balanceMinor, CompanionHudContracts.AMOUNT_CONTRACT_VERSION,
                        CompanionHudContracts.DISPLAY_METADATA_VERSION)
                .encode());
    }

    private void injectDamagePopup() {
        CompanionHudState.get().onNoticeBytes(NoticeS2C.plain("damage_dealt", "B297DMG 123").encode());
    }

    private void pushMarketToasts(int count, long idBase, long now) {
        for (int i = 0; i < count; i++) {
            MarketToast toast = new MarketToast(
                    idBase + i, "NEWS", "市場", "B297ITEM", "PAPER", "INFO",
                    "B297市場ニュース" + (i + 1), "B297詳細", 0, now);
            MarketClientState.get().pushToast(toast, now);
        }
    }

    private void injectOnboarding() {
        OnboardingProtocolCodec.OnboardingSnapshot snap =
                new OnboardingProtocolCodec.OnboardingSnapshot(
                        false, true, false, false, true, true, true, 0, 0, -1);
        OnboardingClientState.get().applySnapshot(snap);
        OnboardingClientController.get().onSnapshot(OnboardingSnapshotBridge.from(snap));
    }

    private void injectPets() {
        PetClientState pet = PetClientState.get();
        pet.setHudLocallyEnabled(true);
        PetHudSnapshot hud = new PetHudSnapshot(true, List.of(
                new PetHudSnapshot.HudPetEntry(
                        "b297pet1", "B297PET1", "WOLF", "BONE", 5, 20.0, 24.0, "FOLLOWING", "DEFENSIVE"),
                new PetHudSnapshot.HudPetEntry(
                        "b297pet2", "B297PET2", "CAT", "COD", 3, 12.0, 18.0, "FOLLOWING", "DEFENSIVE"),
                new PetHudSnapshot.HudPetEntry(
                        "b297pet3", "B297PET3", "FOX", "SWEET_BERRIES", 4, 16.0, 20.0, "FOLLOWING", "DEFENSIVE")));
        pet.onHudBytes(PetProtocolCodec.encodeHudS2C(hud));
    }

    private void injectPetting(Minecraft client) {
        if (client.player == null) {
            return;
        }
        long now = System.currentTimeMillis();
        PetEmoteState.get().setLocalOptimistic(
                client.player.getUUID().toString(), B297_PET_UUID, "WOLF",
                PetEmoteCodec.PHASE_SOFT, 0.5, 0.5, 20_000, false);
        try {
            PetPettingInputController ctrl = PetPettingInputController.get();
            setField(ctrl, "lastGaugeProgress", 0.5d);
            setField(ctrl, "lastGaugePhase", PetEmoteCodec.PHASE_SOFT);
            setField(ctrl, "gaugeVisibleUntilMs", now + 6_000L);
        } catch (Throwable ignored) {
            // The emote-optimistic path still drives the gauge overlay.
        }
    }

    private boolean injectJukeboxSession(Minecraft client, long now) {
        try {
            double px = client.player != null ? client.player.getX() : 0.0;
            double py = client.player != null ? client.player.getY() : 64.0;
            double pz = client.player != null ? client.player.getZ() : 0.0;
            String world = client.level != null
                    ? client.level.dimension().identifier().toString()
                    : "";
            String playerUuid = client.player != null ? client.player.getUUID().toString() : "";
            TrackMeta track = new TrackMeta(
                    "b297track1", "b297audiohash0000000000000001", "",
                    "B297TITLE", "B297ARTIST", 180_000L, "b297src", "opus", "", 0L);
            ClientJukeboxSession session = new ClientJukeboxSession(
                    B297_JUKEBOX_SESSION_ID, "b297inst1", playerUuid, user,
                    SessionMode.BACKPACK, world, px, py, pz, 48.0,
                    track, "", 0L, "", "",
                    now, now, now, 1_000L, true,
                    dev.fugu.jukebox.core.model.DefaultEqProfiles.FLAT, 0L, true,
                    "B297HOST", user, 1L);
            jukeboxSessions().put(B297_JUKEBOX_SESSION_ID, session);
            return true;
        } catch (Throwable t) {
            LOG.warn("B297 jukebox session injection failed: {}", t.getMessage());
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, ClientJukeboxSession> jukeboxSessions() throws ReflectiveOperationException {
        Field field = JukeboxClientState.class.getDeclaredField("sessions");
        field.setAccessible(true);
        return (Map<String, ClientJukeboxSession>) field.get(JukeboxClientMod.state());
    }

    private void removeJukeboxSessionQuietly() {
        try {
            jukeboxSessions().remove(B297_JUKEBOX_SESSION_ID);
        } catch (Throwable ignored) {
            // best effort; process exits right after cleanup
        }
    }

    private CombatStateSnapshot combatSnapshot(
            boolean dummyActive, CombatStateSnapshot.TargetSnapshot target) {
        List<CombatStateSnapshot.SkillSlotState> slots = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            slots.add(new CombatStateSnapshot.SkillSlotState(
                    i, "b297skill" + i, "B297SKILL" + i, false, 1, "COMMON", "FIRE", 0,
                    0L, 0L, false, true));
        }
        DummySnapshot dummy = dummyActive
                ? new DummySnapshot(true, 1234.5, 98765.0, 4321.0, 42, "B297")
                : DummySnapshot.EMPTY;
        return new CombatStateSnapshot(
                2, "TESTJOB", "TESTJOB", "", "COMBAT",
                50, 100, 0, 0L, 0L, 0, 0, 0L, 0L, 0L,
                slots, 0, 0,
                CombatStateSnapshot.CombatStatsSnapshot.EMPTY,
                dummy, "", target, List.of());
    }

    private RaidHudSnapshot raidSnapshot(boolean active) {
        return new RaidHudSnapshot(
                active, 1, "B297", 600, 600, 1, 2, "B297FLOOR", "B297ROOM",
                1000L, 1, 1, 0, "",
                RaidHudSnapshot.EXTRACT_NONE, 0, 0, false, true, "B297RAIDBOSS",
                800.0, 1000.0, 1, false, 0, List.of(), 2, 2, 0, 0, List.of());
    }

    private boolean applyNavTarget(Minecraft client) {
        if (client.player == null || client.level == null) {
            return false;
        }
        String world = client.level.dimension().identifier().toString();
        MapStateCodec.NavEntry nav = new MapStateCodec.NavEntry(
                "PIN", world,
                client.player.getX() + 30.0, client.player.getY(), client.player.getZ(), true);
        MapStateCodec.Frame frame = new MapStateCodec.Frame(
                MapStateCodec.StateOp.NAV_STATE, ++navGen, 0, 0, MapStateCodec.navStatePayload(nav));
        return MapClientState.get().applyStateFrame(frame)
                && MapClientState.get().navigation().isPresent();
    }

    // --- Finish / cleanup ----------------------------------------------------------------

    private void tickFinish(Minecraft client, long now) throws IOException {
        cleanupQuietly(client);
        boolean screenshotsOk = true;
        for (String name : EXPECTED_SCREENSHOTS) {
            if (!hasScreenshot(name)) {
                screenshotsOk = false;
            }
        }
        check("all_screenshots_present", screenshotsOk,
                "expected=" + EXPECTED_SCREENSHOTS.length + " recorded=" + screenshots.size());
        boolean pass = checks.values().stream().allMatch(Boolean::booleanValue) && fuguErrors == 0;
        closeCurrentScreen(client);
        finished = true;
        phase = Phase.DONE;
        writeReport(pass, now);
        writeDoneFlag(client, pass ? "PASS" : "FAIL");
        shutdownClient(client);
    }

    private void cleanupQuietly(Minecraft client) {
        if (activeInstance == this) {
            activeInstance = null;
        }
        try {
            LiveHudLayoutCoordinator.setTestVanillaBossBarCountOverride(null);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            RaidHudState.get().reset();
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            CombatHudState.get().reset();
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            BossRenderClientState.get().clear();
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            CompanionHudState.get().reset();
            CompanionHudState.get().setClientUpdateNotice(origUpdateNotice);
            CompanionHudState.get().setPerformanceDisplayEnabled(origPerfEnabled);
            CompanionHudState.get().setMoneyEnabled(origMoneyEnabled);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            MarketClientState.get().clearToasts();
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            OnboardingClientState.get().reset();
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            PetClientState.get().clear();
            PetClientState.get().setHudLocallyEnabled(origPetHudEnabled);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            PetPettingInputController.get().reset();
        } catch (Throwable ignored) {
            // best effort
        }
        removeJukeboxSessionQuietly();
        try {
            for (HudPart part : HudPart.values()) {
                HudPartConfig orig = origHudConfigs.get(part);
                if (orig != null) {
                    CombatClientSettings.get().setHudLayout(part, orig);
                }
            }
            if (origSkillBarConfig != null) {
                CombatClientSettings.get().setHudLayout(HudPart.SKILL_BAR, origSkillBarConfig);
            }
            CombatClientSettings.get().setJukeboxHudCustomPosition(origJukeboxCustomPosition);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            MapClientSettings.get().setMinimapVisible(origMinimapVisible);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            Window window = client.getWindow();
            if (window != null && initialPhysicalW > 0) {
                if (initialGuiScale > 0) {
                    window.setGuiScale(initialGuiScale);
                }
                window.setWindowed(initialPhysicalW, initialPhysicalH);
            }
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            if (client.gui.screen() instanceof CombatHudLayoutScreen) {
                client.gui.setScreen(null);
            }
        } catch (Throwable ignored) {
            // best effort
        }
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        cleanupQuietly(client);
        closeCurrentScreen(client);
        steps.add(new StepResult(phase.name().toLowerCase(Locale.ROOT), "FAIL", msg));
        failures.add("phase:" + phase.name() + " " + msg);
        try {
            writeReport(false, now);
            writeDoneFlag(client, "FAIL");
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 3;
    }

    // --- Report ---------------------------------------------------------------------------

    private void writeReport(boolean pass, long now) throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("scenario", "ui-overlap-wave2");
        root.addProperty("runId", runId);
        root.addProperty("pass", pass);
        root.addProperty("hardTimeoutMs", HARD_TIMEOUT_MS);
        root.addProperty("startedAt", Instant.ofEpochMilli(startedAtMs).toString());
        root.addProperty("finishedAt", Instant.ofEpochMilli(now).toString());
        root.addProperty("fuguErrors", fuguErrors);
        JsonArray stepsArr = new JsonArray();
        for (StepResult step : steps) {
            JsonObject s = new JsonObject();
            s.addProperty("name", step.name());
            s.addProperty("status", step.status());
            s.addProperty("detail", step.detail());
            stepsArr.add(s);
        }
        root.add("steps", stepsArr);
        JsonArray failuresArr = new JsonArray();
        failures.forEach(failuresArr::add);
        root.add("failures", failuresArr);
        JsonArray shotsArr = new JsonArray();
        for (ScreenshotRecord shot : screenshots) {
            JsonObject s = new JsonObject();
            s.addProperty("name", shot.name());
            s.addProperty("file", shot.file());
            s.addProperty("bytes", shot.bytes());
            shotsArr.add(s);
        }
        root.add("screenshots", shotsArr);
        root.add("cuts", cutsJson);

        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        String json = new GsonBuilder().setPrettyPrinting().create().toJson(root);
        Files.writeString(dir.resolve("report.json"), json, StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report.json to {} (pass={})", dir.resolve("report.json"), pass);
    }

    // --- Helpers -----------------------------------------------------------------------------

    private HudOverlapSolver.SolvedHudLayout solvedNow(Minecraft client) {
        return LiveHudLayoutCoordinator.resolveLive(client, System.currentTimeMillis());
    }

    private static int guiWidth(Minecraft client) {
        Window window = client.getWindow();
        return window != null ? window.getGuiScaledWidth() : -1;
    }

    private static int guiHeight(Minecraft client) {
        Window window = client.getWindow();
        return window != null ? window.getGuiScaledHeight() : -1;
    }

    private JsonObject baseCutJson(Minecraft client, String screenshot, boolean pass) {
        JsonObject cut = new JsonObject();
        cut.addProperty("screenshot", screenshot);
        cut.addProperty("pass", pass);
        cut.addProperty("screenW", guiWidth(client));
        cut.addProperty("screenH", guiHeight(client));
        Window window = client.getWindow();
        cut.addProperty("guiScale", window != null ? window.getGuiScale() : -1);
        cut.addProperty("guiScale640", guiScale640);
        cut.addProperty("fbW", window != null ? window.getWidth() : -1);
        cut.addProperty("fbH", window != null ? window.getHeight() : -1);
        cut.addProperty("windowDetail", windowDetail(client));
        return cut;
    }

    private static boolean nonEmpty(ScreenRect rect) {
        return rect != null && rect.width() > 0 && rect.height() > 0;
    }

    private static int countOverlaps(List<ScreenRect> rects) {
        int count = 0;
        for (int i = 0; i < rects.size(); i++) {
            ScreenRect a = rects.get(i);
            if (!nonEmpty(a)) {
                continue;
            }
            for (int j = i + 1; j < rects.size(); j++) {
                ScreenRect b = rects.get(j);
                if (nonEmpty(b) && a.intersects(b)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static String rectStr(ScreenRect rect) {
        if (rect == null) {
            return "null";
        }
        return rect.x() + "," + rect.y() + "," + rect.width() + "x" + rect.height();
    }

    private static JsonObject rectJson(ScreenRect rect) {
        JsonObject o = new JsonObject();
        if (rect == null) {
            o.addProperty("x", 0);
            o.addProperty("y", 0);
            o.addProperty("width", 0);
            o.addProperty("height", 0);
            o.addProperty("right", 0);
            o.addProperty("bottom", 0);
            return o;
        }
        o.addProperty("x", rect.x());
        o.addProperty("y", rect.y());
        o.addProperty("width", rect.width());
        o.addProperty("height", rect.height());
        o.addProperty("right", rect.right());
        o.addProperty("bottom", rect.bottom());
        return o;
    }

    private static JsonObject rectJson(OnboardingLayoutMath.Rect rect) {
        JsonObject o = new JsonObject();
        if (rect == null) {
            o.addProperty("x", 0);
            o.addProperty("y", 0);
            o.addProperty("width", 0);
            o.addProperty("height", 0);
            o.addProperty("right", 0);
            o.addProperty("bottom", 0);
            return o;
        }
        o.addProperty("x", rect.x());
        o.addProperty("y", rect.y());
        o.addProperty("width", rect.width());
        o.addProperty("height", rect.height());
        o.addProperty("right", rect.right());
        o.addProperty("bottom", rect.bottom());
        return o;
    }

    private static JsonArray rectArray(List<ScreenRect> rects) {
        JsonArray arr = new JsonArray();
        for (ScreenRect rect : rects) {
            arr.add(rectJson(rect));
        }
        return arr;
    }

    private static JsonArray intArray(int[] values) {
        JsonArray arr = new JsonArray();
        if (values != null) {
            for (int v : values) {
                arr.add(v);
            }
        }
        return arr;
    }

    private static List<ScreenRect> toScreenRects(List<MarketLayoutMath.Rect> rects) {
        List<ScreenRect> out = new ArrayList<>();
        if (rects != null) {
            for (MarketLayoutMath.Rect r : rects) {
                if (r != null) {
                    out.add(new ScreenRect(r.x(), r.y(), r.width(), r.height()));
                }
            }
        }
        return out;
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private void recordPass(String name, String detail, long now) {
        steps.add(new StepResult(name, "PASS", detail));
    }

    private void check(String name, boolean ok, String detail) {
        checks.put(name, ok);
        steps.add(new StepResult(name, ok ? "PASS" : "FAIL", detail));
        if (!ok) {
            failures.add(name + ": " + detail);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    private boolean hasScreenshot(String name) {
        for (ScreenshotRecord shot : screenshots) {
            if (shot.name().equals(name) && shot.bytes() > 0) {
                return true;
            }
        }
        return false;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        Path dir = resolveOutDir(client).resolve("screenshots");
        Path outPath = dir.resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(new ScreenshotRecord(fileName, "screenshots/" + fileName, size));
                    } catch (Throwable t) {
                        screenshotError.compareAndSet(null, t);
                    } finally {
                        screenshotInFlight.set(false);
                    }
                });
    }

    private Path resolveOutDir(Minecraft client) {
        if (outDirRaw != null && !outDirRaw.isBlank()) {
            return Path.of(outDirRaw);
        }
        if (client != null && client.gameDirectory != null) {
            return client.gameDirectory.toPath().resolve("bot-report");
        }
        return Path.of("bot-report");
    }

    private void writeDoneFlag(Minecraft client, String status) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("done.flag"),
                "status=" + status + "\nfinishedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ")
                        || label.contains("拒否")
                        || label.contains("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(
                            new net.minecraft.client.input.MouseButtonEvent(
                                    cx, cy, new net.minecraft.client.input.MouseButtonInfo(0, 0)));
                    tickWait = Math.max(tickWait, 2);
                    return true;
                }
            }
        }
        active.onClose();
        if (client.gui.screen() == active) {
            client.gui.setScreen(null);
        }
        tickWait = Math.max(tickWait, 2);
        return true;
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null
                && client.gui != null
                && client.gui.hud != null
                && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void closeCurrentScreen(Minecraft client) {
        if (client == null || client.gui == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            try {
                active.onClose();
            } catch (Throwable ignored) {
                // fall through
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(
                        net.minecraft.network.chat.Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
            // best-effort disconnect
        }
        client.stop();
    }
}
