package dev.fugu.core.economy;

import dev.fugu.api.economy.CashTopService;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

/** Read-only player cash ranking. Runs on the SQLite writer thread and does not block the caller. */
public final class CashTopCore implements CashTopService {
    private static final Pattern CURRENCY = Pattern.compile("[A-Za-z0-9_]{1,64}");
    private static final Comparator<Row> RICHEST_FIRST =
            (left, right) -> {
                int byBalance = Long.compare(right.balanceMinor(), left.balanceMinor());
                if (byBalance != 0) {
                    return byBalance;
                }
                return left.playerId().compareTo(right.playerId());
            };

    private final SingleWriterSqliteEngine engine;

    public CashTopCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    @Override
    public CompletableFuture<List<Row>> list(String currencyId, Set<String> excludePlayerIds) {
        if (currencyId == null || !CURRENCY.matcher(currencyId).matches()) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("currencyId"));
        }
        Set<String> exclude = copyExclude(excludePlayerIds);
        return engine.submit(() -> query(currencyId, exclude));
    }

    static Set<String> copyExclude(Set<String> excludePlayerIds) {
        Set<String> copy = new HashSet<>();
        copy.add(CurrencyCore.SYSTEM_TREASURY_PLAYER_ID);
        copy.add(CurrencyCore.SYSTEM_MARKET_ESCROW_PLAYER_ID);
        if (excludePlayerIds != null) {
            for (String id : excludePlayerIds) {
                if (id != null && !id.isBlank()) {
                    copy.add(id);
                }
            }
        }
        return Set.copyOf(copy);
    }

    static void guardPopulation(int size) {
        if (size > MAX_POPULATION) {
            throw new IllegalStateException("cash top population " + size);
        }
    }

    private List<Row> query(String currencyId, Set<String> exclude) throws SQLException {
        Map<String, Long> byPlayer = new HashMap<>();
        try (PreparedStatement ps =
                engine.connection()
                        .prepareStatement(
                                """
                                SELECT a.player_id, bp.balance_minor
                                FROM balance_projections bp
                                JOIN accounts a ON a.account_id = bp.account_id
                                WHERE bp.currency_id = ?
                                  AND a.account_kind = 'PLAYER'
                                  AND a.player_id IS NOT NULL
                                  AND a.player_id != ''
                                  AND a.account_id NOT LIKE 'system:%'
                                  AND a.player_id NOT IN (?, ?)
                                """)) {
            ps.setString(1, currencyId);
            ps.setString(2, CurrencyCore.SYSTEM_TREASURY_PLAYER_ID);
            ps.setString(3, CurrencyCore.SYSTEM_MARKET_ESCROW_PLAYER_ID);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String playerId = rs.getString(1);
                    if (playerId == null || exclude.contains(playerId)) {
                        continue;
                    }
                    byPlayer.merge(playerId, rs.getLong(2), Math::max);
                }
            }
        }
        guardPopulation(byPlayer.size());
        List<Row> rows = new ArrayList<>(byPlayer.size());
        for (Map.Entry<String, Long> entry : byPlayer.entrySet()) {
            rows.add(new Row(entry.getKey(), entry.getValue()));
        }
        rows.sort(RICHEST_FIRST);
        return List.copyOf(rows);
    }
}
