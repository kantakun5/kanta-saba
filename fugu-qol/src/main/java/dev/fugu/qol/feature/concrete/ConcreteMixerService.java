package dev.fugu.qol.feature.concrete;

import dev.fugu.qol.PlayerDatVerifier;
import dev.fugu.qol.QolConfig;
import dev.fugu.qol.feature.concrete.ConcreteMixerPorts.ProtectionVerdict;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Q-10 orchestration (§3.1 Q-10, §4.1, §4.5). World mutation stays in the listener; this service
 * owns the fail-closed gates, the drop accounting, the 1-TX reservation calls and the
 * pickup-channel decisions. Any {@code UNKNOWN}/{@code DENIED} verdict or unhealthy DB aborts
 * with zero world changes.
 */
public final class ConcreteMixerService {

    private static final Logger LOGGER = Logger.getLogger(ConcreteMixerService.class.getName());

    @FunctionalInterface
    public interface DatVerificationPort {
        /**
         * Legacy material-only check (baseline-delta flavour). Kept only for wiring
         * compatibility; the Q-10 mix/pickup paths no longer call it (the previous-verified-value
         * baseline contract is abolished in favour of the absolute-count checks below).
         */
        DatResult verifyDelta(UUID playerUuid, String materialId);

        /**
         * Legacy op-bound overload. The former default delegated to the 2-arg check, silently
         * discarding {@code opId/opGen} and the expected deltas; that delegation is abolished.
         * The default now fails closed: an implementation that does not override an op-bound
         * overload can never be mistaken for a verified mix.
         */
        default DatResult verifyDelta(
                UUID playerUuid, String materialId, String opId, long opGen,
                String powderMaterialId, long expectedPowderDelta, long expectedResultDelta) {
            return new DatResult(false, 0L, false);
        }

        /**
         * Absolute-count op-bound mix verification (the Q-10 right-click contract): the
         * implementation must save+read the player {@code .dat}, require the
         * {@code fuguqol:last_qol_op_id/gen} stamp to equal {@code opId/opGen}, and compare the
         * all-slot (+offhand, single-count) {@code .dat} absolute counts against
         * {@code expectedPowderCount} (= {@code powderBefore - consumed}) and
         * {@code expectedResultCount} (= {@code resultBefore + invAdded}), where
         * {@code powderBefore}/{@code resultBefore} are the all-slot totals captured at op
         * start. {@code ok} is true only when the stamp and both absolute counts match exactly.
         * The default fails closed.
         */
        default DatResult verifyMixAbsolute(
                UUID playerUuid, String resultMaterialId, String opId, long opGen,
                String powderMaterialId, long powderBefore, long resultBefore,
                long expectedPowderCount, long expectedResultCount) {
            return new DatResult(false, 0L, false);
        }

        /**
         * Absolute-count pickup verification (the Q-10 pickup-path contract): the implementation
         * must save+read the recipient {@code .dat} and require the absolute all-slot count of
         * {@code materialId} to equal {@code expectedAfterCount}
         * (= {@code resultBefore + pickedDelta}), where {@code resultBefore} is the recipient's
         * all-slot total captured before the pickup was observed. No previous-verified baseline
         * is consulted. The default fails closed.
         */
        default DatResult verifyPickupAbsolute(
                UUID playerUuid, String materialId, String opId, long resultBefore, long expectedAfterCount) {
            return new DatResult(false, 0L, false);
        }
    }

    public record DatResult(boolean stampOk, long delta, boolean ok) {}

    public enum Reject {
        FEATURE_DISABLED,
        WORLD_EXCLUDED,
        INTAKE_CLOSED,
        PROTECTED_OR_UNKNOWN,
        GUARD_NOT_ALLOWED,
        NOT_POWDER,
        NO_WATER,
        EMPTY_SOURCE,
        COOKING_CAULDRON_CONFLICT
    }

    public record RightClickPlan(
            String opId,
            long opGen,
            int beforeWaterLevel,
            int afterWaterLevel,
            String sourceMaterial,
            String resultMaterial,
            int sourceBeforeCount,
            ConcretePowder.DropPlan dropPlan,
            String targetKey,
            UUID playerUuid) {}

    public record ThrowInPlanResult(
            String opId,
            long opGen,
            int beforeWaterLevel,
            int afterWaterLevel,
            String sourceMaterial,
            String resultMaterial,
            int sourceBeforeCount,
            ConcretePowder.ThrowInPlan plan,
            String targetKey,
            UUID playerUuid) {}

