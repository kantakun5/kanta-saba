package dev.fugu.core.economy;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.economy.PriceOracleService.BasePrice;
import dev.fugu.api.economy.PriceOracleService.TableReset;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** SQLite-backed Price Oracle catalog. */
public final class PriceOracleCore implements PriceOracleService {
    /** Same band as ProposalSchemaValidator (D-047). */
    public static final double MAX_DELTA = 0.03;
    /** D-047: same target cannot re-apply within 24h after a real apply (version>=1). */
    public static final long COOLDOWN_SEC = 86_400L;
    /** Early-game: until 2026-08-12 02:00 JST, allow re-apply every 15 minutes. */
    public static final Instant BOOTSTRAP_UNTIL = Instant.parse("2026-08-11T17:00:00Z");
    public static final long BOOTSTRAP_COOLDOWN_SEC = 900L;

    static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

    /**
     * Approved base prices (major coins). {@code seedOne} inserts missing rows only; stored prices
     * stay until {@link #resetToTable}.
     */
    static final List<BasePrice> BASE_TABLE =
            List.of(
                    new BasePrice("minecraft:diamond", 375.0),
                    new BasePrice("minecraft:iron_ingot", 10.0),
                    new BasePrice("minecraft:gold_ingot", 25.0),
                    new BasePrice("minecraft:copper_ingot", 3.0),
                    new BasePrice("minecraft:coal", 2.0),
                    new BasePrice("minecraft:charcoal", 2.0),
                    new BasePrice("minecraft:redstone", 3.0),
                    new BasePrice("minecraft:lapis_lazuli", 4.0),
                    new BasePrice("minecraft:emerald", 80.0),
                    new BasePrice("minecraft:quartz", 6.0),
                    new BasePrice("minecraft:netherite_scrap", 2500.0),
                    new BasePrice("minecraft:oak_log", 4.0),
                    new BasePrice("minecraft:spruce_log", 4.0),
                    new BasePrice("minecraft:oak_planks", 1.0),
                    new BasePrice("minecraft:cobblestone", 0.5),
                    new BasePrice("minecraft:stone", 0.8),
                    new BasePrice("minecraft:dirt", 0.2),
                    new BasePrice("minecraft:sand", 0.4),
                    new BasePrice("minecraft:gravel", 0.4),
                    new BasePrice("minecraft:glass", 1.2),
                    new BasePrice("minecraft:netherrack", 0.3),
                    new BasePrice("minecraft:end_stone", 2.0),
                    new BasePrice("minecraft:bread", 3.0),
                    new BasePrice("minecraft:wheat", 1.5),
                    new BasePrice("minecraft:carrot", 1.2),
                    new BasePrice("minecraft:potato", 1.2),
                    new BasePrice("minecraft:sugar_cane", 1.5),
                    new BasePrice("minecraft:pumpkin", 5.0),
                    new BasePrice("minecraft:melon_slice", 0.8),
                    new BasePrice("minecraft:beef", 4.0),
                    new BasePrice("minecraft:porkchop", 4.0),
                    new BasePrice("minecraft:chicken", 3.0),
                    new BasePrice("minecraft:string", 2.5),
                    new BasePrice("minecraft:leather", 6.0),
                    new BasePrice("minecraft:bone", 2.0),
                    new BasePrice("minecraft:gunpowder", 8.0),
                    new BasePrice("minecraft:rotten_flesh", 0.8),
                    new BasePrice("minecraft:ender_pearl", 125.0),
                    new BasePrice("minecraft:blaze_rod", 250.0),
                    new BasePrice("minecraft:slime_ball", 40.0),
                    new BasePrice("minecraft:feather", 1.0),
                    new BasePrice("minecraft:spider_eye", 3.0),
                    new BasePrice("minecraft:elytra", 15000.0),
                    new BasePrice("minecraft:netherite_ingot", 10000.0),
                    new BasePrice("minecraft:mace", 8750.0),
                    new BasePrice("minecraft:heavy_core", 7500.0),
                    new BasePrice("minecraft:nether_star", 6250.0),
                    new BasePrice("minecraft:enchanted_golden_apple", 5000.0),
                    new BasePrice("minecraft:conduit", 4000.0),
                    new BasePrice("minecraft:netherite_upgrade_smithing_template", 3125.0),
                    new BasePrice("minecraft:ancient_debris", 2400.0),
                    new BasePrice("minecraft:trident", 1875.0),
                    new BasePrice("minecraft:wither_skeleton_skull", 1750.0),
                    new BasePrice("minecraft:heart_of_the_sea", 1250.0),
                    new BasePrice("minecraft:shulker_shell", 1000.0),
                    new BasePrice("minecraft:totem_of_undying", 625.0),
                    new BasePrice("minecraft:ghast_tear", 625.0),
                    new BasePrice("minecraft:echo_shard", 625.0),
                    new BasePrice("minecraft:sponge", 625.0),
                    new BasePrice("minecraft:wet_sponge", 625.0),
                    new BasePrice("minecraft:golden_apple", 250.0),
                    new BasePrice("minecraft:nautilus_shell", 250.0),
                    new BasePrice("minecraft:phantom_membrane", 250.0),
                    new BasePrice("minecraft:ender_eye", 250.0),
                    new BasePrice("minecraft:breeze_rod", 250.0),
                    new BasePrice("minecraft:dragon_breath", 125.0),
                    new BasePrice("minecraft:rabbit_foot", 40.0),
                    new BasePrice("minecraft:prismarine_crystals", 40.0),
                    new BasePrice("minecraft:prismarine_shard", 15.0),
                    new BasePrice("minecraft:honey_bottle", 15.0),
                    new BasePrice("minecraft:honeycomb", 10.0),
                    new BasePrice("minecraft:amethyst_shard", 10.0));

