package dev.fugu.companion.client.boss;

/**
 * Pure-Java animation-playback controller for the GLB Ashvald boss (protocol v2 era):
 * motion-id to clip-name mapping, anti-flap locomotion hysteresis, distance-driven
 * walk stride phase, crossfade bookkeeping, Elden-style nonlinear attack time-warp,
 * per-clip slash/drag/impact windows, emissive/ignition-wave curves, and head tracking.
 *
 * <p>Anti ice-slide rules: the walk clip's normalized time is the stride phase
 * accumulated from actually travelled distance ({@code deltaDist / 2.4m}), never wall
 * clock, and it freezes the moment the boss stops; the idle/walk choice uses speed
 * hysteresis plus a minimum hold time so 10Hz speed jitter cannot flap clips.
 *
 * <p>Slash/impact/drag windows mirror the server-tick alignment tuned in
 * {@link AshvaldMotionLibrary} (cleave 23t/34t of 58t, lunge 28t of 52t, feint spin
 * 22t of 54t, meteor 24t/37t of 66t, judgment 22t/32t/58t of 96t). The GLB
 * peaks are synced through the warp keys below: cleave {@code delayed_cleave}
 * (1..107f, 3.567s) uses the V3.10 front-facing sweeps described next, and
 * lunge {@code drag_lunge} (1..56f, 1.867s) drag_end 0.28 / blend_end 0.38
 * into slash peak 0.545 (window 0.44..0.60), so ribbon and hitstop land on
 * the real swings while the raw slash/impact windows stay anchored to the
 * server hits.
 *
 * <p>V3.10 cleave sync (Blender trajectory audit of {@code delayed_cleave} /
 * {@code Great_Sword_Slash_4.fbx}): Sweep #1 is the front-facing right-to-left
 * horizontal cleave at GLB {@code 0.195..0.285} ({@code faceYaw = -20°..+80°},
 * {@code tipZ = 2.3..5.2m}), followed by a back-turned 180° spin-rechamber at
 * GLB {@code 0.30..0.44} ({@code faceYaw = +116°..+145°}), followed by the
 * front-facing Sweep #2 at GLB {@code 0.455..0.535}
 * ({@code faceYaw = +42°..-7°}). The V3.10 warp below maps the raw server
 * slash windows only onto those two front-facing sweeps; the back-turned
 * rechamber GLB {@code 0.300..0.455} happens between slash windows so zero
 * reversal trail is recorded.
 *
 * <p>V3.11 Bot-03 sync audit (V3.9 evidence frame showed Ashvald's cape/back
 * to the 220° cone): the V3.9 warp mapped the Bot capture window (raw ticks
 * 20..22 of 58) into GLB {@code ~0.35..0.42}, inside the back-turned
 * rechamber ({@code faceYaw +116°..+145°}) — the root cause. The V3.10 warp
 * fixes that gross error (the same window now warps to GLB
 * {@code 0.237..0.269}, inside Sweep #1), but direct GLB trajectory
 * measurement (Head/Spine2/Hips world z-axis east-angle {@code atan2(x,z)}
 * sampled over {@code delayed_cleave}) shows Sweep #1 only crosses the true
 * frontal direction at GLB {@code ~0.240} (Head -6° / Spine2 +1° / Hips 0°):
 * by warped GLB {@code 0.26} Spine2 has already twisted ~+29° toward the
 * sword side and the cape swings camera-ward, which is exactly the
 * profile/back three-quarter look of the V3.10 {@code 03} frame. Sweep #2
 * likewise crosses frontal at GLB {@code ~0.505} (Head +8° / Spine2 -2° at
 * 0.50). No warp-key change was needed — the keys already land both server
 * slash windows on the audited sweeps with the rechamber strictly between
 * them — so V3.11 pins the frontal bands
 * ({@link #isCleaveFrontalCapture(int, float)}) and narrows
 * {@link #CLEAVE_CAPTURE_RAW_MIN}..{@link #CLEAVE_CAPTURE_RAW_MAX} to the
 * measured frontal crossing, so future warp edits cannot silently drift
 * the Bot shot back toward the cape.
 */
public final class AshvaldAnimationController {
    public static final float ENTER_WALK_SPEED = 0.08f;
    public static final float EXIT_WALK_SPEED = 0.03f;
    public static final long MIN_LOCOMOTION_HOLD_MS = 180L;
    /**
     * Ground distance covered by one full walk cycle (2 heavy steps; stride sync
     * denominator tuned for the 4.2m boss travelling at ~2.0–2.2 m/s).
     */
    public static final float WALK_STRIDE_METERS = 3.6f;
    /** Alias for {@link #WALK_STRIDE_METERS}. */
    public static final float STRIDE_LENGTH_METERS = WALK_STRIDE_METERS;

    /**
     * Raw delayed-cleave progress window (ticks 20.1..21.5 of 58) captured by
     * the Bot {@code 03-ashvald-cleave-aoe.png} shot. Under {@link #CLEAVE_WARP}
     * this warps to GLB {@code 0.239..0.261} — the measured frontal crossing
     * of Sweep #1 (Head/Spine2/Hips east-angle within ~±20° of boss front;
     * see {@link #CLEAVE_FRONTAL_GL_MIN_SWEEP1}) — strictly inside Sweep #1
     * ({@code 0.195..0.285}) and well before the back-turned rechamber
     * (GLB {@code 0.300..0.455} at raw {@code 0.435..0.50}).
     */
    public static final float CLEAVE_CAPTURE_RAW_MIN = 20.1f / 58.0f;
    public static final float CLEAVE_CAPTURE_RAW_MAX = 21.5f / 58.0f;

    /**
     * Warped-GLB frontal bands for {@code delayed_cleave} (V3.11 GLB
     * trajectory measurement, Head/Spine2/Hips z-axis east-angle): Sweep #1
     * crosses boss-front at GLB {@code ~0.240} and Sweep #2 at GLB
     * {@code ~0.505}; these bands keep the head within roughly ±20° of
     * front while the blade tip is extended across the front. The
     * back-turned rechamber (GLB {@code 0.300..0.455}) and the turned
     * sweep tails (GLB {@code >0.261} / {@code <0.490}) stay outside.
     */
    public static final float CLEAVE_FRONTAL_GL_MIN_SWEEP1 = 0.238f;
    public static final float CLEAVE_FRONTAL_GL_MAX_SWEEP1 = 0.261f;
    public static final float CLEAVE_FRONTAL_GL_MIN_SWEEP2 = 0.490f;
    public static final float CLEAVE_FRONTAL_GL_MAX_SWEEP2 = 0.516f;

