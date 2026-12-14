package dev.fugu.companion.client.boss;

import java.util.UUID;

/**
 * Immutable wire snapshot for the {@code fugu:boss_render_s2c} ({@code FBR1}) channel.
 * Carries server-authoritative transform, virtual HP, phase, motion clip state, and VFX flags.
 *
 * <p>Protocol v2 appends {@code stance}/{@code maxStance} after the v1 payload (see
 * {@link BossRenderProtocolCodec}). The legacy 22-argument constructor delegates with
 * {@code stance = 0f, maxStance = 0f} so every existing caller keeps compiling and
 * encoding/decoding a v1 packet round-trips byte-for-byte and value-for-value.
 */
public record BossRenderSnapshot(
        boolean active,
        UUID entityUuid,
        String bossId,
        String displayName,
        String subtitle,
        double x,
        double y,
        double z,
        float yawDeg,
        float speed,
        double currentHp,
        double maxHp,
        int phase,
        int motionId,
        int motionElapsedMs,
        int motionDurationMs,
        double targetX,
        double targetY,
        double targetZ,
        float cameraShake,
        int flags,
        int eventSeq,
        float stance,
        float maxStance) {

    public static final String CHANNEL_ID = "fugu:boss_render_s2c";
    public static final String MAGIC = "FBR1";
    public static final int VERSION = 1;

    public static final int MOTION_IDLE = 0;
    public static final int MOTION_WALK_DRAG = 1;
    public static final int MOTION_DELAYED_CLEAVE = 2;
    public static final int MOTION_DRAG_LUNGE = 3;
    public static final int MOTION_FEINT_COUNTER = 4;
    public static final int MOTION_DELAYED_ASH_PILLARS = 5;
    public static final int MOTION_PHASE2_IGNITE = 6;
    public static final int MOTION_SKY_METEOR_SLAM = 7;
    public static final int MOTION_MOLTEN_JUDGMENT = 8;
    public static final int MOTION_DEFEAT = 9;
    /** Stance-broken kneel (protocol v2): boss collapses to one knee until stance recovers. */
    public static final int MOTION_STAGGER_KNEEL = 10;
    /** Ash-covered vertical cleave down a locked straight line (B-209 V3.41). */
    public static final int MOTION_ASH_VERTICAL_CLEAVE = 11;
    /** Foot stomp into a forward greatsword thrust (B-209 V3.41). */
    public static final int MOTION_STOMP_THRUST = 12;
    /** Phase-2 double inferno whirlwind with an advancing spin between circles. */
    public static final int MOTION_INFERNO_WHIRLWIND = 13;
    /** Twin fan cleaves into a crossing-line explosion (B-209 V3.41). */
    public static final int MOTION_CROSS_REND = 14;
    public static final int MOTION_COUNT = 15;

    public static final int FLAG_MOLTEN_IGNITED = 1;
    public static final int FLAG_WEAPON_DRAGGING = 2;
    public static final int FLAG_STAGGER_WINDOW = 4;
    public static final int FLAG_SLASH_BURST = 8;
    /** Transient clang flash the instant a player parries / the boss's blow is parried. */
    public static final int FLAG_PARRY_FLASH = 16;
    /** Stance meter full: boss is stance-broken (pairs with {@link #MOTION_STAGGER_KNEEL}). */
    public static final int FLAG_STANCE_BROKEN = 32;
    /** Boss is airborne (sky-meteor leap/dive and similar root-motion lifts). */
    public static final int FLAG_AIRBORNE = 64;
    /** Boss just took a hit: drives a brief flinch overlay on the client. */
    public static final int FLAG_HIT_FLINCH = 128;

    /**
     * Legacy 22-argument constructor kept for 100% source compatibility with every
     * existing caller; stance is unknown on the v1 wire so it defaults to {@code 0f/0f}.
     */
    public BossRenderSnapshot(
            boolean active,
            UUID entityUuid,
            String bossId,
            String displayName,
            String subtitle,
            double x,
            double y,
            double z,
            float yawDeg,
            float speed,
            double currentHp,
            double maxHp,
            int phase,
            int motionId,
            int motionElapsedMs,
            int motionDurationMs,
            double targetX,
            double targetY,
            double targetZ,
            float cameraShake,
            int flags,
            int eventSeq) {
        this(
                active,
                entityUuid,
                bossId,
                displayName,
                subtitle,
                x,
                y,
                z,
                yawDeg,
                speed,
                currentHp,
                maxHp,
                phase,
                motionId,
                motionElapsedMs,
                motionDurationMs,
                targetX,
                targetY,
                targetZ,
                cameraShake,
                flags,
                eventSeq,
                0.0f,
                0.0f);
    }

    public BossRenderSnapshot {
        bossId = bossId == null ? "" : bossId;
        displayName = displayName == null ? "" : displayName;
        subtitle = subtitle == null ? "" : subtitle;
    }

    public static BossRenderSnapshot cleared() {
        return new BossRenderSnapshot(
                false, null, "", "", "",
                0.0, 0.0, 0.0, 0.0f, 0.0f,
                0.0, 0.0, 1, MOTION_IDLE, 0, 0,
                0.0, 0.0, 0.0, 0.0f, 0, 0);
    }

    public boolean hasFlag(int flag) {
        return (flags & flag) != 0;
    }

    public boolean isMoltenIgnited() {
        return hasFlag(FLAG_MOLTEN_IGNITED) || (phase >= 2 && motionId != MOTION_PHASE2_IGNITE);
    }

    public boolean isWeaponDragging() {
        return hasFlag(FLAG_WEAPON_DRAGGING);
    }

    public boolean isStaggerWindow() {
        return hasFlag(FLAG_STAGGER_WINDOW);
    }

    public boolean isSlashBurst() {
        return hasFlag(FLAG_SLASH_BURST);
    }

    public boolean isParryFlash() {
        return hasFlag(FLAG_PARRY_FLASH);
    }

    /** Flag-level helper: true only when {@link #FLAG_STANCE_BROKEN} is set on the wire. */
    public boolean isStanceBroken() {
        return hasFlag(FLAG_STANCE_BROKEN);
    }

    public boolean isAirborne() {
        return hasFlag(FLAG_AIRBORNE);
    }

    public boolean isHitFlinch() {
        return hasFlag(FLAG_HIT_FLINCH);
    }

    /**
     * Stance meter fill in {@code [0, 1]}. Returns {@code 0} when the meter is
     * absent (v1 packets carry {@code maxStance == 0}) or non-finite.
     */
    public float stanceRatio() {
        if (!Float.isFinite(stance) || !Float.isFinite(maxStance) || maxStance <= 0.0f) {
            return 0.0f;
        }
        return Math.clamp(stance / maxStance, 0.0f, 1.0f);
    }

    public double hpRatio() {
        if (maxHp <= 0.0 || !Double.isFinite(currentHp) || !Double.isFinite(maxHp)) {
            return 0.0;
        }
        return Math.clamp(currentHp / maxHp, 0.0, 1.0);
    }

    public float motionProgress() {
        if (motionDurationMs <= 0) {
            return 0.0f;
        }
        return Math.clamp((float) motionElapsedMs / (float) motionDurationMs, 0.0f, 1.0f);
    }
}
