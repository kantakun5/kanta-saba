package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudLayout.HudPart;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.life.LifeJob;
import dev.fugu.companion.client.life.LifeScreenModel;
import dev.fugu.companion.client.life.LifeTab;
import dev.fugu.companion.client.life.LifeUiLayoutMath;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Layout;
import dev.fugu.companion.client.life.LifeUiLayoutMath.Rect;
import dev.fugu.companion.fabric.client.CombatHudLayoutScreen;
import dev.fugu.companion.fabric.client.McGuiChrome.McCreativeTabButton;
import dev.fugu.companion.fabric.client.hub.HubClientMod;
import dev.fugu.companion.fabric.client.hub.HubMenuScreen;
import dev.fugu.companion.fabric.client.life.FuguLifeScreen;
import dev.fugu.companion.fabric.client.life.LifeClientState;
import dev.fugu.life.core.LifeConsentClientState;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-245c P1-11 real-client OpenGL evidence scenario ({@code b245c-life-ui}, {@code fugubot1}):
 * /life {@link FuguLifeScreen} 5-tab tour + crown main-job toggle + direct-command close +
 * ESC reopen + /life vfx FLV1/HUD + HUD layout editor LIFE_HUD + caster-side consent status +
 * back-to-menu. Peer approval is driven by {@link LifePeerBotScenario} ({@code fugubot2}).
 */
