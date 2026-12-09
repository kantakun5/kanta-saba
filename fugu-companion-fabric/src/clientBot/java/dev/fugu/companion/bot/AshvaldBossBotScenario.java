package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderClientState.RenderSample;
import dev.fugu.companion.client.boss.BossRenderSnapshot;
import dev.fugu.companion.client.boss.HuntLobbySnapshot;
import dev.fugu.companion.fabric.client.boss.HuntLobbyNetworking;
import dev.fugu.companion.fabric.client.boss.HuntLobbyScreen;
import dev.fugu.companion.client.combat.CombatClientSettings;
import dev.fugu.companion.client.combat.CombatHudState;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated Batch B-209 real-client OpenGL verification scenario for Ashvald ("灰燼の覇王・アシュヴァルド").
 *
 * <p>Captures 5 verification screenshots:
 * <ol>
 *   <li>{@code 01-hunt-gui-5bosses.png}: {@code /hunt} lobby GUI showing all 5 bosses including Ashvald.</li>
 *   <li>{@code 02-ashvald-phase1-front.png}: Hero 3/4 front view of Phase 1 (full 3.9m armor, 6.4m greatsword, cape, Soulslike HUD occupying ~65-75% of 1280x720 frame).</li>
 *   <li>{@code 03-ashvald-cleave-aoe.png}: Mid-attack delayed cleave / 3D slash ribbon + red ground AoE telegraph.</li>
 *   <li>{@code 04-ashvald-phase2-molten.png}: Phase 2 Molten Awakening (&le;55% HP) hero composition with incandescent blade &amp; armor glow.</li>
 *   <li>{@code 05-ashvald-closeup-detail.png}: Ultra-close upper-body detail shot of Phase 2 crown, iron mask, ribbed furnace core, spiked pauldrons, and greatsword hilt/fuller.</li>
 * </ol>
 */
