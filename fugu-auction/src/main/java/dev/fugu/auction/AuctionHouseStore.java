package dev.fugu.auction;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

/**
 * SQLite WAL store for permanent multi-listing auction house ({@code plugins/FuguAuction/auction-house.db}).
 * Enforces WAL, synchronous=FULL, integrity_check on open, durable SETTLING/stale-hold/claims tables,
 * safe v1->v2 ALTER TABLE migration, and close guard.
 */
public final class AuctionHouseStore implements AutoCloseable {
    public static final int SCHEMA_VERSION = 2;
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_SETTLING = "SETTLING";
    public static final String STATUS_SOLD = "SOLD";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String REASON_BUYOUT = "BUYOUT";
    public static final String REASON_EXPIRED = "EXPIRED";
    public static final int MAX_HISTORY_QUERY = 50;

    public enum SortOrder {
        NEWEST("新着順"),
        ENDING_SOON("終了間近"),
        PRICE_ASC("安い順"),
        PRICE_DESC("高い順");

        private final String label;

        SortOrder(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public SortOrder next() {
            SortOrder[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }

        public static SortOrder parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return NEWEST;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT);
            for (SortOrder s : values()) {
                if (s.name().equals(norm)) {
                    return s;
                }
            }
            return NEWEST;
        }
    }

    public record Listing(
            String id,
            UUID sellerUuid,
            String sellerName,
            String itemB64,
            String material,
            String displayName,
            String category,
            int amount,
            String enchantSummary,
            String affixSummary,
            boolean cursed,
            long startMinor,
            long currentBidMinor,
            long buyoutMinor,
            UUID bidderUuid,
            String bidderName,
            int bidCount,
            String netHoldOp,
            String taxHoldOp,
            int extensions,
            long createdAtMs,
            long endsAtMs,
            String status,
            long settledAtMs,
            UUID settlingBuyerUuid,
            String settlingBuyerName,
            long settlingPriceMinor,
            long settlingNetMinor,
            long settlingTaxMinor,
            String settlingNetHoldOp,
            String settlingTaxHoldOp,
            String settlingReason,
            boolean captureDone,
            boolean taxReleased,
            boolean taxDone,
            boolean taxFallback,
            boolean itemDelivered,
            long settlingStartedMs) {
        public Listing(
                String id,
                UUID sellerUuid,
                String sellerName,
                String itemB64,
                String material,
                String displayName,
                String category,
                int amount,
                String enchantSummary,
                String affixSummary,
                boolean cursed,
                long startMinor,
                long currentBidMinor,
                long buyoutMinor,
                UUID bidderUuid,
                String bidderName,
                int bidCount,
                String netHoldOp,
                String taxHoldOp,
                int extensions,
                long createdAtMs,
                long endsAtMs,
                String status,
                long settledAtMs) {
            this(
                    id,
                    sellerUuid,
                    sellerName,
                    itemB64,
                    material,
                    displayName,
                    category,
                    amount,
                    enchantSummary,
                    affixSummary,
                    cursed,
                    startMinor,
                    currentBidMinor,
                    buyoutMinor,
                    bidderUuid,
                    bidderName,
                    bidCount,
                    netHoldOp,
                    taxHoldOp,
                    extensions,
                    createdAtMs,
                    endsAtMs,
                    status,
                    settledAtMs,
                    null,
                    null,
                    0L,
                    0L,
                    0L,
                    null,
                    null,
                    null,
                    false,
                    false,
                    false,
                    false,
                    false,
                    0L);
        }

        public String shortId() {
            return shortIdOf(id);
        }

        public long effectivePriceMinor() {
            return bidCount > 0 && currentBidMinor > 0L ? currentBidMinor : startMinor;
        }
    }

    /** Lightweight projection omitting {@code item_b64} for Companion snapshot rendering. */
    public record ListingSummary(
            String id,
            UUID sellerUuid,
            String sellerName,
            String material,
            String displayName,
            String category,
            int amount,
            String enchantSummary,
            String affixSummary,
            boolean cursed,
            long startMinor,
            long currentBidMinor,
            long buyoutMinor,
            String bidderName,
            int bidCount,
            long createdAtMs,
            long endsAtMs) {
        public String shortId() {
            return shortIdOf(id);
        }

        public long effectivePriceMinor() {
            return bidCount > 0 && currentBidMinor > 0L ? currentBidMinor : startMinor;
        }
    }

    public record HistoryEntry(
            long id,
            String listingId,
            UUID sellerUuid,
            String sellerName,
            UUID buyerUuid,
            String buyerName,
            String material,
            String displayName,
            int amount,
            long priceMinor,
            long taxMinor,
            long netMinor,
            boolean buyout,
            long settledAtMs) {}

    public record StaleHold(String holdOp, String idempotencyKey, long createdAtMs) {}

    public record ClaimEntry(
            long id,
            UUID ownerUuid,
            String itemB64,
            String listingId,
            String reason,
            long createdAtMs) {}

    public record LookupResult(Listing listing, boolean ambiguous) {}

    private static final String SUMMARY_COLUMNS =
            "id, seller_uuid, seller_name, material, display_name, category, amount, "
                    + "enchant_summary, affix_summary, cursed, start_minor, current_bid_minor, "
                    + "buyout_minor, bidder_name, bid_count, created_at_ms, ends_at_ms";

