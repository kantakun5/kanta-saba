package dev.fugu.discord.hub.summary;

import java.util.List;
import java.util.Optional;

/** One summary while the absence start, the log tail, and the time window stay the same. */
public final class SummaryCache {
    private volatile Entry entry;

    public Optional<List<String>> get(long now, long rangeStart, long newestTs, int count, long windowMs) {
        Entry current = entry;
        if (current == null || windowMs <= 0) {
            return Optional.empty();
        }
        if (now - current.createdAt > windowMs) {
            return Optional.empty();
        }
        if (current.rangeStart != rangeStart || current.newestTs != newestTs || current.count != count) {
            return Optional.empty();
        }
        return Optional.of(current.lines);
    }

    public Optional<List<String>> peek(long now, long rangeStart, long windowMs) {
        Entry current = entry;
        if (current == null || windowMs <= 0) {
            return Optional.empty();
        }
        if (now - current.createdAt > windowMs) {
            return Optional.empty();
        }
        if (current.rangeStart != rangeStart) {
            return Optional.empty();
        }
        return Optional.of(current.lines);
    }

    public void put(long now, long rangeStart, long newestTs, int count, List<String> lines) {
        entry = new Entry(now, rangeStart, newestTs, count, List.copyOf(lines));
    }

    private record Entry(long createdAt, long rangeStart, long newestTs, int count, List<String> lines) {}
}
