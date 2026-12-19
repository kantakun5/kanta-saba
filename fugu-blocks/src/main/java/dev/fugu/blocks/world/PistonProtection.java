package dev.fugu.blocks.world;

import dev.fugu.contracts.blocks.BlockBlastTier;
import dev.fugu.contracts.blocks.BlockPistonPolicy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Pure protection decisions for unmanned piston movement and natural physics (B-233b design
 * 2.4, APR-23/25). The Paper lane feeds these predicates with facts read from the immutable
 * snapshot/DB and applies the verdicts to the live events; no Bukkit types appear here.
 *
 * <p>Unmanned permission is strictly limited to proven-{@code MOVABLE} piston moves backed by
 * the one legitimate self-reservation. {@code BREAK_ON_PUSH} (and {@code IMMOVABLE}) cells,
 * unloaded/quarantined cells, pulse-owned cells and cells with another attempt's unfinished
 * intent are always protected. Explosions and other natural physics protect every custom or
 * unknown/unloaded cell regardless of blast tier, cancelling the whole event when partial
 * protection is impossible.
 */
public final class PistonProtection {
    private PistonProtection() {}

    /** Facts about one cell a piston (or natural physics) would affect. */
    public record CellFact(
            WorldCell cell,
            BlockPistonPolicy pistonPolicy,
            boolean loaded,
            boolean quarantined,
            boolean pulseOwned,
            boolean otherUnfinishedIntent,
            BlockBlastTier blastTier) {

        public CellFact {
            Objects.requireNonNull(cell, "cell");
            // pistonPolicy/blastTier are null for vanilla/unknown cells.
        }

        /**
         * Convenience for pure-decision tests only: asserts loaded / unquarantined /
         * not-pulse-owned / no-other-intent. The authority must NOT use this blind
         * factory for a real move source — it must fold the live pulse-ownership and
         * unfinished-intent facts in via {@link #customChecked} (P-2 #2), otherwise a
         * {@code POWERED} {@code MOVABLE} source would wrongly pass the begin check.
         */
        public static CellFact custom(WorldCell cell, BlockPistonPolicy policy) {
            Objects.requireNonNull(cell, "cell");
            Objects.requireNonNull(policy, "policy");
            return new CellFact(cell, policy, true, false, false, false, null);
        }

        /** Fully fact-checked custom-cell factory (pulse ownership + other intents included). */
        public static CellFact customChecked(
                WorldCell cell, BlockPistonPolicy policy, boolean loaded, boolean quarantined,
                boolean pulseOwned, boolean otherUnfinishedIntent) {
            Objects.requireNonNull(cell, "cell");
            Objects.requireNonNull(policy, "policy");
            return new CellFact(cell, policy, loaded, quarantined, pulseOwned, otherUnfinishedIntent, null);
        }

        public boolean isCustom() {
            return pistonPolicy != null;
        }

        public boolean blocksPistonMove() {
            return !loaded || quarantined || pulseOwned || otherUnfinishedIntent;
        }
    }

    public enum PistonDecision {
        /** Proven MOVABLE move with the legitimate self-reservation: consume it exactly once. */
        ALLOW_MOVE,
        /** Cancel the piston event as a whole; the custom cells stay protected. */
        PROTECT_CANCEL
    }

    /**
     * First-check decision (before any reservation exists): every involved cell must be a
     * loaded, unquarantined, non-pulse, unfinished-intent-free {@code MOVABLE} custom cell —
     * or a plain vanilla cell (policy {@code null} with {@code loaded=true}).
     */
    public static PistonDecision evaluatePistonBegin(List<CellFact> involvedCells) {
        Objects.requireNonNull(involvedCells, "involvedCells");
        for (CellFact fact : involvedCells) {
            if (fact.blocksPistonMove()) {
                return PistonDecision.PROTECT_CANCEL;
            }
            if (fact.pistonPolicy() != null && fact.pistonPolicy() != BlockPistonPolicy.MOVABLE) {
                // IMMOVABLE and BREAK_ON_PUSH are both protected in Wave 2 unmanned moves.
                return PistonDecision.PROTECT_CANCEL;
            }
        }
        return PistonDecision.ALLOW_MOVE;
    }

    /**
     * Continuation-entry decision: the begin checks must pass <em>and</em> the event must hold
     * exactly one legitimate self-reservation (same device, direction and {@code piston_exec_gen},
     * unexpired — all pre-verified by the caller and folded into {@code ownReservationCount}/
     * {@code ownReservationMatches}). Zero or multiple matching reservations never consume.
     */
    public static PistonDecision evaluatePistonContinue(
            List<CellFact> involvedCells, int ownReservationCount, boolean ownReservationMatches) {
        if (evaluatePistonBegin(involvedCells) != PistonDecision.ALLOW_MOVE) {
            return PistonDecision.PROTECT_CANCEL;
        }
        if (ownReservationCount != 1 || !ownReservationMatches) {
            return PistonDecision.PROTECT_CANCEL;
        }
        return PistonDecision.ALLOW_MOVE;
    }

    /** One affected cell of an explosion/natural-physics event. */
    public record NaturalCellFact(
            WorldCell cell,
            boolean customCell,
            boolean unknownOrUnloaded,
            boolean removableFromBlockList) {

        public NaturalCellFact {
            Objects.requireNonNull(cell, "cell");
        }

        /** True when this cell must be shielded from the event's block list. */
        public boolean needsProtection() {
            return customCell || unknownOrUnloaded;
        }
    }

    public enum NaturalDecisionKind {
        /** Every protected cell can be removed from the event list (or cancelled cell-wise). */
        PROTECT_CELLS,
        /** Partial protection is impossible: cancel the whole event. */
        CANCEL_WHOLE_EVENT
    }

    public record NaturalDecision(NaturalDecisionKind kind, List<WorldCell> protectedCells) {

        public NaturalDecision {
            Objects.requireNonNull(kind, "kind");
            protectedCells = List.copyOf(protectedCells);
        }

        public boolean cancelsWholeEvent() {
            return kind == NaturalDecisionKind.CANCEL_WHOLE_EVENT;
        }
    }

    /**
     * Explosion/natural-physics verdict (APR-23): blast tier is irrelevant — even
     * {@code BLAST_PROOF} custom cells are removed. If any protected cell cannot be removed
     * from the event's block list, the whole event is cancelled instead of partially applied.
     */
    public static NaturalDecision evaluateNaturalPhysics(List<NaturalCellFact> affectedCells) {
        Objects.requireNonNull(affectedCells, "affectedCells");
        List<WorldCell> protectedCells = new ArrayList<>();
        boolean partialImpossible = false;
        for (NaturalCellFact fact : affectedCells) {
            if (!fact.needsProtection()) {
                continue;
            }
            protectedCells.add(fact.cell());
            if (!fact.removableFromBlockList()) {
                partialImpossible = true;
            }
        }
        NaturalDecisionKind kind = partialImpossible
                ? NaturalDecisionKind.CANCEL_WHOLE_EVENT
                : NaturalDecisionKind.PROTECT_CELLS;
        return new NaturalDecision(kind, protectedCells);
    }
}
