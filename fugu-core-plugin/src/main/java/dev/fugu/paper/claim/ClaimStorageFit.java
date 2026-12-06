package dev.fugu.paper.claim;

import java.util.Arrays;
import java.util.List;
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

    public static <T> boolean canFitAll(
            T[] storage,
            List<T> gifts,
            Predicate<T> isEmpty,
            BiPredicate<T, T> isSimilar,
            ToIntFunction<T> amountFn,
            ToIntFunction<T> maxStackFn) {
        if (storage == null || gifts == null || gifts.isEmpty()) {
            return false;
        }
        T[] simItems = Arrays.copyOf(storage, storage.length);
        int[] simAmounts = new int[storage.length];
        for (int i = 0; i < storage.length; i++) {
            T slot = storage[i];
            simAmounts[i] = (slot == null || isEmpty.test(slot)) ? 0 : Math.max(0, amountFn.applyAsInt(slot));
        }
        for (T gift : gifts) {
            if (gift == null || isEmpty.test(gift)) {
                return false;
            }
            int remaining = amountFn.applyAsInt(gift);
            if (remaining <= 0) {
                return false;
            }
            int maxStack = Math.max(1, maxStackFn.applyAsInt(gift));
            for (int i = 0; i < simItems.length && remaining > 0; i++) {
                T slot = simItems[i];
                if (slot != null && !isEmpty.test(slot) && isSimilar.test(slot, gift)) {
                    int space = Math.max(0, maxStack - simAmounts[i]);
                    int used = Math.min(remaining, space);
                    simAmounts[i] += used;
                    remaining -= used;
                }
            }
            for (int i = 0; i < simItems.length && remaining > 0; i++) {
                T slot = simItems[i];
                if (slot == null || isEmpty.test(slot)) {
                    int used = Math.min(remaining, maxStack);
                    simItems[i] = gift;
                    simAmounts[i] = used;
                    remaining -= used;
                }
            }
            if (remaining > 0) {
                return false;
            }
        }
        return true;
    }
}
