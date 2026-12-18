package dev.fugu.blocks.harness.p2.contract;

import dev.fugu.blocks.anchor.AnchorPublishGate;
import dev.fugu.blocks.anchor.EffectLaunchPermit;
import dev.fugu.blocks.anchor.ExternalEvidenceReader;
import dev.fugu.blocks.anchor.ExternalWalStore;
import dev.fugu.blocks.anchor.RuntimeExecutionGate;
import dev.fugu.blocks.anchor.StartupClassifier;
import dev.fugu.blocks.codec.CanonicalSqliteCodec;
import dev.fugu.blocks.codec.CanonicalStateDigest;
import dev.fugu.blocks.db.BlocksDatabase;
import dev.fugu.blocks.db.BlocksSchemaDdl;
import dev.fugu.blocks.db.PlayerLineageStore;
import dev.fugu.blocks.db.ShortFenceGate;
import dev.fugu.blocks.model.HaltCode;
import dev.fugu.blocks.model.IndependentEvidenceArea;
import dev.fugu.blocks.model.PlayerAssetLineage;
import dev.fugu.blocks.verify.CoreSchemaVerifier;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Independent contract verifier for B-233b P2 (design 2.4): fixed vectors,
 * 24-table negative DDL, triggers, ShortFenceGate, PLACE16/save anomalies
 * (see Place16AndSave), Core V1 schema/payload hash, anchor recapture and
 * unreadable gates, Step-3 residual classification, 23/24 checkpoint checks.
 * Everything runs on isolated work dirs with production classes + real SQLite;
 * expected digests are recomputed independently inside this verifier.
 */
public final class P2ContractVerifier {

    public interface CheckBody {
        boolean run(Obs obs) throws Exception;
    }

    public static final class Obs {
        public final Map<String, Object> values = new LinkedHashMap<>();
        public String detail = "";
    }

    static Path workDir;
    static final List<Map<String, Object>> CHECKS = new ArrayList<>();
    static final List<String> ERRORS = new ArrayList<>();

    private static Path coreDbPath;
    private static String v1SqlSha256;

    private static final List<String> NON_CHECK_TABLES =
            List.of("intent_cells", "cell_reservations", "block_order_events");
    private static final List<String> V1_TABLES = List.of(
            "schema_history", "control_contract", "currencies", "accounts",
            "operations", "postings", "balance_projections", "entitlements", "claim_attempts");

    private P2ContractVerifier() {}

    static void runNamed(String id, CheckBody body) {
        Obs obs = new Obs();
        boolean passed;
        try {
            passed = body.run(obs);
        } catch (Throwable ex) {
            passed = false;
            obs.detail = "exception: " + ex;
            obs.values.put("error", String.valueOf(ex));
            ERRORS.add(id + ": " + ex);
        }
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("id", id);
        check.put("passed", passed);
        check.put("detail", obs.detail == null ? "" : obs.detail);
        check.put("observed", obs.values);
        CHECKS.add(check);
        if (!passed) {
            ERRORS.add(id + " FAILED: " + obs.detail);
        }
    }

    static boolean passedOf(String id) {
        for (Map<String, Object> check : CHECKS) {
            if (id.equals(check.get("id"))) {
                return Boolean.TRUE.equals(check.get("passed"));
            }
        }
        return false;
    }

