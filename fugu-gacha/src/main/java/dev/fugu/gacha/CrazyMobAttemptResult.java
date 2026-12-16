package dev.fugu.gacha;

import java.util.List;
import java.util.Objects;

/**
 * Integrated one-kill result for the CRAZY_MOB pity path (design contract 5.2). The mob bridge
 * calls {@code FuguGachaPlugin.resolveCrazyMobTicketAttempt} exactly once per eligible kill; the
 * natural {@code ticketChance} roll, miss increment, pity firing and delivery entitlement are
 * completed inside FuguGacha (Lane A1).
 */
public record CrazyMobAttemptResult(
        Outcome outcome,
        List<String> naturalTicketRarities,
        boolean pityTriggered,
        int missStreakAfter,
        String dedupKey) {

    public enum Outcome {
        NATURAL_HIT,
        PITY_HIT,
        MISS,
        DUPLICATE_IGNORED,
        UNAVAILABLE,
        INELIGIBLE
    }

    public CrazyMobAttemptResult {
        Objects.requireNonNull(outcome, "outcome");
        naturalTicketRarities =
                naturalTicketRarities == null ? List.of() : List.copyOf(naturalTicketRarities);
        dedupKey = dedupKey == null ? "" : dedupKey;
        if (pityTriggered && outcome != Outcome.PITY_HIT) {
            throw new IllegalArgumentException("pityTriggered requires PITY_HIT outcome");
        }
    }

    public static String dedupKeyFor(java.util.UUID mobUuid) {
        return mobUuid == null ? "" : "crazy:" + mobUuid;
    }

    public static CrazyMobAttemptResult naturalHit(
            java.util.UUID mobUuid, List<String> rarities, int missStreakAfter) {
        Objects.requireNonNull(rarities, "rarities");
        if (rarities.isEmpty()) {
            throw new IllegalArgumentException("NATURAL_HIT requires at least one rarity");
        }
        return new CrazyMobAttemptResult(
                Outcome.NATURAL_HIT, rarities, false, Math.max(0, missStreakAfter),
                dedupKeyFor(mobUuid));
    }

    public static CrazyMobAttemptResult pityHit(java.util.UUID mobUuid, String rarity) {
        return new CrazyMobAttemptResult(
                Outcome.PITY_HIT,
                rarity == null || rarity.isBlank() ? List.of() : List.of(rarity),
                true,
                0,
                dedupKeyFor(mobUuid));
    }

    public static CrazyMobAttemptResult miss(java.util.UUID mobUuid, int missStreakAfter) {
        return new CrazyMobAttemptResult(
                Outcome.MISS, List.of(), false, Math.max(0, missStreakAfter), dedupKeyFor(mobUuid));
    }

    public static CrazyMobAttemptResult duplicate(java.util.UUID mobUuid) {
        return new CrazyMobAttemptResult(
                Outcome.DUPLICATE_IGNORED, List.of(), false, -1, dedupKeyFor(mobUuid));
    }

    /** FuguGacha absent, ledger unavailable, or an old build without the hook (LinkageError). */
    public static CrazyMobAttemptResult unavailable() {
        return new CrazyMobAttemptResult(Outcome.UNAVAILABLE, List.of(), false, -1, "");
    }

    public static CrazyMobAttemptResult unavailable(java.util.UUID mobUuid) {
        return new CrazyMobAttemptResult(
                Outcome.UNAVAILABLE, List.of(), false, -1, dedupKeyFor(mobUuid));
    }

    public static CrazyMobAttemptResult ineligible(java.util.UUID mobUuid) {
        return new CrazyMobAttemptResult(
                Outcome.INELIGIBLE, List.of(), false, -1, dedupKeyFor(mobUuid));
    }

    public boolean isUnavailable() {
        return outcome == Outcome.UNAVAILABLE;
    }

    public boolean isDuplicateIgnored() {
        return outcome == Outcome.DUPLICATE_IGNORED;
    }

    /** Tickets granted by this attempt (natural hits plus a pity ticket when fired). */
    public int grantedCount() {
        return switch (outcome) {
            case NATURAL_HIT -> naturalTicketRarities.size();
            case PITY_HIT -> Math.max(1, naturalTicketRarities.size());
            default -> 0;
        };
    }
}
