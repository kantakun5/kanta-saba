package dev.fugu.blocks.verify;

import dev.fugu.blocks.compat.VaultEconomyGate;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.StartupClassificationReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Inner startup gate chain ranks 1..7 (B-233b design 1.2 B): strict serial
 * order, one unique gate code per rank, first failure stops the chain
 * fail-closed and later gates are never evaluated. A rank is recorded in the
 * passed-ranks log only after its gate actually returned PASS (measured-log
 * discipline; a pass is never synthesised for an unreached rank).
 *
 * <p>Rank map: 1 desired-state ACTIVE, 2 Vault economy, 3 dependency/class
 * supply, 4 coexistence deny (Wave 2), 5 startup classification
 * (ANCHOR_STATE_3 / HALT_RESIDUAL), 6 preflight proof, 7 upstream drain.
 * Later lanes adapt the compat classifiers into {@link Gate}s; this chain
 * additionally ships adapters for ranks 2, 5 and 7.
 */
public final class StartupGateChain {

    public static final int FIRST_RANK = 1;
    public static final int LAST_RANK = 7;

    public static final String CODE_RANK1 = "GATE_INNER_DESIRED_STATE_NOT_ACTIVE";
    public static final String CODE_RANK2 = "GATE_INNER_VAULT_MISSING";
    public static final String CODE_RANK3 = "GATE_INNER_DEPENDENCY_INVALID";
    public static final String CODE_RANK4 = "GATE_INNER_COEXIST_DENY";
    public static final String CODE_RANK5_ANCHOR = "GATE_INNER_ANCHOR_STATE_3";
    public static final String CODE_RANK5_RESIDUAL = "GATE_INNER_HALT_RESIDUAL";
    public static final String CODE_RANK6 = "GATE_INNER_PREFLIGHT_UNPROVED";
    public static final String CODE_RANK7 = "GATE_INNER_UPSTREAM_DRAIN_UNPROVED";

    /** One gate evaluation outcome. */
    public record GateOutcome(boolean passed, String gateCode, List<String> reasons) {
        public GateOutcome {
            reasons = reasons == null ? List.of() : List.copyOf(reasons);
            if (passed && gateCode != null) {
                throw new IllegalArgumentException("a passing gate carries no failure code");
            }
            if (!passed && (gateCode == null || gateCode.isBlank())) {
                throw new IllegalArgumentException("a failing gate must carry its unique code");
            }
        }

        public static GateOutcome pass() {
            return new GateOutcome(true, null, List.of());
        }

        public static GateOutcome pass(String... reasons) {
            return new GateOutcome(true, null, List.of(reasons));
        }

        public static GateOutcome fail(String gateCode, String... reasons) {
            return new GateOutcome(false, gateCode, List.of(reasons));
        }

        public static GateOutcome fail(String gateCode, List<String> reasons) {
            return new GateOutcome(false, gateCode, reasons);
        }
    }

    public interface Gate {
        int rank();

        GateOutcome evaluate();
    }

    /** Runtime-built gate from an outcome supplier (later-lane adapters). */
    public record SimpleGate(int rank, Supplier<GateOutcome> action) implements Gate {
        public SimpleGate {
            Objects.requireNonNull(action, "action");
        }

        @Override
        public GateOutcome evaluate() {
            GateOutcome outcome = action.get();
            if (outcome == null) {
                throw new IllegalStateException("gate rank " + rank + " returned no outcome");
            }
            return outcome;
        }
    }

    public record GateResult(int rank, boolean passed, String gateCode, List<String> reasons) {}

    public record ChainResult(
            boolean passed,
            List<Integer> passedRanks,
            List<GateResult> executed,
            GateResult firstFailure) {

        public ChainResult {
            passedRanks = List.copyOf(passedRanks);
            executed = List.copyOf(executed);
        }
    }

    private final List<Gate> gates;
    private final Consumer<String> probeLog;

    public StartupGateChain(List<Gate> gates) {
        this(gates, message -> {});
    }

    public StartupGateChain(List<Gate> gates, Consumer<String> probeLog) {
        Objects.requireNonNull(gates, "gates");
        this.probeLog = Objects.requireNonNull(probeLog, "probeLog");
        List<Gate> copy = List.copyOf(gates);
        if (copy.size() != LAST_RANK - FIRST_RANK + 1) {
            throw new IllegalArgumentException(
                    "gate chain must contain exactly ranks 1..7, got " + copy.size() + " gates");
        }
        for (int i = 0; i < copy.size(); i++) {
            int expected = FIRST_RANK + i;
            if (copy.get(i).rank() != expected) {
                throw new IllegalArgumentException("gate chain order violated: position " + i
                        + " must be rank " + expected + " but was " + copy.get(i).rank());
            }
        }
        this.gates = copy;
    }

    public static StartupGateChain of(Gate... gates) {
        return new StartupGateChain(List.of(gates));
    }

    public static StartupGateChain of(Consumer<String> probeLog, Gate... gates) {
        return new StartupGateChain(List.of(gates), probeLog);
    }

    public List<Gate> gates() {
        return gates;
    }

