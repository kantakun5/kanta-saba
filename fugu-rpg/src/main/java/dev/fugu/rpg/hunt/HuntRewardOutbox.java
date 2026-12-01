package dev.fugu.rpg.hunt;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable outbox for Hunt rewards when Core is inactive or returns a transient failure (BUG-036).
 * Re-delivers using the exact original idempotency key.
 */
public final class HuntRewardOutbox {
    public enum Kind {
        COINS,
        BUNDLE
    }

    public record Entry(
            String idempotencyKey,
            UUID playerId,
            Kind kind,
            String definitionId,
            long minor,
            HuntTicketTable.Ticket ticket) {}

    private final Path file;
    private final Logger logger;
    private final Map<String, Entry> pending = new LinkedHashMap<>();
    private boolean dirty;

    public HuntRewardOutbox(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "hunt-reward-outbox.yml").toPath();
        this.logger = logger;
        load();
    }

    public synchronized void load() {
        pending.clear();
        dirty = false;
        if (!Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file.toFile());
        ConfigurationSection root = yaml.getConfigurationSection("entries");
        if (root == null) {
            return;
        }
        for (String key : root.getKeys(false)) {
            ConfigurationSection sec = root.getConfigurationSection(key);
            if (sec == null) {
                continue;
            }
            try {
                String idem = sec.getString("idempotency", "");
                String rawPlayer = sec.getString("player", "");
                String rawKind = sec.getString("kind", "COINS");
                String defId = sec.getString("definition", "hunt_base");
                long minor = Math.max(0L, sec.getLong("minor", 0L));
                String rawTicket = sec.getString("ticket", "NONE");
                if (idem.isBlank() || rawPlayer.isBlank()) {
                    continue;
                }
                Entry entry =
                        new Entry(
                                idem,
                                UUID.fromString(rawPlayer),
                                Kind.valueOf(rawKind),
                                defId,
                                minor,
                                HuntTicketTable.Ticket.valueOf(rawTicket));
                pending.put(idem, entry);
            } catch (IllegalArgumentException ex) {
                logger.log(Level.WARNING, "hunt reward outbox corrupt entry " + key, ex);
            }
        }
    }

    /**
     * Adds the entry and reports whether it is now durable. A {@code false} return still keeps the
     * entry in memory (BUG-036 / P-017): the caller must not claim it was stored, and
     * {@link #retrySave()} re-attempts the write until it succeeds.
     */
    public synchronized boolean enqueue(Entry entry) {
        if (entry == null || entry.idempotencyKey() == null || entry.idempotencyKey().isBlank()) {
            return false;
        }
        if (pending.containsKey(entry.idempotencyKey())) {
            return dirty ? persist() : true;
        }
        pending.put(entry.idempotencyKey(), entry);
        return persist();
    }

    /** True while at least one in-memory entry (or removal) is not yet on disk. */
    public synchronized boolean isDirty() {
        return dirty;
    }

    /** Re-attempts the atomic write for in-memory entries; returns true when nothing is dirty. */
    public synchronized boolean retrySave() {
        if (!dirty) {
            return true;
        }
        return persist();
    }

    public synchronized List<Entry> snapshot() {
        return new ArrayList<>(pending.values());
    }

    public synchronized int size() {
        return pending.size();
    }

    public synchronized boolean remove(String idempotencyKey) {
        if (pending.remove(idempotencyKey) == null) {
            return false;
        }
        persist();
        return true;
    }

    private boolean persist() {
        boolean ok = save();
        dirty = !ok;
        return ok;
    }

    private boolean save() {
        YamlConfiguration yaml = new YamlConfiguration();
        int idx = 0;
        for (Entry e : pending.values()) {
            String base = "entries.e" + (idx++);
            yaml.set(base + ".idempotency", e.idempotencyKey());
            yaml.set(base + ".player", e.playerId().toString());
            yaml.set(base + ".kind", e.kind().name());
            yaml.set(base + ".definition", e.definitionId());
            yaml.set(base + ".minor", e.minor());
            yaml.set(base + ".ticket", e.ticket().name());
        }
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            yaml.save(tmp.toFile());
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "hunt reward outbox save failed", ex);
            return false;
        }
    }
}
