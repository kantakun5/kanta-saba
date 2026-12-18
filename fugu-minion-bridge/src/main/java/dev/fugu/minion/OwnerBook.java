package dev.fugu.minion;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-player autosell toggle and today's posted minor. Operation ids already counted are remembered
 * so a ledger replay does not add the cap twice.
 *
 * <p>Trade-log idempotency is day-independent (B-238 design §7.3): {@code trade-logged-ops.txt}
 * (sibling of the owners file) records {@code opId} markers for 7 days so a sale that crosses
 * midnight — or is recovered the next day — never re-records its trade log, while {@code
 * owners.txt} keeps the existing v1 format for cap accounting. Main-thread only.
 */
public final class OwnerBook {
    static final String TRADE_LOGGED_FILE = "trade-logged-ops.txt";
    private static final long TRADE_LOGGED_RETENTION_DAYS = 7L;

    private final LinkedHashSet<UUID> enabled = new LinkedHashSet<>();
    private final LinkedHashMap<UUID, DaySpend> spent = new LinkedHashMap<>();
    private final LinkedHashMap<String, String> tradeLoggedOps = new LinkedHashMap<>();

    public boolean enabled(UUID playerId) {
        return enabled.contains(playerId);
    }

    public void setEnabled(UUID playerId, boolean on) {
        if (on) {
            enabled.add(playerId);
        } else {
            enabled.remove(playerId);
        }
    }

    public long spent(UUID playerId, String dayKey) {
        if (playerId == null || dayKey == null) {
            return 0L;
        }
        DaySpend row = spent.get(playerId);
        if (row == null || !dayKey.equals(row.day)) {
            return 0L;
        }
        return row.minor;
    }

    public boolean counted(UUID playerId, String dayKey, String operationId) {
        if (playerId == null || dayKey == null || operationId == null) {
            return false;
        }
        DaySpend row = spent.get(playerId);
        return row != null && dayKey.equals(row.day) && row.ops.contains(operationId);
    }

    /** @return false when invalid, already counted for that day, or belonging to a past day */
    public boolean addSpent(UUID playerId, String dayKey, String operationId, long minor) {
        if (playerId == null || minor < 1L || !day(dayKey) || operationId == null || operationId.isBlank()) {
            return false;
        }
        DaySpend row = spent.get(playerId);
        if (row != null && row.day != null && dayKey.compareTo(row.day) < 0) {
            return false;
        }
        if (row == null || !dayKey.equals(row.day)) {
            row = new DaySpend(dayKey);
            spent.put(playerId, row);
        }
        if (row.ops.contains(operationId)) {
            return false;
        }
        long next = Math.addExact(row.minor, minor);
        row.ops.add(operationId);
        row.minor = next;
        return true;
    }

    /**
     * Whether the durable trade log has already been recorded for this operation, independent of
     * the sale day. Recovery consults this before re-calling {@code MinionTradeLog} so a
     * next-day recovery never duplicates the log row (the Core dedup stays as a second guard).
     */
    public boolean tradeLogged(String operationId) {
        return operationId != null && tradeLoggedOps.containsKey(operationId);
    }

    /**
     * Marks an operation trade-logged (day-independent, 7-day retention) and applies the cap
     * spend under the usual day rules. A past-day operation recovered after midnight still gets
     * its marker — its spend belongs to a day whose cap row has already rolled over, so {@link
     * #addSpent} may legitimately refuse it without failing the marker.
     *
     * @return true when the marker is recorded (newly or already); false for invalid arguments
     */
    public boolean addSpentAndMarkTradeLogged(UUID playerId, String dayKey, String operationId, long minor) {
        if (playerId == null
                || minor < 1L
                || !day(dayKey)
                || operationId == null
                || operationId.isBlank()
                || operationId.contains(" ")) {
            return false;
        }
        tradeLoggedOps.putIfAbsent(operationId, dayKey);
        try {
            addSpent(playerId, dayKey, operationId, minor);
        } catch (ArithmeticException overflow) {
            // Cap is already effectively exhausted; the marker (and cleanup) must not be lost.
        }
        return tradeLoggedOps.containsKey(operationId);
    }

