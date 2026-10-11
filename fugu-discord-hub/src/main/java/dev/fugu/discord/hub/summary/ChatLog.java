package dev.fugu.discord.hub.summary;

import dev.fugu.discord.hub.chat.PublicChat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Rolling public-chat log in the plugin data folder. */
public final class ChatLog {
    public record Line(long epochMs, String source, String sender, String message) {}

    private final Path file;
    private final long retentionMs;
    private final int maxBytes;
    private final Object lock = new Object();

    public ChatLog(Path file, long retentionHours, int maxBytes) {
        this.file = file;
        this.retentionMs = Math.max(1, retentionHours) * 3_600_000L;
        this.maxBytes = Math.max(256, maxBytes);
    }

    public void append(String source, String sender, String message, long epochMs) {
        if (!"mc".equals(source) && !"dc".equals(source)) {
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
        synchronized (lock) {
            List<Line> lines = readAll();
            lines.add(new Line(epochMs, source, cleanSender, cleanMessage));
            write(fresh(lines, epochMs));
        }
    }

    public List<Line> lines(long now) {
        synchronized (lock) {
            return List.copyOf(fresh(readAll(), now));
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
            write(fresh(readAll(), now));
        }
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
            return new ArrayList<>();
        }
        for (String raw : rawLines) {
            String[] parts = raw.split("\t", 4);
            if (parts.length < 4) {
                continue;
            }
            if (!"mc".equals(parts[1]) && !"dc".equals(parts[1])) {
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

    private void write(List<Line> lines) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            List<String> rows = new ArrayList<>();
            for (Line line : lines) {
                rows.add(line.epochMs() + "\t" + line.source() + "\t" + line.sender() + "\t" + line.message());
            }
            String joined = String.join("\n", rows);
            if (!rows.isEmpty()) {
                joined = joined + "\n";
            }
            Files.writeString(tmp, joined, StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException ex) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            // keep the previous file; the next append tries again
        }
    }

    private static int utf8Size(List<Line> lines) {
        int size = 0;
        for (Line line : lines) {
            String row = line.epochMs() + "\t" + line.source() + "\t" + line.sender() + "\t" + line.message() + "\n";
            size += row.getBytes(StandardCharsets.UTF_8).length;
        }
        return size;
    }
}