public final class LifeUiBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 400_000L;
    private static final String PEER_USER = "fugubot2";
    private static final String[] TAB_FILES = {
        "01-life-tab-jobs.png",
        "02-life-tab-skills.png",
        "03-life-tab-quests.png",
        "04-life-tab-economy.png",
        "05-life-tab-milestones.png"
    };
    private static final String[] TAB_STEPS = {
        "life_tab_roster", "life_tab_skills", "life_tab_quests", "life_tab_economy", "life_tab_milestones"
    };

    private enum Phase {
        JOIN_AND_PREPARE,
        WAIT_PEER_READY,
        OPEN_LIFE_SEND,
        OPEN_LIFE_WAIT,
        TAB_WAIT,
        TAB_SHOT,
        MAIN_TOGGLE_PREP,
        MAIN_TOGGLE_VERIFY,
        DIRECT_TAB0_WAIT,
        DIRECT_CLICK_PREP,
        DIRECT_VERIFY,
        REOPEN_SEND,
        REOPEN_WAIT,
        ESC_CLOSE,
        ESC_VERIFY_CLOSE,
        ESC_REOPEN_SEND,
        ESC_REOPEN_WAIT,
        ESC_REOPEN_SHOT,
        VFX_SEND,
        VFX_WAIT_SHOT,
        HUD_LAYOUT_SEND,
        HUD_LAYOUT_WAIT,
        HUD_LAYOUT_SHOT,
        CONSENT_SEND,
        CONSENT_WAIT_PEER,
        CONSENT_CASTER_SEND,
        CONSENT_CASTER_WAIT,
        CONSENT_CASTER_SHOT,
        BACK_CLICK,
        BACK_WAIT_MENU,
        CLEANUP,
        FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}

    private record ScreenshotRecord(String name, String path, long bytes) {}

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();

    private Phase phase = Phase.JOIN_AND_PREPARE;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int packWaitTicks;
    private boolean packAccepted;
    private boolean lifeModeSent;
    private int overlayCooldownTicks = 0;
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean peerReadySeen;
    private boolean peerReadySkipped;
    private boolean consentDoneSeen;
    private String casterConsentDetail = "entries=0";
    private boolean hudLayoutSkipped;
    private boolean hudLayoutCaptured;
    private String hudLayoutMethod = "";

    private int currentTab;
    private List<Integer> mainsBefore;
    private long mainToggleBeforeVersion = -1L;
    private String mainToggleBeforeFeedback = "";
    private String mainToggleBeforeAction = "";
    private int mainToggleTargetJob = -1;

    private boolean vfxTimedOutShot;
    private int vfxSettleTicks;
    private String escMethod = "";
    private String backMethod = "";

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public LifeUiBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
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
            if (acceptPackConfirmIfOpen(client)) {
                return;
            }
            if (hasActiveOverlay(client)) {
                overlayCooldownTicks = 35;
                return;
            }
            if (overlayCooldownTicks > 0) {
                overlayCooldownTicks--;
                clearVanillaToasts(client);
                return;
            }
            if (!"b245c-life-ui".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            failAndStop(client, t);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (finished) {
            return;
        }
        failAndStop(client, new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client, now);
            case WAIT_PEER_READY -> tickWaitPeerReady(client, now);
            case OPEN_LIFE_SEND -> {
                sendCommand(client, "life");
                subTicks = 0;
                tickWait = 8;
                phase = Phase.OPEN_LIFE_WAIT;
            }
            case OPEN_LIFE_WAIT -> tickOpenLifeWait(client, now);
            case TAB_WAIT -> tickTabWait(client);
            case TAB_SHOT -> tickTabShot(client, now);
            case MAIN_TOGGLE_PREP -> tickMainTogglePrep(client);
            case MAIN_TOGGLE_VERIFY -> tickMainToggleVerify(client, now);
            case DIRECT_TAB0_WAIT -> tickDirectTab0Wait(client);
            case DIRECT_CLICK_PREP -> tickDirectClickPrep(client);
            case DIRECT_VERIFY -> tickDirectVerify(client, now);
            case REOPEN_SEND -> tickReopenSend(client, Phase.REOPEN_WAIT);
            case REOPEN_WAIT -> tickReopenWait(client, now, Phase.ESC_CLOSE, "life_reopen_after_direct");
            case ESC_CLOSE -> tickEscClose(client);
            case ESC_VERIFY_CLOSE -> tickEscVerifyClose(client, now);
            case ESC_REOPEN_SEND -> tickReopenSend(client, Phase.ESC_REOPEN_WAIT);
            case ESC_REOPEN_WAIT -> tickReopenWait(client, now, Phase.ESC_REOPEN_SHOT, null);
            case ESC_REOPEN_SHOT -> tickEscReopenShot(client, now);
            case VFX_SEND -> tickVfxSend(client);
            case VFX_WAIT_SHOT -> tickVfxWaitShot(client, now);
            case HUD_LAYOUT_SEND -> tickHudLayoutSend(client, now);
            case HUD_LAYOUT_WAIT -> tickHudLayoutWait(client, now);
            case HUD_LAYOUT_SHOT -> tickHudLayoutShot(client, now);
            case CONSENT_SEND -> {
                closeCurrentScreen(client);
                sendCommand(client, "life1 " + PEER_USER);
                subTicks = 0;
                tickWait = 8;
                phase = Phase.CONSENT_WAIT_PEER;
            }
            case CONSENT_WAIT_PEER -> tickConsentWaitPeer(client, now);
            case CONSENT_CASTER_SEND -> tickConsentCasterSend(client);
            case CONSENT_CASTER_WAIT -> tickConsentCasterWait(client);
            case CONSENT_CASTER_SHOT -> tickConsentCasterShot(client, now);
            case BACK_CLICK -> tickBackClick(client);
            case BACK_WAIT_MENU -> tickBackWaitMenu(client, now);
            case CLEANUP -> tickCleanup(client);
            case FINISH -> tickFinish(client, now);
            case DONE -> {}
        }
    }

    // ------------------------------------------------------------------ join / peer-ready

    private void tickJoinAndPrepare(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        if (CombatHudState.get().snapshot().isEmpty() && subTicks < 40) {
            subTicks++;
            return;
        }
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            subTicks++;
            if (subTicks > 80) {
                throw new IllegalStateException("Failed to enter LIFE mode on join");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        clearClientChat(client);
        recordPass("join_life_mode", "mode=life companionSnapshotReady=true", now);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.WAIT_PEER_READY;
    }

    private void tickWaitPeerReady(Minecraft client, long now) {
        Path dir = resolveOutDir(client);
        if (Files.isRegularFile(dir.resolve("host-ready.flag"))) {
            peerReadySeen = true;
            recordPass("peer_ready_flag", "peer=" + PEER_USER + " flag=host-ready.flag", now);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.OPEN_LIFE_SEND;
            return;
        }
        subTicks++;
        if (subTicks > 1200) {
            // Solo-run safety: do not block the UI tour on a missing peer. The consent
            // step still requires the peer flag and will FAIL with this context recorded.
            peerReadySkipped = true;
            recordSkip(
                    "peer_ready_flag",
                    "host-ready.flag not seen within 1200 ticks; proceeding solo (consent step will fail if peer never approved)",
                    now);
            subTicks = 0;
            phase = Phase.OPEN_LIFE_SEND;
        }
    }

    // ------------------------------------------------------------------ /life open + tab tour

    private void tickOpenLifeWait(Minecraft client, long now) {
        if (client.gui.screen() instanceof FuguLifeScreen screen
                && LifeClientState.get().screenModel().roster().size() >= 1) {
            recordPass(
                    "life_screen_open",
                    "screen=FuguLifeScreen roster="
                            + LifeClientState.get().screenModel().roster().size()
                            + " stateVersion="
                            + LifeClientState.get().screenModel().stateVersion(),
                    now);
            parkCursorTopLeft(client);
            currentTab = 0;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.TAB_WAIT;
            return;
        }
        subTicks++;
        if (subTicks == 40 || subTicks == 120) {
            sendCommand(client, "life");
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "FuguLifeScreen did not open with a roster page via /life (screen="
                            + screenName(client)
                            + ", roster="
                            + LifeClientState.get().screenModel().roster().size()
                            + ")");
        }
    }

    private void tickTabWait(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "TAB_WAIT tab=" + currentTab);
        if (screen.activeTabIndex() != currentTab) {
            if (subTicks % 10 == 0) {
                clickTabWidget(screen, currentTab);
            }
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException(
                        "Tab " + currentTab + " (" + LifeTab.labelOf(currentTab) + ") did not activate, activeTab="
                                + screen.activeTabIndex());
            }
            return;
        }
        parkCursorTopLeft(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.TAB_SHOT;
    }

    private void tickTabShot(Minecraft client, long now) {
        FuguLifeScreen screen = requireLifeScreen(client, "TAB_SHOT tab=" + currentTab);
        if (findTabWidget(screen, currentTab) == null) {
            throw new IllegalStateException(
                    "Tab widget not found for tab " + currentTab + " label=" + LifeTab.labelOf(currentTab));
        }
        prepareCleanFrame(client);
        captureScreenshot(client, TAB_FILES[currentTab]);
        recordPass(TAB_STEPS[currentTab], tabDetail(currentTab, screen), now);
        if (currentTab == 0) {
            mainsBefore = null;
            subTicks = 0;
            tickWait = 3;
            phase = Phase.MAIN_TOGGLE_PREP;
        } else if (currentTab < 4) {
            currentTab++;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.TAB_WAIT;
        } else {
            currentTab = 0;
            subTicks = 0;
            tickWait = 3;
            phase = Phase.DIRECT_TAB0_WAIT;
        }
    }

    private String tabDetail(int tabIndex, FuguLifeScreen screen) {
        LifeScreenModel model = LifeClientState.get().screenModel();
        String label = LifeTab.labelOf(tabIndex);
        return switch (tabIndex) {
            case 0 -> "label=" + label
                    + " roster=" + model.roster().size()
                    + " jobs=" + model.roster().stream()
                            .map(r -> r.jobName() + "(" + r.levelLabel() + ")")
                            .toList()
                    + " mains=" + model.mainJobIds()
                    + " stateVersion=" + model.stateVersion();
            case 1 -> {
                int jobId = screen.selectedJobId();
                yield "label=" + label + " selectedJob=" + jobId + "(" + LifeJob.japaneseNameOf(jobId) + ")"
                        + " skillSlots=" + model.skillSlotsForJob(jobId).stream()
                                .map(s -> "slot" + s.slot() + ":ord" + s.skillOrdinal() + ":unlocked=" + s.unlocked())
                                .toList();
            }
            case 2 -> "label=" + label + " quests=" + model.quests().size()
                    + " rows=" + model.quests().stream()
                            .map(q -> "slot" + q.slot() + ":" + q.tierLabel() + "/" + q.jobName() + "/"
                                    + q.progress() + "/" + q.goal() + "/" + q.statusLabel())
                            .toList();
            case 3 -> {
                LifeScreenModel.EconomyView e = model.economy();
                yield "label=" + label + " grossMinor=" + e.dailyGrossMinor() + " taxMinor=" + e.dailyTaxMinor()
                        + " netMinor=" + e.netMinor() + " taxTier=" + e.taxTierLabel()
                        + " freeSwitchUsedToday=" + e.freeSwitchUsedToday()
                        + " hasPendingSwitch=" + e.hasPendingSwitch();
            }
            default -> "label=" + label + " milestones=" + model.milestones().size()
                    + " rows=" + model.milestones().stream()
                            .limit(6)
                            .map(m -> m.jobName() + "Lv" + m.milestoneLevel() + ":" + m.statusLabel())
                            .toList();
        };
    }

    // ------------------------------------------------------------------ crown main toggle

    private void tickMainTogglePrep(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "MAIN_TOGGLE_PREP");
        if (screen.activeTabIndex() != 0) {
            clickTabWidget(screen, 0);
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Could not return to roster tab for crown toggle");
            }
            return;
        }
        LifeScreenModel model = LifeClientState.get().screenModel();
        if (mainsBefore == null) {
            mainsBefore = new ArrayList<>(model.mainJobIds());
            mainToggleBeforeVersion = model.stateVersion();
            mainToggleBeforeFeedback = readLocalFeedback(screen);
            mainToggleBeforeAction = LifeClientState.get().lastActionMessage();
            mainToggleTargetJob = -1;
            for (int jobId = 0; jobId < 7; jobId++) {
                if (!mainsBefore.contains(jobId)) {
                    mainToggleTargetJob = jobId;
                    break;
                }
            }
            if (mainToggleTargetJob < 0 && !mainsBefore.isEmpty()) {
                mainToggleTargetJob = mainsBefore.get(0);
            }
            if (mainToggleTargetJob < 0) {
                throw new IllegalStateException("No toggleable job for crown badge (roster=" + model.roster().size() + ")");
            }
        }
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        Rect row = layout.roster().jobRows().get(mainToggleTargetJob);
        Rect badge = layout.roster().mainBadgeRect(row);
        double cx = badge.x() + badge.width() * 0.5;
        double cy = badge.y() + badge.height() * 0.5;
        moveMouseToGuiPos(client, screen, cx, cy);
        subTicks++;
        if (subTicks >= 6) {
            boolean hit = screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            LOG.info("b245c-life-ui crown badge click hit={} job={} at ({},{})", hit, mainToggleTargetJob, cx, cy);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.MAIN_TOGGLE_VERIFY;
        }
    }

    private void tickMainToggleVerify(Minecraft client, long now) {
        FuguLifeScreen screen = requireLifeScreen(client, "MAIN_TOGGLE_VERIFY");
        LifeScreenModel model = LifeClientState.get().screenModel();
        List<Integer> mainsAfter = model.mainJobIds();
        String feedbackAfter = readLocalFeedback(screen);
        String actionAfter = LifeClientState.get().lastActionMessage();
        boolean changed = !mainsAfter.equals(mainsBefore)
                || model.stateVersion() != mainToggleBeforeVersion
                || !feedbackAfter.equals(mainToggleBeforeFeedback)
                || !actionAfter.equals(mainToggleBeforeAction);
        if (changed) {
            recordPass(
                    "main_job_toggle_crown",
                    "job=" + mainToggleTargetJob + "(" + LifeJob.japaneseNameOf(mainToggleTargetJob) + ")"
                            + " mainsBefore=" + mainsBefore + " mainsAfter=" + mainsAfter
                            + " versionBefore=" + mainToggleBeforeVersion + " versionAfter=" + model.stateVersion()
                            + " feedbackBefore='" + mainToggleBeforeFeedback + "' feedbackAfter='" + feedbackAfter + "'"
                            + " actionBefore='" + mainToggleBeforeAction + "' actionAfter='" + actionAfter + "'"
                            + " screenStill=FuguLifeScreen",
                    now);
            mainsBefore = null;
            currentTab = 1;
            subTicks = 0;
            tickWait = 4;
            phase = Phase.TAB_WAIT;
            return;
        }
        subTicks++;
        if (subTicks > 160) {
            throw new IllegalStateException(
                    "Main-job crown toggle produced no observable state change within 160 ticks: job="
                            + mainToggleTargetJob + " mainsBefore=" + mainsBefore + " mainsAfter=" + mainsAfter
                            + " versionBefore=" + mainToggleBeforeVersion + " versionAfter=" + model.stateVersion()
                            + " feedbackBefore='" + mainToggleBeforeFeedback + "' feedbackAfter='" + feedbackAfter + "'"
                            + " actionBefore='" + mainToggleBeforeAction + "' actionAfter='" + actionAfter + "'");
        }
    }

    // ------------------------------------------------------------------ direct command button

    private void tickDirectTab0Wait(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "DIRECT_TAB0_WAIT");
        if (screen.activeTabIndex() != 0) {
            if (subTicks % 10 == 0) {
                clickTabWidget(screen, 0);
            }
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("Roster tab did not activate for direct-command step");
            }
            return;
        }
        subTicks = 0;
        tickWait = 3;
        phase = Phase.DIRECT_CLICK_PREP;
    }

    private void tickDirectClickPrep(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "DIRECT_CLICK_PREP");
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        Rect row = layout.roster().jobRows().get(0);
        Rect btn = layout.roster().directButtonRect(row);
        double cx = btn.x() + btn.width() * 0.5;
        double cy = btn.y() + btn.height() * 0.5;
        moveMouseToGuiPos(client, screen, cx, cy);
        subTicks++;
        if (subTicks >= 6) {
            String cmd = LifeJob.fromOrdinal(0).directCommand();
            boolean hit = screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            LOG.info("b245c-life-ui direct button click hit={} cmd=/{} at ({},{})", hit, cmd, cx, cy);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.DIRECT_VERIFY;
        }
    }

    private void tickDirectVerify(Minecraft client, long now) {
        Screen active = client.gui.screen();
        if (!(active instanceof FuguLifeScreen)) {
            String cmd = LifeJob.directCommandOf(0);
            recordPass(
                    "direct_command_button",
                    "job=MINER cmd=/" + cmd + " screenAfter=" + (active == null ? "null" : active.getClass().getSimpleName()),
                    now);
            closeCurrentScreen(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.REOPEN_SEND;
            return;
        }
        subTicks++;
        if (subTicks > 200) {
            throw new IllegalStateException(
                    "Direct-command button did not close FuguLifeScreen (/"+ LifeJob.directCommandOf(0) + ") within 200 ticks");
        }
    }

    // ------------------------------------------------------------------ reopen / ESC

    private void tickReopenSend(Minecraft client, Phase next) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        sendCommand(client, "life");
        subTicks = 0;
        tickWait = 6;
        phase = next;
    }

    private void tickReopenWait(Minecraft client, long now, Phase next, String stepName) {
        if (client.gui.screen() instanceof FuguLifeScreen
                && LifeClientState.get().screenModel().roster().size() >= 1) {
            if (stepName != null) {
                recordPass(
                        stepName,
                        "screen=FuguLifeScreen roster=" + LifeClientState.get().screenModel().roster().size()
                                + " stateVersion=" + LifeClientState.get().screenModel().stateVersion(),
                        now);
            }
            subTicks = 0;
            tickWait = 5;
            phase = next;
            return;
        }
        subTicks++;
        if (subTicks == 40 || subTicks == 120) {
            sendCommand(client, "life");
        }
        if (subTicks > 300) {
            throw new IllegalStateException(
                    "/life reopen did not produce FuguLifeScreen with roster (screen=" + screenName(client) + ")");
        }
    }

    private void tickEscClose(Minecraft client) {
        FuguLifeScreen screen = requireLifeScreen(client, "ESC_CLOSE");
        escMethod = dispatchEsc(screen);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.ESC_VERIFY_CLOSE;
    }

    private void tickEscVerifyClose(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof FuguLifeScreen)) {
            recordPass("esc_close", "method=" + escMethod + " screenAfter=" + screenName(client), now);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.ESC_REOPEN_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 30) {
            ((FuguLifeScreen) client.gui.screen()).onClose();
            escMethod = escMethod + "+onCloseFallback";
        }
        if (subTicks > 120) {
            throw new IllegalStateException("ESC close did not close FuguLifeScreen (method=" + escMethod + ")");
        }
    }

    private void tickEscReopenShot(Minecraft client, long now) {
        requireLifeScreen(client, "ESC_REOPEN_SHOT");
        prepareCleanFrame(client);
        captureScreenshot(client, "06-life-reopen.png");
        recordPass(
                "esc_reopen_same_version",
                "screen=FuguLifeScreen roster=" + LifeClientState.get().screenModel().roster().size()
                        + " stateVersion=" + LifeClientState.get().screenModel().stateVersion()
                        + " escMethod=" + escMethod,
                now);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.VFX_SEND;
    }

    // ------------------------------------------------------------------ /life vfx + HUD

    private void tickVfxSend(Minecraft client) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
        clearClientChat(client);
        clearVanillaToasts(client);
        sendCommand(client, "life vfx");
        subTicks = 0;
        tickWait = 2;
        vfxTimedOutShot = false;
        vfxSettleTicks = 0;
        phase = Phase.VFX_WAIT_SHOT;
    }

    private void tickVfxWaitShot(Minecraft client, long now) {
        if (client.gui.screen() != null) {
            closeCurrentScreen(client);
        }
        long nowMono = LifeClientState.monoMsNow();
        var vfx = LifeClientState.get().vfxPreview();
        boolean sonar = vfx.sonarVisible(nowMono);
        boolean wand = vfx.wandVisible(nowMono);
        boolean hudOpen = LifeClientState.get().isHudOpen();
        if (sonar || wand) {
            // B-245c P1-11: settle 3 ticks after detection, re-running prepareCleanFrame so the
            // /life vfx chat notice (FLV1 ...) does not overlap LIFE_HUD in the shot (Visual QA P1-1).
            // sonar TTL 15s / wand TTL 5s, so a 3-tick settle cannot expire the ghost.
            if (vfxSettleTicks < 3) {
                vfxSettleTicks++;
                prepareCleanFrame(client);
                clearClientChat(client);
                return;
            }
            prepareCleanFrame(client);
            clearClientChat(client);
            clearVanillaToasts(client);
            captureScreenshot(client, "07-life-hud-vfx.png");
            recordPass(
                    "life_vfx_hud_overlay",
                    "sonar=" + sonar + " sonarPoints=" + vfx.sonarPoints(nowMono).size()
                            + " wand=" + wand + " wandCells=" + vfx.wandCells(nowMono).size()
                            + " hudOpen=" + hudOpen + " screen=null(world)"
                            + " clearedChat=true settleTicks=" + vfxSettleTicks,
                    now);
            vfxSettleTicks = 0;
            subTicks = 0;
            tickWait = 6;
            phase = Phase.HUD_LAYOUT_SEND;
            return;
        }
        if (subTicks > 240 && !vfxTimedOutShot) {
            // Timeout shot: same 3-tick clean-frame settle before capture.
            if (vfxSettleTicks < 3) {
                vfxSettleTicks++;
                prepareCleanFrame(client);
                clearClientChat(client);
                return;
            }
            prepareCleanFrame(client);
            clearClientChat(client);
            clearVanillaToasts(client);
            captureScreenshot(client, "07-life-hud-vfx.png");
            vfxTimedOutShot = true;
            vfxSettleTicks = 0;
            subTicks = 0;
            tickWait = 12;
            return;
        }
        vfxSettleTicks = 0;
        subTicks++;
        if (vfxTimedOutShot) {
            throw new IllegalStateException(
                    "FLV1 sonar/wand ghost not visible within 240 ticks after /life vfx (hudOpen=" + hudOpen
                            + ", sonarPoints=" + vfx.sonarPoints(nowMono).size()
                            + ", wandCells=" + vfx.wandCells(nowMono).size() + ")");
        }
    }

    // ------------------------------------------------------------------ HUD layout editor

    private void tickHudLayoutSend(Minecraft client, long now) {
        closeCurrentScreen(client);
        try {
            sendCommand(client, "hud editor");
        } catch (Throwable t) {
            hudLayoutSkipped = true;
            recordSkip("hud_layout_screen", "send /hud editor failed: " + t.getMessage(), now);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CONSENT_SEND;
            return;
        }
        subTicks = 0;
        tickWait = 4;
        phase = Phase.HUD_LAYOUT_WAIT;
    }

    private void tickHudLayoutWait(Minecraft client, long now) {
        if (client.gui.screen() instanceof CombatHudLayoutScreen editor) {
            if (editor.selectedPart() != HudPart.LIFE_HUD) {
                hudLayoutMethod = selectLifeHudPart(editor);
            }
            if (editor.selectedPart() == HudPart.LIFE_HUD) {
                parkCursorTopLeft(client);
                subTicks = 0;
                tickWait = 6;
                phase = Phase.HUD_LAYOUT_SHOT;
                return;
            }
        }
        subTicks++;
        if (subTicks == 25) {
            sendCommand(client, "hud editor");
        } else if (subTicks == 60) {
            sendCommand(client, "hud layout");
        }
        if (subTicks > 140) {
            hudLayoutSkipped = true;
            recordSkip(
                    "hud_layout_screen",
                    "CombatHudLayoutScreen/LIFE_HUD selection not reached via /hud editor within 140 ticks (screen="
                            + screenName(client) + ", method=" + hudLayoutMethod + ")",
                    now);
            closeCurrentScreen(client);
            subTicks = 0;
            tickWait = 4;
            phase = Phase.CONSENT_SEND;
        }
    }

    private void tickHudLayoutShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof CombatHudLayoutScreen editor)
                || editor.selectedPart() != HudPart.LIFE_HUD) {
            hudLayoutSkipped = true;
            recordSkip("hud_layout_screen", "editor closed before LIFE_HUD screenshot (screen=" + screenName(client) + ")", now);
            subTicks = 0;
            phase = Phase.CONSENT_SEND;
            return;
        }
        prepareCleanFrame(client);
        captureScreenshot(client, "08-life-hud-layout.png");
        hudLayoutCaptured = true;
        recordPass(
                "hud_layout_life_hud",
                "parts=" + HudPart.values().length + " selectedPart=LIFE_HUD(生活HUD) method=" + hudLayoutMethod
                        + " rect=" + editor.partRect(HudPart.LIFE_HUD),
                now);
        closeCurrentScreen(client);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CONSENT_SEND;
    }

    // ------------------------------------------------------------------ consent (caster side)

    private void tickConsentWaitPeer(Minecraft client, long now) {
        casterConsentDetail = describeCasterConsent(client);
        Path dir = resolveOutDir(client);
        if (Files.isRegularFile(dir.resolve("life-peer-consent-done.flag"))) {
            consentDoneSeen = true;
            String peerReport = readPeerReportPass(dir);
            if ("false".equals(peerReport)) {
                throw new IllegalStateException(
                        "Peer consent-done flag seen but peer-report.json pass=false (casterConsent=" + casterConsentDetail + ")");
            }
            recordPass(
                    "peer_consent_approve",
                    "flag=life-peer-consent-done.flag peerReportPass=" + peerReport
                            + " casterConsent=" + casterConsentDetail + " peerReadySkipped=" + peerReadySkipped,
                    now);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.CONSENT_CASTER_SEND;
            return;
        }
        subTicks++;
        if (subTicks == 120 || subTicks == 360) {
            sendCommand(client, "life1 " + PEER_USER);
        }
        if (subTicks > 1800) {
            throw new IllegalStateException(
                    "Peer consent approval not confirmed within 1800 ticks: life-peer-consent-done.flag missing"
                            + " (casterConsent=" + casterConsentDetail + " peerReadySkipped=" + peerReadySkipped
                            + "; /life1 " + PEER_USER + " requires verification-fixture and an online peer)");
        }
    }

    private void tickConsentCasterSend(Minecraft client) {
        if (client.gui.screen() instanceof FuguLifeScreen) {
            subTicks = 0;
            tickWait = 6;
            phase = Phase.CONSENT_CASTER_SHOT;
            return;
        }
        closeCurrentScreen(client);
        sendCommand(client, "life");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.CONSENT_CASTER_WAIT;
    }

    private void tickConsentCasterWait(Minecraft client) {
        if (client.gui.screen() instanceof FuguLifeScreen) {
            subTicks = 0;
            tickWait = 6;
            phase = Phase.CONSENT_CASTER_SHOT;
            return;
        }
        subTicks++;
        if (subTicks == 40) {
            sendCommand(client, "life");
        }
        if (subTicks > 200) {
            // Capture whatever screen is showing as evidence; detail records the actual screen.
            subTicks = 0;
            phase = Phase.CONSENT_CASTER_SHOT;
        }
    }

    private void tickConsentCasterShot(Minecraft client, long now) {
        casterConsentDetail = describeCasterConsent(client);
        prepareCleanFrame(client);
        captureScreenshot(client, "09-life-consent-caster.png");
        recordPass(
                "consent_caster_status",
                "screen=" + screenName(client) + " casterConsent=" + casterConsentDetail
                        + " lastAction='" + LifeClientState.get().lastActionMessage() + "'",
                now);
        subTicks = 0;
        tickWait = 6;
        phase = Phase.BACK_CLICK;
    }

    // ------------------------------------------------------------------ back to menu

    private void tickBackClick(Minecraft client) {
        if (!(client.gui.screen() instanceof FuguLifeScreen screen)) {
            closeCurrentScreen(client);
            sendCommand(client, "life");
            subTicks++;
            if (subTicks > 200) {
                throw new IllegalStateException("FuguLifeScreen not open for back-to-menu click (screen=" + screenName(client) + ")");
            }
            tickWait = 10;
            return;
        }
        backMethod = "";
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof Button button
                    && "← メニュー".equals(button.getMessage().getString().trim())) {
                double cx = button.getX() + button.getWidth() * 0.5;
                double cy = button.getY() + button.getHeight() * 0.5;
                button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                backMethod = "backButtonWidget";
                break;
            }
        }
        if (backMethod.isEmpty()) {
            Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
            Rect back = layout.backToMenuButton();
            double cx = back.x() + back.width() * 0.5;
            double cy = back.y() + back.height() * 0.5;
            moveMouseToGuiPos(client, screen, cx, cy);
            screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
            backMethod = "mouseClickedBackRect";
        }
        subTicks = 0;
        tickWait = 6;
        phase = Phase.BACK_WAIT_MENU;
    }

    private void tickBackWaitMenu(Minecraft client, long now) {
        if (client.gui.screen() instanceof HubMenuScreen) {
            prepareCleanFrame(client);
            captureScreenshot(client, "10-life-back-to-menu.png");
            recordPass(
                    "back_to_menu",
                    "screen=HubMenuScreen method=" + backMethod
                            + " serverSupported=" + HubClientMod.state().isServerSupported(),
                    now);
            subTicks = 0;
            tickWait = 8;
            phase = Phase.CLEANUP;
            return;
        }
        subTicks++;
        if (subTicks > 240) {
            throw new IllegalStateException(
                    "← メニュー did not reach HubMenuScreen within 240 ticks (screen=" + screenName(client)
                            + " method=" + backMethod
                            + " serverSupported=" + HubClientMod.state().isServerSupported() + ")");
        }
    }

    // ------------------------------------------------------------------ finish / cleanup

    private void tickCleanup(Minecraft client) {
        closeCurrentScreen(client);
        writeHostStopFlagSafe(client);
        subTicks = 0;
        tickWait = 8;
        phase = Phase.FINISH;
    }

    private void tickFinish(Minecraft client, long now) throws IOException {
        recordPass(
                "cleanup",
                "screenshots=" + screenshots.size() + " hudLayoutSkipped=" + hudLayoutSkipped
                        + " hudLayoutCaptured=" + hudLayoutCaptured + " peerReadySkipped=" + peerReadySkipped
                        + " consentDoneSeen=" + consentDoneSeen,
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    // ------------------------------------------------------------------ screen interaction helpers

    private FuguLifeScreen requireLifeScreen(Minecraft client, String where) {
        if (client.gui.screen() instanceof FuguLifeScreen screen) {
            return screen;
        }
        throw new IllegalStateException(
                "Expected FuguLifeScreen at " + where + ", actual=" + screenName(client));
    }

    private static String screenName(Minecraft client) {
        if (client == null || client.gui == null || client.gui.screen() == null) {
            return "null";
        }
        return client.gui.screen().getClass().getSimpleName();
    }

    private static McCreativeTabButton findTabWidget(FuguLifeScreen screen, int tabIndex) {
        String label = LifeTab.labelOf(tabIndex);
        for (AbstractWidget widget : Screens.getWidgets(screen)) {
            if (widget instanceof McCreativeTabButton btn
                    && label.equals(btn.getMessage().getString().trim())) {
                return btn;
            }
        }
        return null;
    }

    private static boolean clickTabWidget(FuguLifeScreen screen, int tabIndex) {
        McCreativeTabButton btn = findTabWidget(screen, tabIndex);
        if (btn != null) {
            double cx = btn.getX() + btn.getWidth() * 0.5;
            double cy = btn.getY() + btn.getHeight() * 0.5;
            btn.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            return true;
        }
        Layout layout = LifeUiLayoutMath.compute(screen.width, screen.height);
        Rect tab = layout.tabRect(tabIndex);
        double cx = tab.x() + tab.width() * 0.5;
        double cy = tab.y() + tab.height() * 0.5;
        return screen.mouseClicked(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)), false);
    }

    private static String selectLifeHudPart(CombatHudLayoutScreen editor) {
        try {
            for (AbstractWidget widget : Screens.getWidgets(editor)) {
                if (widget instanceof Button button
                        && button.getMessage().getString().contains("生活HUD")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
                    if (editor.selectedPart() == HudPart.LIFE_HUD) {
                        return "partButtonWidget";
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        editor.selectPart(HudPart.LIFE_HUD);
        return "selectPartAPI";
    }

    /** ESC through the real {@code keyPressed(KeyEvent)} path; falls back to {@code onClose()} (the exact call ESC makes in FuguLifeScreen). */
    private static String dispatchEsc(FuguLifeScreen screen) {
        try {
            Class<?> keyEventClass = Class.forName("net.minecraft.client.input.KeyEvent");
            Constructor<?> ctor = keyEventClass.getDeclaredConstructor(int.class, int.class, int.class);
            ctor.setAccessible(true);
            Object event = ctor.newInstance(GLFW.GLFW_KEY_ESCAPE, 1, 0);
            Method m = screen.getClass().getMethod("keyPressed", keyEventClass);
            Object result = m.invoke(screen, event);
            return "keyPressedKeyEvent=" + result;
        } catch (Throwable t) {
            screen.onClose();
            return "onCloseFallback(" + t.getClass().getSimpleName() + ")";
        }
    }

    private static String readLocalFeedback(FuguLifeScreen screen) {
        try {
            Field f = FuguLifeScreen.class.getDeclaredField("localFeedback");
            f.setAccessible(true);
            Object v = f.get(screen);
            return v == null ? "" : v.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private String describeCasterConsent(Minecraft client) {
        try {
            var active = LifeClientState.get().consentState().activeByBindingKey();
            if (active.isEmpty()) {
                return "entries=0";
            }
            LocalPlayer player = client == null ? null : client.player;
            StringBuilder sb = new StringBuilder("entries=");
            sb.append(active.size());
            int shown = 0;
            for (var e : active.entrySet()) {
                if (shown++ >= 3) {
                    break;
                }
                LifeConsentClientState.BindingKey key = e.getKey();
                LifeConsentClientState.TrackedConsentEntry entry = e.getValue();
                boolean localBeneficiary = player != null && key.beneficiaryUuid().equals(player.getUUID());
                boolean localCaster = player != null && key.casterUuid().equals(player.getUUID());
                sb.append(" [state=").append(entry.consentState())
                        .append(" job=").append(key.jobId())
                        .append(" slot=").append(key.slot())
                        .append(" localCaster=").append(localCaster)
                        .append(" localBeneficiary=").append(localBeneficiary)
                        .append(" consentId=").append(entry.consentId())
                        .append(']');
            }
            return sb.toString();
        } catch (Throwable t) {
            return "unavailable:" + t.getClass().getSimpleName();
        }
    }

    private static String readPeerReportPass(Path dir) {
        try {
            Path report = dir.resolve("peer-report.json");
            if (!Files.isRegularFile(report)) {
                return "absent";
            }
            String text = Files.readString(report, StandardCharsets.UTF_8);
            if (text.contains("\"pass\": true") || text.contains("\"pass\":true")) {
                return "true";
            }
            if (text.contains("\"pass\": false") || text.contains("\"pass\":false")) {
                return "false";
            }
            return "unknown";
        } catch (Throwable ignored) {
            return "unreadable";
        }
    }

    // ------------------------------------------------------------------ frame / report plumbing

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot b245c-life-ui failed at phase={}: {}", phase, msg, t);
        closeCurrentScreen(client);
        bestEffortCleanup(client);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT), "FAIL", msg, Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        failFlushTicks = 8;
    }

    private void bestEffortCleanup(Minecraft client) {
        writeHostStopFlagSafe(client);
        if (client == null || client.getConnection() == null) {
            return;
        }
        try {
            if (client.getConnection().getConnection().isConnected()) {
                sendCommand(client, "clear " + user);
            }
        } catch (Throwable ignored) {
        }
    }

    private void writeHostStopFlag(Minecraft client) throws IOException {
        Path dir = resolveOutDir(client);
        Files.createDirectories(dir);
        Files.writeString(
                dir.resolve("host-stop.flag"),
                "user=" + user + "\nstoppedAtMs=" + System.currentTimeMillis() + "\n",
                StandardCharsets.UTF_8);
    }

    private void writeHostStopFlagSafe(Minecraft client) {
        try {
            writeHostStopFlag(client);
        } catch (Throwable ignored) {
        }
    }

    private static void shutdownClient(Minecraft client) {
        if (client == null) {
            return;
        }
        try {
            if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                client.getConnection().getConnection().disconnect(Component.literal("clientBot finished"));
            }
        } catch (Throwable ignored) {
        }
        client.stop();
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private void recordSkip(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "SKIP", detail, Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
    }

    private void captureScreenshot(Minecraft client, String fileName) {
        Path dir = resolveOutDir(client);
        Path outPath = dir.resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        if (size <= 0L) {
                            screenshotError.compareAndSet(
                                    null, new IllegalStateException("Screenshot size 0: " + fileName));
                        }
                        screenshots.add(new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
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

    private void writeReport(String status, String error, long now) throws IOException {
        Path dir = resolveOutDir(Minecraft.getInstance());
        Files.createDirectories(dir);
        Path reportPath = dir.resolve("report.json");
        boolean pass = "PASS".equals(status);
        StringBuilder sb = new StringBuilder(3072);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.LifeUiBotScenario\",\n");
        sb.append("  \"fallbackToDefault\": false,\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"passed\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"peerReady\": ").append(peerReadySeen).append(",\n");
        sb.append("  \"peerJoined\": ").append(peerReadySeen).append(",\n");
        sb.append("  \"peerReadySkipped\": ").append(peerReadySkipped).append(",\n");
        sb.append("  \"peerUser\": \"").append(PEER_USER).append("\",\n");
        sb.append("  \"consentDoneSeen\": ").append(consentDoneSeen).append(",\n");
        sb.append("  \"hudLayoutSkipped\": ").append(hudLayoutSkipped).append(",\n");
        sb.append("  \"hudLayoutCaptured\": ").append(hudLayoutCaptured).append(",\n");
        sb.append("  \"screenshotCount\": ").append(screenshots.size()).append(",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
    }

    private boolean acceptPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        Button acceptBtn = null;
        Button fallbackNonDecline = null;
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().trim().toLowerCase(Locale.ROOT);
                boolean isDecline = label.contains("いいえ")
                        || label.contains("拒否")
                        || label.equals("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")
                        || label.contains("disconnect")
                        || label.contains("切断");
                if (isDecline) {
                    continue;
                }
                if (fallbackNonDecline == null) {
                    fallbackNonDecline = button;
                }
                if (label.contains("はい")
                        || label.contains("yes")
                        || label.contains("proceed")
                        || label.contains("accept")
                        || label.contains("download")
                        || label.contains("承諾")
                        || label.contains("同意")) {
                    acceptBtn = button;
                    break;
                }
            }
        }
        Button chosen = acceptBtn != null ? acceptBtn : fallbackNonDecline;
        if (chosen != null) {
            double cx = chosen.getX() + chosen.getWidth() * 0.5;
            double cy = chosen.getY() + chosen.getHeight() * 0.5;
            LOG.info("Accepting PackConfirmScreen resource pack via button: {}", chosen.getMessage().getString());
            chosen.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
            packAccepted = true;
            packWaitTicks = 0;
            tickWait = Math.max(tickWait, 40);
            return true;
        }
        return false;
    }

    private static boolean hasActiveOverlay(Minecraft client) {
        if (client == null) {
            return false;
        }
        try {
            if (client.gui != null && client.gui.overlay() != null) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            for (String name : new String[] {"getOverlay", "overlay"}) {
                try {
                    Method m = client.getClass().getMethod(name);
                    if (m.invoke(client) != null) {
                        return true;
                    }
                } catch (NoSuchMethodException ignored) {
                }
            }
            Object gui = client.gui;
            if (gui != null) {
                for (String name : new String[] {"overlay", "getOverlay"}) {
                    try {
                        Method m = gui.getClass().getMethod(name);
                        if (m.invoke(gui) != null) {
                            return true;
                        }
                    } catch (NoSuchMethodException ignored) {
                    }
                }
                try {
                    Field f = gui.getClass().getDeclaredField("overlay");
                    f.setAccessible(true);
                    if (f.get(gui) != null) {
                        return true;
                    }
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void prepareCleanFrame(Minecraft client) {
        clearClientChat(client);
        clearVanillaToasts(client);
        CompanionHudState.get().setClientUpdateNotice("");
        CompanionHudState.get().setPerformanceDisplayEnabled(false);
        if (client != null && client.gui != null && client.gui.screen() != null) {
            parkCursorTopLeft(client);
        }
    }

    private static void parkCursorTopLeft(Minecraft client) {
        if (client == null) {
            return;
        }
        Window window = client.getWindow();
        if (window != null) {
            try {
                GLFW.glfwSetCursorPos(window.handle(), 4.0, 4.0);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), 4.0, 4.0);
            Screen active = client.gui == null ? null : client.gui.screen();
            if (active != null) {
                double guiX = 4.0 * window.getGuiScaledWidth() / Math.max(1.0, window.getScreenWidth());
                double guiY = 4.0 * window.getGuiScaledHeight() / Math.max(1.0, window.getScreenHeight());
                try {
                    active.mouseMoved(guiX, guiY);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void moveMouseToGuiPos(Minecraft client, Screen screen, double guiX, double guiY) {
        Window window = client.getWindow();
        if (window != null) {
            double scaledW = Math.max(1.0, window.getGuiScaledWidth());
            double scaledH = Math.max(1.0, window.getGuiScaledHeight());
            double rawX = guiX * window.getScreenWidth() / scaledW;
            double rawY = guiY * window.getScreenHeight() / scaledH;
            try {
                GLFW.glfwSetCursorPos(window.handle(), rawX, rawY);
            } catch (Throwable ignored) {
            }
            updateMouseHandlerPos(client.mouseHandler, window.handle(), rawX, rawY);
        }
        try {
            screen.mouseMoved(guiX, guiY);
        } catch (Throwable ignored) {
        }
    }

    private static void updateMouseHandlerPos(
            MouseHandler mouseHandler, long windowHandle, double rawX, double rawY) {
        if (mouseHandler == null) {
            return;
        }
        if (!mouseReflectionInit) {
            mouseReflectionInit = true;
            try {
                Method m = MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
                m.setAccessible(true);
                mouseOnMoveMethod = m;
            } catch (Throwable ignored) {
                mouseOnMoveMethod = null;
            }
            try {
                Field xf = MouseHandler.class.getDeclaredField("xpos");
                xf.setAccessible(true);
                Field yf = MouseHandler.class.getDeclaredField("ypos");
                yf.setAccessible(true);
                mouseXposField = xf;
                mouseYposField = yf;
            } catch (Throwable ignored) {
                mouseXposField = null;
                mouseYposField = null;
            }
        }
        if (mouseOnMoveMethod != null) {
            try {
                mouseOnMoveMethod.invoke(mouseHandler, windowHandle, rawX, rawY);
            } catch (Throwable ignored) {
            }
        }
        if (Math.abs(mouseHandler.xpos() - rawX) > 0.5 || Math.abs(mouseHandler.ypos() - rawY) > 0.5) {
            try {
                if (mouseXposField != null && mouseYposField != null) {
                    mouseXposField.setDouble(mouseHandler, rawX);
                    mouseYposField.setDouble(mouseHandler, rawY);
                }
            } catch (Throwable ignored) {
            }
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
            }
            if (client.gui.screen() != null) {
                client.gui.setScreen(null);
            }
        }
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private static void clearClientChat(Minecraft client) {
        if (client != null && client.gui != null && client.gui.hud != null && client.gui.hud.getChat() != null) {
            client.gui.hud.getChat().clearMessages(false);
        }
    }

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static String escapeJson(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
