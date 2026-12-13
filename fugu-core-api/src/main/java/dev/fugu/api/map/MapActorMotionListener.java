package dev.fugu.api.map;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Actor motion notification SPI (pure Java, no Bukkit/Paper types).
 *
 * <p>Combat animation broadcasts are mirrored to map listeners non-blockingly so the map can
 * reproduce PLAY/STOP/HITSTOP motion (including up to {@link ActorMotionEvent#MAX_TARGETS}
 * target points, matching the combat motion codec) without touching the main thread.
 */
public interface MapActorMotionListener {

    enum ActorMotionOp {
        PLAY,
        STOP,
        HITSTOP
    }

    record MotionTargetPoint(float x, float y, float z) {
        public MotionTargetPoint {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                throw new IllegalArgumentException("x/y/z must be finite");
            }
        }
    }

    record ActorMotionEvent(
            UUID actorUuid,
            ActorMotionOp op,
            String motionId,
            float speed,
            int hitstopFrames,
            List<MotionTargetPoint> targets,
            long serverTimeMs) {

        public static final int MAX_TARGETS = 6;

        public ActorMotionEvent {
            Objects.requireNonNull(actorUuid, "actorUuid");
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(motionId, "motionId");
            if (!Float.isFinite(speed) || speed < 0) {
                throw new IllegalArgumentException("speed must be finite and >= 0: " + speed);
            }
            if (hitstopFrames < 0) {
                throw new IllegalArgumentException(
                        "hitstopFrames must be >= 0: " + hitstopFrames);
            }
            targets = List.copyOf(Objects.requireNonNull(targets, "targets"));
            if (targets.size() > MAX_TARGETS) {
                throw new IllegalArgumentException(
                        "targets size must be <= " + MAX_TARGETS + ": " + targets.size());
            }
            if (serverTimeMs < 0) {
                throw new IllegalArgumentException("serverTimeMs must be >= 0: " + serverTimeMs);
            }
        }
    }

    void onActorMotion(ActorMotionEvent event);
}
