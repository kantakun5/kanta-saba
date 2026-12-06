package dev.fugu.companion.client.enchant;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure-Java planner that resolves Fugu true-level enchantment PDC overrides against visible
 * vanilla tooltip entries without duplicating server-generated Bridge lore.
 */
public final class EnchantTooltipPlanner {
    private static final String FUGU_NAMESPACE_PREFIX = EnchantBridgeContract.PDC_NAMESPACE + ":";

    private EnchantTooltipPlanner() {}

    public record LinePatch(
            String enchantKey, int trueLevel, String displayNameJa, boolean curse) {
        public LinePatch {
            enchantKey = enchantKey == null ? "" : enchantKey;
            displayNameJa = displayNameJa == null ? "" : displayNameJa;
        }
    }

    public record Plan(Map<String, LinePatch> replacements, List<LinePatch> extras) {
        public static final Plan EMPTY = new Plan(Map.of(), List.of());

        public Plan {
            replacements =
                    replacements == null || replacements.isEmpty()
                            ? Map.of()
                            : Collections.unmodifiableMap(new LinkedHashMap<>(replacements));
            extras = extras == null || extras.isEmpty() ? List.of() : List.copyOf(extras);
        }

        public boolean isEmpty() {
            return replacements.isEmpty() && extras.isEmpty();
        }
    }

    public static Plan plan(
            Map<String, Integer> visibleVanillaEnchants,
            Map<String, Integer> pdcInts,
            Map<String, String> pdcStrings,
            boolean hasBridgeLore,
            boolean showAnyEnchants) {
        if (hasBridgeLore || !showAnyEnchants) {
            return Plan.EMPTY;
        }

        Map<String, Integer> perEnchantTrue = new LinkedHashMap<>();
        Integer legacyLevel = null;
        if (pdcInts != null && !pdcInts.isEmpty()) {
            for (Map.Entry<String, Integer> entry : pdcInts.entrySet()) {
                Integer value = entry.getValue();
                if (value == null || value <= 0) {
                    continue;
                }
                String localKey = stripFuguNamespace(entry.getKey());
                if (localKey == null) {
                    continue;
                }
                if (EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY.equalsIgnoreCase(localKey)) {
                    legacyLevel = legacyLevel == null ? value : Math.max(legacyLevel, value);
                } else {
                    String enchKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(localKey);
                    if (enchKey != null) {
                        perEnchantTrue.merge(enchKey, value, Math::max);
                    }
                }
            }
        }

        String legacyKey = null;
        if (pdcStrings != null && !pdcStrings.isEmpty()) {
            for (Map.Entry<String, String> entry : pdcStrings.entrySet()) {
                String localKey = stripFuguNamespace(entry.getKey());
                if (localKey == null) {
                    continue;
                }
                if (EnchantBridgeContract.LEGACY_TRUE_KEY_KEY.equalsIgnoreCase(localKey)) {
                    String normalized = EnchantBridgeContract.normalizeEnchantKey(entry.getValue());
                    if (normalized != null) {
                        legacyKey = normalized;
                    }
                }
            }
        }

        boolean hasLegacyPair = legacyKey != null && legacyLevel != null && legacyLevel > 0;
        if (perEnchantTrue.isEmpty() && !hasLegacyPair) {
            return Plan.EMPTY;
        }

        Map<String, Integer> normalizedVisible = new LinkedHashMap<>();
        if (visibleVanillaEnchants != null && !visibleVanillaEnchants.isEmpty()) {
            for (Map.Entry<String, Integer> entry : visibleVanillaEnchants.entrySet()) {
                String key = EnchantBridgeContract.normalizeEnchantKey(entry.getKey());
                Integer value = entry.getValue();
                if (key != null && value != null && value > 0) {
                    normalizedVisible.merge(key, value, Math::max);
                }
            }
        }

        Map<String, Integer> effective =
                EnchantBridgeContract.resolveEffectiveEnchants(
                        normalizedVisible, perEnchantTrue, legacyKey, legacyLevel);
        if (effective.isEmpty()) {
            return Plan.EMPTY;
        }

        Map<String, LinePatch> replacements = new LinkedHashMap<>();
        List<LinePatch> extras = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : effective.entrySet()) {
            String key = entry.getKey();
            int trueLv = entry.getValue();
            Integer visibleLv = normalizedVisible.get(key);
            LinePatch patch =
                    new LinePatch(
                            key,
                            trueLv,
                            EnchantBridgeContract.formatDisplayNameJa(key),
                            EnchantBridgeContract.isCurseKey(key));
            if (visibleLv != null) {
                if (trueLv > visibleLv) {
                    replacements.put(key, patch);
                }
            } else {
                extras.add(patch);
            }
        }
        if (replacements.isEmpty() && extras.isEmpty()) {
            return Plan.EMPTY;
        }
        return new Plan(replacements, extras);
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
}