    public static final float TRANSITION_ATTACK_ENTER_SEC = 0.28f;
    public static final float TRANSITION_NORMAL_SEC = 0.28f;
    public static final float TRANSITION_ATTACK_TO_IDLE_SEC = 0.34f;
    public static final float TRANSITION_STAGGER_SEC = 0.14f;
    /** Ignite -> idle/walk recovery crossfade (long, to hide the awakening-end jump). */
    public static final float TRANSITION_IGNITE_TO_LOCO_SEC = 0.36f;

    /** GLB clip names indexed by motion id (0..14). */
    public static final String[] CLIP_NAMES = {
        "idle",
        "walk_drag",
        "delayed_cleave",
        "drag_lunge",
        "feint_counter",
        "ash_pillars",
        "phase2_ignite",
        "sky_meteor_slam",
        "molten_judgment",
        "defeat",
        "stagger_kneel",
        "ash_vertical_cleave",
        "stomp_thrust",
        "inferno_whirlwind",
        "cross_rend"
    };

    private static final float HITSTOP_ADVANCE = 0.01f;
    private static final float MAX_HEAD_LOOK_DEG = 45.0f;

    // Nonlinear warp keyframes (raw -> warped), piecewise-linear between keys.
    // Windup segments compress progress (heavy, held), swing segments steepen
    // (explosive acceleration), a short near-plateau follows each impact
    // (hitstop), and the tail keeps a clearly nonzero slope (no mannequin freeze).
    private static final float[] CLEAVE_RAW = {0.0f, 0.22f, 0.28f, 0.30f, 0.397f, 0.435f, 0.50f, 0.53f, 0.586f, 0.625f, 0.79f, 0.90f, 1.0f};
    // V3.10 sync (delayed_cleave 1..107f, 3.567s; Blender trajectory audit of
    // Great_Sword_Slash_4.fbx): map the server slash windows (raw 0.30..0.397 =
    // 23t impact, raw 0.50..0.586 = 34t impact) only onto the two front-facing
    // GLB sweeps — Hit #1 Sweep #1 at GLB 0.195..0.285 (raw 0.30 -> 0.195,
    // raw 0.397 -> 0.285) and Hit #2 Sweep #2 at GLB 0.455..0.535 (raw 0.50 ->
    // 0.455, raw 0.586 -> 0.535). The back-turned 180° spin-rechamber at GLB
    // 0.300..0.455 happens between the slash windows so zero reversal trail is
    // recorded (previously raw 0.30..0.397 spanned GLB 0.245..0.481 across BOTH
    // sweeps and the back-turned reversal, twisting the ribbon into an S-curve
    // and facing Ashvald away). The 0.397..0.435 / 0.586..0.625 segments are
    // hitstop plateaus.
    // V3.39: deeper apex coil (0.22..0.28) + sharper post-impact hitstop weight (0.397..0.435, 0.586..0.625) while keeping all GLB sweep locks exact.
    private static final float[] CLEAVE_WARP = {0.0f, 0.06f, 0.095f, 0.195f, 0.285f, 0.300f, 0.455f, 0.495f, 0.535f, 0.543f, 0.78f, 0.90f, 1.0f};
    private static final float[] LUNGE_RAW = {0.0f, 0.15f, 0.20f, 0.346f, 0.42f, 0.48f, 0.538f, 0.585f, 0.66f, 1.0f};
    // V3.39: heavier initial drag windup + tighter uppercut hitstop plateau.
    private static final float[] LUNGE_WARP = {0.0f, 0.05f, 0.09f, 0.28f, 0.44f, 0.52f, 0.545f, 0.552f, 0.68f, 1.0f};
    private static final float[] FEINT_RAW = {0.0f, 0.18f, 0.26f, 0.296f, 0.407f, 0.455f, 0.72f, 1.0f};
    private static final float[] FEINT_WARP = {0.0f, 0.09f, 0.12f, 0.17f, 0.43f, 0.438f, 0.72f, 1.0f};
    // V3.40: crisp raise (0..0.11) -> decisive single-beat plunge (0.11..0.19) syncing with 1st lightning strike (~0.206) -> locked hold (0.19..0.78) -> firm pullout.
    private static final float[] ASH_RAW = {0.0f, 0.11f, 0.19f, 0.24f, 0.78f, 0.94f, 1.0f};
    private static final float[] ASH_WARP = {0.0f, 0.11f, 0.195f, 0.24f, 0.78f, 0.94f, 1.0f};
    // V3.40: swift skyward raise (0..0.18) -> sustained burning hold (0.18..0.76) -> heavy lower to combat stance (0.76..1.0).
    private static final float[] IGNITE_RAW = {0.0f, 0.18f, 0.76f, 1.0f};
    private static final float[] IGNITE_WARP = {0.0f, 0.18f, 0.76f, 1.0f};
    private static final float[] SKY_RAW = {0.0f, 0.09f, 0.24f, 0.30f, 0.364f, 0.41f, 0.561f, 0.605f, 1.0f};
    private static final float[] SKY_WARP = {0.0f, 0.06f, 0.20f, 0.26f, 0.38f, 0.39f, 0.58f, 0.60f, 1.0f};
    private static final float[] MOLTEN_RAW = {0.0f, 0.13f, 0.229f, 0.265f, 0.285f, 0.333f, 0.370f, 0.52f, 0.604f, 0.65f, 0.76f, 1.0f};
    private static final float[] MOLTEN_WARP = {0.0f, 0.08f, 0.24f, 0.25f, 0.28f, 0.35f, 0.36f, 0.50f, 0.62f, 0.635f, 0.75f, 1.0f};
    // V3.41 (56t, straight-line impact at 21t): slow charge -> explosive swing-down
    // over raw 0.30..0.375 (warped 0.12..0.32) -> hitstop plateau 0.375..0.44 -> recovery.
    private static final float[] VERTICAL_RAW = {0.0f, 0.18f, 0.26f, 0.30f, 21.0f / 56.0f, 0.44f, 0.62f, 0.84f, 1.0f};
    private static final float[] VERTICAL_WARP = {0.0f, 0.05f, 0.09f, 0.12f, 0.32f, 0.335f, 0.56f, 0.84f, 1.0f};
    // V3.41 (60t, stomp at 16t, thrust at 34t): foot lift lags -> rapid stomp down over
    // raw 0.20..0.267 -> pull-back -> explosive thrust over raw 0.46..0.567 ->
    // hitstop plateau 0.567..0.62 -> recovery.
    private static final float[] STOMP_RAW = {0.0f, 0.12f, 0.20f, 16.0f / 60.0f, 0.32f, 0.46f, 34.0f / 60.0f, 0.62f, 0.82f, 1.0f};
    private static final float[] STOMP_WARP = {0.0f, 0.04f, 0.07f, 0.24f, 0.28f, 0.40f, 0.62f, 0.635f, 0.84f, 1.0f};
    // V3.41 (74t, spin impacts at 22t/40t): drawn coil -> explosive first spin over
    // raw 0.22..0.297 -> re-coil while advancing -> explosive second spin over raw
    // 0.40..0.541 -> hitstop plateau 0.541..0.59 -> residual recovery.
    private static final float[] WHIRLWIND_RAW = {0.0f, 0.10f, 0.22f, 22.0f / 74.0f, 0.34f, 0.40f, 40.0f / 74.0f, 0.59f, 0.78f, 1.0f};
    private static final float[] WHIRLWIND_WARP = {0.0f, 0.04f, 0.08f, 0.30f, 0.34f, 0.38f, 0.62f, 0.635f, 0.84f, 1.0f};
    // V3.41 (78t, fan impacts at 20t/30t, cross blast at 52t): two explosive fan
    // cleaves with hitstops -> slow explosion charge (raw 0.44..0.60) ->
    // explosive blast sweep over raw 0.60..0.667 -> hitstop plateau 0.667..0.72.
    private static final float[] CROSS_RAW = {0.0f, 0.10f, 0.16f, 0.20f, 20.0f / 78.0f, 0.30f, 0.33f, 30.0f / 78.0f, 0.44f, 0.52f, 0.60f, 52.0f / 78.0f, 0.72f, 0.88f, 1.0f};
    private static final float[] CROSS_WARP = {0.0f, 0.04f, 0.07f, 0.09f, 0.22f, 0.25f, 0.28f, 0.40f, 0.415f, 0.50f, 0.56f, 0.74f, 0.755f, 0.90f, 1.0f};

