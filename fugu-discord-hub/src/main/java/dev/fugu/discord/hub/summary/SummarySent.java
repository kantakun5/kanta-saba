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

/** Remembers which quit stamp already received an automatic summary. */
public final class SummarySent {
    private final Path file;
    private final Map<UUID, Long> sent = new HashMap<>();
    private final Object lock = new Object();

    public SummarySent(Path file) {
        this.file = file;
    }

    public void load() {
        synchronized (lock) {
            sent.clear();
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
                    sent.put(UUID.fromString(parts[0]), Long.parseLong(parts[1]));
                } catch (IllegalArgumentException ex) {
                    // skip a damaged row
                }
            }
        }
    }

    public boolean already(UUID playerId, long quitEpoch) {
        if (playerId == null) {
            return false;
        }
        synchronized (lock) {
            Long stamped = sent.get(playerId);
            return stamped != null && stamped == quitEpoch;
        }
    }

    public void mark(UUID playerId, long quitEpoch) {
        if (playerId == null) {
            return;
        }
        synchronized (lock) {
            sent.put(playerId, quitEpoch);
            save();
        }
    }

    private void save() {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<String> rows = new ArrayList<>();
            for (Map.Entry<UUID, Long> entry : sent.entrySet()) {
                rows.add(entry.getKey() + "\t" + entry.getValue());
            }
            Files.write(file, rows, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            // the in-memory map still has the mark
        }
    }
}
