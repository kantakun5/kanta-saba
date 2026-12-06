package dev.fugu.companion.fabric.client;

import dev.fugu.companion.client.enchant.EnchantTooltipPlanner;
import dev.fugu.companion.client.enchant.EnchantTooltipPlanner.Plan;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java helper for {@link EnchantTooltipHandler}: filters hidden {@code TooltipDisplay}
 * enchantment components out of PDC true-level inputs and parses enchantment translation keys
 * without loading Minecraft classes during offline JUnit runs.
 */
final class EnchantTooltipFilter {
    private EnchantTooltipFilter() {}

    static Plan planForTooltip(
            Map<String, Integer> appliedEnchants,
            Map<String, Integer> storedEnchants,
            boolean showApplied,
            boolean showStored,
            boolean isEnchantedBook,
            Map<String, Integer> pdcInts,
            Map<String, String> pdcStrings,
            boolean hasBridgeLore) {
        boolean hasApplied = appliedEnchants != null && !appliedEnchants.isEmpty();
        boolean hasStored = storedEnchants != null && !storedEnchants.isEmpty();

        Map<String, Integer> visibleVanillaEnchants = new LinkedHashMap<>();
        if (showApplied && hasApplied) {
            mergeNormalized(appliedEnchants, visibleVanillaEnchants);
        }
        if (showStored && hasStored) {
            mergeNormalized(storedEnchants, visibleVanillaEnchants);
        }

        boolean showAnyEnchants;
        if (hasStored && !hasApplied) {
            showAnyEnchants = showStored;
        } else if (hasApplied && !hasStored) {
            showAnyEnchants = showApplied;
        } else if (hasApplied && hasStored) {
            showAnyEnchants = showApplied || showStored;
        } else {
            showAnyEnchants = isEnchantedBook ? showStored : showApplied;
        }

        Map<String, Integer> filteredPdcInts = pdcInts;
        Map<String, String> filteredPdcStrings = pdcStrings;
        if (hasApplied && hasStored && showApplied != showStored) {
            Map<String, Integer> hiddenComponent = showApplied ? storedEnchants : appliedEnchants;
            Set<String> hiddenKeys = collectHiddenKeys(hiddenComponent, visibleVanillaEnchants);
            if (!hiddenKeys.isEmpty()) {
                filteredPdcInts = filterHiddenPdcInts(pdcInts, hiddenKeys);
                filteredPdcStrings = filterHiddenPdcStrings(pdcStrings, hiddenKeys);
            }
        }

        return EnchantTooltipPlanner.plan(
                visibleVanillaEnchants,
                filteredPdcInts,
                filteredPdcStrings,
                hasBridgeLore,
                showAnyEnchants);
    }

    private static void mergeNormalized(
            Map<String, Integer> source, Map<String, Integer> target) {
        for (Map.Entry<String, Integer> entry : source.entrySet()) {
            String norm = EnchantBridgeContract.normalizeEnchantKey(entry.getKey());
            Integer value = entry.getValue();
            if (norm != null && value != null && value > 0) {
                target.merge(norm, value, Math::max);
            }
        }
    }

    static Set<String> collectHiddenKeys(
            Map<String, Integer> hiddenComponent, Map<String, Integer> visibleVanillaEnchants) {
        Set<String> hiddenKeys = new LinkedHashSet<>();
        if (hiddenComponent == null || hiddenComponent.isEmpty()) {
            return hiddenKeys;
        }
        for (Map.Entry<String, Integer> entry : hiddenComponent.entrySet()) {
            Integer level = entry.getValue();
            if (level == null || level <= 0) {
                continue;
            }
            String norm = EnchantBridgeContract.normalizeEnchantKey(entry.getKey());
            if (norm != null && !visibleVanillaEnchants.containsKey(norm)) {
                hiddenKeys.add(norm);
            }
        }
        return hiddenKeys;
    }

    static Map<String, Integer> filterHiddenPdcInts(
            Map<String, Integer> pdcInts, Set<String> hiddenKeys) {
        if (pdcInts == null || pdcInts.isEmpty() || hiddenKeys == null || hiddenKeys.isEmpty()) {
            return pdcInts;
        }
        Map<String, Integer> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : pdcInts.entrySet()) {
            String localKey = stripFuguNamespace(entry.getKey());
            if (localKey != null
                    && !EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY.equalsIgnoreCase(localKey)) {
                String enchKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(localKey);
                if (enchKey != null && hiddenKeys.contains(enchKey)) {
                    continue;
                }
            }
            filtered.put(entry.getKey(), entry.getValue());
        }
        return filtered;
    }

    static Map<String, String> filterHiddenPdcStrings(
            Map<String, String> pdcStrings, Set<String> hiddenKeys) {
        if (pdcStrings == null
                || pdcStrings.isEmpty()
                || hiddenKeys == null
                || hiddenKeys.isEmpty()) {
            return pdcStrings;
        }
        Map<String, String> filtered = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : pdcStrings.entrySet()) {
            String localKey = stripFuguNamespace(entry.getKey());
            if (localKey != null
                    && EnchantBridgeContract.LEGACY_TRUE_KEY_KEY.equalsIgnoreCase(localKey)) {
                String legacyKey = EnchantBridgeContract.normalizeEnchantKey(entry.getValue());
                if (legacyKey != null && hiddenKeys.contains(legacyKey)) {
                    continue;
                }
            }
            filtered.put(entry.getKey(), entry.getValue());
        }
        return filtered;
    }

    private static String stripFuguNamespace(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        int colon = trimmed.indexOf(':');
        if (colon >= 0) {
            String ns = trimmed.substring(0, colon).toLowerCase(Locale.ROOT);
            if (!EnchantBridgeContract.PDC_NAMESPACE.equals(ns)) {
                return null;
            }
            trimmed = trimmed.substring(colon + 1).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    static String extractKeyFromTranslationKey(String translationKey) {
        if (translationKey == null || !translationKey.startsWith("enchantment.")) {
            return null;
        }
        String rest = translationKey.substring("enchantment.".length());
        int dot = rest.indexOf('.');
        if (dot <= 0 || dot >= rest.length() - 1) {
            return null;
        }
        String ns = rest.substring(0, dot);
        if ("level".equals(ns)) {
            return null;
        }
        String path = rest.substring(dot + 1);
        return EnchantBridgeContract.normalizeEnchantKey(ns + ":" + path);
    }
}