    private int currentMotionId = BossRenderSnapshot.MOTION_IDLE;
    private int previousMotionId = BossRenderSnapshot.MOTION_IDLE;
    private String currentClip = clipNameForMotion(BossRenderSnapshot.MOTION_IDLE);
    private String previousClip = currentClip;
    private float currentNormalizedTime = 0.0f;
    private float previousNormalizedTime = 0.0f;
    private float blendAlpha = 1.0f;
    private float blendDurationSec = 0.0f;
    private float blendElapsedSec = 0.0f;
    private int currentDurationMs = 0;
    private int previousDurationMs = 0;

    private float walkPhase = 0.0f;
    private boolean walking = false;
    private long locoChangedAtMs = 0L;
    private boolean locoHoldStarted = false;
    private float lastSpeed = 0.0f;

    private double lastX = 0.0;
    private double lastZ = 0.0;
    private boolean hasLastPosition = false;
    private long lastUpdateMs = 0L;
    private boolean hasLastUpdate = false;

    public AshvaldAnimationController() {}

    // --- Clip mapping -------------------------------------------------------

    /** Standard GLB clip name for a motion id; unknown ids fall back to {@code idle}. */
    public static String clipNameForMotion(int motionId) {
        if (motionId < 0 || motionId >= CLIP_NAMES.length) {
            return CLIP_NAMES[BossRenderSnapshot.MOTION_IDLE];
        }
        return CLIP_NAMES[motionId];
    }

    public static String clipNameForMotionId(int motionId) {
        return clipNameForMotion(motionId);
    }

    public static String clipForMotion(int motionId) {
        return clipNameForMotion(motionId);
    }

    public static String clipName(int motionId) {
        return clipNameForMotion(motionId);
    }

    public static String motionToClip(int motionId) {
        return clipNameForMotion(motionId);
    }

    /** Sanitizes a raw motion id to the valid range, defaulting to idle. */
    public static int sanitizeMotionId(int motionId) {
        return motionId >= 0 && motionId < BossRenderSnapshot.MOTION_COUNT
                ? motionId
                : BossRenderSnapshot.MOTION_IDLE;
    }

    /**
     * Attack clips (2..8 and the V3.41 moves 11..14) that enter with the fast
     * crossfade. Defeat (9) and stagger kneel (10) are deliberately excluded.
     */
    public static boolean isAttackMotion(int motionId) {
        return (motionId >= BossRenderSnapshot.MOTION_DELAYED_CLEAVE
                        && motionId <= BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT)
                || (motionId >= BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE
                        && motionId <= BossRenderSnapshot.MOTION_CROSS_REND);
    }

    /**
     * Crossfade duration for a motion change: stagger-break entry 0.12s, attack
     * entry 0.14s, ignite-to-idle/walk recovery 0.32s, attack-to-idle recovery
     * 0.26s, everything else (including idle/walk locomotion swaps) 0.20s.
     */
    public static float transitionDurationSec(int fromMotionId, int toMotionId) {
        int from = sanitizeMotionId(fromMotionId);
        int to = sanitizeMotionId(toMotionId);
        if (to == BossRenderSnapshot.MOTION_STAGGER_KNEEL) {
            return TRANSITION_STAGGER_SEC;
        }
        if (isAttackMotion(to)) {
            return TRANSITION_ATTACK_ENTER_SEC;
        }
        if (from == BossRenderSnapshot.MOTION_PHASE2_IGNITE
                && (to == BossRenderSnapshot.MOTION_IDLE || to == BossRenderSnapshot.MOTION_WALK_DRAG)) {
            return TRANSITION_IGNITE_TO_LOCO_SEC;
        }
        if (isAttackMotion(from) && to == BossRenderSnapshot.MOTION_IDLE) {
            return TRANSITION_ATTACK_TO_IDLE_SEC;
        }
        return TRANSITION_NORMAL_SEC;
    }

