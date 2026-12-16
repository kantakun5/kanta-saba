package dev.fugu.gacha.ledger;

import dev.fugu.gacha.GachaLedgerDb;
import dev.fugu.gacha.GachaLedgerTransitionManifest;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/**
 * Offline lossless downgrade exporter (design contract 1.3), run only while the server is fully
 * stopped: {@code java -cp FuguGacha.jar dev.fugu.gacha.ledger.GachaLedgerExportTool
 * --plugin-dir <dir> [--dry-run]}.
 *
 * <p>Steps 1-5: exclusive lock + integrity/checkpoint; closed non-terminal zero-count inspection
 * (any hit aborts without changes); generation of the 7 YAML forms into a waiting-generation
 * directory (never directly over live files); pending evidence in the waiting manifest only; and
 * finally the approved all-set switch — waiting files are placed live, the checkpointed DB moves
 * to {@code gacha-ledger.db.epoch<N>.archived} with empty {@code -wal}/{@code -shm} removed, the
 * live files are read back, and only then the current manifest becomes
 * {@code EXPORTED_FOR_DOWNGRADE}. A crash before that point leaves startup fail-closed on both
 * versions; rerunning resumes step 5 from the waiting generation idempotently.
 */
public final class GachaLedgerExportTool {
    public static final String WAITING_DIR_NAME = "ledger-export-waiting";
    public static final int EXIT_OK = 0;
    public static final int EXIT_FAIL_CLOSED = 2;

    private GachaLedgerExportTool() {}

    /** Decodes {@code item_bytes}/{@code prize_bytes} written by Lane A1 into an ItemStack. */
    @FunctionalInterface
    public interface ItemBytesDecoder {
        ItemStack decode(byte[] bytes);
    }

    public record ExportReport(
            long transitionEpoch,
            Map<String, Long> nonTerminalCounts,
            Map<String, String> waitingYamlSha256,
            Path waitingDir,
            boolean switchedLive) {
        public ExportReport {
            nonTerminalCounts =
                    nonTerminalCounts == null ? Map.of() : Map.copyOf(nonTerminalCounts);
            waitingYamlSha256 =
                    waitingYamlSha256 == null ? Map.of() : Map.copyOf(waitingYamlSha256);
        }

        public boolean hasNonTerminalBlockers() {
            return nonTerminalCounts.values().stream().anyMatch(v -> v != null && v > 0L);
        }
    }

    public static void main(String[] args) {
        Path pluginDir = null;
        boolean dryRun = false;
        for (int i = 0; i < args.length; i++) {
            if ("--plugin-dir".equals(args[i]) && i + 1 < args.length) {
                pluginDir = Path.of(args[++i]);
            } else if ("--dry-run".equals(args[i])) {
                dryRun = true;
            } else {
                System.err.println("ERR INVALID_ARGUMENT usage: --plugin-dir <dir> [--dry-run]");
                System.exit(EXIT_FAIL_CLOSED);
            }
        }
        if (pluginDir == null) {
            System.err.println("ERR INVALID_ARGUMENT usage: --plugin-dir <dir> [--dry-run]");
            System.exit(EXIT_FAIL_CLOSED);
        }
        int code = run(pluginDir, dryRun);
        if (code != EXIT_OK) {
            System.exit(code);
        }
    }

