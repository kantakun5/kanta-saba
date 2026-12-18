package dev.fugu.life.activity;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Pure classification for explorer rewards (B-245b Slice 3): the
 * allow-listed world check (fail-closed on empty), natural loot-table and
 * container identification, and suspicious-block brushing transitions.
 * Material names are normalised with trim + upper case before lookup.
 */
public final class LifeExplorerRules {

    private LifeExplorerRules() {
    }

    private static String normalize(String value) {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    /** Whether {@code worldUuid} is allow-listed; {@code null}/empty never is. */
    public static boolean isAllowedWorld(UUID worldUuid, Set<UUID> allowedWorlds) {
        return worldUuid != null && allowedWorlds != null && !allowedWorlds.isEmpty()
                && allowedWorlds.contains(worldUuid);
    }

    /**
     * Parses configured world UUID strings, silently ignoring null, blank
     * and malformed entries. A {@code null} or empty input yields an empty
     * set (fail-closed).
     */
    public static Set<UUID> parseAllowedWorlds(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<UUID> parsed = new LinkedHashSet<>();
        for (String entry : raw) {
            if (entry == null) {
                continue;
            }
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                parsed.add(UUID.fromString(trimmed));
            } catch (IllegalArgumentException ignored) {
                // Invalid configured UUIDs are ignored (fail-closed).
            }
        }
        return Collections.unmodifiableSet(parsed);
    }

    /**
     * Whether {@code key} is a natural {@code minecraft:chests/...} loot
     * table other than the empty table.
     */
    public static boolean isAllowedLootTableKey(String key) {
        if (key == null) {
            return false;
        }
        String trimmed = key.trim();
        int separator = trimmed.indexOf(':');
        if (separator < 0) {
            return false;
        }
        String namespace = trimmed.substring(0, separator);
        String path = trimmed.substring(separator + 1);
        return namespace.equals("minecraft")
                && path.startsWith("chests/")
                && !path.equals("chests/empty");
    }

    /** Whether {@code materialName} is a natural loot container block. */
    public static boolean isNaturalContainerBlock(String materialName) {
        String normalized = normalize(materialName);
        return "CHEST".equals(normalized) || "TRAPPED_CHEST".equals(normalized)
                || "BARREL".equals(normalized);
    }

    /** Whether {@code materialName} is a brushable suspicious block. */
    public static boolean isBrushableBlock(String materialName) {
        String normalized = normalize(materialName);
        return "SUSPICIOUS_SAND".equals(normalized)
                || "SUSPICIOUS_GRAVEL".equals(normalized);
    }

    /** Whether brushing turned {@code original} into its plain {@code current} block. */
    public static boolean brushTurnedInto(String originalMaterialName,
                                          String currentMaterialName) {
        String original = normalize(originalMaterialName);
        String current = normalize(currentMaterialName);
        return ("SUSPICIOUS_SAND".equals(original) && "SAND".equals(current))
                || ("SUSPICIOUS_GRAVEL".equals(original) && "GRAVEL".equals(current));
    }
}