    // --- Nonlinear attack warp ----------------------------------------------

    /**
     * Elden-style nonlinear time warp for attack clips. Lagging windup poses are
     * held (warped &lt; raw), the swing accelerates hard into the impact, a short
     * near-plateau acts as hitstop right after the impact, and the follow-through
     * tail keeps moving so the clip never freezes like a mannequin at the end.
     * Non-attack motions (idle/walk/defeat/stagger) play back at identity speed.
     */
    public static float warpAttackProgress(int motionId, float rawProgress) {
        float p = sanitizeProgress(rawProgress);
        return switch (sanitizeMotionId(motionId)) {
            case BossRenderSnapshot.MOTION_DELAYED_CLEAVE -> piecewise(p, CLEAVE_RAW, CLEAVE_WARP);
            case BossRenderSnapshot.MOTION_DRAG_LUNGE -> piecewise(p, LUNGE_RAW, LUNGE_WARP);
            case BossRenderSnapshot.MOTION_FEINT_COUNTER -> piecewise(p, FEINT_RAW, FEINT_WARP);
            case BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS -> piecewise(p, ASH_RAW, ASH_WARP);
            case BossRenderSnapshot.MOTION_PHASE2_IGNITE -> piecewise(p, IGNITE_RAW, IGNITE_WARP);
            case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM -> piecewise(p, SKY_RAW, SKY_WARP);
            case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT -> piecewise(p, MOLTEN_RAW, MOLTEN_WARP);
            case BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE -> piecewise(p, VERTICAL_RAW, VERTICAL_WARP);
            case BossRenderSnapshot.MOTION_STOMP_THRUST -> piecewise(p, STOMP_RAW, STOMP_WARP);
            case BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND -> piecewise(p, WHIRLWIND_RAW, WHIRLWIND_WARP);
            case BossRenderSnapshot.MOTION_CROSS_REND -> piecewise(p, CROSS_RAW, CROSS_WARP);
            default -> p;
        };
    }

    private static float piecewise(float p, float[] raw, float[] warped) {
        if (p <= 0.0f) {
            return 0.0f;
        }
        if (p >= 1.0f) {
            return 1.0f;
        }
        for (int i = 1; i < raw.length; i++) {
            if (p <= raw[i]) {
                float span = raw[i] - raw[i - 1];
                float t = span <= 0.0f ? 0.0f : (p - raw[i - 1]) / span;
                return warped[i - 1] + (warped[i] - warped[i - 1]) * t;
            }
        }
        return 1.0f;
    }

    /**
     * True when {@code rawProgress} of the delayed-cleave clip warps onto a
     * measured frontal band (see {@link #CLEAVE_FRONTAL_GL_MIN_SWEEP1}):
     * Sweep #1 raw {@code ~0.346..0.371} (ticks ~20.1..21.5/58) or Sweep #2
     * raw {@code ~0.526..0.559} (ticks ~30.5..32.4/58) — the moments when
     * Ashvald's face/chest actually point along the server boss front (and
     * therefore along the locked 220° cone axis) with the greatsword
     * extended across the front. False for every other motion, for the
     * back-turned rechamber between the sweeps, and for the turned sweep
     * tails. Capture gates (Bot 03) require this so a future warp edit
     * fails closed instead of recording a cape-facing frame.
     */
    public static boolean isCleaveFrontalCapture(int motionId, float rawProgress) {
        if (sanitizeMotionId(motionId) != BossRenderSnapshot.MOTION_DELAYED_CLEAVE) {
            return false;
        }
        float warped = warpAttackProgress(motionId, rawProgress);
        return (warped >= CLEAVE_FRONTAL_GL_MIN_SWEEP1 && warped <= CLEAVE_FRONTAL_GL_MAX_SWEEP1)
                || (warped >= CLEAVE_FRONTAL_GL_MIN_SWEEP2 && warped <= CLEAVE_FRONTAL_GL_MAX_SWEEP2);
    }

    // --- Per-clip windows & curves -------------------------------------------

    /**
     * True while the blade is travelling through its damaging arc at raw server
     * progress {@code p}. The warp keys above map these raw windows onto the
     * V3.10 GLB sweep windows (cleave Hit #1 raw 0.30..0.397 -> GLB
     * 0.195..0.285 front-facing Sweep #1 and Hit #2 raw 0.50..0.586 -> GLB
     * 0.455..0.535 front-facing Sweep #2; lunge raw 0.42..0.538 -> GLB
     * 0.44..0.545), so the ribbon records exactly the real swings. The
     * back-turned rechamber at GLB 0.300..0.455 happens between the cleave
     * slash windows, so zero reversal trail is recorded there.
     */
    public static boolean isSlashWindow(int motionId, float p) {
        float t = sanitizeProgress(p);
        return switch (sanitizeMotionId(motionId)) {
            case BossRenderSnapshot.MOTION_DELAYED_CLEAVE ->
                    inWindow(t, 0.30f, 0.397f) || inWindow(t, 0.50f, 0.586f);
            case BossRenderSnapshot.MOTION_DRAG_LUNGE -> inWindow(t, 0.42f, 0.538f);
            case BossRenderSnapshot.MOTION_FEINT_COUNTER -> inWindow(t, 0.296f, 0.407f);
            case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM -> inWindow(t, 0.24f, 0.374f);
            case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT ->
                    inWindow(t, 0.13f, 0.229f) || inWindow(t, 0.26f, 0.333f) || inWindow(t, 0.52f, 0.604f);
            case BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE -> inWindow(t, 0.30f, 21.0f / 56.0f);
            case BossRenderSnapshot.MOTION_STOMP_THRUST -> inWindow(t, 0.46f, 34.0f / 60.0f);
            case BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND ->
                    inWindow(t, 0.22f, 22.0f / 74.0f) || inWindow(t, 0.40f, 40.0f / 74.0f);
            case BossRenderSnapshot.MOTION_CROSS_REND ->
                    inWindow(t, 0.20f, 20.0f / 78.0f)
                            || inWindow(t, 0.30f, 30.0f / 78.0f)
                            || inWindow(t, 0.60f, 52.0f / 78.0f);
            default -> false;
        };
    }

