package dev.fugu.minion;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Append-only hash-chained JSONL ledger (B-302 R6-B6/R8-B). Every entry carries the header
 * {@code {restoreGenerationId, seq, prevHash, thisHash}}; {@code thisHash} chains over the previous
 * entry hash, the sequence, the restore generation and the raw payload. Appends are fsynced before
 * the caller may treat the entry as durable. Any chain break, sequence gap, generation mismatch or
 * unreadable line fails the whole load closed (no partial entries are exposed).
 */
final class ChainedLedger {

    record Entry(long seq, String payloadJson, String thisHash) {}

    record LoadResult(List<Entry> entries, String headHash, long headSeq, String errorOrNull) {
        boolean ok() {
            return errorOrNull == null;
        }

        static LoadResult failure(String error) {
            return new LoadResult(List.of(), genesisHash(""), 0L, error);
        }
    }

    private final Path file;
    private final String restoreGenerationId;
    private long headSeq;
    private String headHash;

    ChainedLedger(Path file, String restoreGenerationId) {
        this.file = file;
        this.restoreGenerationId = restoreGenerationId;
        this.headHash = genesisHash(restoreGenerationId);
    }

    Path file() {
        return file;
    }

    String restoreGenerationId() {
        return restoreGenerationId;
    }

    synchronized long headSeq() {
        return headSeq;
    }

    synchronized String headHash() {
        return headHash;
    }

    static String genesisHash(String restoreGenerationId) {
        return Hashes.sha256Hex("fugu-ledger-genesis|v1|" + restoreGenerationId);
    }

    static String hashEntry(String prevHash, long seq, String restoreGenerationId, String payloadJson) {
        return Hashes.sha256Hex(prevHash + "|" + seq + "|" + restoreGenerationId + "|" + payloadJson);
    }

    /** Re-reads and verifies the whole chain; on failure the head is left untouched and error is set. */
    synchronized LoadResult reload() {
        LoadResult result = load(file, restoreGenerationId);
        if (result.ok()) {
            headSeq = result.headSeq();
            headHash = result.headHash();
        }
        return result;
    }

    /** Verifies the file without mutating this instance's head. */
    LoadResult verify() {
        return load(file, restoreGenerationId);
    }

    synchronized Entry append(String payloadJson) throws IOException {
        if (payloadJson == null || !payloadJson.stripLeading().startsWith("{")) {
            throw new IOException("ledger payload must be a JSON object");
        }
        LoadResult current = reload();
        if (!current.ok()) {
            throw new IOException("ledger corrupt: " + current.errorOrNull());
        }
        long seq = headSeq + 1L;
        String prev = headHash;
        String hash = hashEntry(prev, seq, restoreGenerationId, payloadJson);
        String line =
                new JsonMini.Obj()
                        .put("restoreGenerationId", restoreGenerationId)
                        .putLong("seq", seq)
                        .put("prevHash", prev)
                        .put("thisHash", hash)
                        .putRaw("payload", payloadJson)
                        .build()
                        + "\n";
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (FileOutputStream out = new FileOutputStream(file.toFile(), true)) {
            out.write(line.getBytes(StandardCharsets.UTF_8));
            out.flush();
            out.getChannel().force(true);
        }
        headSeq = seq;
        headHash = hash;
        return new Entry(seq, payloadJson, hash);
    }

    static LoadResult load(Path file, String expectedRestoreGenerationId) {
        if (file == null || !Files.isRegularFile(file)) {
            return new LoadResult(List.of(), genesisHash(expectedRestoreGenerationId), 0L, null);
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return LoadResult.failure("unreadable: " + ex.getMessage());
        }
        ArrayList<Entry> entries = new ArrayList<>();
        String prevHash = genesisHash(expectedRestoreGenerationId);
        long expectSeq = 1L;
        for (String raw : lines) {
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty()) {
                return LoadResult.failure("blank line at seq " + expectSeq);
            }
            String gen = JsonMini.extractString(line, "restoreGenerationId");
            Long seq = JsonMini.extractLong(line, "seq");
            String prev = JsonMini.extractString(line, "prevHash");
            String hash = JsonMini.extractString(line, "thisHash");
            String payload = JsonMini.extractRawValue(line, "payload");
            if (gen == null
                    || seq == null
                    || prev == null
                    || hash == null
                    || payload == null
                    || payload.isBlank()) {
                return LoadResult.failure("malformed entry at seq " + expectSeq);
            }
            if (expectedRestoreGenerationId != null && !expectedRestoreGenerationId.equals(gen)) {
                return LoadResult.failure("restore generation mismatch at seq " + expectSeq);
            }
            if (seq.longValue() != expectSeq) {
                return LoadResult.failure("sequence gap: expected " + expectSeq + " got " + seq);
            }
            if (!prevHash.equals(prev)) {
                return LoadResult.failure("prevHash chain break at seq " + expectSeq);
            }
            String recomputed = hashEntry(prev, seq, gen, payload);
            if (!recomputed.equals(hash)) {
                return LoadResult.failure("thisHash mismatch at seq " + expectSeq);
            }
            entries.add(new Entry(seq, payload, hash));
            prevHash = hash;
            expectSeq++;
        }
        return new LoadResult(List.copyOf(entries), prevHash, entries.size(), null);
    }
}
