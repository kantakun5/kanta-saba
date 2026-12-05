package dev.fugu.core.economy;

import dev.fugu.api.economy.AnonymousAggregateService;
import dev.fugu.api.economy.AnonymousAggregateSnapshot;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.CatalogQuote;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.ItemFlow;
import dev.fugu.api.economy.AnonymousAggregateSnapshot.ItemHolding;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Builds PII-free ledger aggregates for external proposal workers. */
public final class AnonymousAggregateCore implements AnonymousAggregateService {
    /** D-050 public basket (major-unit seed anchors for index=1.0). */
    static final List<String> BASKET_IDS =
            List.of(
                    "minecraft:bread",
                    "minecraft:oak_log",
                    "minecraft:iron_ingot",
                    "minecraft:coal",
                    "minecraft:ender_pearl");
    static final double[] BASKET_SEED = {3.0, 4.0, 10.0, 2.0, 125.0};

    private final SingleWriterSqliteEngine engine;

    public AnonymousAggregateCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine);
    }

    @Override
    public AnonymousAggregateSnapshot snapshot(String deploymentId) {
        return engine.submitAndJoin(() -> build(deploymentId == null ? "" : deploymentId));
    }

    private AnonymousAggregateSnapshot build(String deploymentId) throws Exception {
        Connection c = engine.connection();
        long now = System.currentTimeMillis() / 1000L;
        long periodStart = now - 86_400L;
        long flowStart = now - 7L * 86_400L;
        long holdingsStart = now - 30L * 86_400L;
        String periodStartIso = ItemTradeLogCore.formatUtcMillis(Instant.ofEpochSecond(periodStart));
        String flowStartIso = ItemTradeLogCore.formatUtcMillis(Instant.ofEpochSecond(flowStart));
        String holdingsStartIso = ItemTradeLogCore.formatUtcMillis(Instant.ofEpochSecond(holdingsStart));
        List<Long> balances = new ArrayList<>();
        try (PreparedStatement ps =
                        c.prepareStatement(
                                """
                                SELECT bp.balance_minor
                                FROM balance_projections bp
                                JOIN accounts a ON a.account_id = bp.account_id
                                WHERE a.account_kind = 'PLAYER'
                                  AND bp.currency_id = 'fugu_coin'
                                  AND (a.player_id IS NULL OR a.player_id NOT IN (?, ?))
                                ORDER BY bp.balance_minor ASC
                                """)) {
            ps.setString(1, CurrencyCore.SYSTEM_TREASURY_PLAYER_ID);
            ps.setString(2, CurrencyCore.SYSTEM_MARKET_ESCROW_PLAYER_ID);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    balances.add(rs.getLong(1));
                }
            }
        }
        int playerCount = balances.size();
        long totalSupply = 0;
        for (long b : balances) {
            totalSupply += b;
        }
        double gini = gini(balances);
        long p50 = percentile(balances, 0.50);
        long p90 = percentile(balances, 0.90);

        // Mint/burn from system accounts (leg_kind SUM is 0 on balanced SOURCE/SINK ops).
        long source = systemFlow(c, CurrencyCore.SYSTEM_SOURCE.value(), true, periodStartIso);
        long sink = systemFlow(c, CurrencyCore.SYSTEM_SINK.value(), false, periodStartIso);
        long transfer = periodTransferAbs(c, periodStartIso);

        List<CatalogQuote> catalog = loadCatalog(c);
        double basketIndex = basketIndex(catalog);

        Map<String, Long> holds = new LinkedHashMap<>();
        try (PreparedStatement ps =
                        c.prepareStatement(
                                """
                                SELECT reason, COALESCE(SUM(amount_minor), 0)
                                FROM holds
                                WHERE status = 'HELD'
                                GROUP BY reason
                                ORDER BY reason
                                """);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                holds.put(rs.getString(1), rs.getLong(2));
            }
        }

        Map<String, Integer> ops = new LinkedHashMap<>();
        try (PreparedStatement ps =
                        c.prepareStatement(
                                """
                                SELECT status, COUNT(*)
                                FROM operations
                                GROUP BY status
                                ORDER BY status
                                """);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                ops.put(rs.getString(1), rs.getInt(2));
            }
        }

        return new AnonymousAggregateSnapshot(
                AnonymousAggregateSnapshot.SCHEMA_VERSION,
                deploymentId,
                "fugu_coin",
                now,
                periodStart,
                now,
                playerCount,
                totalSupply,
                gini,
                p50,
                p90,
                source,
                sink,
                transfer,
                basketIndex,
                List.copyOf(catalog),
                Map.copyOf(holds),
                Map.copyOf(ops),
                List.copyOf(toItemFlows(catalog, loadFlowSums(c, flowStartIso))),
                List.copyOf(toItemHoldings(catalog, loadHoldingSums(c, holdingsStartIso))));
    }

    private static Map<String, long[]> loadFlowSums(Connection c, String flowStartIso) throws Exception {
        Map<String, long[]> byId = new HashMap<>();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT target_id, direction,
                               COALESCE(SUM(quantity), 0),
                               COALESCE(SUM(amount_minor), 0),
                               COUNT(*)
                        FROM item_trade_log
                        WHERE created_at_utc >= ?
                        GROUP BY target_id, direction
                        """)) {
            ps.setString(1, flowStartIso);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long[] acc = byId.computeIfAbsent(rs.getString(1), id -> new long[5]);
                    String direction = rs.getString(2);
                    long qty = rs.getLong(3);
                    long minor = rs.getLong(4);
                    long n = rs.getLong(5);
                    if ("buy".equals(direction)) {
                        acc[0] += qty;
                        acc[2] += minor;
                    } else if ("sell".equals(direction)) {
                        acc[1] += qty;
                        acc[3] += minor;
                    }
                    acc[4] += n;
                }
            }
        }
        return byId;
    }

    private static Map<String, long[]> loadHoldingSums(Connection c, String holdingsStartIso) throws Exception {
        Map<String, long[]> byId = new HashMap<>();
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT target_id,
                               COALESCE(SUM(CASE WHEN holder_kind = 'player' THEN quantity ELSE 0 END), 0),
                               COALESCE(SUM(CASE WHEN holder_kind = 'bag' THEN quantity ELSE 0 END), 0),
                               COALESCE(SUM(CASE WHEN holder_kind = 'container' THEN quantity ELSE 0 END), 0),
                               COUNT(DISTINCT holder_kind || ':' || holder_key)
                        FROM item_holdings
                        WHERE updated_at_utc >= ?
                        GROUP BY target_id
                        """)) {
            ps.setString(1, holdingsStartIso);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    byId.put(
                            rs.getString(1),
                            new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5)});
                }
            }
        }
        return byId;
    }

    private static List<ItemHolding> toItemHoldings(List<CatalogQuote> catalog, Map<String, long[]> sums) {
        List<ItemHolding> out = new ArrayList<>();
        for (CatalogQuote q : catalog) {
            long[] acc = sums.get(q.targetId());
            if (acc == null) {
                out.add(new ItemHolding(q.targetId(), 0L, 0L, 0L, 0L));
            } else {
                out.add(new ItemHolding(q.targetId(), acc[0], acc[1], acc[2], acc[3]));
            }
        }
        return out;
    }

    private static List<ItemFlow> toItemFlows(List<CatalogQuote> catalog, Map<String, long[]> sums) {
        List<ItemFlow> out = new ArrayList<>();
        for (CatalogQuote q : catalog) {
            long[] acc = sums.get(q.targetId());
            if (acc == null) {
                out.add(new ItemFlow(q.targetId(), 0L, 0L, 0L, 0L, 0L));
            } else {
                out.add(new ItemFlow(q.targetId(), acc[0], acc[1], acc[2], acc[3], acc[4]));
            }
        }
        return out;
    }

    /**
     * @param negate if true, system:source credits are negative so mint = -SUM(amount)
     */
    private static long systemFlow(Connection c, String accountId, boolean negate, String periodStartIso)
            throws Exception {
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT COALESCE(SUM(p.amount_minor), 0)
                        FROM postings p
                        JOIN operations o ON o.operation_id = p.operation_id
                        WHERE p.account_id = ?
                          AND p.currency_id = 'fugu_coin'
                          AND o.created_at_utc >= ?
                        """)) {
            ps.setString(1, accountId);
            ps.setString(2, periodStartIso);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long sum = rs.getLong(1);
                return negate ? -sum : sum;
            }
        }
    }

    private static long periodTransferAbs(Connection c, String periodStartIso) throws Exception {
        try (PreparedStatement ps =
                c.prepareStatement(
                        """
                        SELECT COALESCE(SUM(ABS(p.amount_minor)), 0)
                        FROM postings p
                        JOIN operations o ON o.operation_id = p.operation_id
                        WHERE p.leg_kind = 'TRANSFER'
                          AND p.amount_minor > 0
                          AND p.currency_id = 'fugu_coin'
                          AND p.account_id NOT LIKE 'escrow:%'
                          AND o.status = 'COMMITTED'
                          AND o.created_at_utc >= ?
                        """)) {
            ps.setString(1, periodStartIso);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
    }

    private static List<CatalogQuote> loadCatalog(Connection c) throws Exception {
        List<CatalogQuote> out = new ArrayList<>();
        try (PreparedStatement ps =
                        c.prepareStatement(
                                """
                                SELECT target_id, price, version
                                FROM price_oracle_catalog
                                ORDER BY target_id
                                """);
                ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(new CatalogQuote(rs.getString(1), rs.getDouble(2), rs.getLong(3)));
            }
        }
        return out;
    }

    static double basketIndex(List<CatalogQuote> catalog) {
        if (catalog == null || catalog.isEmpty()) {
            return 1.0;
        }
        Map<String, Double> byId = new LinkedHashMap<>();
        for (CatalogQuote q : catalog) {
            byId.put(q.targetId(), q.price());
        }
        double live = 0;
        double seed = 0;
        for (int i = 0; i < BASKET_IDS.size(); i++) {
            Double p = byId.get(BASKET_IDS.get(i));
            if (p == null || !Double.isFinite(p) || p <= 0) {
                continue;
            }
            live += p;
            seed += BASKET_SEED[i];
        }
        if (seed <= 0 || live <= 0) {
            return 1.0;
        }
        return Math.round((live / seed) * 10000.0) / 10000.0;
    }

    static double gini(List<Long> sortedAsc) {
        int n = sortedAsc.size();
        if (n == 0) {
            return 0.0;
        }
        long sum = 0;
        for (long v : sortedAsc) {
            sum += Math.max(0L, v);
        }
        if (sum <= 0) {
            return 0.0;
        }
        double weighted = 0;
        for (int i = 0; i < n; i++) {
            weighted += (i + 1) * (double) Math.max(0L, sortedAsc.get(i));
        }
        return (2.0 * weighted) / (n * (double) sum) - (n + 1.0) / n;
    }

    static long percentile(List<Long> sortedAsc, double p) {
        if (sortedAsc.isEmpty()) {
            return 0L;
        }
        int idx = (int) Math.min(sortedAsc.size() - 1, Math.floor(p * (sortedAsc.size() - 1)));
        return sortedAsc.get(Math.max(0, idx));
    }
}
