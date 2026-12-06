package dev.fugu.market;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * SQLite-backed market state store with one-time legacy {@code market.book} migration,
 * rolling startup backups, OHLC candles, trade history, and official FX observation archive.
 */
public final class MarketStore implements AutoCloseable {
    public static final int BACKUP_RETENTION = 10;
    public static final long RETENTION_10M_MS = 7L * 86_400_000L;
    public static final long RETENTION_1H_MS = 30L * 86_400_000L;
    public static final long RETENTION_1D_MS = 365L * 86_400_000L;
    public static final long RETENTION_NEWS_MS = 30L * 86_400_000L;
    public static final int NEWS_RETENTION_MAX = 200;
    public static final int EARNINGS_HISTORY_RETENTION_MAX = 60;
    private static final Pattern BACKUP_FILE = Pattern.compile("market-(\\d+)\\.db");

    public record Candle(
            String instrument,
            String bucket,
            long bucketStartMs,
            long open,
            long high,
            long low,
            long close,
            long volume) {}

    public record TradeRecord(
            long id,
            UUID orderId,
            UUID player,
            String instrument,
            MarketBook.Side side,
            long unitsScaled,
            long amountMinor,
            long index,
            long feeMinor,
            long profitMinor,
            long createdAtMs) {}

    public record FxObservation(
            String instrument,
            String observationDate,
            String token,
            long rateScaled,
            long quotedAtMs,
            long fetchedAtMs) {}

    private final Path dbFile;
    private final Path legacyBookFile;
    private MarketDb db;

    public MarketStore(Path dbFile, Path legacyBookFile) {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        this.legacyBookFile = legacyBookFile == null ? null : legacyBookFile.toAbsolutePath();
    }

    public synchronized MarketBook load(String dayKey) throws IOException {
        if (Files.exists(dbFile)) {
            MarketDb opened = ensureDb();
            if (!opened.integrityCheck()) {
                closeQuietly();
                throw new IOException("market db integrity check failed: " + dbFile);
            }
            MarketBook book = readBook(opened);
            book.ensure(dayKey);
            book.pruneStaleData(System.currentTimeMillis(), dayKey);
            backupAndRotate();
            return book;
        }
        if (legacyBookFile != null && Files.exists(legacyBookFile)) {
            MarketBook book = readLegacyBook(legacyBookFile);
            book.ensure(dayKey);
            book.pruneStaleData(System.currentTimeMillis(), dayKey);
            MarketDb opened = null;
            try {
                opened = new MarketDb(dbFile);
                saveInTx(opened, book);
                Path migrated = nextMigratedPath(legacyBookFile);
                Files.move(legacyBookFile, migrated);
                this.db = opened;
            } catch (IOException | RuntimeException ex) {
                if (opened != null) {
                    try {
                        opened.close();
                    } catch (IOException ignored) {
                    }
                }
                this.db = null;
                MarketDb.deleteDbFiles(dbFile);
                if (ex instanceof IOException io) {
                    throw io;
                }
                throw new IOException("failed to migrate legacy market book", ex);
            }
            backupAndRotate();
            return book;
        }
        MarketBook book = new MarketBook();
        book.ensure(dayKey);
        return book;
    }

    public synchronized void save(MarketBook book) throws IOException {
        Objects.requireNonNull(book, "book");
        MarketDb opened = ensureDb();
        saveInTx(opened, book);
    }

    public synchronized boolean integrityCheck() throws IOException {
        return ensureDb().integrityCheck();
    }

