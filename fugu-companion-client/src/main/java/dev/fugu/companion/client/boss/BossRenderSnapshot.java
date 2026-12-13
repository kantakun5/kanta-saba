package dev.fugu.companion.client.boss;

import java.util.UUID;

/**
 * Immutable wire snapshot for the {@code fugu:boss_render_s2c} ({@code FBR1} v1) channel.
 * Carries server-authoritative transform, virtual HP, phase, motion clip state, and VFX flags.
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
        int eventSeq) {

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
    public static final int MOTION_COUNT = 10;

    public static final int FLAG_MOLTEN_IGNITED = 1;
    public static final int FLAG_WEAPON_DRAGGING = 2;
    public static final int FLAG_STAGGER_WINDOW = 4;
    public static final int FLAG_SLASH_BURST = 8;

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
