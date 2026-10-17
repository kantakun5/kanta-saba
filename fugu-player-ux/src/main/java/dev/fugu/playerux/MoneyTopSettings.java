package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Config for {@code /baltop}. The canonical treasury is always excluded. */
public final class MoneyTopSettings {
    public static final String CANONICAL_TREASURY = "00000000-0000-0000-0000-000000000001";
    public static final int DEFAULT_CACHE_SECONDS = 10;

    private MoneyTopSettings() {}

    public static int cacheSeconds(int configured) {
        if (configured < 1) {
            return 1;
        }
        return Math.min(configured, 3600);
    }

    public record Excludes(Set<String> ids, List<String> invalid) {}

    public static Excludes excludes(String treasuryRaw, List<String> hidden) {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        ids.add(CANONICAL_TREASURY);
        List<String> invalid = new ArrayList<>();
        addUuid(ids, invalid, treasuryRaw);
        if (hidden != null) {
            for (String raw : hidden) {
                addUuid(ids, invalid, raw);
            }
        }
        return new Excludes(Set.copyOf(ids), List.copyOf(invalid));
    }

    private static void addUuid(Set<String> ids, List<String> invalid, String raw) {
        if (raw == null || raw.isBlank()) {
            return;
        }
        String trimmed = raw.trim();
        try {
            ids.add(UUID.fromString(trimmed).toString());
        } catch (IllegalArgumentException ex) {
            invalid.add(trimmed);
        }
    }
}
