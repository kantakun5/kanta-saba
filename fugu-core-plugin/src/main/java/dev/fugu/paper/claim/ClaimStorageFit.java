package dev.fugu.paper.claim;

import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** Pure storage slot capacity check shared by FuguCorePlugin.canFitInStorage and unit tests. */
public final class ClaimStorageFit {
    private ClaimStorageFit() {}

    public static <T> boolean canFit(
            T[] storage,
            T gift,
            Predicate<T> isEmpty,
            BiPredicate<T, T> isSimilar,
            ToIntFunction<T> amountFn,
            ToIntFunction<T> maxStackFn) {
        if (storage == null || gift == null || isEmpty.test(gift)) {
            return false;
        }
        int remaining = amountFn.applyAsInt(gift);
        if (remaining <= 0) {
            return false;
        }
        int maxStack = Math.max(1, maxStackFn.applyAsInt(gift));
        for (T slot : storage) {
            if (slot == null || isEmpty.test(slot)) {
                remaining -= maxStack;
            } else if (isSimilar.test(slot, gift)) {
                int slotSpace = Math.max(0, maxStack - amountFn.applyAsInt(slot));
                remaining -= slotSpace;
            }
            if (remaining <= 0) {
                return true;
            }
        }
        return false;
    }
}
