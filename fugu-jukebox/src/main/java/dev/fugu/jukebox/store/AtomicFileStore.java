package dev.fugu.jukebox.store;

import dev.fugu.jukebox.core.protocol.StrictJson;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Crash-atomic UTF-8 / binary / StrictJson file persistence helper.
 * Writes to a sibling temporary file, fsyncs, and atomically replaces the target.
 */
public final class AtomicFileStore {
    private AtomicFileStore() {
    }

    public static void writeBytesAtomic(Path target, byte[] bytes) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(bytes, "bytes");
        Path abs = target.toAbsolutePath().normalize();
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = (parent != null ? parent : Path.of("."))
                .resolve(abs.getFileName() + ".tmp." + UUID.randomUUID());
        boolean moved = false;
        try {
            try (FileChannel ch = FileChannel.open(
                    tmp,
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
            )) {
                ByteBuffer buf = ByteBuffer.wrap(bytes);
                while (buf.hasRemaining()) {
                    ch.write(buf);
                }
                ch.force(true);
            }
            try {
                Files.move(tmp, abs, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    public static void writeUtf8Atomic(Path target, String content) throws IOException {
        Objects.requireNonNull(content, "content");
        writeBytesAtomic(target, content.getBytes(StandardCharsets.UTF_8));
    }

    public static void writeJsonObjectAtomic(Path target, Map<String, Object> obj) throws IOException {
        Objects.requireNonNull(obj, "obj");
        writeBytesAtomic(target, StrictJson.stringifyUtf8(obj));
    }

    public static Map<String, Object> readJsonObject(Path source) throws IOException {
        Objects.requireNonNull(source, "source");
        byte[] bytes = Files.readAllBytes(source);
        try {
            return StrictJson.parseObjectUtf8(bytes);
        } catch (IllegalArgumentException e) {
            throw new IOException("Corrupt JSON file " + source.getFileName() + ": " + e.getMessage(), e);
        }
    }

    /**
     * Writes newline-delimited StrictJson objects atomically so large collections
     * are never bounded by StrictJson's per-array 128-element protocol cap.
     */
    public static void writeNdjsonAtomic(Path target, List<Map<String, Object>> records) throws IOException {
        Objects.requireNonNull(records, "records");
        StringBuilder sb = new StringBuilder(Math.max(128, records.size() * 128));
        for (Map<String, Object> rec : records) {
            sb.append(StrictJson.stringify(rec)).append('\n');
        }
        writeUtf8Atomic(target, sb.toString());
    }

    public static List<Map<String, Object>> readNdjson(Path source) throws IOException {
        Objects.requireNonNull(source, "source");
        if (!Files.isRegularFile(source)) {
            return List.of();
        }
        byte[] raw = Files.readAllBytes(source);
        String content;
        try {
            content = StrictJson.decodeStrictUtf8(raw);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid UTF-8 in " + source.getFileName(), e);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        int start = 0;
        int len = content.length();
        int lineNo = 0;
        while (start < len) {
            int nl = content.indexOf('\n', start);
            int end = nl < 0 ? len : nl;
            String line = content.substring(start, end).trim();
            start = nl < 0 ? len : nl + 1;
            lineNo++;
            if (line.isEmpty()) {
                continue;
            }
            try {
                out.add(StrictJson.parseObject(line));
            } catch (IllegalArgumentException e) {
                throw new IOException(
                        "Invalid StrictJson record at " + source.getFileName() + ":" + lineNo + ": " + e.getMessage(),
                        e
                );
            }
        }
        return out;
    }

    public static void moveFileAtomic(Path source, Path target) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");
        Path absTarget = target.toAbsolutePath().normalize();
        Path parent = absTarget.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try {
            Files.move(source, absTarget, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, absTarget, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
