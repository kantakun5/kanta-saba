package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.lounge.LifeGameAction;
import dev.fugu.companion.client.lounge.LifeGameClientState;
import dev.fugu.companion.client.lounge.LifeGameSnapshot;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import dev.fugu.companion.fabric.client.lounge.FuguLifeGameScreen;
import dev.fugu.companion.fabric.client.lounge.LoungeNetworking;
import java.io.IOException;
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
 * B-237 Lane B3 second real client ({@code fugubot2}, scenario
 * {@code navigation-wave-b-peer}): joins in LIFE mode, writes {@code host-ready.flag}
 * (the harness waits for it before starting the host), waits for the host-placed LifeGame
 * table ({@code lifegame-table-ready.flag}), joins a seat and readies as the second human,
 * auto-plays its turns while periodically writing {@code peer-match-alive.flag}, and writes
 * {@code peer-lock-survived.flag} once the host's locked {@code ← メニュー} attempts are done
 * ({@code host-lock-done.flag}) and this peer is still seated in the confirmed match. Exits
 * cleanly on {@code host-stop.flag} / {@code done.flag} with {@code peer-report.json}.
 */
public final class NavigationWaveBPeerBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    // Peer starts before the host and must outlive it: host hard timeout 360s, ps1
    // TimeoutSec 420s; peer gets 600s of runway (started first + startup skew).
    private static final long HARD_TIMEOUT_MS = 600_000L;
    private static final java.util.Set<String> BOT_USER_ALLOWLIST =
            java.util.Set.of("fugubot1", "fugubot2", "fugubot3");

    private enum Phase {
        WAIT_JOIN,
        PREPARE_ARENA,
        WRITE_READY_AND_WAIT_TABLE,
        JOIN_TABLE,
        WAIT_SEATED_AND_READY,
        PLAY_MATCH,
        WAIT_HOST_STOP,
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

    private Phase phase = Phase.WAIT_JOIN;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private int actionCooldownTicks = 0;
    private boolean lifeModeSent;
    private boolean readyFlagWritten;
    private boolean peerJoinedFlagWritten;
    private boolean welcomeCloseRecorded;
    private boolean peerShotCaptured;
    private boolean confirmedSeen;
    private boolean lockSurvived;
    private boolean reachedSettlement;
    private boolean goalPredictedSent;
    private boolean finished;
    private boolean reportWritten;
    private boolean hostStopSeen;
    private String errorMessage = null;
    private int joinedSeat = -1;
    private int spinsExecuted = 0;
    private String lastActedKey = "";
    private int sameKeyStallTicks = 0;
    private int aliveTicks = 0;
    private int readyStableTicks = 0;
    private int readyGroundTicks = 0;
    private boolean botUserGuardChecked;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public NavigationWaveBPeerBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
        this.scenario = scenario;
        this.outDirRaw = outDirRaw;
        this.host = host;
        this.port = port;
        this.user = user;
    }

    public void onEndTick(Minecraft client) {
        if (finished) {
            return;
        }
        try {
            assertBotUserAllowlisted(client);
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                errorMessage = "Hard timeout exceeded at phase=" + phase;
                LOG.warn("navigation-wave-b-peer hard timeout at phase={}", phase);
                finishAndStop(client);
                return;
            }
            if (!"navigation-wave-b-peer".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException("Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get()) {
                return;
            }
            if (readyFlagWritten && isStopFlagPresent(client)) {
                LOG.info("navigation-wave-b-peer detected stop flag at phase={}", phase);
                hostStopSeen = true;
                finishAndStop(client);
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (actionCooldownTicks > 0) {
                actionCooldownTicks--;
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            errorMessage = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
            LOG.error("navigation-wave-b-peer failed at phase={}: {}", phase, errorMessage, t);
            finishAndStop(client);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (!finished) {
            if (errorMessage == null && !hostStopSeen) {
                errorMessage = "Unexpected disconnect at phase=" + phase;
            }
            writePeerReportSafe();
            finished = true;
        }
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client, now);
            case PREPARE_ARENA -> tickPrepareArena(client);
            case WRITE_READY_AND_WAIT_TABLE -> tickWriteReadyAndWaitTable(client, now);
            case JOIN_TABLE -> tickJoinTable(client);
            case WAIT_SEATED_AND_READY -> tickWaitSeatedAndReady(client, now);
            case PLAY_MATCH -> tickPlayMatch(client, now);
            case WAIT_HOST_STOP -> tickWaitHostStop(client);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.getConnection() == null) {
            return;
        }
        Screen active = client.gui.screen();
        if (active != null) {
            // Only WelcomeGuideScreen is closed (it can arrive late and re-open).
            // Loading/config screens are waited out untouched.
            if ("WelcomeGuideScreen".equals(active.getClass().getSimpleName())) {
                closeCurrentScreen(client);
                if (!welcomeCloseRecorded) {
                    welcomeCloseRecorded = true;
                    recordPass("peer_screen_closed", "screen=WelcomeGuideScreen closed at WAIT_JOIN", now);
                }
            }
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
                throw new IllegalStateException("Peer failed to switch to LIFE mode");
            }
            return;
        }
        client.options.setCameraType(CameraType.FIRST_PERSON);
        clearVanillaToasts(client);
        recordPass("peer_join_life_mode", "mode=life user=" + user, now);
        subTicks = 0;
        tickWait = 5;
        phase = Phase.PREPARE_ARENA;
    }

    private void tickPrepareArena(Minecraft client) {
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "clear " + user);
        sendCommand(client, "effect clear " + user);
        sendCommand(client, "effect give " + user + " minecraft:resistance 600 4 true");
        sendCommand(client, "effect give " + user + " minecraft:regeneration 600 2 true");
        sendCommand(client, "fugujobs grant " + user + " 500000");
        sendCommand(client, "tp " + user + " 10008.5 150.0 9998.5 facing 10003.6 150.8 10002.5");
        readyStableTicks = 0;
        readyGroundTicks = 0;
        subTicks = 0;
        tickWait = 15;
        phase = Phase.WRITE_READY_AND_WAIT_TABLE;
    }

    private void tickWriteReadyAndWaitTable(Minecraft client, long now) throws IOException {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        if (closeWelcomeIfOpen(client, now, "WRITE_READY_AND_WAIT_TABLE")) {
            return;
        }
        // Stability gate before the ready flag (same lesson as navigation-wave-d peer):
        // no screen open, continuously onGround, so the harness/host teleports cannot
        // drop this peer through unloaded chunks.
        if (client.gui.screen() != null || client.level == null || client.getConnection() == null) {
            readyStableTicks = 0;
            readyGroundTicks = 0;
            return;
        }
        readyStableTicks++;
        if (player.onGround()) {
            readyGroundTicks++;
        } else {
            readyGroundTicks = 0;
        }
        Path dir = resolveOutDir(client);
        if (!readyFlagWritten) {
            boolean settled = readyGroundTicks >= 60 || readyStableTicks >= 120;
            if (!settled) {
                return;
            }
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("host-ready.flag"),
                    "user=" + user + "\nreadyAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            readyFlagWritten = true;
            recordPass("peer_ready_flag", "flag=host-ready.flag", now);
            LOG.info("navigation-wave-b-peer wrote host-ready.flag at {}", dir);
        }
        if (!Files.isRegularFile(dir.resolve("lifegame-table-ready.flag"))) {
            subTicks++;
            return;
        }
        sendCommand(client, "tp " + user + " 10006.2 150.0 10000.8 facing 10003.6 150.8 10002.5");
        recordPass("lifegame_table_ready_seen", "flag=lifegame-table-ready.flag", now);
        subTicks = 0;
        tickWait = 10;
        phase = Phase.JOIN_TABLE;
    }

    private void tickJoinTable(Minecraft client) {
        sendCommand(client, "lounge lifegame join");
        sendCommand(client, "lounge lifegame open");
        subTicks = 0;
        tickWait = 8;
        phase = Phase.WAIT_SEATED_AND_READY;
    }

    private void tickWaitSeatedAndReady(Minecraft client, long now) throws IOException {
        LifeGameSnapshot snap = LifeGameClientState.get().current();
        boolean hasScreen = client.gui.screen() instanceof FuguLifeGameScreen;
        boolean hasOpenState = snap != null && snap.open() && !snap.installId().isEmpty();

        if (!hasOpenState) {
            subTicks++;
            if (subTicks == 20 || subTicks == 60 || subTicks == 120) {
                sendCommand(client, "lounge lifegame open");
            } else if (subTicks == 90) {
                sendCommand(client, "lounge lifegame join");
            }
            if (subTicks > 300) {
                throw new IllegalStateException("Peer did not receive LifeGame snapshot after join/open");
            }
            return;
        }

        if (snap.viewerSeatIndex() < 0) {
            if (actionCooldownTicks == 0) {
                boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.joinSeat(
                        snap.installId(),
                        snap.matchGeneration(),
                        snap.stateVersion(),
                        snap.turnSeq(),
                        currentScreenGen(client, snap),
                        -1));
                if (!sent) {
                    sendCommand(client, "lounge lifegame join");
                }
                actionCooldownTicks = 12;
            }
            subTicks++;
            if (subTicks > 300) {
                throw new IllegalStateException("Peer failed to claim a seat on the LifeGame table");
            }
            return;
        }

        joinedSeat = snap.viewerSeatIndex();
        SeatView viewer = findViewerSeat(snap);
        if (viewer != null && !viewer.ready()) {
            if (actionCooldownTicks == 0) {
                if (hasScreen || hasOpenState) {
                    LoungeNetworking.sendLifeGameAction(LifeGameAction.readyToggle(
                            snap.installId(),
                            snap.matchGeneration(),
                            snap.stateVersion(),
                            snap.turnSeq(),
                            currentScreenGen(client, snap)));
                } else {
                    sendCommand(client, "lounge lifegame ready");
                }
                actionCooldownTicks = 15;
            }
            subTicks++;
            if (subTicks > 300) {
                throw new IllegalStateException("Peer failed to become ready in LifeGame lobby");
            }
            return;
        }

        Path dir = resolveOutDir(client);
        if (!peerJoinedFlagWritten) {
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("peer-joined.flag"),
                    "user=" + user + "\nseat=" + joinedSeat + "\njoinedAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            peerJoinedFlagWritten = true;
            LOG.info("navigation-wave-b-peer joined seat={} and wrote peer-joined.flag", joinedSeat);
        }
        if (!peerShotCaptured && client.gui.screen() instanceof FuguLifeGameScreen screen) {
            peerShotCaptured = true;
            moveMouseToGuiPos(client, screen, 4.0, 4.0);
            captureScreenshot(client, "peer-01-lifegame-table.png");
        }
        recordPass("peer_seated_ready", "seat=" + joinedSeat + " ready=true", now);
        subTicks = 0;
        phase = Phase.PLAY_MATCH;
    }

    private void tickPlayMatch(Minecraft client, long now) throws IOException {
        LifeGameSnapshot snap = LifeGameClientState.get().current();
        if (snap == null || !snap.open() || snap.installId().isEmpty()) {
            subTicks++;
            if (subTicks % 40 == 0) {
                sendCommand(client, "lounge lifegame open");
            }
            return;
        }
        subTicks = 0;

        String gamePhase = snap.phase().trim().toUpperCase(Locale.ROOT);
        if (snap.viewerSeatIndex() >= 0
                && snap.viewerInConfirmedMatch()
                && !"LOBBY".equals(gamePhase)
                && !"LOCKING".equals(gamePhase)) {
            confirmedSeen = true;
        }

        aliveTicks++;
        if (aliveTicks % 40 == 0) {
            writeAliveFlag(client, snap);
        }

        // Host lock-attempt proof: still seated/open after the host finished its
        // locked ← メニュー attempts -> peer was unaffected.
        if (!lockSurvived
                && snap.viewerSeatIndex() >= 0
                && Files.isRegularFile(resolveOutDir(client).resolve("host-lock-done.flag"))) {
            Path dir = resolveOutDir(client);
            Files.writeString(
                    dir.resolve("peer-lock-survived.flag"),
                    "user=" + user
                            + "\nseat=" + snap.viewerSeatIndex()
                            + "\nphase=" + gamePhase
                            + "\nconfirmed=" + snap.viewerInConfirmedMatch()
                            + "\nsurvivedAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            lockSurvived = true;
            recordPass(
                    "peer_lock_survived",
                    "still seated after host-lock-done phase=" + gamePhase
                            + " confirmed=" + snap.viewerInConfirmedMatch(),
                    now);
        }

        if ("SETTLEMENT".equals(gamePhase)) {
            reachedSettlement = true;
            subTicks = 0;
            phase = Phase.WAIT_HOST_STOP;
            return;
        }

        if ("LOBBY".equals(gamePhase)) {
            SeatView viewer = findViewerSeat(snap);
            if (viewer != null && !viewer.ready() && actionCooldownTicks == 0) {
                boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.readyToggle(
                        snap.installId(),
                        snap.matchGeneration(),
                        snap.stateVersion(),
                        snap.turnSeq(),
                        currentScreenGen(client, snap)));
                if (!sent) {
                    sendCommand(client, "lounge lifegame ready");
                }
                actionCooldownTicks = 15;
            }
            return;
        }

        if ("LOCKING".equals(gamePhase) || "SPINNING".equals(gamePhase) || "MOVING".equals(gamePhase)) {
            return;
        }

        int viewerSeat = snap.viewerSeatIndex();
        if (viewerSeat < 0) {
            return;
        }
        joinedSeat = viewerSeat;
        int screenGen = currentScreenGen(client, snap);

        if (snap.canPredictHighLow() && !goalPredictedSent && actionCooldownTicks == 0) {
            boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.goalPredictHighLow(
                    snap.installId(),
                    snap.matchGeneration(),
                    snap.stateVersion(),
                    snap.nextPredictTurnSeq(),
                    screenGen,
                    true));
            if (sent) {
                goalPredictedSent = true;
                actionCooldownTicks = 8;
                return;
            }
        }

        if (snap.currentSeatIndex() != viewerSeat) {
            return;
        }

        String stateKey = gamePhase + ":" + snap.stateVersion() + ":" + snap.turnSeq();
        if (stateKey.equals(lastActedKey)) {
            sameKeyStallTicks++;
            if (sameKeyStallTicks < 40) {
                return;
            }
        } else {
            sameKeyStallTicks = 0;
        }
        if (actionCooldownTicks > 0) {
            return;
        }

        switch (gamePhase) {
            case "TURN_READY" -> {
                if (snap.canSpin()) {
                    boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.spinWheel(
                            snap.installId(),
                            snap.matchGeneration(),
                            snap.stateVersion(),
                            snap.turnSeq(),
                            screenGen));
                    if (sent) {
                        spinsExecuted++;
                        lastActedKey = stateKey;
                        sameKeyStallTicks = 0;
                        actionCooldownTicks = 6;
                    }
                }
            }
            case "BRANCH_CHOICE" -> {
                boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.chooseBranch(
                        snap.installId(),
                        snap.matchGeneration(),
                        snap.stateVersion(),
                        snap.turnSeq(),
                        screenGen,
                        0,
                        ""));
                if (sent) {
                    lastActedKey = stateKey;
                    sameKeyStallTicks = 0;
                    actionCooldownTicks = 6;
                }
            }
            case "CAREER_CHOICE", "OPTION_CHOICE", "PARTY_MINIGAME" -> {
                boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.chooseOption(
                        snap.installId(),
                        snap.matchGeneration(),
                        snap.stateVersion(),
                        snap.turnSeq(),
                        screenGen,
                        0));
                if (sent) {
                    lastActedKey = stateKey;
                    sameKeyStallTicks = 0;
                    actionCooldownTicks = 6;
                }
            }
            default -> {}
        }
    }

    private void tickWaitHostStop(Minecraft client) {
        // Exit is driven by the stop-flag check in onEndTick; this phase only bounds
        // a peer whose host never signals (hard timeout in onEndTick is the backstop).
        subTicks++;
        if (subTicks > 3600) {
            finishAndStop(client);
        }
    }

    private void writeAliveFlag(Minecraft client, LifeGameSnapshot snap) {
        try {
            Path dir = resolveOutDir(client);
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("peer-match-alive.flag"),
                    "user=" + user
                            + "\naliveAtMs=" + System.currentTimeMillis()
                            + "\nphase=" + snap.phase()
                            + "\nconfirmed=" + snap.viewerInConfirmedMatch()
                            + "\nseat=" + snap.viewerSeatIndex()
                            + "\nturnSeq=" + snap.turnSeq() + "\n",
                    StandardCharsets.UTF_8);
        } catch (IOException ex) {
            LOG.warn("navigation-wave-b-peer failed to write peer-match-alive.flag", ex);
        }
    }

    private boolean closeWelcomeIfOpen(Minecraft client, long now, String where) {
        Screen active = client.gui == null ? null : client.gui.screen();
        if (active == null || !"WelcomeGuideScreen".equals(active.getClass().getSimpleName())) {
            return false;
        }
        closeCurrentScreen(client);
        if (!welcomeCloseRecorded) {
            welcomeCloseRecorded = true;
            recordPass("peer_screen_closed", "screen=WelcomeGuideScreen closed at " + where, now);
        }
        return true;
    }

    private static SeatView findViewerSeat(LifeGameSnapshot snap) {
        if (snap == null || snap.viewerSeatIndex() < 0) {
            return null;
        }
        for (SeatView s : snap.seats()) {
            if (s.seatIndex() == snap.viewerSeatIndex() && s.occupied()) {
                return s;
            }
        }
        return null;
    }

    private static int currentScreenGen(Minecraft client, LifeGameSnapshot snap) {
        if (client != null && client.gui != null && client.gui.screen() instanceof FuguLifeGameScreen screen) {
            return (int) screen.closeGuard().generation();
        }
        return snap != null ? snap.statusBannerSeq() : 0;
    }

    private boolean isStopFlagPresent(Minecraft client) {
        Path dir = resolveOutDir(client);
        return Files.isRegularFile(dir.resolve("host-stop.flag")) || Files.isRegularFile(dir.resolve("done.flag"));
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

    private void writePeerReportSafe() {
        if (reportWritten) {
            return;
        }
        boolean pass = errorMessage == null
                && readyFlagWritten
                && peerJoinedFlagWritten
                && confirmedSeen
                && lockSurvived;
        Path dir = resolveOutDir(Minecraft.getInstance());
        try {
            Files.createDirectories(dir);
            Path reportPath = dir.resolve("peer-report.json");
            StringBuilder sb = new StringBuilder(2048);
            sb.append("{\n");
            sb.append("  \"scenario\": \"navigation-wave-b-peer\",\n");
            sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.NavigationWaveBPeerBotScenario\",\n");
            sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
            sb.append("  \"pass\": ").append(pass).append(",\n");
            sb.append("  \"readyFlagWritten\": ").append(readyFlagWritten).append(",\n");
            sb.append("  \"peerJoinedFlagWritten\": ").append(peerJoinedFlagWritten).append(",\n");
            sb.append("  \"confirmedMatchSeen\": ").append(confirmedSeen).append(",\n");
            sb.append("  \"lockSurvived\": ").append(lockSurvived).append(",\n");
            sb.append("  \"hostStopSeen\": ").append(hostStopSeen).append(",\n");
            sb.append("  \"joinedSeat\": ").append(joinedSeat).append(",\n");
            sb.append("  \"spinsExecuted\": ").append(spinsExecuted).append(",\n");
            sb.append("  \"reachedSettlement\": ").append(reachedSettlement).append(",\n");
            sb.append("  \"error\": ")
                    .append(errorMessage == null ? "null" : "\"" + escapeJson(errorMessage) + "\"")
                    .append(",\n");
            sb.append("  \"elapsedMs\": ").append(Math.max(0L, System.currentTimeMillis() - startedAtMs)).append(",\n");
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
            reportWritten = true;
            LOG.info(
                    "Wrote peer-report.json to {} (pass={}, confirmed={}, lockSurvived={})",
                    reportPath, pass, confirmedSeen, lockSurvived);
        } catch (IOException ex) {
            LOG.error("Failed to write peer-report.json", ex);
        }
    }

    private void finishAndStop(Minecraft client) {
        if (finished) {
            return;
        }
        writePeerReportSafe();
        finished = true;
        phase = Phase.DONE;
        if (client != null) {
            closeCurrentScreen(client);
            try {
                if (client.getConnection() != null && client.getConnection().getConnection().isConnected()) {
                    client.getConnection().sendCommand("clear " + user);
                    client.getConnection().getConnection()
                            .disconnect(Component.literal("navigation-wave-b-peer finished"));
                }
            } catch (Throwable ignored) {
            }
            client.stop();
        }
    }

    /**
     * Fail-closed bot-name guard (Patrol-3): refuses to run under any account whose
     * client user name is not one of {@code fugubot1}..{@code fugubot3}, so a human OP
     * account can never be driven by this scenario.
     */
    private void assertBotUserAllowlisted(Minecraft client) {
        if (botUserGuardChecked) {
            return;
        }
        String name = client.getUser() == null ? null : client.getUser().getName();
        if (name == null || !BOT_USER_ALLOWLIST.contains(name)) {
            throw new IllegalStateException(
                    "Refusing to run navigation-wave-b-peer with non-bot user '" + name
                            + "' (allowlist=fugubot1,fugubot2,fugubot3)");
        }
        botUserGuardChecked = true;
    }

    private void recordPass(String name, String detail, long now) {
        stepResults.add(new StepResult(name, "PASS", detail, Math.max(0L, now - stepStartMs)));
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
                        || label.equals("no")
                        || label.contains("decline")
                        || label.contains("キャンセル")
                        || label.contains("cancel")) {
                    double cx = button.getX() + button.getWidth() * 0.5;
                    double cy = button.getY() + button.getHeight() * 0.5;
                    button.onPress(new MouseButtonEvent(cx, cy, new MouseButtonInfo(0, 0)));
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
                Method m =
                        MouseHandler.class.getDeclaredMethod("onMove", long.class, double.class, double.class);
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

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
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
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> out.append(c < 0x20 ? String.format(Locale.ROOT, "\\u%04x", (int) c) : c);
            }
        }
        return out.toString();
    }
}