    /** Appends a settled trade idempotently by {@code orderId}. Returns true if newly inserted. */
    public synchronized boolean insertTrade(
            UUID orderId,
            UUID player,
            String instrument,
            MarketBook.Side side,
            long unitsScaled,
            long amountMinor,
            long index,
            long feeMinor,
            long profitMinor,
            long createdAtMs) throws IOException {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(instrument, "instrument");
        Objects.requireNonNull(side, "side");
        return ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT OR IGNORE INTO trades(
                      order_id, player, instrument, side, units_scaled,
                      amount_minor, idx, fee_minor, profit_minor, created_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                ps.setString(1, orderId.toString());
                ps.setString(2, player.toString());
                ps.setString(3, instrument);
                ps.setString(4, side.name());
                ps.setLong(5, unitsScaled);
                ps.setLong(6, amountMinor);
                ps.setLong(7, index);
                ps.setLong(8, feeMinor);
                ps.setLong(9, profitMinor);
                ps.setLong(10, createdAtMs);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public synchronized List<TradeRecord> listRecentTrades(int limit) throws IOException {
        if (limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT id, order_id, player, instrument, side, units_scaled,
                           amount_minor, idx, fee_minor, profit_minor, created_at_ms
                    FROM trades
                    ORDER BY created_at_ms DESC, id DESC
                    LIMIT ?
                    """)) {
                ps.setInt(1, limit);
                return readTrades(ps);
            }
        });
    }

    public synchronized List<TradeRecord> listTradesForPlayer(UUID player, int limit) throws IOException {
        if (player == null || limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT id, order_id, player, instrument, side, units_scaled,
                           amount_minor, idx, fee_minor, profit_minor, created_at_ms
                    FROM trades
                    WHERE player = ?
                    ORDER BY created_at_ms DESC, id DESC
                    LIMIT ?
                    """)) {
                ps.setString(1, player.toString());
                ps.setInt(2, limit);
                return readTrades(ps);
            }
        });
    }

    public synchronized List<TradeRecord> listTradesForPlayerAndInstrument(
            UUID player, String instrument, int limit) throws IOException {
        if (player == null || instrument == null || instrument.isBlank() || limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT id, order_id, player, instrument, side, units_scaled,
                           amount_minor, idx, fee_minor, profit_minor, created_at_ms
                    FROM trades
                    WHERE player = ? AND instrument = ?
                    ORDER BY created_at_ms DESC, id DESC
                    LIMIT ?
                    """)) {
                ps.setString(1, player.toString());
                ps.setString(2, instrument);
                ps.setInt(3, limit);
                return readTrades(ps);
            }
        });
    }

    private static List<TradeRecord> readTrades(PreparedStatement ps) throws SQLException {
        List<TradeRecord> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(new TradeRecord(
                        rs.getLong(1),
                        UUID.fromString(rs.getString(2)),
                        UUID.fromString(rs.getString(3)),
                        rs.getString(4),
                        MarketBook.Side.valueOf(rs.getString(5)),
                        rs.getLong(6),
                        rs.getLong(7),
                        rs.getLong(8),
                        rs.getLong(9),
                        rs.getLong(10),
                        rs.getLong(11)));
            }
        }
        return out;
    }

    public synchronized void upsertCandle(
            String instrument,
            String bucket,
            long bucketStartMs,
            long open,
            long high,
            long low,
            long close,
            long volumeDelta) throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        Objects.requireNonNull(bucket, "bucket");
        ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(CANDLE_UPSERT_SQL)) {
                bindCandle(ps, instrument, bucket, bucketStartMs, open, high, low, close, volumeDelta);
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** Upserts 10m, 1h, and 1d candles for every fictional instrument in one atomic transaction. */
    public synchronized void recordFictionTickCandles(MarketBook book, long nowMs, String dayKey)
            throws IOException {
        Objects.requireNonNull(book, "book");
        long b10 = FxSchedule.candleBucketStartMs("10m", nowMs, dayKey);
        long b1h = FxSchedule.candleBucketStartMs("1h", nowMs, dayKey);
        long b1d = FxSchedule.candleBucketStartMs("1d", nowMs, dayKey);
        ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(CANDLE_UPSERT_SQL)) {
                for (MarketCatalog.Def def : MarketCatalog.ALL) {
                    if (def.kind() != MarketCatalog.Kind.FICTION) {
                        continue;
                    }
                    MarketBook.Inst inst = book.instrument(def.id());
                    if (inst == null || inst.index <= 0) {
                        continue;
                    }
                    bindCandle(ps, def.id(), "10m", b10, inst.index, inst.index, inst.index, inst.index, 0L);
                    ps.addBatch();
                    bindCandle(ps, def.id(), "1h", b1h, inst.index, inst.index, inst.index, inst.index, 0L);
                    ps.addBatch();
                    bindCandle(ps, def.id(), "1d", b1d, inst.index, inst.index, inst.index, inst.index, 0L);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    /** Adds settled trade volume into 10m, 1h, and 1d candles. */
    public synchronized void recordTradeVolumeCandles(
            String instrument, long index, long volumeMinor, long nowMs, String dayKey) throws IOException {
        if (instrument == null || index <= 0 || volumeMinor <= 0) {
            return;
        }
        long b10 = FxSchedule.candleBucketStartMs("10m", nowMs, dayKey);
        long b1h = FxSchedule.candleBucketStartMs("1h", nowMs, dayKey);
        long b1d = FxSchedule.candleBucketStartMs("1d", nowMs, dayKey);
        ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(CANDLE_UPSERT_SQL)) {
                bindCandle(ps, instrument, "10m", b10, index, index, index, index, volumeMinor);
                ps.addBatch();
                bindCandle(ps, instrument, "1h", b1h, index, index, index, index, volumeMinor);
                ps.addBatch();
                bindCandle(ps, instrument, "1d", b1d, index, index, index, index, volumeMinor);
                ps.addBatch();
                ps.executeBatch();
            }
            return null;
        });
    }

    /** Upserts 1d FX candles computed relative to {@code anchorRateScaled}. */
    public synchronized void recordFxCandles(String instrument, List<FxPrint> prints, long anchorRateScaled)
            throws IOException {
        if (instrument == null || prints == null || prints.isEmpty() || anchorRateScaled <= 0L) {
            return;
        }
        ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(CANDLE_UPSERT_SQL)) {
                for (FxPrint p : prints) {
                    if (p == null || p.rateScaled() <= 0L || p.observationDate() == null || p.observationDate().isBlank()) {
                        continue;
                    }
                    long idx = MarketMath.fxIndex(anchorRateScaled, p.rateScaled());
                    long bucketStart = FxSchedule.fxDayBucketStartMs(p.observationDate());
                    bindCandle(ps, instrument, "1d", bucketStart, idx, idx, idx, idx, 0L);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    public synchronized int pruneCandles(String instrument, long olderThanMs) throws IOException {
        return ensureDb().inWriteTransaction(conn -> {
            if (instrument == null || instrument.isBlank()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM candles WHERE bucket_start_ms < ?")) {
                    ps.setLong(1, olderThanMs);
                    return ps.executeUpdate();
                }
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM candles WHERE instrument = ? AND bucket_start_ms < ?")) {
                ps.setString(1, instrument);
                ps.setLong(2, olderThanMs);
                return ps.executeUpdate();
            }
        });
    }

    /** Prunes 10m (>7d), 1h (>30d), and 1d (>365d) candles in one transaction. */
    public synchronized int pruneOldCandles(long nowMs) throws IOException {
        return ensureDb().inWriteTransaction(conn -> {
            int total = 0;
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM candles WHERE bucket = ? AND bucket_start_ms < ?")) {
                ps.setString(1, "10m");
                ps.setLong(2, nowMs - RETENTION_10M_MS);
                total += ps.executeUpdate();

                ps.setString(1, "1h");
                ps.setLong(2, nowMs - RETENTION_1H_MS);
                total += ps.executeUpdate();

                ps.setString(1, "1d");
                ps.setLong(2, nowMs - RETENTION_1D_MS);
                total += ps.executeUpdate();
            }
            return total;
        });
    }

    public synchronized List<Candle> listCandles(
            String instrument, String bucket, long fromMs, int limit) throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        Objects.requireNonNull(bucket, "bucket");
        if (limit == 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<Candle> out = new ArrayList<>();
            String sql = limit > 0
                    ? """
                      SELECT instrument, bucket, bucket_start_ms, open, high, low, close, volume
                      FROM candles
                      WHERE instrument = ? AND bucket = ? AND bucket_start_ms >= ?
                      ORDER BY bucket_start_ms ASC
                      LIMIT ?
                      """
                    : """
                      SELECT instrument, bucket, bucket_start_ms, open, high, low, close, volume
                      FROM candles
                      WHERE instrument = ? AND bucket = ? AND bucket_start_ms >= ?
                      ORDER BY bucket_start_ms ASC
                      """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, instrument);
                ps.setString(2, bucket);
                ps.setLong(3, fromMs);
                if (limit > 0) {
                    ps.setInt(4, limit);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new Candle(
                                rs.getString(1),
                                rs.getString(2),
                                rs.getLong(3),
                                rs.getLong(4),
                                rs.getLong(5),
                                rs.getLong(6),
                                rs.getLong(7),
                                rs.getLong(8)));
                    }
                }
            }
            return out;
        });
    }

    /** Returns the latest {@code limit} candles in chronological ascending order. */
    public synchronized List<Candle> listRecentCandles(String instrument, String bucket, int limit)
            throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        Objects.requireNonNull(bucket, "bucket");
        if (limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<Candle> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT instrument, bucket, bucket_start_ms, open, high, low, close, volume
                    FROM candles
                    WHERE instrument = ? AND bucket = ?
                    ORDER BY bucket_start_ms DESC
                    LIMIT ?
                    """)) {
                ps.setString(1, instrument);
                ps.setString(2, bucket);
                ps.setInt(3, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new Candle(
                                rs.getString(1),
                                rs.getString(2),
                                rs.getLong(3),
                                rs.getLong(4),
                                rs.getLong(5),
                                rs.getLong(6),
                                rs.getLong(7),
                                rs.getLong(8)));
                    }
                }
            }
            Collections.reverse(out);
            return out;
        });
    }

    public synchronized boolean insertFxObservation(
            String instrument,
            String observationDate,
            String token,
            long rateScaled,
            long quotedAtMs,
            long fetchedAtMs) throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        Objects.requireNonNull(observationDate, "observationDate");
        Objects.requireNonNull(token, "token");
        return ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(FX_OBS_INSERT_SQL)) {
                ps.setString(1, instrument);
                ps.setString(2, observationDate);
                ps.setString(3, token);
                ps.setLong(4, rateScaled);
                ps.setLong(5, quotedAtMs);
                ps.setLong(6, fetchedAtMs);
                return ps.executeUpdate() > 0;
            }
        });
    }

    /** Batch-inserts official FX observations in one atomic transaction. Returns newly inserted count. */
    public synchronized int insertFxObservationsBatch(
            String instrument, List<FxPrint> prints, long fetchedAtMs) throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        if (prints == null || prints.isEmpty()) {
            return 0;
        }
        return ensureDb().inWriteTransaction(conn -> {
            int inserted = 0;
            try (PreparedStatement ps = conn.prepareStatement(FX_OBS_INSERT_SQL)) {
                for (FxPrint p : prints) {
                    if (p == null || p.observationDate() == null || p.observationDate().isBlank() || p.token() == null) {
                        continue;
                    }
                    ps.setString(1, instrument);
                    ps.setString(2, p.observationDate());
                    ps.setString(3, p.token());
                    ps.setLong(4, p.rateScaled());
                    ps.setLong(5, p.quotedAtMs());
                    ps.setLong(6, fetchedAtMs);
                    inserted += ps.executeUpdate();
                }
            }
            return inserted;
        });
    }

    public synchronized int countFxObservations(String instrument) throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        return ensureDb().inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM fx_observations WHERE instrument = ?")) {
                ps.setString(1, instrument);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public synchronized List<FxObservation> listFxObservations(String instrument, int limit)
            throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        if (limit == 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<FxObservation> out = new ArrayList<>();
            String sql = limit > 0
                    ? """
                      SELECT instrument, observation_date, token, rate_scaled, quoted_at_ms, fetched_at_ms
                      FROM fx_observations
                      WHERE instrument = ?
                      ORDER BY observation_date ASC
                      LIMIT ?
                      """
                    : """
                      SELECT instrument, observation_date, token, rate_scaled, quoted_at_ms, fetched_at_ms
                      FROM fx_observations
                      WHERE instrument = ?
                      ORDER BY observation_date ASC
                      """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, instrument);
                if (limit > 0) {
                    ps.setInt(2, limit);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(readFxObs(rs));
                    }
                }
            }
            return out;
        });
    }

    /** Returns the latest {@code limit} official FX observations in chronological ascending order. */
    public synchronized List<FxObservation> listRecentFxObservations(String instrument, int limit)
            throws IOException {
        Objects.requireNonNull(instrument, "instrument");
        if (limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<FxObservation> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT instrument, observation_date, token, rate_scaled, quoted_at_ms, fetched_at_ms
                    FROM fx_observations
                    WHERE instrument = ?
                    ORDER BY observation_date DESC
                    LIMIT ?
                    """)) {
                ps.setString(1, instrument);
                ps.setInt(2, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(readFxObs(rs));
                    }
                }
            }
            Collections.reverse(out);
            return out;
        });
    }

    private static FxObservation readFxObs(ResultSet rs) throws SQLException {
        return new FxObservation(
                rs.getString(1),
                rs.getString(2),
                rs.getString(3),
                rs.getLong(4),
                rs.getLong(5),
                rs.getLong(6));
    }

    // ======================== Market News & Player Prefs (B-155) ========================

    public synchronized MarketNews.Entry insertNews(
            MarketNews.Category category,
            String instrument,
            MarketNews.Severity severity,
            String headline,
            String detail,
            int deltaBps,
            long createdAtMs) throws IOException {
        MarketNews.Category cat = category == null ? MarketNews.Category.BULLETIN : category;
        String inst = instrument == null ? "" : instrument;
        MarketNews.Severity sev = severity == null ? MarketNews.Severity.INFO : severity;
        String head = headline == null ? "" : headline;
        String det = detail == null ? "" : detail;
        long id = ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    """
                    INSERT INTO market_news(category, instrument, severity, headline, detail, delta_bps, created_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, cat.name());
                ps.setString(2, inst);
                ps.setString(3, sev.name());
                ps.setString(4, head);
                ps.setString(5, det);
                ps.setInt(6, deltaBps);
                ps.setLong(7, createdAtMs);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : 0L;
                }
            }
        });
        return new MarketNews.Entry(id, cat, inst, sev, head, det, deltaBps, createdAtMs);
    }

    public synchronized List<MarketNews.Entry> listRecentNews(int limit) throws IOException {
        if (limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<MarketNews.Entry> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT id, category, instrument, severity, headline, detail, delta_bps, created_at_ms
                    FROM market_news
                    ORDER BY created_at_ms DESC, id DESC
                    LIMIT ?
                    """)) {
                ps.setInt(1, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new MarketNews.Entry(
                                rs.getLong(1),
                                MarketNews.Category.parse(rs.getString(2)),
                                nonNull(rs.getString(3)),
                                MarketNews.Severity.parse(rs.getString(4)),
                                nonNull(rs.getString(5)),
                                nonNull(rs.getString(6)),
                                rs.getInt(7),
                                rs.getLong(8)));
                    }
                }
            }
            return out;
        });
    }

    public synchronized int pruneOldNews(long nowMs) throws IOException {
        long cutoff = nowMs - RETENTION_NEWS_MS;
        return ensureDb().inWriteTransaction(conn -> {
            int deleted = 0;
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM market_news WHERE created_at_ms < ?")) {
                ps.setLong(1, cutoff);
                deleted += ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM market_news WHERE id NOT IN (
                      SELECT id FROM market_news ORDER BY created_at_ms DESC, id DESC LIMIT ?
                    )
                    """)) {
                ps.setInt(1, NEWS_RETENTION_MAX);
                deleted += ps.executeUpdate();
            }
            return deleted;
        });
    }

    /** Defaults to {@code false} (OFF) when a player has no saved preference row. */
    public synchronized boolean isNewsNotifyEnabled(UUID player) throws IOException {
        if (player == null) {
            return false;
        }
        return ensureDb().inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT news_notify FROM player_prefs WHERE player = ?")) {
                ps.setString(1, player.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() && rs.getInt(1) != 0;
                }
            }
        });
    }

    public synchronized void setNewsNotifyEnabled(UUID player, boolean enabled, long nowMs) throws IOException {
        Objects.requireNonNull(player, "player");
        ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO player_prefs(player, news_notify, updated_at_ms)
                    VALUES (?, ?, ?)
                    ON CONFLICT(player) DO UPDATE SET
                      news_notify = excluded.news_notify,
                      updated_at_ms = excluded.updated_at_ms
                    """)) {
                ps.setString(1, player.toString());
                ps.setInt(2, enabled ? 1 : 0);
                ps.setLong(3, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public synchronized Set<UUID> listNewsNotifySubscribers() throws IOException {
        return ensureDb().inRead(conn -> {
            Set<UUID> out = new LinkedHashSet<>();
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT player FROM player_prefs WHERE news_notify != 0")) {
                while (rs.next()) {
                    try {
                        out.add(UUID.fromString(rs.getString(1)));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
            return out;
        });
    }

    public synchronized List<MarketBook.DividendPayout> listRecentDividendsForPlayer(UUID player, int limit)
            throws IOException {
        if (player == null || limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<MarketBook.DividendPayout> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT day_key, player, amount_minor, from_escrow_minor, issue_minor,
                           instrument_count, status, created_at_ms, attempts
                    FROM dividend_payouts
                    WHERE player = ?
                    ORDER BY day_key DESC, created_at_ms DESC
                    LIMIT ?
                    """)) {
                ps.setString(1, player.toString());
                ps.setInt(2, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        MarketBook.DividendPayout dp = new MarketBook.DividendPayout();
                        dp.dayKey = nonNull(rs.getString(1));
                        dp.player = UUID.fromString(rs.getString(2));
                        dp.amountMinor = rs.getLong(3);
                        dp.fromEscrowMinor = rs.getLong(4);
                        dp.issueMinor = rs.getLong(5);
                        dp.instrumentCount = rs.getInt(6);
                        dp.status = MarketBook.DividendStatus.valueOf(rs.getString(7));
                        dp.createdAtMs = rs.getLong(8);
                        dp.attempts = rs.getInt(9);
                        out.add(dp);
                    }
                }
            }
            return out;
        });
    }

    // ======================== Wall-Mounted Market Boards (B-166) ========================

    public synchronized List<MarketBoardGeometry.BoardRecord> listBoards() throws IOException {
        return ensureDb().inRead(conn -> {
            List<MarketBoardGeometry.BoardRecord> out = new ArrayList<>();
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("""
                            SELECT id, owner, world, origin_x, origin_y, origin_z,
                                   facing, size, instrument, timeframe, chart_style,
                                   auto_cycle, map_ids, created_at_ms, updated_at_ms
                            FROM market_boards
                            ORDER BY created_at_ms ASC, id ASC
                            """)) {
                while (rs.next()) {
                    try {
                        UUID owner = UUID.fromString(rs.getString(2));
                        MarketBoardGeometry.Facing facing = MarketBoardGeometry.Facing.parse(rs.getString(7));
                        MarketBoardSize size = MarketBoardSize.parse(rs.getString(8));
                        if (facing == null || size == null) {
                            continue;
                        }
                        out.add(new MarketBoardGeometry.BoardRecord(
                                nonNull(rs.getString(1)),
                                owner,
                                nonNull(rs.getString(3)),
                                rs.getInt(4),
                                rs.getInt(5),
                                rs.getInt(6),
                                facing,
                                size,
                                nonNull(rs.getString(9)),
                                nonNull(rs.getString(10)),
                                nonNull(rs.getString(11)),
                                rs.getInt(12) != 0,
                                MarketBoardGeometry.decodeMapIds(rs.getString(13)),
                                rs.getLong(14),
                                rs.getLong(15)));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
            return out;
        });
    }

    public synchronized void upsertBoard(MarketBoardGeometry.BoardRecord board) throws IOException {
        Objects.requireNonNull(board, "board");
        ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO market_boards(
                      id, owner, world, origin_x, origin_y, origin_z,
                      facing, size, instrument, timeframe, chart_style,
                      auto_cycle, map_ids, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                      owner = excluded.owner,
                      world = excluded.world,
                      origin_x = excluded.origin_x,
                      origin_y = excluded.origin_y,
                      origin_z = excluded.origin_z,
                      facing = excluded.facing,
                      size = excluded.size,
                      instrument = excluded.instrument,
                      timeframe = excluded.timeframe,
                      chart_style = excluded.chart_style,
                      auto_cycle = excluded.auto_cycle,
                      map_ids = excluded.map_ids,
                      updated_at_ms = excluded.updated_at_ms
                    """)) {
                ps.setString(1, board.id());
                ps.setString(2, board.owner().toString());
                ps.setString(3, board.world());
                ps.setInt(4, board.originX());
                ps.setInt(5, board.originY());
                ps.setInt(6, board.originZ());
                ps.setString(7, board.facing().name());
                ps.setString(8, board.size().token());
                ps.setString(9, board.instrument());
                ps.setString(10, board.timeframe());
                ps.setString(11, board.chartStyle());
                ps.setInt(12, board.autoCycle() ? 1 : 0);
                ps.setString(13, MarketBoardGeometry.encodeMapIds(board.mapIds()));
                ps.setLong(14, board.createdAtMs());
                ps.setLong(15, board.updatedAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public synchronized boolean deleteBoard(String id) throws IOException {
        if (id == null || id.isBlank()) {
            return false;
        }
        return ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM market_boards WHERE id = ?")) {
                ps.setString(1, id);
                return ps.executeUpdate() > 0;
            }
        });
    }

    // ======================== Shareholder Perks & Earnings History (B-179) ========================

    /**
     * Atomically records a daily shareholder perk claim using {@code INSERT OR IGNORE}.
     * Returns {@code true} iff the claim was newly recorded (false means already claimed today).
     */
    public synchronized boolean tryInsertPerkClaim(MarketPerks.ClaimRecord record) throws IOException {
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(record.player(), "player");
        if (record.dayKey() == null || record.dayKey().isBlank() || record.instrument() == null || record.instrument().isBlank()) {
            return false;
        }
        return ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT OR IGNORE INTO market_perk_claims(
                      day_key, player, instrument, tier, claimed_at_ms)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                ps.setString(1, record.dayKey());
                ps.setString(2, record.player().toString());
                ps.setString(3, record.instrument());
                ps.setInt(4, record.tierLevel());
                ps.setLong(5, record.claimedAtMs());
                return ps.executeUpdate() > 0;
            }
        });
    }

    public synchronized Set<String> listPerkClaimsForPlayerOnDay(UUID player, String dayKey) throws IOException {
        if (player == null || dayKey == null || dayKey.isBlank()) {
            return Set.of();
        }
        return ensureDb().inRead(conn -> {
            Set<String> out = new LinkedHashSet<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT instrument FROM market_perk_claims
                    WHERE day_key = ? AND player = ?
                    """)) {
                ps.setString(1, dayKey);
                ps.setString(2, player.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String inst = rs.getString(1);
                        if (inst != null && !inst.isBlank()) {
                            out.add(inst);
                        }
                    }
                }
            }
            return out;
        });
    }

    public synchronized List<MarketPerks.ClaimRecord> listRecentPerkClaimsForPlayer(UUID player, long sinceMs)
            throws IOException {
        if (player == null) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<MarketPerks.ClaimRecord> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT day_key, instrument, tier, claimed_at_ms FROM market_perk_claims WHERE player = ? AND claimed_at_ms >= ? ORDER BY claimed_at_ms DESC")) {
                ps.setString(1, player.toString());
                ps.setLong(2, sinceMs);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String inst = rs.getString(2);
                        if (inst != null && !inst.isBlank()) {
                            out.add(new MarketPerks.ClaimRecord(
                                    nonNull(rs.getString(1)),
                                    player,
                                    inst,
                                    rs.getInt(3),
                                    rs.getLong(4)));
                        }
                    }
                }
            }
            return out;
        });
    }

    public synchronized int countPerkClaimsForPlayer(UUID player) throws IOException {
        if (player == null) {
            return 0;
        }
        return ensureDb().inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT COUNT(*) FROM market_perk_claims WHERE player = ?")) {
                ps.setString(1, player.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public synchronized int deletePerkClaimsForPlayerOnDay(UUID player, String dayKey) throws IOException {
        if (player == null || dayKey == null || dayKey.isBlank()) {
            return 0;
        }
        return ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM market_perk_claims WHERE day_key = ? AND player = ?")) {
                ps.setString(1, dayKey);
                ps.setString(2, player.toString());
                return ps.executeUpdate();
            }
        });
    }

    public synchronized MarketEarnings.HistoryRecord insertEarningsHistory(MarketEarnings.HistoryRecord rec)
            throws IOException {
        Objects.requireNonNull(rec, "rec");
        String outlookName = rec.outlook() == null ? MarketEarnings.Outlook.STEADY.name() : rec.outlook().name();
        String gradeName = rec.grade() == null ? MarketEarnings.Grade.INLINE.name() : rec.grade().name();
        long id = ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    """
                    INSERT INTO market_earnings_history(
                      cycle_id, instrument, outlook, grade, delta_bps,
                      special_dividend_bps, special_dividend_players, special_dividend_minor,
                      headline, detail, announced_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    Statement.RETURN_GENERATED_KEYS)) {
                ps.setLong(1, rec.cycleId());
                ps.setString(2, nonNull(rec.instrument()));
                ps.setString(3, outlookName);
                ps.setString(4, gradeName);
                ps.setInt(5, rec.deltaBps());
                ps.setInt(6, rec.specialDividendBps());
                ps.setInt(7, rec.specialDividendPlayers());
                ps.setLong(8, rec.specialDividendMinor());
                ps.setString(9, nonNull(rec.headline()));
                ps.setString(10, nonNull(rec.detail()));
                ps.setLong(11, rec.announcedAtMs());
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    return keys.next() ? keys.getLong(1) : 0L;
                }
            }
        });
        return new MarketEarnings.HistoryRecord(
                id,
                rec.cycleId(),
                rec.instrument(),
                rec.outlook(),
                rec.grade(),
                rec.deltaBps(),
                rec.specialDividendBps(),
                rec.specialDividendPlayers(),
                rec.specialDividendMinor(),
                rec.headline(),
                rec.detail(),
                rec.announcedAtMs());
    }

    public synchronized List<MarketEarnings.HistoryRecord> listRecentEarnings(int limit) throws IOException {
        if (limit <= 0) {
            return List.of();
        }
        return ensureDb().inRead(conn -> {
            List<MarketEarnings.HistoryRecord> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                    SELECT id, cycle_id, instrument, outlook, grade, delta_bps,
                           special_dividend_bps, special_dividend_players, special_dividend_minor,
                           headline, detail, announced_at_ms
                    FROM market_earnings_history
                    ORDER BY announced_at_ms DESC, id DESC
                    LIMIT ?
                    """)) {
                ps.setInt(1, limit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        MarketEarnings.Outlook outlook = MarketEarnings.Outlook.parse(rs.getString(4));
                        MarketEarnings.Grade grade = MarketEarnings.Grade.parse(rs.getString(5));
                        out.add(new MarketEarnings.HistoryRecord(
                                rs.getLong(1),
                                rs.getLong(2),
                                nonNull(rs.getString(3)),
                                outlook == null ? MarketEarnings.Outlook.STEADY : outlook,
                                grade == null ? MarketEarnings.Grade.INLINE : grade,
                                rs.getInt(6),
                                rs.getInt(7),
                                rs.getInt(8),
                                rs.getLong(9),
                                nonNull(rs.getString(10)),
                                nonNull(rs.getString(11)),
                                rs.getLong(12)));
                    }
                }
            }
            return out;
        });
    }

    public synchronized int pruneOldEarnings() throws IOException {
        return ensureDb().inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    DELETE FROM market_earnings_history WHERE id NOT IN (
                      SELECT id FROM market_earnings_history ORDER BY announced_at_ms DESC, id DESC LIMIT ?
                    )
                    """)) {
                ps.setInt(1, EARNINGS_HISTORY_RETENTION_MAX);
                return ps.executeUpdate();
            }
        });
    }

    private volatile boolean closed;

    @Override
    public synchronized void close() throws IOException {
        closed = true;
        if (db != null) {
            try {
                db.close();
            } finally {
                db = null;
            }
        }
    }

    synchronized MarketDb db() throws IOException {
        return ensureDb();
    }

    private MarketDb ensureDb() throws IOException {
        if (closed) {
            throw new IOException("market store is closed");
        }
        if (db == null) {
            db = new MarketDb(dbFile);
        }
        return db;
    }

    private void closeQuietly() {
        if (db != null) {
            try {
                db.close();
            } catch (IOException ignored) {
            } finally {
                db = null;
            }
        }
    }

    private void backupAndRotate() throws IOException {
        Path dataFolder = dbFile.getParent() != null ? dbFile.getParent() : Path.of(".");
        Path backupsDir = dataFolder.resolve("backups");
        Files.createDirectories(backupsDir);
        long epochMs = System.currentTimeMillis();
        Path backupTarget = backupsDir.resolve("market-" + epochMs + ".db");
        while (Files.exists(backupTarget)) {
            epochMs++;
            backupTarget = backupsDir.resolve("market-" + epochMs + ".db");
        }
        ensureDb().backupTo(backupTarget);
        rotateBackups(backupsDir);
    }

    private static void rotateBackups(Path backupsDir) throws IOException {
        List<BackupEntry> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(backupsDir)) {
            for (Path path : stream.toList()) {
                if (!Files.isRegularFile(path)) {
                    continue;
                }
                String name = path.getFileName().toString();
                Matcher matcher = BACKUP_FILE.matcher(name);
                if (!matcher.matches()) {
                    continue;
                }
                long ts = Long.parseLong(matcher.group(1));
                entries.add(new BackupEntry(path, ts));
            }
        }
        entries.sort(Comparator.comparingLong(BackupEntry::timestamp).reversed());
        for (int i = BACKUP_RETENTION; i < entries.size(); i++) {
            Files.deleteIfExists(entries.get(i).path());
        }
    }

    private record BackupEntry(Path path, long timestamp) {}

    private static Path nextMigratedPath(Path legacy) {
        long ts = System.currentTimeMillis();
        Path candidate = legacy.resolveSibling(legacy.getFileName().toString() + ".migrated-" + ts);
        while (Files.exists(candidate)) {
            ts++;
            candidate = legacy.resolveSibling(legacy.getFileName().toString() + ".migrated-" + ts);
        }
        return candidate;
    }

    private static MarketBook readBook(MarketDb opened) throws IOException {
        return opened.inRead(conn -> {
            MarketBook book = new MarketBook();
            Map<String, MarketBook.Inst> loadedInst = new LinkedHashMap<>();
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("""
                            SELECT id, idx, day_open, day_key, generation, updated_at_ms, quoted_at_ms,
                                   rate_scaled, anchor_rate_scaled, admin_baseline, admin, halted,
                                   fx_halted_at_ms, band_halt_until_ms, official_text, last_real_token,
                                   last_real_scaled, last_real_quoted_at, last_real_obs_date
                            FROM instruments
                            """)) {
                while (rs.next()) {
                    MarketBook.Inst inst = new MarketBook.Inst(rs.getString(1));
                    inst.index = rs.getLong(2);
                    inst.dayOpen = rs.getLong(3);
                    inst.dayKey = nonNull(rs.getString(4));
                    inst.generation = rs.getLong(5);
                    inst.updatedAtMs = rs.getLong(6);
                    inst.quotedAtMs = rs.getLong(7);
                    inst.rateScaled = rs.getLong(8);
                    inst.anchorRateScaled = rs.getLong(9);
                    inst.adminBaseline = rs.getLong(10);
                    inst.admin = rs.getInt(11) != 0;
                    inst.halted = rs.getInt(12) != 0;
                    inst.fxHaltedAtMs = rs.getLong(13);
                    inst.bandHaltUntilMs = rs.getLong(14);
                    inst.officialText = nonNull(rs.getString(15));
                    inst.lastRealToken = nonNull(rs.getString(16));
                    inst.lastRealScaled = rs.getLong(17);
                    inst.lastRealQuotedAt = rs.getLong(18);
                    inst.lastRealObservationDate = nonNull(rs.getString(19));
                    loadedInst.put(inst.id, inst);
                }
            }
            for (MarketCatalog.Def def : MarketCatalog.ALL) {
                MarketBook.Inst inst = loadedInst.remove(def.id());
                if (inst != null) {
                    book.instruments.put(inst.id, inst);
                }
            }
            for (MarketBook.Inst extra : loadedInst.values()) {
                book.instruments.put(extra.id, extra);
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT key, value FROM meta")) {
                while (rs.next()) {
                    String key = rs.getString(1);
                    String value = rs.getString(2);
                    switch (key) {
                        case "seed" -> book.seed = Long.parseLong(value);
                        case "escrow_minor" -> book.escrowMinor = Long.parseLong(value);
                        case "issue_day" -> book.issueDay = nonNull(value);
                        case "issued_minor" -> book.issuedMinor = Long.parseLong(value);
                        case "jobs_day" -> book.jobsDay = nonNull(value);
                        case "jobs_sample_minor" -> book.jobsSampleMinor = Long.parseLong(value);
                        case "mob_pending" -> book.mobPending = Long.parseLong(value);
                        case "transit_pending" -> book.transitPending = Long.parseLong(value);
                        case "arcane_pending" -> book.arcanePending = Long.parseLong(value);
                        case "regime" -> book.regime = MarketRegime.parse(value);
                        case "regime_ticks_left" -> book.regimeTicksLeft = Integer.parseInt(value);
                        case "last_dividend_day" -> book.lastDividendDay = nonNull(value);
                        case "earnings_cycle_id" -> book.earningsState.cycleId = Long.parseLong(value);
                        case "earnings_ticks_left" -> book.earningsState.ticksUntilNextPreview = Integer.parseInt(value);
                        case "earnings_next_cursor" -> book.earningsState.nextCompanyCursor = Integer.parseInt(value);
                        case "earnings_preview_inst" -> book.earningsState.previewInstrument = nonNull(value);
                        case "earnings_preview_outlook" -> book.earningsState.previewOutlook = MarketEarnings.Outlook.parse(value);
                        case "earnings_preview_ticks_left" -> book.earningsState.previewTicksLeft = Integer.parseInt(value);
                        default -> {
                            if (key.startsWith("history.")) {
                                String instId = key.substring("history.".length());
                                MarketBook.Inst inst = book.instruments.get(instId);
                                if (inst != null) {
                                    inst.history.clear();
                                    if (value != null && !value.isBlank() && !"-".equals(value)) {
                                        for (String part : value.split(",")) {
                                            if (!part.isBlank()) {
                                                inst.history.add(Long.parseLong(part.trim()));
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("""
                            SELECT player, instrument, units_scaled, cost_minor, first_bought_at_ms
                            FROM positions
                            """)) {
                while (rs.next()) {
                    MarketBook.Pos pos = new MarketBook.Pos(
                            UUID.fromString(rs.getString(1)), rs.getString(2));
                    pos.unitsScaled = rs.getLong(3);
                    pos.costMinor = rs.getLong(4);
                    pos.firstBoughtAtMs = rs.getLong(5);
                    book.positions.put(MarketBook.key(pos.player, pos.instrument), pos);
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("""
                            SELECT id, player, instrument, side, amount_minor, generation, idx, status,
                                   proceeds_minor, fee_minor, from_escrow_minor, issue_minor, profit_minor,
                                   units_scaled, sweep_minor, day_key, hold_operation_id, attempts, created_at_ms
                            FROM orders
                            """)) {
                while (rs.next()) {
                    MarketBook.Order order = new MarketBook.Order();
                    order.id = UUID.fromString(rs.getString(1));
                    order.player = UUID.fromString(rs.getString(2));
                    order.instrument = rs.getString(3);
                    order.side = MarketBook.Side.valueOf(rs.getString(4));
                    order.amountMinor = rs.getLong(5);
                    order.generation = rs.getLong(6);
                    order.index = rs.getLong(7);
                    order.status = MarketBook.Status.valueOf(rs.getString(8));
                    order.proceedsMinor = rs.getLong(9);
                    order.feeMinor = rs.getLong(10);
                    order.fromEscrowMinor = rs.getLong(11);
                    order.issueMinor = rs.getLong(12);
                    order.profitMinor = rs.getLong(13);
                    order.unitsScaled = rs.getLong(14);
                    order.sweepMinor = rs.getLong(15);
                    order.dayKey = nonNull(rs.getString(16));
                    order.holdOperationId = nonNull(rs.getString(17));
                    order.attempts = rs.getInt(18);
                    order.createdAtMs = rs.getLong(19);
                    book.orders.put(order.id, order);
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("""
                            SELECT id, player, instrument, side, units_scaled, amount_minor, fee_minor,
                                   status, created_at_ms, cutoff_at_ms, hold_operation_id,
                                   created_observation_date, attempts
                            FROM fx_pending
                            """)) {
                while (rs.next()) {
                    MarketBook.FxPending pending = new MarketBook.FxPending();
                    pending.id = UUID.fromString(rs.getString(1));
                    pending.player = UUID.fromString(rs.getString(2));
                    pending.instrument = rs.getString(3);
                    pending.side = MarketBook.Side.valueOf(rs.getString(4));
                    pending.unitsScaled = rs.getLong(5);
                    pending.amountMinor = rs.getLong(6);
                    pending.feeMinor = rs.getLong(7);
                    pending.status = MarketBook.FxPendingStatus.valueOf(rs.getString(8));
                    pending.createdAtMs = rs.getLong(9);
                    pending.cutoffAtMs = rs.getLong(10);
                    pending.holdOperationId = nonNull(rs.getString(11));
                    pending.createdObservationDate = nonNull(rs.getString(12));
                    pending.attempts = rs.getInt(13);
                    if (pending.status == MarketBook.FxPendingStatus.HOLDING
                            || pending.status == MarketBook.FxPendingStatus.OPEN
                            || pending.status == MarketBook.FxPendingStatus.CANCELLING) {
                        book.fxPending.put(pending.id, pending);
                    }
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT player, day_key, profit_minor FROM profit")) {
                while (rs.next()) {
                    book.profitMinor.put(
                            MarketBook.key(UUID.fromString(rs.getString(1)), rs.getString(2)),
                            rs.getLong(3));
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT player, instrument, until_ms FROM cooldowns")) {
                while (rs.next()) {
                    book.cooldownUntilMs.put(
                            MarketBook.key(UUID.fromString(rs.getString(1)), rs.getString(2)),
                            rs.getLong(3));
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("SELECT uuid FROM players")) {
                while (rs.next()) {
                    String uuid = rs.getString(1);
                    if (uuid != null && !uuid.isBlank()) {
                        book.knownPlayers.add(uuid);
                    }
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("""
                            SELECT id, player, instrument, order_type, units_scaled, amount_minor,
                                   fee_minor, target_index, status, created_at_ms, expires_at_ms,
                                   hold_operation_id, attempts
                            FROM limit_orders
                            """)) {
                while (rs.next()) {
                    MarketBook.LimitOrder lo = new MarketBook.LimitOrder();
                    lo.id = UUID.fromString(rs.getString(1));
                    lo.player = UUID.fromString(rs.getString(2));
                    lo.instrument = rs.getString(3);
                    lo.type = MarketBook.LimitType.valueOf(rs.getString(4));
                    lo.unitsScaled = rs.getLong(5);
                    lo.amountMinor = rs.getLong(6);
                    lo.feeMinor = rs.getLong(7);
                    lo.targetIndex = rs.getLong(8);
                    lo.status = MarketBook.LimitStatus.valueOf(rs.getString(9));
                    lo.createdAtMs = rs.getLong(10);
                    lo.expiresAtMs = rs.getLong(11);
                    lo.holdOperationId = nonNull(rs.getString(12));
                    lo.attempts = rs.getInt(13);
                    if (MarketBook.isLimitActive(lo)) {
                        book.limitOrders.put(lo.id, lo);
                    }
                }
            }

            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("""
                            SELECT day_key, player, amount_minor, from_escrow_minor, issue_minor,
                                   instrument_count, status, created_at_ms, attempts
                            FROM dividend_payouts
                            """)) {
                while (rs.next()) {
                    MarketBook.DividendPayout dp = new MarketBook.DividendPayout();
                    dp.dayKey = nonNull(rs.getString(1));
                    dp.player = UUID.fromString(rs.getString(2));
                    dp.amountMinor = rs.getLong(3);
                    dp.fromEscrowMinor = rs.getLong(4);
                    dp.issueMinor = rs.getLong(5);
                    dp.instrumentCount = rs.getInt(6);
                    dp.status = MarketBook.DividendStatus.valueOf(rs.getString(7));
                    dp.createdAtMs = rs.getLong(8);
                    dp.attempts = rs.getInt(9);
                    book.dividendPayouts.put(dp.key(), dp);
                }
            }
            return book;
        });
    }

    private static void saveInTx(MarketDb opened, MarketBook book) throws IOException {
        opened.inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO meta(key, value) VALUES (?, ?)
                    ON CONFLICT(key) DO UPDATE SET value = excluded.value
                    """)) {
                upsertMeta(ps, "seed", Long.toString(book.seed));
                upsertMeta(ps, "escrow_minor", Long.toString(book.escrowMinor));
                upsertMeta(ps, "issue_day", nonNull(book.issueDay));
                upsertMeta(ps, "issued_minor", Long.toString(book.issuedMinor));
                upsertMeta(ps, "jobs_day", nonNull(book.jobsDay));
                upsertMeta(ps, "jobs_sample_minor", Long.toString(book.jobsSampleMinor));
                upsertMeta(ps, "mob_pending", Long.toString(book.mobPending));
                upsertMeta(ps, "transit_pending", Long.toString(book.transitPending));
                upsertMeta(ps, "arcane_pending", Long.toString(book.arcanePending));
                upsertMeta(ps, "regime", book.regime().name());
                upsertMeta(ps, "regime_ticks_left", Integer.toString(book.regimeTicksLeft));
                upsertMeta(ps, "last_dividend_day", nonNull(book.lastDividendDay));
                upsertMeta(ps, "earnings_cycle_id", Long.toString(book.earningsState.cycleId));
                upsertMeta(ps, "earnings_ticks_left", Integer.toString(book.earningsState.ticksUntilNextPreview));
                upsertMeta(ps, "earnings_next_cursor", Integer.toString(book.earningsState.nextCompanyCursor));
                upsertMeta(ps, "earnings_preview_inst", nonNull(book.earningsState.previewInstrument));
                upsertMeta(
                        ps,
                        "earnings_preview_outlook",
                        book.earningsState.previewOutlook == null ? "" : book.earningsState.previewOutlook.name());
                upsertMeta(ps, "earnings_preview_ticks_left", Integer.toString(book.earningsState.previewTicksLeft));
                for (MarketBook.Inst inst : book.instruments.values()) {
                    upsertMeta(ps, "history." + inst.id, joinHistory(inst.history));
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO instruments(
                      id, idx, day_open, day_key, generation, updated_at_ms, quoted_at_ms,
                      rate_scaled, anchor_rate_scaled, admin_baseline, admin, halted,
                      fx_halted_at_ms, band_halt_until_ms, official_text, last_real_token,
                      last_real_scaled, last_real_quoted_at, last_real_obs_date)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                      idx = excluded.idx,
                      day_open = excluded.day_open,
                      day_key = excluded.day_key,
                      generation = excluded.generation,
                      updated_at_ms = excluded.updated_at_ms,
                      quoted_at_ms = excluded.quoted_at_ms,
                      rate_scaled = excluded.rate_scaled,
                      anchor_rate_scaled = excluded.anchor_rate_scaled,
                      admin_baseline = excluded.admin_baseline,
                      admin = excluded.admin,
                      halted = excluded.halted,
                      fx_halted_at_ms = excluded.fx_halted_at_ms,
                      band_halt_until_ms = excluded.band_halt_until_ms,
                      official_text = excluded.official_text,
                      last_real_token = excluded.last_real_token,
                      last_real_scaled = excluded.last_real_scaled,
                      last_real_quoted_at = excluded.last_real_quoted_at,
                      last_real_obs_date = excluded.last_real_obs_date
                    """)) {
                for (MarketBook.Inst inst : book.instruments.values()) {
                    ps.setString(1, inst.id);
                    ps.setLong(2, inst.index);
                    ps.setLong(3, inst.dayOpen);
                    ps.setString(4, nonNull(inst.dayKey));
                    ps.setLong(5, inst.generation);
                    ps.setLong(6, inst.updatedAtMs);
                    ps.setLong(7, inst.quotedAtMs);
                    ps.setLong(8, inst.rateScaled);
                    ps.setLong(9, inst.anchorRateScaled);
                    ps.setLong(10, inst.adminBaseline);
                    ps.setInt(11, inst.admin ? 1 : 0);
                    ps.setInt(12, inst.halted ? 1 : 0);
                    ps.setLong(13, inst.fxHaltedAtMs);
                    ps.setLong(14, inst.bandHaltUntilMs);
                    ps.setString(15, nonNull(inst.officialText));
                    ps.setString(16, nonNull(inst.lastRealToken));
                    ps.setLong(17, inst.lastRealScaled);
                    ps.setLong(18, inst.lastRealQuotedAt);
                    ps.setString(19, nonNull(inst.lastRealObservationDate));
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            try (Statement st = conn.createStatement()) {
                st.executeUpdate("DELETE FROM positions");
                st.executeUpdate("DELETE FROM orders");
                st.executeUpdate("DELETE FROM fx_pending");
                st.executeUpdate("DELETE FROM limit_orders");
                st.executeUpdate("DELETE FROM dividend_payouts");
                st.executeUpdate("DELETE FROM profit");
                st.executeUpdate("DELETE FROM cooldowns");
                st.executeUpdate("DELETE FROM players");
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO positions(player, instrument, units_scaled, cost_minor, first_bought_at_ms)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                for (MarketBook.Pos pos : book.positions.values()) {
                    if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
                        continue;
                    }
                    ps.setString(1, pos.player.toString());
                    ps.setString(2, pos.instrument);
                    ps.setLong(3, pos.unitsScaled);
                    ps.setLong(4, pos.costMinor);
                    ps.setLong(5, pos.firstBoughtAtMs);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO orders(
                      id, player, instrument, side, amount_minor, generation, idx, status,
                      proceeds_minor, fee_minor, from_escrow_minor, issue_minor, profit_minor,
                      units_scaled, sweep_minor, day_key, hold_operation_id, attempts, created_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                for (MarketBook.Order order : book.orders.values()) {
                    if (order.status == MarketBook.Status.APPLIED
                            || order.status == MarketBook.Status.FAILED) {
                        continue;
                    }
                    ps.setString(1, order.id.toString());
                    ps.setString(2, order.player.toString());
                    ps.setString(3, order.instrument);
                    ps.setString(4, order.side.name());
                    ps.setLong(5, order.amountMinor);
                    ps.setLong(6, order.generation);
                    ps.setLong(7, order.index);
                    ps.setString(8, order.status.name());
                    ps.setLong(9, order.proceedsMinor);
                    ps.setLong(10, order.feeMinor);
                    ps.setLong(11, order.fromEscrowMinor);
                    ps.setLong(12, order.issueMinor);
                    ps.setLong(13, order.profitMinor);
                    ps.setLong(14, order.unitsScaled);
                    ps.setLong(15, order.sweepMinor);
                    ps.setString(16, nonNull(order.dayKey));
                    ps.setString(17, nonNull(order.holdOperationId));
                    ps.setInt(18, order.attempts);
                    ps.setLong(19, order.createdAtMs);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO fx_pending(
                      id, player, instrument, side, units_scaled, amount_minor, fee_minor,
                      status, created_at_ms, cutoff_at_ms, hold_operation_id,
                      created_observation_date, attempts)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                for (MarketBook.FxPending pending : book.fxPending.values()) {
                    if (pending.status != MarketBook.FxPendingStatus.HOLDING
                            && pending.status != MarketBook.FxPendingStatus.OPEN
                            && pending.status != MarketBook.FxPendingStatus.CANCELLING) {
                        continue;
                    }
                    ps.setString(1, pending.id.toString());
                    ps.setString(2, pending.player.toString());
                    ps.setString(3, pending.instrument);
                    ps.setString(4, pending.side.name());
                    ps.setLong(5, pending.unitsScaled);
                    ps.setLong(6, pending.amountMinor);
                    ps.setLong(7, pending.feeMinor);
                    ps.setString(8, pending.status.name());
                    ps.setLong(9, pending.createdAtMs);
                    ps.setLong(10, pending.cutoffAtMs);
                    ps.setString(11, nonNull(pending.holdOperationId));
                    ps.setString(12, nonNull(pending.createdObservationDate));
                    ps.setInt(13, pending.attempts);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO profit(player, day_key, profit_minor) VALUES (?, ?, ?)")) {
                for (Map.Entry<String, Long> entry : book.profitMinor.entrySet()) {
                    String[] parts = splitCompositeKey(entry.getKey());
                    if (parts == null || entry.getValue() == null) {
                        continue;
                    }
                    ps.setString(1, parts[0]);
                    ps.setString(2, parts[1]);
                    ps.setLong(3, entry.getValue());
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO cooldowns(player, instrument, until_ms) VALUES (?, ?, ?)")) {
                for (Map.Entry<String, Long> entry : book.cooldownUntilMs.entrySet()) {
                    String[] parts = splitCompositeKey(entry.getKey());
                    if (parts == null || entry.getValue() == null) {
                        continue;
                    }
                    ps.setString(1, parts[0]);
                    ps.setString(2, parts[1]);
                    ps.setLong(3, entry.getValue());
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO players(uuid) VALUES (?)")) {
                for (String uuid : book.knownPlayers) {
                    if (uuid != null && !uuid.isBlank()) {
                        ps.setString(1, uuid);
                        ps.addBatch();
                    }
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO limit_orders(
                      id, player, instrument, order_type, units_scaled, amount_minor,
                      fee_minor, target_index, status, created_at_ms, expires_at_ms,
                      hold_operation_id, attempts)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                for (MarketBook.LimitOrder lo : book.limitOrders.values()) {
                    if (!MarketBook.isLimitActive(lo)) {
                        continue;
                    }
                    ps.setString(1, lo.id.toString());
                    ps.setString(2, lo.player.toString());
                    ps.setString(3, lo.instrument);
                    ps.setString(4, lo.type.name());
                    ps.setLong(5, lo.unitsScaled);
                    ps.setLong(6, lo.amountMinor);
                    ps.setLong(7, lo.feeMinor);
                    ps.setLong(8, lo.targetIndex);
                    ps.setString(9, lo.status.name());
                    ps.setLong(10, lo.createdAtMs);
                    ps.setLong(11, lo.expiresAtMs);
                    ps.setString(12, nonNull(lo.holdOperationId));
                    ps.setInt(13, lo.attempts);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            try (PreparedStatement ps = conn.prepareStatement("""
                    INSERT INTO dividend_payouts(
                      day_key, player, amount_minor, from_escrow_minor, issue_minor,
                      instrument_count, status, created_at_ms, attempts)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                for (MarketBook.DividendPayout dp : book.dividendPayouts.values()) {
                    ps.setString(1, nonNull(dp.dayKey));
                    ps.setString(2, dp.player.toString());
                    ps.setLong(3, dp.amountMinor);
                    ps.setLong(4, dp.fromEscrowMinor);
                    ps.setLong(5, dp.issueMinor);
                    ps.setInt(6, dp.instrumentCount);
                    ps.setString(7, dp.status.name());
                    ps.setLong(8, dp.createdAtMs);
                    ps.setInt(9, dp.attempts);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return null;
        });
    }

    private static final String CANDLE_UPSERT_SQL = """
            INSERT INTO candles(instrument, bucket, bucket_start_ms, open, high, low, close, volume)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(instrument, bucket, bucket_start_ms) DO UPDATE SET
              high = MAX(candles.high, excluded.high),
              low = MIN(candles.low, excluded.low),
              close = excluded.close,
              volume = candles.volume + excluded.volume
            """;

    private static final String FX_OBS_INSERT_SQL = """
            INSERT OR IGNORE INTO fx_observations(
              instrument, observation_date, token, rate_scaled, quoted_at_ms, fetched_at_ms)
            VALUES (?, ?, ?, ?, ?, ?)
            """;

    private static void bindCandle(
            PreparedStatement ps,
            String instrument,
            String bucket,
            long bucketStartMs,
            long open,
            long high,
            long low,
            long close,
            long volumeDelta) throws SQLException {
        ps.setString(1, instrument);
        ps.setString(2, bucket);
        ps.setLong(3, bucketStartMs);
        ps.setLong(4, open);
        ps.setLong(5, high);
        ps.setLong(6, low);
        ps.setLong(7, close);
        ps.setLong(8, volumeDelta);
    }

    private static void upsertMeta(PreparedStatement ps, String key, String value) throws SQLException {
        ps.setString(1, key);
        ps.setString(2, value);
        ps.addBatch();
    }

    private static String joinHistory(List<Long> history) {
        if (history == null || history.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < history.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(history.get(i));
        }
        return out.toString();
    }

    private static String[] splitCompositeKey(String composite) {
        if (composite == null) {
            return null;
        }
        int sep = composite.indexOf('|');
        if (sep <= 0 || sep >= composite.length() - 1) {
            return null;
        }
        return new String[] {composite.substring(0, sep), composite.substring(sep + 1)};
    }

    private static String nonNull(String value) {
        return value == null ? "" : value;
    }

    private static MarketBook readLegacyBook(Path file) throws IOException {
        MarketBook book = new MarketBook();
        List<String> lines = Files.readAllLines(file);
        if (lines.isEmpty() || !"v1".equals(lines.get(0).trim())) {
            throw new IOException("bad market book");
        }
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            apply(book, line);
        }
        return book;
    }

    static String encode(MarketBook book) {
        StringBuilder out = new StringBuilder();
        out.append("v1\n");
        out.append("seed ").append(book.seed).append('\n');
        out.append("escrow ").append(book.escrowMinor).append('\n');
        out.append("issueDay ").append(safe(book.issueDay)).append('\n');
        out.append("issued ").append(book.issuedMinor).append('\n');
        out.append("jobsDay ").append(safe(book.jobsDay)).append('\n');
        out.append("jobsSample ").append(book.jobsSampleMinor).append('\n');
        out.append("mob ").append(book.mobPending).append('\n');
        out.append("players ");
        if (book.knownPlayers.isEmpty()) {
            out.append('-');
        } else {
            boolean first = true;
            for (String id : book.knownPlayers) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(id);
            }
        }
        out.append('\n');
        for (MarketBook.Inst inst : book.instruments.values()) {
            out.append("I ")
                    .append(inst.id)
                    .append(' ')
                    .append(inst.index)
                    .append(' ')
                    .append(inst.dayOpen)
                    .append(' ')
                    .append(safe(inst.dayKey))
                    .append(' ')
                    .append(inst.generation)
                    .append(' ')
                    .append(inst.updatedAtMs)
                    .append(' ')
                    .append(inst.quotedAtMs)
                    .append(' ')
                    .append(inst.rateScaled)
                    .append(' ')
                    .append(inst.anchorRateScaled)
                    .append(' ')
                    .append(inst.adminBaseline)
                    .append(' ')
                    .append(inst.admin ? 1 : 0)
                    .append(' ')
                    .append(inst.halted ? 1 : 0)
                    .append(' ')
                    .append(token(inst.officialText))
                    .append(' ')
                    .append(token(inst.lastRealToken))
                    .append(' ')
                    .append(inst.lastRealScaled)
                    .append(' ')
                    .append(inst.lastRealQuotedAt)
                    .append(' ')
                    .append(inst.bandHaltUntilMs)
                    .append(' ')
                    .append(inst.fxHaltedAtMs)
                    .append('\n');
            out.append("H ").append(inst.id).append(' ');
            if (inst.history.isEmpty()) {
                out.append('-');
            } else {
                for (int i = 0; i < inst.history.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    out.append(inst.history.get(i));
                }
            }
            out.append('\n');
        }
        for (MarketBook.Pos pos : book.positions.values()) {
            if (pos.costMinor <= 0 && pos.unitsScaled <= 0) {
                continue;
            }
            out.append("P ")
                    .append(pos.player)
                    .append(' ')
                    .append(pos.instrument)
                    .append(' ')
                    .append(pos.unitsScaled)
                    .append(' ')
                    .append(pos.costMinor)
                    .append(' ')
                    .append(pos.firstBoughtAtMs)
                    .append('\n');
        }
        for (var entry : book.profitMinor.entrySet()) {
            out.append("R ").append(entry.getKey().replace('|', ' ')).append(' ').append(entry.getValue()).append('\n');
        }
        for (var entry : book.cooldownUntilMs.entrySet()) {
            out.append("C ").append(entry.getKey().replace('|', ' ')).append(' ').append(entry.getValue()).append('\n');
        }
        for (MarketBook.Order order : book.orders.values()) {
            if (order.status == MarketBook.Status.APPLIED || order.status == MarketBook.Status.FAILED) {
                continue;
            }
            out.append("O ")
                    .append(order.id)
                    .append(' ')
                    .append(order.player)
                    .append(' ')
                    .append(order.instrument)
                    .append(' ')
                    .append(order.side)
                    .append(' ')
                    .append(order.amountMinor)
                    .append(' ')
                    .append(order.generation)
                    .append(' ')
                    .append(order.index)
                    .append(' ')
                    .append(order.status)
                    .append(' ')
                    .append(order.proceedsMinor)
                    .append(' ')
                    .append(order.feeMinor)
                    .append(' ')
                    .append(order.fromEscrowMinor)
                    .append(' ')
                    .append(order.issueMinor)
                    .append(' ')
                    .append(order.profitMinor)
                    .append(' ')
                    .append(order.unitsScaled)
                    .append(' ')
                    .append(order.sweepMinor)
                    .append(' ')
                    .append(safe(order.dayKey))
                    .append(' ')
                    .append(safe(order.holdOperationId))
                    .append('\n');
        }
        return out.toString();
    }

    static void apply(MarketBook book, String line) throws IOException {
        String[] p = line.split(" ");
        try {
            switch (p[0]) {
                case "seed" -> book.seed = Long.parseLong(p[1]);
                case "escrow" -> book.escrowMinor = Long.parseLong(p[1]);
                case "issueDay" -> book.issueDay = unsafed(p[1]);
                case "issued" -> book.issuedMinor = Long.parseLong(p[1]);
                case "jobsDay" -> book.jobsDay = unsafed(p[1]);
                case "jobsSample" -> book.jobsSampleMinor = Long.parseLong(p[1]);
                case "mob" -> book.mobPending = Long.parseLong(p[1]);
                case "players" -> {
                    if (p.length > 1 && !"-".equals(p[1])) {
                        for (String id : p[1].split(",")) {
                            if (!id.isBlank()) {
                                book.knownPlayers.add(id.trim());
                            }
                        }
                    }
                }
                case "M" -> {
                    book.seed = Long.parseLong(p[1]);
                    book.escrowMinor = Long.parseLong(p[2]);
                    book.issueDay = unsafed(p[3]);
                    book.issuedMinor = Long.parseLong(p[4]);
                    book.jobsDay = unsafed(p[5]);
                    book.jobsSampleMinor = Long.parseLong(p[6]);
                    book.mobPending = Long.parseLong(p[7]);
                }
                case "I" -> readInst(book, p);
                case "H" -> readHistory(book, p);
                case "P" -> {
                    MarketBook.Pos pos = new MarketBook.Pos(UUID.fromString(p[1]), p[2]);
                    pos.unitsScaled = Long.parseLong(p[3]);
                    pos.costMinor = Long.parseLong(p[4]);
                    pos.firstBoughtAtMs = p.length > 5 ? Long.parseLong(p[5]) : 0L;
                    book.positions.put(MarketBook.key(pos.player, pos.instrument), pos);
                }
                case "R" -> book.profitMinor.put(MarketBook.key(UUID.fromString(p[1]), p[2]), Long.parseLong(p[3]));
                case "C" -> book.cooldownUntilMs.put(MarketBook.key(UUID.fromString(p[1]), p[2]), Long.parseLong(p[3]));
                case "K" -> book.knownPlayers.add(p[1]);
                case "O" -> readOrder(book, p);
                default -> throw new IOException("unknown market record " + p[0]);
            }
        } catch (IOException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new IOException("bad market line", ex);
        }
    }

    private static void readInst(MarketBook book, String[] p) {
        MarketBook.Inst inst = new MarketBook.Inst(p[1]);
        inst.index = Long.parseLong(p[2]);
        inst.dayOpen = Long.parseLong(p[3]);
        inst.dayKey = unsafed(p[4]);
        inst.generation = Long.parseLong(p[5]);
        inst.updatedAtMs = Long.parseLong(p[6]);
        inst.quotedAtMs = Long.parseLong(p[7]);
        inst.rateScaled = Long.parseLong(p[8]);
        inst.anchorRateScaled = Long.parseLong(p[9]);
        inst.adminBaseline = Long.parseLong(p[10]);
        inst.admin = "1".equals(p[11]);
        inst.halted = "1".equals(p[12]);
        inst.officialText = unsafed(p[13]);
        inst.lastRealToken = unsafed(p[14]);
        inst.lastRealScaled = Long.parseLong(p[15]);
        inst.lastRealQuotedAt = Long.parseLong(p[16]);
        inst.bandHaltUntilMs = p.length > 17 ? Long.parseLong(p[17]) : 0L;
        inst.fxHaltedAtMs = p.length > 18 ? Long.parseLong(p[18]) : 0L;
        book.instruments.put(inst.id, inst);
    }

    private static void readHistory(MarketBook book, String[] p) {
        MarketBook.Inst inst = book.instruments.get(p[1]);
        if (inst == null || p.length < 3 || "-".equals(p[2])) {
            return;
        }
        inst.history.clear();
        for (String item : p[2].split(",")) {
            inst.history.add(Long.parseLong(item));
        }
    }

    private static void readOrder(MarketBook book, String[] p) {
        MarketBook.Order order = new MarketBook.Order();
        order.id = UUID.fromString(p[1]);
        order.player = UUID.fromString(p[2]);
        order.instrument = p[3];
        order.side = MarketBook.Side.valueOf(p[4]);
        order.amountMinor = Long.parseLong(p[5]);
        order.generation = Long.parseLong(p[6]);
        order.index = Long.parseLong(p[7]);
        order.status = MarketBook.Status.valueOf(p[8]);
        order.proceedsMinor = Long.parseLong(p[9]);
        order.feeMinor = Long.parseLong(p[10]);
        order.fromEscrowMinor = Long.parseLong(p[11]);
        order.issueMinor = Long.parseLong(p[12]);
        order.profitMinor = Long.parseLong(p[13]);
        order.unitsScaled = Long.parseLong(p[14]);
        order.sweepMinor = Long.parseLong(p[15]);
        order.dayKey = unsafed(p[16]);
        order.holdOperationId = p.length > 17 ? unsafed(p[17]) : "";
        book.orders.put(order.id, order);
    }

    private static String safe(String raw) {
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        return raw.replace(' ', '_');
    }

    private static String unsafed(String raw) {
        return "-".equals(raw) ? "" : raw;
    }

    private static String token(String raw) {
        if (raw == null || raw.isBlank()) {
            return "-";
        }
        if (!raw.matches("[0-9]+(\\.[0-9]+)?")) {
            return "-";
        }
        return raw;
    }

    static List<String> splitForTest(String encoded) {
        List<String> lines = new ArrayList<>();
        for (String line : encoded.split("\n")) {
            if (!line.isBlank()) {
                lines.add(line);
            }
        }
        return lines;
    }
}
