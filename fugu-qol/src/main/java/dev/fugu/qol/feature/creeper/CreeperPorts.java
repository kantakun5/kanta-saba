package dev.fugu.qol.feature.creeper;

import java.util.Objects;
import java.util.UUID;

/**
 * Minimal isolated ports for Q-12 (§4.2). Defaults fail closed: protection {@code UNKNOWN},
 * world-generator {@code false} (not a vanilla-standard world), so an unwired commander never
 * captures or restores.
 */
public final class CreeperPorts {

    public enum ProtectionVerdict {
        PROVEN_UNOWNED,
        OWNED,
        UNKNOWN
    }

    @FunctionalInterface
    public interface ProtectionPort {
        ProtectionVerdict queryBlock(UUID worldUuid, int x, int y, int z);

        default ProtectionVerdict queryEntity(UUID worldUuid, UUID entityUuid) {
            return ProtectionVerdict.UNKNOWN;
        }

        static ProtectionPort failClosed() {
            return (world, x, y, z) -> ProtectionVerdict.UNKNOWN;
        }
    }

    /**
     * Vanilla-standard generator gate: {@code getGenerator() == null && getPopulators().isEmpty()}
     * AND the {@code level.dat} standard preset check (§4.2). Default: false (fail closed).
     */
    @FunctionalInterface
    public interface VanillaWorldPort {
        boolean isVanillaStandardWorld(UUID worldUuid, String worldName);

        static VanillaWorldPort failClosed() {
            return (world, name) -> false;
        }
    }

    /**Entity-conflict probe for restore point 5 (AABB intersection, no movement).*/
    @FunctionalInterface
    public interface EntityConflictPort {
        boolean cellIntersectsEntity(UUID worldUuid, int x, int y, int z);

        static EntityConflictPort none() {
            return (world, x, y, z) -> false;
        }
    }

    public record Ports(ProtectionPort protection, VanillaWorldPort vanillaWorld, EntityConflictPort conflict) {
        public Ports {
            Objects.requireNonNull(protection, "protection");
            Objects.requireNonNull(vanillaWorld, "vanillaWorld");
            Objects.requireNonNull(conflict, "conflict");
        }

        public static Ports failClosed() {
            return new Ports(ProtectionPort.failClosed(), VanillaWorldPort.failClosed(), EntityConflictPort.none());
        }
    }
}
