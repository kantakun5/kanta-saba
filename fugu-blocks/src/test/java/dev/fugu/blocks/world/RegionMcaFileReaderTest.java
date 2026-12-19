package dev.fugu.blocks.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.db.BlocksDbTestSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Round 2 N-2: real {@code .mca} bytes through {@link RegionMcaFileReader} — sector header,
 * zlib/gzip chunk, signed BYTE section-Y uniqueness, {@code block_states} palette/bit-pack
 * decode at the target coordinate, and chunk-PDC mirror ({@code mirror_gen}/{@code intent_id})
 * decode via {@code ChunkPdcCodec}. Normal match, block mismatch, PDC mismatch and corrupt
 * files must prove/fail closed exactly as observed; nothing is proved from expectations.
 */
class RegionMcaFileReaderTest {

    @TempDir
    Path tempDir;

    private static final String WORLD = BlocksDbTestSupport.WORLD1;

    private WorldCell cell(int x, int y, int z) {
        return new WorldCell(WORLD, x, y, z);
    }

    @Test
    void zlibChunkWithPdcMirrorProvesThreePointsFromDisk() throws Exception {
        Path world = tempDir.resolve("w-match");
        WorldCell cell = cell(3, 64, 5);
        McaTestFixtures.writeRegionChunk(world, cell, "minecraft:stone", 9L, "intent-1");

        RegionMcaFileReader.ChunkObservation observed =
                RegionMcaFileReader.observe(world, cell);
        assertTrue(observed.chunkPresent());
        assertTrue(observed.chunkPosMatches());
        assertTrue(observed.sectionProved(), "violations: " + observed.sectionViolations());
        assertEquals("minecraft:stone", observed.observedBlockData());
        assertEquals(Long.valueOf(9L), observed.observedMirrorGen());
        assertEquals("intent-1", observed.observedIntentId());
        assertTrue(observed.pdcDecoded());
        assertTrue(observed.threePointsProved(9L, "intent-1", "minecraft:stone"));

        RegionMcaFileReader.Verification verification = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 9L, "intent-1", "minecraft:stone");
        assertTrue(verification.proved(), "violations: " + verification.violations());

