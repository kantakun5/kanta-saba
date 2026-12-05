package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatClientSettings.HintMode;
import dev.fugu.companion.client.combat.CombatClientSettings.ShoulderSide;
import dev.fugu.companion.client.combat.CombatHudState;
import dev.fugu.companion.client.combat.CombatStateSnapshot;
import dev.fugu.companion.client.combat.motion.MotionTimeline.CutinEvent;
import dev.fugu.companion.client.combat.motion.MotionTimelineLibrary;
import dev.fugu.companion.fabric.client.CombatCameraController;
import dev.fugu.companion.fabric.client.CombatKeyBindings;
import dev.fugu.companion.fabric.client.CombatStudioController;
import java.io.IOException;
import java.io.InputStream;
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
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Automated 6-step combat-p3 verification runner (shoulder camera, wall-clip, studio cutin, hot-reload, capture). */
public final class CombatP3BotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 120_000L;
    private static final double ARENA_X = 10000.5;
    private static final double ARENA_Z = 10000.5;
    private static final String MODIFIED_ULT_TITLE = "百獣の斉射【改】";

    private enum Phase {
        JOIN_AND_SETUP,
        ENTER_COMBAT_WAIT,
        SHOULDER_RIGHT_WAIT,
        SHOULDER_LEFT_WAIT,
        WALL_PLACE_WAIT,
        WALL_CLIP_VERIFY,
        WALL_CLEAR_WAIT,
        STUDIO_ENTER_WAIT,
        STUDIO_CUTIN_WAIT,
        STUDIO_CUTIN_SHOT,
        STUDIO_RELOAD_WAIT,
        STUDIO_RELOAD_SHOT,
        STUDIO_RESTORE_WAIT,
        STUDIO_CAPTURE_WAIT,
        STUDIO_EXIT_WAIT,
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

    private Phase phase = Phase.JOIN_AND_SETUP;
    private long stepStartMs = startedAtMs;
    private int tickWait;
    private int subTicks;
    private boolean finished;
    private boolean sentHunterCommand;
    private boolean sentCombatToggle;

    private double rightDotMeasured = Double.NaN;
    private double leftDotMeasured = Double.NaN;
    private double wallClipFractionMeasured = Double.NaN;
    private long reloadCountBefore;
    private int studioCaptureCount;
    private int wallX;
    private int wallY;
    private int wallZ;
    private Path overrideMotionFile;

    public CombatP3BotScenario(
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
            if (dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"combat-p3".equals(scenario)) {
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
        failAndStop(
                client,
                new IllegalStateException("Unexpected disconnect at phase=" + phase));
    }

    private void runTick(Minecraft client, long now) throws Exception {
        switch (phase) {
            case JOIN_AND_SETUP -> tickJoinAndSetup(client);
            case ENTER_COMBAT_WAIT -> tickEnterCombatWait(client, now);
            case SHOULDER_RIGHT_WAIT -> tickShoulderRightWait(client);
            case SHOULDER_LEFT_WAIT -> tickShoulderLeftWait(client, now);
            case WALL_PLACE_WAIT -> tickWallPlaceWait(client);
            case WALL_CLIP_VERIFY -> tickWallClipVerify(client);
            case WALL_CLEAR_WAIT -> tickWallClearWait(client, now);
            case STUDIO_ENTER_WAIT -> tickStudioEnterWait(client);
            case STUDIO_CUTIN_WAIT -> tickStudioCutinWait(client);
            case STUDIO_CUTIN_SHOT -> tickStudioCutinShot(client, now);
            case STUDIO_RELOAD_WAIT -> tickStudioReloadWait(client);
            case STUDIO_RELOAD_SHOT -> tickStudioReloadShot(client);
            case STUDIO_RESTORE_WAIT -> tickStudioRestoreWait(client, now);
            case STUDIO_CAPTURE_WAIT -> tickStudioCaptureWait(client);
            case STUDIO_EXIT_WAIT -> tickStudioExitWait(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndSetup(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null
                || player == null
                || client.gui.screen() != null
                || CombatHudState.get().snapshot().isEmpty()) {
            return;
        }
        boolean inArena =
                Math.abs(player.getX() - ARENA_X) < 15.0
                        && Math.abs(player.getZ() - ARENA_Z) < 15.0;
        if (!inArena) {
            return;
        }
        CombatStateSnapshot snap = CombatHudState.get().snapshot().orElseThrow();
        if (!"hunter".equalsIgnoreCase(snap.job())) {
            if (!sentHunterCommand) {
                sendCommand(client, "class hunter");
                sentHunterCommand = true;
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.setLifeFov(0);
        settings.setCombatFov(0);
        settings.setRememberCombatPerspective(true);
        settings.setShoulderSide(ShoulderSide.RIGHT);
        settings.setShoulderDistance(CombatClientSettings.DEFAULT_SHOULDER_DISTANCE);
        settings.setHintMode(HintMode.FULL);
        clearVanillaToasts(client);

        if (!CombatHudState.get().isCombatMode()) {
            if (!sentCombatToggle) {
                clickKey(CombatKeyBindings.combatModeKey());
                sentCombatToggle = true;
                subTicks = 0;
            }
            phase = Phase.ENTER_COMBAT_WAIT;
            return;
        }
        prepareThirdPersonAndAim(client);
        recordPass("join_and_combat_mode", "job=hunter mode=COMBAT", System.currentTimeMillis());
        tickWait = 14;
        phase = Phase.SHOULDER_RIGHT_WAIT;
    }

    private void tickEnterCombatWait(Minecraft client, long now) {
        if (!CombatHudState.get().isCombatMode()) {
            subTicks++;
            if (subTicks == 35) {
                clickKey(CombatKeyBindings.combatModeKey());
            }
            if (subTicks > 80) {
                throw new IllegalStateException("Failed to enter COMBAT mode");
            }
            return;
        }
        clearVanillaToasts(client);
        prepareThirdPersonAndAim(client);
        recordPass("join_and_combat_mode", "job=hunter mode=COMBAT", now);
        tickWait = 14;
        phase = Phase.SHOULDER_RIGHT_WAIT;
    }

    private void tickShoulderRightWait(Minecraft client) {
        clearVanillaToasts(client);
        prepareThirdPersonAndAim(client);
        double dot = measureShoulderRightDot(client);
        if (dot <= 0.25) {
            throw new IllegalStateException(
                    String.format(Locale.ROOT, "Expected RIGHT shoulder dot > 0.25, got %.3f", dot));
        }
        rightDotMeasured = dot;
        captureScreenshot(client, "01-shoulder-right.png");
        clickKey(CombatKeyBindings.combatShoulderKey());
        tickWait = 12;
        phase = Phase.SHOULDER_LEFT_WAIT;
    }

    private void tickShoulderLeftWait(Minecraft client, long now) {
        clearVanillaToasts(client);
        prepareThirdPersonAndAim(client);
        if (CombatClientSettings.get().shoulderSide() != ShoulderSide.LEFT) {
            throw new IllegalStateException(
                    "Expected shoulderSide=LEFT after L, got: " + CombatClientSettings.get().shoulderSide());
        }
        double dot = measureShoulderRightDot(client);
        if (dot >= -0.25) {
            throw new IllegalStateException(
                    String.format(Locale.ROOT, "Expected LEFT shoulder dot < -0.25, got %.3f", dot));
        }
        leftDotMeasured = dot;
        captureScreenshot(client, "02-shoulder-left.png");
        recordPass(
                "shoulder_right_and_left",
                String.format(Locale.ROOT, "rightDot=%.3f leftDot=%.3f", rightDotMeasured, leftDotMeasured),
                now);

        // Step 3: Place stone wall directly behind player (facing South +Z -> wall at z-1)
        LocalPlayer player = client.player;
        wallX = (int) Math.floor(player.getX());
        wallY = (int) Math.floor(player.getY());
        wallZ = (int) Math.floor(player.getZ()) - 1;
        sendCommand(
                client,
                String.format(
                        Locale.ROOT,
                        "fill %d %d %d %d %d %d stone",
                        wallX - 2,
                        wallY,
                        wallZ,
                        wallX + 2,
                        wallY + 3,
                        wallZ));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WALL_PLACE_WAIT;
    }

    private void tickWallPlaceWait(Minecraft client) {
        prepareThirdPersonAndAim(client);
        BlockPos probe = new BlockPos(wallX, wallY + 1, wallZ);
        if (client.level == null || !client.level.getBlockState(probe).isSolidRender()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Temporary stone wall did not appear at " + probe);
            }
            return;
        }
        tickWait = 4;
        phase = Phase.WALL_CLIP_VERIFY;
    }

    private void tickWallClipVerify(Minecraft client) {
        clearVanillaToasts(client);
        prepareThirdPersonAndAim(client);
        double clipFrac = CombatCameraController.lastWallClipFraction();
        Camera cam = client.gameRenderer.mainCamera();
        boolean insideSolid = client.level.getBlockState(cam.blockPosition()).isSolidRender();
        if (clipFrac >= 0.95) {
            throw new IllegalStateException(
                    String.format(Locale.ROOT, "Expected lastWallClipFraction < 0.95, got %.3f", clipFrac));
        }
        if (insideSolid) {
            throw new IllegalStateException("Camera clipped inside solid block at " + cam.blockPosition());
        }
        wallClipFractionMeasured = clipFrac;
        captureScreenshot(client, "03-wall-clip-safe.png");

        // Clean up temporary stone wall
        sendCommand(
                client,
                String.format(
                        Locale.ROOT,
                        "fill %d %d %d %d %d %d air",
                        wallX - 2,
                        wallY,
                        wallZ,
                        wallX + 2,
                        wallY + 3,
                        wallZ));
        subTicks = 0;
        tickWait = 4;
        phase = Phase.WALL_CLEAR_WAIT;
    }

    private void tickWallClearWait(Minecraft client, long now) {
        BlockPos probe = new BlockPos(wallX, wallY + 1, wallZ);
        if (client.level != null && !client.level.getBlockState(probe).isAir()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Temporary stone wall failed to clear at " + probe);
            }
            return;
        }
        recordPass(
                "wall_clip_prevention",
                String.format(Locale.ROOT, "wallClipFraction=%.3f solidRender=false", wallClipFractionMeasured),
                now);

        // Step 4: Enter studio & show hunter_ult cut-in at frame 14
        sendCommand(client, "combat studio enter");
        sendCommand(client, "combat studio play hunter_ult 0.5");
        sendCommand(client, "combat studio frame 14");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STUDIO_ENTER_WAIT;
    }

    private void tickStudioEnterWait(Minecraft client) {
        CombatStudioController ctrl = CombatStudioController.get();
        if (!ctrl.isStudioMode() || ctrl.activeCutin() == null) {
            subTicks++;
            if (subTicks == 15) {
                sendCommand(client, "combat studio frame 14");
            }
            if (subTicks > 45) {
                throw new IllegalStateException(
                        "Studio cutin did not activate (studioMode=" + ctrl.isStudioMode() + ")");
            }
            return;
        }
        clearVanillaToasts(client);
        tickWait = 2;
        phase = Phase.STUDIO_CUTIN_WAIT;
    }

    private void tickStudioCutinWait(Minecraft client) {
        clearVanillaToasts(client);
        CutinEvent cutin = CombatStudioController.get().activeCutin();
        if (cutin == null) {
            throw new IllegalStateException("Lost active cutin before screenshot");
        }
        captureScreenshot(client, "04-studio-ult-cutin.png");
        phase = Phase.STUDIO_CUTIN_SHOT;
    }

    private void tickStudioCutinShot(Minecraft client, long now) throws IOException {
        CutinEvent cutin = CombatStudioController.get().activeCutin();
        recordPass(
                "studio_enter_and_cutin",
                "title=" + (cutin == null ? "" : cutin.title()),
                now);

        // Step 5: Write modified hunter_ult.json override and hot-reload
        Path gameDir =
                client.gameDirectory == null ? Path.of(".") : client.gameDirectory.toPath();
        Path motionsDir = MotionTimelineLibrary.resolvePrimaryDir(gameDir);
        Files.createDirectories(motionsDir);
        overrideMotionFile = motionsDir.resolve("hunter_ult.json");
        String baseJson = loadBundledUltJson();
        if (!baseJson.contains("\"title\": \"百獣の斉射\"")) {
            throw new IllegalStateException("Bundled hunter_ult.json missing expected title");
        }
        String modifiedJson =
                baseJson.replace(
                        "\"title\": \"百獣の斉射\"",
                        "\"title\": \"" + MODIFIED_ULT_TITLE + "\"");
        Files.writeString(overrideMotionFile, modifiedJson, StandardCharsets.UTF_8);

        reloadCountBefore = CombatStudioController.get().reloadCount();
        sendCommand(client, "combat studio reload");
        sendCommand(client, "combat studio frame 14");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STUDIO_RELOAD_WAIT;
    }

    private void tickStudioReloadWait(Minecraft client) {
        CombatStudioController ctrl = CombatStudioController.get();
        CutinEvent cutin = ctrl.activeCutin();
        if (ctrl.reloadCount() <= reloadCountBefore
                || cutin == null
                || !MODIFIED_ULT_TITLE.equals(cutin.title())) {
            subTicks++;
            if (subTicks == 20) {
                sendCommand(client, "combat studio reload");
                sendCommand(client, "combat studio frame 14");
            }
            if (subTicks > 60) {
                throw new IllegalStateException(
                        "Hot-reload failed: reloadCount="
                                + ctrl.reloadCount()
                                + " title="
                                + (cutin == null ? "null" : cutin.title()));
            }
            return;
        }
        clearVanillaToasts(client);
        tickWait = 2;
        phase = Phase.STUDIO_RELOAD_SHOT;
    }

    private void tickStudioReloadShot(Minecraft client) throws IOException {
        clearVanillaToasts(client);
        captureScreenshot(client, "05-studio-hot-reload.png");
        if (overrideMotionFile != null) {
            Files.deleteIfExists(overrideMotionFile);
        }
        sendCommand(client, "combat studio reload");
        sendCommand(client, "combat studio frame 14");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STUDIO_RESTORE_WAIT;
    }

    private void tickStudioRestoreWait(Minecraft client, long now) {
        CutinEvent cutin = CombatStudioController.get().activeCutin();
        if (cutin == null || !"百獣の斉射".equals(cutin.title())) {
            subTicks++;
            if (subTicks > 50) {
                throw new IllegalStateException(
                        "Failed to restore bundled hunter_ult title, got: "
                                + (cutin == null ? "null" : cutin.title()));
            }
            return;
        }
        recordPass(
                "studio_json_hot_reload",
                "reloadCount=" + CombatStudioController.get().reloadCount(),
                now);

        // Step 6: Auto-capture hunter_ult keyframes then exit studio
        sendCommand(client, "combat studio capture hunter_ult");
        subTicks = 0;
        tickWait = 3;
        phase = Phase.STUDIO_CAPTURE_WAIT;
    }

    private void tickStudioCaptureWait(Minecraft client) throws IOException {
        CombatStudioController ctrl = CombatStudioController.get();
        if (ctrl.lastCaptureCount() < 4) {
            subTicks++;
            if (subTicks > 90) {
                throw new IllegalStateException(
                        "Studio auto-capture did not reach >=4 files (got="
                                + ctrl.lastCaptureCount()
                                + ")");
            }
            return;
        }
        List<Path> files = ctrl.lastCapturedFiles();
        if (files.size() < 4) {
            throw new IllegalStateException("Captured file list too small: " + files.size());
        }
        for (Path p : files) {
            if (!Files.isRegularFile(p) || Files.size(p) <= 0L) {
                throw new IllegalStateException("Missing or empty studio capture PNG: " + p);
            }
        }
        studioCaptureCount = ctrl.lastCaptureCount();
        sendCommand(client, "combat studio exit");
        subTicks = 0;
        tickWait = 2;
        phase = Phase.STUDIO_EXIT_WAIT;
    }

    private void tickStudioExitWait(Minecraft client, long now) throws IOException {
        if (CombatStudioController.get().isStudioMode()) {
            subTicks++;
            if (subTicks > 40) {
                throw new IllegalStateException("Failed to exit studio mode");
            }
            return;
        }
        recordPass(
                "studio_auto_capture_and_exit",
                "captured=" + studioCaptureCount + " dir=" + CombatStudioController.get().lastCaptureDir(),
                now);
        finished = true;
        phase = Phase.DONE;
        writeReport("PASS", null, now);
        shutdownClient(client);
    }

    private static void prepareThirdPersonAndAim(Minecraft client) {
        if (client.options.getCameraType() != CameraType.THIRD_PERSON_BACK) {
            client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
        }
        LocalPlayer player = client.player;
        if (player != null) {
            player.setYRot(0f);
            player.setYHeadRot(0f);
            player.setXRot(0f);
        }
    }

    private static double measureShoulderRightDot(Minecraft client) {
        LocalPlayer player = client.player;
        Camera cam = client.gameRenderer.mainCamera();
        Vec3 eye = player.getEyePosition(1.0f);
        Vec3 look = player.getViewVector(1.0f);
        Vec3 right = look.cross(new Vec3(0.0, 1.0, 0.0)).normalize();
        Vec3 camOffset = cam.position().subtract(eye);
        return camOffset.dot(right);
    }

    private static String loadBundledUltJson() throws IOException {
        String path = MotionTimelineLibrary.BUNDLED_RESOURCE_PREFIX + "hunter_ult.json";
        try (InputStream in = MotionTimelineLibrary.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled resource: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendCommand(Minecraft client, String cmdNoSlash) {
        if (client.getConnection() == null) {
            throw new IllegalStateException("No connection to send /" + cmdNoSlash);
        }
        client.getConnection().sendCommand(cmdNoSlash);
    }

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        try {
            if (overrideMotionFile != null) {
                Files.deleteIfExists(overrideMotionFile);
            }
        } catch (IOException ignored) {
            // best-effort cleanup
        }
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("clientBot failed at phase={}: {}", phase, msg, t);
        stepResults.add(
                new StepResult(
                        phase.name().toLowerCase(Locale.ROOT),
                        "FAIL",
                        msg,
                        Math.max(0L, now - stepStartMs)));
        try {
            writeReport("FAIL", msg, now);
        } catch (IOException ex) {
            LOG.error("Failed to write report.json", ex);
        }
        shutdownClient(client);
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
            // best-effort disconnect
        }
        client.stop();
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
                        screenshots.add(
                                new ScreenshotRecord(
                                        fileName, outPath.toAbsolutePath().toString(), size));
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
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(escapeJson(status)).append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ")
                .append(error == null ? "null" : "\"" + escapeJson(error) + "\"")
                .append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": {\n");
        sb.append("    \"rightDot\": ").append(formatDoubleOrNull(rightDotMeasured)).append(",\n");
        sb.append("    \"leftDot\": ").append(formatDoubleOrNull(leftDotMeasured)).append(",\n");
        sb.append("    \"wallClipFraction\": ").append(formatDoubleOrNull(wallClipFractionMeasured)).append(",\n");
        sb.append("    \"studioCaptureCount\": ").append(studioCaptureCount).append("\n");
        sb.append("  },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(step.name()))
                    .append("\", \"status\": \"")
                    .append(escapeJson(step.status()))
                    .append("\", \"detail\": \"")
                    .append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ")
                    .append(step.durationMs())
                    .append(" }");
            if (i + 1 < stepResults.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ],\n");
        sb.append("  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"")
                    .append(escapeJson(shot.name()))
                    .append("\", \"path\": \"")
                    .append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ")
                    .append(shot.bytes())
                    .append(" }");
            if (i + 1 < screenshots.size()) {
                sb.append(',');
            }
            sb.append('\n');
        }
        sb.append("  ]\n");
        sb.append("}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote clientBot report to {} (status={})", reportPath, status);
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

    private static void clearVanillaToasts(Minecraft client) {
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
    }

    private static void clickKey(KeyMapping mapping) {
        KeyMapping.click(mapping.getDefaultKey());
    }

    private static String formatDoubleOrNull(double val) {
        return Double.isFinite(val) ? String.format(Locale.ROOT, "%.4f", val) : "null";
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
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
