package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.boss.BossRenderClientState;
import dev.fugu.companion.client.boss.BossRenderClientState.RenderSample;
import dev.fugu.companion.client.boss.BossRenderSnapshot;
import dev.fugu.companion.client.boss.AshvaldZone;
import dev.fugu.companion.fabric.client.boss.AshvaldZoneRenderer;
import dev.fugu.companion.client.boss.HuntLobbySnapshot;
import dev.fugu.companion.fabric.client.boss.AshvaldBossRenderer;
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
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Automated Batch B-209 real-client OpenGL verification scenario for Ashvald ("灰燼の覇王・アシュヴァルド").
 *
 * <p>Captures 6 verification screenshots:
 * <ol>
 *   <li>{@code 01-hunt-gui-5bosses.png}: {@code /hunt} lobby GUI showing all 5 bosses including Ashvald (Ashvald selected).</li>
 *   <li>{@code 02-ashvald-phase1-front.png}: Hero 3/4 front view of Phase 1, captured only while
 *       {@code motionId == MOTION_IDLE} (0, shoulder-carried stance, full 4.20m frame). The boss is
 *       temporarily NoAI-frozen via a bot command for this shot and restored right after capture.</li>
 *   <li>{@code 03-ashvald-cleave-aoe.png}: First delayed-cleave 220° sweep mid-stroke (right-high
 *       to front-left), captured only while {@code motionId == MOTION_DELAYED_CLEAVE} at
 *       progress 18.0/58..22.6/58 (p≈0.310..0.390, strictly before the 23t first impact at
 *       23/58=0.39655) with the first 220° cone (8.5m/110°, 23t) drawn and a continuous trail
 *       ribbon ({@code AshvaldBossRenderer.lastTrailQuadCount() >= 6}), before the first impact's
 *       shockwave/crack decals overlap the floor AoE.</li>
 *   <li>{@code 04-ashvald-phase2-molten.png}: Phase 2 Molten Awakening (&le;55% HP) hero composition with incandescent blade, furnace core &amp; armor glow.</li>
 *   <li>{@code 05-ashvald-closeup-detail.png}: Close-up of crown, glowing eyes, slit, furnace core / rib cage, left-shoulder chain and torso seams.</li>
 *   <li>{@code 06-ashvald-back-cape.png}: Rear 3/4 view verifying the 4-segment tattered cape, spine blade, shoulder-carried greatsword back and gap-free rear joins.</li>
 * </ol>
 */
