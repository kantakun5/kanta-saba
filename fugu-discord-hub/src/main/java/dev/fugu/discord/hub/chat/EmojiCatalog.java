package dev.fugu.discord.hub.chat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Guild custom emoji catalog keyed canonically by emoji ID, with deterministic collision aliases.
 */
public final class EmojiCatalog {
    public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{2,32}");
    public static final Pattern ID = Pattern.compile("\\d{17,20}");

    public record Entry(
            String name,
            String id,
            boolean animated,
            String alias,
            boolean available,
            Set<String> allowedRoleIds) {
        public Entry {
            allowedRoleIds = allowedRoleIds == null ? Set.of() : Set.copyOf(allowedRoleIds);
            alias = (alias == null || alias.isBlank()) ? name : alias;
        }

        public Entry(String name, String id, boolean animated) {
            this(name, id, animated, name, true, Set.of());
        }
    }

    private record CatalogState(
            Map<String, Entry> byAlias,
            Map<String, Entry> byId,
            List<Entry> all,
            Set<String> allGuildNames,
            Set<String> duplicateNames,
            String catalogVersion) {
        static final CatalogState EMPTY =
                new CatalogState(Map.of(), Map.of(), List.of(), Set.of(), Set.of(), "empty");
    }

    private final AtomicReference<CatalogState> state = new AtomicReference<>(CatalogState.EMPTY);

    public void replace(Collection<Entry> found) {
        state.set(buildState(resolveCatalog(found)));
    }

    public void replace(Map<String, Entry> next) {
        if (next == null || next.isEmpty()) {
            state.set(CatalogState.EMPTY);
            return;
        }
        state.set(buildState(resolveCatalog(next.values())));
    }

    public Map<String, Entry> snapshot() {
        return state.get().byAlias();
    }

    public List<Entry> all() {
        return state.get().all();
    }

