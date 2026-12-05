package dev.fugu.minion;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Per-player autosell toggle and today's posted minor. Operation ids already counted are remembered
 * so a ledger replay does not add the cap twice. Main-thread only.
 */
public final class OwnerBook {
    private final LinkedHashSet<UUID> enabled = new LinkedHashSet<>();
    private final LinkedHashMap<UUID, DaySpend> spent = new LinkedHashMap<>();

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

    public boolean save(Path file) {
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
        return book;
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
