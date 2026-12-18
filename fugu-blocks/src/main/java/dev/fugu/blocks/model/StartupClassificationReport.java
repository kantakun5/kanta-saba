package dev.fugu.blocks.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Three-frame startup classification report (B-233b design 2.2.1):
 * {@code primaryHaltCode} (single representative code in fixed priority order),
 * {@code observedReasons} (independently observed facts, including coexisting
 * candidates), and {@code unobservableChecks} (later checks that could not run because
 * an earlier prerequisite failed — never reported as confirmed-clean).
 * {@code unresolvedReconciliation} carries the Step-3/4 items needing separate
 * maintenance reconciliation (design 3.5).
 *
 * <p>Invariants: {@code NORMAL_START} requires all three lists empty; any halt code
 * requires its own code string to be present in {@code observedReasons}. Lists are
 * de-duplicated (order preserved) and defensively copied.
 */
public record StartupClassificationReport(
        HaltCode primaryHaltCode,
        List<String> observedReasons,
        List<String> unobservableChecks,
        List<String> unresolvedReconciliation) {

    public enum StartupAction {
        PROCEED_TO_WRITER_PROMOTION,
        HALT_AND_INSPECT_READONLY
    }

    public StartupClassificationReport {
        Objects.requireNonNull(primaryHaltCode, "primaryHaltCode");
        observedReasons = dedupeChecked(observedReasons, "observedReasons");
        unobservableChecks = dedupeChecked(unobservableChecks, "unobservableChecks");
        unresolvedReconciliation = dedupeChecked(unresolvedReconciliation, "unresolvedReconciliation");
        if (primaryHaltCode.isNormalStart()) {
            if (!observedReasons.isEmpty() || !unobservableChecks.isEmpty() || !unresolvedReconciliation.isEmpty()) {
                throw new IllegalArgumentException(
                        "NORMAL_START requires observed/unobservable/unresolved lists to be empty");
            }
        } else if (!observedReasons.contains(primaryHaltCode.haltCode())) {
            throw new IllegalArgumentException(
                    "observedReasons must contain the primary halt code " + primaryHaltCode.haltCode());
        }
    }

    public static StartupClassificationReport normalStart() {
        return new StartupClassificationReport(HaltCode.NORMAL_START, List.of(), List.of(), List.of());
    }

    public static StartupClassificationReport halt(
            HaltCode primaryHaltCode, List<String> observedReasons, List<String> unobservableChecks) {
        return new StartupClassificationReport(
                primaryHaltCode, observedReasons, unobservableChecks, List.of());
    }

    public static StartupClassificationReport halt(
            HaltCode primaryHaltCode, List<String> observedReasons,
            List<String> unobservableChecks, List<String> unresolvedReconciliation) {
        return new StartupClassificationReport(
                primaryHaltCode, observedReasons, unobservableChecks, unresolvedReconciliation);
    }

    public boolean isNormalStart() {
        return primaryHaltCode.isNormalStart();
    }

    /** NORMAL_START may promote to the writer connection; every halt stays read-only. */
    public StartupAction action() {
        return isNormalStart() ? StartupAction.PROCEED_TO_WRITER_PROMOTION
                : StartupAction.HALT_AND_INSPECT_READONLY;
    }

    public boolean isHaltAndInspectReadonly() {
        return action() == StartupAction.HALT_AND_INSPECT_READONLY;
    }

    public String innerGateCode() {
        return primaryHaltCode.innerGateCode();
    }

    public String outerGateCode() {
        return primaryHaltCode.outerGateCode();
    }

    private static List<String> dedupeChecked(List<String> values, String field) {
        if (values == null) {
            throw new IllegalArgumentException(field + " must not be null");
        }
        LinkedHashSet<String> deduped = new LinkedHashSet<>();
        for (String value : values) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(field + " must not contain blank entries");
            }
            deduped.add(value);
        }
        return List.copyOf(new ArrayList<>(deduped));
    }
}