    public boolean save(Path file) {
        // Markers first: if the owners file then fails to save, recovery can safely re-run the
        // book step (marker present, trade log skipped, spend re-applied) without duplicating
        // the durable trade log.
        if (!saveTradeLogged(file)) {
            return false;
        }
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (BufferedWriter writer = Files.newBufferedWriter(tmp)) {
                writer.write("v1");
                writer.newLine();
                for (UUID playerId : enabled) {
                    writer.write("on " + playerId);
                    writer.newLine();
                }
                for (Map.Entry<UUID, DaySpend> entry : spent.entrySet()) {
                    DaySpend row = entry.getValue();
                    writer.write("spent " + entry.getKey() + " " + row.day + " " + row.minor);
                    for (String op : row.ops) {
                        writer.write(" " + op);
                    }
                    writer.newLine();
                }
            }
            move(tmp, file);
            return true;
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // The caller logs the failed save.
            }
            return false;
        }
    }

    public static OwnerBook load(Path file) {
        OwnerBook book = new OwnerBook();
        if (!Files.isRegularFile(file)) {
            book.loadTradeLogged(file);
            return book;
        }
        try {
            for (String raw : Files.readAllLines(file)) {
                String line = raw.trim();
                if (line.isEmpty() || "v1".equals(line)) {
                    continue;
                }
                try {
                    String[] parts = line.split(" ");
                    if (parts.length == 2 && "on".equals(parts[0])) {
                        book.enabled.add(UUID.fromString(parts[1]));
                        continue;
                    }
                    if (parts.length >= 4 && "spent".equals(parts[0]) && day(parts[2])) {
                        long minor = Long.parseLong(parts[3]);
                        if (minor < 0L) {
                            continue;
                        }
                        DaySpend row = new DaySpend(parts[2]);
                        row.minor = minor;
                        for (int i = 4; i < parts.length; i++) {
                            if (!parts[i].isBlank()) {
                                row.ops.add(parts[i]);
                            }
                        }
                        book.spent.put(UUID.fromString(parts[1]), row);
                    }
                } catch (RuntimeException ex) {
                    // Skip one bad line. A later save rewrites the rows that did parse.
                }
            }
        } catch (IOException ex) {
            return book;
        }
        book.loadTradeLogged(file);
        return book;
    }

    private void loadTradeLogged(Path ownersFile) {
        Path markers = tradeLoggedPath(ownersFile);
        if (markers == null || !Files.isRegularFile(markers)) {
            return;
        }
        try {
            for (String raw : Files.readAllLines(markers)) {
                String line = raw.trim();
                if (line.isEmpty() || "v1".equals(line)) {
                    continue;
                }
                try {
                    String[] parts = line.split(" ");
                    if (parts.length == 2 && !parts[0].isBlank() && day(parts[1])) {
                        tradeLoggedOps.putIfAbsent(parts[0], parts[1]);
                    }
                } catch (RuntimeException ex) {
                    // Skip one bad line.
                }
            }
        } catch (IOException ex) {
            // Markers unreadable: the Core dedup still prevents duplicate trade-log rows.
        }
    }

    private boolean saveTradeLogged(Path ownersFile) {
        Path markers = tradeLoggedPath(ownersFile);
        if (markers == null) {
            return false;
        }
        pruneTradeLogged();
        Path tmp = markers.resolveSibling(markers.getFileName().toString() + ".tmp");
        try {
            Path parent = markers.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (BufferedWriter writer = Files.newBufferedWriter(tmp)) {
                writer.write("v1");
                writer.newLine();
                for (Map.Entry<String, String> entry : tradeLoggedOps.entrySet()) {
                    writer.write(entry.getKey() + " " + entry.getValue());
                    writer.newLine();
                }
            }
            move(tmp, markers);
            return true;
        } catch (IOException | RuntimeException ex) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // The caller keeps the batch in PAID_PENDING_CLEANUP.
            }
            return false;
        }
    }

    /** Drops markers older than 7 days relative to the newest recorded day (any row). */
    private void pruneTradeLogged() {
        LocalDate newest = null;
        for (String markerDay : tradeLoggedOps.values()) {
            LocalDate parsed = parseDayOrNull(markerDay);
            if (parsed != null && (newest == null || parsed.isAfter(newest))) {
                newest = parsed;
            }
        }
        for (DaySpend row : spent.values()) {
            LocalDate parsed = parseDayOrNull(row.day);
            if (parsed != null && (newest == null || parsed.isAfter(newest))) {
                newest = parsed;
            }
        }
        if (newest == null) {
            return;
        }
        final LocalDate cutoff = newest;
        tradeLoggedOps.values().removeIf(
                markerDay -> {
                    LocalDate parsed = parseDayOrNull(markerDay);
                    return parsed != null
                            && ChronoUnit.DAYS.between(parsed, cutoff) > TRADE_LOGGED_RETENTION_DAYS;
                });
    }

    private static Path tradeLoggedPath(Path ownersFile) {
        if (ownersFile == null || ownersFile.getFileName() == null) {
            return null;
        }
        Path parent = ownersFile.getParent();
        return parent == null ? Path.of(TRADE_LOGGED_FILE) : parent.resolve(TRADE_LOGGED_FILE);
    }

    private static LocalDate parseDayOrNull(String value) {
        if (!day(value)) {
            return null;
        }
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean day(String value) {
        return value != null && value.matches("\\d{4}-\\d{2}-\\d{2}");
    }

    private static void move(Path tmp, Path file) throws IOException {
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static final class DaySpend {
        private final String day;
        private long minor;
        private final Set<String> ops = new LinkedHashSet<>();

        private DaySpend(String day) {
            this.day = day;
        }
    }
}
