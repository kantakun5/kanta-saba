package dev.fugu.companion.bot;

import com.mojang.blaze3d.platform.NativeImage;
import dev.fugu.companion.client.CompanionHudState;
import dev.fugu.companion.client.boss.AshvaldAnimationController;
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
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
import net.minecraft.world.entity.player.ChatVisiblity;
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
 *   <li>{@code 03-ashvald-cleave-aoe.png}: Delayed-cleave 220° sweep at the measured frontal
 *       crossing, captured only while {@code motionId == MOTION_DELAYED_CLEAVE} in the pinned
 *       frontal windows (Sweep #1 ticks 20.1..21.5/58, warped GLB 0.239..0.261; Sweep #2
 *       fallback ticks 31.6..32.4/58, warped GLB ~0.506..0.515) with the matching locked 220°
 *       cone (8.5m/110°) drawn and a continuous trail ribbon
 *       ({@code AshvaldBossRenderer.lastTrailQuadCount() >= 6}). V3.11 audit: the V3.9
 *       back-facing frame was the pre-V3.10 warp landing the old window in the back-turned
 *       GLB rechamber; V3.10 fixed that gross error but its window tail (warped GLB ~0.26+)
 *       still caught Spine2 twisted ~+30-40° with the cape camera-ward. Fail-closed gates —
 *       {@code AshvaldAnimationController.isCleaveFrontalCapture} plus camera within 40° of
 *       boss facing at CLEAVE_DIST ±2.8m — refuse any cape/cropped frame; the attempt passes
 *       to the Sweep #2 frontal window or re-locks on the next cleave.</li>
 *   <li>{@code 04-ashvald-phase2-molten.png}: Phase 2 Molten Awakening (&le;55% HP) hero composition with incandescent blade, furnace core &amp; armor glow.</li>
 *   <li>{@code 05-ashvald-closeup-detail.png}: Close-up of crown, glowing eyes, slit, furnace core / rib cage, left-shoulder chain and torso seams.</li>
 *   <li>{@code 06-ashvald-back-cape.png}: Rear 3/4 view verifying the 4-segment tattered cape, spine blade, shoulder-carried greatsword back and gap-free rear joins.</li>
 * </ol>
 */
public final class AshvaldBossBotScenario {
    private static final Logger LOG = LoggerFactory.getLogger("fugu-client-bot");
    private static final long HARD_TIMEOUT_MS = 210_000L;
    private static final long ANIM_HARD_TIMEOUT_MS = 540_000L;
    private static final int EXPECTED_SCREENSHOTS = 6;
    private static final int EXPECTED_ANIM_CLIPS = 9;
    private static final int ANIM_MAX_PENDING = 12;
    private static final int ANIM_FRAMERATE = 20;
    private static final int ANIM_WALK_FRAMES = 28;
    private static final int ANIM_CLEAVE_FRAMES = 22;
    private static final int ANIM_ASH_PILLARS_FRAMES = 56;
    private static final int ANIM_PHASE2_FRAMES = 46;
    private static final int ANIM_STAGGER_FRAMES = 40;
    // New-move clips 06-09 (FUGU_BOT_B209_ANIM only), frame counts at 20fps.
    private static final int ANIM_VERTICAL_CLEAVE_FRAMES = 53;
    private static final int ANIM_STOMP_THRUST_FRAMES = 57;
    private static final int ANIM_INFERNO_WHIRLWIND_FRAMES = 69;
    private static final int ANIM_CROSS_REND_FRAMES = 73;
    private static final int ANIM_FORCE_MOVE_WAIT_TIMEOUT_TICKS = 600;
    private static final String CLIP_WALK_DRAG_DIR = "01-walk-drag-transition";
    private static final String CLIP_WALK_DRAG_WEBP = "01-ashvald-walk-drag.webp";
    private static final String CLIP_CLEAVE_LUNGE_DIR = "02-cleave-lunge-physics";
    private static final String CLIP_CLEAVE_LUNGE_WEBP = "02-ashvald-cleave-lunge.webp";
    private static final String CLIP_PHASE2_IGNITE_DIR = "03-phase2-ignite-cinematic";
    private static final String CLIP_PHASE2_IGNITE_WEBP = "03-ashvald-phase2-ignite.webp";
    private static final String CLIP_PARRY_STAGGER_DIR = "04-parry-stagger-kneel";
    private static final String CLIP_PARRY_STAGGER_WEBP = "04-ashvald-parry-stagger.webp";
    private static final String CLIP_ASH_PILLARS_DIR = "05-ash-pillars-plant";
    private static final String CLIP_ASH_PILLARS_WEBP = "05-ashvald-ash-pillars.webp";
    private static final String CLIP_VERTICAL_CLEAVE_DIR = "06-ash-vertical-cleave";
    private static final String CLIP_VERTICAL_CLEAVE_WEBP = "06-ashvald-vertical-cleave.webp";
    private static final String CLIP_STOMP_THRUST_DIR = "07-stomp-thrust";
    private static final String CLIP_STOMP_THRUST_WEBP = "07-ashvald-stomp-thrust.webp";
    private static final String CLIP_INFERNO_WHIRLWIND_DIR = "08-inferno-whirlwind";
    private static final String CLIP_INFERNO_WHIRLWIND_WEBP = "08-ashvald-inferno-whirlwind.webp";
    private static final String CLIP_CROSS_REND_DIR = "09-cross-rend";
    private static final String CLIP_CROSS_REND_WEBP = "09-ashvald-cross-rend.webp";
    private static final double ANIM_SAFE_ARENA_RADIUS = 20.5;
    // V3.35 (anim_01..04 real-video framing): walk is 28 frames (~2.5-2.7s) at
    // 8.4m / 64deg in pure MOTION_WALK_DRAG before the first attack cooldown,
    // with no mid-capture /tp (see tickAnimWalkCapture); cleave (22 frames) locks
    // DELAYED_CLEAVE at 14.2m / -24deg / +3.70m so both Sweep #1 & the full 156deg
    // combat-height reverse-diagonal Sweep #2 read broad-faced below the HUD; Phase 2
    // sits at 11.8m, outside the 11.0m launch+ignite shockwave; stagger locks
    // front-facing at 8.2m / -22deg.
    private static final double ANIM_WALK_DIST = 8.4;
    private static final double ANIM_WALK_ANGLE_DEG = 64.0;
    private static final double ANIM_WALK_TARGET_Y_OFFSET = 2.10;
    // Walk safety: strafe keeps ~8.4m range; at <= 5.8m the boss is frozen in place
    // (and movement keys are never re-pressed after that freeze) as a last resort.
    private static final double ANIM_WALK_FREEZE_DIST = 5.8;
    private static final double ANIM_CLEAVE_DIST = 14.2;
    private static final double ANIM_CLEAVE_ANGLE_DEG = -24.0;
    private static final double ANIM_CLEAVE_TARGET_Y_OFFSET = 3.70;
    private static final int ANIM_CLEAVE_WAIT_TIMEOUT_TICKS = 1400;
    private static final double ANIM_ASH_PILLARS_DIST = 11.2;
    private static final double ANIM_ASH_PILLARS_ANGLE_DEG = 24.0;
    private static final double ANIM_ASH_PILLARS_TARGET_Y_OFFSET = 2.65;
    private static final int ANIM_ASH_PILLARS_WAIT_TIMEOUT_TICKS = 2600;
    private static final double ANIM_PHASE2_DIST = 11.8;
    private static final double ANIM_PHASE2_ANGLE_DEG = 20.0;
    private static final double ANIM_PHASE2_TARGET_Y_OFFSET = 2.45;
    // Stagger: -22deg frames the boss's sword-planting (right-hand) side so the planted blade
    // tip and one-knee kneel stay fully in frame at 8.2m; capture framing is locked once
    // (with clean ticks after the final /tp) before frame 0 and never teleports mid-capture.
    private static final double ANIM_STAGGER_DIST = 8.2;
    private static final double ANIM_STAGGER_ANGLE_DEG = -22.0;
    private static final double ANIM_STAGGER_TARGET_Y_OFFSET = 1.70;
    private static final double ANIM_STAGGER_CAPTURE_DIST = 8.2;
    private static final long FFMPEG_CLIP_TIMEOUT_SEC = 60L;
    // Ticks spent in each *_SHOT phase with NO commands sent (local aim only), clearing
    // chat/action-bar every tick so /tp and data-merge responses settle before capture.
    private static final int PRE_SHOT_CLEAN_TICKS = 5;
    private static final int IGNITE_CLEAN_TICKS = 2;
    private static final int SPAWN_IDLE_TIMEOUT_TICKS = 300;
    private static final int IDLE_STABLE_TICKS = 4;
    private static final int CLEAVE_WAIT_TIMEOUT_TICKS = 1600;
    // 220° sweeps: windup p=0.00..0.22, tremor hold p=0.22..0.28, active Sweep #1
    // p=0.28..23/58 (0.39655) before the first impact and the tick-23 HuntAim.face.
    // V3.11 frontal capture (measured directly on the GLB: Head/Spine2/Hips z-axis
    // east-angle over delayed_cleave): Sweep #1 crosses boss-front at warped GLB
    // ~0.240 (Head -6deg / Spine2 +1deg / Hips 0deg, blade tip sweeping down across
    // the front) and Sweep #2 at warped GLB ~0.505 (Head +8deg / Spine2 -2deg at
    // 0.50, blade raised forward). The pre-V3.11 Bot window (ticks 20..22) reached
    // warped GLB 0.269 where Spine2 is already ~+40deg twisted with the cape swung
    // camera-ward — the profile/back look of the V3.10 03 frame (the V3.9 frame was
    // worse: its warp put the window in the back-turned rechamber GLB 0.300..0.455).
    // Capture is therefore pinned to the frontal bands via
    // AshvaldAnimationController.CLEAVE_CAPTURE_RAW_MIN/MAX (Sweep #1, ticks
    // 20.1..21.5, warped 0.239..0.261) with the Sweep #2 frontal window below as a
    // same-attempt fallback. Server side note: the cone axis is locked at tick 16
    // (Sweep #1) / tick 27 (Sweep #2) from flatDir(boss yaw) AFTER the final capped
    // tracking turn, so cone axis == boss front yaw at lock by construction; the
    // remaining mismatch was purely the clip-internal body twist at capture time.
    // V3.35: pin Hero Shot 03 to mid-cleave Sweep #1 (ticks 20.9..21.5/58, warped
    // 0.251..0.261, strictly inside CLEAVE_CAPTURE_RAW_MIN..MAX and isCleaveFrontalCapture)
    // so the blade is slicing across combat height with a wide >=10-quad blazing volcanic
    // crescent rather than an early 10:30 high-tip stub.
    private static final float CLEAVE_PROGRESS_MIN = 20.9f / 58.0f;
    private static final float CLEAVE_PROGRESS_MAX = AshvaldAnimationController.CLEAVE_CAPTURE_RAW_MAX;
    // Sweep #2 fallback: same-attempt reverse-diagonal frontal crossing (ticks 31.6..32.4/58,
    // raw 0.545..0.559 -> V3.35 reverse clipNorm 0.255..0.247, warped 0.506..0.515 inside
    // isCleaveFrontalCapture). Zone #2 is locked at tick 27 (duration 7t), live & unobstructed.
    private static final float CLEAVE2_PROGRESS_MIN = 31.6f / 58.0f;
    private static final float CLEAVE2_PROGRESS_MAX = 32.4f / 58.0f;
    // Latest cleave progress (tick ~13.9/58) at which the one-shot hero-camera lock /tp may
    // still fire: server tracking turns at ticks 14 and 16 (lock) then converge the boss yaw
    // onto the camera position, and >= 6 command-free ticks remain before the tick-20 capture
    // window so /tp chat is long cleared. (Was p<0.16, which could miss the lock entirely when
    // the first post-cast sample arrived late, leaving the camera at the 4.5m aggro spot.)
    private static final float CLEAVE_LOCK_MAX_PROGRESS = 0.24f;
    // Fail-closed 03 framing gate (V3.11): the camera must sit in the boss's front hemisphere
    // near the locked hero distance. Server tracking (14deg/2t toward this player) normally
    // converges relAngle to ~0deg, so 40deg is generous headroom that still refuses any
    // back-facing frame; the ±2.8m distance band refuses the 4.5m aggro spot if the lock missed.
    private static final double CLEAVE_CAPTURE_MAX_REL_ANGLE_DEG = 40.0;
    private static final double CLEAVE_CAPTURE_DIST_TOLERANCE = 2.8;
    // While MOTION_IDLE in ASHVALD_CLEAVE_WAIT, stand ~4.5m in front of the boss (clamped
    // inside the 10m arena radius) when it is >7m away or no attack has started for 60 ticks,
    // so vanilla aggro reliably triggers DELAYED_CLEAVE instead of idling to timeout.
    private static final double CLEAVE_AGGRO_DIST = 4.5;
    private static final double CLEAVE_AGGRO_MAX_BOSS_DIST = 7.0;
    private static final int CLEAVE_IDLE_REPOSITION_TICKS = 60;
    private static final double CLEAVE_ARENA_RADIUS = 10.0;
    private static final int CLEAVE_REPOSITION_COOLDOWN_TICKS = 20;
    private static final int PHASE2_WAIT_TIMEOUT_TICKS = 240;
    private static final int DETAIL_WAIT_TIMEOUT_TICKS = 280;

