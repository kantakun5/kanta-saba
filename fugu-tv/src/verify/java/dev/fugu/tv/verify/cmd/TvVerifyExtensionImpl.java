package dev.fugu.tv.verify.cmd;

import dev.fugu.tv.config.TvBuildMetadata;
import dev.fugu.tv.purchase.TvVerifyExtension;
import dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Verify-JAR implementation of the pure-Java {@link TvVerifyExtension} SPI.
 * Registered exactly once via
 * {@code META-INF/services/dev.fugu.tv.purchase.TvVerifyExtension} in the
 * verify JAR; the general JAR contains no implementation and no registration.
 *
 * <p>Every gate query is evaluated fresh. The no-arg constructor (used by
 * {@link java.util.ServiceLoader} and by jar inspections) is fail-closed:
 * without a bound validator/gate it never reports VALID. The plugin follow-up
 * binds the live gate through {@link #bindGate} or {@link #bindValidator}.</p>
 */
public final class TvVerifyExtensionImpl implements TvVerifyExtension {

    private volatile Function<String, Boolean> validator;
    private volatile Supplier<String> phaseSupplier;
    private volatile TvBuildMetadata metadata;
    private volatile VerifyEphemeralPurchaseGate gate;
    private volatile Supplier<VerifyEphemeralPurchaseGate.Inputs> inputsSupplier;

    /** ServiceLoader constructor: fail-closed until bound. */
    public TvVerifyExtensionImpl() {
        this.metadata = TvBuildMetadata.load();
    }

    public TvVerifyExtensionImpl(TvBuildMetadata metadata, Function<String, Boolean> validator,
            Supplier<String> phaseSupplier) {
        this.metadata = metadata == null ? TvBuildMetadata.generalDefault() : metadata;
        this.validator = validator;
        this.phaseSupplier = phaseSupplier;
    }

    /** Real-gate binding: every query re-validates all gate conditions fresh. */
    public TvVerifyExtensionImpl(VerifyEphemeralPurchaseGate gate,
            Supplier<VerifyEphemeralPurchaseGate.Inputs> inputsSupplier) {
        this.metadata = TvBuildMetadata.load();
        bindGate(gate, inputsSupplier);
    }

    public void bindValidator(Function<String, Boolean> validator, Supplier<String> phaseSupplier) {
        this.validator = validator;
        this.phaseSupplier = phaseSupplier;
        this.gate = null;
        this.inputsSupplier = null;
    }

    public void bindGate(VerifyEphemeralPurchaseGate gate, Supplier<VerifyEphemeralPurchaseGate.Inputs> inputsSupplier) {
        if (gate == null || inputsSupplier == null) {
            this.validator = null;
            this.phaseSupplier = null;
            this.gate = null;
            this.inputsSupplier = null;
            return;
        }
        this.gate = gate;
        this.inputsSupplier = inputsSupplier;
        this.validator = phase -> {
            try {
                var inputs = inputsSupplier.get();
                return inputs != null && phase != null && gate.validForPhase(inputs, phase);
            } catch (Throwable e) {
                return false;
            }
        };
        this.phaseSupplier = () -> {
            try {
                var inputs = inputsSupplier.get();
                return inputs == null ? "" : inputs.phase();
            } catch (Throwable e) {
                return "";
            }
        };
    }

    @Override
    public String extensionId() {
        return "TvVerifyExtensionImpl";
    }

    @Override
    public boolean isVerifyExtensionPresent() {
        return true;
    }

    @Override
    public String gatePhase() {
        if (phaseSupplier == null) {
            TvBuildMetadata meta = metadata == null ? TvBuildMetadata.load() : metadata;
            if (!meta.verifyHarnessCompiled()) {
                return "";
            }
        }
        // With a bound validator/gate the phase comes from the binding itself;
        // validity is always decided freshly by gateValidForPhase.
        String phase = phaseSupplier == null ? defaultPhase() : phaseSupplier.get();
        if (phase == null || !("main".equals(phase) || "restart-check".equals(phase))) {
            return "";
        }
        // Informational only: callers must still use gateValidForPhase for decisions.
        return phase;
    }

    @Override
    public boolean gateValidForPhase(String phase) {
        if (phase == null || validator == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(validator.apply(phase));
        } catch (Throwable e) {
            return false;
        }
    }

    @Override
    public boolean gateValidMain() {
        return gateValidForPhase("main");
    }

    /**
     * Asynchronous fresh gate validation for command paths: with a real gate
     * bound, validation runs through
     * {@code VerifyEphemeralPurchaseGate.validateFreshAsync} on the supplied
     * evidence executor — the named-pipe token is read there, never on the
     * Paper main thread. A validator-bound (test) extension evaluates its
     * validator on the same executor. Real-gate validation without an executor
     * fails closed.
     */
    public CompletableFuture<Boolean> gateValidForPhaseAsync(ExecutorService evidenceExecutor, String phase) {
        if (phase == null || phase.isBlank()) {
            return CompletableFuture.completedFuture(false);
        }
        VerifyEphemeralPurchaseGate boundGate = gate;
        Supplier<VerifyEphemeralPurchaseGate.Inputs> supplier = inputsSupplier;
        if (boundGate != null && supplier != null) {
            if (evidenceExecutor == null) {
                return CompletableFuture.completedFuture(false);
            }
            VerifyEphemeralPurchaseGate.Inputs inputs;
            try {
                inputs = supplier.get();
            } catch (Throwable e) {
                return CompletableFuture.completedFuture(false);
            }
            if (inputs == null) {
                return CompletableFuture.completedFuture(false);
            }
            return boundGate.validateFreshAsync(evidenceExecutor, inputs)
                    .thenApply(verdict -> verdict == VerifyEphemeralPurchaseGate.Verdict.VALID
                            && phase.equals(inputs.phase()))
                    .exceptionally(e -> false);
        }
        if (validator == null) {
            return CompletableFuture.completedFuture(false);
        }
        if (evidenceExecutor != null) {
            return CompletableFuture.supplyAsync(() -> gateValidForPhase(phase), evidenceExecutor)
                    .exceptionally(e -> false);
        }
        return CompletableFuture.completedFuture(gateValidForPhase(phase));
    }

    private static String defaultPhase() {
        String phase = System.getProperty("fugu.tv.verify.phase");
        if (phase == null || phase.isBlank()) {
            phase = System.getenv("FUGU_TV_VERIFY_PHASE");
        }
        return phase == null ? "" : phase;
    }
}
