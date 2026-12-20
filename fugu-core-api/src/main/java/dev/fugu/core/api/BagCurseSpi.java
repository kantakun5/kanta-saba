package dev.fugu.core.api;

import java.util.UUID;

/** Curse inspection & cleanup SPI registered in Bukkit ServicesManager by FuguBags. */
public interface BagCurseSpi {
    /** Max effective VANISHING_CURSE level (vanilla/stored/PDC) among items inside bagId, or 0. */
    int maxVanishingLevelInBag(UUID bagId);

    /** True if bagId contains any item with VANISHING_CURSE (vanilla/stored/PDC). */
    boolean bagHasVanishingContents(UUID bagId);

    /** Removes all items with VANISHING_CURSE from bagId; returns number of slots cleared. */
    int stripVanishingItemsInBag(UUID bagId);

    /** Closes any open view and permanently deletes/retires bagId from bags storage. */
    boolean deleteBagInstance(UUID bagId);

    /**
     * B-271 §8.2 typed outcome for the curse operations above. {@code CONFIRMED} means the ledger
     * effect durably applied; {@code NOT_APPLIED} means provably nothing ran / nothing needed
     * stripping; {@code UNKNOWN} means the effect may or may not have applied (held for
     * reconciliation, never success); {@code UNSUPPORTED} means this implementation provides no
     * typed curse operation at all. Callers must act only on {@code CONFIRMED} (plus {@code
     * NOT_APPLIED} where "nothing to do" is the safe outcome) and must never read {@code null}/0
     * legacy returns as confirmation.
     */
    enum CurseOpResult {
        CONFIRMED,
        NOT_APPLIED,
        UNKNOWN,
        UNSUPPORTED
    }

    /**
     * B-271 §8.2: version of the typed curse contract. {@code 0} is the legacy boolean/int
     * contract only (the {@code try*} defaults map it conservatively); a version {@code >= 1}
     * implementation overrides the {@code try*} methods with an authoritative distinction.
     */
    default int curseOpVersion() {
        return 0;
    }

    /**
     * Typed delete. The legacy default maps {@code true} to {@code CONFIRMED} (the existing
     * confirmed-only contract) and every {@code false}/failure to {@code UNKNOWN}: a legacy
     * {@code false} cannot distinguish blocked, absent, denied, or unknown-after-effect.
     */
    default CurseOpResult tryDeleteBagInstance(UUID bagId) {
        if (bagId == null) {
            return CurseOpResult.NOT_APPLIED;
        }
        try {
            return deleteBagInstance(bagId) ? CurseOpResult.CONFIRMED : CurseOpResult.UNKNOWN;
        } catch (RuntimeException | LinkageError ignored) {
            return CurseOpResult.UNKNOWN;
        }
    }

    /**
     * Typed strip. A positive legacy count is {@code CONFIRMED} (the existing confirmed-only
     * count contract). Zero is never confirmation on its own: with vanishing contents present it
     * is {@code UNKNOWN}; only a pre-check showing nothing to strip maps to {@code NOT_APPLIED}.
     * Version {@code >= 1} implementations should override with their authoritative outcome.
     */
    default CurseOpResult tryStripVanishingItemsInBag(UUID bagId) {
        if (bagId == null) {
            return CurseOpResult.NOT_APPLIED;
        }
        try {
            boolean hadVanishing = bagHasVanishingContents(bagId);
            int cleared = stripVanishingItemsInBag(bagId);
            if (cleared > 0) {
                return CurseOpResult.CONFIRMED;
            }
            return hadVanishing ? CurseOpResult.UNKNOWN : CurseOpResult.NOT_APPLIED;
        } catch (RuntimeException | LinkageError ignored) {
            return CurseOpResult.UNKNOWN;
        }
    }
}
