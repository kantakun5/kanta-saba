package dev.fugu.blocks.codec;

import dev.fugu.contracts.codec.Sha256;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Canonical binary encoding over SQLite <em>actual storage types</em>
 * (B-233b design 2.2.0). Domain prefix, per-table/per-row framing, type tags
 * and the REAL normalisation rules are frozen by fixed vectors VEC1..VEC5;
 * any byte-level change breaks those vectors and must never be made casually.
 *
 * <ul>
 *   <li>NULL {@code 0x00}; INTEGER {@code 0x01} + int64 BE;
 *       REAL {@code 0x02} + IEEE-754 binary64 BE ({@code -0.0} normalised to
 *       {@code +0.0}, NaN/±Infinity rejected); TEXT {@code 0x03} + u32be length
 *       + raw UTF-8 (no implicit NFC); BLOB {@code 0x04} + u32be length + raw bytes.</li>
 *   <li>State form: domain {@code "FUGU_BLOCKS_CANONICAL_STATE_V1\0"}, then per
 *       table {@code 'T'} + u32be name length + name + u32be row count, per row
 *       {@code 'R'} + u32be column count + values, finally {@code 0xFF}.</li>
 *   <li>Anchor form: domain {@code "FUGU_BLOCKS_ANCHOR_ENTRY_V1\0"} + u32be(23)
 *       + the 23 chain-input values + {@code 0xFF}.</li>
 * </ul>
 *
 * <p>Java input mapping: {@code null}→NULL, {@link Byte}/{@link Short}/
 * {@link Integer}/{@link Long}/{@link BigInteger}→INTEGER,
 * {@link Float}/{@link Double}→REAL, {@link String}→TEXT, {@code byte[]}→BLOB.
 */
public final class CanonicalSqliteCodec {
    private CanonicalSqliteCodec() {}

    public static final String STATE_DOMAIN = "FUGU_BLOCKS_CANONICAL_STATE_V1\0";
    public static final String ANCHOR_ENTRY_DOMAIN = "FUGU_BLOCKS_ANCHOR_ENTRY_V1\0";
    public static final String GENESIS_PREFIX = "FUGU_BLOCKS_ANCHOR_CHAIN_V1:GENESIS|";
    public static final int ANCHOR_CHAIN_INPUT_COLUMNS = 23;
    /** Operational single-cell ceiling from design 2.2.0 (16 MiB) for TEXT/BLOB cells. */
    public static final int MAX_CELL_BYTES = 16 * 1024 * 1024;

    private static final byte TAG_NULL = 0x00;
    private static final byte TAG_INTEGER = 0x01;
    private static final byte TAG_REAL = 0x02;
    private static final byte TAG_TEXT = 0x03;
    private static final byte TAG_BLOB = 0x04;
    private static final byte TAG_TABLE = 0x54; // 'T'
    private static final byte TAG_ROW = 0x52;   // 'R'
    private static final byte TAG_END = (byte) 0xFF;

    /** One canonical-projection table: name plus rows in projection order. */
    public record TableData(String tableName, List<Object[]> rows) {
        public TableData {
            Objects.requireNonNull(tableName, "tableName");
            Objects.requireNonNull(rows, "rows");
            rows = List.copyOf(rows);
        }
    }

    // ------------------------------------------------------------------ values

    /** Encodes a single SQLite storage value (type tag included). */
    public static byte[] encodeValue(Object value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeValue(out, value);
        return out.toByteArray();
    }