    /** Default decoder: Lane A1 stores Bukkit YAML-serialized ItemStack bytes. */
    public static ItemBytesDecoder defaultItemBytesDecoder() {
        return bytes -> {
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            try {
                String text = new String(bytes, StandardCharsets.UTF_8);
                YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(text));
                Map<String, Object> values = yaml.getValues(false);
                if (values.isEmpty()) {
                    return null;
                }
                return ItemStack.deserialize(values);
            } catch (RuntimeException ex) {
                return null;
            }
        };
    }

    public static int run(Path pluginDir, boolean dryRun) {
        return run(pluginDir, dryRun, defaultItemBytesDecoder());
    }

    public static int run(Path pluginDir, boolean dryRun, ItemBytesDecoder decoder) {
        Objects.requireNonNull(pluginDir, "pluginDir");
        Objects.requireNonNull(decoder, "decoder");
        Path dir = pluginDir.toAbsolutePath();
        try (var lock = GachaLedgerTransitionManifest.acquireLock(dir)) {
            Path db = dir.resolve(GachaLedgerDb.DB_FILE_NAME);
            // Resume path: a previous run already archived the DB; finish step 5 idempotently.
            if (!Files.isRegularFile(db)) {
                return resumeStep5IfPossible(dir) ? EXIT_OK : EXIT_FAIL_CLOSED;
            }
            try (Connection conn = GachaLedgerDb.openConnection(db)) {
                if (!GachaLedgerDb.integrityCheckOk(conn)) {
                    System.err.println("ERR LEDGER_FROZEN integrity_check failed");
                    return EXIT_FAIL_CLOSED;
                }
                GachaLedgerDb.CheckpointResult cp = checkpoint(conn);
                if (!cp.isTruncated()) {
                    System.err.println("ERR LEDGER_FROZEN wal_checkpoint(TRUNCATE) not clean: busy="
                            + cp.busy() + " log=" + cp.logPages() + " checkpointed=" + cp.checkpointedPages());
                    return EXIT_FAIL_CLOSED;
                }
                // Legacy DBs may predate delivery_entitlements.player_uuid; add it (default '')
                // so the pending-prize export can resolve owners directly with indirect fallback.
                GachaLedgerDb.ensureDeliveryPlayerUuidColumn(conn);
                long epoch = metaLong(conn, "transition_epoch", 1L);
                Map<String, Long> counts = countNonTerminal(conn);
                if (counts.values().stream().anyMatch(v -> v > 0L)) {
                    System.err.println("ERR LEDGER_FROZEN non-terminal rows remain: " + counts);
                    return EXIT_FAIL_CLOSED;
                }
                Path waitingDir = dir.resolve(WAITING_DIR_NAME + "-" + epoch);
                Map<String, String> yamlSha = generateWaitingGeneration(conn, waitingDir, decoder);
                long now = System.currentTimeMillis();
                String oldDbSha = GachaLedgerTransitionManifest.sha256Hex(db);
                // DB evidence is recorded separately from input_yaml_sha256: the DB file hash
                // plus a digest of non-terminal counts and ticket-shop totals.
                Map<String, String> dbEvidence = new LinkedHashMap<>();
                dbEvidence.put("gacha-ledger.db.sha256", oldDbSha);
                dbEvidence.put("db-evidence.sha256", dbEvidenceDigest(conn));
                Map<String, String> evidence = new LinkedHashMap<>(yamlSha);
                evidence.putAll(dbEvidence);
                var waitingManifest =
                        new GachaLedgerTransitionManifest.Manifest(
                                GachaLedgerTransitionManifest.STATUS_EXPORT_PENDING,
                                epoch, now, yamlSha, evidence);
                GachaLedgerTransitionManifest.writeAtomic(
                        waitingDir.resolve("ledger-transition-manifest.pending.json"), waitingManifest);
                if (dryRun) {
                    System.out.println("OK export-dry-run epoch=" + epoch + " waiting=" + waitingDir);
                    return EXIT_OK;
                }
                switchLiveLocked(conn, dir, waitingDir, epoch, yamlSha, evidence, now);
                System.out.println("OK export-complete epoch=" + epoch);
                return EXIT_OK;
            } catch (SQLException | IOException ex) {
                System.err.println("ERR LEDGER_FROZEN export failed closed: " + ex.getMessage());
                return EXIT_FAIL_CLOSED;
            }
        } catch (RuntimeException ex) {
            System.err.println("ERR LEDGER_FROZEN export failed closed: " + ex.getMessage());
            return EXIT_FAIL_CLOSED;
        }
    }

    private static boolean resumeStep5IfPossible(Path dir) {
        Path waitingDir = findWaitingDirWithManifest(dir);
        if (waitingDir == null) {
            System.err.println("ERR LEDGER_FROZEN gacha-ledger.db missing and no waiting generation");
            return false;
        }
        GachaLedgerTransitionManifest.Manifest pending;
        try {
            pending =
                    GachaLedgerTransitionManifest.load(
                            waitingDir.resolve("ledger-transition-manifest.pending.json"));
        } catch (RuntimeException ex) {
            System.err.println("ERR LEDGER_FROZEN waiting manifest unreadable: " + ex.getMessage());
            return false;
        }
        // The archived DB must exist and match the recorded DB evidence hash.
        Path archived =
                dir.resolve(
                        GachaLedgerDb.DB_FILE_NAME
                                + ".epoch"
                                + pending.transitionEpoch()
                                + ".archived");
        String expectedDbSha = pending.inputYamlSha256().get("gacha-ledger.db.sha256");
        if (!Files.isRegularFile(archived) || expectedDbSha == null) {
            System.err.println("ERR LEDGER_FROZEN archived DB missing for epoch=" + pending.transitionEpoch());
            return false;
        }
        try {
            String actualDbSha = GachaLedgerTransitionManifest.sha256Hex(archived);
            if (!expectedDbSha.equalsIgnoreCase(actualDbSha)) {
                System.err.println("ERR LEDGER_FROZEN archived DB sha mismatch");
                return false;
            }
            // Orphan sidecars from the archived generation are removed (DB itself stays archived).
            Files.deleteIfExists(dir.resolve(GachaLedgerDb.DB_FILE_NAME + "-wal"));
            Files.deleteIfExists(dir.resolve(GachaLedgerDb.DB_FILE_NAME + "-shm"));
        } catch (IOException ex) {
            System.err.println("ERR LEDGER_FROZEN resume archive check failed: " + ex.getMessage());
            return false;
        }
        Map<String, String> currentSha = GachaLedgerTransitionManifest.sha256OfLegacyYamlFiles(dir);
        for (String name : GachaLedgerTransitionManifest.LEGACY_YAML_FILES) {
            String expected = pending.exportedYamlSha256().get(name);
            String actual = currentSha.get(name);
            if (expected != null && !expected.equals(actual)) {
                try {
                    placeWaitingFiles(dir, waitingDir);
                } catch (IOException ex) {
                    System.err.println("ERR LEDGER_FROZEN resume placement failed: " + ex.getMessage());
                    return false;
                }
                currentSha = GachaLedgerTransitionManifest.sha256OfLegacyYamlFiles(dir);
            }
        }
        for (String name : GachaLedgerTransitionManifest.LEGACY_YAML_FILES) {
            String expected = pending.exportedYamlSha256().get(name);
            if (expected != null && !expected.equals(currentSha.get(name))) {
                System.err.println("ERR LEDGER_FROZEN resume readback mismatch for " + name);
                return false;
            }
        }
        long now = System.currentTimeMillis();
        var current =
                new GachaLedgerTransitionManifest.Manifest(
                        GachaLedgerTransitionManifest.STATUS_EXPORTED_FOR_DOWNGRADE,
                        pending.transitionEpoch(), now, pending.exportedYamlSha256(),
                        pending.inputYamlSha256());
        GachaLedgerTransitionManifest.writeCurrent(dir, current);
        System.out.println("OK export-resumed epoch=" + pending.transitionEpoch());
        return true;
    }

    /** Digest of non-terminal counts + ticket-shop totals, recorded as separate DB evidence. */
    static String dbEvidenceDigest(Connection conn) throws SQLException {
        StringBuilder sb = new StringBuilder();
        sb.append(countNonTerminal(conn).toString());
        try (Statement st = conn.createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT COUNT(*), COALESCE(SUM(bought_count),0) FROM ticket_shop_daily")) {
            if (rs.next()) {
                sb.append("|ticket-shop-count=").append(rs.getLong(1));
                sb.append("|ticket-shop-total=").append(rs.getLong(2));
            }
        }
        return GachaLedgerTransitionManifest.sha256Hex(
                sb.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static Path findWaitingDirWithManifest(Path dir) {
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (var stream = Files.list(dir)) {
            return stream
                    .filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith(WAITING_DIR_NAME))
                    .filter(p -> Files.isRegularFile(p.resolve("ledger-transition-manifest.pending.json")))
                    .findFirst()
                    .orElse(null);
        } catch (IOException ex) {
            return null;
        }
    }

    private static void switchLiveLocked(
            Connection conn,
            Path dir,
            Path waitingDir,
            long epoch,
            Map<String, String> yamlSha,
            Map<String, String> inputEvidence,
            long now) throws IOException, SQLException {
        conn.close();
        // Order (design 1.3 step 5): archive the checkpointed DB first, clear empty
        // sidecars, place the waiting YAML set, verify readback, then confirm the manifest.
        Path db = dir.resolve(GachaLedgerDb.DB_FILE_NAME);
        Path archived = dir.resolve(GachaLedgerDb.DB_FILE_NAME + ".epoch" + epoch + ".archived");
        Files.move(db, archived, StandardCopyOption.REPLACE_EXISTING);
        Files.deleteIfExists(Path.of(db + "-wal"));
        Files.deleteIfExists(Path.of(db + "-shm"));
        placeWaitingFiles(dir, waitingDir);
        Map<String, String> readback = GachaLedgerTransitionManifest.sha256OfLegacyYamlFiles(dir);
        for (String name : GachaLedgerTransitionManifest.LEGACY_YAML_FILES) {
            String expected = yamlSha.get(name);
            if (expected != null && !expected.equals(readback.get(name))) {
                throw new IOException("export readback mismatch for " + name);
            }
        }
        var current =
                new GachaLedgerTransitionManifest.Manifest(
                        GachaLedgerTransitionManifest.STATUS_EXPORTED_FOR_DOWNGRADE,
                        epoch, now, yamlSha, inputEvidence);
        GachaLedgerTransitionManifest.writeCurrent(dir, current);
    }

    private static void placeWaitingFiles(Path dir, Path waitingDir) throws IOException {
        for (String name : GachaLedgerTransitionManifest.LEGACY_YAML_FILES) {
            Path source = waitingDir.resolve(name);
            if (Files.isRegularFile(source)) {
                Files.copy(source, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Path pendingSource = waitingDir.resolve("ledger-transition-manifest.pending.json");
        if (Files.isRegularFile(pendingSource)) {
            Files.copy(
                    pendingSource,
                    GachaLedgerTransitionManifest.waitingManifestPath(dir),
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ---- step 2: closed non-terminal inspection ----

    public static Map<String, Long> countNonTerminal(Connection conn) throws SQLException {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("ticket_consumptions", countWhere(conn,
                "SELECT COUNT(*) FROM ticket_consumptions WHERE state IN ('RESERVED','CONSUMPTION_UNKNOWN_FROZEN')"));
        out.put("delivery_entitlements", countWhere(conn,
                "SELECT COUNT(*) FROM delivery_entitlements WHERE state IN "
                        + "('DELIVERY_DISPATCHED_VERIFYING','PARTIAL_DELIVERED_PAUSED','DELIVERY_UNKNOWN_FROZEN') "
                        + "OR unknown_qty > 0"));
        out.put("payment_attempts", countWhere(conn,
                "SELECT COUNT(*) FROM payment_attempts WHERE state IN "
                        + "('PENDING_CHARGE','CHARGE_CONFIRMED_PENDING_FULFILL','CHARGE_UNKNOWN_FROZEN',"
                        + "'CHARGE_CONFIRMED_UNFULFILLED_FROZEN','REFUND_PENDING','REFUND_UNKNOWN_FROZEN',"
                        + "'FROZEN_AWAITING_CORE_RECONCILE','LEDGER_CONTRADICTION_FROZEN')"));
        out.put("slot_spins_disallowed", countDisallowedSlotSpins(conn));
        out.put("casino_wager_pending_holds", countWhere(conn,
                "SELECT COUNT(*) FROM casino_wager_pending_holds WHERE state IN "
                        + "('RESERVED','WAGER_RESERVATION_FROZEN')"));
        out.put("drop_pity_counters", countWhere(conn,
                "SELECT COUNT(*) FROM drop_pity_counters WHERE miss_streak > 0"));
        out.put("gacha_sessions_companion", countWhere(conn,
                "SELECT COUNT(*) FROM gacha_sessions WHERE origin='COMPANION'"));
        out.put("companion_request_ledger", countWhere(conn,
                "SELECT COUNT(*) FROM companion_request_ledger WHERE ack_status IN ('PENDING','FROZEN')"));
        return out;
    }

    /**
     * Disallowed slot rows = total - provably-allowed. The allowed predicate requires explicit
     * non-NULL evidence, so SQL UNKNOWN rows are counted as disallowed (never dropped).
     */
    public static long countDisallowedSlotSpins(Connection conn) throws SQLException {
        long total = countWhere(conn, "SELECT COUNT(*) FROM slot_spins");
        long allowed = countWhere(conn,
                "SELECT COUNT(*) FROM slot_spins WHERE "
                        + "(state='SETTLED_TICKET_EVALUATED' AND stats_recorded=1 AND ("
                        + "(jackpot_required=0 AND jackpot_state='NOT_STARTED') OR "
                        + "(jackpot_required=1 AND jackpot_state IN ('COMMITTED','SKIPPED_BELOW_MIN','REFUNDED')))) "
                        + "OR (state IN ('PRE_HOLD_CONFIRMED_CANCELLED','NOT_STARTED_CANCELLED') "
                        + "AND stats_recorded=0 AND jackpot_state='NOT_STARTED' "
                        + "AND hold_state IN ('NOT_STARTED','STARTED') "
                        + "AND hold_settle_state='NOT_STARTED' AND win_transfer_state='NOT_STARTED')");
        return Math.max(0L, total - allowed);
    }

    // ---- step 3: waiting generation ----

    static Map<String, String> generateWaitingGeneration(
            Connection conn, Path waitingDir, ItemBytesDecoder decoder) throws IOException, SQLException {
        Files.createDirectories(waitingDir);
        exportPity(conn, waitingDir);
        exportPendingPrizes(conn, waitingDir, decoder);
        exportSessions(conn, waitingDir, decoder);
        exportChestClaims(conn, waitingDir);
        exportTicketShop(conn, waitingDir);
        exportGokujo(conn, waitingDir);
        exportCasinoWagers(conn, waitingDir);
        Map<String, String> sha = new LinkedHashMap<>();
        for (String name : GachaLedgerTransitionManifest.LEGACY_YAML_FILES) {
            Path file = waitingDir.resolve(name);
            sha.put(name, Files.isRegularFile(file)
                    ? GachaLedgerTransitionManifest.sha256Hex(file)
                    : GachaLedgerTransitionManifest.sha256Hex(new byte[0]));
        }
        return sha;
    }

    private static void exportPity(Connection conn, Path waitingDir) throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT player_uuid, rarity, streak FROM gacha_upside_pity")) {
            while (rs.next()) {
                String key = rs.getString(1) + "." + rs.getString(2).toLowerCase(java.util.Locale.ROOT);
                yaml.set(key, rs.getInt(3));
            }
        }
        yaml.save(waitingDir.resolve("pity.yml").toFile());
    }

    private static void exportPendingPrizes(Connection conn, Path waitingDir, ItemBytesDecoder decoder)
            throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        Map<String, List<ItemStack>> byPlayer = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT CASE "
                                + "WHEN d.player_uuid IS NOT NULL AND d.player_uuid<>'' THEN d.player_uuid "
                                + "WHEN d.parent_kind='PLAYER_DELIVERY' THEN d.parent_attempt_or_session_id "
                                + "ELSE COALESCE("
                                + "(SELECT player_uuid FROM payment_attempts WHERE attempt_id=d.payment_attempt_id),"
                                + "(SELECT player_uuid FROM ticket_consumptions WHERE attempt_id=d.attempt_id),"
                                + "(SELECT player_uuid FROM gacha_sessions WHERE session_id=d.parent_attempt_or_session_id),"
                                + "(SELECT player_uuid FROM slot_spins WHERE spin_id=d.parent_attempt_or_session_id),"
                                + "(SELECT player_uuid FROM slot_spins WHERE spin_id=d.attempt_id),"
                                + "(SELECT player_uuid FROM payment_attempts WHERE attempt_id=d.parent_attempt_or_session_id),"
                                + "(SELECT player_uuid FROM ticket_consumptions WHERE attempt_id=d.parent_attempt_or_session_id),"
                                + "'') END AS owner_uuid, d.item_bytes FROM delivery_entitlements d "
                                + "WHERE d.state='PENDING_DELIVERY' AND d.confirmed_delivered_qty=0 AND d.unknown_qty=0 "
                                + "ORDER BY d.created_ms")) {
            while (rs.next()) {
                byte[] bytes = rs.getBytes(2);
                ItemStack stack = decoder.decode(bytes);
                if (stack == null) {
                    throw new IllegalStateException(
                            "pending delivery item_bytes cannot be decoded losslessly for player "
                                    + rs.getString(1) + " (bytes=" + (bytes == null ? 0 : bytes.length) + ")");
                }
                byPlayer.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(stack);
            }
        }
        for (Map.Entry<String, List<ItemStack>> e : byPlayer.entrySet()) {
            yaml.set(e.getKey() + ".items", e.getValue());
        }
        yaml.save(waitingDir.resolve("pending-prizes.yml").toFile());
    }

    private static void exportSessions(Connection conn, Path waitingDir, ItemBytesDecoder decoder)
            throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT player_uuid, ticket_rarity, level, upside, pity_forced, material_name, "
                                + "enchant_label, enchant_key, revealed, reroll_used, free_spin, created_at_ms, prize_bytes "
                                + "FROM gacha_sessions WHERE origin IN ('CLASSIC','LEGACY_CLASSIC')")) {
            while (rs.next()) {
                String base = rs.getString(1);
                yaml.set(base + ".ticketRarity", rs.getString(2));
                yaml.set(base + ".level", rs.getInt(3));
                yaml.set(base + ".upside", rs.getInt(4) == 1);
                yaml.set(base + ".pityForced", rs.getInt(5) == 1);
                yaml.set(base + ".materialName", rs.getString(6));
                yaml.set(base + ".enchantLabel", rs.getString(7));
                yaml.set(base + ".enchantKey", rs.getString(8));
                yaml.set(base + ".revealed", rs.getInt(9) == 1);
                yaml.set(base + ".rerollUsed", rs.getInt(10) == 1);
                yaml.set(base + ".freeSpin", rs.getInt(11) == 1);
                yaml.set(base + ".createdAtMs", rs.getLong(12));
                byte[] bytes = rs.getBytes(13);
                ItemStack prize = bytes == null ? null : decoder.decode(bytes);
                if (bytes != null && prize == null) {
                    throw new IllegalStateException(
                            "session prize_bytes cannot be decoded losslessly for player " + base);
                }
                yaml.set(base + ".prize", prize);
            }
        }
        yaml.save(waitingDir.resolve("sessions.yml").toFile());
    }

    private static void exportChestClaims(Connection conn, Path waitingDir) throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT player_uuid, world_uuid, x, y, z FROM chest_claims")) {
            while (rs.next()) {
                String key = "claims." + rs.getString(1) + "_" + rs.getString(2).toLowerCase(java.util.Locale.ROOT)
                        + "_" + rs.getInt(3) + "_" + rs.getInt(4) + "_" + rs.getInt(5);
                yaml.set(key, true);
            }
        }
        yaml.save(waitingDir.resolve("chest-claims.yml").toFile());
    }

    private static void exportTicketShop(Connection conn, Path waitingDir) throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT player_uuid, period_id, bought_count FROM ticket_shop_daily")) {
            while (rs.next()) {
                yaml.set(rs.getString(1) + "." + rs.getString(2).toLowerCase(java.util.Locale.ROOT), rs.getInt(3));
            }
        }
        yaml.save(waitingDir.resolve("ticket-shop.yml").toFile());
    }

    private static void exportGokujo(Connection conn, Path waitingDir) throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM gokujo_wins")) {
            while (rs.next()) {
                String base = "claims." + rs.getString("claim_id");
                yaml.set(base + ".playerId", rs.getString("player_uuid"));
                yaml.set(base + ".playerName", rs.getString("player_name"));
                yaml.set(base + ".prizeId", rs.getString("prize_id"));
                yaml.set(base + ".prizeLabel", rs.getString("prize_label"));
                yaml.set(base + ".createdAtMs", rs.getLong("created_at_ms"));
                yaml.set(base + ".fulfilled", rs.getInt("fulfilled") == 1);
                yaml.set(base + ".fulfilledBy", rs.getString("fulfilled_by"));
                yaml.set(base + ".fulfilledAtMs", rs.getLong("fulfilled_at_ms"));
                yaml.set(base + ".note", rs.getString("note"));
            }
        }
        yaml.save(waitingDir.resolve("gokujo-wins.yml").toFile());
    }

    private static void exportCasinoWagers(Connection conn, Path waitingDir) throws IOException, SQLException {
        YamlConfiguration yaml = new YamlConfiguration();
        // wagered.<player>.<yamlDay> = settled + legacy-unclassified + SUM(ATTACHED holds),
        // for every (player, day) in settled UNION attached-holds (ATTACHED-only groups included).
        java.util.Map<String, long[]> totals = new java.util.LinkedHashMap<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT player_uuid, day_key, settled_minor, legacy_unclassified_base_minor "
                                + "FROM casino_wager_daily_settled")) {
            while (rs.next()) {
                String key = rs.getString(1) + "|" + rs.getString(2);
                totals.put(key, new long[] {rs.getLong(3) + rs.getLong(4), 0L});
            }
        }
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT hold_op_id, player_uuid, day_key, amount_minor "
                                + "FROM casino_wager_pending_holds WHERE state='ATTACHED'")) {
            while (rs.next()) {
                String player = rs.getString(2);
                String day = rs.getString(3);
                String base = "pending." + rs.getString(1);
                yaml.set(base + ".player", player);
                yaml.set(base + ".day", yamlDay(day));
                yaml.set(base + ".amount", rs.getLong(4));
                String key = player + "|" + day;
                totals.computeIfAbsent(key, k -> new long[] {0L, 0L})[1] += rs.getLong(4);
            }
        }
        for (java.util.Map.Entry<String, long[]> e : totals.entrySet()) {
            String[] parts = e.getKey().split("\\|", -1);
            yaml.set(
                    "wagered." + parts[0] + "." + yamlDay(parts[1]),
                    e.getValue()[0] + e.getValue()[1]);
        }
        yaml.save(waitingDir.resolve("casino-wagers.yml").toFile());
    }

    private static long sumAttached(Connection conn, String player, String day) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT COALESCE(SUM(amount_minor),0) FROM casino_wager_pending_holds "
                        + "WHERE player_uuid=? AND day_key=? AND state='ATTACHED'")) {
            ps.setString(1, player);
            ps.setString(2, day);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    // ---- helpers ----

    /** ISO day key ({@code YYYY-MM-DD}) -> YAML day key ({@code YYYY_MM_DD}). */
    public static String yamlDay(String isoDay) {
        if (isoDay == null || isoDay.isBlank()) {
            throw new IllegalArgumentException("empty day key");
        }
        String converted = isoDay.trim().replace('-', '_');
        // Validate the ISO form before converting so malformed days fail loudly.
        LocalDate.parse(isoDay.trim());
        return converted;
    }

    /** YAML day key ({@code YYYY_MM_DD}) -> ISO day key ({@code YYYY-MM-DD}). */
    public static String isoDay(String yamlDay) {
        if (yamlDay == null || yamlDay.isBlank()) {
            throw new IllegalArgumentException("empty day key");
        }
        String iso = yamlDay.trim().replace('_', '-');
        LocalDate.parse(iso);
        return iso;
    }

    public static String base64(byte[] bytes) {
        return bytes == null ? "" : Base64.getEncoder().encodeToString(bytes);
    }

    static GachaLedgerDb.CheckpointResult checkpoint(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (!rs.next()) {
                return new GachaLedgerDb.CheckpointResult(-1, -1, -1);
            }
            return new GachaLedgerDb.CheckpointResult(rs.getLong(1), rs.getLong(2), rs.getLong(3));
        }
    }

    static long countWhere(Connection conn, String sql) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    static long metaLong(Connection conn, String key, long fallback) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT value FROM schema_meta WHERE key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return fallback;
                }
                try {
                    return Long.parseLong(rs.getString(1).trim());
                } catch (NumberFormatException ex) {
                    return fallback;
                }
            }
        }
    }
}
