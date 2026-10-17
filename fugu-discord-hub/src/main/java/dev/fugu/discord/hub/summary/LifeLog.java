package dev.fugu.discord.hub.summary;

import dev.fugu.api.summary.LifeKind;
import dev.fugu.api.summary.PlayerLifeLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Rolling event log. Disabled kinds are dropped on write and on read. */
public final class LifeLog implements PlayerLifeLog {
    public record Entry(long epochMs, UUID playerId, LifeKind kind, String text) {}

    private final Path file;
    private final long retentionMs;
    private final int maxBytes;
    private final Set<LifeKind> enabled;
    private final Object lock = new Object();

    public LifeLog(Path file, long retentionHours, int maxBytes, Set<LifeKind> enabled) {
        this.file = file;
        this.retentionMs = Math.max(1, retentionHours) * 3_600_000L;
        this.maxBytes = Math.max(256, maxBytes);
        this.enabled = enabled == null ? EnumSet.noneOf(LifeKind.class) : EnumSet.copyOf(enabled);
    }

    public boolean enabled(LifeKind kind) {
        return kind != null && enabled.contains(kind);
    }

    @Override
    public void record(UUID playerId, LifeKind kind, String detail, long epochMs) {
        if (playerId == null || kind == null || !enabled.contains(kind)) {
            return;
        }
        String text = LifeText.line(kind, detail);
        synchronized (lock) {
            List<Entry> rows = readAll();
            rows.add(new Entry(epochMs, playerId, kind, text));
            write(fresh(rows, epochMs));
        }
    }

    public List<Entry> after(long epochMs, long now) {
        List<Entry> kept = new ArrayList<>();
        for (Entry entry : lines(now)) {
            if (entry.epochMs() > epochMs) {
                kept.add(entry);
            }
        }
        return kept;
    }

    public int countAfter(long epochMs, long now) {
        return after(epochMs, now).size();
    }

    public List<Entry> lines(long now) {
        synchronized (lock) {
            return List.copyOf(fresh(readAll(), now));
        }
    }

    private List<Entry> fresh(List<Entry> rows, long now) {
        long cutoff = now - retentionMs;
        List<Entry> kept = new ArrayList<>();
        for (Entry entry : rows) {
            if (entry.epochMs() >= cutoff && enabled.contains(entry.kind())) {
                kept.add(entry);
            }
        }
        while (utf8Size(kept) > maxBytes && !kept.isEmpty()) {
            kept.remove(0);
        }
        return kept;
    }

    private List<Entry> readAll() {
        if (!Files.isRegularFile(file)) {
            return new ArrayList<>();
        }
        List<String> rawLines;
        try {
            rawLines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return new ArrayList<>();
        }
        List<Entry> rows = new ArrayList<>();
        for (String raw : rawLines) {
            String[] parts = raw.split("\t", 4);
            if (parts.length < 4) {
                continue;
            }
            try {
                LifeKind kind = LifeKind.valueOf(parts[2]);
                rows.add(new Entry(Long.parseLong(parts[0]), UUID.fromString(parts[1]), kind, parts[3]));
            } catch (IllegalArgumentException ex) {
                // skip a damaged row
            }
        }
        return rows;
    }

    private void write(List<Entry> rows) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            List<String> lines = new ArrayList<>();
            for (Entry entry : rows) {
                lines.add(entry.epochMs() + "\t" + entry.playerId() + "\t" + entry.kind().name() + "\t" + entry.text());
            }
            String joined = String.join("\n", lines);
            if (!lines.isEmpty()) {
                joined = joined + "\n";
            }
            Files.writeString(tmp, joined, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            // keep the previous file
        }
    }

    private static int utf8Size(List<Entry> rows) {
        int size = 0;
        for (Entry entry : rows) {
            String row =
                    entry.epochMs()
                            + "\t"
                            + entry.playerId()
                            + "\t"
                            + entry.kind().name()
                            + "\t"
                            + entry.text()
                            + "\n";
            size += row.getBytes(StandardCharsets.UTF_8).length;
        }
        return size;
    }
}
