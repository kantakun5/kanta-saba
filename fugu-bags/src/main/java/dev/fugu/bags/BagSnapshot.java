package dev.fugu.bags;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.configuration.file.YamlConfiguration;

/** Immutable main-thread bag store snapshot and sequenced atomic file writer. */
final class BagSnapshot {
    private BagSnapshot() {}

    record SlotRecord(int index, long count, String itemBytes) {
        SlotRecord {
            itemBytes = Objects.requireNonNullElse(itemBytes, "");
        }
    }

    record BagRecord(
            UUID id,
            BagRarity rarity,
            int generation,
            long revision,
            BagInstance.Lock lock,
            String lockReason,
            List<SlotRecord> slots) {
        BagRecord {
            Objects.requireNonNull(id, "id");
            rarity = rarity == null ? BagRarity.COMMON : rarity;
            lock = lock == null ? BagInstance.Lock.NONE : lock;
            lockReason = Objects.requireNonNullElse(lockReason, "");
            slots = slots == null ? List.of() : List.copyOf(slots);
        }
    }

    record StoreSnapshot(long sequence, List<BagRecord> bags, long loadGeneration) {
        StoreSnapshot {
            bags = bags == null ? List.of() : List.copyOf(bags);
        }

        /** Legacy/test constructor without a load generation (generation {@code 0}). */
        StoreSnapshot(long sequence, List<BagRecord> bags) {
            this(sequence, bags, 0L);
        }
    }

    static String renderYaml(StoreSnapshot snapshot) {
        YamlConfiguration yaml = new YamlConfiguration();
        if (snapshot != null) {
            for (BagRecord bag : snapshot.bags()) {
                String base = "bags." + bag.id();
                yaml.set(base + ".rarity", bag.rarity().name());
                yaml.set(base + ".generation", bag.generation());
                yaml.set(base + ".revision", bag.revision());
                yaml.set(base + ".lock", bag.lock().name());
                yaml.set(base + ".lock-reason", bag.lockReason());
                for (SlotRecord slot : bag.slots()) {
                    if (slot.count() <= 0L || slot.itemBytes().isEmpty()) {
                        continue;
                    }
                    String row = base + ".slots." + slot.index();
                    yaml.set(row + ".count", slot.count());
                    yaml.set(row + ".item-bytes", slot.itemBytes());
                }
            }
        }
        String rendered = yaml.saveToString();
        return rendered == null || rendered.isBlank() ? "{}\n" : rendered;
    }

    /** Temp-file replace step. Implementations must move atomically or fail with {@link IOException}. */
    @FunctionalInterface
    interface AtomicMover {
        void move(Path from, Path to) throws IOException;
    }

    private static void moveAtomically(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    static void writeAtomically(Path target, String content) throws IOException {
        writeAtomically(target, content, BagSnapshot::moveAtomically);
    }

    /**
     * Writes {@code content} to a sibling temp file, forces it durably, then atomically replaces
     * {@code target}.
     *
     * <p>B-271/LB01: when the atomic move is unsupported or fails, this fails instead of falling
     * back to a non-atomic overwrite, so the previous target content stays intact. The temp file
     * is written through a {@link FileChannel} and {@code force(true)} completes before the
     * atomic move, so the replaced target is never a merely buffered, unforced write.
     */
    static void writeAtomically(Path target, String content, AtomicMover mover) throws IOException {
        Path abs = target.toAbsolutePath();
        Path dir = abs.getParent();
        if (dir == null) {
            throw new IllegalStateException(target + " has no parent directory");
        }
        Files.createDirectories(dir);
        Path tmp = dir.resolve(abs.getFileName().toString() + ".tmp");
        try {
            byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel =
                    FileChannel.open(
                            tmp,
                            StandardOpenOption.CREATE,
                            StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            mover.move(tmp, abs);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    static Set<String> loadLines(Path file) throws IOException {
        if (file == null || !Files.exists(file)) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                out.add(trimmed);
            }
        }
        return out.isEmpty() ? Set.of() : Set.copyOf(out);
    }

    static String formatLines(Set<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return "";
        }
        List<String> sorted = new ArrayList<>();
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                sorted.add(id.trim());
            }
        }
        sorted.sort(Comparator.naturalOrder());
        return sorted.isEmpty() ? "" : String.join("\n", sorted) + "\n";
    }

    /** Single-writer gate that skips stale snapshots and serializes atomic replacements. */
    static final class SequencedFileWriter {
        private final Path target;
        private final Object writeLock = new Object();
        private long lastWrittenSeq = 0L;

        SequencedFileWriter(Path target) {
            this.target = Objects.requireNonNull(target, "target");
        }

        boolean writeIfNewer(long sequence, Supplier<String> contentSupplier) throws IOException {
            synchronized (writeLock) {
                if (sequence <= lastWrittenSeq) {
                    return false;
                }
                writeAtomically(target, contentSupplier.get());
                lastWrittenSeq = sequence;
                return true;
            }
        }

        long lastWrittenSeq() {
            synchronized (writeLock) {
                return lastWrittenSeq;
            }
        }
    }
}