    private static final String[] SCHEMA_V2_DDL = {
        """
        CREATE TABLE IF NOT EXISTS ah_listings (
          id TEXT PRIMARY KEY,
          seller_uuid TEXT NOT NULL,
          seller_name TEXT NOT NULL,
          item_b64 TEXT NOT NULL,
          material TEXT NOT NULL,
          display_name TEXT NOT NULL,
          category TEXT NOT NULL,
          amount INTEGER NOT NULL,
          enchant_summary TEXT NOT NULL,
          affix_summary TEXT NOT NULL,
          cursed INTEGER NOT NULL,
          start_minor INTEGER NOT NULL,
          current_bid_minor INTEGER NOT NULL,
          buyout_minor INTEGER NOT NULL,
          bidder_uuid TEXT,
          bidder_name TEXT,
          bid_count INTEGER NOT NULL,
          net_hold_op TEXT,
          tax_hold_op TEXT,
          extensions INTEGER NOT NULL,
          created_at_ms INTEGER NOT NULL,
          ends_at_ms INTEGER NOT NULL,
          status TEXT NOT NULL,
          settled_at_ms INTEGER NOT NULL,
          settling_buyer_uuid TEXT,
          settling_buyer_name TEXT,
          settling_price_minor INTEGER,
          settling_net_minor INTEGER,
          settling_tax_minor INTEGER,
          settling_net_hold_op TEXT,
          settling_tax_hold_op TEXT,
          settling_reason TEXT,
          capture_done INTEGER NOT NULL DEFAULT 0,
          tax_released INTEGER NOT NULL DEFAULT 0,
          tax_done INTEGER NOT NULL DEFAULT 0,
          tax_fallback INTEGER NOT NULL DEFAULT 0,
          item_delivered INTEGER NOT NULL DEFAULT 0,
          settling_started_ms INTEGER
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS ah_history (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          listing_id TEXT NOT NULL,
          seller_uuid TEXT NOT NULL,
          seller_name TEXT NOT NULL,
          buyer_uuid TEXT NOT NULL,
          buyer_name TEXT NOT NULL,
          material TEXT NOT NULL,
          display_name TEXT NOT NULL,
          amount INTEGER NOT NULL,
          price_minor INTEGER NOT NULL,
          tax_minor INTEGER NOT NULL,
          net_minor INTEGER NOT NULL,
          buyout INTEGER NOT NULL,
          settled_at_ms INTEGER NOT NULL
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS ah_stale_holds (
          hold_op TEXT PRIMARY KEY,
          idempotency_key TEXT NOT NULL,
          created_at_ms INTEGER NOT NULL
        )
        """,
        """
        CREATE TABLE IF NOT EXISTS ah_claims (
          id INTEGER PRIMARY KEY AUTOINCREMENT,
          owner_uuid TEXT NOT NULL,
          item_b64 TEXT NOT NULL,
          listing_id TEXT,
          reason TEXT NOT NULL,
          created_at_ms INTEGER NOT NULL
        )
        """,
        "CREATE INDEX IF NOT EXISTS idx_ah_listings_status_ends ON ah_listings(status, ends_at_ms)",
        "CREATE INDEX IF NOT EXISTS idx_ah_listings_seller_status ON ah_listings(seller_uuid, status)",
        "CREATE INDEX IF NOT EXISTS idx_ah_listings_category_status ON ah_listings(category, status)",
        "CREATE INDEX IF NOT EXISTS idx_ah_listings_status_delivered ON ah_listings(status, item_delivered)",
        "CREATE INDEX IF NOT EXISTS idx_ah_history_settled ON ah_history(settled_at_ms DESC, id DESC)",
        "CREATE INDEX IF NOT EXISTS idx_ah_history_listing_id ON ah_history(listing_id)",
        "CREATE INDEX IF NOT EXISTS idx_ah_claims_owner ON ah_claims(owner_uuid, id ASC)"
    };

    private static final Map<String, String> V2_SETTLING_COLUMNS = new LinkedHashMap<>();

    static {
        V2_SETTLING_COLUMNS.put("settling_buyer_uuid", "TEXT");
        V2_SETTLING_COLUMNS.put("settling_buyer_name", "TEXT");
        V2_SETTLING_COLUMNS.put("settling_price_minor", "INTEGER");
        V2_SETTLING_COLUMNS.put("settling_net_minor", "INTEGER");
        V2_SETTLING_COLUMNS.put("settling_tax_minor", "INTEGER");
        V2_SETTLING_COLUMNS.put("settling_net_hold_op", "TEXT");
        V2_SETTLING_COLUMNS.put("settling_tax_hold_op", "TEXT");
        V2_SETTLING_COLUMNS.put("settling_reason", "TEXT");
        V2_SETTLING_COLUMNS.put("capture_done", "INTEGER NOT NULL DEFAULT 0");
        V2_SETTLING_COLUMNS.put("tax_released", "INTEGER NOT NULL DEFAULT 0");
        V2_SETTLING_COLUMNS.put("tax_done", "INTEGER NOT NULL DEFAULT 0");
        V2_SETTLING_COLUMNS.put("tax_fallback", "INTEGER NOT NULL DEFAULT 0");
        V2_SETTLING_COLUMNS.put("item_delivered", "INTEGER NOT NULL DEFAULT 0");
        V2_SETTLING_COLUMNS.put("settling_started_ms", "INTEGER");
    }

    private final Path dbFile;
    private final Connection connection;
    private boolean closed;
    volatile Runnable beforeInsertForTest;

    public AuctionHouseStore(File dataFolder) throws IOException {
        this(Objects.requireNonNull(dataFolder, "dataFolder").toPath().resolve("auction-house.db"));
    }

    public AuctionHouseStore(Path dbFile) throws IOException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        boolean existedBefore = Files.exists(this.dbFile);
        if (existedBefore) {
            if (Files.isDirectory(this.dbFile)) {
                throw new IOException("auction-house db path is a directory: " + this.dbFile);
            }
            if (Files.size(this.dbFile) == 0L) {
                throw new IOException("auction-house db file is empty: " + this.dbFile);
            }
        } else {
            Path parent = this.dbFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        }

        Driver sqliteDriver;
        try {
            Class<?> cls = Class.forName("org.sqlite.JDBC");
            sqliteDriver = (Driver) cls.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException | LinkageError ex) {
            throw new IOException("sqlite JDBC driver not found", ex);
        }

        Connection conn;
        try {
            String url = "jdbc:sqlite:" + this.dbFile;
            conn = sqliteDriver.connect(url, new Properties());
            if (conn == null) {
                conn = DriverManager.getConnection(url);
            }
        } catch (SQLException ex) {
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw new IOException("failed to open auction-house db: " + this.dbFile, ex);
        }

