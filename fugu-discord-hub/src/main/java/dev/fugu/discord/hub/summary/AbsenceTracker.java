package dev.fugu.discord.hub.summary;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.logging.Logger;

/** Last quit time per player, so a join can tell how long they were away. */
public final class AbsenceTracker {
    private final Path file;
    private final Logger logger;
    private final ExecutorService ioExecutor;
    private final Map<UUID, Long> quits = new HashMap<>();
    private final Object lock = new Object();

    public AbsenceTracker(Path file) {
        this(file, null, false);
    }

    public AbsenceTracker(Path file, Logger logger) {
        this(file, logger, false);
    }

    public AbsenceTracker(Path file, Logger logger, boolean asyncWrites) {
        this.file = file;
        this.logger = logger;
        this.ioExecutor = asyncWrites ? SummaryIo.newExecutor("fugu-absence-io") : null;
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
                SummaryIo.warn(logger, "absence tracker read failed: " + ex.getMessage());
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
            String snapshot = serialize(quits);
            SummaryIo.submit(
                    ioExecutor,
                    () -> SummaryIo.writeAtomically(file, snapshot, logger, "absence tracker"));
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

    public void flushSync() {
        SummaryIo.flushSync(ioExecutor, logger, "absence tracker");
    }

    public void close() {
        SummaryIo.close(ioExecutor, logger, "absence tracker");
    }

    private static String serialize(Map<UUID, Long> entries) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<UUID, Long> entry : entries.entrySet()) {
            out.append(entry.getKey()).append('\t').append(entry.getValue()).append('\n');
        }
        return out.toString();
    }
}