    public static void main(String[] args) {
        Map<String, String> cli = parseArgs(args);
        long started = System.currentTimeMillis();
        Path runDir = cli.get("run-dir") == null ? null : Path.of(cli.get("run-dir"));
        Path v1Sql = cli.get("v1-sql") == null ? null : Path.of(cli.get("v1-sql"));
        Path out = cli.get("out") == null ? null : Path.of(cli.get("out"));
        if (runDir == null || v1Sql == null || out == null) {
            System.err.println("usage: P2ContractVerifier --run-dir <WorkDir> --v1-sql <V1__init.sql> --out <report.json>");
            System.exit(1);
            return;
        }
        AnchorSupport.runBaseMs = System.currentTimeMillis();
        workDir = runDir.resolve("contract").resolve("work");
        try {
            Files.createDirectories(workDir);
            Files.createDirectories(out.toAbsolutePath().getParent());
        } catch (Exception ex) {
            System.err.println("cannot prepare work/out dirs: " + ex);
            System.exit(1);
            return;
        }
        try {
            runVec1(); runVec2(); runVec3(); runVec4(); runVec5(); runVec4_23_24();
            runDdl24(); runTriggers2(); runShortFence();
            Place16AndSave.runPlace16(workDir);
            Place16AndSave.runSaveAnomalies(workDir);
            runCoreV1Schema(v1Sql);
            runCorePayloadHash(v1Sql);
            runAnchorRecapture(); runAnchorUnreadable();
            runFailureRealState(); runCheckpoint2324();
        } catch (Throwable ex) {
            ERRORS.add("fatal: " + ex);
        }
        boolean allPassed = CHECKS.stream().allMatch(c -> Boolean.TRUE.equals(c.get("passed")))
                && !CHECKS.isEmpty();
        long failed = CHECKS.stream().filter(c -> !Boolean.TRUE.equals(c.get("passed"))).count();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", "b233b-p2-contract-report/v1");
        report.put("runDir", runDir.toString());
        report.put("v1Sql", v1Sql.toString());
        if (v1SqlSha256 != null) {
            report.put("v1SqlSha256", v1SqlSha256);
        }
        report.put("startedEpochMs", started);
        report.put("finishedEpochMs", System.currentTimeMillis());
        report.put("checks", CHECKS);
        report.put("passed", allPassed);
        report.put("allPassed", allPassed);
        report.put("failedCount", failed);
        report.put("checkCount", (long) CHECKS.size());
        report.put("errors", ERRORS);
        try {
            writeAtomic(out, toJson(report).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ex) {
            System.err.println("cannot write report: " + ex);
            System.exit(1);
            return;
        }
        System.out.println("P2_CONTRACT_VERDICT " + (allPassed ? "PASS" : "FAIL")
                + " checkCount=" + CHECKS.size() + " failedCount=" + failed + " report=" + out);
        System.exit(allPassed ? 0 : 1);
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("--") && arg.contains("=")) {
                int eq = arg.indexOf('=');
                map.put(arg.substring(2, eq), arg.substring(eq + 1));
            } else if (arg.startsWith("--") && i + 1 < args.length && !args[i + 1].startsWith("--")) {
                map.put(arg.substring(2), args[i + 1]);
                i++;
            }
        }
        return map;
    }

    private static void writeAtomic(Path out, byte[] bytes) throws Exception {
        Path tmp = out.resolveSibling(out.getFileName() + ".tmp");
        Files.write(tmp, bytes);
        try {
            Files.move(tmp, out, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ------------------------------------------------------------ JSON writer

    static String toJson(Object value) {
        StringBuilder sb = new StringBuilder();
        writeJson(value, sb);
        return sb.toString();
    }

    private static void writeJson(Object value, StringBuilder sb) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean || value instanceof Number) {
            sb.append(value.toString());
        } else if (value instanceof String s) {
            writeJsonString(s, sb);
        } else if (value instanceof Map<?, ?> map) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeJsonString(String.valueOf(e.getKey()), sb);
                sb.append(':');
                writeJson(e.getValue(), sb);
            }
            sb.append('}');
        } else if (value instanceof Iterable<?> items) {
            sb.append('[');
            boolean first = true;
            for (Object item : items) {
                if (!first) sb.append(',');
                first = false;
                writeJson(item, sb);
            }
            sb.append(']');
        } else {
            writeJsonString(String.valueOf(value), sb);
        }
    }

    private static void writeJsonString(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------- independent SHA helpers

    static String sha256Hex(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : digest) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    static String sha256HexUtf8(String text) throws Exception {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeU32(ByteArrayOutputStream out, long value) {
        for (int shift = 24; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
    }

    private static void writeI64(ByteArrayOutputStream out, long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.write((int) ((value >>> shift) & 0xFF));
        }
    }

    /** Independent re-implementation of the canonical value encoding (no production codec). */
    private static void writeValueIndependent(ByteArrayOutputStream out, Object value) {
        if (value == null) {
            out.write(0x00);
        } else if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            out.write(0x01);
            writeI64(out, ((Number) value).longValue());
        } else if (value instanceof Number num) {
            double d = num.doubleValue();
            if (d == 0.0d) {
                d = 0.0d; // normalise -0.0
            }
            out.write(0x02);
            writeI64(out, Double.doubleToLongBits(d));
        } else if (value instanceof String text) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            out.write(0x03);
            writeU32(out, bytes.length);
            out.writeBytes(bytes);
        } else if (value instanceof byte[] blob) {
            out.write(0x04);
            writeU32(out, blob.length);
            out.writeBytes(blob);
        } else {
            throw new IllegalArgumentException("unsupported " + value.getClass());
        }
    }

    private static byte[] encodeStateIndependent(List<CanonicalSqliteCodec.TableData> tables) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("FUGU_BLOCKS_CANONICAL_STATE_V1\0".getBytes(StandardCharsets.UTF_8));
        for (var table : tables) {
            byte[] name = table.tableName().getBytes(StandardCharsets.UTF_8);
            out.write(0x54);
            writeU32(out, name.length);
            out.writeBytes(name);
            writeU32(out, table.rows().size());
            for (Object[] row : table.rows()) {
                out.write(0x52);
                writeU32(out, row.length);
                for (Object value : row) {
                    writeValueIndependent(out, value);
                }
            }
        }
        out.write(0xFF);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------- VEC

    private static void runVec1() {
        runNamed("VEC1", obs -> {
            String expected = "03fd097f78cd6b1555b8a1f90c6c026a9830ad1e276bafcd67c4539eef23719b";
            byte[] prodBytes = CanonicalSqliteCodec.encodeState(List.of());
            String prod = CanonicalSqliteCodec.canonicalStateDigest(List.of());
            ByteArrayOutputStream ind = new ByteArrayOutputStream();
            ind.writeBytes("FUGU_BLOCKS_CANONICAL_STATE_V1\0".getBytes(StandardCharsets.UTF_8));
            ind.write(0xFF);
            String independent = sha256Hex(ind.toByteArray());
            obs.values.put("production", prod);
            obs.values.put("independent", independent);
            obs.values.put("expected", expected);
            obs.values.put("productionByteLength", (long) prodBytes.length);
            obs.detail = "prod==expected " + prod.equals(expected)
                    + ", independent==expected " + independent.equals(expected);
            return prod.equals(expected) && independent.equals(expected) && prodBytes.length == 32;
        });
    }

    private static void runVec2() {
        runNamed("VEC2", obs -> {
            String expected = "b963503f900d69ed2f0f506273abd077e9cc7b135e4f0809216f360aaa8b7cd0";
            Object[] row = {null, -1L, -0.0d, "あ", new byte[] {0x00, (byte) 0xFF}};
            List<CanonicalSqliteCodec.TableData> tables = List.of(
                    new CanonicalSqliteCodec.TableData("t_vec", List.<Object[]>of(row)));
            String prod = CanonicalSqliteCodec.canonicalStateDigest(tables);
            String independent = sha256Hex(encodeStateIndependent(tables));
            obs.values.put("production", prod);
            obs.values.put("independent", independent);
            obs.values.put("expected", expected);
            obs.detail = "prod==expected " + prod.equals(expected)
                    + ", independent==expected " + independent.equals(expected);
            return prod.equals(expected) && independent.equals(expected);
        });
    }

    private static void runVec3() {
        runNamed("VEC3", obs -> {
            String expected = "2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1";
            String prod = CanonicalSqliteCodec.genesisChainDigest("deploy-test-1", "rset-1");
            String prod2 = CanonicalStateDigest.genesisChainDigest("deploy-test-1", "rset-1");
            String independent = sha256HexUtf8(
                    "FUGU_BLOCKS_ANCHOR_CHAIN_V1:GENESIS|deploy-test-1|rset-1");
            obs.values.put("production", prod);
            obs.values.put("productionStateDigestClass", prod2);
            obs.values.put("independent", independent);
            obs.values.put("expected", expected);
            obs.detail = "prod==expected " + prod.equals(expected)
                    + ", independent==expected " + independent.equals(expected);
            return prod.equals(expected) && prod2.equals(expected) && independent.equals(expected);
        });
    }

    private static List<Object> vec4ChainInput() {
        List<Object> cols = new ArrayList<>();
        cols.add("2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1");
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
        return cols;
    }

    private static void runVec4() {
        runNamed("VEC4", obs -> {
            String expected = "c041ff7f107f95776ad5e948bd1cf9722966699b2c4f83449b5ea0ec2da51f36";
            List<Object> chain = vec4ChainInput();
            String prod = CanonicalSqliteCodec.eventChainDigest(chain);
            String prod2 = CanonicalStateDigest.computeEventChainDigest(chain);
            ByteArrayOutputStream ind = new ByteArrayOutputStream();
            ind.writeBytes("FUGU_BLOCKS_ANCHOR_ENTRY_V1\0".getBytes(StandardCharsets.UTF_8));
            writeU32(ind, 23);
            for (Object value : chain) {
                writeValueIndependent(ind, value);
            }
            ind.write(0xFF);
            String independent = sha256Hex(ind.toByteArray());
            obs.values.put("production", prod);
            obs.values.put("productionStateDigestClass", prod2);
            obs.values.put("independent", independent);
            obs.values.put("expected", expected);
            obs.values.put("chainInputColumns", (long) chain.size());
            obs.detail = "prod==expected " + prod.equals(expected)
                    + ", independent==expected " + independent.equals(expected);
            return prod.equals(expected) && prod2.equals(expected) && independent.equals(expected);
        });
    }

    private static void runVec5() {
        runNamed("VEC5", obs -> {
            String expected = "63bc4d3171d20e746891eedc8d673a34bf293b2ae9b4f6ff6db8480c7b5e0fb6";
            List<CanonicalSqliteCodec.TableData> tables = new ArrayList<>();
            for (String name : CanonicalStateDigest.CANONICAL_TABLES) {
                if ("schema_meta".equals(name)) {
                    tables.add(new CanonicalSqliteCodec.TableData(name,
                            List.<Object[]>of(new Object[] {1L, 1L, "a".repeat(64), 1700000000000L})));
                } else {
                    tables.add(new CanonicalSqliteCodec.TableData(name, List.of()));
                }
            }
            String prod = CanonicalSqliteCodec.canonicalStateDigest(tables);
            String independent = sha256Hex(encodeStateIndependent(tables));
            Path dbPath = Files.createDirectories(workDir.resolve("vec5"))
                    .resolve("vec5.db");
            String fromSqlite;
            try (BlocksDatabase db = BlocksDatabase.open(dbPath)) {
                BlocksSchemaDdl.applySchema(db.connection());
                try (var ps = db.connection().prepareStatement(
                        "INSERT INTO schema_meta(id, version, schema_sha256, applied_at) VALUES (1, 1, ?, 1700000000000)")) {
                    ps.setString(1, "a".repeat(64));
                    ps.executeUpdate();
                }
                fromSqlite = CanonicalStateDigest.computeCanonicalStateDigest(db.connection());
            }
            obs.values.put("production", prod);
            obs.values.put("independent", independent);
            obs.values.put("fromRealSqlite", fromSqlite);
            obs.values.put("expected", expected);
            obs.values.put("tableCount", (long) tables.size());
            obs.detail = "inMemory==expected " + prod.equals(expected)
                    + ", independent==expected " + independent.equals(expected)
                    + ", sqliteReadBack==expected " + fromSqlite.equals(expected);
            return prod.equals(expected) && independent.equals(expected) && fromSqlite.equals(expected);
        });
    }

    private static void runVec4_23_24() {
        runNamed("VEC4_23_24", obs -> {
            String vec4Digest = "c041ff7f107f95776ad5e948bd1cf9722966699b2c4f83449b5ea0ec2da51f36";
            String genesis = "2f77188cd22640aa9b78cbac62a0e9415c3ce9b01e6bec77440842f09abd22d1";
            var checkpoint = new CanonicalStateDigest.AnchorCheckpoint(
                    1L, 1L, "init:rset-1", 1L, "INIT_EMPTY", null, "INIT", "rset-1", "deploy-test-1", 1L,
                    "rset-1", null, null, null, null, 1L,
                    "0".repeat(64), vec4Digest, genesis,
                    "1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64), 1700000000000L);
            var same = new CanonicalStateDigest.AnchorCheckpoint(
                    1, 1L, "init:rset-1", 1L, "INIT_EMPTY", null, "INIT", "rset-1", "deploy-test-1", 1L,
                    "rset-1", null, null, null, null, 1L,
                    "0".repeat(64), vec4Digest, genesis,
                    "1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64), 1700000000000L);
            var drifted = new CanonicalStateDigest.AnchorCheckpoint(
                    1L, 1L, "init:rset-1", 1L, "INIT_EMPTY", null, "INIT", "rset-1", "deploy-test-1", 1L,
                    "rset-1", null, null, null, null, 1L,
                    "0".repeat(64), "f".repeat(64), genesis,
                    "1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64), 1700000000000L);
            // Any single chain-input column change must change the recomputed digest.
            List<Object> base = vec4ChainInput();
            int detected = 0;
            for (int i = 0; i < base.size(); i++) {
                List<Object> mutated = new ArrayList<>(base);
                Object original = mutated.get(i);
                mutated.set(i, original instanceof Long l ? l + 1000L
                        : original instanceof String ? original + "X" : "mutated-value");
                if (!CanonicalSqliteCodec.eventChainDigest(mutated).equals(vec4Digest)) {
                    detected++;
                }
            }
            boolean ok = checkpoint.chainInput23().size() == 23
                    && checkpoint.stored24().size() == 24
                    && checkpoint.verifyEventChainDigest()
                    && vec4Digest.equals(checkpoint.computeEventChainDigest())
                    && checkpoint.storedEquals(same)
                    && !checkpoint.storedEquals(null)
                    && !checkpoint.storedEquals(drifted)
                    && !drifted.verifyEventChainDigest()
                    && detected == 23;
            obs.values.put("chainInputSize", (long) checkpoint.chainInput23().size());
            obs.values.put("storedSize", (long) checkpoint.stored24().size());
            obs.values.put("verifyEventChainDigest", checkpoint.verifyEventChainDigest());
            obs.values.put("singleColumnMutationsDetected", (long) detected);
            obs.values.put("singleColumnMutationTotal", 23L);
            obs.detail = "23/24 sizes ok, storedEquals same=" + checkpoint.storedEquals(same)
                    + ", drift detected mutations=" + detected + "/23";
            return ok;
        });
    }

    // --------------------------------------------------------------- DDL24

    private interface SqlAttempt {
        void run(Connection c) throws Exception;
    }

    private static Map<String, Object> attemptNegative(
            Connection c, String table, SqlAttempt attempt) throws Exception {
        String sqlText = "";
        try (var ps = c.prepareStatement("SELECT sql FROM sqlite_master WHERE type='table' AND name = ?")) {
            ps.setString(1, table);
            try (ResultSet rs2 = ps.executeQuery()) {
                if (rs2.next()) {
                    sqlText = String.valueOf(rs2.getObject(1));
                }
            }
        }
        boolean hasCheck = sqlText.toUpperCase().contains("CHECK");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("table", table);
        row.put("hasCheckConstraint", hasCheck);
        try {
            attempt.run(c);
            row.put("rejected", false);
            row.put("message", "NOT REJECTED");
        } catch (Exception ex) {
            row.put("rejected", true);
            row.put("message", String.valueOf(ex.getMessage()));
        }
        return row;
    }

    private static void runDdl24() {
        runNamed("DDL24_TABLES", obs -> {
            Path dir = Files.createDirectories(workDir.resolve("ddl24"));
            List<Map<String, Object>> tables = new ArrayList<>();
            BlocksSchemaDdl.SchemaInfo info;
            try (BlocksDatabase db = DbFixtures.openFresh(dir.resolve("blocks.db"))) {
                info = db.verifySchema();
                Connection c = db.connection();
                // Common valid fixtures (FK-complete parents for the negative rows).
                DbFixtures.insertTexture(c, DbFixtures.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
                DbFixtures.insertBlockDef(c, "def1");
                DbFixtures.insertBlockDef(c, "def2");
                DbFixtures.insertDraft(c, "draft-1", DbFixtures.UUID1);
                DbFixtures.insertQuoteAndOrder(c, "q1", "o1", "def1");
                DbFixtures.insertIntent(c, "i1", "b1", "BREAK");
                DbFixtures.exec(c, "INSERT INTO player_asset_generations VALUES (?, 5, 0, NULL, NULL, NULL, NULL, 100)",
                        DbFixtures.UUID1);
                DbFixtures.exec(c, "INSERT INTO player_asset_gen_reservations(actor_uuid, reserved_gen, op_kind,"
                        + " attempt_ref_id, save_nonce, prev_committed_gen, prev_lineage_fingerprint,"
                        + " lineage_fingerprint, reservation_state, created_epoch_ms, updated_epoch_ms)"
                        + " VALUES (?, 1, 'DEBIT', 'att-1', 'nonce-1', 0, ?, ?, 'RESERVED', 100, 100)",
                        DbFixtures.UUID1,
                        PlayerAssetLineage.genesisFingerprint(DbFixtures.UUID1), DbFixtures.SHA_C);
                DbFixtures.exec(c, "INSERT INTO drop_ledger VALUES ('i1', NULL, 'p1', 1, 'def1', '{}', 'SKIP')");

                tables.add(attemptNegative(c, "schema_meta", cc ->
                        DbFixtures.exec(cc, "INSERT INTO schema_meta(id, version, schema_sha256, applied_at)"
                                + " VALUES (2, 1, ?, 100)", DbFixtures.SHA_B)));
                tables.add(attemptNegative(c, "player_asset_generations", cc ->
                        DbFixtures.exec(cc, "INSERT INTO player_asset_generations VALUES (?, 2, 0, 'r', NULL, NULL, NULL, 100)",
                                DbFixtures.UUID2)));
                tables.add(attemptNegative(c, "player_asset_gen_reservations", cc ->
                        DbFixtures.exec(cc, "INSERT INTO player_asset_gen_reservations(actor_uuid, reserved_gen, op_kind,"
                                + " attempt_ref_id, save_nonce, prev_committed_gen, prev_lineage_fingerprint,"
                                + " lineage_fingerprint, reservation_state, created_epoch_ms, updated_epoch_ms)"
                                + " VALUES (?, 2, 'DEBIT', 'a1', 'n1', 2, ?, ?, 'RESERVED', 100, 100)",
                                DbFixtures.UUID1, DbFixtures.SHA_A, DbFixtures.SHA_B)));
                tables.add(attemptNegative(c, "world_texture_assets", cc ->
                        DbFixtures.exec(cc, "INSERT INTO world_texture_assets VALUES (?, 10, 'RELEASED_UNSENT', 1, 0, 0, 100)",
                                DbFixtures.SHA_B)));
                tables.add(attemptNegative(c, "block_defs", cc ->
                        DbFixtures.exec(cc, "INSERT INTO block_defs(block_def_id, creator_uuid, display_name, resolution_edge,"
                                + " texture_sha256, host_material_key, base_craft_material_key, physics_json, visibility,"
                                + " lifecycle_state, deleted_actor_kind, deleted_boundary_id, public_price_minor,"
                                + " has_script, revision, content_rev, created_epoch_sec, updated_epoch_sec)"
                                + " VALUES ('def-bad', ?, 'n', 16, ?, 'h', 'b', '{}', 'PRIVATE', 'ACTIVE', 'CREATOR', 'del:1', 0, 0, 0, 1, 100, 100)",
                                DbFixtures.UUID1, DbFixtures.SHA_A)));
                tables.add(attemptNegative(c, "block_scripts", cc ->
                        DbFixtures.exec(cc, "INSERT INTO block_scripts(block_def_id, script_version, script_json,"
                                + " estimated_steps, max_chain_depth, has_periodic, min_periodic_ticks, content_rev)"
                                + " VALUES ('def1', 1, '{}', 0, 0, 1, NULL, 1)")));
                tables.add(attemptNegative(c, "block_drafts", cc ->
                        DbFixtures.exec(cc, "INSERT INTO block_drafts(draft_id, owner_uuid, display_name, display_rev,"
                                + " processing_gen, active_request_id, resolution_edge, physics_json, current_sha256,"
                                + " current_texture_ast_json, script_json, status, history_json, unique_sha_count,"
                                + " created_epoch_sec, expires_epoch_sec, updated_epoch_sec)"
                                + " VALUES ('draft-bad', ?, 'd', 0, 0, NULL, 16, '{}', NULL, NULL, NULL, 'BOGUS', '[]', 0, 100, 200, 100)",
                                DbFixtures.UUID1)));
                tables.add(attemptNegative(c, "generation_requests", cc ->
                        DbFixtures.exec(cc, "INSERT INTO generation_requests(request_id, owner_uuid, draft_id,"
                                + " processing_gen, content_hash, status, result_sha, accepted_epoch_ms, created_epoch_sec)"
                                + " VALUES ('req-bad', ?, 'draft-1', 0, 'h', 'BOGUS', NULL, 100, 100)", DbFixtures.UUID1)));
                tables.add(attemptNegative(c, "draft_assets", cc ->
                        DbFixtures.exec(cc, "INSERT INTO draft_assets VALUES ('draft-1', ?, 10, NULL, 0, 0, 'UNSENT', 'OPEN', 'BOGUS')",
                                DbFixtures.SHA_B)));
                tables.add(attemptNegative(c, "placed_blocks", cc ->
                        DbFixtures.exec(cc, "INSERT INTO placed_blocks VALUES (?, 0, 400, 0, 'minecraft:overworld', 0, 0,"
                                + " 'pl-bad', 1, 'def1', 1, 'minecraft:stone', 'minecraft:stone', 0, NULL, 'ACTIVE', 100)",
                                DbFixtures.WORLD1)));
                tables.add(attemptNegative(c, "chunk_sync_meta", cc ->
                        DbFixtures.exec(cc, "INSERT INTO chunk_sync_meta VALUES (?, 0, 0, 'minecraft:overworld', -1, 0, 0)",
                                DbFixtures.WORLD1)));
                tables.add(attemptNegative(c, "placed_block_intents", cc ->
                        DbFixtures.exec(cc, "INSERT INTO placed_block_intents(intent_id, boundary_id, world_uuid, chunk_x, chunk_z,"
                                + " actor_uuid, expected_asset_gen, lineage_fingerprint, live_state_ver, piston_exec_gen,"
                                + " piston_origin_json, op_kind, payload_json, evidence_json, intent_state, created_epoch_sec)"
                                + " VALUES ('i-bad-place', 'b-bad-place', ?, 0, 0, NULL, NULL, NULL, NULL, NULL, NULL, 'PLACE', '{}', NULL, 'RESERVED', 100)",
                                DbFixtures.WORLD1)));
                tables.add(attemptNegative(c, "intent_cells", cc ->
                        DbFixtures.exec(cc, "INSERT INTO intent_cells VALUES ('intent-missing', ?, 0, 0, 0, 'def1', '{}', NULL)",
                                DbFixtures.WORLD1)));
                tables.add(attemptNegative(c, "cell_reservations", cc ->
                        DbFixtures.exec(cc, "INSERT INTO cell_reservations VALUES (?, 1, 64, 1, 'intent-missing')",
                                DbFixtures.WORLD1)));
                tables.add(attemptNegative(c, "drop_ledger", cc ->
                        DbFixtures.exec(cc, "INSERT INTO drop_ledger VALUES ('i1', 'db-skip', 'p-skip', 1, 'def1', '{}', 'SKIP')")));
                tables.add(attemptNegative(c, "break_script_audit", cc ->
                        DbFixtures.exec(cc, "INSERT INTO break_script_audit(intent_id, script_boundary_id, placement_id,"
                                + " placement_gen, block_def_id, prev_def_revision, prev_cell_state, old_world_uuid,"
                                + " old_x, old_y, old_z, actor_uuid, break_token_json, drop_status_snapshot, fire_status,"
                                + " reason_code, updated_epoch_ms)"
                                + " VALUES ('i1', NULL, 'p1', 1, 'def1', 1, 'ACTIVE', ?, 0, 0, 0, NULL, NULL, 'SKIP', 'PENDING', 'r', 100)",
                                DbFixtures.WORLD1)));
                tables.add(attemptNegative(c, "active_redstone_pulses", cc ->
                        DbFixtures.exec(cc, "INSERT INTO active_redstone_pulses(world_uuid, x, y, z, placement_id, placement_gen,"
                                + " block_def_id, host_material_key, original_block_data, expected_after_block_data,"
                                + " pulse_id, pulse_gen, active_boundary_id, last_committed_boundary_id, origin_json,"
                                + " pulse_state, expires_tick, epoch_id, expire_epoch_ms, pending_expires_tick,"
                                + " pending_expire_epoch_ms) VALUES (?, 0, 0, 0, 'p1', 1, 'def1', 'h', 'o', 'e',"
                                + " 'pulse-bad', 1, 'b1', 'b0', '{}', 'EXTENDING', 100, 'ep1', 1000, NULL, NULL)",
                                DbFixtures.WORLD1)));
                tables.add(attemptNegative(c, "block_quotes", cc ->
                        DbFixtures.exec(cc, "INSERT INTO block_quotes(quote_id, buyer_uuid, order_kind, target_block_def_id,"
                                + " base_material_key, base_material_count, terms_json, terms_fingerprint,"
                                + " expires_epoch_sec, consumed_order_id, created_epoch_sec)"
                                + " VALUES ('q-bad', ?, 'MASS_PRODUCE_MATERIAL', 'def1', NULL, 64, '{}', ?, 9999, NULL, 100)",
                                DbFixtures.UUID1, DbFixtures.SHA_B)));
                tables.add(attemptNegative(c, "block_orders", cc ->
                        DbFixtures.exec(cc, "UPDATE block_orders SET sink_idempotency_key = 'sk1' WHERE order_id = 'o1'")));
                tables.add(attemptNegative(c, "block_order_events", cc ->
                        DbFixtures.exec(cc, "INSERT INTO block_order_events(order_id, boundary_id, from_status, to_status,"
                                + " detail_code, created_epoch_sec) VALUES ('order-missing', NULL, NULL, 'CREATED', 'x', 100)")));
                tables.add(attemptNegative(c, "operation_fences", cc ->
                        DbFixtures.exec(cc, "INSERT INTO operation_fences(fence_id, resource_key, owner_kind, owner_id,"
                                + " order_id, fence_kind, bound_boundary_id, fence_state, step_gen)"
                                + " VALUES ('f-bad', 'res-bad', 'DROP', 'p-bad', NULL, 'RIGHT_LONG_TERM', 'b-bad',"
                                + " 'COMMITTED_AWAITING_ANCHOR', 0)")));
                tables.add(attemptNegative(c, "asset_attempts", cc ->
                        DbFixtures.exec(cc, "INSERT INTO asset_attempts VALUES ('att-bad', 'b-att-bad', 'o1', ?, 's1',"
                                + " 'BOGUS', 1, ?, ?, '{}', '{}', 'rcpt-bad', 'nonce-att-bad', NULL, 'PREPARED', 100, 100)",
                                DbFixtures.UUID1, DbFixtures.SHA_B, DbFixtures.SHA_C)));
                tables.add(attemptNegative(c, "world_asset_uses", cc ->
                        DbFixtures.exec(cc, "INSERT INTO world_asset_uses VALUES ('o1', ?, 'BOGUS')", DbFixtures.SHA_A)));
                tables.add(attemptNegative(c, "integrity_checkpoints", cc -> {
                    String ins = "INSERT INTO integrity_checkpoints(anchor_seq, wal_line_seq, boundary_id,"
                            + " boundary_step_seq, boundary_phase, boundary_outcome, boundary_domain, boundary_ref_id,"
                            + " deployment_id, control_epoch, restore_set_id, restore_manifest_sha256,"
                            + " supersedes_restore_set_id, supersedes_anchor_seq, restored_from_local_seq,"
                            + " schema_version, canonical_state_digest, event_chain_digest, prev_chain_digest,"
                            + " core_independent_digest, world_independent_digest, players_independent_digest,"
                            + " gateway_independent_digest, created_epoch_ms)"
                            + " VALUES (2, 2, 'b-bad', 1, 'PRE_BOUNDARY', NULL, 'INIT', 'r1', 'dep1', 1, 'rset1',"
                            + " NULL, NULL, NULL, NULL, 1, ?, ?, ?, ?, ?, ?, ?, 1000)";
                    DbFixtures.exec(cc, ins, DbFixtures.SHA_A, DbFixtures.SHA_B, DbFixtures.SHA_C,
                            DbFixtures.SHA_D, DbFixtures.SHA_A, DbFixtures.SHA_B, DbFixtures.SHA_C);
                }));
            }
            long rejected = tables.stream().filter(t -> Boolean.TRUE.equals(t.get("rejected"))).count();
            long checkTables = tables.stream().filter(t -> Boolean.TRUE.equals(t.get("hasCheckConstraint"))).count();
            long nonCheckTables = tables.stream().filter(t -> !Boolean.TRUE.equals(t.get("hasCheckConstraint"))).count();
            boolean categoriesOk = true;
            for (Map<String, Object> t : tables) {
                String message = String.valueOf(t.get("message")).toUpperCase();
                boolean hasCheck = Boolean.TRUE.equals(t.get("hasCheckConstraint"));
                boolean rejectedFlag = Boolean.TRUE.equals(t.get("rejected"));
                boolean category = hasCheck
                        ? message.contains("CHECK")
                        : message.contains("FOREIGN KEY") || message.contains("NOT NULL") || message.contains("UNIQUE");
                if (!rejectedFlag || !category) {
                    categoriesOk = false;
                }
                if (!hasCheck && !NON_CHECK_TABLES.contains(String.valueOf(t.get("table")))) {
                    categoriesOk = false;
                }
            }
            boolean schemaOk = info.tableCount() == 24 && info.indexCount() == 32
                    && info.triggerCount() == 2
                    && "wal".equalsIgnoreCase(info.journalMode())
                    && info.synchronous() == 2L && info.foreignKeys() == 1L && info.busyTimeout() == 5000L;
            obs.values.put("tableCount", (long) info.tableCount());
            obs.values.put("indexCount", (long) info.indexCount());
            obs.values.put("uniqueIndexCount", (long) info.uniqueIndexCount());
            obs.values.put("normalIndexCount", (long) info.normalIndexCount());
            obs.values.put("triggerCount", (long) info.triggerCount());
            obs.values.put("journalMode", info.journalMode());
            obs.values.put("synchronous", info.synchronous());
            obs.values.put("foreignKeys", info.foreignKeys());
            obs.values.put("busyTimeout", info.busyTimeout());
            obs.values.put("tables", tables);
            obs.values.put("coveredRejected", rejected);
            obs.values.put("coveredTables", (long) tables.size());
            obs.values.put("checkTables", checkTables);
            obs.values.put("nonCheckTables", nonCheckTables);
            obs.values.put("nonCheckTableNames", NON_CHECK_TABLES);
            obs.detail = "24/32/2 schemaOk=" + schemaOk + ", rejected=" + rejected + "/24"
                    + ", checkTables=" + checkTables + ", nonCheckTables=" + nonCheckTables
                    + ", categoriesOk=" + categoriesOk;
            return schemaOk && tables.size() == 24 && rejected == 24
                    && checkTables == 21 && nonCheckTables == 3 && categoriesOk;
        });
    }

    // ------------------------------------------------------------- TRIGGERS2

    private static void runTriggers2() {
        runNamed("TRIGGERS2", obs -> {
            Path dir = Files.createDirectories(workDir.resolve("triggers2"));
            boolean everRejected = false;
            String everMessage = "";
            List<String> rewindMessages = new ArrayList<>();
            boolean forwardOk = false;
            try (BlocksDatabase db = DbFixtures.openFresh(dir.resolve("blocks.db"))) {
                Connection c = db.connection();
                DbFixtures.insertTexture(c, DbFixtures.SHA_A, "PUT_SUBMITTED", 1L, 1L);
                try (Statement st = c.createStatement()) {
                    st.executeUpdate("UPDATE world_texture_assets SET ever_put_submitted = 0 WHERE sha256 = '"
                            + DbFixtures.SHA_A + "'");
                } catch (SQLException ex) {
                    everRejected = true;
                    everMessage = String.valueOf(ex.getMessage());
                }
                DbFixtures.exec(c, "UPDATE world_texture_assets SET asset_status = 'UPLOADED_REFERENCED'"
                        + " WHERE sha256 = ?", DbFixtures.SHA_A);
                for (String target : new String[] {"RESERVED_UNSENT", "PUT_SUBMITTED", "PUT_UNKNOWN", "RELEASED_UNSENT"}) {
                    try (Statement st = c.createStatement()) {
                        st.executeUpdate("UPDATE world_texture_assets SET asset_status = '" + target
                                + "' WHERE sha256 = '" + DbFixtures.SHA_A + "'");
                        rewindMessages.add(target + ":NOT-REJECTED");
                    } catch (SQLException ex) {
                        rewindMessages.add(target + ":" + ex.getMessage());
                    }
                }
                DbFixtures.exec(c, "UPDATE world_texture_assets SET asset_status = 'ORPHAN_UNRECLAIMED'"
                        + " WHERE sha256 = ?", DbFixtures.SHA_A);
                String finalStatus = DbFixtures.queryString(c,
                        "SELECT asset_status FROM world_texture_assets WHERE sha256 = ?", DbFixtures.SHA_A);
                forwardOk = "ORPHAN_UNRECLAIMED".equals(finalStatus);
                obs.values.put("finalStatus", finalStatus);
            }
            boolean rewindOk = rewindMessages.size() == 4
                    && rewindMessages.stream().allMatch(m -> m.contains("cannot rewind"));
            obs.values.put("everPutImmutableRejected", everRejected);
            obs.values.put("everPutMessage", everMessage);
            obs.values.put("noRewindMessages", rewindMessages);
            obs.values.put("forwardTransitionOk", forwardOk);
            obs.detail = "ever_put 1->0 rejected=" + everRejected
                    + " (irreversible=" + everMessage.contains("irreversible") + ")"
                    + ", 4 rewinds rejected=" + rewindOk
                    + ", forward PUT_SUBMITTED->UPLOADED->ORPHAN ok=" + forwardOk;
            return everRejected && everMessage.contains("irreversible") && rewindOk && forwardOk;
        });
    }

    // ----------------------------------------------------------- SHORT_FENCE

    private static boolean tryAcquireShort(Connection c, String fenceId, String resource,
            String ownerKind, String ownerId, String orderId, String boundary) {
        try {
            ShortFenceGate.acquireShortTerm(c, fenceId, resource, ownerKind, ownerId, orderId, boundary, 0L);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static void runShortFence() {
        runNamed("SHORT_FENCE", obs -> {
            Path dir = Files.createDirectories(workDir.resolve("short-fence"));
            Map<String, Object> steps = new LinkedHashMap<>();
            boolean ok = true;
            try (BlocksDatabase db = DbFixtures.openFresh(dir.resolve("blocks.db"))) {
                Connection c = db.connection();
                DbFixtures.insertTexture(c, DbFixtures.SHA_A, "UPLOADED_REFERENCED", 1L, 1L);
                DbFixtures.insertBlockDef(c, "def1");
                DbFixtures.insertQuoteAndOrder(c, "q1", "o1", "def1");

                var first = ShortFenceGate.acquireShortTerm(c, "fence-1", "def:def1",
                        "ORDER", "o1", "o1", "bnd-1", 0L);
                boolean sActive = ShortFenceGate.STATE_ACTIVE.equals(first.fenceState())
                        && ShortFenceGate.isBlocking(first, false)
                        && ShortFenceGate.countBlockingShortTerm(c, "def:def1") == 1L;
                steps.put("activeAcquireBlocking", sActive);
                boolean sSecondRejected = !tryAcquireShort(c, "fence-2", "def:def1",
                        "DEF_LIFECYCLE", "del-1", null, "bnd-2");
                steps.put("secondAcquireSameResourceRejected", sSecondRejected);

                ShortFenceGate.markCommittedAwaitingAnchor(c, "fence-1", "bnd-1");
                var awaiting = ShortFenceGate.requireFence(c, "fence-1");
                boolean sAwaitBlocks = ShortFenceGate.isBlocking(awaiting, false)
                        && !ShortFenceGate.isBlocking(awaiting, true)
                        && ShortFenceGate.countBlockingShortTerm(c, "def:def1") == 1L;
                steps.put("awaitingUnprovenBlocksProvenDoesNot", sAwaitBlocks);
                boolean sAwaitSecondRejected = !tryAcquireShort(c, "fence-3", "def:def1",
                        "DEF_LIFECYCLE", "del-1", null, "bnd-3");
                steps.put("awaitingStillExcludesSecondAcquire", sAwaitSecondRejected);
                boolean sUnprovenReleaseRejected = false;
                try {
                    ShortFenceGate.releaseCommittedAwaitingAnchor(c, "fence-1", false);
                } catch (IllegalStateException ex) {
                    sUnprovenReleaseRejected = ShortFenceGate.STATE_AWAITING.equals(
                            ShortFenceGate.requireFence(c, "fence-1").fenceState());
                }
                steps.put("unprovenReleaseRejectedStateKept", sUnprovenReleaseRejected);
                ShortFenceGate.releaseCommittedAwaitingAnchor(c, "fence-1", true);
                boolean sProvedRelease = ShortFenceGate.countBlockingShortTerm(c, "def:def1") == 0L;
                steps.put("provenReleaseFreesResource", sProvedRelease);

                ShortFenceGate.acquireShortTerm(c, "fence-u", "drop:p1:1", "DROP", "p1", null,
                        "drp:p1:1:a1", 0L);
                var unknownFence = ShortFenceGate.assertUnknownKeepsActive(c, "fence-u");
                boolean sUnknownActive = ShortFenceGate.STATE_ACTIVE.equals(unknownFence.fenceState())
                        && ShortFenceGate.isBlocking(unknownFence, true);
                steps.put("unknownKeepsActive", sUnknownActive);
                boolean sUnknownReleaseRejected = false;
                try {
                    ShortFenceGate.releaseCommittedAwaitingAnchor(c, "fence-u", true);
                } catch (IllegalStateException ex) {
                    sUnknownReleaseRejected = ShortFenceGate.STATE_ACTIVE.equals(
                            ShortFenceGate.requireFence(c, "fence-u").fenceState());
                }
                steps.put("unknownCannotReleaseAsAwaiting", sUnknownReleaseRejected);
                ShortFenceGate.acquireShortTerm(c, "fence-u2", "brk:p1:1", "BREAK_SCRIPT", "p1", null,
                        "brk-vm:p1:1:a1", 0L);
                ShortFenceGate.markCommittedAwaitingAnchor(c, "fence-u2", "brk-vm:p1:1:a1");
                boolean sUnknownAwaitingDetected = false;
                try {
                    ShortFenceGate.assertUnknownKeepsActive(c, "fence-u2");
                } catch (IllegalStateException ex) {
                    sUnknownAwaitingDetected = true;
                }
                steps.put("unknownOnAwaitingDetected", sUnknownAwaitingDetected);

                ShortFenceGate.acquireLongTerm(c, "long-1", "order:o1", "ORDER", "o1", "o1",
                        "pay:o1:0:a1", 0L);
                boolean sLongAwaitingForbidden = false;
                try {
                    ShortFenceGate.markCommittedAwaitingAnchor(c, "long-1", "pay:o1:0:a1");
                } catch (IllegalStateException ex) {
                    sLongAwaitingForbidden = true;
                }
                steps.put("longTermAwaitingForbidden", sLongAwaitingForbidden);
                ShortFenceGate.releaseLongTerm(c, "long-1");

                //Logical-delete six conditions on def2.
                DbFixtures.insertBlockDef(c, "def2");
                ShortFenceGate.acquireShortTerm(c, "del-fence-2", "def:def2", "DEF_LIFECYCLE",
                        "del-op-2", null, "del:def2:0:a1", 0L);
                var clean = ShortFenceGate.checkLogicalDeleteSixConditions(
                        c, "def2", "del-op-2", "del:def2:0:a1", 0L);
                boolean sCleanAllowed = clean.allowed() && clean.ownDefFenceCount() == 1L;
                steps.put("logicalDeleteCleanAllowed", sCleanAllowed);
                steps.put("cleanCheck", clean.toString());

                DbFixtures.insertQuoteAndOrder(c, "q2", "o2", "def2");
                var blockedOrder = ShortFenceGate.checkLogicalDeleteSixConditions(
                        c, "def2", "del-op-2", "del:def2:0:a1", 0L);
                boolean sOrderBlocks = !blockedOrder.condition1NoNonterminalOrders()
                        && !blockedOrder.allowed();
                steps.put("logicalDeleteNonterminalOrderBlocks", sOrderBlocks);
                DbFixtures.exec(c, "UPDATE block_orders SET order_status = 'DELIVERED' WHERE order_id = 'o2'");
                var wrongRev = ShortFenceGate.checkLogicalDeleteSixConditions(
                        c, "def2", "del-op-2", "del:def2:0:a1", 99L);
                boolean sRevisionBlocks = wrongRev.condition1NoNonterminalOrders()
                        && !wrongRev.condition6FenceExclusivityAndRevision()
                        && !wrongRev.revisionMatches() && !wrongRev.allowed();
                steps.put("logicalDeleteWrongRevisionBlocks", sRevisionBlocks);

                Map<String, Boolean> breakStates = new LinkedHashMap<>();
                breakStates.put("PENDING", checkBreakStateBlocks(c, "p-pend", "PENDING"));
                breakStates.put("BOUNDARY_RESERVED", checkBreakStateBlocks(c, "p-res", "BOUNDARY_RESERVED"));
                breakStates.put("EXECUTING", checkBreakStateBlocks(c, "p-exec", "EXECUTING"));
                breakStates.put("UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY",
                        checkBreakStateBlocks(c, "p-unk", "UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY"));
                steps.put("breakStatesBlocked", breakStates);
                boolean sBreaks = breakStates.values().stream().allMatch(Boolean::booleanValue);

                DbFixtures.insertIntent(c, "i-p9", "b-p9", "BREAK");
                DbFixtures.exec(c, "INSERT INTO drop_ledger VALUES ('i-p9', NULL, 'p9', 1, 'def2', '{}', 'SKIP')");
                Map<String, Boolean> placementFences = new LinkedHashMap<>();
                placementFences.put("drop", checkPlacementFenceBlocks(c, "drop:p9:1", "DROP", "p9",
                        "drp:p9:1:a1", "fence-pf-drop"));
                placementFences.put("brk", checkPlacementFenceBlocks(c, "brk:p9:1", "BREAK_SCRIPT", "p9",
                        "brk-vm:p9:1:a1", "fence-pf-brk"));
                placementFences.put("brk-reconcile", checkPlacementFenceBlocks(c, "brk-reconcile:p9:1",
                        "BREAK_SCRIPT", "p9", "brk-rec:p9:1:a1", "fence-pf-rec"));
                steps.put("placementFencesBlockedThenReleased", placementFences);
                boolean sPlacement = placementFences.values().stream().allMatch(Boolean::booleanValue);

                ShortFenceGate.acquireLongTerm(c, "long-def2", "def:def2", "ORDER", "o2", "o2",
                        "pay:o2:0:a1", 0L);
                var foreign = ShortFenceGate.checkLogicalDeleteSixConditions(
                        c, "def2", "del-op-2", "del:def2:0:a1", 0L);
                boolean sForeignBlocks = foreign.foreignDefFenceCount() >= 1L
                        && !foreign.condition6FenceExclusivityAndRevision() && !foreign.allowed();
                steps.put("logicalDeleteForeignLongFenceBlocks", sForeignBlocks);
                ShortFenceGate.releaseLongTerm(c, "long-def2");
                var fin = ShortFenceGate.checkLogicalDeleteSixConditions(
                        c, "def2", "del-op-2", "del:def2:0:a1", 0L);
                boolean sFinalAllowed = fin.allowed();
                steps.put("logicalDeleteAllowedAfterRelease", sFinalAllowed);
                steps.put("finalCheck", fin.toString());

                ok = sActive && sSecondRejected && sAwaitBlocks && sAwaitSecondRejected
                        && sUnprovenReleaseRejected && sProvedRelease && sUnknownActive
                        && sUnknownReleaseRejected && sUnknownAwaitingDetected
                        && sLongAwaitingForbidden && sCleanAllowed && sOrderBlocks
                        && sRevisionBlocks && sBreaks && sPlacement && sForeignBlocks
                        && sFinalAllowed;
            }
            obs.values.put("steps", steps);
            obs.detail = "short-fence lifecycle + logical-delete six conditions allPass=" + ok
                    + " steps=" + steps.keySet();
            return ok;
        });
    }

    private static boolean checkBreakStateBlocks(Connection c, String placementId, String fireStatus)
            throws Exception {
        String intentId = "i-" + placementId;
        DbFixtures.insertIntent(c, intentId, "b-" + placementId, "BREAK");
        String dropBoundary;
        String scriptBoundary;
        String snapshot;
        String actor = "NULL";
        String token = "NULL";
        switch (fireStatus) {
            case "PENDING" -> {
                dropBoundary = "NULL"; scriptBoundary = "NULL"; snapshot = "PENDING";
            }
            case "BOUNDARY_RESERVED", "EXECUTING" -> {
                dropBoundary = "'drp:" + placementId + ":1:a1'";
                scriptBoundary = "'brk:" + placementId + ":1:a1'";
                snapshot = "OBSERVED"; actor = "'" + DbFixtures.UUID1 + "'"; token = "'tok'";
            }
            default -> {
                // UNKNOWN_PARTIAL: SKIP drop row (terminal), OBSERVED snapshot (test shape).
                dropBoundary = "NULL";
                scriptBoundary = "'brk-close:" + placementId + ":1:a1'";
                snapshot = "OBSERVED"; actor = "'" + DbFixtures.UUID1 + "'"; token = "'tok'";
            }
        }
        String dropStatus = "PENDING".equals(fireStatus) ? "PENDING"
                : fireStatus.startsWith("BOUNDARY") || fireStatus.equals("EXECUTING") ? "OBSERVED" : "SKIP";
        DbFixtures.exec(c, "INSERT INTO drop_ledger VALUES ('" + intentId + "', " + dropBoundary
                + ", '" + placementId + "', 1, 'def2', '{}', '" + dropStatus + "')");
        DbFixtures.exec(c, "INSERT INTO break_script_audit VALUES ('" + intentId + "', " + scriptBoundary
                + ", '" + placementId + "', 1, 'def2', 1, 'ACTIVE', '" + DbFixtures.WORLD1 + "', 0, 0, 0, "
                + actor + ", " + token + ", '" + snapshot + "', '" + fireStatus + "', 'r', 100)");
        var check = ShortFenceGate.checkLogicalDeleteSixConditions(
                c, "def2", "del-op-2", "del:def2:0:a1", 0L);
        boolean blocks = !check.condition5NoUnresolvedBreakScripts()
                && check.unresolvedBreakCount() >= 1L && !check.allowed();
        DbFixtures.exec(c, "DELETE FROM break_script_audit WHERE placement_id = ?", placementId);
        DbFixtures.exec(c, "DELETE FROM drop_ledger WHERE placement_id = ?", placementId);
        return blocks;
    }

    private static boolean checkPlacementFenceBlocks(Connection c, String resource, String ownerKind,
            String ownerId, String boundary, String fenceId) throws Exception {
        ShortFenceGate.acquireShortTerm(c, fenceId, resource, ownerKind, ownerId, null, boundary, 0L);
        var blocked = ShortFenceGate.checkLogicalDeleteSixConditions(
                c, "def2", "del-op-2", "del:def2:0:a1", 0L);
        boolean blocks = blocked.relatedPlacementFenceCount() >= 1L
                && !blocked.condition6FenceExclusivityAndRevision() && !blocked.allowed();
        ShortFenceGate.markCommittedAwaitingAnchor(c, fenceId, boundary);
        ShortFenceGate.releaseCommittedAwaitingAnchor(c, fenceId, true);
        var released = ShortFenceGate.checkLogicalDeleteSixConditions(
                c, "def2", "del-op-2", "del:def2:0:a1", 0L);
        return blocks && released.relatedPlacementFenceCount() == 0L;
    }

    // ------------------------------------------------------------ CORE V1

    private static void applyV1(Connection conn, Path v1Sql) throws Exception {
        String text = Files.readString(v1Sql, StandardCharsets.UTF_8);
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
            for (String chunk : text.split(";")) {
                String stmt = chunk.trim();
                if (!stmt.isEmpty()) {
                    st.execute(stmt);
                }
            }
        }
    }

    private static Connection openCoreDb(Path dbPath) throws Exception {
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA foreign_keys = ON");
        }
        return conn;
    }

    private static List<Map<String, Object>> tableInfo(Connection conn, String table) throws Exception {
        List<Map<String, Object>> cols = new ArrayList<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(\"" + table + "\")")) {
            while (rs.next()) {
                Map<String, Object> col = new LinkedHashMap<>();
                col.put("cid", (long) rs.getInt(1));
                col.put("name", rs.getString(2));
                col.put("type", rs.getString(3));
                col.put("notNull", rs.getInt(4) == 1);
                col.put("pk", (long) rs.getInt(6));
                cols.add(col);
            }
        }
        return cols;
    }

    private static void runCoreV1Schema(Path v1Sql) {
        runNamed("CORE_V1_SCHEMA", obs -> {
            boolean readable = Files.isRegularFile(v1Sql) && Files.isReadable(v1Sql);
            byte[] bytes = readable ? Files.readAllBytes(v1Sql) : new byte[0];
            v1SqlSha256 = sha256Hex(bytes);
            Path dir = Files.createDirectories(workDir.resolve("core-v1"));
            coreDbPath = dir.resolve("core-v1.db");
            Files.deleteIfExists(coreDbPath);
            List<Map<String, Object>> tableObs = new ArrayList<>();
            boolean allMatch = readable;
            boolean fkOn = false;
            List<String> actualTables = new ArrayList<>();
            try (Connection conn = openCoreDb(coreDbPath)) {
                applyV1(conn, v1Sql);
                try (Statement st = conn.createStatement();
                        ResultSet rs = st.executeQuery("PRAGMA foreign_keys")) {
                    fkOn = rs.next() && rs.getLong(1) == 1L;
                }
                try (Statement st = conn.createStatement();
                        ResultSet rs = st.executeQuery(
                                "SELECT name FROM sqlite_master WHERE type='table'"
                                        + " AND name NOT LIKE 'sqlite_%' ORDER BY name")) {
                    while (rs.next()) {
                        actualTables.add(rs.getString(1));
                    }
                }
                for (String table : V1_TABLES) {
                    var cols = tableInfo(conn, table);
                    List<String> names = cols.stream().map(m -> String.valueOf(m.get("name"))).toList();
                    List<String> expected = CoreSchemaVerifier.EXPECTED_COLUMNS.get(table);
                    boolean matches = names.equals(expected);
                    allMatch = allMatch && matches;
                    Map<String, Object> t = new LinkedHashMap<>();
                    t.put("table", table);
                    t.put("columns", names);
                    t.put("expectedColumns", expected);
                    t.put("matches", matches);
                    t.put("columnDetails", cols);
                    tableObs.add(t);
                }
            }
            boolean tablesOk = actualTables.size() == 9
                    && Set.copyOf(actualTables).equals(Set.copyOf(V1_TABLES));
            obs.values.put("v1SqlPath", v1Sql.toString());
            obs.values.put("v1SqlReadable", readable);
            obs.values.put("v1SqlSha256", v1SqlSha256);
            obs.values.put("v1SqlBytes", (long) bytes.length);
            obs.values.put("foreignKeysOn", fkOn);
            obs.values.put("actualTables", actualTables);
            obs.values.put("tables", tableObs);
            obs.values.put("expectedColumnSource", "CoreSchemaVerifier.EXPECTED_COLUMNS (V1 first 9 tables)");
            obs.detail = "V1 file readable=" + readable + " sha256=" + v1SqlSha256
                    + ", 9 tables=" + tablesOk + ", column names/order match=" + allMatch
                    + ", FK=" + fkOn;
            return readable && allMatch && tablesOk && fkOn
                    && v1SqlSha256.length() == 64;
        });
    }

    private static String independentPayloadHash(String key, String buyer, long amount, String reason)
            throws Exception {
        String text = "sink|" + key + "|" + buyer + "|fugu_coin|" + amount + "|"
                + (reason == null ? "" : reason);
        return sha256HexUtf8(text);
    }

    private static void runCorePayloadHash(Path v1Sql) {
        runNamed("CORE_PAYLOAD_HASH", obs -> {
            if (coreDbPath == null || !Files.isRegularFile(coreDbPath)) {
                Path dir = Files.createDirectories(workDir.resolve("core-v1"));
                coreDbPath = dir.resolve("core-v1.db");
                Files.deleteIfExists(coreDbPath);
                try (Connection conn = openCoreDb(coreDbPath)) {
                    applyV1(conn, v1Sql);
                }
            }
            String buyer1 = DbFixtures.UUID1;
            String buyer2 = DbFixtures.UUID2;
            List<Map<String, Object>> cases = new ArrayList<>();
            boolean hashesOk = true;
            Object[][] caseDefs = {
                    {"sink-p2-op1", buyer1, 150000L, null},
                    {"sink-p2-op2", buyer2, 250000L, "register-v1"},
                    {"sink-p2-op3", buyer1, 10000L, ""},
            };
            for (Object[] def : caseDefs) {
                String key = (String) def[0];
                String buyer = (String) def[1];
                long amount = (Long) def[2];
                String reason = (String) def[3];
                String production = CoreSchemaVerifier.computeExpectedCorePayloadHash(
                        key, buyer, amount, reason);
                String independent = independentPayloadHash(key, buyer, amount, reason);
                boolean matches = CoreSchemaVerifier.matchesExpectedCorePayloadHash(
                        independent, key, buyer, amount, reason)
                        && !CoreSchemaVerifier.matchesExpectedCorePayloadHash(
                                "0".repeat(64), key, buyer, amount, reason);
                hashesOk = hashesOk && production.equals(independent) && matches;
                Map<String, Object> c = new LinkedHashMap<>();
                c.put("key", key);
                c.put("buyer", buyer);
                c.put("amount", amount);
                c.put("reason", reason);
                c.put("production", production);
                c.put("independent", independent);
                c.put("matchesAndTamperRejected", matches);
                cases.add(c);
            }

            boolean sinkOk1 = false;
            boolean sinkOk2 = false;
            boolean legTamperRejected = false;
            boolean hashTamperRejected = false;
            String hash1 = independentPayloadHash("sink-p2-op1", buyer1, 150000L, null);
            try (Connection conn = openCoreDb(coreDbPath)) {
                DbFixtures.exec(conn, "INSERT INTO currencies VALUES ('fugu_coin', 2, 1)");
                DbFixtures.exec(conn, "INSERT INTO accounts VALUES ('acct-buyer1', ?, 'PLAYER', 'fugu_coin')", buyer1);
                DbFixtures.exec(conn, "INSERT INTO accounts VALUES ('acct-buyer2', ?, 'PLAYER', 'fugu_coin')", buyer2);
                DbFixtures.exec(conn, "INSERT INTO accounts VALUES ('system:sink', NULL, 'SINK', 'fugu_coin')");
                // Op1: reason null (hash over empty reason).
                DbFixtures.exec(conn, "INSERT INTO operations VALUES ('op-p2-1', 'sink-p2-op1', ?, 'COMMITTED',"
                        + " 'dep-p2', 1, ?, '2026-12-18T00:00:00Z')", hash1, buyer1);
                DbFixtures.exec(conn, "INSERT INTO postings(operation_id, account_id, currency_id, amount_minor, leg_kind)"
                        + " VALUES ('op-p2-1', 'acct-buyer1', 'fugu_coin', -150000, 'SINK')");
                DbFixtures.exec(conn, "INSERT INTO postings(operation_id, account_id, currency_id, amount_minor, leg_kind)"
                        + " VALUES ('op-p2-1', 'system:sink', 'fugu_coin', 150000, 'SINK')");
                var v1 = CoreSchemaVerifier.verifySinkOperation(conn, "sink-p2-op1", buyer1, 150000L, null, null, null);
                sinkOk1 = v1.passed() && v1.problems().isEmpty();
                // Leg tamper.
                DbFixtures.exec(conn, "UPDATE postings SET amount_minor = -149999"
                        + " WHERE operation_id = 'op-p2-1' AND account_id = 'acct-buyer1'");
                var vLeg = CoreSchemaVerifier.verifySinkOperation(conn, "sink-p2-op1", buyer1, 150000L, null, null, null);
                legTamperRejected = !vLeg.passed()
                        && vLeg.problems().stream().anyMatch(p -> p.contains("legs-mismatch"));
                DbFixtures.exec(conn, "UPDATE postings SET amount_minor = -150000"
                        + " WHERE operation_id = 'op-p2-1' AND account_id = 'acct-buyer1'");
                // Hash tamper.
                DbFixtures.exec(conn, "UPDATE operations SET payload_hash = ? WHERE operation_id = 'op-p2-1'",
                        "f".repeat(64));
                var vHash = CoreSchemaVerifier.verifySinkOperation(conn, "sink-p2-op1", buyer1, 150000L, null, null, null);
                hashTamperRejected = !vHash.passed()
                        && vHash.problems().stream().anyMatch(p -> p.contains("payload-hash-mismatch"));
                DbFixtures.exec(conn, "UPDATE operations SET payload_hash = ? WHERE operation_id = 'op-p2-1'", hash1);
                // Op2: reason present.
                String hash2 = independentPayloadHash("sink-p2-op2", buyer2, 250000L, "register-v1");
                DbFixtures.exec(conn, "INSERT INTO operations VALUES ('op-p2-2', 'sink-p2-op2', ?, 'COMMITTED',"
                        + " 'dep-p2', 1, ?, '2026-12-18T00:00:00Z')", hash2, buyer2);
                DbFixtures.exec(conn, "INSERT INTO postings(operation_id, account_id, currency_id, amount_minor, leg_kind)"
                        + " VALUES ('op-p2-2', 'acct-buyer2', 'fugu_coin', -250000, 'SINK')");
                DbFixtures.exec(conn, "INSERT INTO postings(operation_id, account_id, currency_id, amount_minor, leg_kind)"
                        + " VALUES ('op-p2-2', 'system:sink', 'fugu_coin', 250000, 'SINK')");
                var v2 = CoreSchemaVerifier.verifySinkOperation(conn, "sink-p2-op2", buyer2, 250000L,
                        "register-v1", null, null);
                sinkOk2 = v2.passed() && v2.problems().isEmpty();
            }
            obs.values.put("cases", cases);
            obs.values.put("verifySinkReasonNullPass", sinkOk1);
            obs.values.put("verifySinkReasonPresentPass", sinkOk2);
            obs.values.put("legTamperRejected", legTamperRejected);
            obs.values.put("payloadHashTamperRejected", hashTamperRejected);
            obs.detail = "production==independent on 3 cases=" + hashesOk
                    + ", sink verify null-reason=" + sinkOk1 + ", present-reason=" + sinkOk2
                    + ", leg tamper rejected=" + legTamperRejected
                    + ", hash tamper rejected=" + hashTamperRejected;
            return hashesOk && sinkOk1 && sinkOk2 && legTamperRejected && hashTamperRejected;
        });
    }

    // -------------------------------------------------------- ANCHOR checks

    private static void runAnchorRecapture() {
        runNamed("ANCHOR_RECAPTURE", obs -> {
            Path dir = Files.createDirectories(workDir.resolve("anchor-recapture"));
            // Two base movements -> success with 2 recaptures.
            var store = AnchorSupport.newStore(dir.resolve("store-ok"));
            AnchorSupport.publishInit(store, DbFixtures.SHA_C);
            var gate = new RuntimeExecutionGate();
            var publishGate = new AnchorPublishGate(store, gate);
            var permit = AnchorSupport.grantedExternal(gate, "b-gate-move");
            Deque<Boolean> moves = new ArrayDeque<>(List.of(true, true, false));
            ExternalEvidenceReader reader = request -> {
                long baseBefore = request.capturedBaseAnchorSeq();
                if (Boolean.TRUE.equals(moves.pollFirst())) {
                    try {
                        AnchorSupport.publishNormal(store, "b-other-" + baseBefore,
                                "LOCAL_COMMIT", "DONE", "DRAFT_LIFECYCLE", "",
                                AnchorSupport.emptyDigests(), DbFixtures.SHA_C, 0L);
                    } catch (java.io.IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
                return AnchorSupport.captured(baseBefore, 0L, 7L, Set.of());
            };
            var result = publishGate.publishWithEvidence(
                    AnchorSupport.baseCommand(reader, permit, store, 7L).build());
            boolean recaptureOk = result.status() == AnchorPublishGate.PublishStatus.ANCHOR_COMMIT_PROVED
                    && result.recapturesUsed() == 2 && result.anchorSeq() == 4L
                    && permit.state() == EffectLaunchPermit.PermitState.RETIRED_PROVED
                    && !gate.isHalted();
            obs.values.put("twoMovesStatus", result.status().name());
            obs.values.put("twoMovesRecaptures", (long) result.recapturesUsed());
            obs.values.put("twoMovesAnchorSeq", result.anchorSeq());
            obs.values.put("twoMovesPermitState", permit.state().name());
            obs.values.put("twoMovesGateHalted", gate.isHalted());

            // Third base movement -> HALTED_BASE_MOVED_EXCEEDED, no retire, target never published.
            var store2 = AnchorSupport.newStore(dir.resolve("store-stuck"));
            AnchorSupport.publishInit(store2, DbFixtures.SHA_C);
            var gate2 = new RuntimeExecutionGate();
            var publishGate2 = new AnchorPublishGate(store2, gate2);
            var permit2 = AnchorSupport.grantedExternal(gate2, "b-gate-stuck");
            ExternalEvidenceReader reader2 = request -> {
                long baseBefore = request.capturedBaseAnchorSeq();
                try {
                    AnchorSupport.publishNormal(store2,
                            "b-other-stuck-" + baseBefore + "-" + System.nanoTime(),
                            "LOCAL_COMMIT", "DONE", "DRAFT_LIFECYCLE", "",
                            AnchorSupport.emptyDigests(), DbFixtures.SHA_C, 0L);
                } catch (java.io.IOException ex) {
                    throw new IllegalStateException(ex);
                }
                return AnchorSupport.captured(baseBefore, 0L, 7L, Set.of());
            };
            var result2 = publishGate2.publishWithEvidence(
                    AnchorSupport.baseCommand(reader2, permit2, store2, 7L).build());
            var entries2 = store2.readWalEntriesStrict();
            boolean targetPublished = entries2.stream()
                    .anyMatch(e -> e.checkpoint().boundaryId().equals("b-gate-stuck"));
            boolean exceedOk = result2.status() == AnchorPublishGate.PublishStatus.HALTED_BASE_MOVED_EXCEEDED
                    && result2.recapturesUsed() == 2 && gate2.isHalted()
                    && !permit2.isRetired() && entries2.size() == 4 && !targetPublished;
            obs.values.put("thirdMoveStatus", result2.status().name());
            obs.values.put("thirdMoveRecaptures", (long) result2.recapturesUsed());
            obs.values.put("thirdMoveGateHalted", gate2.isHalted());
            obs.values.put("thirdMovePermitRetired", permit2.isRetired());
            obs.values.put("thirdMoveWalEntries", (long) entries2.size());
            obs.values.put("thirdMoveTargetPublished", targetPublished);
            obs.detail = "2 moves recaptured+proved=" + recaptureOk
                    + "; 3rd move HALTED_BASE_MOVED_EXCEEDED unretired unpublished=" + exceedOk;
            return recaptureOk && exceedOk;
        });
    }

    private static void runAnchorUnreadable() {
        runNamed("ANCHOR_UNREADABLE", obs -> {
            Path dir = Files.createDirectories(workDir.resolve("anchor-unreadable"));
            var store = AnchorSupport.newStore(dir.resolve("store"));
            AnchorSupport.publishInit(store, DbFixtures.SHA_C);
            var gate = new RuntimeExecutionGate();
            var publishGate = new AnchorPublishGate(store, gate);
            var permit = AnchorSupport.grantedExternal(gate, "b-gate-unreadable");
            ExternalEvidenceReader reader = request -> {
                Map<IndependentEvidenceArea, ExternalEvidenceReader.AreaEvidence> areas =
                        new EnumMap<>(IndependentEvidenceArea.class);
                areas.put(IndependentEvidenceArea.CORE,
                        AnchorSupport.areaEvidence(IndependentEvidenceArea.CORE, false,
                                "UNREADABLE_UNKNOWN", 7L, Set.of("x")));
                return new ExternalEvidenceReader.CapturedEvidence(1L, 0L, 7L, areas, Set.of("x"));
            };
            var result = publishGate.publishWithEvidence(
                    AnchorSupport.baseCommand(reader, permit, store, 7L).build());
            long walSize = store.readWalEntriesStrict().size();
            boolean ok = result.status() == AnchorPublishGate.PublishStatus.HALTED_UNREADABLE_EVIDENCE
                    && gate.isHalted() && walSize == 1L && !permit.isRetired();
            obs.values.put("status", result.status().name());
            obs.values.put("gateHalted", gate.isHalted());
            obs.values.put("walEntriesAfter", walSize);
            obs.values.put("permitRetired", permit.isRetired());
            obs.values.put("detail0", result.detail());
            obs.detail = "unreadable CORE -> HALTED_UNREADABLE_EVIDENCE, halted=" + gate.isHalted()
                    + ", WAL writes=0 (size=" + walSize + "), retired=" + permit.isRetired();
            return ok;
        });
    }

    // ------------------------------------------------------ FAILURE_REAL_STATE

    private static void runFailureRealState() {
        runNamed("FAILURE_REAL_STATE", obs -> {
            var fixture = AnchorSupport.buildClassifierFixture(workDir, "failure-real-state",
                    c -> {
                        try {
                            c.createStatement().executeUpdate(
                                    "INSERT INTO operation_fences(fence_id, resource_key, owner_kind, owner_id,"
                                            + " order_id, fence_kind, bound_boundary_id, fence_state, step_gen)"
                                            + " VALUES ('fence-1', 'res-1', 'FENCE_GC', 'owner-1', NULL,"
                                            + " 'OP_SHORT_TERM', 'b-open', 'ACTIVE', 0)");
                        } catch (Exception ex) {
                            throw new IllegalStateException(ex);
                        }
                    },
                    canonical -> AnchorSupport.normalRows(canonical, 2),
                    canonical -> AnchorSupport.normalRows(canonical, 2));
            var external = fixture.store().verifyExternalSelfConsistency();
            var report = fixture.classifier().classify(fixture.access(),
                    StartupClassifier.Step4Inputs.allReadable());
            boolean isStep3 = report.primaryHaltCode() == HaltCode.RESIDUAL_UNFINISHED
                    && report.primaryHaltCode().haltCode().equals("HALT-RESIDUAL-UNFINISHED");
            boolean noStep1a2a = report.observedReasons().stream().noneMatch(
                    s -> s.startsWith("Step1a") || s.startsWith("Step2a") || s.startsWith("Step2b"));
            boolean unresolvedOk = report.unresolvedReconciliation().stream()
                    .anyMatch(s -> s.contains("UNFINISHED_BOUNDARY:b1"))
                    && report.unresolvedReconciliation().stream()
                    .anyMatch(s -> s.contains("RESIDUAL_FENCE:fence-1"));
            boolean externalConsistent = external.ok();
            obs.values.put("primaryHaltCode", report.primaryHaltCode().name());
            obs.values.put("haltCode", report.primaryHaltCode().haltCode());
            obs.values.put("externalSelfConsistent", externalConsistent);
            obs.values.put("observedReasons", report.observedReasons());
            obs.values.put("unobservableChecks", report.unobservableChecks());
            obs.values.put("unresolvedReconciliation", report.unresolvedReconciliation());
            obs.detail = "consistent WAL+snapshot+mirror+DB with unfinished b1 + ACTIVE fence -> "
                    + report.primaryHaltCode().haltCode() + " (Step3), not Step1a/2a: "
                    + (isStep3 && noStep1a2a && unresolvedOk && externalConsistent);
            return isStep3 && noStep1a2a && unresolvedOk && externalConsistent;
        });
    }

    // ------------------------------------------------------- CHECKPOINT_23_24

    private static void runCheckpoint2324() {
        runNamed("CHECKPOINT_23_24", obs -> {
            Path dir = Files.createDirectories(workDir.resolve("checkpoint-23-24"));
            boolean ok = false;
            boolean tamperDetected = false;
            boolean restoredOk = false;
            CanonicalStateDigest.AnchorCheckpoint cp = null;
            int chainSize = 0;
            int storedSize = 0;
            boolean storedEqualsOk = false;
            boolean verifyOk = false;
            try (BlocksDatabase db = DbFixtures.openFresh(dir.resolve("blocks.db"))) {
                Connection c = db.connection();
                String canonical = CanonicalStateDigest.computeCanonicalStateDigest(c);
                cp = AnchorSupport.checkpoint(1L, "init:" + AnchorSupport.RSET, 1L, "INIT_EMPTY",
                        null, "INIT", AnchorSupport.RSET, AnchorSupport.genesisPrev(),
                        canonical, AnchorSupport.emptyDigests());
                AnchorSupport.insertCheckpoint(c, cp);
                var stored = CanonicalStateDigest.AnchorCheckpoint.readStored(c, 1L);
                chainSize = cp.chainInput23().size();
                storedSize = cp.stored24().size();
                storedEqualsOk = cp.storedEquals(stored);
                verifyOk = stored.verifyEventChainDigest();
                DbFixtures.exec(c, "UPDATE integrity_checkpoints SET created_epoch_ms = created_epoch_ms + 1"
                        + " WHERE anchor_seq = 1");
                var drifted = CanonicalStateDigest.AnchorCheckpoint.readStored(c, 1L);
                tamperDetected = !cp.storedEquals(drifted) && !drifted.verifyEventChainDigest();
                DbFixtures.exec(c, "UPDATE integrity_checkpoints SET created_epoch_ms = created_epoch_ms - 1"
                        + " WHERE anchor_seq = 1");
                var restored = CanonicalStateDigest.AnchorCheckpoint.readStored(c, 1L);
                restoredOk = cp.storedEquals(restored) && restored.verifyEventChainDigest();
                ok = chainSize == 23 && storedSize == 24 && storedEqualsOk && verifyOk
                        && tamperDetected && restoredOk;
            }
            obs.values.put("chainInputSize", (long) chainSize);
            obs.values.put("storedSize", (long) storedSize);
            obs.values.put("storedEqualsAfterReadBack", storedEqualsOk);
            obs.values.put("verifyEventChainDigest", verifyOk);
            obs.values.put("oneColumnTamperDetected(storedEquals+verify)", tamperDetected);
            obs.values.put("restoredAfterTamperOk", restoredOk);
            obs.values.put("checkpointEventChainDigest", cp == null ? "null" : cp.eventChainDigest());
            obs.detail = "DB readStored 24-col equals + 23-col chain verify=" + (storedEqualsOk && verifyOk)
                    + "; 1-col DB tamper (created_epoch_ms+1) detected=" + tamperDetected
                    + "; restored=" + restoredOk;
            return ok;
        });
    }
}
