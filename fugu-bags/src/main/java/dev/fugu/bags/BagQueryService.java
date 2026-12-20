package dev.fugu.bags;

import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.bukkit.inventory.ItemStack;

/** Runtime query used by deathkeep / shop (softdepend). */
public interface BagQueryService {

    /**
     * Outcome of the death-escrow-only Escrow link ({@link #tryLockEscrowForDeathKeep} /
     * {@link #tryUnlockEscrowForDeathKeep}).
     *
     * <ul>
     *   <li>{@link #CONFIRMED} — the lock change and the {@code bags.yml} save were both durably
     *       confirmed (save succeeded <em>and</em> read-back verified) under the shared operation.
     *   <li>{@link #NOT_APPLIED} — provably not applied: the effect never ran (refused before the
     *       first side effect), so the caller may safely treat the bag as unlocked/unlocked.
     *   <li>{@link #UNKNOWN} — the effect may have run but confirmation is missing (save/read-back
     *       or journal failure after the effect). Hold for reconciliation; never re-apply blindly.
     *   <li>{@link #UNSUPPORTED} — this implementation does not provide the death-escrow link
     *       (version {@code 0}); the legacy void methods must not be treated as success instead.
     *   <li>{@link #STALE} — the caller's expected bag load generation is no longer current;
     *       nothing was applied under this call.
     * </ul>
     */
    enum EscrowLinkResult {
        CONFIRMED,
        NOT_APPLIED,
        UNKNOWN,
        UNSUPPORTED,
        STALE
    }

    boolean isBag(ItemStack stack);

    boolean isEmptyBag(ItemStack stack);

    boolean isFilledBag(ItemStack stack);

    String rarityName(ItemStack stack);

    /** New empty instance. Null if rarity is unknown. */
    ItemStack createEmptyBag(String rarity);

    /** Drop the store row after an empty bag is bought back. */
    boolean retireIfEmpty(ItemStack stack);

    UUID instanceId(ItemStack stack);

    /**
     * B-271 §8.2: {@code true} only when the bag ledger accepts new operations right now (load
     * complete, operation journal healthy, no unknown outcome held). Death-escrow callers should
     * prefer the typed {@code try*} link below; this remains for simple pre-checks. The default is
     * fail-closed ({@code false}) so older implementations never look writable by accident.
     */
    default boolean isLedgerWritable() {
        return false;
    }

    /**
     * B-271 Dot改訂 §8.2 (公開API互換): the original void signature is preserved for binary/source
     * compatibility. A void return carries <b>no</b> confirmation — death-escrow flows must not
     * treat calling this method as success; they must use {@link #tryLockEscrowForDeathKeep},
     * which reports CONFIRMED only after the durable save + read-back succeeded.
     */
    void lockEscrow(ItemStack stack);

    /** Legacy void counterpart of {@link #lockEscrow(ItemStack)}; see its no-confirmation note. */
    void unlockEscrow(ItemStack stack);

    /**
     * B-271 Dot改訂 §8.2: version of the death-escrow link contract implemented here. {@code 0}
     * means "not implemented" (the {@code try*} defaults return {@link EscrowLinkResult#UNSUPPORTED}).
     * The current {@code BagService} implements version {@code 1}.
     */
    default int deathKeepLinkVersion() {
        return 0;
    }

    /**
     * B-271 Dot改訂 §8.2: current bag load generation to pass as {@code expectedBagLoadGeneration}
     * to the typed link. {@code -1} when an implementation cannot report it (callers must then
     * treat the link as unsupported/stale rather than guessing).
     */
    default long bagLoadGeneration() {
        return -1L;
    }

    /**
     * Death-escrow-only typed lock: applies the ESCROW lock only when the caller's expected bag
     * load generation is still current and the ledger is writable, journals the operation under
     * the shared operation id together with both ledger generations, and returns {@link
     * EscrowLinkResult#CONFIRMED} only after the atomic {@code bags.yml} save <em>and</em> its
     * read-back verification succeeded. Refusals before any side effect return {@link
     * EscrowLinkResult#NOT_APPLIED}; failures after the effect return {@link
     * EscrowLinkResult#UNKNOWN}; a mismatched expected generation returns {@link
     * EscrowLinkResult#STALE} without applying anything.
     */
    default EscrowLinkResult tryLockEscrowForDeathKeep(
            ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
        return EscrowLinkResult.UNSUPPORTED;
    }

    /** Death-escrow-only typed unlock; same contract as {@link #tryLockEscrowForDeathKeep}. */
    default EscrowLinkResult tryUnlockEscrowForDeathKeep(
            ItemStack stack, String sharedOpId, long expectedBagLoadGeneration, long peerGeneration) {
        return EscrowLinkResult.UNSUPPORTED;
    }

    void closeOpenView(UUID instanceId);

    /** Quote each stored prototype at amount 1, then multiply by virtual count. */
    long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit);

    int usedSlots(ItemStack bag);

    int slotCount(ItemStack bag);

    List<BagInstance.PreviewLine> contentsPreview(ItemStack bag, int maxLines);
}
