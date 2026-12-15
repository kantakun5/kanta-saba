package dev.fugu.blocks.codec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksDbTestSupport;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Fixed vectors VEC1..VEC5 (design 2.2.0) -- byte-exact, no tolerance. */
class CanonicalSqliteCodecTest {
    @TempDir
    Path tempDir;

    /** VEC1: zero-table encoding is domain prefix + 0xFF terminator only. */
    @Test
    void vec1EmptyState() {
        byte[] bytes = CanonicalSqliteCodec.encodeState(List.of());
        assertEquals(32, bytes.length); // 30-char domain stem + NUL + 0xFF terminator
        assertEquals("03fd097f78cd6b1555b8a1f90c6c026a9830ad1e276bafcd67c4539eef23719b",
                CanonicalSqliteCodec.canonicalStateDigest(List.of()));
        assertEquals(0xFF, bytes[bytes.length - 1] & 0xFF);
    }

    /** VEC2: one table, one row, all five storage types (-0.0 normalised to +0.0). */
    @Test
    void vec2FiveTypes() {
        Object[] row = {null, -1L, -0.0d, "あ", new byte[] {0x00, (byte) 0xFF}};
        // List.of with single Object[] element needs explicit singleton list to keep array intact.
        List<CanonicalSqliteCodec.TableData> tables = List.of(
                new CanonicalSqliteCodec.TableData("t_vec", List.<Object[]>of(row)));
        assertEquals("b963503f900d69ed2f0f506273abd077e9cc7b135e4f0809216f360aaa8b7cd0",
                CanonicalSqliteCodec.canonicalStateDigest(tables));
    }

    /** VEC3: genesis chain digest for deploy-test-1 / rset-1. */
    @Test
    void vec3Genesis() {
        assertEquals("2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1",
                CanonicalSqliteCodec.genesisChainDigest("deploy-test-1", "rset-1"));
        assertEquals("2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1",
                CanonicalStateDigest.genesisChainDigest("deploy-test-1", "rset-1"));
    }

    /** The VEC4 23-column chain input (INIT_EMPTY sample). */
    private static List<Object> vec4ChainInput() {
        List<Object> cols = new ArrayList<>();
        cols.add("2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1"); // prev = VEC3
        cols.add(1L); cols.add(1L);
        cols.add("init:rset-1");
        cols.add(1L);
        cols.add("INIT_EMPTY");
        cols.add(null);
        cols.add("INIT");
        cols.add("rset-1");
        cols.add("deploy-test-1");
        cols.add(1L);
        cols.add("rset-1");
        cols.add(null); cols.add(null); cols.add(null); cols.add(null);
        cols.add(1L);
        cols.add("0".repeat(64));
        cols.add("1".repeat(64));
        cols.add("2".repeat(64));
        cols.add("3".repeat(64));
        cols.add("4".repeat(64));
        cols.add(1700000000000L);
        assertEquals(23, cols.size());
        return cols;
    }

    /** VEC4: anchor entry digest over the 23-column chain input. */
    @Test
    void vec4AnchorEntry() {
        assertEquals("c041ff7f107f95776ad5e948bd1cf9722966699b2c4f83449b5ea0ec2da51f36",
                CanonicalSqliteCodec.eventChainDigest(vec4ChainInput()));
        assertEquals("c041ff7f107f95776ad5e948bd1cf9722966699b2c4f83449b5ea0ec2da51f36",
                CanonicalStateDigest.computeEventChainDigest(vec4ChainInput()));
    }

    /** VEC5: real 22-table INIT_EMPTY-form sample (only schema_meta has one row). */
    @Test
    void vec5InitEmpty22Tables() {
        List<CanonicalSqliteCodec.TableData> tables = new ArrayList<>();
        for (String name : CanonicalStateDigest.CANONICAL_TABLES) {
            if ("schema_meta".equals(name)) {
                tables.add(new CanonicalSqliteCodec.TableData(name,
                        List.<Object[]>of(new Object[] {1L, 1L, "a".repeat(64), 1700000000000L})));
            } else {
                tables.add(new CanonicalSqliteCodec.TableData(name, List.of()));
            }
        }
        assertEquals(22, tables.size());
        assertEquals("63bc4d3171d20e746891eedc8d673a34bf293b2ae9b4f6ff6db8480c7b5e0fb6",
                CanonicalSqliteCodec.canonicalStateDigest(tables));
    }

    /** The same VEC5 state read back from a real SQLite DB must digest identically. */
    @Test
    void vec5FromRealSqlite() throws Exception {
        try (BlocksDatabase db = BlocksDatabase.open(tempDir.resolve("vec5.db"))) {
            BlocksSchemaDdl.applySchema(db.connection());
            BlocksDbTestSupport.exec(db.connection(),
                    "INSERT INTO schema_meta(id, version, schema_sha256, applied_at) VALUES (1, 1, ?, 1700000000000)",
                    "a".repeat(64));
            assertEquals("63bc4d3171d20e746891eedc8d673a34bf293b2ae9b4f6ff6db8480c7b5e0fb6",
                    CanonicalStateDigest.computeCanonicalStateDigest(db.connection()));
            assertEquals(22, CanonicalStateDigest.readCanonicalProjection(db.connection()).size());
        }
    }

