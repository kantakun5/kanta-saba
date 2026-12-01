package dev.fugu.paper.claim;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Stores claim attempt IDs in the player's PersistentDataContainer so {@code player.saveData()}
 * atomically persists both delivered items and their attempt IDs. On crash between
 * {@code saveData()} and {@code completeClaim()} COMMIT, resuming {@code /fugu claim} detects the
 * recorded attempt ID and finalizes the DB without re-adding the item (BUG-109, BUG-134).
 */
public final class ClaimAttemptMarker {
    static final int MAX_ENTRIES = 256;
    private final NamespacedKey key;

    public ClaimAttemptMarker(Plugin plugin) {
        this.key = new NamespacedKey(Objects.requireNonNull(plugin, "plugin"), "claimed_attempts");
    }

    public boolean hasRecorded(Player player, String attemptId) {
        if (player == null || attemptId == null || attemptId.isBlank()) {
            return false;
        }
        String raw = player.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        return containsId(raw, attemptId);
    }

    public void record(Player player, String attemptId) {
        if (player == null || attemptId == null || attemptId.isBlank()) {
            return;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        String raw = pdc.get(key, PersistentDataType.STRING);
        pdc.set(key, PersistentDataType.STRING, addId(raw, attemptId));
    }

    public void remove(Player player, String attemptId) {
        if (player == null || attemptId == null || attemptId.isBlank()) {
            return;
        }
        PersistentDataContainer pdc = player.getPersistentDataContainer();
        String raw = pdc.get(key, PersistentDataType.STRING);
        String next = removeId(raw, attemptId);
        if (next.isEmpty()) {
            pdc.remove(key);
        } else {
            pdc.set(key, PersistentDataType.STRING, next);
        }
    }

    public static boolean containsId(String raw, String attemptId) {
        if (raw == null || raw.isBlank() || attemptId == null || attemptId.isBlank()) {
            return false;
        }
        for (String line : raw.split("\n")) {
            if (attemptId.equals(line.trim())) {
                return true;
            }
        }
        return false;
    }

    public static String addId(String raw, String attemptId) {
        Set<String> ids = parse(raw);
        ids.remove(attemptId);
        ids.add(attemptId);
        List<String> list = new ArrayList<>(ids);
        if (list.size() > MAX_ENTRIES) {
            list = list.subList(list.size() - MAX_ENTRIES, list.size());
        }
        return String.join("\n", list);
    }

    public static String removeId(String raw, String attemptId) {
        Set<String> ids = parse(raw);
        ids.remove(attemptId);
        return String.join("\n", ids);
    }

    private static Set<String> parse(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String line : raw.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }
}