    /**
     * Runs ranks 1..7 in order. The first failing gate stops the chain:
     * later gates are not evaluated (fail-closed), the failure becomes the
     * single reported gate result, and {@code passedRanks} contains only the
     * ranks that genuinely passed before it.
     */
    public ChainResult run() {
        List<Integer> passedRanks = new ArrayList<>();
        List<GateResult> executed = new ArrayList<>();
        for (Gate gate : gates) {
            GateOutcome outcome;
            try {
                outcome = gate.evaluate();
            } catch (RuntimeException ex) {
                outcome = GateOutcome.fail(codeForRank(gate.rank()),
                        "gate-exception:" + ex.getMessage());
            }
            if (outcome == null) {
                outcome = GateOutcome.fail(codeForRank(gate.rank()), "gate-returned-null");
            }
            if (!outcome.passed() && !isCanonicalFailureCode(gate.rank(), outcome.gateCode())) {
                // Fail-closed code discipline (P2-17): a gate may only report its
                // rank's canonical code(s). Anything else is rewritten to the
                // canonical code (the offending code is preserved in reasons).
                List<String> reasons = new ArrayList<>();
                reasons.add("noncanonical-gate-code:" + outcome.gateCode());
                reasons.addAll(outcome.reasons());
                outcome = GateOutcome.fail(codeForRank(gate.rank()), reasons);
            }
            GateResult result = new GateResult(
                    gate.rank(), outcome.passed(), outcome.gateCode(), outcome.reasons());
            executed.add(result);
            if (!outcome.passed()) {
                probeLog.accept("GATE_FAILED rank=" + gate.rank() + " code=" + outcome.gateCode());
                return new ChainResult(false, passedRanks, executed, result);
            }
            passedRanks.add(gate.rank());
            probeLog.accept("GATE_PASSED rank=" + gate.rank());
        }
        return new ChainResult(true, passedRanks, executed, null);
    }

    /**
     * Canonical failure codes per rank (P2-17). Rank 2 additionally allows the
     * observed dependency-load-halt code (its own observed code, never a pass);
     * rank 5 allows the anchor and residual codes.
     */
    public static Set<String> canonicalCodesForRank(int rank) {
        return switch (rank) {
            case 1 -> Set.of(CODE_RANK1);
            case 2 -> Set.of(CODE_RANK2, "OBSERVED_DEPENDENCY_LOAD_HALT");
            case 3 -> Set.of(CODE_RANK3);
            case 4 -> Set.of(CODE_RANK4);
            case 5 -> Set.of(CODE_RANK5_ANCHOR, CODE_RANK5_RESIDUAL);
            case 6 -> Set.of(CODE_RANK6);
            case 7 -> Set.of(CODE_RANK7);
            default -> throw new IllegalArgumentException("unknown rank: " + rank);
        };
    }

    /** True when {@code gateCode} is a canonical failure code for {@code rank}. */
    public static boolean isCanonicalFailureCode(int rank, String gateCode) {
        return gateCode != null && canonicalCodesForRank(rank).contains(gateCode);
    }

    /** Canonical failure code per rank (rank 5 defaults to the anchor code). */
    public static String codeForRank(int rank) {
        return switch (rank) {
            case 1 -> CODE_RANK1;
            case 2 -> CODE_RANK2;
            case 3 -> CODE_RANK3;
            case 4 -> CODE_RANK4;
            case 5 -> CODE_RANK5_ANCHOR;
            case 6 -> CODE_RANK6;
            case 7 -> CODE_RANK7;
            default -> throw new IllegalArgumentException("unknown rank: " + rank);
        };
    }

    // --------------------------------------------------------------- adapters

    /** Rank 2 adapter over the compat Vault classifier outcome. */
    public static Gate rank2VaultGate(Supplier<VaultEconomyGate.Observation> observation) {
        Objects.requireNonNull(observation, "observation");
        return new SimpleGate(2, () -> {
            VaultEconomyGate.Observation obs = observation.get();
            if (obs == VaultEconomyGate.Observation.VAULT_READY) {
                return GateOutcome.pass("vault-ready");
            }
            String code = VaultEconomyGate.innerGateCode(obs);
            // OBSERVED_DEPENDENCY_LOAD_HALT keeps its own observed code and is
            // never counted as a rank-2 pass or a plain rank-2 missing.
            return GateOutcome.fail(code == null ? CODE_RANK2 : code, "vault-observation=" + obs);
        });
    }

    /** Rank 5 adapter over the startup classification report. */
    public static Gate rank5ClassificationGate(
            Supplier<StartupClassificationReport> reportSupplier) {
        Objects.requireNonNull(reportSupplier, "reportSupplier");
        return new SimpleGate(5, () -> {
            StartupClassificationReport report = reportSupplier.get();
            if (report == null) {
                return GateOutcome.fail(CODE_RANK5_ANCHOR, "classification-report-missing");
            }
            if (report.isNormalStart()) {
                return GateOutcome.pass("NORMAL_START");
            }
            String code = report.primaryHaltCode() == HaltCode.RESIDUAL_UNFINISHED
                    ? CODE_RANK5_RESIDUAL
                    : CODE_RANK5_ANCHOR;
            List<String> reasons = new ArrayList<>();
            reasons.add(report.primaryHaltCode().haltCode());
            reasons.addAll(report.observedReasons());
            return GateOutcome.fail(code, reasons);
        });
    }

    /** Rank 7 adapter over the upstream drain attestation verifier. */
    public static Gate rank7UpstreamDrainGate(
            Supplier<UpstreamDrainAttestationVerifier.VerificationResult> resultSupplier) {
        Objects.requireNonNull(resultSupplier, "resultSupplier");
        return new SimpleGate(7, () -> {
            var result = resultSupplier.get();
            if (result == null) {
                return GateOutcome.fail(CODE_RANK7, "attestation-result-missing");
            }
            return result.passed()
                    ? GateOutcome.pass("upstream-drained")
                    : GateOutcome.fail(CODE_RANK7, result.problems());
        });
    }
}
