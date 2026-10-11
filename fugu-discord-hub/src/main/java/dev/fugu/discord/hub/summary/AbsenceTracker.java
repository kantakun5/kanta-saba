package dev.fugu.discord.hub.summary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Last quit time per player, so a join can tell how long they were away. */
public final class AbsenceTracker {
    private final Path file;
    private final Map<UUID, Long> quits = new HashMap<>();
    private final Object lock = new Object();

    public AbsenceTracker(Path file) {
        this.file = file;
    }

    public void load() {
        synchronized (lock) {
            quits.clear();
            if (!Files.isRegularFile(file)) {
                return;
            }
            List<String> rows;
            try {
                rows = Files.readAllLines(file, StandardCharsets.UTF_8);
            } catch (IOException ex) {
                return;
            }
            for (String row : rows) {
                String[] parts = row.split("\t", 2);
                if (parts.length < 2) {
                    continue;
                }
                try {
                    quits.put(UUID.fromString(parts[0]), Long.parseLong(parts[1]));
                } catch (IllegalArgumentException ex) {
                    // skip a damaged row
                }
            }
        }
    }

    public void markQuit(UUID playerId, long epochMs) {
        if (playerId == null) {
            return;
        }
        synchronized (lock) {
            quits.put(playerId, epochMs);
            save();
        }
    }

    public Long lastQuit(UUID playerId) {
        if (playerId == null) {
            return null;
        }
        synchronized (lock) {
            return quits.get(playerId);
        }
    }

    private void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<String> rows = new ArrayList<>();
            for (Map.Entry<UUID, Long> entry : quits.entrySet()) {
                rows.add(entry.getKey() + "\t" + entry.getValue());
            }
            Files.write(file, rows, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            // the in-memory map still has the quit
        }
    }
}
