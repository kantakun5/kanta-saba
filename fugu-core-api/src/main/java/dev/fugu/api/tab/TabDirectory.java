package dev.fugu.api.tab;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Read-only offline player index owned by Core. It is not backed by playerdata and never creates an
 * account by guessing.
 *
 * <p>Only players who joined after the directory was introduced are registered. An id that is not
 * in the index is {@link TabDirectoryStatus#NOT_FOUND} even while that player is online.
 */
public interface TabDirectory {
    int MAX_SEARCH_LIMIT = 50;
    int MAX_NAME_LENGTH = 16;

    /** Lookup by UUID. Missing ids are NOT_FOUND, never a fabricated entry. */
    TabDirectoryLookup lookup(UUID playerId);

    /**
     * Prefix search on the lowercase current name. {@code namePrefix} must come from
     * {@link #normalizeNamePrefix(String)}; implementations return at most
     * {@link #clampLimit(int)} rows.
     */
    List<TabDirectoryEntry> searchByName(String namePrefix, int limit);

    /**
     * Resolves a UUID or a player name.
     *
     * <p>Order: canonical UUID, then exact current-name match, then prefix match. Exactly one
     * result is OK, more than one is AMBIGUOUS, none is NOT_FOUND, and a failed index is
     * UNAVAILABLE. The caller must not pick one candidate from AMBIGUOUS.
     *
     * <p>The default implementation uses {@link #lookup} and {@link #searchByName}. It returns
     * NOT_FOUND for a blank or illegal name and UNAVAILABLE if the directory throws, instead of
     * breaking a command path.
     */
    default TabDirectoryResolution resolve(String nameOrUuid) {
        try {
            return resolveOrThrow(nameOrUuid);
        } catch (RuntimeException e) {
            return TabDirectoryResolution.unavailable();
        }
    }

    private TabDirectoryResolution resolveOrThrow(String nameOrUuid) {
        Optional<UUID> uuid = parseUuid(nameOrUuid);
        if (uuid.isPresent()) {
            TabDirectoryLookup lookup = lookup(uuid.orElseThrow());
            return switch (lookup.status()) {
                case OK -> TabDirectoryResolution.ok(lookup.entry().orElseThrow());
                case NOT_FOUND -> TabDirectoryResolution.notFound();
                case UNAVAILABLE -> TabDirectoryResolution.unavailable();
                case AMBIGUOUS -> TabDirectoryResolution.unavailable();
            };
        }
        if (nameOrUuid == null) {
            return TabDirectoryResolution.notFound();
        }
        String raw = nameOrUuid.strip();
        String prefix;
        try {
            prefix = normalizeNamePrefix(raw);
        } catch (IllegalArgumentException e) {
            return TabDirectoryResolution.notFound();
        }
        List<TabDirectoryEntry> matches = searchByName(prefix, MAX_SEARCH_LIMIT);
        List<TabDirectoryEntry> exact = new ArrayList<>();
        List<TabDirectoryEntry> prefixOnly = new ArrayList<>();
        if (matches != null) {
            for (TabDirectoryEntry entry : matches) {
                if (entry == null) {
                    continue;
                }
                if (entry.currentName().equalsIgnoreCase(raw)) {
                    exact.add(entry);
                } else {
                    prefixOnly.add(entry);
                }
            }
        }
        return chooseResolution(exact, prefixOnly);
    }

    /**
     * Applies the locked exact-then-prefix rule to already fetched rows. Kept here so Core and
     * fugu-tab cannot disagree about ambiguity.
     */
    static TabDirectoryResolution chooseResolution(
            List<TabDirectoryEntry> exactMatches, List<TabDirectoryEntry> prefixMatches) {
        List<TabDirectoryEntry> exact =
                exactMatches == null ? List.of() : List.copyOf(exactMatches);
        if (exact.size() == 1) {
            return TabDirectoryResolution.ok(exact.get(0));
        }
        if (exact.size() > 1) {
            return TabDirectoryResolution.ambiguous(exact);
        }
        List<TabDirectoryEntry> prefix =
                prefixMatches == null ? List.of() : List.copyOf(prefixMatches);
        if (prefix.size() == 1) {
            return TabDirectoryResolution.ok(prefix.get(0));
        }
        if (prefix.size() > 1) {
            return TabDirectoryResolution.ambiguous(prefix);
        }
        return TabDirectoryResolution.notFound();
    }

    /** Lowercases and validates a Minecraft Java name prefix. Blank or illegal input is rejected. */
    static String normalizeNamePrefix(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("name prefix must not be null");
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "name prefix must be 1-" + MAX_NAME_LENGTH + " chars");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean allowed =
                    (c >= 'a' && c <= 'z')
                            || (c >= 'A' && c <= 'Z')
                            || (c >= '0' && c <= '9')
                            || c == '_';
            if (!allowed) {
                throw new IllegalArgumentException("name prefix has an illegal character: " + c);
            }
        }
        return trimmed.toLowerCase(Locale.ROOT);
    }

    /**
     * Parses a canonical 36-character UUID. Loose forms such as {@code 1-1-1-1-1} are rejected so a
     * name cannot be mistaken for a UUID.
     */
    static Optional<UUID> parseUuid(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String trimmed = raw.strip();
        if (trimmed.length() != 36) {
            return Optional.empty();
        }
        for (int i = 0; i < 36; i++) {
            char c = trimmed.charAt(i);
            if (i == 8 || i == 13 || i == 18 || i == 23) {
                if (c != '-') {
                    return Optional.empty();
                }
            } else if (Character.digit(c, 16) < 0) {
                return Optional.empty();
            }
        }
        try {
            return Optional.of(UUID.fromString(trimmed));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** 0 for a non-positive request, otherwise capped at {@link #MAX_SEARCH_LIMIT}. */
    static int clampLimit(int limit) {
        if (limit <= 0) {
            return 0;
        }
        return Math.min(limit, MAX_SEARCH_LIMIT);
    }
}
