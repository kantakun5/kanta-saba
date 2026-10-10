package dev.fugu.core.economy;

import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** SQLite-backed Price Oracle catalog. */
public final class PriceOracleCore implements PriceOracleService {
    /** Same band as ProposalSchemaValidator (D-047). */
    public static final double MAX_DELTA = 0.03;
    /** D-047: same target cannot re-apply within 24h after a real apply (version>=1). */
    public static final long COOLDOWN_SEC = 86_400L;
    /** Early-game: until 2026-08-12 02:00 JST, allow re-apply every 15 minutes. */
    public static final Instant BOOTSTRAP_UNTIL = Instant.parse("2026-08-11T17:00:00Z");
    public static final long BOOTSTRAP_COOLDOWN_SEC = 900L;

    private final SingleWriterSqliteEngine engine;

    /** Active apply ±% cap (∞ during bootstrap, else 3%). */
    public static double effectiveMaxDelta() {
        return Instant.now().isBefore(BOOTSTRAP_UNTIL) ? Double.POSITIVE_INFINITY : MAX_DELTA;
    }

    /** Active apply cooldown (15m during bootstrap, else 24h). */
    public static long effectiveCooldownSec() {
        return Instant.now().isBefore(BOOTSTRAP_UNTIL) ? BOOTSTRAP_COOLDOWN_SEC : COOLDOWN_SEC;
    }

    public PriceOracleCore(SingleWriterSqliteEngine engine) {
        this.engine = Objects.requireNonNull(engine);
    }

    /** Idempotent basket seed (DEF-050 / D-047). version=0 so cooldown does not block first apply. */
    public int ensureSeedCatalog() {
        return engine.submitAndJoin(this::ensureSeedCatalogLocked);
    }

    private int ensureSeedCatalogLocked() throws Exception {
        Connection c = engine.connection();
        long now = System.currentTimeMillis() / 1000L;
        int inserted = 0;
        // Existing anchors kept (tests + heuristic). Basket D-050 includes ender_pearl.
        inserted += seedOne(c, "minecraft:diamond", 100.0, now);
        inserted += seedOne(c, "minecraft:iron_ingot", 10.0, now);
        inserted += seedOne(c, "minecraft:gold_ingot", 25.0, now);
        inserted += seedOne(c, "minecraft:copper_ingot", 3.0, now);
        inserted += seedOne(c, "minecraft:coal", 2.0, now);
        inserted += seedOne(c, "minecraft:charcoal", 2.0, now);
        inserted += seedOne(c, "minecraft:redstone", 3.0, now);
        inserted += seedOne(c, "minecraft:lapis_lazuli", 4.0, now);
        inserted += seedOne(c, "minecraft:emerald", 80.0, now);
        inserted += seedOne(c, "minecraft:nether_quartz", 6.0, now);
        inserted += seedOne(c, "minecraft:netherite_scrap", 400.0, now);
        inserted += seedOne(c, "minecraft:oak_log", 4.0, now);
        inserted += seedOne(c, "minecraft:spruce_log", 4.0, now);
        inserted += seedOne(c, "minecraft:oak_planks", 1.0, now);
        inserted += seedOne(c, "minecraft:cobblestone", 0.5, now);
        inserted += seedOne(c, "minecraft:stone", 0.8, now);
        inserted += seedOne(c, "minecraft:dirt", 0.2, now);
        inserted += seedOne(c, "minecraft:sand", 0.4, now);
        inserted += seedOne(c, "minecraft:gravel", 0.4, now);
        inserted += seedOne(c, "minecraft:glass", 1.2, now);
        inserted += seedOne(c, "minecraft:netherrack", 0.3, now);
        inserted += seedOne(c, "minecraft:end_stone", 2.0, now);
        inserted += seedOne(c, "minecraft:bread", 3.0, now);
        inserted += seedOne(c, "minecraft:wheat", 1.5, now);
        inserted += seedOne(c, "minecraft:carrot", 1.2, now);
        inserted += seedOne(c, "minecraft:potato", 1.2, now);
        inserted += seedOne(c, "minecraft:sugar_cane", 1.5, now);
        inserted += seedOne(c, "minecraft:pumpkin", 5.0, now);
        inserted += seedOne(c, "minecraft:melon_slice", 0.8, now);
        inserted += seedOne(c, "minecraft:beef", 4.0, now);
        inserted += seedOne(c, "minecraft:porkchop", 4.0, now);
        inserted += seedOne(c, "minecraft:chicken", 3.0, now);
        inserted += seedOne(c, "minecraft:string", 2.5, now);
        inserted += seedOne(c, "minecraft:leather", 6.0, now);
        inserted += seedOne(c, "minecraft:bone", 2.0, now);
        inserted += seedOne(c, "minecraft:gunpowder", 8.0, now);
        inserted += seedOne(c, "minecraft:rotten_flesh", 0.8, now);
        inserted += seedOne(c, "minecraft:ender_pearl", 50.0, now);
        inserted += seedOne(c, "minecraft:blaze_rod", 40.0, now);
        inserted += seedOne(c, "minecraft:slime_ball", 12.0, now);
        inserted += seedOne(c, "minecraft:feather", 1.0, now);
        inserted += seedOne(c, "minecraft:spider_eye", 3.0, now);
        return inserted;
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
        return engine.submitAndJoin(this::listQuotesLocked);
    }

