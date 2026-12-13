package dev.fugu.companion.bot;

import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.lounge.LifeGameAction;
import dev.fugu.companion.client.lounge.LifeGameClientState;
import dev.fugu.companion.client.lounge.LifeGameSnapshot;
import dev.fugu.companion.client.lounge.LifeGameSnapshot.SeatView;
import dev.fugu.companion.fabric.client.lounge.FuguLifeGameScreen;
import dev.fugu.companion.fabric.client.lounge.LoungeNetworking;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-235 second real client bot ({@code fugubot2}) for {@code lounge-lifegame-ui}.
 * Grants funds, signals {@code host-ready.flag}, waits for {@code lifegame-table-ready.flag},
 * joins & readies at the 3D Life Game table, auto-plays its turns + post-goal High/Low prediction,
 * and writes {@code peer-report.json} before exiting cleanly.
 */
public final class LoungeLifeGamePeerBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 400_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;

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

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private Phase phase = Phase.WAIT_JOIN;
    private int tickWait;
    private int subTicks;
    private boolean lifeModeSent;
    private boolean arenaConfirmed;
    private boolean readyFlagWritten;
    private boolean peerJoinedFlagWritten;
    private boolean reportWritten;
    private boolean finished;

    private int joinedSeat = -1;
    private int spinsExecuted = 0;
    private boolean reachedSettlement = false;
    private boolean goalPredictedSent = false;
    private int actionCooldownTicks = 0;
    private String lastActedKey = "";
    private int sameKeyStallTicks = 0;
    private int readyRetryTicks = 0;
    private String errorMessage = null;

    public LoungeLifeGamePeerBotScenario(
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
            long now = System.currentTimeMillis();
            if (now - startedAtMs > HARD_TIMEOUT_MS) {
                errorMessage = "Hard timeout exceeded at phase=" + phase;
                LOG.warn("lounge-lifegame-peer hard timeout at phase={}", phase);
                finishAndStop(client);
                return;
            }
            if (!"lounge-lifegame-peer".equals(scenario)) {
                throw new IllegalArgumentException("Unsupported fugu.bot.scenario: " + scenario);
            }
            if (isStopFlagPresent(client)) {
                LOG.info("lounge-lifegame-peer detected stop flag at phase={}", phase);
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
            runTick(client);
        } catch (Throwable t) {
            errorMessage = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
            LOG.error("lounge-lifegame-peer failed at phase={}: {}", phase, errorMessage, t);
            finishAndStop(client);
        }
    }

    public void onDisconnect(Minecraft client) {
        if (!finished) {
            writePeerReportSafe();
            finished = true;
        }
    }

    private void runTick(Minecraft client) throws IOException {
        switch (phase) {
            case WAIT_JOIN -> tickWaitJoin(client);
            case PREPARE_ARENA -> tickPrepareArena(client);
            case WRITE_READY_AND_WAIT_TABLE -> tickWaitTableReady(client);
            case JOIN_TABLE -> tickJoinTable(client);
            case WAIT_SEATED_AND_READY -> tickWaitSeatedAndReady(client);
            case PLAY_MATCH -> tickPlayMatch(client);
            case WAIT_HOST_STOP -> tickWaitHostStop(client);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.getConnection() == null
                || client.gui.screen() != null) {
            return;
        }
        if (!arenaConfirmed) {
            boolean nearArena = Math.abs(player.getX() - ARENA_X) < 25.0
                    && Math.abs(player.getZ() - ARENA_Z) < 25.0;
            if (!nearArena && subTicks < 60) {
                subTicks++;
                return;
            }
            arenaConfirmed = true;
            subTicks = 0;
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
        subTicks = 0;
        tickWait = 15;
        phase = Phase.WRITE_READY_AND_WAIT_TABLE;
    }

    private void tickWaitTableReady(Minecraft client) throws IOException {
        Path dir = resolveOutDir(client);
        if (!readyFlagWritten) {
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("host-ready.flag"),
                    "user=" + user + "\nreadyAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            readyFlagWritten = true;
            LOG.info("lounge-lifegame-peer wrote host-ready.flag at {}", dir);
        }
        if (!Files.isRegularFile(dir.resolve("lifegame-table-ready.flag"))) {
            subTicks++;
            return;
        }
        sendCommand(client, "tp " + user + " 10006.2 150.0 10000.8 facing 10003.6 150.8 10002.5");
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

    private void tickWaitSeatedAndReady(Minecraft client) throws IOException {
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
            if (subTicks > 240) {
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
            if (subTicks > 240) {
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
            if (subTicks > 240) {
                throw new IllegalStateException("Peer failed to become ready in LifeGame lobby");
            }
            return;
        }

        if (!peerJoinedFlagWritten) {
            Path dir = resolveOutDir(client);
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("peer-joined.flag"),
                    "user=" + user + "\nseat=" + joinedSeat + "\njoinedAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            peerJoinedFlagWritten = true;
            LOG.info("lounge-lifegame-peer joined seat={} and wrote peer-joined.flag", joinedSeat);
        }

        subTicks = 0;
        phase = Phase.PLAY_MATCH;
    }

    private void tickPlayMatch(Minecraft client) {
        LifeGameSnapshot snap = LifeGameClientState.get().current();
        if (snap == null || !snap.open() || snap.installId().isEmpty()) {
            subTicks++;
            if (subTicks % 40 == 0) {
                sendCommand(client, "lounge lifegame open");
            }
            return;
        }

        String gamePhase = snap.phase().trim().toUpperCase(Locale.ROOT);
        if ("LOBBY".equals(gamePhase)) {
            SeatView viewer = findViewerSeat(snap);
            if (viewer != null && !viewer.ready()) {
                if (readyRetryTicks == 0) {
                    boolean sent = LoungeNetworking.sendLifeGameAction(LifeGameAction.readyToggle(
                            snap.installId(),
                            snap.matchGeneration(),
                            snap.stateVersion(),
                            snap.turnSeq(),
                            currentScreenGen(client, snap)));
                    if (!sent) {
                        sendCommand(client, "lounge lifegame ready");
                    }
                    readyRetryTicks = 30;
                } else {
                    readyRetryTicks--;
                }
            } else {
                readyRetryTicks = 0;
            }
            return;
        }

        if ("SETTLEMENT".equals(gamePhase)) {
            reachedSettlement = true;
            writePeerReportSafe();
            subTicks = 0;
            phase = Phase.WAIT_HOST_STOP;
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
        subTicks++;
        if (subTicks > 240) {
            LOG.info("lounge-lifegame-peer finished waiting after SETTLEMENT");
            finishAndStop(client);
        }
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
        if (reportWritten && !reachedSettlement) {
            return;
        }
        boolean pass = (errorMessage == null) && joinedSeat >= 0 && spinsExecuted > 0 && reachedSettlement;
        Path dir = resolveOutDir(Minecraft.getInstance());
        try {
            Files.createDirectories(dir);
            Path reportPath = dir.resolve("peer-report.json");
            StringBuilder sb = new StringBuilder(512);
            sb.append("{\n");
            sb.append("  \"scenario\": \"lounge-lifegame-peer\",\n");
            sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.LoungeLifeGamePeerBotScenario\",\n");
            sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
            sb.append("  \"pass\": ").append(pass).append(",\n");
            sb.append("  \"joinedSeat\": ").append(joinedSeat).append(",\n");
            sb.append("  \"spinsExecuted\": ").append(spinsExecuted).append(",\n");
            sb.append("  \"reachedSettlement\": ").append(reachedSettlement).append(",\n");
            sb.append("  \"goalPredictedSent\": ").append(goalPredictedSent).append(",\n");
            sb.append("  \"error\": ").append(errorMessage == null ? "null" : "\"" + escapeJson(errorMessage) + "\"").append(",\n");
            sb.append("  \"elapsedMs\": ").append(Math.max(0L, System.currentTimeMillis() - startedAtMs)).append("\n");
            sb.append("}\n");
            Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
            reportWritten = true;
            LOG.info("Wrote peer-report.json to {} (pass={}, seat={}, spins={}, settlement={})",
                    reportPath, pass, joinedSeat, spinsExecuted, reachedSettlement);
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
                    client.getConnection().getConnection().disconnect(Component.literal("lounge-lifegame-peer finished"));
                }
            } catch (Throwable ignored) {
            }
            client.stop();
        }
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
        if (s == null) return "";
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