    private final ConcreteMixerStore store;
    private final ConcreteMixerPorts.Ports ports;
    private final QolConfig config;
    private final java.util.function.Supplier<QolConfig> configSupplier;
    private final java.util.function.BooleanSupplier intakeOpen;
    private final java.util.function.LongSupplier bootGenSupplier;
    private final TrackedThrownPowders tracked = new TrackedThrownPowders();

    public ConcreteMixerService(
            ConcreteMixerStore store,
            ConcreteMixerPorts.Ports ports,
            QolConfig config,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.LongSupplier bootGenSupplier) {
        this(store, ports, () -> config == null ? QolConfig.allDisabled() : config, intakeOpen, bootGenSupplier);
    }

    /** Live-config constructor: {@code /qol reload} takes effect without rewiring (preferred). */
    public ConcreteMixerService(
            ConcreteMixerStore store,
            ConcreteMixerPorts.Ports ports,
            java.util.function.Supplier<QolConfig> configSupplier,
            java.util.function.BooleanSupplier intakeOpen,
            java.util.function.LongSupplier bootGenSupplier) {
        this.store = Objects.requireNonNull(store, "store");
        this.ports = ports == null ? ConcreteMixerPorts.Ports.failClosed() : ports;
        this.configSupplier = configSupplier == null ? () -> QolConfig.allDisabled() : configSupplier;
        this.config = currentConfig();
        this.intakeOpen = intakeOpen == null ? () -> false : intakeOpen;
        this.bootGenSupplier = bootGenSupplier == null ? () -> 0L : bootGenSupplier;
    }

    /** Current config from the live supplier (falls back to the construction-time snapshot). */
    public QolConfig currentConfig() {
        try {
            QolConfig c = configSupplier == null ? null : configSupplier.get();
            return c == null ? (config == null ? QolConfig.allDisabled() : config) : c;
        } catch (Throwable ignored) {
            return config == null ? QolConfig.allDisabled() : config;
        }
    }

    public TrackedThrownPowders trackedThrownPowders() {
        return tracked;
    }

    public ConcreteMixerStore store() {
        return store;
    }

    public boolean featureEnabled() {
        return currentConfig().featureEnabled(QolConfig.Feature.Q10_CONCRETE_MIXER);
    }

