package dev.fugu.qol.feature.light;

import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Lightweight ports through which the light QoL features look at the outside world (B-243a Wave 2a).
 *
 * <p>The real SPI adapters ({@code ProtectedBlockQuerySpi} / {@code PlayerActionGuardSpi} /
 * {@code EnchantDurabilityQuerySpi}) are wired in Wave 1b; until then every feature depends only on
 * these ports, and the {@link #FAIL_CLOSED} bundle answers {@code UNKNOWN} / excluded for
 * everything, which makes each feature a safe no-op instead of a fail-open gamble.
 */
public final class LightQolPorts {

    private LightQolPorts() {}

    /** Tri-state guard answer. Only {@link #ALLOWED} permits an action. */
    public enum GuardVerdict {
        ALLOWED,
        DENIED,
        UNKNOWN;

        public boolean isAllowed() {
            return this == ALLOWED;
        }
    }

    /** Protection answer for a block/entity. Only {@link #PROVEN_UNOWNED} permits touching it. */
    public enum ProtectionVerdict {
        PROVEN_UNOWNED,
        OWNED,
        UNKNOWN;

        public boolean isProvenUnowned() {
            return this == PROVEN_UNOWNED;
        }
    }

    /** Yes/no question whose unknown answer must be treated as "do not act". */
    public enum TriState {
        YES,
        NO,
        UNKNOWN;

        public boolean isYes() {
            return this == YES;
        }
    }

    /** Player action guard (raid/combat/forge exclusions). Default: {@code UNKNOWN}. */
    @FunctionalInterface
    public interface PlayerActionGuardPort {
        GuardVerdict inspect(UUID playerId);

        PlayerActionGuardPort FAIL_CLOSED = playerId -> GuardVerdict.UNKNOWN;
    }

    /** Block/entity protection query. Default: {@code UNKNOWN} for both questions. */
    public interface ProtectedBlockPort {
        default ProtectionVerdict queryBlock(UUID worldId, int x, int y, int z) {
            return ProtectionVerdict.UNKNOWN;
        }

        default ProtectionVerdict queryEntity(UUID entityId, String entityTypeName) {
            return ProtectionVerdict.UNKNOWN;
        }

        ProtectedBlockPort FAIL_CLOSED = new ProtectedBlockPort() {};
    }

    /** Respawn permission query used by Q-17 (raid/rpg/lounge/combat composite). Default: UNKNOWN. */
    @FunctionalInterface
    public interface RespawnPermissionPort {
        GuardVerdict inspectRespawnAllowed(UUID playerId);

        RespawnPermissionPort FAIL_CLOSED = playerId -> GuardVerdict.UNKNOWN;
    }

    /**
     * Combat-tree exclusion for Q-05: {@code true} means the player's primary attack is already
     * claimed by ATK06/ATK07, a mage bolt, channeling, or a wind-burst mace strike, so Q-05 must
     * stay completely out of the way. The fail-closed default answers {@code true} (excluded).
     */
    @FunctionalInterface
    public interface CombatExclusionPort {
        boolean isPrimaryAttackExcluded(UUID playerId);

        CombatExclusionPort FAIL_CLOSED = playerId -> true;
    }

    /** Enchant-durability inspection port (Q-01 remaining durability, Q-05 reach / thorns). */
    public interface DurabilityPort {

        enum InspectionState {
            OK,
            UNKNOWN
        }

        /** Remaining-durability answer for one inventory slot; ratio is in {@code [0,1]} when OK. */
        record Inspection(InspectionState state, double remainingRatio) {
            public static Inspection unknown() {
                return new Inspection(InspectionState.UNKNOWN, Double.NaN);
            }

            public static Inspection ok(double remainingRatio) {
                if (!Double.isFinite(remainingRatio) || remainingRatio < 0.0 || remainingRatio > 1.0) {
                    return unknown();
                }
                return new Inspection(InspectionState.OK, remainingRatio);
            }

            public boolean isOk() {
                return state == InspectionState.OK;
            }
        }

        /** Melee-derived reach answer (sweeping / piercing radii in meters) for Q-05's S1 closure. */
        record Reach(InspectionState state, double sweepingRadiusMeters, double piercingMeters) {
            public static Reach unknown() {
                return new Reach(InspectionState.UNKNOWN, Double.NaN, Double.NaN);
            }

            public static Reach ok(double sweepingRadiusMeters, double piercingMeters) {
                return new Reach(InspectionState.OK, sweepingRadiusMeters, piercingMeters);
            }

            /**
             * Validated view: any non-finite, negative, or {@code > 64m} radius collapses to
             * {@code UNKNOWN} so the caller treats the whole reach closure as unprovable.
             */
            public Reach validated() {
                if (state != InspectionState.OK) {
                    return unknown();
                }
                if (!validRadius(sweepingRadiusMeters) || !validRadius(piercingMeters)) {
                    return unknown();
                }
                return this;
            }

            public boolean isOk() {
                return validated().state == InspectionState.OK;
            }

            static boolean validRadius(double v) {
                return Double.isFinite(v) && v >= 0.0 && v <= 64.0;
            }
        }

        Inspection inspectPlayerSlot(UUID playerId, int invSlot);

        Reach inspectMeleeDerivedReach(UUID playerId);

        /** Whether thorns reflection is active for the attacker (Q-05 closure). Default UNKNOWN. */
        default TriState hasThornsReflection(UUID playerId) {
            return TriState.UNKNOWN;
        }

        DurabilityPort FAIL_CLOSED =
                new DurabilityPort() {
                    @Override
                    public Inspection inspectPlayerSlot(UUID playerId, int invSlot) {
                        return Inspection.unknown();
                    }

                    @Override
                    public Reach inspectMeleeDerivedReach(UUID playerId) {
                        return Reach.unknown();
                    }

                    @Override
                    public TriState hasThornsReflection(UUID playerId) {
                        return TriState.UNKNOWN;
                    }
                };
    }

    /** Retaliation inspection for Q-05 closure (Warrior Counter / Guard T3 / Necro Wraith / minions / cursed). */
    @FunctionalInterface
    public interface RetaliationPort {
        /** {@code ACTIVE} or {@code UNKNOWN} both block Q-05; only {@code INACTIVE} is provably safe. */
        TriState inspectDamageRetaliation(UUID entityId);

        RetaliationPort FAIL_CLOSED = entityId -> TriState.UNKNOWN;
    }

    /** Immutable bundle of every port the light features need; {@code null} becomes fail-closed. */
    public record Ports(
            PlayerActionGuardPort guard,
            ProtectedBlockPort protection,
            DurabilityPort durability,
            CombatExclusionPort combatExclusion,
            RespawnPermissionPort respawn,
            RetaliationPort retaliation,
            LongSupplier spiGeneration) {

        /** SPI generation read failure sentinel ({@code -1} = UNKNOWN; abort the action). */
        public static final long SPI_GENERATION_UNKNOWN = -1L;

        /** Legacy 6-port bundle: SPI generation defaults to a constant {@code 0} supplier. */
        public Ports(
                PlayerActionGuardPort guard,
                ProtectedBlockPort protection,
                DurabilityPort durability,
                CombatExclusionPort combatExclusion,
                RespawnPermissionPort respawn,
                RetaliationPort retaliation) {
            this(guard, protection, durability, combatExclusion, respawn, retaliation, null);
        }

        public Ports {
            guard = wrapGuard(guard == null ? PlayerActionGuardPort.FAIL_CLOSED : guard);
            protection = wrapProtection(protection == null ? ProtectedBlockPort.FAIL_CLOSED : protection);
            durability = wrapDurability(durability == null ? DurabilityPort.FAIL_CLOSED : durability);
            combatExclusion =
                    wrapCombatExclusion(
                            combatExclusion == null ? CombatExclusionPort.FAIL_CLOSED : combatExclusion);
            respawn = wrapRespawn(respawn == null ? RespawnPermissionPort.FAIL_CLOSED : respawn);
            retaliation = wrapRetaliation(retaliation == null ? RetaliationPort.FAIL_CLOSED : retaliation);
            spiGeneration = wrapSpiGeneration(spiGeneration);
        }

        // ---- fail-closed wrappers: every port is normalized so that a null result or a
        // ---- RuntimeException/LinkageError from a delegate collapses to UNKNOWN
        // ---- (or "excluded" = true for the combat-exclusion question). ----

        private static PlayerActionGuardPort wrapGuard(PlayerActionGuardPort delegate) {
            PlayerActionGuardPort port = Objects.requireNonNull(delegate, "guard");
            return playerId -> {
                try {
                    GuardVerdict verdict = port.inspect(playerId);
                    return verdict == null ? GuardVerdict.UNKNOWN : verdict;
                } catch (RuntimeException | LinkageError ex) {
                    return GuardVerdict.UNKNOWN;
                }
            };
        }

        private static ProtectedBlockPort wrapProtection(ProtectedBlockPort delegate) {
            ProtectedBlockPort port = Objects.requireNonNull(delegate, "protection");
            return new ProtectedBlockPort() {
                @Override
                public ProtectionVerdict queryBlock(UUID worldId, int x, int y, int z) {
                    try {
                        ProtectionVerdict verdict = port.queryBlock(worldId, x, y, z);
                        return verdict == null ? ProtectionVerdict.UNKNOWN : verdict;
                    } catch (RuntimeException | LinkageError ex) {
                        return ProtectionVerdict.UNKNOWN;
                    }
                }

                @Override
                public ProtectionVerdict queryEntity(UUID entityId, String entityTypeName) {
                    try {
                        ProtectionVerdict verdict = port.queryEntity(entityId, entityTypeName);
                        return verdict == null ? ProtectionVerdict.UNKNOWN : verdict;
                    } catch (RuntimeException | LinkageError ex) {
                        return ProtectionVerdict.UNKNOWN;
                    }
                }
            };
        }

        private static DurabilityPort wrapDurability(DurabilityPort delegate) {
            DurabilityPort port = Objects.requireNonNull(delegate, "durability");
            return new DurabilityPort() {
                @Override
                public Inspection inspectPlayerSlot(UUID playerId, int invSlot) {
                    try {
                        Inspection inspection = port.inspectPlayerSlot(playerId, invSlot);
                        if (inspection == null || inspection.state() == null) {
                            return Inspection.unknown();
                        }
                        return inspection;
                    } catch (RuntimeException | LinkageError ex) {
                        return Inspection.unknown();
                    }
                }

                @Override
                public Reach inspectMeleeDerivedReach(UUID playerId) {
                    try {
                        Reach reach = port.inspectMeleeDerivedReach(playerId);
                        if (reach == null || reach.state() == null) {
                            return Reach.unknown();
                        }
                        return reach;
                    } catch (RuntimeException | LinkageError ex) {
                        return Reach.unknown();
                    }
                }

                @Override
                public TriState hasThornsReflection(UUID playerId) {
                    try {
                        TriState verdict = port.hasThornsReflection(playerId);
                        return verdict == null ? TriState.UNKNOWN : verdict;
                    } catch (RuntimeException | LinkageError ex) {
                        return TriState.UNKNOWN;
                    }
                }
            };
        }

        private static CombatExclusionPort wrapCombatExclusion(CombatExclusionPort delegate) {
            CombatExclusionPort port = Objects.requireNonNull(delegate, "combatExclusion");
            return playerId -> {
                try {
                    return port.isPrimaryAttackExcluded(playerId);
                } catch (RuntimeException | LinkageError ex) {
                    return true; // excluded: Q-05 stays out of the way
                }
            };
        }

        private static RespawnPermissionPort wrapRespawn(RespawnPermissionPort delegate) {
            RespawnPermissionPort port = Objects.requireNonNull(delegate, "respawn");
            return playerId -> {
                try {
                    GuardVerdict verdict = port.inspectRespawnAllowed(playerId);
                    return verdict == null ? GuardVerdict.UNKNOWN : verdict;
                } catch (RuntimeException | LinkageError ex) {
                    return GuardVerdict.UNKNOWN;
                }
            };
        }

        private static RetaliationPort wrapRetaliation(RetaliationPort delegate) {
            RetaliationPort port = Objects.requireNonNull(delegate, "retaliation");
            return entityId -> {
                try {
                    TriState verdict = port.inspectDamageRetaliation(entityId);
                    return verdict == null ? TriState.UNKNOWN : verdict;
                } catch (RuntimeException | LinkageError ex) {
                    return TriState.UNKNOWN;
                }
            };
        }

        private static LongSupplier wrapSpiGeneration(LongSupplier delegate) {
            if (delegate == null) {
                return () -> 0L;
            }
            return () -> {
                try {
                    return delegate.getAsLong();
                } catch (RuntimeException | LinkageError ex) {
                    return SPI_GENERATION_UNKNOWN;
                }
            };
        }

        /** Reads the SPI generation fail-closed ({@code -1} = UNKNOWN); never throws. */
        public long spiGenerationValue() {
            try {
                return spiGeneration.getAsLong();
            } catch (RuntimeException | LinkageError ex) {
                return SPI_GENERATION_UNKNOWN;
            }
        }

        public static Ports failClosed() {
            return FAIL_CLOSED;
        }

        public static final Ports FAIL_CLOSED =
                new Ports(
                        PlayerActionGuardPort.FAIL_CLOSED,
                        ProtectedBlockPort.FAIL_CLOSED,
                        DurabilityPort.FAIL_CLOSED,
                        CombatExclusionPort.FAIL_CLOSED,
                        RespawnPermissionPort.FAIL_CLOSED,
                        RetaliationPort.FAIL_CLOSED);

        /** Convenience bundle when durability/combat ports are irrelevant for a feature. */
        public static Ports of(PlayerActionGuardPort guard, ProtectedBlockPort protection) {
            return new Ports(
                    guard,
                    protection,
                    DurabilityPort.FAIL_CLOSED,
                    CombatExclusionPort.FAIL_CLOSED,
                    RespawnPermissionPort.FAIL_CLOSED,
                    RetaliationPort.FAIL_CLOSED);
        }
    }
}