    /**
     * True while the greatsword tip is scraping the ground (walk-drag, lunge drag).
     * The V3.8 lunge GLB opens already trailing the tip at ground level (drag
     * 0.0..0.28, blend to 0.38), which the warp maps to raw 0.0..0.346; the raw
     * drag window is therefore 0.0..0.35 (server terminus 18t/52t).
     */
    public static boolean isWeaponDragging(int motionId, float p) {
        float t = sanitizeProgress(p);
        return switch (sanitizeMotionId(motionId)) {
            case BossRenderSnapshot.MOTION_WALK_DRAG -> true;
            case BossRenderSnapshot.MOTION_DRAG_LUNGE -> inWindow(t, 0.0f, 0.35f);
            default -> false;
        };
    }

    /**
     * True during the short impact/hitstop frames right after a strike lands.
     * Raw cleave impacts warp onto the V3.10 GLB sweep ends: Hit #1 raw
     * 0.397 (window raw 0.30..0.397 -> GLB 0.195..0.285, hitstop plateau raw
     * 0.397..0.435 -> GLB 0.285..0.300) and Hit #2 raw 0.586 (window raw
     * 0.50..0.586 -> GLB 0.455..0.535, hitstop plateau raw 0.586..0.625 ->
     * GLB 0.535..0.555); the raw lunge impact (0.538) warps onto GLB peak
     * 0.545. The back-turned rechamber GLB 0.300..0.455 sits between the
     * cleave slash windows, outside both impact plateaus.
     */
    public static boolean isImpactMoment(int motionId, float p) {
        float t = sanitizeProgress(p);
        return switch (sanitizeMotionId(motionId)) {
            case BossRenderSnapshot.MOTION_DELAYED_CLEAVE ->
                    inWindow(t, 0.397f, 0.435f) || inWindow(t, 0.586f, 0.625f);
            case BossRenderSnapshot.MOTION_DRAG_LUNGE -> inWindow(t, 0.538f, 0.585f);
            case BossRenderSnapshot.MOTION_FEINT_COUNTER -> inWindow(t, 0.407f, 0.455f);
            case BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS ->
                    inWindow(t, 0.206f, 0.241f) || inWindow(t, 0.324f, 0.359f) || inWindow(t, 0.441f, 0.476f);
            case BossRenderSnapshot.MOTION_PHASE2_IGNITE -> t >= 1.0f;
            case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM ->
                    inWindow(t, 0.364f, 0.41f) || inWindow(t, 0.561f, 0.605f);
            case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT ->
                    inWindow(t, 0.229f, 0.265f) || inWindow(t, 0.333f, 0.370f)
                            || inWindow(t, 0.604f, 0.65f) || inWindow(t, 0.792f, 0.82f);
            case BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE -> inWindow(t, 21.0f / 56.0f, 0.44f);
            case BossRenderSnapshot.MOTION_STOMP_THRUST ->
                    inWindow(t, 16.0f / 60.0f, 0.31f) || inWindow(t, 34.0f / 60.0f, 0.62f);
            case BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND ->
                    inWindow(t, 22.0f / 74.0f, 0.34f) || inWindow(t, 40.0f / 74.0f, 0.59f);
            case BossRenderSnapshot.MOTION_CROSS_REND ->
                    inWindow(t, 20.0f / 78.0f, 0.30f)
                            || inWindow(t, 30.0f / 78.0f, 0.44f)
                            || inWindow(t, 52.0f / 78.0f, 0.72f);
            case BossRenderSnapshot.MOTION_STAGGER_KNEEL -> inWindow(t, 0.30f, 0.38f);
            default -> false;
        };
    }

    /**
     * Emissive intensity multiplier in {@code [0, 1]} for the glow pass, mirroring
     * {@code AshvaldMotionLibrary}'s emissive values: full blaze through slash and
     * impact frames, phase-2 attacks burn hotter than their phase-1 windups.
     */
    public static float emissiveBoost(int motionId, float p, boolean phase2) {
        float t = sanitizeProgress(p);
        int m = sanitizeMotionId(motionId);
        if (isSlashWindow(m, t) || isImpactMoment(m, t)) {
            return 1.0f;
        }
        float value =
                switch (m) {
                    case BossRenderSnapshot.MOTION_IDLE -> phase2 ? 0.55f : 0.20f;
                    case BossRenderSnapshot.MOTION_WALK_DRAG -> phase2 ? 0.65f : 0.25f;
                    case BossRenderSnapshot.MOTION_DELAYED_CLEAVE -> {
                        float base = phase2 ? 0.70f : 0.30f;
                        if (t >= 0.22f && t < 0.30f) {
                            yield Math.min(1.0f, base + 0.6f * seg(t, 0.22f, 0.30f));
                        }
                        if (t >= 0.397f && t < 0.79f) {
                            yield 0.85f;
                        }
                        yield t >= 0.79f ? base + 0.20f * (1.0f - seg(t, 0.79f, 1.0f)) : base;
                    }
                    case BossRenderSnapshot.MOTION_DRAG_LUNGE ->
                            isWeaponDragging(m, t) ? (phase2 ? 0.70f : 0.35f) : (phase2 ? 0.60f : 0.30f);
                    case BossRenderSnapshot.MOTION_FEINT_COUNTER -> {
                        if (t >= 0.26f && t < 0.407f) {
                            yield 0.30f + 0.70f * seg(t, 0.26f, 0.407f);
                        }
                        yield phase2 ? 0.50f : 0.25f;
                    }
                    case BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS -> phase2 ? 0.65f : 0.45f;
                    case BossRenderSnapshot.MOTION_PHASE2_IGNITE -> {
                        float wave = easeInQuad(seg(t, 0.10f, 0.80f));
                        yield Math.clamp(0.18f + 0.82f * wave, 0.0f, 1.0f);
                    }
                    case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM -> 0.75f;
                    case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT -> {
                        if (t >= 0.38f && t < 0.604f) {
                            yield (phase2 ? 0.65f : 0.45f) + 0.35f * seg(t, 0.38f, 0.604f);
                        }
                        yield phase2 ? 0.65f : 0.45f;
                    }
                    case BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE -> {
                        float base = phase2 ? 0.70f : 0.30f;
                        if (t >= 0.22f && t < 0.30f) {
                            yield Math.min(1.0f, base + 0.6f * seg(t, 0.22f, 0.30f));
                        }
                        if (t >= 21.0f / 56.0f && t < 0.82f) {
                            yield 0.85f;
                        }
                        yield t >= 0.82f ? base + 0.20f * (1.0f - seg(t, 0.82f, 1.0f)) : base;
                    }
                    case BossRenderSnapshot.MOTION_STOMP_THRUST -> {
                        float base = phase2 ? 0.70f : 0.30f;
                        if (t >= 0.20f && t < 0.34f) {
                            yield Math.min(1.0f, base + 0.30f * seg(t, 0.20f, 0.34f));
                        }
                        if (t >= 0.34f && t < 0.46f) {
                            yield (phase2 ? 0.65f : 0.45f) + 0.35f * seg(t, 0.34f, 0.46f);
                        }
                        if (t >= 34.0f / 60.0f && t < 0.85f) {
                            yield 0.85f;
                        }
                        yield base;
                    }
                    case BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND -> {
                        if (t >= 0.18f && t < 0.40f) {
                            yield 0.35f + 0.55f * seg(t, 0.18f, 0.40f);
                        }
                        if (t >= 0.40f && t < 0.78f) {
                            yield (phase2 ? 0.65f : 0.45f) + 0.35f * seg(t, 0.40f, 0.59f);
                        }
                        yield phase2 ? 0.65f : 0.45f;
                    }
                    case BossRenderSnapshot.MOTION_CROSS_REND -> {
                        if (t >= 0.44f && t < 0.60f) {
                            yield (phase2 ? 0.65f : 0.45f) + 0.35f * seg(t, 0.44f, 0.60f);
                        }
                        if (t >= 52.0f / 78.0f && t < 0.85f) {
                            yield 0.85f;
                        }
                        yield phase2 ? 0.65f : 0.45f;
                    }
                    case BossRenderSnapshot.MOTION_DEFEAT -> (phase2 ? 0.80f : 0.35f) * (1.0f - t);
                    case BossRenderSnapshot.MOTION_STAGGER_KNEEL -> (phase2 ? 0.40f : 0.25f) * (1.0f - 0.5f * t);
                    default -> phase2 ? 0.55f : 0.20f;
                };
        return Math.clamp(value, 0.0f, 1.0f);
    }