    public Optional<Entry> byId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(state.get().byId().get(id));
    }

    public Optional<Entry> byAlias(String alias) {
        if (alias == null || alias.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(state.get().byAlias().get(alias));
    }

    public Set<String> allGuildNames() {
        return state.get().allGuildNames();
    }

    public Set<String> duplicateNames() {
        return state.get().duplicateNames();
    }

    public String catalogVersion() {
        return state.get().catalogVersion();
    }

    public boolean canUse(Entry entry, Set<String> memberRoleIds, boolean linked) {
        if (entry == null || !entry.available()) {
            return false;
        }
        Set<String> allowed = entry.allowedRoleIds();
        if (allowed == null || allowed.isEmpty()) {
            return true;
        }
        if (!linked || memberRoleIds == null || memberRoleIds.isEmpty()) {
            return false;
        }
        for (String roleId : allowed) {
            if (memberRoleIds.contains(roleId)) {
                return true;
            }
        }
        return false;
    }

    public List<Entry> search(
            String query, Set<String> memberRoleIds, boolean linked, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<Entry> current = state.get().all();
        if (current.isEmpty()) {
            return List.of();
        }
        String normalizedQuery =
                query == null ? "" : query.strip().toLowerCase(Locale.ROOT);
        if (normalizedQuery.isEmpty()) {
            List<Entry> usable = new ArrayList<>();
            for (Entry entry : current) {
                if (canUse(entry, memberRoleIds, linked)) {
                    usable.add(entry);
                }
            }
            usable.sort(
                    Comparator.<Entry, String>comparing(e -> e.alias().toLowerCase(Locale.ROOT))
                            .thenComparing(Entry::id));
            if (usable.size() <= limit) {
                return List.copyOf(usable);
            }
            return List.copyOf(usable.subList(0, limit));
        }
        List<Entry> matches = new ArrayList<>();
        for (Entry entry : current) {
            if (!canUse(entry, memberRoleIds, linked)) {
                continue;
            }
            String lowerAlias = entry.alias().toLowerCase(Locale.ROOT);
            String lowerName = entry.name().toLowerCase(Locale.ROOT);
            if (lowerAlias.contains(normalizedQuery) || lowerName.contains(normalizedQuery)) {
                matches.add(entry);
            }
        }
        matches.sort(
                Comparator.<Entry>comparingInt(e -> matchRank(e, normalizedQuery))
                        .thenComparing(e -> e.alias().toLowerCase(Locale.ROOT))
                        .thenComparing(Entry::id));
        if (matches.size() <= limit) {
            return List.copyOf(matches);
        }
        return List.copyOf(matches.subList(0, limit));
    }

    private static int matchRank(Entry entry, String query) {
        String lowerAlias = entry.alias().toLowerCase(Locale.ROOT);
        String lowerName = entry.name().toLowerCase(Locale.ROOT);
        if (lowerAlias.equals(query)) {
            return 0;
        }
        if (lowerName.equals(query)) {
            return 1;
        }
        if (lowerAlias.startsWith(query)) {
            return 2;
        }
        if (lowerName.startsWith(query)) {
            return 3;
        }
        return 4;
    }

    /**
     * Canonicalizes valid entries by ascending ID (first wins per ID) and assigns deterministic
     * collision aliases ({@code name}, {@code name_2}, ...) avoiding all existing guild names and
     * previously assigned aliases.
     */
    public static List<Entry> resolveCatalog(Collection<Entry> found) {
        if (found == null || found.isEmpty()) {
            return List.of();
        }
        List<Entry> sorted = new ArrayList<>();
        for (Entry entry : found) {
            if (valid(entry)) {
                sorted.add(entry);
            }
        }
        if (sorted.isEmpty()) {
            return List.of();
        }
        sorted.sort(Comparator.comparing(Entry::id));
        Map<String, Entry> dedupedById = new LinkedHashMap<>();
        for (Entry entry : sorted) {
            dedupedById.putIfAbsent(entry.id(), entry);
        }
        Set<String> allNames = new HashSet<>();
        for (Entry entry : dedupedById.values()) {
            allNames.add(entry.name());
        }
        Map<String, Integer> seenCounts = new HashMap<>();
        Set<String> usedAliases = new HashSet<>();
        List<Entry> resolved = new ArrayList<>(dedupedById.size());
        for (Entry entry : dedupedById.values()) {
            String baseName = entry.name();
            int count = seenCounts.merge(baseName, 1, Integer::sum);
            String assignedAlias;
            if (count == 1 && !usedAliases.contains(baseName)) {
                assignedAlias = baseName;
            } else {
                int suffixNum = Math.max(2, count);
                while (true) {
                    String suffix = "_" + suffixNum;
                    int maxBase = Math.max(1, 32 - suffix.length());
                    String trimmed =
                            baseName.length() > maxBase
                                    ? baseName.substring(0, maxBase)
                                    : baseName;
                    String candidate = trimmed + suffix;
                    if (!usedAliases.contains(candidate) && !allNames.contains(candidate)) {
                        assignedAlias = candidate;
                        break;
                    }
                    suffixNum++;
                }
            }
            usedAliases.add(assignedAlias);
            resolved.add(
                    new Entry(
                            baseName,
                            entry.id(),
                            entry.animated(),
                            assignedAlias,
                            entry.available(),
                            entry.allowedRoleIds()));
        }
        return List.copyOf(resolved);
    }

    private static CatalogState buildState(List<Entry> resolved) {
        if (resolved.isEmpty()) {
            return CatalogState.EMPTY;
        }
        Map<String, Entry> byAlias = new LinkedHashMap<>(resolved.size() * 2);
        Map<String, Entry> byId = new LinkedHashMap<>(resolved.size() * 2);
        Set<String> guildNames = new LinkedHashSet<>();
        Map<String, Integer> nameCounts = new HashMap<>();
        for (Entry entry : resolved) {
            byAlias.put(entry.alias(), entry);
            byId.put(entry.id(), entry);
            guildNames.add(entry.name());
            nameCounts.merge(entry.name(), 1, Integer::sum);
        }
        Set<String> duplicates = new LinkedHashSet<>();
        for (Map.Entry<String, Integer> countEntry : nameCounts.entrySet()) {
            if (countEntry.getValue() > 1) {
                duplicates.add(countEntry.getKey());
            }
        }
        String version = computeVersion(resolved);
        return new CatalogState(
                Collections.unmodifiableMap(byAlias),
                Collections.unmodifiableMap(byId),
                List.copyOf(resolved),
                Set.copyOf(guildNames),
                Set.copyOf(duplicates),
                version);
    }

    private static String computeVersion(List<Entry> resolved) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (Entry entry : resolved) {
                digest.update(entry.id().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\t');
                digest.update(entry.name().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\t');
                digest.update(entry.alias().getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\t');
                digest.update((byte) (entry.animated() ? '1' : '0'));
                digest.update((byte) '\t');
                digest.update((byte) (entry.available() ? '1' : '0'));
                if (!entry.allowedRoleIds().isEmpty()) {
                    List<String> roles = new ArrayList<>(entry.allowedRoleIds());
                    Collections.sort(roles);
                    for (String role : roles) {
                        digest.update((byte) ',');
                        digest.update(role.getBytes(StandardCharsets.UTF_8));
                    }
                }
                digest.update((byte) '\n');
            }
            byte[] hash = digest.digest();
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                int b = hash[i] & 0xFF;
                hex.append(Character.forDigit((b >>> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** Legacy helper: first name wins. A second different id for the same name drops the name. */
    public static Map<String, Entry> unique(Collection<Entry> found) {
        if (found == null || found.isEmpty()) {
            return Map.of();
        }
        Map<String, Entry> kept = new LinkedHashMap<>();
        Set<String> ambiguous = new LinkedHashSet<>();
        for (Entry entry : found) {
            if (entry == null || !valid(entry)) {
                continue;
            }
            if (ambiguous.contains(entry.name())) {
                continue;
            }
            Entry previous = kept.get(entry.name());
            if (previous == null) {
                kept.put(entry.name(), entry);
                continue;
            }
            if (!previous.id().equals(entry.id()) || previous.animated() != entry.animated()) {
                kept.remove(entry.name());
                ambiguous.add(entry.name());
            }
        }
        return Map.copyOf(kept);
    }

    public static boolean valid(Entry entry) {
        return entry != null
                && entry.name() != null
                && NAME.matcher(entry.name()).matches()
                && entry.id() != null
                && ID.matcher(entry.id()).matches();
    }
}
