package dev.fugu.companion.client.forge;

import java.util.UUID;

/**
 * Broadcast S2C packet synchronizing 3D anvil hammering animation for nearby Companion players
 * ({@code fugu:forge_motion_s2c}, FFM1 v1).
 */
public record ForgeWorldMotionPacket(
        UUID actorId,
        Op op,
        int anvilX,
        int anvilY,
        int anvilZ,
        int durationMs,
        int[] strikeTimesMs,
        String outcome) {

    public enum Op {
        START(1),
        FINISH(2),
        STOP(3);

        private final int wireId;

        Op(int wireId) {
            this.wireId = wireId;
        }

        public int wireId() {
            return wireId;
        }

        public static Op fromWireId(int id) {
            for (Op o : values()) {
                if (o.wireId == id) {
                    return o;
                }
            }
            return null;
        }
    }

    public ForgeWorldMotionPacket {
        if (actorId == null) {
            throw new IllegalArgumentException("actorId must not be null");
        }
        if (op == null) {
            throw new IllegalArgumentException("op must not be null");
        }
        durationMs = Math.max(0, Math.min(10000, durationMs));
        strikeTimesMs = strikeTimesMs == null ? new int[0] : strikeTimesMs.clone();
        outcome = outcome == null ? ForgeSnapshot.OUTCOME_NONE : outcome;
    }

    public int[] strikeTimesCopy() {
        return strikeTimesMs.clone();
    }
}
