package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import dev.fugu.companion.client.combat.CombatHudState;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * B-239 Lane D second real client ({@code fugubot2}, scenario {@code navigation-wave-d-peer}):
 * joins in LIFE mode, closes any welcome screen, writes {@code host-ready.flag} (the harness
 * waits for it before starting the host), stands facing the host, captures an arena shot and
 * waits for {@code host-stop.flag}. The host opens the face-to-face quick-action menu on this
 * peer via shift+right-click; no B-239 client classes are referenced directly.
 */
public final class NavigationWaveDPeerBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    // Peer starts before the host (up to ~90s startup skew) and must outlive it:
    // host hard timeout 540s, ps1 TimeoutSec 600s; peer gets 720s of runway.
    private static final long HARD_TIMEOUT_MS = 720_000L;

    private enum Phase {
        WAIT_JOIN,
        WRITE_READY_AND_SHOT,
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
    private boolean lifeModeSent;
    private boolean readyFlagWritten;
    private boolean peerScreenCloseRecorded;
    private int joinScreenOpenTicks;
    private int readyStableTicks;
    private int readyGroundTicks;
    private boolean hostStopSeen;
    private boolean peerFellWarned;
    private boolean finished;
    private boolean reportWritten;
    private String errorMessage = null;

    private static boolean mouseReflectionInit;
    private static Method mouseOnMoveMethod;
    private static Field mouseXposField;
    private static Field mouseYposField;

    public NavigationWaveDPeerBotScenario(String scenario, String outDirRaw, String host, String port, String user) {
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
                LOG.warn("navigation-wave-d-peer hard timeout at phase={}", phase);
                finishAndStop(client);
                return;
            }
            if (!"navigation-wave-d-peer".equals(scenario)) {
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
                LOG.info("navigation-wave-d-peer detected stop flag at phase={}", phase);
                hostStopSeen = true;
                finishAndStop(client);
                return;
            }
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (tickWait > 0) {
                tickWait--;
                return;
            }
            runTick(client, now);
        } catch (Throwable t) {
            errorMessage = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
            LOG.error("navigation-wave-d-peer failed at phase={}: {}", phase, errorMessage, t);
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
            case WRITE_READY_AND_SHOT -> tickWriteReadyAndShot(client, now);
            case WAIT_HOST_STOP -> tickWaitHostStop(client, now);
            case DONE -> {}
        }
    }

    private void tickWaitJoin(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.getConnection() == null) {
            return;
        }
        Screen activeScreen = client.gui.screen();
        if (activeScreen != null) {
            // Only WelcomeGuideScreen is auto-closed (it can arrive late and re-open).
            // LevelLoadingScreen and every other loading/config screen are waited out
            // untouched — closing them broke world-load/teleport sync. The 600-tick
            // timeout counts only continuous WelcomeGuideScreen-open ticks.
            if ("WelcomeGuideScreen".equals(activeScreen.getClass().getSimpleName())) {
                closeBlockingScreenIfOpen(client, now, "WAIT_JOIN");
                subTicks = 0;
                joinScreenOpenTicks++;
                if (joinScreenOpenTicks > 600) {
                    throw new IllegalStateException(
                            "WelcomeGuideScreen stayed open >600 ticks on peer join: " + screenName(client));
                }
            }
            return;
        }
        joinScreenOpenTicks = 0;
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
        phase = Phase.WRITE_READY_AND_SHOT;
    }

    /**
     * Closes ONLY WelcomeGuideScreen. LevelLoadingScreen and any other loading/config
     * screen must never be closed (doing so broke world-load/teleport sync: peer ended
     * up 84m from the host). Records only the first close.
     */
    private boolean closeBlockingScreenIfOpen(Minecraft client, long now, String where) {
        Screen active = client.gui == null ? null : client.gui.screen();
        if (active == null) {
            return false;
        }
        String name = active.getClass().getSimpleName();
        if (!"WelcomeGuideScreen".equals(name)) {
            return false;
        }
        closeCurrentScreen(client);
        if (!peerScreenCloseRecorded) {
            peerScreenCloseRecorded = true;
            recordPass("peer_screen_closed", "screen=" + name + " closed at " + where, now);
        } else {
            LOG.info("navigation-wave-d-peer closed re-opened screen {} at {}", name, where);
        }
        return true;
    }

    private void tickWriteReadyAndShot(Minecraft client, long now) throws IOException {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        // A late welcome screen must not block the ready flag / arena shot.
        if (closeBlockingScreenIfOpen(client, now, "WRITE_READY_AND_SHOT")) {
            return;
        }
        // Stability gate before writing the ready flag: no screen open (loading screens
        // are waited out, never closed), level/connection present, and the player must
        // be CONTINUOUSLY onGround for 100 ticks (~5s; airborne fallback: 200 stable
        // ticks). The previous 5-tick gate fired before initial chunks loaded, so the
        // script's far teleport dropped the peer through the unloaded floor.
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
        if (!readyFlagWritten) {
            boolean settled = readyGroundTicks >= 100 || readyStableTicks >= 200;
            if (!settled) {
                return;
            }
        }
        Path dir = resolveOutDir(client);
        if (!readyFlagWritten) {
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("host-ready.flag"),
                    "user=" + user + "\nreadyAtMs=" + System.currentTimeMillis() + "\n",
                    StandardCharsets.UTF_8);
            readyFlagWritten = true;
            recordPass("peer_ready_flag", "flag=host-ready.flag", now);
            LOG.info("navigation-wave-d-peer wrote host-ready.flag at {}", dir);
        }
        Player hostPlayer = findOtherPlayer(client);
        if (hostPlayer != null) {
            aimAtPlayer(player, hostPlayer);
        }
        subTicks++;
        if (subTicks == 30) {
            captureScreenshot(client, "peer-01-arena-host.png");
            recordPass(
                    "peer_arena_shot",
                    "hostVisible=" + (hostPlayer != null)
                            + (hostPlayer == null
                                    ? ""
                                    : " dist=" + String.format(Locale.ROOT, "%.2f", Math.sqrt(player.distanceToSqr(hostPlayer)))),
                    now);
            subTicks = 0;
            tickWait = 6;
            phase = Phase.WAIT_HOST_STOP;
        }
    }

    private void tickWaitHostStop(Minecraft client, long now) {
        if (isStopFlagPresent(client)) {
            hostStopSeen = true;
            finishAndStop(client);
            return;
        }
        // Host-stop has priority (checked above / in onEndTick); a re-opened welcome
        // screen here must not block aiming at the host.
        if (closeBlockingScreenIfOpen(client, now, "WAIT_HOST_STOP")) {
            return;
        }
        // Keep facing the host so the quick-action menu targets this peer.
        LocalPlayer player = client.player;
        if (!peerFellWarned && player != null && player.getY() < 149.0) {
            peerFellWarned = true;
            LOG.warn(
                    "navigation-wave-d-peer fell below arena y={} at ({},{},{}) (diagnostic only)",
                    player.getY(), player.getX(), player.getY(), player.getZ());
        }
        if (player != null && subTicks % 60 == 0) {
            Player hostPlayer = findOtherPlayer(client);
            if (hostPlayer != null) {
                aimAtPlayer(player, hostPlayer);
            }
        }
        subTicks++;
        if (subTicks > 3600) {
            finishAndStop(client);
        }
    }

    private Player findOtherPlayer(Minecraft client) {
        if (client.level == null || client.player == null) {
            return null;
        }
        Player best = null;
        double bestDist = Double.MAX_VALUE;
        for (Entity e : client.level.entitiesForRendering()) {
            if (e instanceof Player p && p != client.player) {
                double d = p.distanceToSqr(client.player);
                if (d < bestDist) {
                    bestDist = d;
                    best = p;
                }
            }
        }
        return best;
    }

    private static void aimAtPlayer(LocalPlayer player, Player target) {
        double dx = target.getX() - player.getX();
        double dy = (target.getY() + target.getBbHeight() * 0.6) - (player.getY() + player.getEyeHeight());
        double dz = target.getZ() - player.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.yHeadRot = yaw;
        player.yHeadRotO = yaw;
        player.yBodyRot = yaw;
        player.yBodyRotO = yaw;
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
        boolean pass = errorMessage == null && readyFlagWritten && hostStopSeen;
        Path dir = resolveOutDir(Minecraft.getInstance());
        try {
            Files.createDirectories(dir);
            Path reportPath = dir.resolve("peer-report.json");
            StringBuilder sb = new StringBuilder(1536);
            sb.append("{\n");
            sb.append("  \"scenario\": \"navigation-wave-d-peer\",\n");
            sb.append("  \"scenarioClass\": \"dev.fugu.companion.bot.NavigationWaveDPeerBotScenario\",\n");
            sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
            sb.append("  \"pass\": ").append(pass).append(",\n");
            sb.append("  \"readyFlagWritten\": ").append(readyFlagWritten).append(",\n");
            sb.append("  \"hostStopSeen\": ").append(hostStopSeen).append(",\n");
            sb.append("  \"error\": ").append(errorMessage == null ? "null" : "\"" + escapeJson(errorMessage) + "\"").append(",\n");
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
            LOG.info("Wrote peer-report.json to {} (pass={}, hostStopSeen={})", reportPath, pass, hostStopSeen);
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
                    client.getConnection().getConnection().disconnect(Component.literal("navigation-wave-d-peer finished"));
                }
            } catch (Throwable ignored) {
            }
            client.stop();
        }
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

    private static String screenName(Minecraft client) {
        if (client == null || client.gui == null || client.gui.screen() == null) {
            return "null";
        }
        return client.gui.screen().getClass().getSimpleName();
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
