package dev.fugu.discord.hub.summary;

import dev.fugu.api.summary.LifeKind;
import dev.fugu.api.summary.PlayerLifeLog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.logging.Logger;

/** Rolling event log. Disabled kinds are dropped on write and on read. */
public final class LifeLog implements PlayerLifeLog {
    public record Entry(long epochMs, UUID playerId, LifeKind kind, String text) {}

    private final Path file;
    private final long retentionMs;
    private final int maxBytes;
    private final Set<LifeKind> enabled;
    private final Logger logger;
    private final ExecutorService ioExecutor;
    private final Object lock = new Object();
    private final List<Entry> cachedEntries = new ArrayList<>();
    private boolean loaded;
    private long approxFileBytes;

    public LifeLog(Path file, long retentionHours, int maxBytes, Set<LifeKind> enabled) {
        this(file, retentionHours, maxBytes, enabled, null, false);
    }

    public LifeLog(
            Path file,
            long retentionHours,
            int maxBytes,
            Set<LifeKind> enabled,
            Logger logger,
            boolean asyncWrites) {
        this.file = file;
        this.retentionMs = Math.max(1, retentionHours) * 3_600_000L;
        this.maxBytes = Math.max(256, maxBytes);
        this.enabled = enabled == null ? EnumSet.noneOf(LifeKind.class) : EnumSet.copyOf(enabled);
        this.logger = logger;
        this.ioExecutor = asyncWrites ? SummaryIo.newExecutor("fugu-life-log-io") : null;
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
        Entry added = new Entry(epochMs, playerId, kind, text);
        String row = formatEntry(added);
        int rowBytes = row.getBytes(StandardCharsets.UTF_8).length;
        synchronized (lock) {
            ensureLoaded();
            cachedEntries.add(added);
            if (needsCompaction(epochMs, rowBytes)) {
                List<Entry> kept = fresh(cachedEntries, epochMs);
                cachedEntries.clear();
                cachedEntries.addAll(kept);
                approxFileBytes = utf8Size(cachedEntries);
                String snapshot = serialize(cachedEntries);
                SummaryIo.submit(
                        ioExecutor,
                        () -> SummaryIo.writeAtomically(file, snapshot, logger, "life log"));
            } else {
                approxFileBytes += rowBytes;
                SummaryIo.submit(
                        ioExecutor,
                        () -> SummaryIo.appendLine(file, row, logger, "life log"));
            }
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
            ensureLoaded();
            return List.copyOf(fresh(cachedEntries, now));
        }
    }

    public void compact(long now) {
        synchronized (lock) {
            ensureLoaded();
            List<Entry> kept = fresh(cachedEntries, now);
            cachedEntries.clear();
            cachedEntries.addAll(kept);
            approxFileBytes = utf8Size(cachedEntries);
            String snapshot = serialize(cachedEntries);
            SummaryIo.submit(
                    ioExecutor,
                    () -> SummaryIo.writeAtomically(file, snapshot, logger, "life log"));
        }
    }

    public void flushSync() {
        SummaryIo.flushSync(ioExecutor, logger, "life log");
    }

    public void close() {
        SummaryIo.close(ioExecutor, logger, "life log");
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        cachedEntries.clear();
        cachedEntries.addAll(readAll());
        approxFileBytes = measureFileBytes(cachedEntries);
    }

    private long measureFileBytes(List<Entry> entries) {
        if (Files.isRegularFile(file)) {
            try {
                return Files.size(file);
            } catch (IOException ex) {
                SummaryIo.warn(logger, "life log size check failed: " + ex.getMessage());
            }
        }
        return utf8Size(entries);
    }

    private boolean needsCompaction(long now, int addedBytes) {
        if (approxFileBytes + addedBytes > maxBytes) {
            return true;
        }
        long cutoff = now - retentionMs;
        for (Entry entry : cachedEntries) {
            if (entry.epochMs() < cutoff || !enabled.contains(entry.kind())) {
                return true;
            }
        }
        return false;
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
            SummaryIo.warn(logger, "life log read failed: " + ex.getMessage());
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

    private static String formatEntry(Entry entry) {
        return entry.epochMs()
                + "\t"
                + entry.playerId()
                + "\t"
                + entry.kind().name()
                + "\t"
                + entry.text()
                + "\n";
    }

    private static String serialize(List<Entry> rows) {
        StringBuilder out = new StringBuilder();
        for (Entry entry : rows) {
            out.append(formatEntry(entry));
        }
        return out.toString();
    }

    private static int utf8Size(List<Entry> rows) {
        int size = 0;
        for (Entry entry : rows) {
            size += formatEntry(entry).getBytes(StandardCharsets.UTF_8).length;
        }
        return size;
    }
}
