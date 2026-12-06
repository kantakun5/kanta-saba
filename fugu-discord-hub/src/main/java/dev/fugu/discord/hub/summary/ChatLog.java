package dev.fugu.discord.hub.summary;

import dev.fugu.discord.hub.chat.PublicChat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.logging.Logger;

/** Rolling public-chat log in the plugin data folder. */
public final class ChatLog {
    public record Line(long epochMs, String source, String sender, String message) {}

    private final Path file;
    private final long retentionMs;
    private final int maxBytes;
    private final Logger logger;
    private final ExecutorService ioExecutor;
    private final Object lock = new Object();
    private final List<Line> cachedLines = new ArrayList<>();
    private boolean loaded;
    private long approxFileBytes;

    public ChatLog(Path file, long retentionHours, int maxBytes) {
        this(file, retentionHours, maxBytes, null, false);
    }

    public ChatLog(
            Path file, long retentionHours, int maxBytes, Logger logger, boolean asyncWrites) {
        this.file = file;
        this.retentionMs = Math.max(1, retentionHours) * 3_600_000L;
        this.maxBytes = Math.max(256, maxBytes);
        this.logger = logger;
        this.ioExecutor = asyncWrites ? SummaryIo.newExecutor("fugu-chat-log-io") : null;
    }

    public void append(String source, String sender, String message, long epochMs) {
        if (!SummarySources.chatSource(source)) {
            return;
        }
        if (!PublicChat.keep(message)) {
            return;
        }
        String cleanSender = clean(sender, 48);
        if (cleanSender.isEmpty()) {
            cleanSender = "?";
        }
        String cleanMessage = clean(message, 256);
        if (!PublicChat.keep(cleanMessage)) {
            return;
        }
        Line added = new Line(epochMs, source, cleanSender, cleanMessage);
        String row = formatLine(added);
        int rowBytes = row.getBytes(StandardCharsets.UTF_8).length;
        synchronized (lock) {
            ensureLoaded();
            cachedLines.add(added);
            if (needsCompaction(epochMs, rowBytes)) {
                List<Line> kept = fresh(cachedLines, epochMs);
                cachedLines.clear();
                cachedLines.addAll(kept);
                approxFileBytes = utf8Size(cachedLines);
                String snapshot = serialize(cachedLines);
                SummaryIo.submit(
                        ioExecutor,
                        () -> SummaryIo.writeAtomically(file, snapshot, logger, "chat log"));
            } else {
                approxFileBytes += rowBytes;
                SummaryIo.submit(
                        ioExecutor,
                        () -> SummaryIo.appendLine(file, row, logger, "chat log"));
            }
        }
    }

    public List<Line> lines(long now) {
        synchronized (lock) {
            ensureLoaded();
            return List.copyOf(fresh(cachedLines, now));
        }
    }

    public int countAfter(long epochMs, long now) {
        int count = 0;
        for (Line line : lines(now)) {
            if (line.epochMs() > epochMs) {
                count++;
            }
        }
        return count;
    }

    public void compact(long now) {
        synchronized (lock) {
            ensureLoaded();
            List<Line> kept = fresh(cachedLines, now);
            cachedLines.clear();
            cachedLines.addAll(kept);
            approxFileBytes = utf8Size(cachedLines);
            String snapshot = serialize(cachedLines);
            SummaryIo.submit(
                    ioExecutor,
                    () -> SummaryIo.writeAtomically(file, snapshot, logger, "chat log"));
        }
    }

    public void flushSync() {
        SummaryIo.flushSync(ioExecutor, logger, "chat log");
    }

    public void close() {
        SummaryIo.close(ioExecutor, logger, "chat log");
    }

    static String clean(String raw, int max) {
        if (raw == null) {
            return "";
        }
        String text = raw.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ').strip();
        if (text.length() > max) {
            return text.substring(0, max);
        }
        return text;
    }

    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        cachedLines.clear();
        cachedLines.addAll(readAll());
        approxFileBytes = measureFileBytes(cachedLines);
    }

    private long measureFileBytes(List<Line> lines) {
        if (Files.isRegularFile(file)) {
            try {
                return Files.size(file);
            } catch (IOException ex) {
                SummaryIo.warn(logger, "chat log size check failed: " + ex.getMessage());
            }
        }
        return utf8Size(lines);
    }

    private boolean needsCompaction(long now, int addedBytes) {
        if (approxFileBytes + addedBytes > maxBytes) {
            return true;
        }
        long cutoff = now - retentionMs;
        for (Line line : cachedLines) {
            if (line.epochMs() < cutoff) {
                return true;
            }
        }
        return false;
    }

    private List<Line> fresh(List<Line> lines, long now) {
        long cutoff = now - retentionMs;
        List<Line> kept = new ArrayList<>();
        for (Line line : lines) {
            if (line.epochMs() >= cutoff) {
                kept.add(line);
            }
        }
        while (utf8Size(kept) > maxBytes && !kept.isEmpty()) {
            kept.remove(0);
        }
        return kept;
    }

    private List<Line> readAll() {
        if (!Files.isRegularFile(file)) {
            return new ArrayList<>();
        }
        List<Line> lines = new ArrayList<>();
        List<String> rawLines;
        try {
            rawLines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            SummaryIo.warn(logger, "chat log read failed: " + ex.getMessage());
            return new ArrayList<>();
        }
        for (String raw : rawLines) {
            String[] parts = raw.split("\t", 4);
            if (parts.length < 4) {
                continue;
            }
            if (!SummarySources.chatSource(parts[1])) {
                continue;
            }
            try {
                lines.add(new Line(Long.parseLong(parts[0]), parts[1], parts[2], parts[3]));
            } catch (NumberFormatException ex) {
                // skip a damaged row
            }
        }
        return lines;
    }

    private static String formatLine(Line line) {
        return line.epochMs()
                + "\t"
                + line.source()
                + "\t"
                + line.sender()
                + "\t"
                + line.message()
                + "\n";
    }

    private static String serialize(List<Line> lines) {
        StringBuilder out = new StringBuilder();
        for (Line line : lines) {
            out.append(formatLine(line));
        }
        return out.toString();
    }

    private static int utf8Size(List<Line> lines) {
        int size = 0;
        for (Line line : lines) {
            size += formatLine(line).getBytes(StandardCharsets.UTF_8).length;
        }
        return size;
    }
}