    /** 23-column chain input vs 24-column stored record around the VEC4 entry. */
    @Test
    void stored24VersusChain23() {
        String vec4Digest = "c041ff7f107f95776ad5e948bd1cf9722966699b2c4f83449b5ea0ec2da51f36";
        String genesis = "2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1";
        CanonicalStateDigest.AnchorCheckpoint checkpoint = new CanonicalStateDigest.AnchorCheckpoint(
                1L, 1L, "init:rset-1", 1L, "INIT_EMPTY", null, "INIT", "rset-1", "deploy-test-1", 1L,
                "rset-1", null, null, null, null, 1L,
                "0".repeat(64), vec4Digest, genesis,
                "1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64), 1700000000000L);
        assertEquals(23, checkpoint.chainInput23().size());
        assertEquals(24, checkpoint.stored24().size());
        assertTrue(checkpoint.verifyEventChainDigest());
        assertEquals(vec4Digest, checkpoint.computeEventChainDigest());
        // storedEquals tolerates Integer vs Long for the same integral value.
        CanonicalStateDigest.AnchorCheckpoint same = new CanonicalStateDigest.AnchorCheckpoint(
                1, 1L, "init:rset-1", 1L, "INIT_EMPTY", null, "INIT", "rset-1", "deploy-test-1", 1L,
                "rset-1", null, null, null, null, 1L,
                "0".repeat(64), vec4Digest, genesis,
                "1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64), 1700000000000L);
        assertTrue(checkpoint.storedEquals(same));
        assertFalse(checkpoint.storedEquals(null));
        // Any single stored-column drift (incl. event_chain_digest itself) breaks equality.
        CanonicalStateDigest.AnchorCheckpoint drifted = new CanonicalStateDigest.AnchorCheckpoint(
                1L, 1L, "init:rset-1", 1L, "INIT_EMPTY", null, "INIT", "rset-1", "deploy-test-1", 1L,
                "rset-1", null, null, null, null, 1L,
                "0".repeat(64), "f".repeat(64), genesis,
                "1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64), 1700000000000L);
        assertFalse(checkpoint.storedEquals(drifted));
        assertFalse(drifted.verifyEventChainDigest());
    }

    /** REAL rules: -0.0 -> +0.0 bytes; NaN/Infinity rejected; unsupported types rejected. */
    @Test
    void realNormalisationAndRejections() {
        assertArrayEquals(CanonicalSqliteCodec.encodeValue(0.0d), CanonicalSqliteCodec.encodeValue(-0.0d));
        byte[] positiveZero = CanonicalSqliteCodec.encodeValue(0.0d);
        assertEquals(9, positiveZero.length);
        assertEquals(0x02, positiveZero[0] & 0xFF);
        for (int i = 1; i < 9; i++) {
            assertEquals(0, positiveZero[i] & 0xFF);
        }
        assertThrows(IllegalArgumentException.class, () -> CanonicalSqliteCodec.encodeValue(Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> CanonicalSqliteCodec.encodeValue(Double.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> CanonicalSqliteCodec.encodeValue(Double.NEGATIVE_INFINITY));
        assertThrows(IllegalArgumentException.class, () -> CanonicalSqliteCodec.encodeValue(Float.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> CanonicalSqliteCodec.encodeValue(new java.math.BigInteger("9999999999999999999")));
        assertThrows(IllegalArgumentException.class, () -> CanonicalSqliteCodec.encodeValue(Boolean.TRUE));
        assertThrows(IllegalArgumentException.class,
                () -> CanonicalSqliteCodec.encodeValue(new byte[CanonicalSqliteCodec.MAX_CELL_BYTES + 1]));
        // Integral spellings coincide byte-for-byte.
        assertArrayEquals(CanonicalSqliteCodec.encodeValue(-1L), CanonicalSqliteCodec.encodeValue(-1));
        assertArrayEquals(CanonicalSqliteCodec.encodeValue(7L), CanonicalSqliteCodec.encodeValue((short) 7));
        // Anchor entry arity is frozen at 23.
        assertThrows(IllegalArgumentException.class,
                () -> CanonicalSqliteCodec.encodeAnchorEntry(List.of(1L, 2L)));
    }

    /** Digest changes when any projected row changes (sanity, not a vector). */
    @Test
    void digestSensitivity() {
        List<CanonicalSqliteCodec.TableData> base = List.of(
                new CanonicalSqliteCodec.TableData("t", List.<Object[]>of(new Object[] {1L, "x"})));
        List<CanonicalSqliteCodec.TableData> changed = List.of(
                new CanonicalSqliteCodec.TableData("t", List.<Object[]>of(new Object[] {1L, "y"})));
        assertFalse(CanonicalSqliteCodec.canonicalStateDigest(base)
                .equals(CanonicalSqliteCodec.canonicalStateDigest(changed)));
    }
}
