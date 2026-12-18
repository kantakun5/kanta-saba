package dev.fugu.blocks.vm;

import java.util.Objects;

/**
 * World-effect and world-fact port for {@link BlockScriptVm} (design 4.3). The B4
 * {@code plugin} lane implements this over Paper (messages, sounds, particles,
 * effects, launch, teleport, glow, single-entry break-self) and over live world
 * queries (border, chunk load, day time, redstone input, radius scans); the VM itself
 * contains no Bukkit/Paper types so unit tests drive it with recording fakes.
 *
 * <p>Effect methods may throw {@link RuntimeException}; the VM treats any effect-port
 * failure mid-action as {@code UNKNOWN_PARTIAL} (the effect may have been applied)
 * and never replays it.
 */
public interface VmWorldPort {

    /** Absolute teleport destination resolved by the plugin lane safety probe. */
    record TeleportDestination(String worldUuid, double x, double y, double z) {
        public TeleportDestination {
            Objects.requireNonNull(worldUuid, "worldUuid");
            // P-2 #10: non-finite destination coordinates are rejected at the record,
            // never silently floored into a wrong block cell by the VM/port.
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException(
                        "teleport destination coordinates must be finite: x=" + x + " y=" + y + " z=" + z);
            }
        }
    }

    /**
     * Structural teleport landing facts at the destination (design 4.3 TELEPORT):
     * same world, inside the world border, chunk loaded, solid-safe footing
     * (no suffocation/lava/void landing), two-block headroom passable and a safe
     * landing space. Protection at the destination is <em>not</em> part of this
     * record: the VM additionally runs every protection adapter at the destination
     * and fails closed on DENY/UNKNOWN there too.
     */
    record TeleportSafetyEvidence(
            String actorWorldUuid,
            String destinationWorldUuid,
            String destinationWorldName,
            double destinationX,
            double destinationY,
            double destinationZ,
            double actualDistance,
            boolean sameWorld,
            boolean withinBorder,
            boolean chunkLoadedAtDestination,
            boolean footingSolidSafe,
            boolean headroomTwoPassable,
            boolean landingSafe) {

        public TeleportSafetyEvidence {
            Objects.requireNonNull(actorWorldUuid, "actorWorldUuid");
            Objects.requireNonNull(destinationWorldUuid, "destinationWorldUuid");
            Objects.requireNonNull(destinationWorldName, "destinationWorldName");
            // P-2 #10: NaN / infinite / negative actualDistance (incl. the old -1
            // "unknown" sentinel) and non-finite destination coordinates are rejected
            // immediately; a missing actor/world must be reported through the boolean
            // safety facts (all false) with a finite, non-negative measured distance.
            if (!Double.isFinite(destinationX) || !Double.isFinite(destinationY)
                    || !Double.isFinite(destinationZ)) {
                throw new IllegalArgumentException(
                        "teleport destination coordinates must be finite: x=" + destinationX
                                + " y=" + destinationY + " z=" + destinationZ);
            }
            if (!Double.isFinite(actualDistance) || actualDistance < 0) {
                throw new IllegalArgumentException(
                        "actualDistance must be finite and >= 0: " + actualDistance);
            }
        }

        public TeleportDestination destination() {
            return new TeleportDestination(destinationWorldUuid, destinationX, destinationY, destinationZ);
        }
    }

    /**
     * Optional fresh re-read hook (P-2 #8): supplies a newly-read execution request
     * (STATE / REVISION / liveness / chunk / border / same-world facts) immediately
     * before each action is applied. The default returns empty, in which case the VM
     * re-reads the live port queries ({@link #isChunkLoaded},
     * {@link #isWithinWorldBorder}, {@link #isActorAliveOnline}) on every action —
     * it does <em>not</em> fall back to trusting the initial snapshot booleans.
     * Implementations must keep the same trigger; a throwing hook denies the action.
     */
    default java.util.Optional<BlockScriptVm.VmExecutionRequest> refreshExecutionRequest(
            BlockScriptVm.VmExecutionRequest request) {
        return java.util.Optional.empty();
    }

    boolean isChunkLoaded(String worldUuid, int blockX, int blockZ);

    boolean isWithinWorldBorder(String worldUuid, double x, double z);

    /** Combined online+alive check for a human/inventory/break actor. */
    boolean isActorAliveOnline(String actorUuid);

    boolean isDay(String worldUuid);

    boolean isRedstonePowered(String worldUuid, int x, int y, int z);

    /** Same-world surviving-player radius scan used by PLAYER_WITHIN_RADIUS. */
    boolean hasPlayerWithinRadius(String worldUuid, double x, double y, double z, int radius);

    /** Probes the landing space for a teleport of {@code distance} blocks. */
    TeleportSafetyEvidence probeTeleport(
            String actorUuid, String actorWorldUuid, TeleportDestination destination, double distance);

    void sendMessage(String actorUuid, String message);

    void playSound(String worldUuid, double x, double y, double z, String soundId);

    void spawnParticle(String worldUuid, double x, double y, double z, String particleId);

    void applyEffect(String actorUuid, String effectId, int amplifier, int durationSeconds);

    void launchActor(String actorUuid, double speed);

    void teleportActor(String actorUuid, TeleportDestination destination);

    void glowCell(String worldUuid, int x, int y, int z, int durationTicks);

    /**
     * Routes BREAK_SELF through the single real {@code BlockBreakEvent} entry of the
     * plugin lane (design 4.3 axis 3). Returns {@code false} when that entry refuses
     * (the VM then records an action denial and applies no effect itself).
     */
    boolean requestBreakSelf(String worldUuid, int x, int y, int z, String actorUuid);
}
