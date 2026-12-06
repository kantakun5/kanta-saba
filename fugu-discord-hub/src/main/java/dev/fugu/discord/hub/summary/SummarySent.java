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

/** Remembers which quit stamp already received an automatic summary. */
public final class SummarySent {
    private final Path file;
    private final Logger logger;
    private final ExecutorService ioExecutor;
    private final Map<UUID, Long> sent = new HashMap<>();
    private final Object lock = new Object();

    public SummarySent(Path file) {
        this(file, null, false);
    }

    public SummarySent(Path file, Logger logger) {
        this(file, logger, false);
    }

    public SummarySent(Path file, Logger logger, boolean asyncWrites) {
        this.file = file;
        this.logger = logger;
        this.ioExecutor = asyncWrites ? SummaryIo.newExecutor("fugu-summary-sent-io") : null;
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
                SummaryIo.warn(logger, "summary sent read failed: " + ex.getMessage());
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
            String snapshot = serialize(sent);
            SummaryIo.submit(
                    ioExecutor,
                    () -> SummaryIo.writeAtomically(file, snapshot, logger, "summary sent"));
        }
    }

    public void flushSync() {
        SummaryIo.flushSync(ioExecutor, logger, "summary sent");
    }

    public void close() {
        SummaryIo.close(ioExecutor, logger, "summary sent");
    }

    private static String serialize(Map<UUID, Long> entries) {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<UUID, Long> entry : entries.entrySet()) {
            out.append(entry.getKey()).append('\t').append(entry.getValue()).append('\n');
        }
        return out.toString();
    }
}