    /**
     * Ignition shockwave expansion in {@code [0, 1]}: {@code 0} before the clip's
     * ignition moment, easing to {@code 1} through the follow-through. Phase-1
     * clips (other than the ignition clip itself) never emit the wave.
     */
    public static float ignitionWaveProgress(int motionId, float p, boolean phase2) {
        float t = sanitizeProgress(p);
        int m = sanitizeMotionId(motionId);
        if (m == BossRenderSnapshot.MOTION_PHASE2_IGNITE) {
            return easeInQuad(seg(t, 0.10f, 0.80f));
        }
        if (!phase2) {
            return 0.0f;
        }
        return switch (m) {
            case BossRenderSnapshot.MOTION_DELAYED_CLEAVE -> easeOutCubic(seg(t, 0.397f, 0.70f));
            case BossRenderSnapshot.MOTION_DRAG_LUNGE -> easeOutCubic(seg(t, 0.538f, 0.80f));
            case BossRenderSnapshot.MOTION_FEINT_COUNTER -> easeOutCubic(seg(t, 0.407f, 0.65f));
            case BossRenderSnapshot.MOTION_DELAYED_ASH_PILLARS -> easeOutCubic(seg(t, 0.206f, 0.90f));
            case BossRenderSnapshot.MOTION_SKY_METEOR_SLAM -> easeOutCubic(seg(t, 0.364f, 0.65f));
            case BossRenderSnapshot.MOTION_MOLTEN_JUDGMENT -> easeOutCubic(seg(t, 0.604f, 0.90f));
            case BossRenderSnapshot.MOTION_ASH_VERTICAL_CLEAVE -> easeOutCubic(seg(t, 21.0f / 56.0f, 0.70f));
            case BossRenderSnapshot.MOTION_STOMP_THRUST -> easeOutCubic(seg(t, 34.0f / 60.0f, 0.85f));
            case BossRenderSnapshot.MOTION_INFERNO_WHIRLWIND -> easeOutCubic(seg(t, 22.0f / 74.0f, 0.65f));
            case BossRenderSnapshot.MOTION_CROSS_REND -> easeOutCubic(seg(t, 52.0f / 78.0f, 0.90f));
            default -> 0.0f;
        };
    }

    // --- Head tracking --------------------------------------------------------

    /**
     * Head yaw offset (degrees, relative to the boss body yaw) toward the target,
     * clamped to ±45°. Returns {@code 0} while the boss is down (stagger/defeat),
     * when the target coincides with the boss, or on non-finite input. Minecraft
     * yaw convention: direction {@code (-sin(yaw), cos(yaw))} in (x, z).
     */
    public static float computeHeadLookAtYawDeg(
            float bossYawDeg, double bossX, double bossZ, double targetX, double targetZ, int motionId) {
        int m = sanitizeMotionId(motionId);
        if (m == BossRenderSnapshot.MOTION_DEFEAT || m == BossRenderSnapshot.MOTION_STAGGER_KNEEL) {
            return 0.0f;
        }
        if (!Float.isFinite(bossYawDeg)
                || !Double.isFinite(bossX) || !Double.isFinite(bossZ)
                || !Double.isFinite(targetX) || !Double.isFinite(targetZ)) {
            return 0.0f;
        }
        double dx = targetX - bossX;
        double dz = targetZ - bossZ;
        if (dx * dx + dz * dz < 1e-9) {
            return 0.0f;
        }
        float targetYawDeg = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float relative = wrapDegrees(targetYawDeg - bossYawDeg);
        return Math.clamp(relative, -MAX_HEAD_LOOK_DEG, MAX_HEAD_LOOK_DEG);
    }

    public static float computeHeadLookAtYawDeg(
            float bossYawDeg, double bossX, double bossZ, double targetX, double targetZ) {
        return computeHeadLookAtYawDeg(
                bossYawDeg, bossX, bossZ, targetX, targetZ, BossRenderSnapshot.MOTION_IDLE);
    }

    // --- Stateful playback ----------------------------------------------------