        try {
            configurePragmas(conn);
            if (!integrityCheckConn(conn)) {
                throw new IOException("auction-house db integrity check failed: " + this.dbFile);
            }
            int version = readUserVersion(conn);
            if (version == 0) {
                createSchemaV2(conn);
            } else if (version == 1) {
                migrateV1ToV2(conn);
            } else if (version != SCHEMA_VERSION) {
                throw new IOException("unsupported auction-house db schema version: " + version);
            }
            this.connection = conn;
        } catch (IOException ex) {
            closeQuietly(conn);
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw ex;
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(conn);
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw new IOException("failed to initialize auction-house db: " + this.dbFile, ex);
        }
    }

    public static String staleReleaseKey(String holdOp) {
        return "ah-rel-" + Objects.requireNonNull(holdOp, "holdOp");
    }

    public static String shortIdOf(String id) {
        if (id == null) {
            return "";
        }
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    public Path dbFile() {
        return dbFile;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public synchronized boolean integrityCheck() {
        if (closed) {
            return false;
        }
        return integrityCheckConn(connection);
    }

    public synchronized void insertListing(Listing l) throws IOException {
        ensureOpen();
        Objects.requireNonNull(l, "listing");
        Runnable hook = beforeInsertForTest;
        if (hook != null) {
            hook.run();
        }
        String sql =
                "INSERT INTO ah_listings("
                        + "id, seller_uuid, seller_name, item_b64, material, display_name, category, amount, "
                        + "enchant_summary, affix_summary, cursed, start_minor, current_bid_minor, buyout_minor, "
                        + "bidder_uuid, bidder_name, bid_count, net_hold_op, tax_hold_op, extensions, "
                        + "created_at_ms, ends_at_ms, status, settled_at_ms, "
                        + "settling_buyer_uuid, settling_buyer_name, settling_price_minor, settling_net_minor, "
                        + "settling_tax_minor, settling_net_hold_op, settling_tax_hold_op, settling_reason, "
                        + "capture_done, tax_released, tax_done, tax_fallback, item_delivered, settling_started_ms"
                        + ") VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, l.id());
            ps.setString(2, l.sellerUuid().toString());
            ps.setString(3, nonNull(l.sellerName()));
            ps.setString(4, nonNull(l.itemB64()));
            ps.setString(5, nonNull(l.material()));
            ps.setString(6, nonNull(l.displayName()));
            ps.setString(7, nonNull(l.category()));
            ps.setInt(8, l.amount());
            ps.setString(9, nonNull(l.enchantSummary()));
            ps.setString(10, nonNull(l.affixSummary()));
            ps.setInt(11, l.cursed() ? 1 : 0);
            ps.setLong(12, l.startMinor());
            ps.setLong(13, l.currentBidMinor());
            ps.setLong(14, l.buyoutMinor());
            setNullableString(ps, 15, l.bidderUuid() == null ? null : l.bidderUuid().toString());
            setNullableString(ps, 16, l.bidderName());
            ps.setInt(17, l.bidCount());
            setNullableString(ps, 18, l.netHoldOp());
            setNullableString(ps, 19, l.taxHoldOp());
            ps.setInt(20, l.extensions());
            ps.setLong(21, l.createdAtMs());
            ps.setLong(22, l.endsAtMs());
            ps.setString(23, l.status() == null ? STATUS_ACTIVE : l.status());
            ps.setLong(24, l.settledAtMs());
            setNullableString(
                    ps, 25, l.settlingBuyerUuid() == null ? null : l.settlingBuyerUuid().toString());
            setNullableString(ps, 26, l.settlingBuyerName());
            setNullableLong(ps, 27, l.settlingPriceMinor());
            setNullableLong(ps, 28, l.settlingNetMinor());
            setNullableLong(ps, 29, l.settlingTaxMinor());
            setNullableString(ps, 30, l.settlingNetHoldOp());
            setNullableString(ps, 31, l.settlingTaxHoldOp());
            setNullableString(ps, 32, l.settlingReason());
            ps.setInt(33, l.captureDone() ? 1 : 0);
            ps.setInt(34, l.taxReleased() ? 1 : 0);
            ps.setInt(35, l.taxDone() ? 1 : 0);
            ps.setInt(36, l.taxFallback() ? 1 : 0);
            ps.setInt(37, l.itemDelivered() ? 1 : 0);
            setNullableLong(ps, 38, l.settlingStartedMs());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new IOException("failed to insert listing " + l.id(), ex);
        }
    }

    public synchronized Listing findById(String id) throws IOException {
        ensureOpen();
        if (id == null || id.isBlank()) {
            return null;
        }
        String sql = "SELECT * FROM ah_listings WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, id.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readListing(rs) : null;
            }
        } catch (SQLException ex) {
            throw new IOException("failed to find listing " + id, ex);
        }
    }

    public synchronized LookupResult findByIdOrPrefix(String rawId) throws IOException {
        ensureOpen();
        if (rawId == null || rawId.isBlank()) {
            return new LookupResult(null, false);
        }
        String trimmed = rawId.trim();
        Listing exact = findById(trimmed);
        if (exact != null) {
            return new LookupResult(exact, false);
        }
        if (trimmed.length() < 4) {
            return new LookupResult(null, false);
        }
        String escaped = escapeLike(trimmed);
        String sql =
                "SELECT * FROM ah_listings WHERE status = ? AND lower(id) LIKE lower(?) ESCAPE '\\' LIMIT 2";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            ps.setString(2, escaped + "%");
            List<Listing> matches = new ArrayList<>(2);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    matches.add(readListing(rs));
                }
            }
            if (matches.size() == 1) {
                return new LookupResult(matches.get(0), false);
            }
            if (matches.size() > 1) {
                return new LookupResult(null, true);
            }
            return new LookupResult(null, false);
        } catch (SQLException ex) {
            throw new IOException("failed to prefix-lookup listing " + rawId, ex);
        }
    }

    public synchronized List<String> listActiveIdsByPrefix(String prefix, int limit) throws IOException {
        ensureOpen();
        int capped = Math.max(1, Math.min(100, limit));
        String clean = prefix == null ? "" : prefix.trim();
        String escaped = escapeLike(clean);
        String sql =
                "SELECT id FROM ah_listings WHERE status = ? AND lower(id) LIKE lower(?) ESCAPE '\\' "
                        + "ORDER BY id LIMIT ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            ps.setString(2, escaped + "%");
            ps.setInt(3, capped);
            List<String> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    if (id != null && !id.isBlank()) {
                        out.add(id);
                    }
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list active listing ids by prefix", ex);
        }
    }

    public synchronized List<String> listCancellableIdsByPrefix(
            UUID sellerUuidOrNull, String prefix, int limit)
            throws IOException {
        ensureOpen();
        int capped = Math.max(1, Math.min(100, limit));
        String clean = prefix == null ? "" : prefix.trim();
        String escaped = escapeLike(clean);
        String sql =
                sellerUuidOrNull == null
                        ? "SELECT id FROM ah_listings WHERE status = ? AND bid_count = 0 "
                                + "AND lower(id) LIKE lower(?) ESCAPE '\\' ORDER BY id LIMIT ?"
                        : "SELECT id FROM ah_listings WHERE status = ? AND seller_uuid = ? AND bid_count = 0 "
                                + "AND lower(id) LIKE lower(?) ESCAPE '\\' ORDER BY id LIMIT ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            int idx = 1;
            ps.setString(idx++, STATUS_ACTIVE);
            if (sellerUuidOrNull != null) {
                ps.setString(idx++, sellerUuidOrNull.toString());
            }
            ps.setString(idx++, escaped + "%");
            ps.setInt(idx, capped);
            List<String> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    if (id != null && !id.isBlank()) {
                        out.add(id);
                    }
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list cancellable listing ids by prefix", ex);
        }
    }

    public synchronized List<Listing> listActive() throws IOException {
        ensureOpen();
        String sql = "SELECT * FROM ah_listings WHERE status = ? ORDER BY created_at_ms DESC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            List<Listing> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readListing(rs));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list active listings", ex);
        }
    }

    public synchronized List<Listing> queryActive(
            AuctionHouseItemInspector.Category category, String query, SortOrder sort)
            throws IOException {
        ensureOpen();
        AuctionHouseItemInspector.Category cat =
                category == null ? AuctionHouseItemInspector.Category.ALL : category;
        SortOrder order = sort == null ? SortOrder.NEWEST : sort;
        List<Listing> base;
        if (cat == AuctionHouseItemInspector.Category.ALL) {
            base = listActive();
        } else {
            String sql =
                    "SELECT * FROM ah_listings WHERE status = ? AND category = ? ORDER BY created_at_ms DESC";
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, STATUS_ACTIVE);
                ps.setString(2, cat.name());
                base = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        base.add(readListing(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IOException("failed to query active listings by category", ex);
            }
        }
        List<Listing> filtered = new ArrayList<>(base.size());
        for (Listing l : base) {
            if (AuctionHouseItemInspector.matchesSearch(
                    l.displayName(),
                    l.material(),
                    l.sellerName(),
                    l.enchantSummary(),
                    l.affixSummary(),
                    query)) {
                filtered.add(l);
            }
        }
        Comparator<Listing> cmp =
                switch (order) {
                    case ENDING_SOON ->
                            Comparator.comparingLong(Listing::endsAtMs)
                                    .thenComparingLong(Listing::createdAtMs);
                    case PRICE_ASC ->
                            Comparator.comparingLong(Listing::effectivePriceMinor)
                                    .thenComparing(Comparator.comparingLong(Listing::createdAtMs).reversed());
                    case PRICE_DESC ->
                            Comparator.comparingLong(Listing::effectivePriceMinor)
                                    .reversed()
                                    .thenComparing(Comparator.comparingLong(Listing::createdAtMs).reversed());
                    case NEWEST ->
                            Comparator.comparingLong(Listing::createdAtMs)
                                    .reversed()
                                    .thenComparing(Listing::id);
                };
        filtered.sort(cmp);
        return filtered;
    }

    /**
     * Lightweight projection of active listings omitting {@code item_b64} for Companion snapshots.
     */
    public synchronized List<ListingSummary> queryActiveSummaries(
            AuctionHouseItemInspector.Category category, String query, SortOrder sort)
            throws IOException {
        ensureOpen();
        AuctionHouseItemInspector.Category cat =
                category == null ? AuctionHouseItemInspector.Category.ALL : category;
        SortOrder order = sort == null ? SortOrder.NEWEST : sort;
        String sql =
                cat == AuctionHouseItemInspector.Category.ALL
                        ? "SELECT " + SUMMARY_COLUMNS + " FROM ah_listings WHERE status = ? ORDER BY created_at_ms DESC"
                        : "SELECT "
                                + SUMMARY_COLUMNS
                                + " FROM ah_listings WHERE status = ? AND category = ? ORDER BY created_at_ms DESC";
        List<ListingSummary> base = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            if (cat != AuctionHouseItemInspector.Category.ALL) {
                ps.setString(2, cat.name());
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    base.add(readListingSummary(rs));
                }
            }
        } catch (SQLException ex) {
            throw new IOException("failed to query active listing summaries", ex);
        }
        List<ListingSummary> filtered = new ArrayList<>(base.size());
        for (ListingSummary l : base) {
            if (AuctionHouseItemInspector.matchesSearch(
                    l.displayName(),
                    l.material(),
                    l.sellerName(),
                    l.enchantSummary(),
                    l.affixSummary(),
                    query)) {
                filtered.add(l);
            }
        }
        Comparator<ListingSummary> cmp =
                switch (order) {
                    case ENDING_SOON ->
                            Comparator.comparingLong(ListingSummary::endsAtMs)
                                    .thenComparingLong(ListingSummary::createdAtMs);
                    case PRICE_ASC ->
                            Comparator.comparingLong(ListingSummary::effectivePriceMinor)
                                    .thenComparing(Comparator.comparingLong(ListingSummary::createdAtMs).reversed());
                    case PRICE_DESC ->
                            Comparator.comparingLong(ListingSummary::effectivePriceMinor)
                                    .reversed()
                                    .thenComparing(Comparator.comparingLong(ListingSummary::createdAtMs).reversed());
                    case NEWEST ->
                            Comparator.comparingLong(ListingSummary::createdAtMs)
                                    .reversed()
                                    .thenComparing(ListingSummary::id);
                };
        filtered.sort(cmp);
        return filtered;
    }

    public synchronized List<ListingSummary> listActiveSummariesBySeller(UUID sellerUuid) throws IOException {
        ensureOpen();
        if (sellerUuid == null) {
            return List.of();
        }
        String sql =
                "SELECT "
                        + SUMMARY_COLUMNS
                        + " FROM ah_listings WHERE status = ? AND seller_uuid = ? ORDER BY created_at_ms DESC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            ps.setString(2, sellerUuid.toString());
            List<ListingSummary> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readListingSummary(rs));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list active listing summaries by seller", ex);
        }
    }

    public synchronized List<Listing> listActiveBySeller(UUID sellerUuid) throws IOException {
        ensureOpen();
        if (sellerUuid == null) {
            return List.of();
        }
        String sql =
                "SELECT * FROM ah_listings WHERE status = ? AND seller_uuid = ? ORDER BY created_at_ms DESC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            ps.setString(2, sellerUuid.toString());
            List<Listing> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readListing(rs));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list active listings by seller", ex);
        }
    }

    public synchronized int countActiveBySeller(UUID sellerUuid) throws IOException {
        ensureOpen();
        if (sellerUuid == null) {
            return 0;
        }
        String sql = "SELECT COUNT(*) FROM ah_listings WHERE status = ? AND seller_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            ps.setString(2, sellerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException ex) {
            throw new IOException("failed to count active listings by seller", ex);
        }
    }

    public synchronized int countActiveTotal() throws IOException {
        ensureOpen();
        String sql = "SELECT COUNT(*) FROM ah_listings WHERE status = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException ex) {
            throw new IOException("failed to count total active listings", ex);
        }
    }

    public synchronized List<Listing> findExpiredActive(long nowMs) throws IOException {
        ensureOpen();
        String sql =
                "SELECT * FROM ah_listings WHERE status = ? AND ends_at_ms <= ? ORDER BY ends_at_ms ASC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_ACTIVE);
            ps.setLong(2, nowMs);
            List<Listing> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readListing(rs));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to query expired active listings", ex);
        }
    }

    public synchronized List<Listing> listSettling() throws IOException {
        ensureOpen();
        String sql =
                "SELECT * FROM ah_listings WHERE status = ? "
                        + "ORDER BY COALESCE(settling_started_ms, created_at_ms) ASC, id ASC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_SETTLING);
            List<Listing> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readListing(rs));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list settling listings", ex);
        }
    }

    public synchronized List<Listing> listUndelivered() throws IOException {
        ensureOpen();
        String sql =
                "SELECT * FROM ah_listings WHERE status IN (?, ?, ?) AND item_delivered = 0 "
                        + "ORDER BY settled_at_ms ASC, id ASC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_SOLD);
            ps.setString(2, STATUS_EXPIRED);
            ps.setString(3, STATUS_CANCELLED);
            List<Listing> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readListing(rs));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list undelivered listings", ex);
        }
    }

    /**
     * Atomically updates top bid and enqueues any replaced top holds into {@code ah_stale_holds}
     * within the same SQLite transaction.
     */
    public synchronized boolean updateBid(
            String listingId,
            int expectedBidCount,
            long newBidMinor,
            UUID bidderUuid,
            String bidderName,
            String netHoldOp,
            String taxHoldOp,
            int newExtensions,
            long newEndsAtMs)
            throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            String prevNetOp = null;
            String prevTaxOp = null;
            String selectSql =
                    "SELECT net_hold_op, tax_hold_op FROM ah_listings "
                            + "WHERE id = ? AND status = ? AND bid_count = ?";
            try (PreparedStatement ps = connection.prepareStatement(selectSql)) {
                ps.setString(1, listingId);
                ps.setString(2, STATUS_ACTIVE);
                ps.setInt(3, expectedBidCount);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        rollbackQuietly();
                        return false;
                    }
                    prevNetOp = rs.getString("net_hold_op");
                    prevTaxOp = rs.getString("tax_hold_op");
                }
            }
            String updateSql =
                    "UPDATE ah_listings SET current_bid_minor = ?, bidder_uuid = ?, bidder_name = ?, "
                            + "bid_count = bid_count + 1, net_hold_op = ?, tax_hold_op = ?, "
                            + "extensions = ?, ends_at_ms = ? "
                            + "WHERE id = ? AND status = ? AND bid_count = ?";
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
                ps.setLong(1, newBidMinor);
                ps.setString(2, bidderUuid.toString());
                ps.setString(3, nonNull(bidderName));
                setNullableString(ps, 4, netHoldOp);
                setNullableString(ps, 5, taxHoldOp);
                ps.setInt(6, newExtensions);
                ps.setLong(7, newEndsAtMs);
                ps.setString(8, listingId);
                ps.setString(9, STATUS_ACTIVE);
                ps.setInt(10, expectedBidCount);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                rollbackQuietly();
                return false;
            }
            long nowMs = System.currentTimeMillis();
            if (prevNetOp != null && !prevNetOp.isBlank() && !prevNetOp.equals(netHoldOp)) {
                insertStaleHoldRow(prevNetOp, staleReleaseKey(prevNetOp), nowMs);
            }
            if (prevTaxOp != null && !prevTaxOp.isBlank() && !prevTaxOp.equals(taxHoldOp)) {
                insertStaleHoldRow(prevTaxOp, staleReleaseKey(prevTaxOp), nowMs);
            }
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                rollbackQuietly();
            }
            throw new IOException("failed to update bid on listing " + listingId, ex);
        }
    }

    /**
     * Atomically transitions {@code ACTIVE -> SETTLING} for a buyout and enqueues any prior top
     * bidder's holds into {@code ah_stale_holds} in the same SQLite transaction.
     */
    public synchronized Listing beginBuyoutSettlement(
            String listingId,
            UUID buyerUuid,
            String buyerName,
            long priceMinor,
            long netMinor,
            long taxMinor,
            String netHoldOp,
            String taxHoldOp,
            long nowMs)
            throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            Listing current = findByIdInTx(listingId);
            if (current == null
                    || !STATUS_ACTIVE.equals(current.status())
                    || current.buyoutMinor() <= 0L
                    || nowMs >= current.endsAtMs()
                    || buyerUuid.equals(current.sellerUuid())) {
                rollbackQuietly();
                return null;
            }
            String updateSql =
                    "UPDATE ah_listings SET status = ?, settling_buyer_uuid = ?, settling_buyer_name = ?, "
                            + "settling_price_minor = ?, settling_net_minor = ?, settling_tax_minor = ?, "
                            + "settling_net_hold_op = ?, settling_tax_hold_op = ?, settling_reason = ?, "
                            + "capture_done = 0, tax_released = 0, tax_done = 0, tax_fallback = 0, "
                            + "item_delivered = 0, settling_started_ms = ? "
                            + "WHERE id = ? AND status = ?";
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
                ps.setString(1, STATUS_SETTLING);
                ps.setString(2, buyerUuid.toString());
                ps.setString(3, nonNull(buyerName));
                ps.setLong(4, priceMinor);
                ps.setLong(5, netMinor);
                ps.setLong(6, taxMinor);
                setNullableString(ps, 7, netHoldOp);
                setNullableString(ps, 8, taxHoldOp);
                ps.setString(9, REASON_BUYOUT);
                ps.setLong(10, nowMs);
                ps.setString(11, listingId);
                ps.setString(12, STATUS_ACTIVE);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                rollbackQuietly();
                return null;
            }
            String prevNetOp = current.netHoldOp();
            String prevTaxOp = current.taxHoldOp();
            if (prevNetOp != null && !prevNetOp.isBlank() && !prevNetOp.equals(netHoldOp)) {
                insertStaleHoldRow(prevNetOp, staleReleaseKey(prevNetOp), nowMs);
            }
            if (prevTaxOp != null && !prevTaxOp.isBlank() && !prevTaxOp.equals(taxHoldOp)) {
                insertStaleHoldRow(prevTaxOp, staleReleaseKey(prevTaxOp), nowMs);
            }
            Listing settling = findByIdInTx(listingId);
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return settling;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                rollbackQuietly();
            }
            throw new IOException("failed to begin buyout settlement " + listingId, ex);
        }
    }

    /**
     * Atomically transitions an expired {@code ACTIVE} listing with a top bidder to {@code SETTLING}.
     */
    public synchronized Listing beginExpiredSettlement(
            String listingId, long taxMinor, long netMinor, long nowMs) throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            Listing current = findByIdInTx(listingId);
            if (current == null
                    || !STATUS_ACTIVE.equals(current.status())
                    || current.endsAtMs() > nowMs
                    || current.bidCount() <= 0
                    || current.bidderUuid() == null
                    || current.netHoldOp() == null
                    || current.netHoldOp().isBlank()) {
                rollbackQuietly();
                return null;
            }
            String updateSql =
                    "UPDATE ah_listings SET status = ?, settling_buyer_uuid = ?, settling_buyer_name = ?, "
                            + "settling_price_minor = ?, settling_net_minor = ?, settling_tax_minor = ?, "
                            + "settling_net_hold_op = ?, settling_tax_hold_op = ?, settling_reason = ?, "
                            + "capture_done = 0, tax_released = 0, tax_done = 0, tax_fallback = 0, "
                            + "item_delivered = 0, settling_started_ms = ? "
                            + "WHERE id = ? AND status = ?";
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
                ps.setString(1, STATUS_SETTLING);
                ps.setString(2, current.bidderUuid().toString());
                ps.setString(3, nonNull(current.bidderName()));
                ps.setLong(4, current.currentBidMinor());
                ps.setLong(5, netMinor);
                ps.setLong(6, taxMinor);
                setNullableString(ps, 7, current.netHoldOp());
                setNullableString(ps, 8, current.taxHoldOp());
                ps.setString(9, REASON_EXPIRED);
                ps.setLong(10, nowMs);
                ps.setString(11, listingId);
                ps.setString(12, STATUS_ACTIVE);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                rollbackQuietly();
                return null;
            }
            Listing settling = findByIdInTx(listingId);
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return settling;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                rollbackQuietly();
            }
            throw new IOException("failed to begin expired settlement " + listingId, ex);
        }
    }

    public synchronized boolean markCaptureDone(String listingId) throws IOException {
        return updateSettlingFlag(listingId, "capture_done");
    }

    public synchronized boolean markTaxReleased(String listingId) throws IOException {
        return updateSettlingFlag(listingId, "tax_released");
    }

    public synchronized boolean markTaxFallback(String listingId) throws IOException {
        return updateSettlingFlag(listingId, "tax_fallback");
    }

    public synchronized boolean markTaxDone(String listingId) throws IOException {
        return updateSettlingFlag(listingId, "tax_done");
    }

    private boolean updateSettlingFlag(String listingId, String column) throws IOException {
        ensureOpen();
        String sql = "UPDATE ah_listings SET " + column + " = 1 WHERE id = ? AND status = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, listingId);
            ps.setString(2, STATUS_SETTLING);
            return ps.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw new IOException("failed to set " + column + " on listing " + listingId, ex);
        }
    }

    public synchronized boolean markItemDelivered(String listingId) throws IOException {
        ensureOpen();
        String sql = "UPDATE ah_listings SET item_delivered = 1 WHERE id = ? AND item_delivered = 0";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, listingId);
            return ps.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw new IOException("failed to mark item_delivered on listing " + listingId, ex);
        }
    }

    public synchronized boolean markSoldWithHistory(
            Listing listing,
            UUID buyerUuid,
            String buyerName,
            long priceMinor,
            long taxMinor,
            long netMinor,
            boolean buyout,
            long settledAtMs)
            throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            String updateSql =
                    "UPDATE ah_listings SET status = ?, current_bid_minor = ?, bidder_uuid = ?, "
                            + "bidder_name = ?, net_hold_op = NULL, tax_hold_op = NULL, settled_at_ms = ? "
                            + "WHERE id = ? AND status IN (?, ?)";
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
                ps.setString(1, STATUS_SOLD);
                ps.setLong(2, priceMinor);
                ps.setString(3, buyerUuid.toString());
                ps.setString(4, nonNull(buyerName));
                ps.setLong(5, settledAtMs);
                ps.setString(6, listing.id());
                ps.setString(7, STATUS_ACTIVE);
                ps.setString(8, STATUS_SETTLING);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                rollbackQuietly();
                return false;
            }
            if (!historyExistsInTx(listing.id())) {
                insertHistoryRow(
                        listing.id(),
                        listing.sellerUuid(),
                        listing.sellerName(),
                        buyerUuid,
                        buyerName,
                        listing.material(),
                        listing.displayName(),
                        listing.amount(),
                        priceMinor,
                        taxMinor,
                        netMinor,
                        buyout,
                        settledAtMs);
            }
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                rollbackQuietly();
            }
            throw new IOException("failed to mark listing sold " + listing.id(), ex);
        }
    }

    public synchronized boolean markExpired(String listingId, long settledAtMs) throws IOException {
        ensureOpen();
        String sql =
                "UPDATE ah_listings SET status = ?, net_hold_op = NULL, tax_hold_op = NULL, settled_at_ms = ? "
                        + "WHERE id = ? AND status = ? AND bid_count = 0";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_EXPIRED);
            ps.setLong(2, settledAtMs);
            ps.setString(3, listingId);
            ps.setString(4, STATUS_ACTIVE);
            return ps.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw new IOException("failed to mark listing expired " + listingId, ex);
        }
    }

    public synchronized boolean markCancelled(String listingId, long settledAtMs) throws IOException {
        ensureOpen();
        String sql =
                "UPDATE ah_listings SET status = ?, net_hold_op = NULL, tax_hold_op = NULL, settled_at_ms = ? "
                        + "WHERE id = ? AND status = ? AND bid_count = 0";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, STATUS_CANCELLED);
            ps.setLong(2, settledAtMs);
            ps.setString(3, listingId);
            ps.setString(4, STATUS_ACTIVE);
            return ps.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw new IOException("failed to mark listing cancelled " + listingId, ex);
        }
    }

    /**
     * Atomically marks an unbid {@code ACTIVE} listing {@code EXPIRED}, sets {@code item_delivered = 1},
     * and inserts the seller's {@code ah_claims} row in the same SQLite transaction.
     */
    public synchronized boolean markExpiredWithClaim(Listing listing, long settledAtMs)
            throws IOException {
        return markUnbidTerminalWithClaim(listing, STATUS_EXPIRED, settledAtMs);
    }

    /**
     * Atomically marks an unbid {@code ACTIVE} listing {@code CANCELLED}, sets {@code item_delivered = 1},
     * and inserts the seller's {@code ah_claims} row in the same SQLite transaction.
     */
    public synchronized boolean markCancelledWithClaim(Listing listing, long settledAtMs)
            throws IOException {
        return markUnbidTerminalWithClaim(listing, STATUS_CANCELLED, settledAtMs);
    }

    private boolean markUnbidTerminalWithClaim(Listing listing, String newStatus, long settledAtMs)
            throws IOException {
        ensureOpen();
        Objects.requireNonNull(listing, "listing");
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            String updateSql =
                    "UPDATE ah_listings SET status = ?, net_hold_op = NULL, tax_hold_op = NULL, "
                            + "settled_at_ms = ?, item_delivered = 1 "
                            + "WHERE id = ? AND status = ? AND bid_count = 0";
            int updated;
            try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
                ps.setString(1, newStatus);
                ps.setLong(2, settledAtMs);
                ps.setString(3, listing.id());
                ps.setString(4, STATUS_ACTIVE);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                rollbackQuietly();
                return false;
            }
            if (listing.itemB64() != null && !listing.itemB64().isBlank()) {
                insertClaimRow(
                        listing.sellerUuid(), listing.itemB64(), listing.id(), newStatus, settledAtMs);
            }
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                rollbackQuietly();
            }
            throw new IOException("failed to mark listing " + newStatus + " " + listing.id(), ex);
        }
    }

    /**
     * Atomically inserts an {@code ah_claims} row (when {@code itemB64} is non-blank) and sets
     * {@code item_delivered = 1} on the listing only if {@code item_delivered = 0}.
     */
    public synchronized boolean insertClaimAndMarkDelivered(
            String listingId, UUID ownerUuid, String itemB64, String reason, long nowMs)
            throws IOException {
        return markDeliveredWithOptionalClaim(listingId, ownerUuid, itemB64, reason, nowMs);
    }

    /**
     * Atomically marks {@code item_delivered = 1} (CAS {@code item_delivered = 0}) and optionally
     * inserts a claim row (e.g. offline delivery or inventory overflow) in the same SQLite TX.
     */
    public synchronized boolean markDeliveredWithOptionalClaim(
            String listingId, UUID ownerUuid, String optionalItemB64, String reason, long nowMs)
            throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            int updated;
            try (PreparedStatement ps =
                    connection.prepareStatement(
                            "UPDATE ah_listings SET item_delivered = 1 WHERE id = ? AND item_delivered = 0")) {
                ps.setString(1, listingId);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                rollbackQuietly();
                return false;
            }
            if (ownerUuid != null && optionalItemB64 != null && !optionalItemB64.isBlank()) {
                insertClaimRow(ownerUuid, optionalItemB64, listingId, nonNull(reason), nowMs);
            }
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                rollbackQuietly();
            }
            throw new IOException("failed to mark item_delivered with claim " + listingId, ex);
        }
    }

    public synchronized void enqueueStaleHold(String holdOp, String idempotencyKey, long createdAtMs)
            throws IOException {
        ensureOpen();
        if (holdOp == null || holdOp.isBlank()) {
            return;
        }
        String key =
                idempotencyKey == null || idempotencyKey.isBlank()
                        ? staleReleaseKey(holdOp)
                        : idempotencyKey;
        try {
            insertStaleHoldRow(holdOp, key, createdAtMs);
        } catch (SQLException ex) {
            throw new IOException("failed to enqueue stale hold " + holdOp, ex);
        }
    }

    public synchronized void deleteStaleHold(String holdOp) throws IOException {
        ensureOpen();
        if (holdOp == null || holdOp.isBlank()) {
            return;
        }
        try (PreparedStatement ps =
                connection.prepareStatement("DELETE FROM ah_stale_holds WHERE hold_op = ?")) {
            ps.setString(1, holdOp);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new IOException("failed to delete stale hold " + holdOp, ex);
        }
    }

    public synchronized List<StaleHold> listStaleHolds() throws IOException {
        ensureOpen();
        String sql =
                "SELECT hold_op, idempotency_key, created_at_ms FROM ah_stale_holds "
                        + "ORDER BY created_at_ms ASC, hold_op ASC";
        try (PreparedStatement ps = connection.prepareStatement(sql);
                ResultSet rs = ps.executeQuery()) {
            List<StaleHold> out = new ArrayList<>();
            while (rs.next()) {
                out.add(
                        new StaleHold(
                                rs.getString("hold_op"),
                                rs.getString("idempotency_key"),
                                rs.getLong("created_at_ms")));
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list stale holds", ex);
        }
    }

    public synchronized long insertClaim(
            UUID ownerUuid, String itemB64, String listingId, String reason, long createdAtMs)
            throws IOException {
        ensureOpen();
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        if (itemB64 == null || itemB64.isBlank()) {
            return 0L;
        }
        try {
            return insertClaimRow(ownerUuid, itemB64, listingId, nonNull(reason), createdAtMs);
        } catch (SQLException ex) {
            throw new IOException("failed to insert ah claim for " + ownerUuid, ex);
        }
    }

    public synchronized List<ClaimEntry> listClaims(UUID ownerUuid) throws IOException {
        ensureOpen();
        if (ownerUuid == null) {
            return List.of();
        }
        String sql =
                "SELECT id, owner_uuid, item_b64, listing_id, reason, created_at_ms "
                        + "FROM ah_claims WHERE owner_uuid = ? ORDER BY id ASC";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            List<ClaimEntry> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(
                            new ClaimEntry(
                                    rs.getLong("id"),
                                    UUID.fromString(rs.getString("owner_uuid")),
                                    nonNull(rs.getString("item_b64")),
                                    rs.getString("listing_id"),
                                    nonNull(rs.getString("reason")),
                                    rs.getLong("created_at_ms")));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list ah claims for " + ownerUuid, ex);
        }
    }

    public synchronized int countClaims(UUID ownerUuid) throws IOException {
        ensureOpen();
        if (ownerUuid == null) {
            return 0;
        }
        String sql = "SELECT COUNT(*) FROM ah_claims WHERE owner_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException ex) {
            throw new IOException("failed to count ah claims for " + ownerUuid, ex);
        }
    }

    public synchronized int deleteClaimsByIds(List<Long> claimIds) throws IOException {
        ensureOpen();
        if (claimIds == null || claimIds.isEmpty()) {
            return 0;
        }
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            int deleted = 0;
            try (PreparedStatement ps = connection.prepareStatement("DELETE FROM ah_claims WHERE id = ?")) {
                for (Long id : claimIds) {
                    if (id != null) {
                        ps.setLong(1, id);
                        deleted += ps.executeUpdate();
                    }
                }
            }
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return deleted;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                rollbackQuietly();
            }
            throw new IOException("failed to delete ah claims", ex);
        }
    }

    public synchronized long insertHistory(HistoryEntry entry) throws IOException {
        ensureOpen();
        Objects.requireNonNull(entry, "entry");
        try {
            return insertHistoryRow(
                    entry.listingId(),
                    entry.sellerUuid(),
                    entry.sellerName(),
                    entry.buyerUuid(),
                    entry.buyerName(),
                    entry.material(),
                    entry.displayName(),
                    entry.amount(),
                    entry.priceMinor(),
                    entry.taxMinor(),
                    entry.netMinor(),
                    entry.buyout(),
                    entry.settledAtMs());
        } catch (SQLException ex) {
            throw new IOException("failed to insert history row", ex);
        }
    }

    private Listing findByIdInTx(String listingId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM ah_listings WHERE id = ?")) {
            ps.setString(1, listingId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? readListing(rs) : null;
            }
        }
    }

    private boolean historyExistsInTx(String listingId) throws SQLException {
        try (PreparedStatement ps =
                connection.prepareStatement("SELECT 1 FROM ah_history WHERE listing_id = ? LIMIT 1")) {
            ps.setString(1, nonNull(listingId));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void insertStaleHoldRow(String holdOp, String idempotencyKey, long createdAtMs)
            throws SQLException {
        String sql =
                "INSERT OR IGNORE INTO ah_stale_holds(hold_op, idempotency_key, created_at_ms) "
                        + "VALUES(?,?,?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, holdOp);
            ps.setString(2, idempotencyKey);
            ps.setLong(3, createdAtMs);
            ps.executeUpdate();
        }
    }

    private long insertClaimRow(
            UUID ownerUuid, String itemB64, String listingId, String reason, long createdAtMs)
            throws SQLException {
        String sql =
                "INSERT INTO ah_claims(owner_uuid, item_b64, listing_id, reason, created_at_ms) "
                        + "VALUES(?,?,?,?,?)";
        try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, ownerUuid.toString());
            ps.setString(2, itemB64);
            setNullableString(ps, 3, listingId);
            ps.setString(4, nonNull(reason));
            ps.setLong(5, createdAtMs);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : 0L;
            }
        }
    }

    private long insertHistoryRow(
            String listingId,
            UUID sellerUuid,
            String sellerName,
            UUID buyerUuid,
            String buyerName,
            String material,
            String displayName,
            int amount,
            long priceMinor,
            long taxMinor,
            long netMinor,
            boolean buyout,
            long settledAtMs)
            throws SQLException {
        String sql =
                "INSERT INTO ah_history("
                        + "listing_id, seller_uuid, seller_name, buyer_uuid, buyer_name, "
                        + "material, display_name, amount, price_minor, tax_minor, net_minor, "
                        + "buyout, settled_at_ms"
                        + ") VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, nonNull(listingId));
            ps.setString(2, sellerUuid.toString());
            ps.setString(3, nonNull(sellerName));
            ps.setString(4, buyerUuid.toString());
            ps.setString(5, nonNull(buyerName));
            ps.setString(6, nonNull(material));
            ps.setString(7, nonNull(displayName));
            ps.setInt(8, amount);
            ps.setLong(9, priceMinor);
            ps.setLong(10, taxMinor);
            ps.setLong(11, netMinor);
            ps.setInt(12, buyout ? 1 : 0);
            ps.setLong(13, settledAtMs);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                return keys.next() ? keys.getLong(1) : 0L;
            }
        }
    }

    public synchronized List<HistoryEntry> listRecentHistory(int limit) throws IOException {
        ensureOpen();
        int capped = Math.max(1, Math.min(MAX_HISTORY_QUERY, limit));
        String sql = "SELECT * FROM ah_history ORDER BY settled_at_ms DESC, id DESC LIMIT ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, capped);
            List<HistoryEntry> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(
                            new HistoryEntry(
                                    rs.getLong("id"),
                                    rs.getString("listing_id"),
                                    UUID.fromString(rs.getString("seller_uuid")),
                                    nonNull(rs.getString("seller_name")),
                                    UUID.fromString(rs.getString("buyer_uuid")),
                                    nonNull(rs.getString("buyer_name")),
                                    nonNull(rs.getString("material")),
                                    nonNull(rs.getString("display_name")),
                                    rs.getInt("amount"),
                                    rs.getLong("price_minor"),
                                    rs.getLong("tax_minor"),
                                    rs.getLong("net_minor"),
                                    rs.getInt("buyout") != 0,
                                    rs.getLong("settled_at_ms")));
                }
            }
            return out;
        } catch (SQLException ex) {
            throw new IOException("failed to list recent history", ex);
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        try {
            connection.close();
        } catch (SQLException ex) {
            throw new IOException("failed to close auction-house db", ex);
        }
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("auction-house db is closed");
        }
    }

    private void rollbackQuietly() {
        try (Statement st = connection.createStatement()) {
            st.execute("ROLLBACK");
        } catch (SQLException ignored) {
        }
    }

    private static Listing readListing(ResultSet rs) throws SQLException {
        UUID bidderUuid = parseNullableUuid(rs.getString("bidder_uuid"));
        UUID settlingBuyerUuid = parseNullableUuid(rs.getString("settling_buyer_uuid"));
        return new Listing(
                rs.getString("id"),
                UUID.fromString(rs.getString("seller_uuid")),
                nonNull(rs.getString("seller_name")),
                nonNull(rs.getString("item_b64")),
                nonNull(rs.getString("material")),
                nonNull(rs.getString("display_name")),
                nonNull(rs.getString("category")),
                rs.getInt("amount"),
                nonNull(rs.getString("enchant_summary")),
                nonNull(rs.getString("affix_summary")),
                rs.getInt("cursed") != 0,
                rs.getLong("start_minor"),
                rs.getLong("current_bid_minor"),
                rs.getLong("buyout_minor"),
                bidderUuid,
                rs.getString("bidder_name"),
                rs.getInt("bid_count"),
                rs.getString("net_hold_op"),
                rs.getString("tax_hold_op"),
                rs.getInt("extensions"),
                rs.getLong("created_at_ms"),
                rs.getLong("ends_at_ms"),
                nonNull(rs.getString("status")),
                rs.getLong("settled_at_ms"),
                settlingBuyerUuid,
                rs.getString("settling_buyer_name"),
                rs.getLong("settling_price_minor"),
                rs.getLong("settling_net_minor"),
                rs.getLong("settling_tax_minor"),
                rs.getString("settling_net_hold_op"),
                rs.getString("settling_tax_hold_op"),
                rs.getString("settling_reason"),
                rs.getInt("capture_done") != 0,
                rs.getInt("tax_released") != 0,
                rs.getInt("tax_done") != 0,
                rs.getInt("tax_fallback") != 0,
                rs.getInt("item_delivered") != 0,
                rs.getLong("settling_started_ms"));
    }

    private static ListingSummary readListingSummary(ResultSet rs) throws SQLException {
        return new ListingSummary(
                rs.getString("id"),
                UUID.fromString(rs.getString("seller_uuid")),
                nonNull(rs.getString("seller_name")),
                nonNull(rs.getString("material")),
                nonNull(rs.getString("display_name")),
                nonNull(rs.getString("category")),
                rs.getInt("amount"),
                nonNull(rs.getString("enchant_summary")),
                nonNull(rs.getString("affix_summary")),
                rs.getInt("cursed") != 0,
                rs.getLong("start_minor"),
                rs.getLong("current_bid_minor"),
                rs.getLong("buyout_minor"),
                rs.getString("bidder_name"),
                rs.getInt("bid_count"),
                rs.getLong("created_at_ms"),
                rs.getLong("ends_at_ms"));
    }

    private static UUID parseNullableUuid(String raw) {
        return raw == null || raw.isBlank() ? null : UUID.fromString(raw);
    }

    private static void configurePragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
    }

    private static int readUserVersion(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            if (!rs.next()) {
                throw new SQLException("missing PRAGMA user_version");
            }
            return rs.getInt(1);
        }
    }

    private static boolean integrityCheckConn(Connection conn) {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            int rows = 0;
            boolean ok = false;
            while (rs.next()) {
                rows++;
                String result = rs.getString(1);
                ok = rows == 1 && "ok".equalsIgnoreCase(result == null ? "" : result.trim());
            }
            return rows == 1 && ok;
        } catch (SQLException ex) {
            return false;
        }
    }

    private static void createSchemaV2(Connection conn) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String ddl : SCHEMA_V2_DDL) {
                    st.execute(ddl);
                }
                st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = connectionRollbackSafe(conn)) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void migrateV1ToV2(Connection conn) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                Set<String> existingCols = readTableColumns(conn, "ah_listings");
                for (Map.Entry<String, String> col : V2_SETTLING_COLUMNS.entrySet()) {
                    if (!existingCols.contains(col.getKey().toLowerCase(Locale.ROOT))) {
                        st.execute(
                                "ALTER TABLE ah_listings ADD COLUMN " + col.getKey() + " " + col.getValue());
                    }
                }
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS ah_stale_holds (
                          hold_op TEXT PRIMARY KEY,
                          idempotency_key TEXT NOT NULL,
                          created_at_ms INTEGER NOT NULL
                        )
                        """);
                st.execute(
                        """
                        CREATE TABLE IF NOT EXISTS ah_claims (
                          id INTEGER PRIMARY KEY AUTOINCREMENT,
                          owner_uuid TEXT NOT NULL,
                          item_b64 TEXT NOT NULL,
                          listing_id TEXT,
                          reason TEXT NOT NULL,
                          created_at_ms INTEGER NOT NULL
                        )
                        """);
                st.execute(
                        "CREATE INDEX IF NOT EXISTS idx_ah_listings_status_delivered ON ah_listings(status, item_delivered)");
                st.execute(
                        "CREATE INDEX IF NOT EXISTS idx_ah_history_listing_id ON ah_history(listing_id)");
                st.execute(
                        "CREATE INDEX IF NOT EXISTS idx_ah_claims_owner ON ah_claims(owner_uuid, id ASC)");
                st.execute(
                        "UPDATE ah_listings SET item_delivered = 1 WHERE status IN ('SOLD', 'EXPIRED', 'CANCELLED') AND item_delivered = 0");
                st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = connectionRollbackSafe(conn)) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static Set<String> readTableColumns(Connection conn, String tableName) throws SQLException {
        Set<String> cols = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(" + tableName + ")")) {
            while (rs.next()) {
                String name = rs.getString("name");
                if (name != null) {
                    cols.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        return cols;
    }

    private static Statement connectionRollbackSafe(Connection conn) throws SQLException {
        return conn.createStatement();
    }

    private static void closeQuietly(Connection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.close();
        } catch (SQLException ignored) {
        }
    }

    private static void deleteDbFiles(Path dbFile) {
        if (dbFile == null) {
            return;
        }
        Path abs = dbFile.toAbsolutePath();
        deleteQuietly(abs);
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-wal"));
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-shm"));
        deleteQuietly(abs.resolveSibling(abs.getFileName().toString() + "-journal"));
    }

    private static void deleteQuietly(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    private static String escapeLike(String raw) {
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static void setNullableString(PreparedStatement ps, int idx, String value) throws SQLException {
        if (value == null || value.isBlank()) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, value);
        }
    }

    private static void setNullableLong(PreparedStatement ps, int idx, long value) throws SQLException {
        if (value == 0L) {
            ps.setNull(idx, Types.INTEGER);
        } else {
            ps.setLong(idx, value);
        }
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
