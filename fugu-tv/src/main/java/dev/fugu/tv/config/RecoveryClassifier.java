package dev.fugu.tv.config;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Strict three-set partition of every state of the operation tables:
 * U_old (old-boot unclassified in-flight), I_classified (classified isolated),
 * T_clean (normal terminal). General JAR covers 2 tables; verify JAR adds funding.
 */
public final class RecoveryClassifier {

    public enum Classification { U_OLD, I_CLASSIFIED, T_CLEAN, LIVE_IN_FLIGHT, UNKNOWN }

    public record TableCounts(String table, int uOld, int iClassified, int tClean) {
        public int total() { return uOld + iClassified + tClean; }
    }

    /** Target row state after startup reclassification of one old-boot row. */
    public record Reclass(String targetState, String attemptState, String conflictDetail, boolean isolateInstallation) {}

    public static final String TABLE_FURNITURE = "tv_furniture_ops";
    public static final String TABLE_ORDERS = "tv_orders";
    public static final String TABLE_FUNDING = "tv_verify_funding_ops";

    private static final Set<String> FURNITURE_U = Set.of(
            "RESERVED", "CONSUME_INTENT", "CONSUME_CONFIRMED", "ACTIVATED",
            "INTENT_RECORDED", "WORLD_UPDATED", "DELIVERY_SUBMITTED");
    private static final Set<String> FURNITURE_I = Set.of(
            "CONSUME_UNCONFIRMED", "DELIVERY_NOT_SENT_ISOLATED", "DELIVERY_PENDING_ISOLATED",
            "CONFLICT_ISOLATED", "CONFLICT_TERMINAL_RECONCILE_REQUIRED");
    private static final Set<String> FURNITURE_T = Set.of("COMPLETED", "ROLLED_BACK");

    private static final Set<String> ORDERS_U = Set.of(
            "CHARGE_NOT_SUBMITTED", "CHARGE_SUBMITTED", "CHARGED_DELIVERY_PENDING",
            "DELIVERY_SUBMITTED", "REFUND_SUBMITTED");
    private static final Set<String> ORDERS_I = Set.of(
            "CHARGE_INDETERMINATE_ISOLATED", "MAIL_NOT_SENT_ISOLATED", "MAIL_PENDING_ISOLATED",
            "CONFLICT_ISOLATED", "CONFLICT_TERMINAL_RECONCILE_REQUIRED");
    private static final Set<String> ORDERS_T = Set.of("DELIVERED", "REJECTED", "REFUNDED");

    private static final Set<String> FUNDING_U = Set.of("FUND_NOT_SUBMITTED", "FUND_SUBMITTED");
    private static final Set<String> FUNDING_I = Set.of("FUND_INDETERMINATE", "CONFLICT_TERMINAL_RECONCILE_REQUIRED");
    private static final Set<String> FUNDING_T = Set.of("FUND_COMMITTED", "FUND_FAILED", "FUND_CANCELLED");

    private RecoveryClassifier() {}

    public static Set<String> uOldStates(String table) {
        return switch (table) {
            case TABLE_FURNITURE -> FURNITURE_U;
            case TABLE_ORDERS -> ORDERS_U;
            case TABLE_FUNDING -> FUNDING_U;
            default -> Set.of();
        };
    }

    public static Set<String> iClassifiedStates(String table) {
        return switch (table) {
            case TABLE_FURNITURE -> FURNITURE_I;
            case TABLE_ORDERS -> ORDERS_I;
            case TABLE_FUNDING -> FUNDING_I;
            default -> Set.of();
        };
    }

    public static Set<String> tCleanStates(String table) {
        return switch (table) {
            case TABLE_FURNITURE -> FURNITURE_T;
            case TABLE_ORDERS -> ORDERS_T;
            case TABLE_FUNDING -> FUNDING_T;
            default -> Set.of();
        };
    }

    public static List<String> targetTables(boolean verifyCompiled) {
        return verifyCompiled
                ? List.of(TABLE_FURNITURE, TABLE_ORDERS, TABLE_FUNDING)
                : List.of(TABLE_FURNITURE, TABLE_ORDERS);
    }

    public static Classification classify(String table, String state, String processBootId, String currentBootId) {
        if (state == null) {
            return Classification.UNKNOWN;
        }
        if (iClassifiedStates(table).contains(state)) {
            return Classification.I_CLASSIFIED;
        }
        if (tCleanStates(table).contains(state)) {
            return Classification.T_CLEAN;
        }
        if (uOldStates(table).contains(state)) {
            boolean old = processBootId == null || currentBootId == null || !processBootId.equals(currentBootId);
            return old ? Classification.U_OLD : Classification.LIVE_IN_FLIGHT;
        }
        return Classification.UNKNOWN;
    }