    /** Shared gates: feature on, world not excluded, intake open, cauldron + neighbors unowned. */
    public Optional<Reject> checkGates(UUID worldUuid, String worldName, int x, int y, int z, UUID playerUuid) {
        if (!featureEnabled()) {
            return Optional.of(Reject.FEATURE_DISABLED);
        }
        if (worldName != null && currentConfig().isWorldExcluded(worldName)) {
            return Optional.of(Reject.WORLD_EXCLUDED);
        }
        if (!intakeOpen.getAsBoolean()) {
            return Optional.of(Reject.INTAKE_CLOSED);
        }
        if (ports.actionGuard().evaluate(playerUuid) != ConcreteMixerPorts.GuardDecision.ALLOWED) {
            return Optional.of(Reject.GUARD_NOT_ALLOWED);
        }
        // cauldron cell + all 6 face neighbors must be proven unowned (cooking/alchemy exclusions)
        if (ports.protection().queryBlock(worldUuid, x, y, z) != ProtectionVerdict.PROVEN_UNOWNED) {
            return Optional.of(Reject.PROTECTED_OR_UNKNOWN);
        }
        int[][] faces = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int[] f : faces) {
            if (ports.protection().queryBlock(worldUuid, x + f[0], y + f[1], z + f[2])
                    != ProtectionVerdict.PROVEN_UNOWNED) {
                return Optional.of(Reject.PROTECTED_OR_UNKNOWN);
            }
        }
        return Optional.empty();
    }

    public Optional<RightClickPlan> planRightClick(
            UUID worldUuid, String worldName, int x, int y, int z, UUID playerUuid,
            String heldMaterial, int heldCount, String cauldronBlockData, int inventoryCapacityForResult,
            String opId, long opGen) {
        if (checkGates(worldUuid, worldName, x, y, z, playerUuid).isPresent()) {
            return Optional.empty();
        }
        if (!ConcretePowder.isConcretePowder(heldMaterial) || heldCount <= 0) {
            return Optional.empty();
        }
        int level = ConcretePowder.waterLevelOf(cauldronBlockData);
        if (level < 1) {
            return Optional.empty();
        }
        String result = ConcretePowder.resultMaterialFor(heldMaterial).orElse(null);
        if (result == null) {
            return Optional.empty();
        }
        ConcretePowder.DropPlan drop = ConcretePowder.planRightClickDrop(heldCount, inventoryCapacityForResult);
        String targetKey = cauldronTargetKey(worldUuid, x, y, z);
        return Optional.of(
                new RightClickPlan(
                        opId, opGen, level, level - 1, heldMaterial, result, heldCount, drop, targetKey, playerUuid));
    }

    public CompletableFuture<Optional<RightClickPlan>> reserveRightClick(
            UUID worldUuid, String worldName, int x, int y, int z, UUID playerUuid, String sessionId,
            String heldMaterial, int heldCount, String cauldronBlockData, int inventoryCapacityForResult,
            String opId, long opGen, long coordOpGen, String worldFolderRelpath,
            String resultDropEntityUuid, long nowMs) {
        var planOpt =
                planRightClick(worldUuid, worldName, x, y, z, playerUuid, heldMaterial, heldCount,
                        cauldronBlockData, inventoryCapacityForResult, opId, opGen);
        if (planOpt.isEmpty()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        RightClickPlan plan = planOpt.get();
        // Right-click dropped overflow is spawned held (HOLDING_UNPERSISTED) then released after .dat.
        String initialDropState =
                plan.dropPlan().dropped() > 0 ? "HOLDING_UNPERSISTED" : "NONE";
        return store.insertMixTx(
                        opId,
                        ConcreteMixerStore.Mode.RIGHT_CLICK,
                        String.valueOf(playerUuid),
                        sessionId,
                        plan.targetKey(),
                        worldFolderRelpath,
                        bootGenSupplier.getAsLong(),
                        coordOpGen,
                        opGen,
                        String.valueOf(worldUuid),
                        x, y, z,
                        plan.beforeWaterLevel(),
                        plan.afterWaterLevel(),
                        null, null,
                        plan.sourceMaterial(),
                        plan.sourceBeforeCount(),
                        plan.dropPlan().consumed(),
                        plan.dropPlan().invAdded(),
                        plan.dropPlan().dropped(),
                        plan.dropPlan().dropped(),
                        plan.resultMaterial(),
                        resultDropEntityUuid,
                        opId,
                        ConcreteMixerStore.DropState.valueOf(initialDropState),
                        nowMs)
                .thenApply(
                        v -> {
                            if ("HOLDING_UNPERSISTED".equals(initialDropState)) {
                                // Same key order as DragonRewardsService's [QOL-LIFECYCLE] line;
                                // emitted only after the reservation TX committed (Wave 3B).
                                LOGGER.info(
                                        "[QOL-LIFECYCLE] op=CONCRETE_MIX state=HOLDING_UNPERSISTED op_id="
                                                + opId
                                                + " player="
                                                + playerUuid);
                            }
                            return Optional.of(plan);
                        });
    }

    public Optional<ThrowInPlanResult> planThrowIn(
            UUID worldUuid, String worldName, int x, int y, int z, UUID playerUuid,
            String sourceMaterial, int sourceBeforeCount, String cauldronBlockData,
            String opId, long opGen) {
        if (checkGates(worldUuid, worldName, x, y, z, playerUuid).isPresent()) {
            return Optional.empty();
        }
        if (!ConcretePowder.isConcretePowder(sourceMaterial) || sourceBeforeCount <= 0) {
            return Optional.empty();
        }
        int level = ConcretePowder.waterLevelOf(cauldronBlockData);
        if (level < 1) {
            return Optional.empty();
        }
        String result = ConcretePowder.resultMaterialFor(sourceMaterial).orElse(null);
        if (result == null) {
            return Optional.empty();
        }
        return Optional.of(
                new ThrowInPlanResult(
                        opId, opGen, level, level - 1, sourceMaterial, result, sourceBeforeCount,
                        ConcretePowder.planThrowIn(sourceBeforeCount), cauldronTargetKey(worldUuid, x, y, z), playerUuid));
    }

    public CompletableFuture<Optional<ThrowInPlanResult>> reserveThrowIn(
            UUID throwerUuid, String sessionId, UUID sourceEntityUuid, long sourceGen,
            UUID worldUuid, String worldName, int x, int y, int z,
            String sourceMaterial, int sourceBeforeCount, String cauldronBlockData,
            String opId, long opGen, long coordOpGen, String worldFolderRelpath,
            String resultDropEntityUuid, long nowMs) {
        var planOpt =
                planThrowIn(worldUuid, worldName, x, y, z, throwerUuid, sourceMaterial,
                        sourceBeforeCount, cauldronBlockData, opId, opGen);
        if (planOpt.isEmpty()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        ThrowInPlanResult plan = planOpt.get();
        return store.insertMixTx(
                        opId,
                        ConcreteMixerStore.Mode.THROW_IN,
                        String.valueOf(throwerUuid),
                        sessionId,
                        plan.targetKey(),
                        worldFolderRelpath,
                        bootGenSupplier.getAsLong(),
                        coordOpGen,
                        opGen,
                        String.valueOf(worldUuid),
                        x, y, z,
                        plan.beforeWaterLevel(),
                        plan.afterWaterLevel(),
                        String.valueOf(sourceEntityUuid),
                        sourceGen,
                        plan.sourceMaterial(),
                        plan.sourceBeforeCount(),
                        plan.plan().consumed(),
                        0,
                        plan.plan().consumed(),
                        plan.plan().consumed(),
                        plan.resultMaterial(),
                        resultDropEntityUuid,
                        opId,
                        ConcreteMixerStore.DropState.HOLDING_UNPERSISTED,
                        nowMs)
                .thenApply(
                        v -> {
                            // Same key order as DragonRewardsService's [QOL-LIFECYCLE] line;
                            // emitted only after the reservation TX committed (Wave 3B).
                            LOGGER.info(
                                    "[QOL-LIFECYCLE] op=CONCRETE_MIX state=HOLDING_UNPERSISTED op_id="
                                            + opId
                                            + " player="
                                            + throwerUuid);
                            return Optional.of(plan);
                        });
    }

    /** Right-click .dat verification helper: full-slot count including equipment.offhand (single-count). */
    public static long datCountIncludingOffhand(PlayerDatVerifier.Verification verification, String materialId) {
        if (verification == null || materialId == null) {
            return 0;
        }
        String want = ConcretePowder.bareMaterial(materialId);
        long total = 0;
        for (var entry : verification.inventoryBySlot().values()) {
            if (ConcretePowder.bareMaterial(entry.id()).equalsIgnoreCase(want)) {
                total += entry.count();
            }
        }
        if (verification.offhandRepresentative().isPresent()) {
            var off = verification.offhandRepresentative().get();
            if (ConcretePowder.bareMaterial(off.id()).equalsIgnoreCase(want)) {
                // equipment.offhand is the single-count representative; when the inventory map also
                // carries the Slot -106 mirror, subtract it so the offhand is never double counted.
                var legacy = verification.inventoryBySlot().get(-106);
                long legacyCount =
                        legacy != null && ConcretePowder.bareMaterial(legacy.id()).equalsIgnoreCase(want)
                                ? legacy.count()
                                : 0;
                total += Math.max(0L, (long) off.count() - legacyCount);
            }
        }
        return total;
    }

    /** Expected absolute powder count in {@code .dat} after a right-click mix. */
    public static long expectedPowderCountAfter(long powderBefore, long consumed) {
        return powderBefore - consumed;
    }

    /** Expected absolute result count in {@code .dat} after a right-click mix. */
    public static long expectedResultCountAfter(long resultBefore, long invAdded) {
        return resultBefore + invAdded;
    }

    /** True only when both {@code .dat} absolute counts equal their expected values exactly. */
    public static boolean absoluteCountsMatch(
            long datPowderCount, long expectedPowderCount, long datResultCount, long expectedResultCount) {
        return datPowderCount == expectedPowderCount && datResultCount == expectedResultCount;
    }

    /** Expected absolute recipient count after observing a pickup of {@code pickedDelta}. */
    public static long expectedPickupCountAfter(long resultBefore, long pickedDelta) {
        return resultBefore + pickedDelta;
    }

    /** True only when the {@code .dat} absolute count equals {@code resultBefore + pickedDelta}. */
    public static boolean pickupAbsoluteMatches(long datCount, long resultBefore, long pickedDelta) {
        return datCount == expectedPickupCountAfter(resultBefore, pickedDelta);
    }

    public static String cauldronTargetKey(UUID worldUuid, int x, int y, int z) {
        return "cauldron:" + worldUuid + ":" + x + "," + y + "," + z;
    }

    public CompletableFuture<Integer> appendPickupEvent(
            String opId, ConcretePickupClassifier.Decision decision, int deltaCount, UUID recipientUuid, long nowMs) {
        return store.appendDropEventTx(
                opId,
                deltaCount,
                recipientUuid == null ? null : recipientUuid.toString(),
                decision.bagDeltasJson(),
                decision.channel(),
                decision.recipientSaveState(),
                nowMs);
    }
}