    // Hero & detail camera framing tuned for 1280x720 (vertical FOV ~70deg) so Ashvald's
    // 4.20m frame and raised 6.20m greatsword sit completely below the Boss HUD.
    private static final double PHASE1_HERO_DIST = 8.4;
    private static final double PHASE1_HERO_ANGLE_DEG = 24.0;
    private static final double PHASE1_TARGET_Y_OFFSET = 2.55;

    private static final double CLEAVE_DIST = 12.6;
    private static final double CLEAVE_ANGLE_DEG = -24.0;
    // V3.29: pulled back 10.2 -> 12.6m and aim raised 2.55 -> 3.55 so both Sweep #1
    // and Sweep #2 (tip up to +6.05m -> max ndcY +0.447) stay >85px below the Boss HUD.
    private static final double CLEAVE_TARGET_Y_OFFSET = 3.55;

    // Phase 2 hero: front-3/4 low-angle full body so crimson visor, blazing furnace core, molten blade & shockwave read together.
    // V3.11: pulled back 8.4 -> 10.8m (+2.4) and aim raised 2.35 -> 2.55 so the full 4.2m boss +
    // raised 4.8m igniting blade (tip ≈ +3.6m above aim) sit below the boss-bar HUD instead of
    // the blade tip piercing it: at 10.8m the tip is ≈18.7deg above centre (≈168px at 720p,
    // HUD bottom ≈140px) vs ≈23.5deg (≈119px, inside the HUD band) at 8.4m.
    // V3.30: pulled back 10.8 -> 12.8m and aim raised 2.55 -> 3.85 so the vertically raised
    // molten greatsword (+7.6m -> ndcY ~+0.39) stays >85px below the 2-row Boss HUD warning bar.
    private static final double PHASE2_HERO_DIST = 12.8;
    private static final double PHASE2_HERO_ANGLE_DEG = 20.0;
    private static final double PHASE2_TARGET_Y_OFFSET = 3.85;

    // Close-up: intimate bust shot showing 9-spire crown, crimson visor, Voronoi core, claw cage & 3-tier pauldron.
    // V3.31: pulled back 4.6 -> 5.1m and aim raised 3.30 -> 3.65 so the molten blade tip
    // sits cleanly ~40-55px below the bottom-left Boss HUD accent border with open sky margin.
    private static final double CLOSEUP_DIST = 5.1;
    private static final double CLOSEUP_ANGLE_DEG = 24.0;
    private static final double CLOSEUP_TARGET_Y_OFFSET = 3.65;