public final class AshvaldBossBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 180_000L;
    private static final int EXPECTED_SCREENSHOTS = 5;
    private static final int PRE_SHOT_CLEAN_TICKS = 3;
    private static final double RED_AOE_SCAN_RADIUS = 28.0;

    // Hero & detail camera framing tuned for 1280x720 (vertical FOV ~70deg) so Ashvald's
    // 3.9m-4.2m frame occupies ~65-75% of screen height without clipping feet or 6.4m blade tip.
    private static final double PHASE1_HERO_DIST = 5.4;
    private static final double PHASE1_HERO_ANGLE_DEG = 16.0;
    private static final double PHASE1_TARGET_Y_OFFSET = 2.15;

    private static final double CLEAVE_DIST = 9.2;
    private static final double CLEAVE_ANGLE_DEG = 10.0;
    private static final double CLEAVE_TARGET_Y_OFFSET = 1.90;

    private static final double PHASE2_HERO_DIST = 5.4;
    private static final double PHASE2_HERO_ANGLE_DEG = -15.0;
    private static final double PHASE2_TARGET_Y_OFFSET = 2.15;

    private static final double CLOSEUP_DIST = 2.9;
    private static final double CLOSEUP_ANGLE_DEG = 12.0;
    private static final double CLOSEUP_TARGET_Y_OFFSET = 2.80;

    private enum Phase {
        JOIN_AND_PREPARE,
        COLOSSEUM_ARRIVE_WAIT,
        HUNT_GUI_OPEN_WAIT,
        HUNT_GUI_SHOT,
        ASHVALD_SPAWN_WAIT,
        ASHVALD_PHASE1_SHOT,
        ASHVALD_CLEAVE_WAIT,
        ASHVALD_CLEAVE_SHOT,
        ASHVALD_PHASE2_TRIGGER,
        ASHVALD_PHASE2_WAIT,
        ASHVALD_PHASE2_SHOT,
        ASHVALD_CLOSEUP_WAIT,
        ASHVALD_CLOSEUP_SHOT,
        CLEANUP_AND_FINISH,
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
    private boolean finished;
    private int failFlushTicks = -1;

    private boolean lifeModeSent;
    private boolean prepSent;
    private boolean ashvaldSelectedSent;
    private boolean phase2DamageSent;
    private int damageAttempts;

    public AshvaldBossBotScenario(
            String scenario, String outDirRaw, String host, String port, String user) {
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
                        "Hard timeout (" + HARD_TIMEOUT_MS + " ms) at phase=" + phase);
            }
            Throwable shotErr = screenshotError.getAndSet(null);
            if (shotErr != null) {
                throw new IllegalStateException(
                        "Screenshot failed: " + shotErr.getMessage(), shotErr);
            }
            if (screenshotInFlight.get() || dismissPackConfirmIfOpen(client)) {
                return;
            }
            if (!"ashvald-boss".equals(scenario)) {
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
        if (!finished) {
            failAndStop(
                    client,
                    new IllegalStateException("Unexpected disconnect at phase=" + phase));
        }
    }

    private void runTick(Minecraft client, long now) throws IOException {
        switch (phase) {
            case JOIN_AND_PREPARE -> tickJoinAndPrepare(client);
            case COLOSSEUM_ARRIVE_WAIT -> tickColosseumArriveWait(client);
            case HUNT_GUI_OPEN_WAIT -> tickHuntGuiOpenWait(client);
            case HUNT_GUI_SHOT -> tickHuntGuiShot(client, now);
            case ASHVALD_SPAWN_WAIT -> tickAshvaldSpawnWait(client);
            case ASHVALD_PHASE1_SHOT -> tickAshvaldPhase1Shot(client, now);
            case ASHVALD_CLEAVE_WAIT -> tickAshvaldCleaveWait(client);
            case ASHVALD_CLEAVE_SHOT -> tickAshvaldCleaveShot(client, now);
            case ASHVALD_PHASE2_TRIGGER -> tickAshvaldPhase2Trigger(client);
            case ASHVALD_PHASE2_WAIT -> tickAshvaldPhase2Wait(client);
            case ASHVALD_PHASE2_SHOT -> tickAshvaldPhase2Shot(client, now);
            case ASHVALD_CLOSEUP_WAIT -> tickAshvaldCloseupWait(client);
            case ASHVALD_CLOSEUP_SHOT -> tickAshvaldCloseupShot(client, now);
            case CLEANUP_AND_FINISH -> tickCleanupAndFinish(client, now);
            case DONE -> {}
        }
    }

    private void tickJoinAndPrepare(Minecraft client) {
        LocalPlayer player = client.player;
        if (client.level == null || player == null || client.gui.screen() != null) {
            return;
        }
        clearUpdateNotice();
        if (CombatHudState.get().isCombatMode()) {
            if (!lifeModeSent) {
                sendCommand(client, "combat mode life");
                lifeModeSent = true;
                subTicks = 0;
            }
            if (++subTicks > 40) {
                throw new IllegalStateException("Failed to switch to LIFE mode");
            }
            return;
        }
        CombatClientSettings settings = CombatClientSettings.get();
        if (client.gameDirectory != null) {
            settings.ensureLoaded(client.gameDirectory.toPath());
        }
        settings.resetAllHudLayouts();
        client.options.setCameraType(CameraType.FIRST_PERSON);
        if (!prepSent) {
            sendCommand(client, "hunt stop");
            sendCommand(client, "hunt arena colosseum");
            sendCommand(client, "hunt join");
            prepSent = true;
            subTicks = 0;
            tickWait = 16;
            phase = Phase.COLOSSEUM_ARRIVE_WAIT;
        }
    }

    private void tickColosseumArriveWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        boolean inColosseum = Math.abs(player.getX()) < 40.0 && Math.abs(player.getZ()) < 40.0;
        if (!inColosseum) {
            if (++subTicks == 25) {
                sendCommand(client, "hunt join");
            }
            if (subTicks > 80) {
                throw new IllegalStateException(
                        "Did not arrive in Hunt Colosseum (pos=" + player.getX() + "," + player.getZ() + ")");
            }
            return;
        }
        sendCommand(client, "gamemode survival " + user);
        sendCommand(client, "effect give " + user + " minecraft:resistance 300 4 true");
        sendCommand(client, "item replace entity " + user + " hotbar.0 with minecraft:netherite_sword");
        sendCommand(client, "tp " + user + " 0.5 64.0 13.5 180 0");
        player.getInventory().setSelectedSlot(0);
        clearHudForShot(client, true, true);
        sendCommand(client, "hunt");
        subTicks = 0;
        tickWait = 6;
        phase = Phase.HUNT_GUI_OPEN_WAIT;
    }

    private void tickHuntGuiOpenWait(Minecraft client) {
        if (!(client.gui.screen() instanceof HuntLobbyScreen lobby)) {
            if (++subTicks == 20) {
                sendCommand(client, "hunt");
            }
            if (subTicks > 60) {
                throw new IllegalStateException("/hunt stone-UI HuntLobbyScreen did not open");
            }
            return;
        }
        HuntLobbySnapshot snap = lobby.currentSnapshot();
        if (snap.bosses().size() != 5) {
            if (++subTicks > 60) {
                throw new IllegalStateException(
                        "HuntLobbyScreen expected 5 bosses, got: " + snap.bosses().size());
            }
            return;
        }
        boolean hasAshvald =
                snap.bosses().stream().anyMatch(b -> "ashvald".equalsIgnoreCase(b.id()));
        if (!hasAshvald) {
            throw new IllegalStateException("HuntLobbyScreen missing ashvald in 5 bosses");
        }
        if (!"ashvald".equalsIgnoreCase(snap.selectedBossId())) {
            if (!ashvaldSelectedSent) {
                HuntLobbyNetworking.sendAction("select:ashvald");
                ashvaldSelectedSent = true;
                tickWait = 4;
                return;
            }
            if (++subTicks > 60) {
                throw new IllegalStateException(
                        "Timed out selecting ashvald in HuntLobbyScreen (selected="
                                + snap.selectedBossId()
                                + ")");
            }
            return;
        }
        clearHudForShot(client, true, false);
        subTicks = 0;
        tickWait = 4;
        phase = Phase.HUNT_GUI_SHOT;
    }

    private void tickHuntGuiShot(Minecraft client, long now) {
        if (!(client.gui.screen() instanceof HuntLobbyScreen lobby)) {
            throw new IllegalStateException("HuntLobbyScreen closed before screenshot");
        }
        HuntLobbySnapshot snap = lobby.currentSnapshot();
        if (snap.bosses().size() != 5 || !"ashvald".equalsIgnoreCase(snap.selectedBossId())) {
            throw new IllegalStateException(
                    "HuntLobbyScreen state invalid before screenshot (bosses="
                            + snap.bosses().size()
                            + ", selected="
                            + snap.selectedBossId()
                            + ")");
        }
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, true, false);
            subTicks++;
            return;
        }
        captureScreenshot(client, "01-hunt-gui-5bosses.png");
        recordPass(
                "hunt_gui_5bosses",
                "HuntLobbyScreen stone UI verified with 5 bosses and ashvald selected",
                now);
        sendCommand(client, "tp " + user + " 0.5 64.0 12.5 facing 0.5 66.2 0.5");
        HuntLobbyNetworking.sendAction("start");
        subTicks = 0;
        tickWait = 12;
        phase = Phase.ASHVALD_SPAWN_WAIT;
    }

    private void tickAshvaldSpawnWait(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (opt.isPresent()) {
            RenderSample sample = opt.get();
            positionHeroCamera(
                    client, player, sample, PHASE1_HERO_DIST, PHASE1_HERO_ANGLE_DEG, PHASE1_TARGET_Y_OFFSET);
            if (++subTicks >= 16) {
                subTicks = 0;
                clearHudForShot(client, false, true);
                phase = Phase.ASHVALD_PHASE1_SHOT;
            }
            return;
        }
        if (++subTicks > 160) {
            throw new IllegalStateException("Timed out waiting for Ashvald FBR1 render state");
        }
    }

    private void tickAshvaldPhase1Shot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before Phase 1 screenshot");
        }
        RenderSample sample = opt.get();
        if (subTicks == 0) {
            positionHeroCamera(
                    client, player, sample, PHASE1_HERO_DIST, PHASE1_HERO_ANGLE_DEG, PHASE1_TARGET_Y_OFFSET);
        } else {
            aimAtBoss(player, sample, PHASE1_TARGET_Y_OFFSET);
        }
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, false, true);
            subTicks++;
            return;
        }
        captureScreenshot(client, "02-ashvald-phase1-front.png");
        recordPass(
                "ashvald_phase1_front",
                String.format(
                        Locale.ROOT,
                        "hp=%.0f/%.0f phase=%d motion=%d dist=%.1f",
                        sample.currentHp(),
                        sample.maxHp(),
                        sample.phase(),
                        sample.motionId(),
                        PHASE1_HERO_DIST),
                now);
        subTicks = 0;
        phase = Phase.ASHVALD_CLEAVE_WAIT;
    }

    private void tickAshvaldCleaveWait(Minecraft client) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost while waiting for cleave/AoE");
        }
        RenderSample sample = opt.get();
        aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
        boolean activeMove =
                sample.motionId() >= BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                        && sample.motionId() != BossRenderSnapshot.MOTION_DEFEAT;
        int redAoeCount = countNearbyDisplays(client, player);
        subTicks++;
        if ((activeMove && sample.motionProgress() >= 0.35f) || redAoeCount >= 4 || subTicks >= 140) {
            positionHeroCamera(
                    client, player, sample, CLEAVE_DIST, CLEAVE_ANGLE_DEG, CLEAVE_TARGET_Y_OFFSET);
            subTicks = 0;
            phase = Phase.ASHVALD_CLEAVE_SHOT;
        }
    }

    private void tickAshvaldCleaveShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before cleave/AoE screenshot");
        }
        RenderSample sample = opt.get();
        aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
        if (subTicks < 2) {
            clearHudForShot(client, false, true);
            subTicks++;
            return;
        }
        int redAoeCount = countNearbyDisplays(client, player);
        captureScreenshot(client, "03-ashvald-cleave-aoe.png");
        recordPass(
                "ashvald_cleave_aoe",
                String.format(
                        Locale.ROOT,
                        "motion=%d progress=%.2f redDisplays=%d",
                        sample.motionId(),
                        sample.motionProgress(),
                        redAoeCount),
                now);
        phase2DamageSent = false;
        damageAttempts = 0;
        subTicks = 0;
        phase = Phase.ASHVALD_PHASE2_TRIGGER;
    }

    private void tickAshvaldPhase2Trigger(Minecraft client) {
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before Phase 2 damage");
        }
        RenderSample sample = opt.get();
        if (sample.phase() >= 2 || sample.moltenIgnited()) {
            subTicks = 0;
            phase = Phase.ASHVALD_PHASE2_WAIT;
            return;
        }
        if (!phase2DamageSent || (subTicks % 20 == 0 && damageAttempts < 4)) {
            UUID uuid = sample.snapshot().entityUuid();
            double needed = Math.max(1000.0, sample.currentHp() - sample.maxHp() * 0.45);
            int dmgAmount = (int) Math.ceil(needed);
            if (uuid != null) {
                sendCommand(
                        client,
                        "damage " + uuid + " " + dmgAmount + " minecraft:player_attack by " + user);
            } else {
                sendCommand(
                        client,
                        "damage @e[type=minecraft:zombie,distance=..40,limit=1] "
                                + dmgAmount
                                + " minecraft:player_attack by "
                                + user);
            }
            phase2DamageSent = true;
            damageAttempts++;
        }
        if (++subTicks > 100) {
            throw new IllegalStateException("Ashvald did not drop below 55% HP for Phase 2");
        }
    }

    private void tickAshvaldPhase2Wait(Minecraft client) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost while waiting for Phase 2 molten ignition");
        }
        RenderSample sample = opt.get();
        positionHeroCamera(
                client, player, sample, PHASE2_HERO_DIST, PHASE2_HERO_ANGLE_DEG, PHASE2_TARGET_Y_OFFSET);
        subTicks++;
        if ((sample.phase() >= 2 || sample.moltenIgnited()) && subTicks >= 20) {
            subTicks = 0;
            phase = Phase.ASHVALD_PHASE2_SHOT;
            return;
        }
        if (subTicks > 140) {
            throw new IllegalStateException("Timed out waiting for Ashvald Phase 2 molten ignition");
        }
    }

    private void tickAshvaldPhase2Shot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before Phase 2 screenshot");
        }
        RenderSample sample = opt.get();
        if (subTicks == 0) {
            positionHeroCamera(
                    client, player, sample, PHASE2_HERO_DIST, PHASE2_HERO_ANGLE_DEG, PHASE2_TARGET_Y_OFFSET);
        } else {
            aimAtBoss(player, sample, PHASE2_TARGET_Y_OFFSET);
        }
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, false, true);
            subTicks++;
            return;
        }
        captureScreenshot(client, "04-ashvald-phase2-molten.png");
        recordPass(
                "ashvald_phase2_molten",
                String.format(
                        Locale.ROOT,
                        "hp=%.0f/%.0f phase=%d molten=%s motion=%d dist=%.1f",
                        sample.currentHp(),
                        sample.maxHp(),
                        sample.phase(),
                        sample.moltenIgnited(),
                        sample.motionId(),
                        PHASE2_HERO_DIST),
                now);
        subTicks = 0;
        phase = Phase.ASHVALD_CLOSEUP_WAIT;
    }

    private void tickAshvaldCloseupWait(Minecraft client) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost before closeup detail shot");
        }
        RenderSample sample = opt.get();
        positionHeroCamera(
                client, player, sample, CLOSEUP_DIST, CLOSEUP_ANGLE_DEG, CLOSEUP_TARGET_Y_OFFSET);
        if (++subTicks >= 6) {
            subTicks = 0;
            clearHudForShot(client, false, true);
            phase = Phase.ASHVALD_CLOSEUP_SHOT;
        }
    }

    private void tickAshvaldCloseupShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before closeup detail screenshot");
        }
        RenderSample sample = opt.get();
        if (subTicks == 0) {
            positionHeroCamera(
                    client, player, sample, CLOSEUP_DIST, CLOSEUP_ANGLE_DEG, CLOSEUP_TARGET_Y_OFFSET);
        } else {
            aimAtBoss(player, sample, CLOSEUP_TARGET_Y_OFFSET);
        }
        if (subTicks < PRE_SHOT_CLEAN_TICKS) {
            clearHudForShot(client, false, true);
            subTicks++;
            return;
        }
        captureScreenshot(client, "05-ashvald-closeup-detail.png");
        recordPass(
                "ashvald_closeup_detail",
                String.format(
                        Locale.ROOT,
                        "hp=%.0f/%.0f phase=%d molten=%s motion=%d dist=%.1f targetY=+%.2f",
                        sample.currentHp(),
                        sample.maxHp(),
                        sample.phase(),
                        sample.moltenIgnited(),
                        sample.motionId(),
                        CLOSEUP_DIST,
                        CLOSEUP_TARGET_Y_OFFSET),
                now);
        subTicks = 0;
        phase = Phase.CLEANUP_AND_FINISH;
    }

    private void tickCleanupAndFinish(Minecraft client, long now) throws IOException {
        if (subTicks == 0) {
            sendCommand(client, "hunt stop");
            sendCommand(client, "hunt leave");
            sendCommand(client, "effect clear " + user);
            subTicks = 1;
            tickWait = 12;
            return;
        }
        finished = true;
        phase = Phase.DONE;
        recordPass("cleanup_hunt_stop", "sent /hunt stop and /hunt leave", now);
        writeReport("PASS", null, now);
        failFlushTicks = 3;
    }

    // --- Helpers ---

    private void positionHeroCamera(
            Minecraft client,
            LocalPlayer player,
            RenderSample sample,
            double dist,
            double angleOffsetDeg,
            double targetYOffset) {
        double rad = Math.toRadians(sample.renderYawDeg() + angleOffsetDeg);
        double fwdX = -Math.sin(rad);
        double fwdZ = Math.cos(rad);
        double camX = sample.renderX() + fwdX * dist;
        // Grounded at boss floor level (+0.05) so player eye height (~+1.67) creates a heroic low-angle
        // perspective without mid-air falling jitter between teleport and screenshot capture.
        double camY = sample.renderY() + 0.05;
        double camZ = sample.renderZ() + fwdZ * dist;
        double targetY = sample.renderY() + targetYOffset;
        sendCommand(
                client,
                String.format(
                        Locale.ROOT,
                        "tp %s %.2f %.2f %.2f facing %.2f %.2f %.2f",
                        user,
                        camX,
                        camY,
                        camZ,
                        sample.renderX(),
                        targetY,
                        sample.renderZ()));
        aimAtBoss(player, sample, targetYOffset);
    }

    private static void aimAtBoss(LocalPlayer player, RenderSample sample, double targetYOffset) {
        aimAt(player, new Vec3(sample.renderX(), sample.renderY() + targetYOffset, sample.renderZ()));
    }

    private static void aimAt(LocalPlayer player, Vec3 target) {
        if (player == null) {
            return;
        }
        Vec3 eye = player.getEyePosition();
        double dx = target.x - eye.x;
        double dy = target.y - eye.y;
        double dz = target.z - eye.z;
        float yaw = (float) (Math.atan2(dz, dx) * (180.0 / Math.PI)) - 90.0f;
        float pitch = (float) -(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * (180.0 / Math.PI));
        player.setYRot(yaw);
        player.setYHeadRot(yaw);
        player.setXRot(pitch);
    }

    private static int countNearbyDisplays(Minecraft client, LocalPlayer player) {
        if (client.level == null || player == null) {
            return 0;
        }
        int count = 0;
        double maxSq = RED_AOE_SCAN_RADIUS * RED_AOE_SCAN_RADIUS;
        for (var entity : client.level.entitiesForRendering()) {
            if (entity instanceof Display && entity.distanceToSqr(player) <= maxSq) {
                count++;
            }
        }
        return count;
    }

    private static AbstractContainerScreen<?> requireOpenContainerWithTitle(
            Minecraft client, String needle) {
        if (client == null || client.gui == null) {
            return null;
        }
        Screen screen = client.gui.screen();
        if (screen instanceof AbstractContainerScreen<?> container) {
            String title = container.getTitle().getString();
            if (title.contains(needle)) {
                return container;
            }
        }
        return null;
    }

    private static Slot slotAtIndex(AbstractContainerScreen<?> screen, int idx) {
        var slots = screen.getMenu().slots;
        if (idx < 0 || idx >= slots.size()) {
            return null;
        }
        return slots.get(idx);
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

    private void failAndStop(Minecraft client, Throwable t) {
        if (finished) {
            return;
        }
        finished = true;
        long now = System.currentTimeMillis();
        String msg = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
        LOG.error("AshvaldBossBotScenario failed at phase={}: {}", phase, msg, t);
        try {
            if (client != null && client.getConnection() != null
                    && client.getConnection().getConnection().isConnected()) {
                closeCurrentScreen(client);
                client.getConnection().sendCommand("hunt stop");
                client.getConnection().sendCommand("hunt leave");
                client.getConnection().sendCommand("effect clear " + user);
            }
        } catch (Throwable ignored) {
        }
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
        failFlushTicks = 3;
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

    private void captureScreenshot(Minecraft client, String fileName) {
        Path outPath = resolveOutDir(client).resolve(fileName);
        screenshotInFlight.set(true);
        Screenshot.takeScreenshot(
                client.gameRenderer.mainRenderTarget(),
                img -> {
                    try (NativeImage nativeImage = img) {
                        Files.createDirectories(outPath.getParent());
                        nativeImage.writeToFile(outPath);
                        long size = Files.size(outPath);
                        screenshots.add(
                                new ScreenshotRecord(fileName, outPath.toAbsolutePath().toString(), size));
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
        boolean allExpectedNonEmpty =
                screenshots.size() == EXPECTED_SCREENSHOTS
                        && screenshots.stream().allMatch(s -> s.bytes() > 0L);
        boolean pass = "PASS".equals(status) && allExpectedNonEmpty;
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n");
        sb.append("  \"scenario\": \"").append(escapeJson(scenario)).append("\",\n");
        sb.append("  \"pass\": ").append(pass).append(",\n");
        sb.append("  \"status\": \"").append(pass ? "PASS" : "FAIL").append("\",\n");
        sb.append("  \"user\": \"").append(escapeJson(user)).append("\",\n");
        sb.append("  \"target\": \"").append(escapeJson(host + ":" + port)).append("\",\n");
        sb.append("  \"error\": ").append(error == null ? "null" : "\"" + escapeJson(error) + "\"").append(",\n");
        sb.append("  \"startedAtMs\": ").append(startedAtMs).append(",\n");
        sb.append("  \"finishedAtMs\": ").append(now).append(",\n");
        sb.append("  \"elapsedMs\": ").append(Math.max(0L, now - startedAtMs)).append(",\n");
        sb.append("  \"metrics\": { \"screenshotsCount\": ").append(screenshots.size())
                .append(", \"expectedScreenshots\": ").append(EXPECTED_SCREENSHOTS).append(" },\n");
        sb.append("  \"steps\": [\n");
        for (int i = 0; i < stepResults.size(); i++) {
            StepResult step = stepResults.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(step.name()))
                    .append("\", \"status\": \"").append(escapeJson(step.status()))
                    .append("\", \"detail\": \"").append(escapeJson(step.detail()))
                    .append("\", \"durationMs\": ").append(step.durationMs()).append(" }");
            sb.append(i + 1 < stepResults.size() ? ",\n" : "\n");
        }
        sb.append("  ],\n  \"screenshots\": [\n");
        for (int i = 0; i < screenshots.size(); i++) {
            ScreenshotRecord shot = screenshots.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(shot.name()))
                    .append("\", \"path\": \"").append(escapeJson(shot.path()))
                    .append("\", \"bytes\": ").append(shot.bytes()).append(" }");
            sb.append(i + 1 < screenshots.size() ? ",\n" : "\n");
        }
        sb.append("  ]\n}\n");
        Files.writeString(reportPath, sb.toString(), StandardCharsets.UTF_8);
        LOG.info("Wrote Ashvald clientBot report to {} (pass={})", reportPath, pass);
    }

    private boolean dismissPackConfirmIfOpen(Minecraft client) {
        Screen active = client.gui.screen();
        if (active == null || !active.getClass().getName().contains("PackConfirm")) {
            return false;
        }
        for (AbstractWidget widget : Screens.getWidgets(active)) {
            if (widget instanceof Button button) {
                String label = button.getMessage().getString().toLowerCase(Locale.ROOT);
                if (label.contains("いいえ") || label.contains("拒否") || label.contains("no")
                        || label.contains("decline") || label.contains("キャンセル") || label.contains("cancel")) {
                    button.onPress(
                            new MouseButtonEvent(
                                    button.getX() + button.getWidth() * 0.5,
                                    button.getY() + button.getHeight() * 0.5,
                                    new MouseButtonInfo(0, 0)));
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

    private static void clearUpdateNotice() {
        CompanionHudState.get().setClientUpdateNotice("");
    }

    private static void clearHudForShot(Minecraft client, boolean clearOverlay, boolean clearCenterTitle) {
        clearUpdateNotice();
        if (client != null && client.gui != null && client.gui.toastManager() != null) {
            client.gui.toastManager().clear();
        }
        if (client != null && client.gui != null && client.gui.hud != null) {
            if (client.gui.hud.getChat() != null) {
                client.gui.hud.getChat().clearMessages(false);
            }
            if (clearOverlay) {
                client.gui.hud.setOverlayMessage(Component.empty(), false);
            }
            if (clearCenterTitle) {
                client.gui.hud.clearTitles();
                client.gui.hud.setTitle(Component.empty());
                client.gui.hud.setSubtitle(Component.empty());
            }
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
