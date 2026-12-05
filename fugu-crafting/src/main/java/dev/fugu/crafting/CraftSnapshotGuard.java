package dev.fugu.crafting;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** Pure snapshot comparison and template validation helpers (Bukkit-free for unit tests). */
final class CraftSnapshotGuard {
    static final int VANILLA_ENCHANT_CAP = 255;

    private CraftSnapshotGuard() {}

    record SlotSnap<T>(T sample, int amount) {}

    static boolean isProtectedFromNewStampParts(
            boolean hasGachaPrize,
            Map<String, Integer> perEnchantTrueLevels,
            Integer legacyTrueLevel,
            Map<String, Integer> vanillaAndStoredEnchants) {
        if (hasGachaPrize) {
            return true;
        }
        if (legacyTrueLevel != null && legacyTrueLevel > VANILLA_ENCHANT_CAP) {
            return true;
        }
        if (hasLevelAboveCap(perEnchantTrueLevels) || hasLevelAboveCap(vanillaAndStoredEnchants)) {
            return true;
        }
        return false;
    }

    static boolean shouldStampSlot(
            boolean alreadyHasAffix,
            boolean protectedItem,
            boolean beforeMatchesTypeAndCount,
            boolean sameIgnoringBridgeStatRefresh) {
        if (alreadyHasAffix || protectedItem) {
            return false;
        }
        if (beforeMatchesTypeAndCount && sameIgnoringBridgeStatRefresh) {
            return false;
        }
        return true;
    }

    private static boolean hasLevelAboveCap(Map<String, Integer> levels) {
        if (levels == null || levels.isEmpty()) {
            return false;
        }
        for (Integer lv : levels.values()) {
            if (lv != null && lv > VANILLA_ENCHANT_CAP) {
                return true;
            }
        }
        return false;
    }

    static <T> boolean isUsableTemplate(
            T template, Predicate<T> matchesType, ToIntFunction<T> amountOf) {
        return template != null && matchesType.test(template) && amountOf.applyAsInt(template) > 0;
    }

    static <T> boolean matchesMatrix(
            T[] matrix,
            List<SlotSnap<T>> snapshot,
            Predicate<T> isEmpty,
            ToIntFunction<T> amountOf,
            BiPredicate<T, T> isSimilar) {
        if (matrix == null || snapshot == null || matrix.length != snapshot.size()) {
            return false;
        }
        for (int i = 0; i < matrix.length; i++) {
            SlotSnap<T> snap = snapshot.get(i);
            T cur = matrix[i];
            if (snap == null) {
                return false;
            }
            boolean snapEmpty = snap.sample() == null || snap.amount() <= 0;
            boolean curEmpty = cur == null || isEmpty.test(cur) || amountOf.applyAsInt(cur) <= 0;
            if (snapEmpty) {
                if (!curEmpty) {
                    return false;
                }
                continue;
            }
            if (curEmpty
                    || amountOf.applyAsInt(cur) != snap.amount()
                    || !isSimilar.test(cur, snap.sample())) {
                return false;
            }
        }
        return true;
    }
}
