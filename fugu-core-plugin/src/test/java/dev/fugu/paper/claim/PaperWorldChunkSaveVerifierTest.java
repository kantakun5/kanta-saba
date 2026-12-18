package dev.fugu.paper.claim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.delivery.WorldChunkSaveVerifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PaperWorldChunkSaveVerifierTest {
    @TempDir Path temp;

    private static String diamondFingerprint() {
        String pdcSha = CanonicalSlotFingerprint.customPdcFingerprintSha256(
                Map.of("fugu:claim_attempt_id", "claim-x"));
        return CanonicalSlotFingerprint.fingerprintHex(
                new CanonicalSlotFingerprint.SlotTuple(
                        0, "minecraft:diamond", 2, "claim-x", "", "", "", "", pdcSha));
    }

    private Path writeRegion() throws Exception {
        Map<String, Object> custom = new LinkedHashMap<>();
        custom.put("fugu:claim_attempt_id", "claim-x");
        Map<String, Object> components = new LinkedHashMap<>();
        components.put("minecraft:custom_data", custom);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("Slot", (byte) 0);
        item.put("id", "minecraft:diamond");
        item.put("count", 2);
        item.put("components", components);
        Map<String, Object> chest = new LinkedHashMap<>();
        chest.put("x", 5);
        chest.put("y", 64);
        chest.put("z", 5);
        chest.put("id", "minecraft:chest");
        chest.put("Items", List.of(item));
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("block_entities", List.of(chest));

        byte[] compressed = NbtTestWriter.gzip(NbtTestWriter.writeRoot(root));
        byte[] region = new byte[8192 + 4096];
        int headerOffset = 0; // chunk (0,0)
        region[headerOffset] = 0;
        region[headerOffset + 1] = 0;
        region[headerOffset + 2] = 2; // sector offset 2
        region[headerOffset + 3] = 1; // sector count
        int start = 8192;
        int length = compressed.length + 1;
        region[start] = (byte) (length >>> 24);
        region[start + 1] = (byte) (length >>> 16);
        region[start + 2] = (byte) (length >>> 8);
        region[start + 3] = (byte) length;
        region[start + 4] = 1; // gzip
        System.arraycopy(compressed, 0, region, start + 5, compressed.length);

        Path regionFile = temp.resolve("region").resolve("r.0.0.mca");
        Files.createDirectories(regionFile.getParent());
        Files.write(regionFile, region);
        Files.setLastModifiedTime(regionFile, FileTime.from(Instant.parse("2026-12-14T00:00:00Z")));
        return regionFile;
    }

    @Test
    void provesExactDiskReadBackWithCanonicalProofId() throws Exception {
        writeRegion();
        String fp = diamondFingerprint();
        var request = new WorldChunkSaveVerifier.ChunkSaveRequest(
                "minion-sell-1", "world", 0, 0, "5,64,5", Map.of(0, fp));
        var proof = PaperWorldChunkSaveVerifier.proveFromDisk(temp, request).orElseThrow();
        String afterString = "0=" + fp;
        long mtime = Files.getLastModifiedTime(temp.resolve("region").resolve("r.0.0.mca")).toMillis();
        assertEquals(
                WorldChunkSaveVerifier.computeSaveProofId(
                        "minion-sell-1", "world", 0, 0, "5,64,5", afterString, mtime),
                proof.saveProofId());
        assertEquals(mtime, proof.regionFileMtimeMs());
        assertTrue(proof.isConfirmed());
    }

    @Test
    void mismatchedFingerprintOrWrongChunkYieldsNoProof() throws Exception {
        writeRegion();
        var mismatch = new WorldChunkSaveVerifier.ChunkSaveRequest(
                "minion-sell-1", "world", 0, 0, "5,64,5", Map.of(0, "f".repeat(64)));
        assertTrue(PaperWorldChunkSaveVerifier.proveFromDisk(temp, mismatch).isEmpty());

        var wrongChunk = new WorldChunkSaveVerifier.ChunkSaveRequest(
                "minion-sell-1", "world", 1, 0, "5,64,5", Map.of(0, diamondFingerprint()));
        assertTrue(PaperWorldChunkSaveVerifier.proveFromDisk(temp, wrongChunk).isEmpty());

        var missingRegion = new WorldChunkSaveVerifier.ChunkSaveRequest(
                "minion-sell-1", "world", 0, 0, "5,64,5", Map.of(0, diamondFingerprint()));
        assertTrue(PaperWorldChunkSaveVerifier.proveFromDisk(
                temp.resolve("no-such-world"), missingRegion).isEmpty());
    }

    @Test
    void absentBlockEntityNeverProvesAllEmptyExpectation() throws Exception {
        writeRegion();
        // Target position has no block entity on disk; even an all-empty-slots expectation
        // must fail closed instead of reading the absent BE as an empty image.
        var absentRequest = new WorldChunkSaveVerifier.ChunkSaveRequest(
                "minion-sell-1", "world", 0, 0, "7,64,7",
                Map.of(0, CanonicalSlotFingerprint.emptyFingerprint(0)));
        assertTrue(PaperWorldChunkSaveVerifier.proveFromDisk(temp, absentRequest).isEmpty());

        // Helper contract: absent BE -> Optional.empty(); present BE -> present fingerprints.
        Map<String, Object> chest = new LinkedHashMap<>();
        chest.put("x", 5);
        chest.put("y", 64);
        chest.put("z", 5);
        chest.put("id", "minecraft:chest");
        chest.put("Items", List.of());
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("block_entities", List.of(chest));
        var present = PaperWorldChunkSaveVerifier.blockEntityFingerprints(root, 5, 64, 5);
        assertTrue(present.isPresent());
        assertTrue(present.get().isEmpty());
        assertTrue(PaperWorldChunkSaveVerifier.blockEntityFingerprints(root, 7, 64, 7).isEmpty());
        assertTrue(PaperWorldChunkSaveVerifier.blockEntityFingerprints(
                new LinkedHashMap<>(), 5, 64, 5).isEmpty());
    }
}