    // Rear 3/4: unobstructed post-ignition tattered cape folds & smooth circular floor ember aura.
    // V3.30: pulled back 9.2 -> 11.2m and aim raised 2.85 -> 3.85 so the rear-leaning shoulder-carried
    // blade tip (only ~9.7m from rear camera -> ndcY ~+0.43) clears the Boss HUD by >90px.
    private static final double BACK_DIST = 11.2;
    private static final double BACK_ANGLE_DEG = 152.0;
    private static final double BACK_TARGET_Y_OFFSET = 3.85;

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
        ANIM_RESTART_BOSS,
        ANIM_WALK_SETUP,
        ANIM_WALK_CAPTURE,
        ANIM_CLEAVE_WAIT,
        ANIM_CLEAVE_CAPTURE,
        ANIM_ASH_PILLARS_WAIT,
        ANIM_ASH_PILLARS_CAPTURE,
        ANIM_PHASE2_SETUP,
        ANIM_PHASE2_CAPTURE,
        ANIM_STAGGER_SETUP,
        ANIM_STAGGER_CAPTURE,
        ANIM_FORCE_MOVE_WAIT,
        ANIM_FORCE_MOVE_CAPTURE,
        ANIM_FLUSH,
        ANIM_ENCODE,
        CLEANUP_AND_FINISH,
        DONE
    }

    private record StepResult(String name, String status, String detail, long durationMs) {}
    private record ScreenshotRecord(String name, String path, long bytes) {}
    private record AnimClipSpec(String clipDir, int targetFrames, String webpName) {}
    private record AnimClipRecord(
            String name,
            String framesDir,
            int framesCaptured,
            int targetFrames,
            String webpName,
            String webpPath,
            long bytes,
            String status,
            String error) {}

    // One /hunt force-move clip (06-09): move name is sent verbatim; camera is the
    // existing front-oblique safe framing (positionSafeAnimCamera) at dist/angle/Y.
    private record ForceMoveClip(
            String moveName,
            int motionId,
            String clipDir,
            int targetFrames,
            String stepName,
            double dist,
            double angleDeg,
            double targetYOffset) {}

    private static final List<ForceMoveClip> FORCE_MOVE_CLIPS =
            List.of(
                    new ForceMoveClip(
                            "ASH_VERTICAL_CLEAVE",
                            BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE,
                            CLIP_VERTICAL_CLEAVE_DIR,
                            ANIM_VERTICAL_CLEAVE_FRAMES,
                            "anim_06_vertical_cleave",
                            12.0,
                            24.0,
                            3.00),
                    new ForceMoveClip(
                            "STOMP_THRUST",
                            BossRenderSnapshot.MOTION_STOMP_THRUST,
                            CLIP_STOMP_THRUST_DIR,
                            ANIM_STOMP_THRUST_FRAMES,
                            "anim_07_stomp_thrust",
                            11.5,
                            24.0,
                            2.40),
                    new ForceMoveClip(
                            "INFERNO_WHIRLWIND",
                            BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND,
                            CLIP_INFERNO_WHIRLWIND_DIR,
                            ANIM_INFERNO_WHIRLWIND_FRAMES,
                            "anim_08_inferno_whirlwind",
                            13.5,
                            24.0,
                            2.60),
                    new ForceMoveClip(
                            "CROSS_REND",
                            BossRenderSnapshot.MOTION_CROSS_REND,
                            CLIP_CROSS_REND_DIR,
                            ANIM_CROSS_REND_FRAMES,
                            "anim_09_cross_rend",
                            12.5,
                            24.0,
                            2.80));

    private static final List<AnimClipSpec> ANIM_CLIP_SPECS = List.of(
            new AnimClipSpec(CLIP_WALK_DRAG_DIR, ANIM_WALK_FRAMES, CLIP_WALK_DRAG_WEBP),
            new AnimClipSpec(CLIP_CLEAVE_LUNGE_DIR, ANIM_CLEAVE_FRAMES, CLIP_CLEAVE_LUNGE_WEBP),
            new AnimClipSpec(CLIP_PHASE2_IGNITE_DIR, ANIM_PHASE2_FRAMES, CLIP_PHASE2_IGNITE_WEBP),
            new AnimClipSpec(CLIP_PARRY_STAGGER_DIR, ANIM_STAGGER_FRAMES, CLIP_PARRY_STAGGER_WEBP),
            new AnimClipSpec(CLIP_ASH_PILLARS_DIR, ANIM_ASH_PILLARS_FRAMES, CLIP_ASH_PILLARS_WEBP),
            new AnimClipSpec(CLIP_VERTICAL_CLEAVE_DIR, ANIM_VERTICAL_CLEAVE_FRAMES, CLIP_VERTICAL_CLEAVE_WEBP),
            new AnimClipSpec(CLIP_STOMP_THRUST_DIR, ANIM_STOMP_THRUST_FRAMES, CLIP_STOMP_THRUST_WEBP),
            new AnimClipSpec(CLIP_INFERNO_WHIRLWIND_DIR, ANIM_INFERNO_WHIRLWIND_FRAMES, CLIP_INFERNO_WHIRLWIND_WEBP),
            new AnimClipSpec(CLIP_CROSS_REND_DIR, ANIM_CROSS_REND_FRAMES, CLIP_CROSS_REND_WEBP));

    private final String scenario;
    private final String outDirRaw;
    private final String host;
    private final String port;
    private final String user;
    private final long startedAtMs = System.currentTimeMillis();

    private final List<StepResult> stepResults = new ArrayList<>();
    private final List<ScreenshotRecord> screenshots = new CopyOnWriteArrayList<>();
    private final List<AnimClipRecord> animations = new CopyOnWriteArrayList<>();
    private final AtomicBoolean screenshotInFlight = new AtomicBoolean(false);
    private final AtomicReference<Throwable> screenshotError = new AtomicReference<>();
    private final AtomicInteger pendingAnimWrites = new AtomicInteger(0);
    private final AtomicBoolean animEncodeDone = new AtomicBoolean(false);
    private final boolean b209AnimEnabled = isB209AnimEnabled();
    private ExecutorService animWriter;
    private boolean cleaveCameraLocked;
    private boolean cleaveFramingAbortLogged;
    private volatile String resolvedFfmpegPath;
    private int animFrameIdx;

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

    // B-209 V3 opt-in animation capture state (FUGU_BOT_B209_ANIM=1 / -Dfugu.bot.b209Anim=true)
    private boolean animRestartStarted;
    private boolean animWalkUnfreezeSent;
    private boolean animWalkStopFreezeSent;
    private boolean animWalkObservedDrag;
    private double animWalkStartX;
    private double animWalkStartZ;
    private float animWalkMaxSpeed;
    // Clip 1 range-keeping strafe: true = keyRight held (flip when near the arena rim).
    private boolean animWalkStrafeRight = true;
    // Clip 1 rim flip is edge-triggered: only flip when the previous tick was inside.
    private boolean animWalkWasInsideRim = true;
    private int animCleaveMotionId = -1;
    private int animCleaveMaxTrailQuads;
    private boolean animCleaveSawBurst;
    private boolean animCleaveSawZone;
    private boolean animAshPillarsSawZone;
    private float animAshPillarsMaxProgress;
    private boolean animPhase2CamPositioned;
    private boolean animPhase2DamageSent;
    private int animPhase2DamageAttempts;
    private boolean animPhase2SawIgnite;
    private boolean animPhase2SawMolten;
    private boolean animPhase2SawBurst;
    // Clip 3 setup: wait for Clip 2's attack motion to settle, then one-shot ignite re-lock.
    private boolean animPhase2IdleSettled;
    private int animPhase2IdleWaitTicks;
    private boolean animPhase2IgniteCamChecked;
    private int animPhase2IgniteCleanTicks;
    private int animPhase2FireWaitTicks;
    private boolean animStaggerCamPositioned;
    // Clip 4 setup: final /tp sent; clean ticks must elapse before frame 0 (chat clear).
    private boolean animStaggerFinalCamLocked;
    private int animStaggerFinalCleanTicks;
    private int animStaggerFinalIdleWaitTicks;
    private int animStaggerPostIgniteTicks;
    private int animStaggerChipCooldown;
    private int animStaggerChipCount;
    private boolean animStaggerSawKneel;
    private boolean animStaggerSawFlinch;
    private float animStaggerMinStance = Float.MAX_VALUE;
    private float animStaggerMaxStance;
    // Clips 06-09 (/hunt force-move) generic capture state, one move at a time.
    private int animForceMoveIndex;
    private boolean animForceMoveSent;
    private int animForceMovePrevMotionId = -1;
    private float animForceMoveMaxProgress;
    private boolean animForceMoveSawZone;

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
            long hardTimeoutMs = b209AnimEnabled ? ANIM_HARD_TIMEOUT_MS : HARD_TIMEOUT_MS;
            if (now - startedAtMs > hardTimeoutMs) {
                throw new IllegalStateException(
                        "Hard timeout (" + hardTimeoutMs + " ms) at phase=" + phase);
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
        releaseAnimMovementKeys(client);
        shutdownAnimWriter();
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
            case ANIM_RESTART_BOSS -> tickAnimRestartBoss(client, now);
            case ANIM_WALK_SETUP -> tickAnimWalkSetup(client, now);
            case ANIM_WALK_CAPTURE -> tickAnimWalkCapture(client, now);
            case ANIM_CLEAVE_WAIT -> tickAnimCleaveWait(client, now);
            case ANIM_CLEAVE_CAPTURE -> tickAnimCleaveCapture(client, now);
            case ANIM_ASH_PILLARS_WAIT -> tickAnimAshPillarsWait(client, now);
            case ANIM_ASH_PILLARS_CAPTURE -> tickAnimAshPillarsCapture(client, now);
            case ANIM_PHASE2_SETUP -> tickAnimPhase2Setup(client, now);
            case ANIM_PHASE2_CAPTURE -> tickAnimPhase2Capture(client, now);
            case ANIM_STAGGER_SETUP -> tickAnimStaggerSetup(client, now);
            case ANIM_STAGGER_CAPTURE -> tickAnimStaggerCapture(client, now);
            case ANIM_FORCE_MOVE_WAIT -> tickAnimForceMoveWait(client, now);
            case ANIM_FORCE_MOVE_CAPTURE -> tickAnimForceMoveCapture(client, now);
            case ANIM_FLUSH -> tickAnimFlush(client, now);
            case ANIM_ENCODE -> tickAnimEncode(now);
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
        cleaveCameraLocked = false;
        cleaveFramingAbortLogged = false;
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
        boolean idle =
                sample.motionId() == BossRenderSnapshot.MOTION_IDLE
                        || sample.motionId() == BossRenderSnapshot.MOTION_WALK_DRAG;
        if (idle) {
            // Cleave aborted/missed before the 03 shot: restore visibility so vanilla AI
            // can retarget the player and drive the next cleave attempt.
            clearPlayerInvisibility(client);
            cleaveCameraLocked = false;
            cleaveFramingAbortLogged = false;
            cleaveIdleTicks++;
        } else {
            cleaveIdleTicks = 0;
        }
        if (cleaveRepositionCooldownTicks > 0) {
            cleaveRepositionCooldownTicks--;
        }
        if (sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                && sample.motionProgress() < CLEAVE_LOCK_MAX_PROGRESS
                && !cleaveCameraLocked) {
            cleaveNoCmdTicks = 0;
            cleaveCameraLocked = true;
            givePlayerInvisibility(client);
            positionHeroCamera(
                    client, player, sample, CLEAVE_DIST, CLEAVE_ANGLE_DEG, CLEAVE_TARGET_Y_OFFSET);
        } else if (idle) {
            double bossDist = Math.hypot(
                    player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
            boolean bossTooFar = bossDist > CLEAVE_AGGRO_MAX_BOSS_DIST;
            boolean idleTooLong = cleaveIdleTicks >= CLEAVE_IDLE_REPOSITION_TICKS;
            if (subTicks >= 80 && (subTicks % 140 == 80)) {
                sendCommand(client, "hunt force-move DELAYED_CLEAVE");
                cleaveNoCmdTicks = 0;
            } else if (cleaveRepositionCooldownTicks == 0 && (bossTooFar || idleTooLong)) {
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
            // No commands from here on (cleave progress >= CLEAVE_LOCK_MAX_PROGRESS): local aim
            // and chat clearing only, so cleaveNoCmdTicks >= 4 well before p=0.31 and chat is
            // long gone by the mid-stroke capture window.
            cleaveNoCmdTicks++;
            aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
            clearHudForShot(client, true, true);
        }
        subTicks++;
        if (sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                && ((sample.motionProgress() >= 0.25f && sample.motionProgress() <= 0.42f)
                        || (sample.motionProgress() >= 0.48f && sample.motionProgress() <= 0.60f))
                && (subTicks % 2 == 0)) {
            LOG.info(
                    "CleaveWait diag p={} trail={} noCmd={} zone={}",
                    String.format(Locale.ROOT, "%.3f", sample.motionProgress()),
                    AshvaldBossRenderer.lastTrailQuadCount(),
                    cleaveNoCmdTicks,
                    AshvaldZoneRenderer.lastDrawn());
        }
        // Mandatory evidence for the 03 shot: the cleave motion itself AND live slash-trail
        // quads from the renderer. No timeout fallback shot (that would be a false PASS).
        // Capture in this same tick when already command-free for >= 4 ticks: losing a tick
        // via ASHVALD_CLEAVE_SHOT can cross the 23t impact (p=23/58), after which HuntAim.face
        // has rotated the boss and the blade detaches from the ribbon.
        if (isCleaveArcVisible(sample) && cleaveNoCmdTicks >= 4) {
            if (isCleaveFrontFramed(player, sample)) {
                selectEmptyHotbarSlot(player);
                aimAtBoss(player, sample, CLEAVE_TARGET_Y_OFFSET);
                clearHudForShot(client, true, true);
                captureCleaveScreenshot(client, sample, now);
                return;
            }
            // V3.11 fail-closed: never record a back-facing/cropped cleave frame as 03.
            // No commands may be sent now, so let this attempt pass and re-lock on the next
            // cleave (idle sampling resets cleaveCameraLocked; clear it here as well).
            cleaveCameraLocked = false;
            if (!cleaveFramingAbortLogged) {
                cleaveFramingAbortLogged = true;
                LOG.warn(
                        "Ashvald 03 cleave framing rejected (back/cropped frame refused): relAngle={} camDist={} progress={}",
                        String.format(Locale.ROOT, "%.1f", cameraAngleOffsetDeg(player, sample)),
                        String.format(
                                Locale.ROOT,
                                "%.1f",
                                Math.hypot(player.getX() - sample.renderX(), player.getZ() - sample.renderZ())),
                        String.format(Locale.ROOT, "%.3f", sample.motionProgress()));
            }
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

    // V3.11 frontal capture windows: Sweep #1 (primary, before the 23t impact) and
    // Sweep #2 (same-attempt fallback). Both require the controller frontal-band
    // helper so the recorded frame is a true front-facing swing (face, furnace
    // core, greatsword and the locked 220deg cone axis aligned), never the
    // cape-facing sweep tail or the back-turned rechamber between the sweeps.
    private static boolean inCleaveCaptureWindow(float progress) {
        return (progress >= CLEAVE_PROGRESS_MIN && progress <= CLEAVE_PROGRESS_MAX)
                || (progress >= CLEAVE2_PROGRESS_MIN && progress <= CLEAVE2_PROGRESS_MAX);
    }

    private static boolean isCleaveArcVisible(RenderSample sample) {
        AshvaldZone zone = AshvaldZoneRenderer.lastDrawn();
        // B-209 V3 locks the cleave cone axes at ticks 16/27 with durationTicks=7 (legacy used 23).
        boolean durationMatches = zone != null && (zone.durationTicks() == 7 || zone.durationTicks() == 23);
        return durationMatches && zone.shape() == AshvaldZone.Shape.CONE
                && zone.size() == 8.5 && zone.secondary() == 110
                && zone.elapsedTicks() < zone.durationTicks()
                && sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                && inCleaveCaptureWindow(sample.motionProgress())
                && AshvaldAnimationController.isCleaveFrontalCapture(
                        sample.motionId(), sample.motionProgress())
                && AshvaldBossRenderer.lastTrailQuadCount() >= 10;
    }

    // V3.11 front-framing gate for 03: camera direction from the boss within
    // CLEAVE_CAPTURE_MAX_REL_ANGLE_DEG of the boss facing yaw (front hemisphere; server
    // tracking normally converges this to ~0deg) and camera distance within
    // CLEAVE_CAPTURE_DIST_TOLERANCE of the locked CLEAVE_DIST. Refusing bad framing here
    // (instead of shooting) guarantees 03 can never again record Ashvald's back to the
    // 220° cone or a cropped aggro-position frame; the next cleave retries the lock.
    private static boolean isCleaveFrontFramed(LocalPlayer player, RenderSample sample) {
        if (player == null) {
            return false;
        }
        double relAngle = Math.abs(cameraAngleOffsetDeg(player, sample));
        double camDist = Math.hypot(player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
        return relAngle <= CLEAVE_CAPTURE_MAX_REL_ANGLE_DEG
                && Math.abs(camDist - CLEAVE_DIST) <= CLEAVE_CAPTURE_DIST_TOLERANCE;
    }

    // Shot-phase gate: the same strict frontal windows as the WAIT gate (Sweep #1
    // primary / Sweep #2 fallback), still requiring the controller frontal band,
    // the continuous trail, a live CONE zone and the V3.11 front-framing gate.
    // No progress grace past the frontal bands (V3.11): the old 1-tick grace to
    // p=22.8/58 reached warped GLB ~0.278 where the torso is already twisted well
    // past frontal; a sample arriving after the band simply passes to the Sweep #2
    // window or the next cleave attempt instead of recording a cape-facing frame.
    // No timeout fallback shot.
    private static boolean isCleaveShotReady(LocalPlayer player, RenderSample sample) {
        if (!isCleaveFrontFramed(player, sample)) {
            return false;
        }
        if (isCleaveArcVisible(sample)) {
            return true;
        }
        AshvaldZone zone = AshvaldZoneRenderer.lastDrawn();
        return sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                && inCleaveCaptureWindow(sample.motionProgress())
                && AshvaldAnimationController.isCleaveFrontalCapture(
                        sample.motionId(), sample.motionProgress())
                && AshvaldBossRenderer.lastTrailQuadCount() >= 10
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
        if (!isCleaveShotReady(player, sample)) {
            cleanTicks = 0;
            phase = Phase.ASHVALD_CLEAVE_WAIT;
            return;
        }
        // The frontal windows are Sweep #1 ticks 20.1..21.5 (before the 23t impact) and
        // Sweep #2 ticks 31.6..32.4: shoot immediately when chat has already been
        // command-free for >= 4 ticks (0 clean ticks), otherwise allow at most 1 clean tick.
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
        LocalPlayer player = client.player;
        double relAngle = player == null ? Double.NaN : cameraAngleOffsetDeg(player, sample);
        double camDist = player == null
                ? Double.NaN
                : Math.hypot(player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
        captureScreenshot(client, "03-ashvald-cleave-aoe.png");
        recordPass(
                "ashvald_cleave_aoe",
                String.format(
                        Locale.ROOT,
                        "motion=%d progress=%.2f trailQuadCount=%d zone=%s relAngle=%.1f camDist=%.1f warped=%.3f",
                        sample.motionId(),
                        sample.motionProgress(),
                        trailQuadCount, AshvaldZoneRenderer.lastDrawn(),
                        relAngle, camDist,
                        AshvaldAnimationController.warpAttackProgress(
                                BossRenderSnapshot.MOTION_DELAYED_CLEAVE, sample.motionProgress())),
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
        cleaveFramingAbortLogged = false;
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
        subTicks++;
        // Wait for Phase 2 ignition animation & its explosion shards to clear so Shot 5 (bust)
        // and Shot 6 (back cape) capture Ashvald cleanly upright with head level and zero debris occlusion.
        if (sample.motionId() == BossRenderSnapshot.MOTION_PHASE2_IGNITE && subTicks < 140) {
            positionHeroCamera(client, player, sample, 12.6, CLOSEUP_ANGLE_DEG, CLOSEUP_TARGET_Y_OFFSET);
            cleanTicks = 0;
            return;
        }
        if (frozenBossUuid != null && !bossFreezeActive) {
            sendBossFreezeCommand(client, true);
            bossFreezeActive = true;
        }
        positionHeroCamera(
                client, player, sample, CLOSEUP_DIST, CLOSEUP_ANGLE_DEG, CLOSEUP_TARGET_Y_OFFSET);
        cleanTicks++;
        if (subTicks > DETAIL_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    "Timed out waiting for Ashvald closeup framing (phase="
                            + sample.phase()
                            + ", motion="
                            + sample.motionId()
                            + ")");
        }
        // Wait 36 ticks (~1.8s) post-ignition so Phase 2 explosion debris clears completely before Shot 5/6.
        if (cleanTicks >= 36) {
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
        if (sample.phase() < 2 || !sample.moltenIgnited() || Math.abs(relAngle) > 40.0) {
            // Boss turned away during the clean ticks: reposition and retry the framing.
            // (V3.11: tightened 45 -> 40deg so 05 stays a genuine front-3/4 bust.)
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
            if (client.particleEngine != null) {
                client.particleEngine.clearParticles();
            }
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
        if (b209AnimEnabled) {
            animRestartStarted = false;
            phase = Phase.ANIM_RESTART_BOSS;
        } else {
            phase = Phase.CLEANUP_AND_FINISH;
        }
    }

    // --- B-209 V3 opt-in 20fps Animated WebP capture phases ---

    private void tickAnimRestartBoss(Minecraft client, long now) {
        LocalPlayer player = client.player;
        if (player == null) {
            return;
        }
        if (subTicks == 0) {
            restoreBossFreeze(client);
            clearPlayerInvisibility(client);
            sendCommand(client, "hunt stop");
            sendCommand(client, "effect give " + user + " minecraft:resistance 300 4 true");
            sendCommand(client, "effect give " + user + " minecraft:fire_resistance 300 0 true");
            sendCommand(client, "tp " + user + " 4.6 64.0 11.2 facing 0.5 66.3 0.5");
            animRestartStarted = false;
            frozenBossUuid = null;
            subTicks = 1;
            tickWait = 6;
            return;
        }
        if (!animRestartStarted) {
            if (BossRenderClientState.get().isActive()) {
                if (++subTicks > 80) {
                    throw new IllegalStateException(
                            "Timed out waiting for Ashvald clear before animation clips");
                }
                return;
            }
            sendCommand(client, "hunt start ashvald");
            animRestartStarted = true;
            subTicks = 1;
            tickWait = 4;
            return;
        }
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (opt.isEmpty() || opt.get().phase() != 1) {
            subTicks++;
            if (subTicks == 40) {
                sendCommand(client, "hunt start ashvald");
            }
            if (subTicks > 120) {
                throw new IllegalStateException(
                        "Fresh Phase 1 Ashvald did not spawn for animation clips");
            }
            return;
        }
        RenderSample sample = opt.get();
        frozenBossUuid = sample.snapshot().entityUuid();
        sendBossFreezeCommand(client, true);
        bossFreezeActive = true;
        clearPlayerInvisibility(client);
        positionSafeAnimCamera(
                client, player, sample, ANIM_WALK_DIST, ANIM_WALK_ANGLE_DEG, ANIM_WALK_TARGET_Y_OFFSET);
        selectEmptyHotbarSlot(player);
        animWalkUnfreezeSent = false;
        subTicks = 0;
        cleanTicks = 0;
        phase = Phase.ANIM_WALK_SETUP;
    }

    private void tickAnimWalkSetup(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_01_walk_drag setup");
        }
        RenderSample sample = opt.get();
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_WALK_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (!animWalkUnfreezeSent && !bossFreezeActive) {
            sendBossFreezeCommand(client, true);
            bossFreezeActive = true;
        }
        subTicks++;
        if (!animWalkUnfreezeSent && sample.motionId() == BossRenderSnapshot.MOTION_IDLE) {
            cleanTicks++;
        }
        // Pre-warm AshvaldCinderSky dark atmosphere (~1.6s) before frame 0 to eliminate daylight->night pop.
        if (cleanTicks < 32 && subTicks < 42) {
            return;
        }
        // Unfreeze right after sky warm-up and wait until Ashvald begins his heavy stride so clip 1 opens in motion.
        if (!animWalkUnfreezeSent) {
            restoreBossFreeze(client);
            animWalkUnfreezeSent = true;
            return;
        }
        boolean startedWalking =
                sample.motionId() == BossRenderSnapshot.MOTION_WALK_DRAG
                        || sample.weaponDragging()
                        || sample.snapshot().speed() >= 0.04f;
        if (!startedWalking && subTicks < 66) {
            return;
        }
        // Let the 0.20s idle->walk crossfade settle for 4 ticks so frame 0 opens already mid-stride.
        if (startedWalking && cleanTicks < 36 && subTicks < 66) {
            cleanTicks++;
            return;
        }
        releaseAnimMovementKeys(client);
        animFrameIdx = 0;
        animWalkStopFreezeSent = false;
        animWalkStrafeRight = true;
        animWalkWasInsideRim = true;
        animWalkObservedDrag = startedWalking;
        animWalkStartX = sample.renderX();
        animWalkStartZ = sample.renderZ();
        animWalkMaxSpeed = sample.snapshot().speed();
        subTicks = 0;
        cleanTicks = 0;
        phase = Phase.ANIM_WALK_CAPTURE;
    }

    private void tickAnimWalkCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_01_walk_drag capture");
        }
        RenderSample sample = opt.get();
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_WALK_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (sample.motionId() == BossRenderSnapshot.MOTION_WALK_DRAG || sample.weaponDragging()) {
            animWalkObservedDrag = true;
        }
        animWalkMaxSpeed = Math.max(animWalkMaxSpeed, sample.snapshot().speed());
        double bossDist = Math.hypot(
                player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
        // V3.17 range-keeping strafe (runs even while PNG writes are backlogged): keep
        // aiming at Ashvald but sidestep continuously, holding ~8.4m so he stays in
        // MOTION_WALK_DRAG approaching diagonally instead of entering DRAG_LUNGE range
        // against a stationary bot. No mid-capture /tp at all (the V3.16 intrusion
        // recovery jump-cut the camera): 28 frames finish before the first attack
        // cooldown in pure WALK_DRAG. Rim flip is edge-triggered (flip only when the
        // previous tick was inside), and keys are never re-pressed after the freeze.
        boolean freezeNow =
                animWalkUnfreezeSent
                        && !animWalkStopFreezeSent
                        && bossDist <= ANIM_WALK_FREEZE_DIST;
        if (freezeNow) {
            sendBossFreezeCommand(client, true);
            bossFreezeActive = true;
            animWalkStopFreezeSent = true;
            releaseAnimMovementKeys(client);
        } else if (animWalkUnfreezeSent && !animWalkStopFreezeSent) {
            boolean insideRim = Math.hypot(player.getX(), player.getZ()) <= 16.5;
            if (!insideRim && animWalkWasInsideRim) {
                animWalkStrafeRight = !animWalkStrafeRight;
            }
            animWalkWasInsideRim = insideRim;
            client.options.keyRight.setDown(animWalkStrafeRight);
            client.options.keyLeft.setDown(!animWalkStrafeRight);
            client.options.keyDown.setDown(bossDist < 7.8);
            client.options.keyUp.setDown(bossDist > 9.2);
            client.options.keyShift.setDown(false);
        }
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        if (animFrameIdx == 2 && !animWalkUnfreezeSent) {
            restoreBossFreeze(client);
            animWalkUnfreezeSent = true;
        }
        captureAnimFrame(client, CLIP_WALK_DRAG_DIR, animFrameIdx++);
        if (animFrameIdx >= ANIM_WALK_FRAMES) {
            releaseAnimMovementKeys(client);
            restoreBossFreeze(client);
            double moved = Math.hypot(
                    sample.renderX() - animWalkStartX, sample.renderZ() - animWalkStartZ);
            recordPass(
                    "anim_01_walk_drag",
                    String.format(
                            Locale.ROOT,
                            "frames=%d observedWalkDrag=%s moved=%.2fm maxSpeed=%.3f",
                            animFrameIdx,
                            animWalkObservedDrag,
                            moved,
                            animWalkMaxSpeed),
                    now);
            subTicks = 0;
            cleanTicks = 0;
            cleaveIdleTicks = 0;
            cleaveRepositionCooldownTicks = 0;
            animCleaveMotionId = -1;
            animCleaveMaxTrailQuads = 0;
            animCleaveSawBurst = false;
            animCleaveSawZone = false;
            phase = Phase.ANIM_CLEAVE_WAIT;
        }
    }

    private void tickAnimCleaveWait(Minecraft client, long now) {
        releaseAnimMovementKeys(client);
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost waiting for anim_02_cleave_lunge");
        }
        RenderSample sample = opt.get();
        restoreBossFreeze(client);
        clearPlayerInvisibility(client);
        int motion = sample.motionId();
        // V3.17: DELAYED_CLEAVE is the top priority (fixed twin 220deg sweeps at a stable
        // 8.2m); DRAG_LUNGE (the boss would pass through the camera) is only a subTicks>700
        // fallback, and other attacks keep the subTicks>1200 fallback.
        boolean preferredAttack = motion == BossRenderSnapshot.MOTION_DELAYED_CLEAVE;
        boolean fallbackLunge =
                subTicks > 1100 && motion == BossRenderSnapshot.MOTION_DRAG_LUNGE;
        boolean fallbackAttack =
                subTicks > 1250
                        && (motion == BossRenderSnapshot.MOTION_FEINT_COUNTER
                                || motion == BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS);
        // V3.35: DELAYED_CLEAVE opens a 22-frame capture tightly in 0.21..0.24
        // (frame_0000 at +2 cleanTicks -> raw ~0.25..0.28) so Sweep #1 (frames 4..8)
        // and the full 156deg reverse-diagonal Sweep #2 (frames 14..19, raw 0.498..0.586
        // + clean follow-through on frames 20..21) land deterministically.
        if ((preferredAttack
                        && sample.motionProgress() >= 0.21f
                        && sample.motionProgress() <= 0.24f)
                || ((fallbackLunge || fallbackAttack) && sample.motionProgress() <= 0.18f)) {
            animCleaveMotionId = motion;
            givePlayerInvisibility(client);
            if (motion == BossRenderSnapshot.MOTION_DRAG_LUNGE) {
                positionLungeSideCamera(
                        client, player, sample, ANIM_CLEAVE_DIST, ANIM_CLEAVE_TARGET_Y_OFFSET);
            } else {
                positionSafeAnimCamera(
                        client,
                        player,
                        sample,
                        ANIM_CLEAVE_DIST,
                        ANIM_CLEAVE_ANGLE_DEG,
                        ANIM_CLEAVE_TARGET_Y_OFFSET);
            }
            selectEmptyHotbarSlot(player);
            animFrameIdx = 0;
            cleanTicks = 0;
            subTicks = 0;
            phase = Phase.ANIM_CLEAVE_CAPTURE;
            return;
        }
        boolean idleOrWalk =
                motion == BossRenderSnapshot.MOTION_IDLE
                        || motion == BossRenderSnapshot.MOTION_WALK_DRAG;
        if (cleaveRepositionCooldownTicks > 0) {
            cleaveRepositionCooldownTicks--;
        }
        if (idleOrWalk) {
            cleaveIdleTicks++;
            if (subTicks >= 60 && (cleaveIdleTicks == 4 || cleaveIdleTicks % 120 == 0)) {
                sendCommand(client, "hunt force-move DELAYED_CLEAVE");
            }
            double bossDist = Math.hypot(
                    player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
            if (cleaveRepositionCooldownTicks == 0
                    && (bossDist > CLEAVE_AGGRO_MAX_BOSS_DIST || cleaveIdleTicks >= 50)) {
                teleportToCleaveAggroPosition(client, sample);
                cleaveIdleTicks = 0;
                cleaveRepositionCooldownTicks = CLEAVE_REPOSITION_COOLDOWN_TICKS;
            }
        } else {
            cleaveIdleTicks = 0;
        }
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_CLEAVE_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (++subTicks > ANIM_CLEAVE_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "Timed out waiting for DELAYED_CLEAVE/DRAG_LUNGE for anim_02 (lastMotion=%d progress=%.2f)",
                            motion,
                            sample.motionProgress()));
        }
    }

    private void tickAnimCleaveCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_02_cleave_lunge capture");
        }
        RenderSample sample = opt.get();
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_CLEAVE_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        animCleaveMaxTrailQuads =
                Math.max(animCleaveMaxTrailQuads, AshvaldBossRenderer.lastTrailQuadCount());
        if (sample.slashBurst()) {
            animCleaveSawBurst = true;
        }
        if (AshvaldZoneRenderer.lastDrawn() != null) {
            animCleaveSawZone = true;
        }
        if (cleanTicks < 2) {
            cleanTicks++;
            return;
        }
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, CLIP_CLEAVE_LUNGE_DIR, animFrameIdx++);
        if (animFrameIdx >= ANIM_CLEAVE_FRAMES) {
            recordPass(
                    "anim_02_cleave_lunge",
                    String.format(
                            Locale.ROOT,
                            "frames=%d motionId=%d maxTrailQuads=%d sawBurst=%s sawZone=%s",
                            animFrameIdx,
                            animCleaveMotionId,
                            animCleaveMaxTrailQuads,
                            animCleaveSawBurst,
                            animCleaveSawZone),
                    now);
            subTicks = 0;
            cleanTicks = 0;
            cleaveIdleTicks = 0;
            cleaveRepositionCooldownTicks = 0;
            animAshPillarsSawZone = false;
            animAshPillarsMaxProgress = 0.0f;
            phase = Phase.ANIM_ASH_PILLARS_WAIT;
        }
    }

    private void tickAnimAshPillarsWait(Minecraft client, long now) {
        releaseAnimMovementKeys(client);
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost waiting for anim_05_ash_pillars");
        }
        RenderSample sample = opt.get();
        restoreBossFreeze(client);
        clearPlayerInvisibility(client);
        int motion = sample.motionId();
        if (motion == BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS
                && sample.motionProgress() <= 0.14f) {
            givePlayerInvisibility(client);
            positionSafeAnimCamera(
                    client,
                    player,
                    sample,
                    ANIM_ASH_PILLARS_DIST,
                    ANIM_ASH_PILLARS_ANGLE_DEG,
                    ANIM_ASH_PILLARS_TARGET_Y_OFFSET);
            selectEmptyHotbarSlot(player);
            animFrameIdx = 0;
            cleanTicks = 0;
            subTicks = 0;
            phase = Phase.ANIM_ASH_PILLARS_CAPTURE;
            return;
        }
        boolean idleOrWalk =
                motion == BossRenderSnapshot.MOTION_IDLE
                        || motion == BossRenderSnapshot.MOTION_WALK_DRAG;
        if (cleaveRepositionCooldownTicks > 0) {
            cleaveRepositionCooldownTicks--;
        }
        if (idleOrWalk) {
            cleaveIdleTicks++;
            if (cleaveIdleTicks == 4 || (cleaveIdleTicks > 4 && cleaveIdleTicks % 120 == 0)) {
                sendCommand(client, "hunt force-move DELAYED_ASH_PILLARS");
            }
            double bossDist = Math.hypot(
                    player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
            if (cleaveRepositionCooldownTicks == 0
                    && (bossDist > CLEAVE_AGGRO_MAX_BOSS_DIST || cleaveIdleTicks >= 50)) {
                teleportToCleaveAggroPosition(client, sample);
                cleaveIdleTicks = 0;
                cleaveRepositionCooldownTicks = CLEAVE_REPOSITION_COOLDOWN_TICKS;
            }
        } else {
            cleaveIdleTicks = 0;
        }
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_ASH_PILLARS_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (++subTicks > ANIM_ASH_PILLARS_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "Timed out waiting for DELAYED_ASH_PILLARS for anim_05 (lastMotion=%d progress=%.2f)",
                            motion,
                            sample.motionProgress()));
        }
    }

    private void tickAnimAshPillarsCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_05_ash_pillars capture");
        }
        RenderSample sample = opt.get();
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_ASH_PILLARS_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (sample.motionId() == BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS) {
            animAshPillarsMaxProgress = Math.max(animAshPillarsMaxProgress, sample.motionProgress());
        }
        if (AshvaldZoneRenderer.lastDrawn() != null) {
            animAshPillarsSawZone = true;
        }
        if (cleanTicks < 2) {
            cleanTicks++;
            return;
        }
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, CLIP_ASH_PILLARS_DIR, animFrameIdx++);
        if (animFrameIdx >= ANIM_ASH_PILLARS_FRAMES) {
            recordPass(
                    "anim_05_ash_pillars",
                    String.format(
                            Locale.ROOT,
                            "frames=%d maxProgress=%.2f sawZone=%s",
                            animFrameIdx,
                            animAshPillarsMaxProgress,
                            animAshPillarsSawZone),
                    now);
            subTicks = 0;
            cleanTicks = 0;
            animPhase2CamPositioned = false;
            animPhase2DamageSent = false;
            animPhase2DamageAttempts = 0;
            animPhase2SawIgnite = false;
            animPhase2SawMolten = false;
            animPhase2SawBurst = false;
            animPhase2IdleSettled = false;
            animPhase2IdleWaitTicks = 0;
            animPhase2IgniteCamChecked = false;
            animPhase2IgniteCleanTicks = 0;
            animPhase2FireWaitTicks = 0;
            phase = Phase.ANIM_PHASE2_SETUP;
        }
    }

    private void tickAnimPhase2Setup(Minecraft client, long now) {
        releaseAnimMovementKeys(client);
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_03_phase2_ignite setup");
        }
        RenderSample sample = opt.get();
        // Let Clip 2's attack motion finish first (max 50 ticks): positioning and firing the
        // Phase 2 damage while the boss is still mid-cleave/lunge shoots the ignite from a
        // stale, drifting camera. Aim + HUD clearing only while waiting.
        if (!animPhase2IdleSettled) {
            if (sample.motionId() == BossRenderSnapshot.MOTION_IDLE
                    || sample.motionId() == BossRenderSnapshot.MOTION_WALK_DRAG) {
                animPhase2IdleSettled = true;
            } else if (++animPhase2IdleWaitTicks < 50) {
                selectEmptyHotbarSlot(player);
                aimAtBoss(player, sample, ANIM_PHASE2_TARGET_Y_OFFSET);
                clearHudForShot(client, true, true);
                return;
            } else {
                animPhase2IdleSettled = true;
            }
        }
        // V3.17: wait for any residual player fire to extinguish (max 80 ticks) before
        // positioning/damage so vanilla first-person flames never enter Clip 3. The
        // 11.8m capture distance itself sits outside the 11.0m launch+ignite shockwave.
        if (player.isOnFire() && animPhase2FireWaitTicks < 80) {
            animPhase2FireWaitTicks++;
            selectEmptyHotbarSlot(player);
            aimAtBoss(player, sample, ANIM_PHASE2_TARGET_Y_OFFSET);
            clearHudForShot(client, true, true);
            return;
        }
        if (!animPhase2CamPositioned) {
            givePlayerInvisibility(client);
            positionSafeAnimCamera(
                    client,
                    player,
                    sample,
                    ANIM_PHASE2_DIST,
                    ANIM_PHASE2_ANGLE_DEG,
                    ANIM_PHASE2_TARGET_Y_OFFSET);
            selectEmptyHotbarSlot(player);
            animPhase2CamPositioned = true;
            cleanTicks = 0;
            subTicks = 0;
            return;
        }
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_PHASE2_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (!animPhase2DamageSent && cleanTicks < 3) {
            cleanTicks++;
            return;
        }
        if (sample.motionId() == BossRenderSnapshot.MOTION_PHASE2_IGNITE || sample.phase() >= 2) {
            // One-shot ignite re-lock: the boss may have drifted/turned since the pre-damage
            // lock, so re-place the camera exactly once when out of band, then wait 2 clean
            // ticks for the /tp chat to clear before frame 0. In-band needs no re-teleport.
            if (!animPhase2IgniteCamChecked) {
                animPhase2IgniteCamChecked = true;
                double bossDist = Math.hypot(
                        player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
                if (bossDist < 11.2 || bossDist > 13.4) {
                    positionSafeAnimCamera(
                            client,
                            player,
                            sample,
                            ANIM_PHASE2_DIST,
                            ANIM_PHASE2_ANGLE_DEG,
                            ANIM_PHASE2_TARGET_Y_OFFSET);
                    animPhase2IgniteCleanTicks = 0;
                    return;
                }
            } else if (animPhase2IgniteCleanTicks < 2) {
                animPhase2IgniteCleanTicks++;
                return;
            }
            animFrameIdx = 0;
            subTicks = 0;
            cleanTicks = 0;
            phase = Phase.ANIM_PHASE2_CAPTURE;
            return;
        }
        if (!animPhase2DamageSent || (subTicks % 16 == 0 && animPhase2DamageAttempts < 5)) {
            UUID uuid = sample.snapshot().entityUuid();
            double needed = Math.max(1000.0, sample.currentHp() - sample.maxHp() * 0.45);
            sendCommand(
                    client,
                    "damage " + uuid + " " + (int) Math.ceil(needed) + " minecraft:player_attack by " + user);
            animPhase2DamageSent = true;
            animPhase2DamageAttempts++;
        }
        if (++subTicks > 120) {
            throw new IllegalStateException(
                    "Ashvald did not enter Phase 2 ignite for anim_03_phase2_ignite (hp="
                            + sample.currentHp()
                            + "/"
                            + sample.maxHp()
                            + ", phase="
                            + sample.phase()
                            + ")");
        }
    }

    private void tickAnimPhase2Capture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_03_phase2_ignite capture");
        }
        RenderSample sample = opt.get();
        // V3.17: never teleport during capture (the 11.8m lock stays put through the
        // 11.0m shockwave); local aim + HUD clearing only.
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_PHASE2_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (sample.motionId() == BossRenderSnapshot.MOTION_PHASE2_IGNITE) {
            animPhase2SawIgnite = true;
        }
        if (sample.moltenIgnited()) {
            animPhase2SawMolten = true;
        }
        if (sample.slashBurst()) {
            animPhase2SawBurst = true;
        }
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, CLIP_PHASE2_IGNITE_DIR, animFrameIdx++);
        if (animFrameIdx >= ANIM_PHASE2_FRAMES) {
            recordPass(
                    "anim_03_phase2_ignite",
                    String.format(
                            Locale.ROOT,
                            "frames=%d phase=%d sawIgnite=%s sawMolten=%s sawBurst=%s",
                            animFrameIdx,
                            sample.phase(),
                            animPhase2SawIgnite,
                            animPhase2SawMolten,
                            animPhase2SawBurst),
                    now);
            subTicks = 0;
            cleanTicks = 0;
            animStaggerCamPositioned = false;
            animStaggerFinalCamLocked = false;
            animStaggerFinalCleanTicks = 0;
            animStaggerFinalIdleWaitTicks = 0;
            animStaggerPostIgniteTicks = 0;
            animStaggerChipCooldown = 0;
            animStaggerChipCount = 0;
            animStaggerSawKneel = false;
            animStaggerSawFlinch = false;
            animStaggerMinStance = Float.MAX_VALUE;
            animStaggerMaxStance = 0.0f;
            phase = Phase.ANIM_STAGGER_SETUP;
        }
    }

    private void tickAnimStaggerSetup(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_04_parry_stagger setup");
        }
        RenderSample sample = opt.get();
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_STAGGER_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        if (sample.motionId() == BossRenderSnapshot.MOTION_PHASE2_IGNITE) {
            animStaggerPostIgniteTicks = 0;
            if (++subTicks > 160) {
                throw new IllegalStateException("Phase 2 ignite did not finish before anim_04 setup");
            }
            return;
        }
        if (animStaggerPostIgniteTicks < 6) {
            animStaggerPostIgniteTicks++;
            return;
        }
        // Wait for any Phase 2 residual player fire to extinguish so vanilla first-person flames never appear in Clip 4.
        if (player.isOnFire() && subTicks < 140) {
            subTicks++;
            return;
        }
        if (!animStaggerCamPositioned) {
            givePlayerInvisibility(client);
            positionSafeAnimCamera(
                    client,
                    player,
                    sample,
                    ANIM_STAGGER_DIST,
                    ANIM_STAGGER_ANGLE_DEG,
                    ANIM_STAGGER_TARGET_Y_OFFSET);
            animStaggerCamPositioned = true;
            cleanTicks = 0;
            animStaggerChipCooldown = 4;
            return;
        }
        if (sample.motionId() == BossRenderSnapshot.MOTION_STAGGER_KNEEL
                || sample.snapshot().isStanceBroken()) {
            // Already kneeling during priming: lock capture framing once before frame 0 so
            // the fall reads as one continuous shot. Already in band (7.5..10.5m) -> capture
            // immediately with no re-/tp; after a re-/tp wait 3 clean ticks (chat clear) first.
            if (animStaggerFinalCamLocked) {
                if (animStaggerFinalCleanTicks < 3) {
                    animStaggerFinalCleanTicks++;
                    return;
                }
            } else {
                double bossDist = Math.hypot(
                        player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
                if (!(bossDist >= 7.5 && bossDist <= 10.5)) {
                    positionSafeAnimCamera(
                            client,
                            player,
                            sample,
                            ANIM_STAGGER_CAPTURE_DIST,
                            ANIM_STAGGER_ANGLE_DEG,
                            ANIM_STAGGER_TARGET_Y_OFFSET);
                    animStaggerFinalCamLocked = true;
                    animStaggerFinalCleanTicks = 0;
                    return;
                }
            }
            suppressBotFireOverlay(player);
            animFrameIdx = 0;
            subTicks = 0;
            cleanTicks = 0;
            animStaggerFinalCamLocked = false;
            animStaggerFinalCleanTicks = 0;
            animStaggerFinalIdleWaitTicks = 0;
            phase = Phase.ANIM_STAGGER_CAPTURE;
            return;
        }
        float curStance = sample.snapshot().stance();
        float maxStance = sample.snapshot().maxStance();
        float remainingStance = Math.max(0.0f, maxStance - curStance);
        // Prime posture buildup to within 1-2 hits of break using 12-tick spacing (> MC 10-tick noDamageTicks).
        boolean shouldChip =
                !animStaggerFinalCamLocked
                        && maxStance > 0.0f
                        && remainingStance > 10.0f
                        && sample.currentHp() > 250.0
                        && animStaggerChipCount < 16
                        && subTicks < 340;
        if (shouldChip) {
            subTicks++;
            if (animStaggerChipCooldown > 0) {
                animStaggerChipCooldown--;
            } else {
                sendCommand(
                        client,
                        "damage " + sample.snapshot().entityUuid() + " 20 minecraft:player_attack by " + user);
                animStaggerChipCount++;
                animStaggerChipCooldown = 12;
            }
            return;
        }
        double bossDist = Math.hypot(
                player.getX() - sample.renderX(), player.getZ() - sample.renderZ());
        if (!animStaggerFinalCamLocked
                && (bossDist < 6.4 || bossDist > 10.2)
                && cleanTicks == 0) {
            positionSafeAnimCamera(
                    client,
                    player,
                    sample,
                    ANIM_STAGGER_DIST,
                    ANIM_STAGGER_ANGLE_DEG,
                    ANIM_STAGGER_TARGET_Y_OFFSET);
            cleanTicks = 1;
            return;
        }
        if (player.isOnFire() && subTicks < 360) {
            subTicks++;
            cleanTicks = 0;
            return;
        }
        // Wait a full 12 ticks after the final priming chip so noDamageTicks expires cleanly before frame 4.
        if (cleanTicks < 12) {
            cleanTicks++;
            return;
        }
        // V3.17: wait (max 60 ticks) until the boss is not attacking (IDLE/WALK_DRAG),
        // then lock capture framing once (8.2m, -22deg sword side) before frame 0 so
        // frame 1 already faces the camera and the parry burst -> kneel fall -> f=22
        // fatal hit reads as one unbroken cinematic shot. The final /tp must be followed
        // by >= 4 clean ticks (clearHudForShot at the top of this method) so its chat
        // line is gone before frame 0 -- never capture on the /tp tick.
        if (!animStaggerFinalCamLocked) {
            boolean calmMotion =
                    sample.motionId() == BossRenderSnapshot.MOTION_IDLE
                            || sample.motionId() == BossRenderSnapshot.MOTION_WALK_DRAG;
            if (!calmMotion && animStaggerFinalIdleWaitTicks < 60) {
                animStaggerFinalIdleWaitTicks++;
                return;
            }
            positionSafeAnimCamera(
                    client,
                    player,
                    sample,
                    ANIM_STAGGER_CAPTURE_DIST,
                    ANIM_STAGGER_ANGLE_DEG,
                    ANIM_STAGGER_TARGET_Y_OFFSET);
            animStaggerFinalCamLocked = true;
            animStaggerFinalCleanTicks = 0;
            return;
        }
        if (animStaggerFinalCleanTicks < 4) {
            animStaggerFinalCleanTicks++;
            return;
        }
        // V3.29: re-verify after the final idle/clean wait that Ashvald did not
        // reignite the camera player right before Clip 4 frame 0.
        if (player.isOnFire() && subTicks < 420) {
            subTicks++;
            return;
        }
        suppressBotFireOverlay(player);
        animFrameIdx = 0;
        subTicks = 0;
        cleanTicks = 0;
        animStaggerFinalCamLocked = false;
        animStaggerFinalCleanTicks = 0;
        animStaggerFinalIdleWaitTicks = 0;
        phase = Phase.ANIM_STAGGER_CAPTURE;
    }

    private void tickAnimStaggerCapture(Minecraft client, long now) {
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException("Ashvald state lost during anim_04_parry_stagger capture");
        }
        RenderSample sample = opt.get();
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, ANIM_STAGGER_TARGET_Y_OFFSET);
        clearHudForShot(client, true, true);
        suppressBotFireOverlay(player);
        if (sample.snapshot().maxStance() > 0.0f) {
            float st = sample.snapshot().stance();
            animStaggerMinStance = Math.min(animStaggerMinStance, st);
            animStaggerMaxStance = Math.max(animStaggerMaxStance, st);
        }
        boolean staggeredNow =
                sample.motionId() == BossRenderSnapshot.MOTION_STAGGER_KNEEL
                        || sample.snapshot().isStanceBroken();
        if (staggeredNow) {
            animStaggerSawKneel = true;
        }
        if (sample.snapshot().isHitFlinch()
                || BossRenderClientState.get().hitFlinchAlpha(now) > 0.05f) {
            animStaggerSawFlinch = true;
        }
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        int f = animFrameIdx;
        // V3.17: never teleport mid-capture (the old < 4.2m guard warped the camera between
        // frames 4->5); the 8.2m locked framing + player invisibility needs no intrusion fix.
        if (sample.currentHp() > 150.0) {
            // Primed to remainingStance <= 10.0, one 40-damage hit at f=4 (max 12.0 stance
            // damage, backup f=16) breaks posture immediately inside the server's 3.0s
            // stagger window; the fatal follow-up at f=22 lands mid-kneel (40 frames total).
            if (!staggeredNow && (f == 4 || f == 16)) {
                sendCommand(
                        client,
                        "damage " + sample.snapshot().entityUuid() + " 40 minecraft:player_attack by " + user);
            } else if (staggeredNow && f == 22) {
                sendCommand(
                        client,
                        "damage " + sample.snapshot().entityUuid() + " 80 minecraft:player_attack by " + user);
            }
        }
        captureAnimFrame(client, CLIP_PARRY_STAGGER_DIR, animFrameIdx++);
        if (animFrameIdx >= ANIM_STAGGER_FRAMES) {
            float minSt = animStaggerMinStance == Float.MAX_VALUE ? 0.0f : animStaggerMinStance;
            recordPass(
                    "anim_04_parry_stagger",
                    String.format(
                            Locale.ROOT,
                            "frames=%d sawKneel=%s sawFlinch=%s stance=%.1f..%.1f",
                            animFrameIdx,
                            animStaggerSawKneel,
                            animStaggerSawFlinch,
                            minSt,
                            animStaggerMaxStance),
                    now);
            if (frozenBossUuid != null && !bossFreezeActive) {
                sendBossFreezeCommand(client, true);
                bossFreezeActive = true;
            }
            subTicks = 0;
            if (b209AnimEnabled) {
                // Clips 06-09 (new moves) run at the tail of the video phase, after
                // clip 05 (ash pillars) and the phase2/stagger clips; each move is
                // force-cast one at a time before the flush/encode phases.
                beginAnimForceMove(0);
            } else {
                phase = Phase.ANIM_FLUSH;
            }
        }
    }

    private void beginAnimForceMove(int index) {
        animForceMoveIndex = index;
        animForceMoveSent = false;
        animForceMovePrevMotionId = -1;
        animForceMoveMaxProgress = 0.0f;
        animForceMoveSawZone = false;
        animFrameIdx = 0;
        cleanTicks = 0;
        subTicks = 0;
        phase = Phase.ANIM_FORCE_MOVE_WAIT;
    }

    private void tickAnimForceMoveWait(Minecraft client, long now) {
        releaseAnimMovementKeys(client);
        ForceMoveClip spec = FORCE_MOVE_CLIPS.get(animForceMoveIndex);
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException(
                    "Ashvald state lost waiting for force-move " + spec.moveName());
        }
        RenderSample sample = opt.get();
        restoreBossFreeze(client);
        clearPlayerInvisibility(client);
        int motion = sample.motionId();
        // Transition edge into the forced motion (small-progress fallback covers a
        // missed edge while the runTick is paused by an in-flight screenshot write).
        boolean transitioned =
                animForceMoveSent
                        && motion == spec.motionId()
                        && (animForceMovePrevMotionId != spec.motionId()
                                || sample.motionProgress() <= 0.20f);
        animForceMovePrevMotionId = motion;
        if (transitioned) {
            givePlayerInvisibility(client);
            positionSafeAnimCamera(
                    client, player, sample, spec.dist(), spec.angleDeg(), spec.targetYOffset());
            selectEmptyHotbarSlot(player);
            animFrameIdx = 0;
            cleanTicks = 0;
            subTicks = 0;
            animForceMoveMaxProgress = sample.motionProgress();
            animForceMoveSawZone = false;
            phase = Phase.ANIM_FORCE_MOVE_CAPTURE;
            return;
        }
        boolean calm =
                motion == BossRenderSnapshot.MOTION_IDLE
                        || motion == BossRenderSnapshot.MOTION_WALK_DRAG;
        if (!animForceMoveSent && calm) {
            sendCommand(client, "hunt force-move " + spec.moveName());
            animForceMoveSent = true;
        } else if (animForceMoveSent && (subTicks == 200 || subTicks == 400)) {
            // Force-move ignored (e.g. cast while staggered/busy): re-send so the
            // transition edge can still be observed before the wait timeout.
            sendCommand(client, "hunt force-move " + spec.moveName());
        }
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, spec.targetYOffset());
        clearHudForShot(client, true, true);
        if (++subTicks > ANIM_FORCE_MOVE_WAIT_TIMEOUT_TICKS) {
            throw new IllegalStateException(
                    String.format(
                            Locale.ROOT,
                            "Timed out waiting for force-move %s transition for %s (lastMotion=%d progress=%.2f sent=%s)",
                            spec.moveName(),
                            spec.clipDir(),
                            motion,
                            sample.motionProgress(),
                            animForceMoveSent));
        }
    }

    private void tickAnimForceMoveCapture(Minecraft client, long now) {
        ForceMoveClip spec = FORCE_MOVE_CLIPS.get(animForceMoveIndex);
        LocalPlayer player = client.player;
        Optional<RenderSample> opt = BossRenderClientState.get().sample(now);
        if (player == null || opt.isEmpty()) {
            throw new IllegalStateException(
                    "Ashvald state lost during force-move " + spec.moveName() + " capture");
        }
        RenderSample sample = opt.get();
        selectEmptyHotbarSlot(player);
        aimAtBoss(player, sample, spec.targetYOffset());
        clearHudForShot(client, true, true);
        if (sample.motionId() == spec.motionId()) {
            animForceMoveMaxProgress =
                    Math.max(animForceMoveMaxProgress, sample.motionProgress());
        }
        if (AshvaldZoneRenderer.lastDrawn() != null) {
            animForceMoveSawZone = true;
        }
        if (cleanTicks < 2) {
            cleanTicks++;
            return;
        }
        if (pendingAnimWrites.get() >= ANIM_MAX_PENDING) {
            return;
        }
        captureAnimFrame(client, spec.clipDir(), animFrameIdx++);
        if (animFrameIdx >= spec.targetFrames()) {
            recordPass(
                    spec.stepName(),
                    String.format(
                            Locale.ROOT,
                            "frames=%d move=%s motionId=%d maxProgress=%.2f sawZone=%s",
                            animFrameIdx,
                            spec.moveName(),
                            spec.motionId(),
                            animForceMoveMaxProgress,
                            animForceMoveSawZone),
                    now);
            int next = animForceMoveIndex + 1;
            if (next < FORCE_MOVE_CLIPS.size()) {
                beginAnimForceMove(next);
            } else {
                if (frozenBossUuid != null && !bossFreezeActive) {
                    sendBossFreezeCommand(client, true);
                    bossFreezeActive = true;
                }
                subTicks = 0;
                phase = Phase.ANIM_FLUSH;
            }
        }
    }

    private void tickAnimFlush(Minecraft client, long now) {
        if (pendingAnimWrites.get() > 0) {
            subTicks++;
            if (subTicks > 800) {
                throw new IllegalStateException(
                        "Timed out flushing B-209 animation frames, remaining="
                                + pendingAnimWrites.get());
            }
            return;
        }
        shutdownAnimWriter();
        recordPass(
                "anim_flush",
                "flushed all sequential PNG frames for " + EXPECTED_ANIM_CLIPS + " clips",
                now);
        startAnimWebpEncoding(client);
        subTicks = 0;
        phase = Phase.ANIM_ENCODE;
    }

    private void tickAnimEncode(long now) {
        if (!animEncodeDone.get()) {
            if (++subTicks > 2400) {
                throw new IllegalStateException("Timed out encoding B-209 Animated WebP clips");
            }
            return;
        }
        long okCount = animations.stream().filter(a -> "OK".equals(a.status()) && a.bytes() > 0L).count();
        long totalBytes = animations.stream().mapToLong(AnimClipRecord::bytes).sum();
        String detail = String.format(
                Locale.ROOT,
                "webpOk=%d/%d totalBytes=%d ffmpeg=%s",
                okCount,
                EXPECTED_ANIM_CLIPS,
                totalBytes,
                resolvedFfmpegPath == null ? "missing" : resolvedFfmpegPath);
        stepResults.add(
                new StepResult(
                        "anim_encode_webp",
                        okCount == EXPECTED_ANIM_CLIPS ? "PASS" : "WARN",
                        detail,
                        Math.max(0L, now - stepStartMs)));
        stepStartMs = now;
        subTicks = 0;
        phase = Phase.CLEANUP_AND_FINISH;
    }

    private void tickCleanupAndFinish(Minecraft client, long now) throws IOException {
        if (subTicks == 0) {
            restoreBossFreeze(client);
            shutdownAnimWriter();
            if (client != null && client.options != null) {
                client.options.chatVisibility().set(ChatVisiblity.FULL);
            }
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

    /**
     * Places the camera at an open-floor Colosseum coordinate (radius <= 20.5m around 0.5, 0.5)
     * preferring {@code preferredAngleDeg}, falling back to mirror/inward flanks if a wall clamp
     * would squeeze the camera too close to Ashvald.
     */
    private void positionSafeAnimCamera(
            Minecraft client,
            LocalPlayer player,
            RenderSample sample,
            double preferredDist,
            double preferredAngleDeg,
            double targetYOffset) {
        double bx = sample.renderX();
        double by = sample.renderY();
        double bz = sample.renderZ();
        double toCenterAngleDeg =
                Math.toDegrees(Math.atan2(-(0.5 - bx), 0.5 - bz)) - sample.renderYawDeg();
        double[] candidates = {
            preferredAngleDeg,
            -preferredAngleDeg,
            preferredAngleDeg + 35.0,
            -preferredAngleDeg - 35.0,
            toCenterAngleDeg
        };
        double bestX = bx;
        double bestZ = bz;
        double bestErr = Double.POSITIVE_INFINITY;
        for (double angDeg : candidates) {
            double rad = Math.toRadians(sample.renderYawDeg() + angDeg);
            double rawX = bx + -Math.sin(rad) * preferredDist;
            double rawZ = bz + Math.cos(rad) * preferredDist;
            double[] clamped = clampArenaPoint(rawX, rawZ, ANIM_SAFE_ARENA_RADIUS);
            double actualDist = Math.hypot(clamped[0] - bx, clamped[1] - bz);
            double err = Math.abs(actualDist - preferredDist);
            if (err < bestErr) {
                bestErr = err;
                bestX = clamped[0];
                bestZ = clamped[1];
                if (err < 0.25) {
                    break;
                }
            }
        }
        double camY = by + 0.05;
        double targetY = by + targetYOffset;
        sendCommand(
                client,
                String.format(
                        Locale.ROOT,
                        "tp %s %.2f %.2f %.2f facing %.2f %.2f %.2f",
                        user,
                        bestX,
                        camY,
                        bestZ,
                        bx,
                        targetY,
                        bz));
        aimAtBoss(player, sample, targetYOffset);
    }

    /**
     * Places a stationary diagonal-flank camera ~9m off the midpoint of Ashvald's 14m DRAG_LUNGE
     * path so smooth local panning ({@link #aimAtBoss}) captures the full dash + uppercut shockwave
     * without mid-clip teleport jitter.
     */
    private void positionLungeSideCamera(
            Minecraft client,
            LocalPlayer player,
            RenderSample sample,
            double dist,
            double targetYOffset) {
        double sx = sample.renderX();
        double sy = sample.renderY();
        double sz = sample.renderZ();
        double dx = sample.snapshot().targetX() - sx;
        double dz = sample.snapshot().targetZ() - sz;
        double len = Math.hypot(dx, dz);
        if (!Double.isFinite(len) || len < 1.0) {
            double yawRad = Math.toRadians(sample.renderYawDeg());
            dx = -Math.sin(yawRad) * 10.0;
            dz = Math.cos(yawRad) * 10.0;
            len = 10.0;
        }
        double fx = dx / len;
        double fz = dz / len;
        double midX = sx + dx * 0.45;
        double midZ = sz + dz * 0.45;
        double[][] flanks = {
            {-fz * 0.88 + fx * 0.47, fx * 0.88 + fz * 0.47},
            {fz * 0.88 + fx * 0.47, -fx * 0.88 + fz * 0.47}
        };
        double bestX = midX;
        double bestZ = midZ;
        double bestScore = -1.0;
        for (double[] dir : flanks) {
            double rawX = midX + dir[0] * dist;
            double rawZ = midZ + dir[1] * dist;
            double[] clamped = clampArenaPoint(rawX, rawZ, ANIM_SAFE_ARENA_RADIUS);
            double score = Math.min(
                    Math.hypot(clamped[0] - midX, clamped[1] - midZ),
                    Math.hypot(clamped[0] - sx, clamped[1] - sz));
            if (score > bestScore) {
                bestScore = score;
                bestX = clamped[0];
                bestZ = clamped[1];
            }
        }
        sendCommand(
                client,
                String.format(
                        Locale.ROOT,
                        "tp %s %.2f %.2f %.2f facing %.2f %.2f %.2f",
                        user,
                        bestX,
                        sy + 0.05,
                        bestZ,
                        sx,
                        sy + targetYOffset,
                        sz));
        aimAtBoss(player, sample, targetYOffset);
    }

    private static double[] clampArenaPoint(double x, double z, double maxRadius) {
        double dx = x - 0.5;
        double dz = z - 0.5;
        double r = Math.hypot(dx, dz);
        if (r > maxRadius && r > 1e-6) {
            double scale = maxRadius / r;
            return new double[] {0.5 + dx * scale, 0.5 + dz * scale};
        }
        return new double[] {x, z};
    }

    // Clip 1 holds movement keys via setDown(true) each tick; always release them all on
    // capture end / freeze / phase transitions / disconnect / failure so the bot never
    // keeps walking (or sneaking) into later clips.
    private static void releaseAnimMovementKeys(Minecraft client) {
        if (client == null || client.options == null) {
            return;
        }
        if (client.options.keyLeft != null) {
            client.options.keyLeft.setDown(false);
        }
        if (client.options.keyRight != null) {
            client.options.keyRight.setDown(false);
        }
        if (client.options.keyUp != null) {
            client.options.keyUp.setDown(false);
        }
        if (client.options.keyDown != null) {
            client.options.keyDown.setDown(false);
        }
        if (client.options.keyShift != null) {
            client.options.keyShift.setDown(false);
        }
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
        releaseAnimMovementKeys(client);
        if (client != null && client.options != null) {
            client.options.chatVisibility().set(ChatVisiblity.FULL);
        }
        shutdownAnimWriter();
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

    private static boolean isB209AnimEnabled() {
        String env = System.getenv("FUGU_BOT_B209_ANIM");
        return Boolean.getBoolean("fugu.bot.b209Anim")
                || "1".equals(env)
                || "true".equalsIgnoreCase(env);
    }

    private ExecutorService ensureAnimWriter() {
        if (animWriter == null || animWriter.isShutdown()) {
            animWriter =
                    Executors.newSingleThreadExecutor(
                            r -> {
                                Thread t = new Thread(r, "fugu-b209-anim-writer");
                                t.setDaemon(true);
                                return t;
                            });
        }
        return animWriter;
    }

    private void shutdownAnimWriter() {
        if (animWriter != null) {
            if (pendingAnimWrites.get() > 0) {
                animWriter.shutdownNow();
            } else {
                animWriter.shutdown();
            }
            animWriter = null;
        }
    }

    private void captureAnimFrame(Minecraft client, String clipDir, int frameIndex) {
        suppressBotFireOverlay(client.player);
        Path outPath =
                resolveOutDir(client)
                        .resolve("anim")
                        .resolve(clipDir)
                        .resolve(String.format(Locale.ROOT, "frame_%04d.png", frameIndex));
        ExecutorService writer = ensureAnimWriter();
        pendingAnimWrites.incrementAndGet();
        try {
            Screenshot.takeScreenshot(
                    client.gameRenderer.mainRenderTarget(),
                    img -> {
                        try {
                            writer.execute(
                                    () -> {
                                        try (NativeImage nativeImage = img) {
                                            Files.createDirectories(outPath.getParent());
                                            nativeImage.writeToFile(outPath);
                                        } catch (Throwable t) {
                                            screenshotError.compareAndSet(null, t);
                                        } finally {
                                            pendingAnimWrites.decrementAndGet();
                                        }
                                    });
                        } catch (Throwable submitErr) {
                            try {
                                img.close();
                            } catch (Throwable ignored) {
                            }
                            pendingAnimWrites.decrementAndGet();
                            screenshotError.compareAndSet(null, submitErr);
                        }
                    });
        } catch (Throwable takeErr) {
            pendingAnimWrites.decrementAndGet();
            screenshotError.compareAndSet(null, takeErr);
        }
    }

    private void startAnimWebpEncoding(Minecraft client) {
        Path outDir = resolveOutDir(client);
        animations.clear();
        animEncodeDone.set(false);
        Thread encoder =
                new Thread(
                        () -> {
                            try {
                                encodeAllAnimClips(outDir);
                            } catch (Throwable t) {
                                LOG.error("Unexpected error while encoding B-209 Animated WebP clips", t);
                            } finally {
                                animEncodeDone.set(true);
                            }
                        },
                        "fugu-b209-webp-encoder");
        encoder.setDaemon(true);
        encoder.start();
    }

    private void encodeAllAnimClips(Path outDir) {
        String ffmpegExe = resolveFfmpegExecutable();
        resolvedFfmpegPath = ffmpegExe;
        for (AnimClipSpec spec : ANIM_CLIP_SPECS) {
            Path framesDir = outDir.resolve("anim").resolve(spec.clipDir());
            Path webpPath = outDir.resolve(spec.webpName());
            int captured = countCapturedFrames(framesDir);
            if (ffmpegExe == null) {
                String err =
                        "ffmpeg not found (checked C:\\fugu-work\\tools\\ffmpeg\\bin\\ffmpeg.exe, "
                                + "C:\\fugu-work\\tools\\ffmpeg\\ffmpeg.exe, and PATH); sequential PNGs retained";
                LOG.warn("Skipping WebP encode for {}: {}", spec.clipDir(), err);
                animations.add(
                        new AnimClipRecord(
                                spec.clipDir(),
                                framesDir.toAbsolutePath().toString(),
                                captured,
                                spec.targetFrames(),
                                spec.webpName(),
                                webpPath.toAbsolutePath().toString(),
                                0L,
                                "FFMPEG_MISSING",
                                err));
                continue;
            }
            animations.add(encodeSingleAnimClip(ffmpegExe, spec, framesDir, webpPath, captured));
        }
    }

    private static AnimClipRecord encodeSingleAnimClip(
            String ffmpegExe, AnimClipSpec spec, Path framesDir, Path webpPath, int captured) {
        if (captured <= 0) {
            String err = "No sequential PNG frames found in " + framesDir.toAbsolutePath();
            LOG.warn("Skipping WebP encode for {}: {}", spec.clipDir(), err);
            return new AnimClipRecord(
                    spec.clipDir(),
                    framesDir.toAbsolutePath().toString(),
                    captured,
                    spec.targetFrames(),
                    spec.webpName(),
                    webpPath.toAbsolutePath().toString(),
                    0L,
                    "ENCODE_FAILED",
                    err);
        }
        try {
            Files.createDirectories(webpPath.getParent());
            ProcessBuilder pb =
                    new ProcessBuilder(
                            ffmpegExe,
                            "-y",
                            "-framerate",
                            Integer.toString(ANIM_FRAMERATE),
                            "-i",
                            "frame_%04d.png",
                            "-vcodec",
                            "libwebp_anim",
                            "-lossless",
                            "0",
                            "-q:v",
                            "78",
                            "-loop",
                            "0",
                            "-vf",
                            "scale=960:-1:flags=lanczos",
                            webpPath.toAbsolutePath().toString());
            pb.directory(framesDir.toFile());
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            StringBuilder outputTail = new StringBuilder();
            Thread drainer =
                    new Thread(
                            () -> {
                                try (BufferedReader reader =
                                        new BufferedReader(
                                                new InputStreamReader(
                                                        proc.getInputStream(), StandardCharsets.UTF_8))) {
                                    String line;
                                    while ((line = reader.readLine()) != null) {
                                        if (outputTail.length() > 1200) {
                                            outputTail.delete(0, outputTail.length() - 800);
                                        }
                                        outputTail.append(line).append(' ');
                                    }
                                } catch (IOException ignored) {
                                }
                            },
                            "fugu-b209-ffmpeg-drain");
            drainer.setDaemon(true);
            drainer.start();
            boolean exited = proc.waitFor(FFMPEG_CLIP_TIMEOUT_SEC, TimeUnit.SECONDS);
            if (!exited) {
                proc.destroyForcibly();
                drainer.join(2_000L);
                String err = "ffmpeg timed out after " + FFMPEG_CLIP_TIMEOUT_SEC + "s";
                LOG.warn("WebP encode failed for {}: {}", spec.clipDir(), err);
                return new AnimClipRecord(
                        spec.clipDir(),
                        framesDir.toAbsolutePath().toString(),
                        captured,
                        spec.targetFrames(),
                        spec.webpName(),
                        webpPath.toAbsolutePath().toString(),
                        0L,
                        "ENCODE_FAILED",
                        err);
            }
            drainer.join(2_000L);
            int code = proc.exitValue();
            long size = Files.isRegularFile(webpPath) ? Files.size(webpPath) : 0L;
            if (code != 0 || size <= 0L) {
                String err =
                        "ffmpeg exit="
                                + code
                                + " bytes="
                                + size
                                + " output="
                                + outputTail.toString().trim();
                LOG.warn("WebP encode failed for {}: {}", spec.clipDir(), err);
                return new AnimClipRecord(
                        spec.clipDir(),
                        framesDir.toAbsolutePath().toString(),
                        captured,
                        spec.targetFrames(),
                        spec.webpName(),
                        webpPath.toAbsolutePath().toString(),
                        size,
                        "ENCODE_FAILED",
                        err);
            }
            LOG.info(
                    "Encoded Animated WebP {} ({} frames -> {} bytes)",
                    webpPath.toAbsolutePath(),
                    captured,
                    size);
            return new AnimClipRecord(
                    spec.clipDir(),
                    framesDir.toAbsolutePath().toString(),
                    captured,
                    spec.targetFrames(),
                    spec.webpName(),
                    webpPath.toAbsolutePath().toString(),
                    size,
                    "OK",
                    null);
        } catch (Throwable t) {
            String err = t.getClass().getSimpleName() + ": " + (t.getMessage() == null ? "" : t.getMessage());
            LOG.warn("WebP encode exception for {}: {}", spec.clipDir(), err);
            return new AnimClipRecord(
                    spec.clipDir(),
                    framesDir.toAbsolutePath().toString(),
                    captured,
                    spec.targetFrames(),
                    spec.webpName(),
                    webpPath.toAbsolutePath().toString(),
                    0L,
                    "ENCODE_FAILED",
                    err);
        }
    }

    private static String resolveFfmpegExecutable() {
        List<Path> candidates =
                List.of(
                        Path.of("C:\\fugu-work\\tools\\ffmpeg\\bin\\ffmpeg.exe"),
                        Path.of("C:\\fugu-work\\tools\\ffmpeg\\ffmpeg.exe"));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().toString();
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null && !pathEnv.isBlank()) {
            for (String entry : pathEnv.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (entry == null || entry.isBlank()) {
                    continue;
                }
                String cleaned = entry.trim().replace("\"", "");
                if (cleaned.isEmpty()) {
                    continue;
                }
                for (String exe : List.of("ffmpeg.exe", "ffmpeg")) {
                    try {
                        Path p = Path.of(cleaned, exe);
                        if (Files.isRegularFile(p)) {
                            return p.toAbsolutePath().toString();
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static int countCapturedFrames(Path framesDir) {
        if (!Files.isDirectory(framesDir)) {
            return 0;
        }
        int count = 0;
        try (var stream = Files.list(framesDir)) {
            for (Path p : stream.toList()) {
                String name = p.getFileName() == null ? "" : p.getFileName().toString();
                if (name.startsWith("frame_") && name.endsWith(".png") && Files.isRegularFile(p)) {
                    count++;
                }
            }
        } catch (IOException ignored) {
        }
        return count;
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
        boolean animFramesOk =
                !b209AnimEnabled
                        || (animations.size() == EXPECTED_ANIM_CLIPS
                                && animations.stream()
                                        .allMatch(a -> a.framesCaptured() >= a.targetFrames()));
        boolean pass = "PASS".equals(status) && allExpectedNonEmpty && animFramesOk;
        long animWebpOk =
                animations.stream().filter(a -> "OK".equals(a.status()) && a.bytes() > 0L).count();
        StringBuilder sb = new StringBuilder(2048);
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
                .append(", \"expectedScreenshots\": ").append(EXPECTED_SCREENSHOTS)
                .append(", \"animMode\": ").append(b209AnimEnabled)
                .append(", \"animClipsCaptured\": ").append(animations.size())
                .append(", \"animExpectedClips\": ").append(b209AnimEnabled ? EXPECTED_ANIM_CLIPS : 0)
                .append(", \"animWebpGenerated\": ").append(animWebpOk)
                .append(", \"ffmpegPath\": ")
                .append(resolvedFfmpegPath == null ? "null" : "\"" + escapeJson(resolvedFfmpegPath) + "\"")
                .append(" },\n");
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
        sb.append("  ],\n  \"animations\": [\n");
        for (int i = 0; i < animations.size(); i++) {
            AnimClipRecord anim = animations.get(i);
            sb.append("    { \"name\": \"").append(escapeJson(anim.name()))
                    .append("\", \"framesDir\": \"").append(escapeJson(anim.framesDir()))
                    .append("\", \"framesCaptured\": ").append(anim.framesCaptured())
                    .append(", \"targetFrames\": ").append(anim.targetFrames())
                    .append(", \"webpName\": \"").append(escapeJson(anim.webpName()))
                    .append("\", \"webpPath\": \"").append(escapeJson(anim.webpPath()))
                    .append("\", \"bytes\": ").append(anim.bytes())
                    .append(", \"status\": \"").append(escapeJson(anim.status()))
                    .append("\", \"error\": ")
                    .append(anim.error() == null ? "null" : "\"" + escapeJson(anim.error()) + "\"")
                    .append(" }");
            sb.append(i + 1 < animations.size() ? ",\n" : "\n");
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
        if (client != null && client.options != null) {
            client.options.chatVisibility().set(ChatVisiblity.HIDDEN);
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

    /** Clears the local bot's fire flag so vanilla first-person flames never obscure capture frames. */
    private static void suppressBotFireOverlay(LocalPlayer player) {
        if (player != null) {
            player.clearFire();
            player.setSharedFlagOnFire(false);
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