    @Override
    public Optional<Quote> getQuote(String targetId) {
        if (targetId == null || targetId.isBlank()) {
            return Optional.empty();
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
        return engine.submitAndJoin(() -> applyLocked(request));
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
        String actor = request.actorNote() == null ? "bridge" : request.actorNote();
        StringBuilder detail = new StringBuilder();
        long maxVersion = 0;
        for (PriceChange ch : request.changes()) {
            if (ch.targetId() == null || ch.targetId().isBlank()) {
                return ApplyResult.fail("BAD_TARGET", "blank targetId");
            }
            if (!Double.isFinite(ch.from())
                    || !Double.isFinite(ch.to())
                    || ch.from() <= 0
                    || ch.to() <= 0) {
                return ApplyResult.fail("BAD_NUM", ch.targetId());
            }
            double delta = Math.abs(ch.to() - ch.from()) / ch.from();
            double maxDelta = effectiveMaxDelta();
            if (Double.isFinite(maxDelta) && delta > maxDelta + 1e-9) {
                return ApplyResult.fail(
                        "GUARDRAIL", ch.targetId() + " delta=" + delta + " > " + maxDelta);
            }
            Optional<Quote> existing = getQuoteLocked(ch.targetId());
            if (existing.isPresent()) {
                Quote liveQ = existing.get();
                long cooldownSec = effectiveCooldownSec();
                if (liveQ.version() >= 1
                        && now - liveQ.updatedEpochSec() < cooldownSec) {
                    return ApplyResult.fail(
                            "COOLDOWN",
                            ch.targetId()
                                    + " waitSec="
                                    + (cooldownSec - (now - liveQ.updatedEpochSec())));
                }
                double live = liveQ.price();
                double vsFromLive = Math.abs(ch.from() - live) / live;
                if (Double.isFinite(maxDelta) && vsFromLive > maxDelta + 1e-9) {
                    return ApplyResult.fail(
                            "STALE",
                            ch.targetId() + " live=" + live + " proposalFrom=" + ch.from());
                }
                double vsLive = Math.abs(ch.to() - live) / live;
                if (Double.isFinite(maxDelta) && vsLive > maxDelta + 1e-9) {
                    return ApplyResult.fail("GUARDRAIL_LIVE", ch.targetId() + " vsLive=" + vsLive);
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
            log.setString(5, "{\"changes\":\"" + detail.toString().replace("\"", "'") + "\"}");
            log.executeUpdate();
        }
        return ApplyResult.ok(maxVersion, detail.toString());
    }
}
