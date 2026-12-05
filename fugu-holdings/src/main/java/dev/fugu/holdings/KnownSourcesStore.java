package dev.fugu.holdings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Atomic persistence and reconciliation helpers for previously reported container chunk keys. */
final class KnownSourcesStore {
    private KnownSourcesStore() {}

    static Set<String> load(Path file) throws IOException {
        if (file == null || !Files.exists(file)) {
            return Set.of();
        }
        Set<String> loaded = new LinkedHashSet<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                loaded.add(trimmed);
            }
        }
        return loaded.isEmpty() ? Set.of() : Set.copyOf(loaded);
    }

    static String format(Set<String> sources) {
        if (sources == null || sources.isEmpty()) {
            return "";
        }
        List<String> sorted = new ArrayList<>();
        for (String source : sources) {
            if (source != null && !source.isBlank()) {
                sorted.add(source.trim());
            }
        }
        sorted.sort(Comparator.naturalOrder());
        return sorted.isEmpty() ? "" : String.join("\n", sorted) + "\n";
    }

    static void saveAtomically(Path file, Set<String> sources) throws IOException {
        Path abs = Objects.requireNonNull(file, "file").toAbsolutePath();
        Path dir = abs.getParent();
        if (dir == null) {
            throw new IllegalStateException(file + " has no parent directory");
        }
        Files.createDirectories(dir);
        Path tmp = dir.resolve(abs.getFileName().toString() + ".tmp");
        try {
            Files.writeString(tmp, format(sources), StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmp,
                        abs,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static String extractWorldName(String chunkKey) {
        if (chunkKey == null || chunkKey.isBlank()) {
            return null;
        }
        int secondColon = chunkKey.lastIndexOf(':');
        if (secondColon <= 0) {
            return null;
        }
        int firstColon = chunkKey.lastIndexOf(':', secondColon - 1);
        if (firstColon <= 0) {
            return null;
        }
        return chunkKey.substring(0, firstColon);
    }

    static List<String> findMissingWorldKeys(Set<String> reportedChunks, Set<String> activeWorldNames) {
        if (reportedChunks == null || reportedChunks.isEmpty() || activeWorldNames == null || activeWorldNames.isEmpty()) {
            return List.of();
        }
        List<String> stale = new ArrayList<>();
        for (String key : reportedChunks) {
            String world = extractWorldName(key);
            if (world != null && !activeWorldNames.contains(world)) {
                stale.add(key);
            }
        }
        return stale.isEmpty() ? List.of() : List.copyOf(stale);
    }

    static final class SequencedWriter {
        private final Path target;
        private final Object writeLock = new Object();
        private long lastWrittenSeq;

        SequencedWriter(Path target) {
            this.target = Objects.requireNonNull(target, "target");
        }

        boolean writeIfNewer(long sequence, Set<String> snapshot) throws IOException {
            synchronized (writeLock) {
                if (sequence <= lastWrittenSeq) {
                    return false;
                }
                saveAtomically(target, snapshot);
                lastWrittenSeq = sequence;
                return true;
            }
        }
    }
}