    private final SingleWriterSqliteEngine engine;
    /**
     * Full catalog cache. Gameplay threads (shop GUI, death keep, villager pricing) read this
     * instead of waiting on the single writer for every quote.
     */
    private static final java.util.regex.Pattern TARGET_ID_PATTERN =
            java.util.regex.Pattern.compile("^[a-z0-9_.-]+:[a-z0-9_./-]+$");

    private record CatalogSnapshot(boolean warm, Map<String, Quote> quotes) {
        static final CatalogSnapshot COLD = new CatalogSnapshot(false, Map.of());
    }

    private volatile CatalogSnapshot catalog = CatalogSnapshot.COLD;

    /** Active apply ±% cap (∞ during bootstrap, else 3%). */
    public static double effectiveMaxDelta() {
        return Instant.now().isBefore(BOOTSTRAP_UNTIL) ? Double.POSITIVE_INFINITY : MAX_DELTA;
    }

    /** Active apply cooldown (15m during bootstrap, else 24h). */
    public static long effectiveCooldownSec() {
        return Instant.now().isBefore(BOOTSTRAP_UNTIL) ? BOOTSTRAP_COOLDOWN_SEC : COOLDOWN_SEC;
    }

    /** Next 02:00 Asia/Tokyo strictly after {@code now}. */
    public static long nextTokyoBoundaryEpoch(Instant now) {
        ZonedDateTime zoned = now.atZone(TOKYO);
        ZonedDateTime boundary = zoned.toLocalDate().atTime(2, 0).atZone(TOKYO);
        if (!zoned.isBefore(boundary)) {
            boundary = boundary.plusDays(1);
        }
        return boundary.toEpochSecond();
    }