    public synchronized void reset() {
        currentMotionId = BossRenderSnapshot.MOTION_IDLE;
        previousMotionId = BossRenderSnapshot.MOTION_IDLE;
        currentClip = clipNameForMotion(currentMotionId);
        previousClip = currentClip;
        currentNormalizedTime = 0.0f;
        previousNormalizedTime = 0.0f;
        blendAlpha = 1.0f;
        blendDurationSec = 0.0f;
        blendElapsedSec = 0.0f;
        currentDurationMs = 0;
        previousDurationMs = 0;
        walkPhase = 0.0f;
        walking = false;
        locoChangedAtMs = 0L;
        locoHoldStarted = false;
        lastSpeed = 0.0f;
        lastX = 0.0;
        lastZ = 0.0;
        hasLastPosition = false;
        lastUpdateMs = 0L;
        hasLastUpdate = false;
    }

    /** Alias for {@link #reset()}. */
    public synchronized void clear() {
        reset();
    }

    /**
     * Resolves the locomotion state for a server speed sample with hysteresis plus
     * the minimum hold time, and returns the resulting walking state.
     */
    public synchronized boolean updateLocomotion(float speed, long nowMs) {
        return resolveWalking(speed, nowMs);
    }

    /** Drives the controller from a boss snapshot sampled at {@code nowMs}. */
    public synchronized void update(BossRenderSnapshot snapshot, long nowMs) {
        if (snapshot == null || !snapshot.active()) {
            hasLastPosition = false;
            return;
        }
        double deltaDist = 0.0;
        if (hasLastPosition && Double.isFinite(snapshot.x()) && Double.isFinite(snapshot.z())) {
            deltaDist = Math.hypot(snapshot.x() - lastX, snapshot.z() - lastZ);
        }
        if (Double.isFinite(snapshot.x()) && Double.isFinite(snapshot.z())) {
            lastX = snapshot.x();
            lastZ = snapshot.z();
            hasLastPosition = true;
        }
        float raw = normalizedProgress(
                snapshot.motionId(),
                snapshot.motionElapsedMs(),
                snapshot.motionDurationMs(),
                snapshot.motionProgress());
        drive(snapshot.speed(), deltaDist, snapshot.motionId(), raw, nowMs, snapshot.motionDurationMs());
    }

    public void update(BossRenderSnapshot snapshot) {
        update(snapshot, System.currentTimeMillis());
    }

    /** Alias for {@link #update(BossRenderSnapshot, long)}. */
    public synchronized void onSnapshot(BossRenderSnapshot snapshot, long nowMs) {
        update(snapshot, nowMs);
    }

    /**
     * Core drive: {@code speed} feeds locomotion hysteresis (only consulted for
     * idle/walk server motions), {@code deltaDist} is the ground distance travelled
     * since the last call (drives the walk stride phase), {@code rawProgress} is the
     * server clip progress in {@code [0, 1]} for the given motion.
     */
    public synchronized void update(float speed, double deltaDist, int motionId, float rawProgress, long nowMs) {
        drive(speed, deltaDist, motionId, rawProgress, nowMs, currentDurationMs);
    }

    /** Directly commands a clip (bypasses locomotion hysteresis). */
    public synchronized void setMotion(int motionId, float rawProgress, long nowMs) {
        int m = sanitizeMotionId(motionId);
        if (m == BossRenderSnapshot.MOTION_WALK_DRAG) {
            walking = true;
            locoChangedAtMs = nowMs;
            locoHoldStarted = true;
        } else if (m == BossRenderSnapshot.MOTION_IDLE) {
            walking = false;
            locoChangedAtMs = nowMs;
            locoHoldStarted = true;
        }
        drive(0.0f, 0.0, m, rawProgress, nowMs, currentDurationMs);
    }

    /** Advances playback by {@code dtSec} without a new snapshot (per-frame use). */
    public synchronized void tick(float dtSec) {
        if (!Float.isFinite(dtSec) || dtSec <= 0.0f) {
            return;
        }
        float dt = Math.min(dtSec, 0.25f);
        advanceBlend(dt);
        if (currentMotionId == BossRenderSnapshot.MOTION_WALK_DRAG) {
            currentNormalizedTime = walkPhase;
        } else if (currentDurationMs > 0) {
            float stepped = currentNormalizedTime + dt / (currentDurationMs / 1000.0f);
            currentNormalizedTime =
                    currentMotionId == BossRenderSnapshot.MOTION_IDLE ? stepped % 1.0f : Math.clamp(stepped, 0.0f, 1.0f);
        }
        if (previousMotionId == BossRenderSnapshot.MOTION_WALK_DRAG) {
            previousNormalizedTime = walkPhase;
        }
    }

    /** Alias for {@link #tick(float)}. */
    public synchronized void advanceTime(float dtSec) {
        tick(dtSec);
    }

    /** Timestamp-based {@link #tick(float)}: derives dt from the last update time. */
    public synchronized void tick(long nowMs) {
        if (!hasLastUpdate) {
            lastUpdateMs = nowMs;
            hasLastUpdate = true;
            return;
        }
        float dt = Math.clamp((nowMs - lastUpdateMs) / 1000.0f, 0.0f, 0.25f);
        lastUpdateMs = nowMs;
        tick(dt);
    }

