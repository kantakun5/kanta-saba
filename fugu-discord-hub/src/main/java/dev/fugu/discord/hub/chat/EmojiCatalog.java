package dev.fugu.discord.hub.chat;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** Guild custom emoji, keyed by exact name. Duplicate names are omitted. */
public final class EmojiCatalog {
    public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{2,32}");
    public static final Pattern ID = Pattern.compile("\\d{17,20}");

    public record Entry(String name, String id, boolean animated) {}

    private final AtomicReference<Map<String, Entry>> entries =
            new AtomicReference<>(Map.of());

    public void replace(Map<String, Entry> next) {
        entries.set(next == null ? Map.of() : Map.copyOf(next));
    }

    public Map<String, Entry> snapshot() {
        return entries.get();
    }

    /** First name wins. A second different id for the same name drops the name. */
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