    /** READY_NORMAL condition: U_old==0 and RUNNING and not emergency. I_classified may remain. */
    public static boolean readyNormalEligible(List<TableCounts> counts, LifecycleState lifecycle, boolean emergency) {
        return counts.stream().mapToInt(TableCounts::uOld).sum() == 0
                && lifecycle == LifecycleState.RUNNING
                && !emergency;
    }

    /** restart-check (read-only) pass condition: U_old==0 and I_classified==0 over all target tables. */
    public static boolean restartCheckPass(List<TableCounts> counts) {
        return counts.stream().mapToInt(TableCounts::uOld).sum() == 0
                && counts.stream().mapToInt(TableCounts::iClassified).sum() == 0;
    }

    /**
     * RESERVED safe release requires ALL positive evidence: other unconfirmed/isolated = 0
     * (excluding self op_id), installation absent, .dat readable, phase evidence ok.
     */
    public static boolean reservedPositiveEvidenceOk(boolean otherUnconfirmedZero, boolean installationAbsent,
            boolean datReadable, boolean phaseEvidenceOk) {
        return otherUnconfirmedZero && installationAbsent && datReadable && phaseEvidenceOk;
    }

    public static Reclass furnitureReclass(String state, boolean reservedEvidenceOk) {
        if (state == null) {
            return new Reclass("CONFLICT_ISOLATED", null, "UNKNOWN_STATE", true);
        }
        return switch (state) {
            case "RESERVED" -> reservedEvidenceOk
                    ? new Reclass("ROLLED_BACK", null, null, false)
                    : new Reclass("CONSUME_UNCONFIRMED", null, null, false);
            case "CONSUME_INTENT" -> new Reclass("CONSUME_UNCONFIRMED", null, null, false);
            case "CONSUME_CONFIRMED" -> new Reclass("CONFLICT_ISOLATED", null, "CRASH_AFTER_CONSUME_CONFIRMED", false);
            case "ACTIVATED" -> new Reclass("CONFLICT_ISOLATED", null, "CRASH_AFTER_ACTIVATED", true);
            case "INTENT_RECORDED", "WORLD_UPDATED" -> new Reclass("DELIVERY_NOT_SENT_ISOLATED", "NONE", null, true);
            case "DELIVERY_SUBMITTED" -> new Reclass("DELIVERY_PENDING_ISOLATED", "INDETERMINATE_EVER", null, true);
            default -> new Reclass("CONFLICT_ISOLATED", null, "UNEXPECTED_RECLASS:" + state, true);
        };
    }

    public static Reclass orderReclass(String state) {
        if (state == null) {
            return new Reclass("CONFLICT_ISOLATED", null, "UNKNOWN_STATE", false);
        }
        return switch (state) {
            case "CHARGE_NOT_SUBMITTED" -> new Reclass("REJECTED", "NONE", null, false);
            case "CHARGE_SUBMITTED" -> new Reclass("CHARGE_INDETERMINATE_ISOLATED", "INDETERMINATE_EVER", null, false);
            case "CHARGED_DELIVERY_PENDING" -> new Reclass("MAIL_NOT_SENT_ISOLATED", "NONE", null, false);
            case "DELIVERY_SUBMITTED" -> new Reclass("MAIL_PENDING_ISOLATED", "INDETERMINATE_EVER", null, false);
            case "REFUND_SUBMITTED" -> new Reclass("CONFLICT_ISOLATED", "INDETERMINATE_EVER",
                    "CRASH_AFTER_REFUND_SUBMITTED", false);
            default -> new Reclass("CONFLICT_ISOLATED", null, "UNEXPECTED_RECLASS:" + state, false);
        };
    }

    public static Reclass fundingReclass(String state) {
        if (state == null) {
            return new Reclass("CONFLICT_TERMINAL_RECONCILE_REQUIRED", null, "UNKNOWN_STATE", false);
        }
        return switch (state) {
            case "FUND_NOT_SUBMITTED" -> new Reclass("FUND_CANCELLED", "NONE", null, false);
            case "FUND_SUBMITTED" -> new Reclass("FUND_INDETERMINATE", "INDETERMINATE_EVER", null, false);
            default -> new Reclass("FUND_INDETERMINATE", "INDETERMINATE_EVER", "UNEXPECTED_RECLASS:" + state, false);
        };
    }

    /** Fence A: any I_classified or U_old row for owner/actor in tv_furniture_ops. */
    public static boolean hasFenceStates(Map<String, Integer> countsByState) {
        int n = 0;
        for (String s : FURNITURE_I) {
            n += countsByState.getOrDefault(s, 0);
        }
        for (String s : FURNITURE_U) {
            n += countsByState.getOrDefault(s, 0);
        }
        return n > 0;
    }
}