    private synchronized void drive(
            float speed, double deltaDist, int motionId, float rawProgress, long nowMs, int durationMs) {
        float dtSec = 0.0f;
        if (hasLastUpdate && nowMs > lastUpdateMs) {
            dtSec = Math.clamp((nowMs - lastUpdateMs) / 1000.0f, 0.0f, 0.25f);
        }
        advanceBlend(dtSec);

        int requested = sanitizeMotionId(motionId);
        int effective;
        if (requested == BossRenderSnapshot.MOTION_IDLE || requested == BossRenderSnapshot.MOTION_WALK_DRAG) {
            effective =
                    resolveWalking(speed, nowMs)
                            ? BossRenderSnapshot.MOTION_WALK_DRAG
                            : BossRenderSnapshot.MOTION_IDLE;
        } else {
            effective = requested;
        }

        if (effective != currentMotionId) {
            previousMotionId = currentMotionId;
            previousClip = currentClip;
            previousNormalizedTime = currentNormalizedTime;
            previousDurationMs = currentDurationMs;
            currentMotionId = effective;
            currentClip = clipNameForMotion(effective);
            blendDurationSec = transitionDurationSec(previousMotionId, effective);
            blendElapsedSec = 0.0f;
            blendAlpha = blendDurationSec <= 0.0f ? 1.0f : 0.0f;
        }
        if (durationMs > 0) {
            currentDurationMs = durationMs;
        }

        if (effective == BossRenderSnapshot.MOTION_WALK_DRAG) {
            double safeDelta = Double.isFinite(deltaDist) ? Math.max(0.0, deltaDist) : 0.0;
            walkPhase = (walkPhase + (float) (safeDelta / WALK_STRIDE_METERS)) % 1.0f;
            if (walkPhase < 0.0f) {
                walkPhase += 1.0f;
            }
            currentNormalizedTime = walkPhase;
        } else {
            currentNormalizedTime = normalizedValue(effective, rawProgress);
        }
        if (previousMotionId == BossRenderSnapshot.MOTION_WALK_DRAG) {
            // A walk clip blending out keeps the frozen stride phase: no wall-clock drift.
            previousNormalizedTime = walkPhase;
        }

        lastSpeed = Float.isFinite(speed) ? Math.max(0.0f, speed) : 0.0f;
        lastUpdateMs = nowMs;
        hasLastUpdate = true;
    }

    private void advanceBlend(float dtSec) {
        if (blendAlpha >= 1.0f || dtSec <= 0.0f) {
            return;
        }
        blendElapsedSec += dtSec;
        blendAlpha =
                blendDurationSec <= 0.0f ? 1.0f : Math.clamp(blendElapsedSec / blendDurationSec, 0.0f, 1.0f);
        if (previousMotionId == BossRenderSnapshot.MOTION_WALK_DRAG) {
            previousNormalizedTime = walkPhase;
        } else if (previousDurationMs > 0) {
            float stepped = previousNormalizedTime + dtSec / (previousDurationMs / 1000.0f);
            previousNormalizedTime =
                    previousMotionId == BossRenderSnapshot.MOTION_IDLE
                            ? stepped % 1.0f
                            : Math.clamp(stepped, 0.0f, 1.0f);
        }
    }

    private boolean resolveWalking(float speed, long nowMs) {
        float safeSpeed = Float.isFinite(speed) ? Math.max(0.0f, speed) : 0.0f;
        boolean desired = walking;
        if (!walking && safeSpeed >= ENTER_WALK_SPEED) {
            desired = true;
        } else if (walking && safeSpeed < EXIT_WALK_SPEED) {
            desired = false;
        }
        if (desired != walking
                && locoHoldStarted
                && nowMs - locoChangedAtMs < MIN_LOCOMOTION_HOLD_MS) {
            desired = walking;
        }
        if (desired != walking) {
            walking = desired;
            locoChangedAtMs = nowMs;
            locoHoldStarted = true;
        }
        return walking;
    }

    private static float normalizedProgress(int motionId, int elapsedMs, int durationMs, float fallback) {
        int m = sanitizeMotionId(motionId);
        if (durationMs <= 0) {
            return normalizedValue(m, fallback);
        }
        if (m == BossRenderSnapshot.MOTION_IDLE || m == BossRenderSnapshot.MOTION_WALK_DRAG) {
            float p = Math.floorMod(elapsedMs, durationMs) / (float) durationMs;
            return p;
        }
        return Math.clamp(elapsedMs / (float) durationMs, 0.0f, 1.0f);
    }

    private static float normalizedValue(int motionId, float rawProgress) {
        float p = sanitizeProgress(rawProgress);
        if (sanitizeMotionId(motionId) == BossRenderSnapshot.MOTION_IDLE) {
            return p % 1.0f;
        }
        return p;
    }

    private static float sanitizeProgress(float p) {
        return Float.isFinite(p) ? Math.clamp(p, 0.0f, 1.0f) : 0.0f;
    }

    private static boolean inWindow(float p, float startInclusive, float endExclusive) {
        return p >= startInclusive && p < endExclusive;
    }

    private static float seg(float p, float start, float end) {
        if (end <= start) {
            return p >= end ? 1.0f : 0.0f;
        }
        return Math.clamp((p - start) / (end - start), 0.0f, 1.0f);
    }

    private static float easeInQuad(float t) {
        float c = Math.clamp(t, 0.0f, 1.0f);
        return c * c;
    }

    private static float easeOutCubic(float t) {
        float c = 1.0f - Math.clamp(t, 0.0f, 1.0f);
        return 1.0f - c * c * c;
    }

    private static float wrapDegrees(float deg) {
        float d = deg % 360.0f;
        if (d >= 180.0f) {
            d -= 360.0f;
        } else if (d < -180.0f) {
            d += 360.0f;
        }
        return d;
    }

    // --- Accessors -------------------------------------------------------------

    public synchronized String currentClip() {
        return currentClip;
    }

    public synchronized String getCurrentClip() {
        return currentClip;
    }

    public synchronized String previousClip() {
        return previousClip;
    }

    public synchronized String getPreviousClip() {
        return previousClip;
    }

    public synchronized float currentNormalizedTime() {
        return currentNormalizedTime;
    }

    public synchronized float getCurrentNormalizedTime() {
        return currentNormalizedTime;
    }

    public synchronized float previousNormalizedTime() {
        return previousNormalizedTime;
    }

    public synchronized float getPreviousNormalizedTime() {
        return previousNormalizedTime;
    }

    public synchronized float blendAlpha() {
        return blendAlpha;
    }

    public synchronized float getBlendAlpha() {
        return blendAlpha;
    }

    public synchronized float blendDurationSec() {
        return blendDurationSec;
    }

    public synchronized float walkPhase() {
        return walkPhase;
    }

    public synchronized float getWalkPhase() {
        return walkPhase;
    }

    public synchronized boolean isWalking() {
        return walking;
    }

    public synchronized boolean walking() {
        return walking;
    }

    public synchronized int currentMotionId() {
        return currentMotionId;
    }

    public synchronized int getCurrentMotionId() {
        return currentMotionId;
    }

    public synchronized int motionId() {
        return currentMotionId;
    }

    public synchronized int previousMotionId() {
        return previousMotionId;
    }

    public synchronized float lastSpeed() {
        return lastSpeed;
    }
}