public final class AshvaldBossBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final int EXPECTED_SCREENSHOTS = 6;
    // Ticks spent in each *_SHOT phase with NO commands sent (local aim only), clearing
    // chat/action-bar every tick so /tp and data-merge responses settle before capture.
    private static final int PRE_SHOT_CLEAN_TICKS = 5;
    private static final int IGNITE_CLEAN_TICKS = 2;
    private static final int SPAWN_IDLE_TIMEOUT_TICKS = 300;
    private static final int IDLE_STABLE_TICKS = 4;
    private static final int CLEAVE_WAIT_TIMEOUT_TICKS = 1600;
    // First 220° sweep: windup p=0.00..0.22, tremor hold p=0.22..0.28, active sweep
    // p=0.28..23/58 (0.39655); capture mid-stroke at ticks 18.0..22.6 (p≈0.310..0.390),
    // strictly before the 23t first impact at 23/58 so HuntAim.face never fires first,
    // while the blade tip is still connected to the slash arc and the 220° floor AoE is unobstructed.
    private static final float CLEAVE_PROGRESS_MIN = 18.0f / 58.0f;
    private static final float CLEAVE_PROGRESS_MAX = 22.6f / 58.0f;
    // While MOTION_IDLE in ASHVALD_CLEAVE_WAIT, stand ~4.5m in front of the boss (clamped
    // inside the 10m arena radius) when it is >7m away or no attack has started for 60 ticks,
    // so vanilla aggro reliably triggers DELAYED_CLEAVE instead of idling to timeout.
    private static final double CLEAVE_AGGRO_DIST = 4.5;
    private static final double CLEAVE_AGGRO_MAX_BOSS_DIST = 7.0;
    private static final int CLEAVE_IDLE_REPOSITION_TICKS = 60;
    private static final double CLEAVE_ARENA_RADIUS = 10.0;
    private static final int CLEAVE_REPOSITION_COOLDOWN_TICKS = 20;
    private static final int PHASE2_WAIT_TIMEOUT_TICKS = 240;
    private static final int DETAIL_WAIT_TIMEOUT_TICKS = 240;

    // Hero & detail camera framing tuned for 1280x720 (vertical FOV ~70deg) so Ashvald's
    // 4.20m frame occupies ~70% of screen height without clipping feet or the 6.20m blade.
    private static final double PHASE1_HERO_DIST = 8.2;
    private static final double PHASE1_HERO_ANGLE_DEG = 26.0;
    private static final double PHASE1_TARGET_Y_OFFSET = 2.45;

    private static final double CLEAVE_DIST = 10.2;
    private static final double CLEAVE_ANGLE_DEG = -16.0;
    private static final double CLEAVE_TARGET_Y_OFFSET = 2.40;

    // Phase 2 hero: near-frontal full body so face, furnace core and planted/molten blade read together.
    private static final double PHASE2_HERO_DIST = 9.0;
    private static final double PHASE2_HERO_ANGLE_DEG = -22.0;
    private static final double PHASE2_TARGET_Y_OFFSET = 2.45;

    // Close-up: framed between furnace core (~+3.0m) and masked face (~+3.9m).
    private static final double CLOSEUP_DIST = 4.6;
    private static final double CLOSEUP_ANGLE_DEG = -14.0;
    private static final double CLOSEUP_TARGET_Y_OFFSET = 2.85;

    // Rear 3/4: centred on the 4-segment cape hanging from the shoulders.
    private static final double BACK_DIST = 6.8;
    private static final double BACK_ANGLE_DEG = 152.0;
    private static final double BACK_TARGET_Y_OFFSET = 2.45;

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
        ASHVALD_BACK_WAIT,
        ASHVALD_BACK_SHOT,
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
    private int spawnPrepTicks;
    private int arenaRetries;
    private boolean ashvaldSelectedSent;
    private boolean phase2DamageSent;
    private int damageAttempts;
    // *_SHOT clean ticks (separate from subTicks, which keeps counting the WAIT budget
    // across shot retries so a failed verification cannot loop forever).
    private int cleanTicks;
    private int idleStableTicks;
    private int cleaveNoCmdTicks;
    private int cleaveIdleTicks;
    private int cleaveRepositionCooldownTicks;
    private boolean phase1AngleFallbackApplied;
    private UUID frozenBossUuid;
    private boolean bossFreezeActive;
    private boolean playerInvisibilityActive;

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
            case ASHVALD_BACK_WAIT -> tickAshvaldBackWait(client);
            case ASHVALD_BACK_SHOT -> tickAshvaldBackShot(client, now);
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
        // real-client-test.ps1 asynchronously gives the initial kit and teleports
        // the bot. Joining before that teleport can move it out of the arena again.
        if (!player.getInventory().getItem(0).is(Items.DIAMOND_SWORD)
                || Math.abs(player.getX() - 10000.5) > 2 || Math.abs(player.getZ() - 10000.5) > 2) {
            if (++spawnPrepTicks > 400) {
                throw new IllegalStateException("RCON survival kit / spawn preparation missing");
            }
            return;
        }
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
        sendCommand(client, "effect give " + user + " minecraft:fire_resistance 300 0 true");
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
        if (!snap.inArena()) {
            if (++arenaRetries > 2) {
                throw new IllegalStateException("Hunt lobby did not confirm arena entry");
            }
            closeCurrentScreen(client);
            sendCommand(client, "hunt join");
            subTicks = 0;
            tickWait = 16;
            ashvaldSelectedSent = false;
            phase = Phase.COLOSSEUM_ARRIVE_WAIT;
            return;
        }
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
        if (!snap.inArena() || snap.bosses().size() != 5 || !"ashvald".equalsIgnoreCase(snap.selectedBossId())) {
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
        if (opt.isEmpty()) {
            if (++subTicks > SPAWN_IDLE_TIMEOUT_TICKS) {
                throw new IllegalStateException("Timed out waiting for Ashvald FBR1 render state");
            }
            return;
        }
        RenderSample sample = opt.get();
        if (frozenBossUuid == null) {
            frozenBossUuid = sample.snapshot().entityUuid();
        }
        // Temporarily freeze the boss (NoAI) via bot command so a genuine motion=0
        // shoulder-carry idle can be captured; the server re-enables AI on cast release,
        // so re-apply periodically while waiting. Restored right after the 02 shot
        // (and on failure) via restoreBossFreeze().
        if (!bossFreezeActive || subTicks % 10 == 0) {
            sendBossFreezeCommand(client, true);
            bossFreezeActive = true;
        }
        // Boss is NoAI-frozen here, so hiding the first-person arm cannot break its tracking.
        givePlayerInvisibility(client);
        // Select the empty slot here (not first in Phase 1 shot): switching slots resets
        // attackStrengthTicker and would paint the vanilla crosshair cooldown bar over
        // Ashvald in Shot 02. Early selection lets it fully recharge during the wait.
        selectEmptyHotbarSlot(player);
        double relAngle = cameraAngleOffsetDeg(player, sample);
        double camDist = Math.hypot(player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
        if (!phase1AngleFallbackApplied && subTicks >= 25 && Math.abs(relAngle) > 40.0) {
            // Front framing still not reached (e.g. arena wall interference): flip to the
            // opposite flank (-26.0) once and retry from there instead of looping on +26.0.
            phase1AngleFallbackApplied = true;
            idleStableTicks = 0;
        }
        double heroAngleDeg = phase1AngleFallbackApplied ? -26.0 : PHASE1_HERO_ANGLE_DEG;
        positionHeroCamera(
                client, player, sample, PHASE1_HERO_DIST, heroAngleDeg, PHASE1_TARGET_Y_OFFSET);
        if (sample.motionId() == BossRenderSnapshot.MOTION_IDLE
                && sample.phase() == 1
                && Math.abs(relAngle) <= 38.0
                && Math.abs(camDist - PHASE1_HERO_DIST) <= 1.8) {
            idleStableTicks++;
        } else {
            idleStableTicks = 0;
        }
        subTicks++;
        if (idleStableTicks >= IDLE_STABLE_TICKS) {
            idleStableTicks = 0;
            cleanTicks = 0;
            phase = Phase.ASHVALD_PHASE1_SHOT;
            return;
        }
        if (subTicks > SPAWN_IDLE_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for Ashvald motion=0 idle (lastMotion="
                            + sample.motionId()
                            + ", phase="
                            + sample.phase()
                            + ")");
        }
    }

    private void tickAshvaldPhase1Shot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before Phase 1 screenshot");
        }
        RenderSample sample = opt.get();
        // No commands are sent in this phase (local aim only): the last /tp and
        // data-merge responses arrive during these clean ticks and are cleared.
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, PHASE1_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        // Empty-slot switch resets the attack ticker; wait (capped) until the vanilla
        // crosshair cooldown bar is fully charged so it never overlays Shot 02.
        if (player.getAttackStrengthScale(0.0f) < 0.99f && cleanTicks < PRE_SHOT_CLEAN_TICKS + 15) {
            cleanTicks++;
            return;
        }
        if (cleanTicks < PRE_SHOT_CLEAN_TICKS) {
            cleanTicks++;
            if (sample.motionId() != BossRenderSnapshot.MOTION_IDLE) {
                cleanTicks = 0;
                idleStableTicks = 0;
                phase = Phase.ASHVALD_SPAWN_WAIT;
            }
            return;
        }
        if (sample.motionId() != BossRenderSnapshot.MOTION_IDLE || sample.phase() != 1) {
            cleanTicks = 0;
            idleStableTicks = 0;
            phase = Phase.ASHVALD_SPAWN_WAIT;
            return;
        }
        double relAngle = cameraAngleOffsetDeg(player, sample);
        double camDist = Math.hypot(player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
        if (Math.abs(relAngle) > 42.0 || Math.abs(camDist - PHASE1_HERO_DIST) > 2.2) {
            cleanTicks = 0;
            idleStableTicks = 0;
            phase = Phase.ASHVALD_SPAWN_WAIT;
            return;
        }
        captureScreenshot(client, "02-ashvald-phase1-front.png");
        restoreBossFreeze(client);
        // Restore visibility together with the boss AI so it can track/attack the player again.
        clearPlayerInvisibility(client);
        recordPass(
                "ashvald_phase1_front",
                String.format(
                        Locale.ROOT,
                        "hp=%.0f/%.0f phase=%d motion=%d (MOTION_IDLE shoulder-carry required) dist=%.1f relAngle=%.1f camDist=%.1f unfreezeSent=true",
                        sample.currentHp(),
                        sample.maxHp(),
                        sample.phase(),
                        sample.motionId(),
                        PHASE1_HERO_DIST,
                        relAngle,
                        camDist),
                now);
        LOG.info(
                "Ashvald 02 phase1 shot: motion={} phase={} hp={}/{} dist={} (unfreeze sent)",
                sample.motionId(),
                sample.phase(),
                sample.currentHp(),
                sample.maxHp(),
                PHASE1_HERO_DIST);
        subTicks = 0;
        cleanTicks = 0;
        cleaveNoCmdTicks = 0;
        cleaveIdleTicks = 0;
        cleaveRepositionCooldownTicks = 0;
        phase = Phase.ASHVALD_CLEAVE_WAIT;
    }

    private void tickAshvaldCleaveWait(Minecraft client) {
        LocalPlayer player = client.player;
        long now = System.currentTimeMillis();
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost while waiting for cleave slash arc");
        }
        RenderSample sample = opt.get();
        boolean idle = sample.motionId() == BossRenderSnapshot.MOTION_IDLE;
        if (idle) {
            // Cleave aborted/missed before the 03 shot: restore visibility so vanilla AI
            // can retarget the player and drive the next cleave attempt.
            clearPlayerInvisibility(client);
            cleaveIdleTicks++;
        } else {
            cleaveIdleTicks = 0;
        }
        if (cleaveRepositionCooldownTicks > 0) {
            cleaveRepositionCooldownTicks--;
        }
        if (sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                && sample.motionProgress() < 0.22f) {
            cleaveNoCmdTicks = 0;
            givePlayerInvisibility(client);
            positionHeroCamera(
                    client, player, sample, CLEAVE_DIST, CLEAVE_ANGLE_DEG, CLEAVE_TARGET_Y_OFFSET);
        } else if (idle) {
            double bossDist = Math.hypot(
                    player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
            boolean bossTooFar = bossDist > CLEAVE_AGGRO_MAX_BOSS_DIST;
            boolean idleTooLong = cleaveIdleTicks >= CLEAVE_IDLE_REPOSITION_TICKS;
            if (cleaveRepositionCooldownTicks == 0 && (bossTooFar || idleTooLong)) {
                // Stand ~4.5m in front of the boss (clamped inside the 10m arena radius),
                // throttled to one reposition per cooldown window, so vanilla aggro reliably
                // triggers DELAYED_CLEAVE instead of idling until the wait timeout.
                teleportToCleaveAggroPosition(client, sample);
                cleaveNoCmdTicks = 0;
                cleaveIdleTicks = 0;
                cleaveRepositionCooldownTicks = CLEAVE_REPOSITION_COOLDOWN_TICKS;
            } else {
                cleaveNoCmdTicks++;
                aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
                clearHudForShot(client, true, true);
            }
        } else {
            // No commands from here on (cleave progress >= 0.22): local aim and chat
            // clearing only, so cleaveNoCmdTicks >= 4 well before p=0.31 and chat is
            // long gone by the mid-stroke capture window.
            cleaveNoCmdTicks++;
            aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
            clearHudForShot(client, true, true);
        }
        subTicks++;
        // Mandatory evidence for the 03 shot: the cleave motion itself AND live slash-trail
        // quads from the renderer. No timeout fallback shot (that would be a false PASS).
        // Capture in this same tick when already command-free for >= 4 ticks: losing a tick
        // via ASHVALD_CLEAVE_SHOT can cross the 23t impact (p=23/58), after which HuntAim.face
        // has rotated the boss and the blade detaches from the ribbon.
        if (isCleaveArcVisible(sample) && cleaveNoCmdTicks >= 4) {
            selectEmptyHotbarSlot(player);
            aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
            clearHudForShot(client, true, true);
            captureCleaveScreenshot(client, sample, now);
            return;
        }
        if (isCleaveArcVisible(sample)) {
            cleanTicks = 0;
            phase = Phase.ASHVALD_CLEAVE_SHOT;
            return;
        }
        if (subTicks > CLEAVE_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                             "Timed out waiting for cleave slash arc (lastMotion=%d lastProgress=%.2f lastTrailQuadCount=%d zone=%s)",
                            sample.motionId(),
                            sample.motionProgress(),
                            AshvaldBossRenderer.lastTrailQuadCount(), AshvaldZoneRenderer.lastDrawn()));
        }
    }

    // Teleport ~4.5m in front of the boss (angle offset 0, same forward convention as
    // positionHeroCamera), clamped inside the 10m arena radius around the centre (0.5, 0.5).
    private void teleportToCleaveAggroPosition(Minecraft client, RenderSample sample) {
        double rad = Math.toRadians(sample.renderYawDeg());
        double camX = sample.renderX() + -Math.sin(rad) * CLEAVE_AGGRO_DIST;
        double camZ = sample.renderZ() + Math.cos(rad) * CLEAVE_AGGRO_DIST;
        double dx = camX - 0.5;
        double dz = camZ - 0.5;
        double distFromCentre = Math.hypot(dx, dz);
        if (distFromCentre > CLEAVE_ARENA_RADIUS) {
            double scale = CLEAVE_ARENA_RADIUS / distFromCentre;
            camX = 0.5 + dx * scale;
            camZ = 0.5 + dz * scale;
        }
        double camY = sample.renderY() + 0.05;
        double targetY = sample.renderY() + CLEAVE_TARGET_Y_OFFSET;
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
    }

    private static boolean isCleaveArcVisible(RenderSample sample) {
        AshvaldZone zone = AshvaldZoneRenderer.lastDrawn();
        return zone != null && zone.shape() == AshvaldZone.Shape.CONE
                && zone.size() == 8.5 && zone.secondary() == 110 && zone.durationTicks() == 23
                && zone.elapsedTicks() < zone.durationTicks()
                && sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                && sample.motionProgress() >= CLEAVE_PROGRESS_MIN
                && sample.motionProgress() <= CLEAVE_PROGRESS_MAX
                && AshvaldBossRenderer.lastTrailQuadCount() >= 6;
    }

    // Shot-phase gate: strict first-cone window above, plus a 1-tick grace to p=22.8/58
    // for a sample arriving one tick after the WAIT transition (still strictly before the
    // 23t impact at 23/58=0.39655, so HuntAim.face never fires before the shot; only
    // shape==CONE is re-checked in the fallback). Motion, progress ceiling, and the
    // continuous-trail requirement still guard against a false PASS; no timeout fallback shot.
    private static boolean isCleaveShotReady(RenderSample sample) {
        if (isCleaveArcVisible(sample)) {
            return true;
        }
        AshvaldZone zone = AshvaldZoneRenderer.lastDrawn();
        return sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                && sample.motionProgress() >= CLEAVE_PROGRESS_MIN
                && sample.motionProgress() <= 22.8f / 58.0f
                && AshvaldBossRenderer.lastTrailQuadCount() >= 6
                && zone != null && zone.shape() == AshvaldZone.Shape.CONE;
    }

    private void tickAshvaldCleaveShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before cleave screenshot");
        }
        RenderSample sample = opt.get();
        // No commands are sent in this phase (local aim only) so no /tp chat lands in the shot.
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (!isCleaveShotReady(sample)) {
            cleanTicks = 0;
            phase = Phase.ASHVALD_CLEAVE_WAIT;
            return;
        }
        // The mid-stroke window is ticks 18.0..22.6 (shot-phase ceiling 22.8/58, strictly
        // before the 23t impact): shoot immediately when chat has already been command-free
        // for >= 4 ticks (0 clean ticks), otherwise allow at most 1 clean tick.
        int requiredCleanTicks = cleaveNoCmdTicks >= 4 ? 0 : 1;
        if (cleanTicks < requiredCleanTicks) {
            cleanTicks++;
            cleaveNoCmdTicks++;
            return;
        }
        captureCleaveScreenshot(client, sample, now);
    }

    private void captureCleaveScreenshot(Minecraft client, RenderSample sample, long now) {
        int trailQuadCount = AshvaldBossRenderer.lastTrailQuadCount();
        captureScreenshot(client, "03-ashvald-cleave-aoe.png");
        recordPass(
                "ashvald_cleave_aoe",
                String.format(
                        Locale.ROOT,
                        "motion=%d progress=%.2f trailQuadCount=%d zone=%s",
                        sample.motionId(),
                        sample.motionProgress(),
                        trailQuadCount, AshvaldZoneRenderer.lastDrawn()),
                now);
        LOG.info(
                "Ashvald 03 cleave shot: motion={} progress={} trailQuadCount={}",
                sample.motionId(),
                sample.motionProgress(),
                trailQuadCount);
        phase2DamageSent = false;
        damageAttempts = 0;
        subTicks = 0;
        cleanTicks = 0;
        cleaveNoCmdTicks = 0;
        cleaveIdleTicks = 0;
        cleaveRepositionCooldownTicks = 0;
        phase = Phase.ASHVALD_PHASE2_TRIGGER;
    }

    private void tickAshvaldPhase2Trigger(Minecraft client) {
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before Phase 2 damage");
        }
        RenderSample sample = opt.get();
        if (!phase2DamageSent && sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE) {
            if (sample.motionProgress() < 0.65f) {
                return;
            }
            if (AshvaldZoneRenderer.lastDrawn() != null) {
                throw new IllegalStateException("Cleave warning persisted beyond the second hit");
            }
        }
        if (sample.phase() >= 2 || sample.moltenIgnited()) {
            subTicks = 0;
            phase = Phase.ASHVALD_PHASE2_WAIT;
            return;
        }
        if (!phase2DamageSent || (subTicks % 20 == 0 && damageAttempts < 4)) {
            UUID uuid = sample.snapshot().entityUuid();
            double needed = Math.max(1000.0, sample.currentHp() - sample.maxHp() * 0.45);
            int dmgAmount = (int) Math.ceil(needed);
            if (!frozenBossUuid.equals(uuid)) {
                throw new IllegalStateException("Encounter changed before awakening");
            }
            sendCommand(client, "damage " + uuid + " " + dmgAmount + " minecraft:player_attack by " + user);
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
        givePlayerInvisibility(client);
        positionHeroCamera(
                client, player, sample, PHASE2_HERO_DIST, PHASE2_HERO_ANGLE_DEG, PHASE2_TARGET_Y_OFFSET);
        subTicks++;
        // Frame the close-up and rear before the 52t shockwave lights the player on fire.
        boolean ignitePeak = sample.motionId() == BossRenderSnapshot.MOTION_PHASE2_IGNITE
                && sample.motionProgress() >= 0.54f;
        if (sample.phase() >= 2 && sample.moltenIgnited() && ignitePeak) {
            cleanTicks = 0;
            phase = Phase.ASHVALD_PHASE2_SHOT;
            return;
        }
        if (subTicks > PHASE2_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "Timed out waiting for Ashvald Phase 2 molten ignition (phase=%d molten=%s motion=%d progress=%.2f)",
                            sample.phase(),
                            sample.moltenIgnited(),
                            sample.motionId(),
                            sample.motionProgress()));
        }
    }

    private void tickAshvaldPhase2Shot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before Phase 2 screenshot");
        }
        RenderSample sample = opt.get();
        // No commands in this phase: local aim + chat/action-bar clearing only, so the
        // last /tp response cannot land on the captured frame.
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, PHASE2_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (cleanTicks < IGNITE_CLEAN_TICKS) {
            cleanTicks++;
            return;
        }
        double relAngle = cameraAngleOffsetDeg(player, sample);
        if (sample.phase() < 2
                || !sample.moltenIgnited() || sample.motionId() != BossRenderSnapshot.MOTION_PHASE2_IGNITE
                || Math.abs(relAngle) > 50.0) {
            cleanTicks = 0;
            phase = Phase.ASHVALD_PHASE2_WAIT;
            return;
        }
        captureScreenshot(client, "04-ashvald-phase2-molten.png");
        recordPass(
                "ashvald_phase2_molten",
                String.format(
                        Locale.ROOT,
                        "hp=%.0f/%.0f phase=%d molten=%s motion=%d progress=%.2f dist=%.1f relAngle=%.1f",
                        sample.currentHp(),
                        sample.maxHp(),
                        sample.phase(),
                        sample.moltenIgnited(),
                        sample.motionId(),
                        sample.motionProgress(),
                        PHASE2_HERO_DIST,
                        relAngle),
                now);
        subTicks = 0;
        cleanTicks = 0;
        phase = Phase.ASHVALD_CLOSEUP_WAIT;
    }

    private void tickAshvaldCloseupWait(Minecraft client) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost before closeup detail shot");
        }
        RenderSample sample = opt.get();
        givePlayerInvisibility(client);
        positionHeroCamera(
                client, player, sample, CLOSEUP_DIST, CLOSEUP_ANGLE_DEG, CLOSEUP_TARGET_Y_OFFSET);
        subTicks++;
        if (subTicks > DETAIL_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for Ashvald closeup framing (phase="
                            + sample.phase()
                            + ", motion="
                            + sample.motionId()
                            + ")");
        }
        if (subTicks >= 3) {
            cleanTicks = 0;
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
        // No commands in this phase (local aim only) + chat cleared every tick, so no
        // /tp text overlaps the face / furnace-core framing.
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, CLOSEUP_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (cleanTicks < IGNITE_CLEAN_TICKS) {
            cleanTicks++;
            return;
        }
        double relAngle = cameraAngleOffsetDeg(player, sample);
        if (sample.phase() < 2 || !sample.moltenIgnited() || Math.abs(relAngle) > 45.0) {
            // Boss turned away during the clean ticks: reposition and retry the framing.
            cleanTicks = 0;
            phase = Phase.ASHVALD_CLOSEUP_WAIT;
            return;
        }
        captureScreenshot(client, "05-ashvald-closeup-detail.png");
        recordPass(
                "ashvald_closeup_detail",
                String.format(
                        Locale.ROOT,
                        "hp=%.0f/%.0f phase=%d molten=%s motion=%d dist=%.1f targetY=+%.2f relAngle=%.1f",
                        sample.currentHp(),
                        sample.maxHp(),
                        sample.phase(),
                        sample.moltenIgnited(),
                        sample.motionId(),
                        CLOSEUP_DIST,
                        CLOSEUP_TARGET_Y_OFFSET,
                        relAngle),
                now);
        subTicks = 0;
        cleanTicks = 0;
        phase = Phase.ASHVALD_BACK_WAIT;
    }

    private void tickAshvaldBackWait(Minecraft client) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(System.currentTimeMillis());
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost before back cape shot");
        }
        RenderSample sample = opt.get();
        givePlayerInvisibility(client);
        positionHeroCamera(
                client, player, sample, BACK_DIST, BACK_ANGLE_DEG, BACK_TARGET_Y_OFFSET);
        subTicks++;
        if (subTicks > DETAIL_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for Ashvald back-cape framing (phase="
                            + sample.phase()
                            + ", motion="
                            + sample.motionId()
                            + ")");
        }
        if (subTicks >= 3) {
            cleanTicks = 0;
            phase = Phase.ASHVALD_BACK_SHOT;
        }
    }

    private void tickAshvaldBackShot(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state missing before back cape screenshot");
        }
        RenderSample sample = opt.get();
        // No commands in this phase (local aim only) + chat cleared every tick, so no
        // /tp text overlaps the rear cape framing.
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, BACK_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (cleanTicks < IGNITE_CLEAN_TICKS) {
            cleanTicks++;
            return;
        }
        double relAngle = cameraAngleOffsetDeg(player, sample);
        if (Math.abs(relAngle) < 125.0) {
            // Boss turned toward the camera (e.g. a cast started facing the player):
            // reposition behind it and retry instead of captioning a front view as the cape shot.
            cleanTicks = 0;
            phase = Phase.ASHVALD_BACK_WAIT;
            return;
        }
        captureScreenshot(client, "06-ashvald-back-cape.png");
        recordPass(
                "ashvald_back_cape",
                String.format(
                        Locale.ROOT,
                        "hp=%.0f/%.0f phase=%d molten=%s motion=%d dist=%.1f angle=%.1f targetY=+%.2f relAngle=%.1f",
                        sample.currentHp(),
                        sample.maxHp(),
                        sample.phase(),
                        sample.moltenIgnited(),
                        sample.motionId(),
                        BACK_DIST,
                        BACK_ANGLE_DEG,
                        BACK_TARGET_Y_OFFSET,
                        relAngle),
                now);
        subTicks = 0;
        cleanTicks = 0;
        phase = Phase.CLEANUP_AND_FINISH;
    }

    private void tickCleanupAndFinish(Minecraft client, long now) throws IOException {
        if (subTicks == 0) {
            sendCommand(client, "hunt stop");
            sendCommand(client, "hunt leave");
            sendCommand(client, "effect clear " + user);
            playerInvisibilityActive = false;
            subTicks = 1;
            tickWait = 12;
            return;
        }
        if (BossRenderClientState.get().isActive() || AshvaldZoneRenderer.lastDrawn() != null) {
            throw new IllegalStateException("Ashvald render state or zone persisted after /hunt stop");
        }
        finished = true;
        phase = Phase.DONE;
        recordPass("cleanup_hunt_stop", "boss and zones cleared after /hunt stop", now);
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

    // 02-06 shots only: empty hotbar.1 in the main hand so the held sword never
    // overlaps the greatsword blade; invisibility (WAIT phases) hides the bare arm.
    private static void selectEmptyHotbarSlot(LocalPlayer player) {
        if (player != null) {
            player.getInventory().setSelectedSlot(1);
        }
    }

    // Temporary boss freeze for the 02 idle shot only (Bot command, always restored).
    private void sendBossFreezeCommand(Minecraft client, boolean freeze) {
        if (frozenBossUuid == null) {
            throw new IllegalStateException("Cannot pose an unidentified boss");
        }
        sendCommand(
                client,
                "data merge entity "
                        + frozenBossUuid
                        + (freeze ? " {NoAI:1b,Motion:[0.0d,0.0d,0.0d]}" : " {NoAI:0b}"));
    }

    private void restoreBossFreeze(Minecraft client) {
        if (!bossFreezeActive) {
            return;
        }
        try {
            sendBossFreezeCommand(client, false);
        } finally {
            bossFreezeActive = false;
        }
    }

    // Hides the empty-hand first-person right arm in 02-06 shots without affecting
    // the Ashvald HUD/world rendering. Only called from WAIT phases (never from
    // *_SHOT or cleave progress >= 0.22) and guarded to a single send per state.
    private void givePlayerInvisibility(Minecraft client) {
        if (playerInvisibilityActive) {
            return;
        }
        sendCommand(client, "effect give " + user + " minecraft:invisibility 300 0 true");
        playerInvisibilityActive = true;
    }

    private void clearPlayerInvisibility(Minecraft client) {
        if (!playerInvisibilityActive) {
            return;
        }
        try {
            sendCommand(client, "effect clear " + user + " minecraft:invisibility");
        } finally {
            playerInvisibilityActive = false;
        }
    }

    /**
     * Signed offset (degrees, -180..180) of the boss-to-camera direction relative to the
     * boss facing yaw, using the same forward convention as {@link #positionHeroCamera}:
     * direction = (-sin(yaw+offset), cos(yaw+offset)). Near 0 = front, near +/-180 = rear.
     */
    private static double cameraAngleOffsetDeg(LocalPlayer player, RenderSample sample) {
        double dx = player.getX() - sample.renderX();
        double dz = player.getZ() - sample.renderZ();
        double theta = Math.toDegrees(Math.atan2(-dx, dz));
        double off = (theta - sample.renderYawDeg()) % 360.0;
        if (off > 180.0) {
            off -= 360.0;
        } else if (off < -180.0) {
            off += 360.0;
        }
        return off;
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
                if (bossFreezeActive) {
                    try {
                        sendBossFreezeCommand(client, false);
                    } catch (Throwable ignoredFreezeRestore) {
                    }
                    bossFreezeActive = false;
                }
                client.getConnection().sendCommand("hunt stop");
                client.getConnection().sendCommand("hunt leave");
                client.getConnection().sendCommand("effect clear " + user);
                playerInvisibilityActive = false;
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
