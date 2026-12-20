package dev.fugu.minion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * One-record-per-file durable records with a hash-chain header (B-302 R6-B6): each rewrite
 * increments {@code seq}, chains {@code prevHash} to the previous {@code thisHash}, and stamps the
 * shared {@code restoreGenerationId}. Writes are temp-file + fsync + atomic replace. Reads recompute
 * {@code payloadHash} and {@code thisHash}; any mismatch is corruption (fail-closed).
 */
final class ChainedRecordFile {
    private ChainedRecordFile() {}

    record Header(long seq, String prevHash, String thisHash, String payloadHash, String restoreGenerationId) {}

    record Parsed(Header header, String payloadJson) {}

    static final Header GENESIS = new Header(0L, "", "", "", "");

    static Header genesis(String restoreGenerationId) {
        return new Header(0L, ChainedLedger.genesisHash(restoreGenerationId), "", "", restoreGenerationId);
    }

    static String payloadHash(String payloadJson) {
        return Hashes.sha256Hex(payloadJson);
    }

    static String thisHash(String prevHash, long seq, String restoreGenerationId, String payloadHash) {
        return Hashes.sha256Hex(prevHash + "|" + seq + "|" + restoreGenerationId + "|" + payloadHash);
    }

    /** Writes {@code payloadJson} as the successor of {@code prev}; returns the new header. */
    static Header write(Path file, String restoreGenerationId, Header prev, String payloadJson) throws IOException {
        long seq = prev.seq() + 1L;
        String pHash = payloadHash(payloadJson);
        // Genesis header (seq 0) carries the genesis hash in prevHash; later writes chain on thisHash.
        String chainPrev = prev.seq() == 0L ? prev.prevHash() : prev.thisHash();
        String tHash = thisHash(chainPrev, seq, restoreGenerationId, pHash);
        String content =
                new JsonMini.Obj()
                        .put("restoreGenerationId", restoreGenerationId)
                        .putLong("seq", seq)
                        .put("prevHash", chainPrev)
                        .put("thisHash", tHash)
                        .put("payloadHash", pHash)
                        .putRaw("payload", payloadJson)
                        .build();
        DurableFiles.writeAtomic(file, content);
        return new Header(seq, chainPrev, tHash, pHash, restoreGenerationId);
    }

    /** Reads and verifies one record file. Throws {@link IOException} on any corruption. */
    static Parsed read(Path file, String expectedRestoreGenerationId) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        String gen = JsonMini.extractString(text, "restoreGenerationId");
        Long seq = JsonMini.extractLong(text, "seq");
        String prev = JsonMini.extractString(text, "prevHash");
        String hash = JsonMini.extractString(text, "thisHash");
        String pHash = JsonMini.extractString(text, "payloadHash");
        String payload = JsonMini.extractRawValue(text, "payload");
        if (gen == null
                || seq == null
                || seq < 1L
                || prev == null
                || hash == null
                || pHash == null
                || payload == null
                || !payload.stripLeading().startsWith("{")) {
            throw new IOException("malformed chained record: " + file);
        }
        if (expectedRestoreGenerationId != null && !expectedRestoreGenerationId.equals(gen)) {
            throw new IOException("restore generation mismatch: " + file);
        }
        if (!pHash.equals(payloadHash(payload))) {
            throw new IOException("payloadHash mismatch: " + file);
        }
        if (!hash.equals(thisHash(prev, seq, gen, pHash))) {
            throw new IOException("thisHash mismatch: " + file);
        }
        if (seq == 1L && !ChainedLedger.genesisHash(gen).equals(prev)) {
            throw new IOException("genesis prevHash mismatch: " + file);
        }
        return new Parsed(new Header(seq, prev, hash, pHash, gen), payload);
    }
}