        // The proof factory accepts only this real observation, never expectations alone.
        RegionMcaProof proof = RegionMcaProof.successAfterImageFromReader(
                observed, 9L, "intent-1", "minecraft:stone");
        assertTrue(proof.threePointsProved());
        assertTrue(proof.observedBlockMatches());
        assertTrue(proof.observedMirrorGenMatches());
        assertTrue(proof.observedIntentMatches());
        assertThrows(IllegalArgumentException.class, () -> RegionMcaProof.successAfterImage(
                0, 0, 9L, "intent-1", "minecraft:stone",
                new RegionMcaProof.ObservedProof(false, true, true)),
                "an unobserved block match must never mint a contract-I proof");
    }

    @Test
    void gzipChunkAndNegativeYSectionDecodeExactly() throws Exception {
        Path world = tempDir.resolve("w-gzip-negative");
        WorldCell cell = cell(-3, -17, 12);
        McaTestFixtures.writeRegionChunk(
                world, cell, "minecraft:dirt", 4L, "intent-neg", null, true);

        RegionMcaFileReader.Verification verification = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 4L, "intent-neg", "minecraft:dirt");
        assertTrue(verification.proved(), "violations: " + verification.violations());
        assertEquals(-2, McaSectionVerifier.sectionYForBlockY(-17));
        assertEquals("minecraft:dirt", verification.observation().observedBlockData());
    }

    @Test
    void blockDataWithPropertiesMatchesOrderInsensitively() throws Exception {
        Path world = tempDir.resolve("w-props");
        WorldCell cell = cell(1, 64, 1);
        McaTestFixtures.writeRegionChunk(
                world, cell, "minecraft:oak_stairs[facing=north,half=bottom]", 3L, "intent-props");

        RegionMcaFileReader.Verification verification = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 3L, "intent-props",
                        "minecraft:oak_stairs[half=bottom,facing=north]");
        assertTrue(verification.proved(), "violations: " + verification.violations());
        assertTrue(RegionMcaFileReader.blockDataMatches(
                "minecraft:oak_stairs[half=bottom,facing=north]",
                verification.observation().observedBlockData()));
    }

    @Test
    void blockMismatchFailsClosedAndCannotMintProof() throws Exception {
        Path world = tempDir.resolve("w-block-mismatch");
        WorldCell cell = cell(3, 64, 5);
        McaTestFixtures.writeRegionChunk(world, cell, "minecraft:stone", 9L, "intent-1");

        RegionMcaFileReader.Verification verification = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 9L, "intent-1", "minecraft:dirt");
        assertFalse(verification.proved());
        assertTrue(verification.violations().stream()
                .anyMatch(v -> v.contains("observed block does not match")));
        assertEquals("minecraft:stone", verification.observation().observedBlockData());
        assertThrows(IllegalArgumentException.class, () -> RegionMcaProof
                .successAfterImageFromReader(
                        verification.observation(), 9L, "intent-1", "minecraft:dirt"));
    }

    @Test
    void pdcMirrorAndIntentMismatchFailClosed() throws Exception {
        Path world = tempDir.resolve("w-pdc-mismatch");
        WorldCell cell = cell(3, 64, 5);
        McaTestFixtures.writeRegionChunk(world, cell, "minecraft:stone", 9L, "intent-actual");

        RegionMcaFileReader.Verification wrongMirror = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 10L, "intent-actual", "minecraft:stone");
        assertFalse(wrongMirror.proved());
        assertTrue(wrongMirror.violations().stream()
                .anyMatch(v -> v.contains("mirror_gen does not match")));
        assertEquals(Long.valueOf(9L), wrongMirror.observation().observedMirrorGen());

        RegionMcaFileReader.Verification wrongIntent = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 9L, "intent-expected", "minecraft:stone");
        assertFalse(wrongIntent.proved());
        assertTrue(wrongIntent.violations().stream()
                .anyMatch(v -> v.contains("intent_id does not match")));
        assertEquals("intent-actual", wrongIntent.observation().observedIntentId());
    }

    @Test
    void pdcWithNonEmptyPayloadPartsDecodesThroughChunkPdcCodec() throws Exception {
        Path world = tempDir.resolve("w-pdc-parts");
        WorldCell cell = cell(2, 64, 2);
        McaTestFixtures.writeRegionChunk(
                world, cell, "minecraft:stone", 6L, "intent-parts",
                "{\"cells\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8), false);

        RegionMcaFileReader.Verification verification = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 6L, "intent-parts", "minecraft:stone");
        assertTrue(verification.proved(), "violations: " + verification.violations());
        assertTrue(verification.observation().pdcDecoded());
    }

    @Test
    void corruptAndAbsentFilesFailClosed() throws Exception {
        WorldCell cell = cell(3, 64, 5);

        // Absent region file: observation error, verification not proved, no throw.
        Path absentWorld = tempDir.resolve("w-absent");
        RegionMcaFileReader.Verification absent = RegionMcaFileReader
                .verifySuccessAfterImage(absentWorld, cell, 9L, "intent-1", "minecraft:stone");
        assertFalse(absent.proved());
        assertFalse(absent.observation().chunkPresent());

        // Garbage bytes where a region file should be.
        Path garbageWorld = tempDir.resolve("w-garbage");
        McaTestFixtures.writeRegionChunk(garbageWorld, cell, "minecraft:stone", 9L, "intent-1");
        Path region = RegionMcaFileReader.regionFile(garbageWorld, cell.chunkX(), cell.chunkZ());
        Files.write(region, "definitely not an mca file".getBytes(
                java.nio.charset.StandardCharsets.UTF_8));
        RegionMcaFileReader.Verification garbage = RegionMcaFileReader
                .verifySuccessAfterImage(garbageWorld, cell, 9L, "intent-1", "minecraft:stone");
        assertFalse(garbage.proved());
        assertFalse(garbage.observation().chunkPresent());

        // Structurally valid region whose chunk payload decompresses to non-NBT bytes.
        Path corruptWorld = tempDir.resolve("w-corrupt-payload");
        McaTestFixtures.writeRegionChunk(corruptWorld, cell, "minecraft:stone", 9L, "intent-1");
        Path corruptRegion = RegionMcaFileReader.regionFile(
                corruptWorld, cell.chunkX(), cell.chunkZ());
        byte[] bytes = Files.readAllBytes(corruptRegion);
        // Flip compressed payload bytes so zlib/NBT parsing must fail closed.
        for (int i = 8192 + 5; i < Math.min(bytes.length, 8192 + 64); i++) {
            bytes[i] = (byte) 0xA5;
        }
        Files.write(corruptRegion, bytes);
        RegionMcaFileReader.Verification corrupt = RegionMcaFileReader
                .verifySuccessAfterImage(corruptWorld, cell, 9L, "intent-1", "minecraft:stone");
        assertFalse(corrupt.proved(), "corrupt chunk payload must never prove");
        assertThrows(RegionMcaFileReader.McaReadException.class,
                () -> RegionMcaFileReader.readChunk(corruptRegion, cell));
    }

    @Test
    void pdcIndexForDifferentChunkCoordinatesFailsClosed() throws Exception {
        // S2R3-1 P2-5: the sector, xPos/zPos and block all belong to the requested
        // cell, and the PDC payload decodes cleanly — but the PDC index names a
        // different chunk, so the three-point proof must still fail closed.
        Path world = tempDir.resolve("w-pdc-wrong-chunk");
        WorldCell cell = cell(3, 64, 5);
        McaTestFixtures.writeRegionChunkWithPdcChunkCoords(
                world, cell, "minecraft:stone", 9L, "intent-1",
                cell.chunkX() + 1, cell.chunkZ());

        RegionMcaFileReader.Verification verification = RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 9L, "intent-1", "minecraft:stone");
        assertFalse(verification.proved(),
                "another chunk's PDC index must never prove this chunk");
        assertTrue(verification.observation().chunkPresent());
        assertTrue(verification.observation().chunkPosMatches());
        assertEquals("minecraft:stone", verification.observation().observedBlockData());
        assertFalse(verification.observation().pdcDecoded());
        assertTrue(verification.violations().stream()
                        .anyMatch(v -> v.contains("chunk PDC index coordinates mismatch")),
                "violations: " + verification.violations());
        assertThrows(IllegalArgumentException.class, () -> RegionMcaProof
                .successAfterImageFromReader(
                        verification.observation(), 9L, "intent-1", "minecraft:stone"));
    }

    @Test
    void liveBlockVerificationIgnoresPdcButStillRequiresDiskBlock() throws Exception {
        Path world = tempDir.resolve("w-live");
        WorldCell cell = cell(4, 64, 4);
        McaTestFixtures.writeRegionChunk(world, cell, "minecraft:redstone_block", 0L, "intent-live");

        assertTrue(RegionMcaFileReader.verifyLiveBlock(world, cell, "minecraft:redstone_block")
                .proved());
        assertFalse(RegionMcaFileReader.verifyLiveBlock(world, cell, "minecraft:stone").proved());
        // Full three-point verification with a wrong mirror still fails even though
        // the live block matches (mirror/intent are never guessed for restore).
        assertFalse(RegionMcaFileReader
                .verifySuccessAfterImage(world, cell, 5L, "intent-live", "minecraft:redstone_block")
                .proved());
    }
}