    public PriceOracleCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine);
    }

    /** Idempotent basket seed (DEF-050 / D-047). version=0 so cooldown does not block first apply. */
    public int ensureSeedCatalog() {
        int inserted = engine.submitAndJoin(this::ensureSeedCatalogLocked);
        refreshCatalogQuietly();
        return inserted;
    }

    private int ensureSeedCatalogLocked() throws Exception {
        Connection c = engine.connection();
        long now = System.currentTimeMillis() / 1000L;
        int inserted = 0;
        for (BasePrice row : BASE_TABLE) {
            inserted += seedOne(c, row.targetId(), row.price(), now);
        }
        inserted += seedCsvCatalogLocked(c, now);
        return inserted;
    }

    /**
     * Seeds the reviewed full item table. {@code INSERT OR IGNORE} keeps any
     * price already changed by a proposal or an admin.
     */
    private static int seedCsvCatalogLocked(Connection c, long now) throws Exception {
        int inserted = 0;
        for (BasePrice row : readCsvCatalog()) {
            inserted += seedOne(c, row.targetId(), row.price(), now);
        }
        return inserted;
    }

    /** Returns the full reviewed catalog, with the 72 approved bases taking precedence. */
    private static List<BasePrice> fullCatalog() throws Exception {
        LinkedHashMap<String, BasePrice> rows = new LinkedHashMap<>();
        for (BasePrice row : BASE_TABLE) {
            rows.put(row.targetId(), row);
        }
        for (BasePrice row : readCsvCatalog()) {
            rows.putIfAbsent(row.targetId(), row);
        }
        return List.copyOf(rows.values());
    }

    private static List<BasePrice> readCsvCatalog() throws Exception {
        InputStream in = PriceOracleCore.class.getResourceAsStream("/prices/oracle-base.csv");
        if (in == null) {
            return List.of();
        }
        List<BasePrice> rows = new ArrayList<>();
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            boolean header = true;
            while ((line = reader.readLine()) != null) {
                if (header) {
                    header = false;
                    continue;
                }
                if (line.isBlank()) {
                    continue;
                }
                String[] parts = line.split(",", -1);
                if (parts.length < 2) {
                    continue;
                }
                String targetId = parts[0].trim();
                if (!targetId.startsWith("minecraft:")) {
                    continue;
                }
                double price;
                try {
                    price = Double.parseDouble(parts[1].trim());
                } catch (NumberFormatException ex) {
                    continue;
                }
                if (!Double.isFinite(price) || price <= 0.0d) {
                    continue;
                }
                rows.add(new BasePrice(targetId, price));
            }
        }
        return List.copyOf(rows);
    }

    private static int seedOne(Connection c, String targetId, double price, long now) throws Exception {
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT OR IGNORE INTO price_oracle_catalog(
                          target_id, price, version, updated_epoch_sec, last_proposal_id, updated_by)
                        VALUES (?, ?, 0, ?, 'seed', 'core-seed')
                        """)) {
            ps.setString(1, targetId);
            ps.setDouble(2, price);
            ps.setLong(3, now);
            return ps.executeUpdate();
        }
    }

    @Override
    public List<Quote> listQuotes() {
        return engine.submitAndJoin(
                () -> {
                    List<Quote> quotes = listQuotesLocked();
                    rememberCatalog(quotes);
                    return quotes;
                });
    }

    @Override
    public Optional<Quote> getQuote(String targetId) {
        if (targetId == null || targetId.isBlank()) {
            return Optional.empty();
        }
        // BUG-137: Only serve cache when warm; cold/invalidated cache must reload from SQLite.
        CatalogSnapshot snap = catalog;
        if (snap.warm()) {
            return Optional.ofNullable(snap.quotes().get(targetId));
        }
        listQuotes();
        CatalogSnapshot refreshed = catalog;
        if (refreshed.warm()) {
            return Optional.ofNullable(refreshed.quotes().get(targetId));
        }
        return engine.submitAndJoin(() -> getQuoteLocked(targetId));
    }

    @Override
    public ApplyResult apply(ApplyRequest request) {
        Objects.requireNonNull(request, "request");
        if (request.proposalId() == null || request.proposalId().isBlank()) {
            return ApplyResult.fail("NO_ID", "proposalId required");
        }
        if (request.changes() == null || request.changes().isEmpty()) {
            return ApplyResult.fail("EMPTY", "no price changes");
        }
        ApplyResult result = engine.submitAndJoin(() -> applyLocked(request));
        if (result.ok()) {
            refreshCatalogQuietly();
        }
        return result;
    }

    private List<Quote> listQuotesLocked() throws Exception {
        Connection c = engine.connection();
        List<Quote> out = new ArrayList<>();
        try (PreparedStatement ps =
                        c.prepareStatement(
                                """
                                SELECT target_id, price, version, updated_epoch_sec, last_proposal_id
                                FROM price_oracle_catalog
                                ORDER BY target_id
                                """);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(
                        new Quote(
                                rs.getString(1),
                                rs.getDouble(2),
                                rs.getLong(3),
                                rs.getLong(4),
                                rs.getString(5)));
            }
        }
        return List.copyOf(out);
    }

    private void rememberCatalog(List<Quote> quotes) {
        Map<String, Quote> next = new ConcurrentHashMap<>();
        for (Quote quote : quotes) {
            next.put(quote.targetId(), quote);
        }
        catalog = new CatalogSnapshot(true, Map.copyOf(next));
    }

    /** Invalidates the in-memory quote cache so reads never serve stale pre-write values. */
    void invalidateCatalogForTest() {
        catalog = CatalogSnapshot.COLD;
    }

    /**
     * Rebuilds the cache after a committed write. On failure, clears the cache immediately so
     * subsequent reads reload from SQLite rather than returning stale prices (BUG-137).
     */
    private void refreshCatalogQuietly() {
        catalog = CatalogSnapshot.COLD;
        try {
            List<Quote> quotes = engine.submitAndJoin(this::listQuotesLocked);
            rememberCatalog(quotes);
        } catch (RuntimeException ex) {
            catalog = CatalogSnapshot.COLD;
        }
    }

    static boolean isValidTargetId(String targetId) {
        return targetId != null
                && targetId.length() <= 128
                && TARGET_ID_PATTERN.matcher(targetId).matches();
    }

    static String jsonStringField(String key, String value) {
        return "{\"" + jsonEscape(key) + "\":\"" + jsonEscape(value) + "\"}";
    }

    static String jsonEscape(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        return sb.toString();
    }

    private Optional<Quote> getQuoteLocked(String targetId) throws Exception {
        Connection c = engine.connection();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT target_id, price, version, updated_epoch_sec, last_proposal_id
                        FROM price_oracle_catalog WHERE target_id = ?
                        """)) {
            ps.setString(1, targetId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(
                        new Quote(
                                rs.getString(1),
                                rs.getDouble(2),
                                rs.getLong(3),
                                rs.getLong(4),
                                rs.getString(5)));
            }
        }
    }

    private ApplyResult applyLocked(ApplyRequest request) throws Exception {
        Connection c = engine.connection();
        long now = System.currentTimeMillis() / 1000L;
        long pausedUntil = pausedUntilLocked();
        if (now < pausedUntil) {
            return ApplyResult.fail("PAUSED", "until=" + pausedUntil);
        }
        String deployId = request.deploymentId() == null ? "" : request.deploymentId();
        // BUG-062: Persistently enforce unique (deployment_id, proposal_id) consumption inside Core TX.
        if (!"admin-reset".equals(request.proposalId())) {
            try (PreparedStatement dup =
                    c.prepareStatement(
                            "SELECT 1 FROM price_oracle_apply_log WHERE deployment_id = ? AND proposal_id = ? LIMIT 1")) {
                dup.setString(1, deployId);
                dup.setString(2, request.proposalId());
                try (ResultSet rs = dup.executeQuery()) {
                    if (rs.next()) {
                        return ApplyResult.fail(
                                "DUPLICATE_PROPOSAL", "already applied: " + request.proposalId());
                    }
                }
            }
        }
        String actor = request.actorNote() == null ? "bridge" : request.actorNote();
        StringBuilder detail = new StringBuilder();
        long maxVersion = 0;
        try (java.sql.Statement save = c.createStatement()) {
            save.execute("SAVEPOINT price_apply");
        }
        try {
            for (PriceChange ch : request.changes()) {
                if (!isValidTargetId(ch.targetId())) {
                    throw new ApplyFailure(ApplyResult.fail("BAD_TARGET", "invalid targetId"));
                }
                if (!Double.isFinite(ch.from())
                        || !Double.isFinite(ch.to())
                        || ch.from() <= 0
                        || ch.to() <= 0) {
                    throw new ApplyFailure(ApplyResult.fail("BAD_NUM", ch.targetId()));
                }
                double delta = Math.abs(ch.to() - ch.from()) / ch.from();
                double maxDelta = effectiveMaxDelta();
                if (Double.isFinite(maxDelta) && delta > maxDelta + 1e-9) {
                    throw new ApplyFailure(
                            ApplyResult.fail(
                                    "GUARDRAIL", ch.targetId() + " delta=" + delta + " > " + maxDelta));
                }
                Optional<Quote> existing = getQuoteLocked(ch.targetId());
                if (existing.isPresent()) {
                    Quote liveQ = existing.get();
                    long cooldownSec = effectiveCooldownSec();
                    if (liveQ.version() >= 1 && now - liveQ.updatedEpochSec() < cooldownSec) {
                        throw new ApplyFailure(
                                ApplyResult.fail(
                                        "COOLDOWN",
                                        ch.targetId()
                                                + " waitSec="
                                                + (cooldownSec - (now - liveQ.updatedEpochSec()))));
                    }
                    double live = liveQ.price();
                    double vsFromLive = Math.abs(ch.from() - live) / live;
                    if (Double.isFinite(maxDelta) && vsFromLive > maxDelta + 1e-9) {
                        throw new ApplyFailure(
                                ApplyResult.fail(
                                        "STALE",
                                        ch.targetId() + " live=" + live + " proposalFrom=" + ch.from()));
                    }
                    double vsLive = Math.abs(ch.to() - live) / live;
                    if (Double.isFinite(maxDelta) && vsLive > maxDelta + 1e-9) {
                        throw new ApplyFailure(
                                ApplyResult.fail(
                                        "GUARDRAIL_LIVE", ch.targetId() + " vsLive=" + vsLive));
                    }
                }
                long nextVersion = existing.map(q -> q.version() + 1).orElse(1L);
                maxVersion = Math.max(maxVersion, nextVersion);
                try (PreparedStatement upsert =
                        c.prepareStatement(
                                """
                                INSERT INTO price_oracle_catalog(
                                  target_id, price, version, updated_epoch_sec, last_proposal_id, updated_by)
                                VALUES (?, ?, ?, ?, ?, ?)
                                ON CONFLICT(target_id) DO UPDATE SET
                                  price = excluded.price,
                                  version = excluded.version,
                                  updated_epoch_sec = excluded.updated_epoch_sec,
                                  last_proposal_id = excluded.last_proposal_id,
                                  updated_by = excluded.updated_by
                                """)) {
                    upsert.setString(1, ch.targetId());
                    upsert.setDouble(2, ch.to());
                    upsert.setLong(3, nextVersion);
                    upsert.setLong(4, now);
                    upsert.setString(5, request.proposalId());
                    upsert.setString(6, actor);
                    upsert.executeUpdate();
                }
                if (detail.length() > 0) {
                    detail.append(';');
                }
                detail.append(ch.targetId()).append(':').append(ch.from()).append("->").append(ch.to());
            }
            try (PreparedStatement log =
                    c.prepareStatement(
                            """
                            INSERT INTO price_oracle_apply_log(
                              apply_id, proposal_id, deployment_id, applied_epoch_sec, detail_json)
                            VALUES (?, ?, ?, ?, ?)
                            """)) {
                log.setString(1, UUID.randomUUID().toString());
                log.setString(2, request.proposalId());
                log.setString(3, request.deploymentId() == null ? "" : request.deploymentId());
                log.setLong(4, now);
                log.setString(5, jsonStringField("changes", detail.toString()));
                log.executeUpdate();
            }
            try (java.sql.Statement release = c.createStatement()) {
                release.execute("RELEASE SAVEPOINT price_apply");
            }
            return ApplyResult.ok(maxVersion, detail.toString());
        } catch (ApplyFailure failure) {
            try (java.sql.Statement rollback = c.createStatement()) {
                rollback.execute("ROLLBACK TO SAVEPOINT price_apply");
                rollback.execute("RELEASE SAVEPOINT price_apply");
            }
            return failure.result;
        }
    }

    private static final class ApplyFailure extends RuntimeException {
        private final ApplyResult result;

        ApplyFailure(ApplyResult result) {
            super(result.code());
            this.result = result;
        }
    }

    @Override
    public List<BasePrice> baseTable() {
        return BASE_TABLE;
    }

    @Override
    public TableReset resetToTable(String targetId) {
        TableReset reset = engine.submitAndJoin(() -> resetToTableLocked(targetId));
        if (reset.written() > 0) {
            refreshCatalogQuietly();
        }
        return reset;
    }

    @Override
    public long jevPausedUntilEpochSec() {
        return engine.submitAndJoin(this::pausedUntilLocked);
    }

    @Override
    public List<String> readyDirtyTargets(long nowEpochSec) {
        return engine.submitAndJoin(() -> readyDirtyLocked(nowEpochSec));
    }

    @Override
    public void clearDirtyTargets(List<String> targetIds) {
        if (targetIds == null || targetIds.isEmpty()) {
            return;
        }
        engine.submitAndJoin(
                () -> {
                    clearDirtyLocked(targetIds);
                    return null;
                });
    }

    @Override
    public void clearAllDirty() {
        engine.submitAndJoin(
                () -> {
                    try (PreparedStatement ps =
                            engine.connection().prepareStatement("DELETE FROM price_oracle_dirty")) {
                        ps.executeUpdate();
                    }
                    return null;
                });
    }

    private TableReset resetToTableLocked(String targetId) throws Exception {
        String normalized = normalizeTarget(targetId);
        List<BasePrice> all = fullCatalog();
        if (all.isEmpty()) {
            all = BASE_TABLE;
        }
        List<BasePrice> rows = new ArrayList<>();
        if (normalized == null) {
            rows.addAll(all);
        } else {
            for (BasePrice row : all) {
                if (row.targetId().equals(normalized)) {
                    rows.add(row);
                    break;
                }
            }
        }
        if (rows.isEmpty()) {
            return new TableReset(0, 0L);
        }
        Connection c = engine.connection();
        long now = System.currentTimeMillis() / 1000L;
        int written = 0;
        StringBuilder detail = new StringBuilder();
        for (BasePrice row : rows) {
            upsertTablePrice(c, row);
            written++;
            if (detail.length() > 0) {
                detail.append(';');
            }
            detail.append(row.targetId()).append("->").append(row.price());
        }
        long until = nextTokyoBoundaryEpoch(Instant.ofEpochSecond(now));
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        UPDATE price_oracle_control
                        SET jev_paused_until_epoch_sec = ?
                        WHERE id = 1
                        """)) {
            ps.setLong(1, until);
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("price_oracle_control");
            }
        }
        try (PreparedStatement log =
                c.prepareStatement(
                        """
                        INSERT INTO price_oracle_apply_log(
                          apply_id, proposal_id, deployment_id, applied_epoch_sec, detail_json)
                        VALUES (?, 'admin-reset', '', ?, ?)
                        """)) {
            log.setString(1, UUID.randomUUID().toString());
            log.setLong(2, now);
            log.setString(3, jsonStringField("reset", detail.toString()));
            log.executeUpdate();
        }
        return new TableReset(written, until);
    }

    private static int upsertTablePrice(Connection c, BasePrice row) throws Exception {
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        INSERT INTO price_oracle_catalog(
                          target_id, price, version, updated_epoch_sec, last_proposal_id, updated_by)
                        VALUES (?, ?, 0, ?, 'admin-reset', 'admin-reset')
                        ON CONFLICT(target_id) DO UPDATE SET
                          price = excluded.price,
                          last_proposal_id = 'admin-reset',
                          updated_by = 'admin-reset'
                        """)) {
            ps.setString(1, row.targetId());
            ps.setDouble(2, row.price());
            ps.setLong(3, System.currentTimeMillis() / 1000L);
            return ps.executeUpdate();
        }
    }

    /** Null means every table row. */
    static String normalizeTarget(String targetId) {
        if (targetId == null) {
            return null;
        }
        String trimmed = targetId.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty() || "all".equals(trimmed) || "--all".equals(trimmed) || "*".equals(trimmed)) {
            return null;
        }
        if (!trimmed.contains(":")) {
            trimmed = "minecraft:" + trimmed;
        }
        return trimmed;
    }

    private long pausedUntilLocked() throws Exception {
        try (PreparedStatement ps =
                        engine.connection()
                                .prepareStatement(
                                        "SELECT jev_paused_until_epoch_sec FROM price_oracle_control WHERE id = 1");
                ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                return 0L;
            }
            return rs.getLong(1);
        }
    }

    private List<String> readyDirtyLocked(long nowEpochSec) throws Exception {
        if (nowEpochSec < pausedUntilLocked()) {
            return List.of();
        }
        long cooldown = effectiveCooldownSec();
        List<String> out = new ArrayList<>();
        try (PreparedStatement ps =
                        engine.connection()
                                .prepareStatement(
                                        """
                                        SELECT d.target_id, c.version, c.updated_epoch_sec
                                        FROM price_oracle_dirty d
                                        JOIN price_oracle_catalog c ON c.target_id = d.target_id
                                        ORDER BY d.target_id
                                        """);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                long version = rs.getLong(2);
                long updated = rs.getLong(3);
                if (version >= 1 && nowEpochSec - updated < cooldown) {
                    continue;
                }
                out.add(rs.getString(1));
            }
        }
        return List.copyOf(out);
    }

    private void clearDirtyLocked(List<String> targetIds) throws Exception {
        try (PreparedStatement ps =
                engine.connection().prepareStatement("DELETE FROM price_oracle_dirty WHERE target_id = ?")) {
            for (String targetId : targetIds) {
                if (targetId == null || targetId.isBlank()) {
                    continue;
                }
                ps.setString(1, targetId);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