    public static void writeValue(ByteArrayOutputStream out, Object value) {
        Objects.requireNonNull(out, "out");
        if (value == null) {
            out.write(TAG_NULL);
            return;
        }
        if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            writeInt64(out, ((Number) value).longValue());
            return;
        }
        if (value instanceof BigInteger big) {
            if (big.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) > 0
                    || big.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) < 0) {
                throw new IllegalArgumentException("INTEGER out of signed 64-bit range: " + big);
            }
            writeInt64(out, big.longValueExact());
            return;
        }
        if (value instanceof Float || value instanceof Double) {
            double d = ((Number) value).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                throw new IllegalArgumentException("REAL NaN/Infinity is rejected by canonical encoding: " + d);
            }
            if (d == 0.0d) {
                d = 0.0d; // normalise -0.0 to +0.0 (bits 0x0000000000000000)
            }
            out.write(TAG_REAL);
            writeInt64Raw(out, Double.doubleToLongBits(d));
            return;
        }
        if (value instanceof String text) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            checkCellBytes(bytes.length);
            out.write(TAG_TEXT);
            writeU32(out, bytes.length);
            out.writeBytes(bytes);
            return;
        }
        if (value instanceof byte[] blob) {
            checkCellBytes(blob.length);
            out.write(TAG_BLOB);
            writeU32(out, blob.length);
            out.writeBytes(blob);
            return;
        }
        throw new IllegalArgumentException(
                "unsupported SQLite storage value type: " + value.getClass().getName());
    }

    private static void checkCellBytes(int length) {
        if (length < 0 || length > MAX_CELL_BYTES) {
            throw new IllegalArgumentException(
                    "single-cell size exceeds 16 MiB operational ceiling: " + length);
        }
    }

    private static void writeInt64(ByteArrayOutputStream out, long value) {
        out.write(TAG_INTEGER);
        writeInt64Raw(out, value);
    }

    private static void writeInt64Raw(ByteArrayOutputStream out, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
    }

    private static void writeU32(ByteArrayOutputStream out, long value) {
        if (value < 0 || value > 0xFFFF_FFFFL) {
            throw new IllegalArgumentException("uint32 out of range: " + value);
        }
        for (int shift = 24; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
    }

    // ------------------------------------------------------------------- state

    /** Full canonical state byte stream for the given tables (in the given order). */
    public static byte[] encodeState(List<TableData> tables) {
        Objects.requireNonNull(tables, "tables");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(STATE_DOMAIN.getBytes(StandardCharsets.UTF_8));
        for (TableData table : tables) {
            byte[] name = table.tableName().getBytes(StandardCharsets.UTF_8);
            out.write(TAG_TABLE);
            writeU32(out, name.length);
            out.writeBytes(name);
            writeU32(out, table.rows().size());
            for (Object[] row : table.rows()) {
                out.write(TAG_ROW);
                writeU32(out, row.length);
                for (Object value : row) {
                    writeValue(out, value);
                }
            }
        }
        out.write(TAG_END);
        return out.toByteArray();
    }

    /** Lowercase hex SHA-256 of {@link #encodeState(List)} -- the {@code canonical_state_digest}. */
    public static String canonicalStateDigest(List<TableData> tables) {
        return Sha256.hex(Sha256.digest(encodeState(tables)));
    }

    // ------------------------------------------------------------------ anchor

    /**
     * {@code GENESIS_CHAIN_DIGEST(deploymentId, restoreSetId)} for anchor_seq 1
     * (design 2.2.0): SHA-256 of the UTF-8 genesis string. This is the
     * {@code prev_chain_digest} every chain starts from (VEC3).
     */
    public static String genesisChainDigest(String deploymentId, String restoreSetId) {
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(restoreSetId, "restoreSetId");
        return Sha256.hexOfUtf8(GENESIS_PREFIX + deploymentId + "|" + restoreSetId);
    }

    /** Full anchor-entry byte stream over the fixed 23 chain-input columns. */
    public static byte[] encodeAnchorEntry(List<?> chainInput23) {
        Objects.requireNonNull(chainInput23, "chainInput23");
        if (chainInput23.size() != ANCHOR_CHAIN_INPUT_COLUMNS) {
            throw new IllegalArgumentException("anchor chain input must have exactly "
                    + ANCHOR_CHAIN_INPUT_COLUMNS + " columns, got " + chainInput23.size());
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ANCHOR_ENTRY_DOMAIN.getBytes(StandardCharsets.UTF_8));
        writeU32(out, ANCHOR_CHAIN_INPUT_COLUMNS);
        for (Object value : chainInput23) {
            writeValue(out, value);
        }
        out.write(TAG_END);
        return out.toByteArray();
    }

    /** Lowercase hex SHA-256 of {@link #encodeAnchorEntry(List)} -- the {@code event_chain_digest}. */
    public static String eventChainDigest(List<?> chainInput23) {
        return Sha256.hex(Sha256.digest(encodeAnchorEntry(chainInput23)));
    }

    /** Normalises integral JDBC values to {@link Long} so stored-record equality is type-stable. */
    public static Object normaliseIntegral(Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer) {
            return ((Number) value).longValue();
        }
        return value;
    }

    public static boolean valuesEqual(Object a, Object b) {
        Object x = normaliseIntegral(a);
        Object y = normaliseIntegral(b);
        if (x instanceof byte[] xb && y instanceof byte[] yb) {
            return Arrays.equals(xb, yb);
        }
        return Objects.equals(x, y);
    }
}
