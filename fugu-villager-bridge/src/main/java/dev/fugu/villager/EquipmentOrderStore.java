package dev.fugu.villager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Durable equipment order ledger (B-238 design §4.1): {@code plugins/FuguVillagerBridge/
 * equipment-orders.db} in WAL + {@code synchronous=FULL} mode.
 *
 * <p>Owns the single-use quote table (with the {@code reserved_order_id} minted at Phase A so a
 * training dummy's {@code dummy_origin_id = "order:"+orderId} is invariant between quote and
 * order), the Phase A–E order state machine rows, face-to-face NPC encounter audit rows
 * ({@code CORE_UNKNOWN} with a {@code NULL} outcome is never overwritten by inference), the
 * authoritative NPC registry, and the durable trader-sell orders whose saved-dat proof gates
 * payment.
 */
public final class EquipmentOrderStore implements AutoCloseable {

    /** Order states of design §4.2 (Phase A–E). */
    public static final Set<String> ORDER_STATES =
            Set.of(
                    "SUBMITTING_PREFLIGHT",
                    "CORE_IN_FLIGHT",
                    "RECONCILING",
                    "COMPLETED",
                    "REJECTED_FENCED",
                    "MANUAL_REVIEW");

    /** States Phase E startup recovery may claim. {@code MANUAL_REVIEW} is deliberately absent. */
    public static final List<String> RECOVERABLE_ORDER_STATES =
            List.of("SUBMITTING_PREFLIGHT", "CORE_IN_FLIGHT", "RECONCILING");

    /** States that block a fresh order for the same player+SKU+option (design §4.2 Phase B). */
    public static final List<String> IN_FLIGHT_ORDER_STATES =
            List.of("SUBMITTING_PREFLIGHT", "CORE_IN_FLIGHT", "RECONCILING", "MANUAL_REVIEW");

    /** Trader-sell order states (design §7.2). */
    public static final Set<String> SELL_ORDER_STATES =
            Set.of("PREPARING", "REMOVED_SAVED_PROVEN", "PAID_COMPLETED", "ABORTED_FENCED", "MANUAL_REVIEW");

    private static final String DDL =
            """
            CREATE TABLE IF NOT EXISTS equipment_quotes (
              quote_id TEXT PRIMARY KEY,
              player_uuid TEXT NOT NULL,
              connection_epoch INTEGER NOT NULL,
              trader_id TEXT NOT NULL,
              provider_id TEXT NOT NULL,
              provider_reg_epoch INTEGER NOT NULL,
              catalog_generation INTEGER NOT NULL,
              view_epoch INTEGER NOT NULL,
              sku_key TEXT NOT NULL,
              option_arg TEXT NOT NULL DEFAULT '',
              unit_price_minor INTEGER NOT NULL CHECK(unit_price_minor BETWEEN 1 AND 1000000000),
              bundle_amount INTEGER NOT NULL CHECK(bundle_amount = 1),
              quantity INTEGER NOT NULL CHECK(quantity = 1),
              total_price_minor INTEGER NOT NULL CHECK(total_price_minor = unit_price_minor),
              reserved_order_id TEXT NOT NULL UNIQUE,
              canonical_payload_json TEXT NOT NULL,
              payload_sha256 TEXT NOT NULL,
              server_data_version INTEGER NOT NULL,
              created_at_ms INTEGER NOT NULL,
              expires_at_ms INTEGER NOT NULL,
              revoked INTEGER NOT NULL DEFAULT 0 CHECK(revoked IN (0, 1)),
              consumed_at_ms INTEGER
            );
            CREATE TABLE IF NOT EXISTS equipment_orders (
              order_id TEXT PRIMARY KEY,
              quote_id TEXT NOT NULL UNIQUE REFERENCES equipment_quotes(quote_id),
              client_request_id TEXT NOT NULL,
              player_uuid TEXT NOT NULL,
              trader_id TEXT NOT NULL,
              provider_id TEXT NOT NULL,
              provider_reg_epoch INTEGER NOT NULL,
              catalog_generation INTEGER NOT NULL,
              view_epoch INTEGER NOT NULL,
              sku_key TEXT NOT NULL,
              option_arg TEXT NOT NULL DEFAULT '',
              quantity INTEGER NOT NULL CHECK(quantity = 1),
              bundle_amount INTEGER NOT NULL CHECK(bundle_amount = 1),
              total_price_minor INTEGER NOT NULL CHECK(total_price_minor BETWEEN 1 AND 1000000000),
              core_idempotency_key TEXT NOT NULL UNIQUE,
              canonical_payload_json TEXT NOT NULL,
              payload_sha256 TEXT NOT NULL,
              expected_core_payload_hash TEXT NOT NULL,
              expected_core_abort_hash TEXT NOT NULL,
              state TEXT NOT NULL CHECK(state IN (
                'SUBMITTING_PREFLIGHT','CORE_IN_FLIGHT','RECONCILING',
                'COMPLETED','REJECTED_FENCED','MANUAL_REVIEW'
              )),
              owner_epoch INTEGER NOT NULL,
              core_operation_id TEXT,
              entitlement_id TEXT,
              reason_code TEXT,
              created_at_ms INTEGER NOT NULL,
              updated_at_ms INTEGER NOT NULL
            );
            CREATE UNIQUE INDEX IF NOT EXISTS uq_equipment_orders_player_req
              ON equipment_orders(player_uuid, client_request_id);
            CREATE UNIQUE INDEX IF NOT EXISTS uq_equipment_orders_inflight_player_sku
              ON equipment_orders(player_uuid, sku_key, option_arg)
              WHERE state IN ('SUBMITTING_PREFLIGHT','CORE_IN_FLIGHT','RECONCILING','MANUAL_REVIEW');
            CREATE TABLE IF NOT EXISTS trader_npc_registry (
              trader_id TEXT PRIMARY KEY,
              npc_entity_uuid TEXT NOT NULL UNIQUE,
              world_name TEXT NOT NULL,
              x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL,
              reg_gen INTEGER NOT NULL,
              active INTEGER NOT NULL DEFAULT 1 CHECK(active IN (0, 1)),
              bound_by TEXT NOT NULL,
              bound_at_ms INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS trader_npc_revoked_uuids (
              npc_entity_uuid TEXT PRIMARY KEY,
              trader_id TEXT NOT NULL,
              revoked_by TEXT NOT NULL,
              revoked_at_ms INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS trader_registry_migrations (
              migration_id TEXT PRIMARY KEY,
              actor TEXT NOT NULL,
              executed_at_ms INTEGER NOT NULL,
              bound_summary_json TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS trader_npc_encounters (
              encounter_id TEXT PRIMARY KEY,
              player_uuid TEXT NOT NULL,
              trader_id TEXT NOT NULL,
              npc_entity_uuid TEXT NOT NULL,
              npc_reg_gen INTEGER NOT NULL,
              connection_epoch INTEGER NOT NULL,
              request_fingerprint_sha256 TEXT NOT NULL,
              world_name TEXT NOT NULL,
              x REAL NOT NULL, y REAL NOT NULL, z REAL NOT NULL,
              audit_state TEXT NOT NULL CHECK(audit_state IN ('CORE_PENDING','COMPLETED','CORE_UNKNOWN')),
              unlock_outcome TEXT CHECK(unlock_outcome IN ('NEWLY_UNLOCKED','ALREADY_UNLOCKED','REJECTED_STALE_PRECONDITION')),
              encountered_at_ms INTEGER NOT NULL,
              updated_at_ms INTEGER NOT NULL
            );
            CREATE TABLE IF NOT EXISTS trader_sell_orders (
              sell_op_id TEXT PRIMARY KEY,
              player_uuid TEXT NOT NULL,
              trader_id TEXT NOT NULL,
              amount_minor INTEGER NOT NULL CHECK(amount_minor > 0),
              currency_id TEXT NOT NULL,
              before_save_gen INTEGER NOT NULL,
              expected_save_gen INTEGER NOT NULL,
              slot_fingerprints_json TEXT NOT NULL,
              removed_items_base64_json TEXT NOT NULL,
              saved_dat_sha256 TEXT,
              state TEXT NOT NULL CHECK(state IN ('PREPARING','REMOVED_SAVED_PROVEN','PAID_COMPLETED','ABORTED_FENCED','MANUAL_REVIEW')),
              created_at_ms INTEGER NOT NULL,
              updated_at_ms INTEGER NOT NULL,
              CHECK(state != 'REMOVED_SAVED_PROVEN' OR (saved_dat_sha256 IS NOT NULL AND length(saved_dat_sha256) = 64))
            );
            CREATE TABLE IF NOT EXISTS trader_admin_unlock_audit (
              audit_id TEXT PRIMARY KEY,
              player_uuid TEXT NOT NULL,
              trader_id TEXT NOT NULL,
              actor_type TEXT NOT NULL,
              actor_uuid TEXT,
              actor_name TEXT NOT NULL,
              granted_permission TEXT NOT NULL,
              reason TEXT NOT NULL,
              core_result TEXT NOT NULL,
              created_at_ms INTEGER NOT NULL
            );
            """;

    private final Path dbFile;
    private final Object lock = new Object();

    public EquipmentOrderStore(Path dbFile) {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile");
        try {
            Path parent = dbFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException("cannot create equipment-orders.db directory", ex);
        }
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException("sqlite-jdbc driver unavailable for equipment-orders.db", ex);
        }
        synchronized (lock) {
            try (Connection conn = open();
                    Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=FULL");
                for (String sql : DDL.split(";")) {
                    String trimmed = sql.trim();
                    if (!trimmed.isEmpty()) {
                        st.execute(trimmed);
                    }
                }
                // Gate-3 P1-5: quotes must persist the verifier-minted HMAC item seal so Phase C/D
                // replays the exact VerifiedItemPayload to Core (never a reconstructed one).
                boolean hasItemSeal = false;
                try (ResultSet cols = st.executeQuery("PRAGMA table_info(equipment_quotes)")) {
                    while (cols.next()) {
                        if ("item_seal".equals(cols.getString("name"))) {
                            hasItemSeal = true;
                        }
                    }
                }
                if (!hasItemSeal) {
                    st.execute("ALTER TABLE equipment_quotes ADD COLUMN item_seal TEXT");
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment-orders.db schema init failed: " + dbFile, ex);
            }
        }
    }

    @Override
    public void close() {
        // Connections are opened per operation; nothing persistent to release.
    }

    public Path dbFile() {
        return dbFile;
    }

    // -------------------------------------------------------------------------------------------------
    // Quotes
    // -------------------------------------------------------------------------------------------------

    public record QuoteRow(
            String quoteId,
            String playerUuid,
            long connectionEpoch,
            String traderId,
            String providerId,
            long providerRegEpoch,
            long catalogGeneration,
            long viewEpoch,
            String skuKey,
            String optionArg,
            long unitPriceMinor,
            int bundleAmount,
            int quantity,
            long totalPriceMinor,
            String reservedOrderId,
            String canonicalPayloadJson,
            String payloadSha256,
            int serverDataVersion,
            long createdAtMs,
            long expiresAtMs,
            boolean revoked,
            Long consumedAtMsOrNull,
            String itemSealOrNull) {

        public boolean isExpiredAt(long nowMs) {
            return nowMs >= expiresAtMs;
        }

        public boolean isUsableAt(long nowMs) {
            return !revoked && consumedAtMsOrNull == null && !isExpiredAt(nowMs);
        }
    }

    public void insertQuote(QuoteRow row) {
        Objects.requireNonNull(row, "row");
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    INSERT INTO equipment_quotes(quote_id,player_uuid,connection_epoch,trader_id,
                                      provider_id,provider_reg_epoch,catalog_generation,view_epoch,sku_key,option_arg,
                                      unit_price_minor,bundle_amount,quantity,total_price_minor,reserved_order_id,
                                      canonical_payload_json,payload_sha256,server_data_version,created_at_ms,
                                      expires_at_ms,revoked,consumed_at_ms,item_seal)
                                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                                    """)) {
                bindQuote(ps, row);
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment quote insert failed quote=" + row.quoteId(), ex);
            }
        }
    }

    public Optional<QuoteRow> findQuote(String quoteId) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement("SELECT * FROM equipment_quotes WHERE quote_id=?")) {
                ps.setString(1, quoteId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapQuote(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment quote lookup failed quote=" + quoteId, ex);
            }
        }
    }

    /** Durable half of provider invalidation: revokes every unconsumed quote of one provider. */
    public int revokeUnconsumedQuotes(String providerId, long nowMs) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    "UPDATE equipment_quotes SET revoked=1 WHERE provider_id=? AND consumed_at_ms IS NULL AND revoked=0")) {
                ps.setString(1, providerId);
                return ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment quote revoke failed provider=" + providerId, ex);
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Orders
    // -------------------------------------------------------------------------------------------------

    public record OrderRow(
            String orderId,
            String quoteId,
            String clientRequestId,
            String playerUuid,
            String traderId,
            String providerId,
            long providerRegEpoch,
            long catalogGeneration,
            long viewEpoch,
            String skuKey,
            String optionArg,
            int quantity,
            int bundleAmount,
            long totalPriceMinor,
            String coreIdempotencyKey,
            String canonicalPayloadJson,
            String payloadSha256,
            String expectedCorePayloadHash,
            String expectedCoreAbortHash,
            String state,
            long ownerEpoch,
            String coreOperationIdOrNull,
            String entitlementIdOrNull,
            String reasonCodeOrNull,
            long createdAtMs,
            long updatedAtMs) {

        public boolean isTerminal() {
            return "COMPLETED".equals(state) || "REJECTED_FENCED".equals(state);
        }
    }

    public void insertOrder(OrderRow row) {
        Objects.requireNonNull(row, "row");
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps = conn.prepareStatement(orderInsertSql())) {
                bindOrder(ps, row);
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment order insert failed order=" + row.orderId(), ex);
            }
        }
    }

    /**
     * Phase B atomicity unit (design §4.2-2): quote consumption and order creation commit in one
     * {@code BEGIN IMMEDIATE} transaction or not at all.
     */
    public void insertOrderWithQuoteConsumption(OrderRow row, long consumedAtMs) {
        Objects.requireNonNull(row, "row");
        synchronized (lock) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try {
                    try (PreparedStatement ps =
                            conn.prepareStatement(
                                    "UPDATE equipment_quotes SET consumed_at_ms=? WHERE quote_id=? AND consumed_at_ms IS NULL")) {
                        ps.setLong(1, consumedAtMs);
                        ps.setString(2, row.quoteId());
                        if (ps.executeUpdate() != 1) {
                            conn.rollback();
                            throw new IllegalStateException(
                                    "quote already consumed or missing: " + row.quoteId());
                        }
                    }
                    try (PreparedStatement ps = conn.prepareStatement(orderInsertSql())) {
                        bindOrder(ps, row);
                        ps.executeUpdate();
                    }
                    conn.commit();
                } catch (SQLException ex) {
                    conn.rollback();
                    throw ex;
                } finally {
                    conn.setAutoCommit(true);
                }
            } catch (SQLException ex) {
                throw new IllegalStateException(
                        "equipment order+quote-consume tx failed order=" + row.orderId(), ex);
            }
        }
    }

    public Optional<OrderRow> findOrderById(String orderId) {
        return queryOrder("SELECT * FROM equipment_orders WHERE order_id=?", orderId);
    }

    public Optional<OrderRow> findOrderByQuoteId(String quoteId) {
        return queryOrder("SELECT * FROM equipment_orders WHERE quote_id=?", quoteId);
    }

    public Optional<OrderRow> findOrderByPlayerAndClientRequest(String playerUuid, String clientRequestId) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT * FROM equipment_orders WHERE player_uuid=? AND client_request_id=?")) {
                ps.setString(1, playerUuid);
                ps.setString(2, clientRequestId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapOrder(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment order lookup failed", ex);
            }
        }
    }

    /** Non-terminal order (including {@code MANUAL_REVIEW}) blocking this player+SKU+option. */
    public Optional<OrderRow> findInFlightOrder(String playerUuid, String skuKey, String optionArg) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    SELECT * FROM equipment_orders
                                    WHERE player_uuid=? AND sku_key=? AND option_arg=?
                                      AND state IN ('SUBMITTING_PREFLIGHT','CORE_IN_FLIGHT','RECONCILING','MANUAL_REVIEW')
                                    ORDER BY created_at_ms DESC LIMIT 1
                                    """)) {
                ps.setString(1, playerUuid);
                ps.setString(2, skuKey);
                ps.setString(3, optionArg == null ? "" : optionArg);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapOrder(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("in-flight equipment order lookup failed", ex);
            }
        }
    }

    public List<OrderRow> listOrdersByStates(Collection<String> states) {
        if (states == null || states.isEmpty()) {
            return List.of();
        }
        String placeholders = String.join(",", states.stream().map(s -> "?").toList());
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT * FROM equipment_orders WHERE state IN (" + placeholders + ") ORDER BY created_at_ms")) {
                int i = 1;
                for (String state : states) {
                    ps.setString(i++, state);
                }
                List<OrderRow> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapOrder(rs));
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment order state listing failed", ex);
            }
        }
    }

    /**
     * Design §2.1 source 4: {@code "order:<orderId>"} origin keys of every non-terminal dummy
     * order ({@code MANUAL_REVIEW} included — it is not terminal).
     */
    public Set<String> listInFlightDummyOrderOriginKeys(String playerUuid, String dummySkuKey) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    SELECT order_id FROM equipment_orders
                                    WHERE player_uuid=? AND sku_key=? AND state NOT IN ('COMPLETED','REJECTED_FENCED')
                                    """)) {
                ps.setString(1, playerUuid);
                ps.setString(2, dummySkuKey);
                Set<String> out = new LinkedHashSet<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add("order:" + rs.getString(1));
                    }
                }
                return Set.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("in-flight dummy order listing failed", ex);
            }
        }
    }

    /**
     * Owner- and state-guarded state transition (design §4.2 Phase D/E): the CAS {@code WHERE}
     * clause requires both an expected state <em>and</em> {@code owner_epoch =
     * expectedOwnerEpoch}. Ownership is retained by the transition, so the expected epoch is
     * also written back. Returns {@code false} when the row moved on (lost the CAS — wrong
     * owner or state) so callers never overwrite another owner's or a quarantined row. All
     * production callers pass their own coordinator epoch, which matches the row epoch after
     * insert (Phase A) and after a Phase E recovery claim rebinds ownership to the claimer.
     */
    public boolean transitionOrderState(
            String orderId,
            long expectedOwnerEpoch,
            Collection<String> expectedStates,
            String newState,
            String coreOperationIdOrNull,
            String entitlementIdOrNull,
            String reasonCodeOrNull,
            long updatedAtMs) {
        if (expectedStates == null || expectedStates.isEmpty()) {
            return false;
        }
        String placeholders = String.join(",", expectedStates.stream().map(s -> "?").toList());
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    UPDATE equipment_orders
                                    SET state=?, owner_epoch=?, core_operation_id=COALESCE(?, core_operation_id),
                                        entitlement_id=COALESCE(?, entitlement_id), reason_code=?, updated_at_ms=?
                                    WHERE order_id=? AND owner_epoch=? AND state IN (""" + placeholders + ")")) {
                int i = 1;
                ps.setString(i++, newState);
                ps.setLong(i++, expectedOwnerEpoch);
                ps.setString(i++, coreOperationIdOrNull);
                ps.setString(i++, entitlementIdOrNull);
                ps.setString(i++, reasonCodeOrNull);
                ps.setLong(i++, updatedAtMs);
                ps.setString(i++, orderId);
                ps.setLong(i++, expectedOwnerEpoch);
                for (String expected : expectedStates) {
                    ps.setString(i++, expected);
                }
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment order transition failed order=" + orderId, ex);
            }
        }
    }

    /** Phase E claim: only the recoverable states can be taken over; MANUAL_REVIEW never matches. */
    public boolean claimOrderForRecovery(String orderId, long oldOwnerEpoch, long newOwnerEpoch, long updatedAtMs) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    UPDATE equipment_orders SET state='RECONCILING', owner_epoch=?, updated_at_ms=?
                                    WHERE order_id=? AND owner_epoch=?
                                      AND state IN ('SUBMITTING_PREFLIGHT','CORE_IN_FLIGHT','RECONCILING')
                                    """)) {
                ps.setLong(1, newOwnerEpoch);
                ps.setLong(2, updatedAtMs);
                ps.setString(3, orderId);
                ps.setLong(4, oldOwnerEpoch);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment order recovery claim failed order=" + orderId, ex);
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // NPC encounters
    // -------------------------------------------------------------------------------------------------

    public record EncounterRow(
            String encounterId,
            String playerUuid,
            String traderId,
            String npcEntityUuid,
            long npcRegGen,
            long connectionEpoch,
            String requestFingerprintSha256,
            String worldName,
            double x,
            double y,
            double z,
            String auditState,
            String unlockOutcomeOrNull,
            long encounteredAtMs,
            long updatedAtMs) {}

    public void insertEncounter(EncounterRow row) {
        Objects.requireNonNull(row, "row");
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    INSERT INTO trader_npc_encounters(encounter_id,player_uuid,trader_id,npc_entity_uuid,
                                      npc_reg_gen,connection_epoch,request_fingerprint_sha256,world_name,x,y,z,
                                      audit_state,unlock_outcome,encountered_at_ms,updated_at_ms)
                                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                                    """)) {
                ps.setString(1, row.encounterId());
                ps.setString(2, row.playerUuid());
                ps.setString(3, row.traderId());
                ps.setString(4, row.npcEntityUuid());
                ps.setLong(5, row.npcRegGen());
                ps.setLong(6, row.connectionEpoch());
                ps.setString(7, row.requestFingerprintSha256());
                ps.setString(8, row.worldName());
                ps.setDouble(9, row.x());
                ps.setDouble(10, row.y());
                ps.setDouble(11, row.z());
                ps.setString(12, row.auditState());
                ps.setString(13, row.unlockOutcomeOrNull());
                ps.setLong(14, row.encounteredAtMs());
                ps.setLong(15, row.updatedAtMs());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("npc encounter insert failed id=" + row.encounterId(), ex);
            }
        }
    }

    public Optional<EncounterRow> findEncounter(String encounterId) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement("SELECT * FROM trader_npc_encounters WHERE encounter_id=?")) {
                ps.setString(1, encounterId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapEncounter(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("npc encounter lookup failed id=" + encounterId, ex);
            }
        }
    }

    /**
     * Records the durable Core outcome. A completed row is never rewritten; an unknown row keeps
     * {@code unlock_outcome = NULL} until the V15 Core result is actually read back.
     */
    public boolean updateEncounterOutcome(String encounterId, String auditState, String unlockOutcomeOrNull, long updatedAtMs) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    UPDATE trader_npc_encounters SET audit_state=?, unlock_outcome=?, updated_at_ms=?
                                    WHERE encounter_id=? AND audit_state IN ('CORE_PENDING','CORE_UNKNOWN')
                                    """)) {
                ps.setString(1, auditState);
                ps.setString(2, unlockOutcomeOrNull);
                ps.setLong(3, updatedAtMs);
                ps.setString(4, encounterId);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("npc encounter update failed id=" + encounterId, ex);
            }
        }
    }

    public List<EncounterRow> listEncountersByAuditState(String auditState) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    "SELECT * FROM trader_npc_encounters WHERE audit_state=? ORDER BY encountered_at_ms")) {
                ps.setString(1, auditState);
                List<EncounterRow> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapEncounter(rs));
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("npc encounter listing failed state=" + auditState, ex);
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Trader sell orders
    // -------------------------------------------------------------------------------------------------

    public record SellOrderRow(
            String sellOpId,
            String playerUuid,
            String traderId,
            long amountMinor,
            String currencyId,
            long beforeSaveGen,
            long expectedSaveGen,
            String slotFingerprintsJson,
            String removedItemsBase64Json,
            String savedDatSha256OrNull,
            String state,
            long createdAtMs,
            long updatedAtMs) {}

    public void insertSellOrder(SellOrderRow row) {
        Objects.requireNonNull(row, "row");
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    INSERT INTO trader_sell_orders(sell_op_id,player_uuid,trader_id,amount_minor,
                                      currency_id,before_save_gen,expected_save_gen,slot_fingerprints_json,
                                      removed_items_base64_json,saved_dat_sha256,state,created_at_ms,updated_at_ms)
                                    VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)
                                    """)) {
                ps.setString(1, row.sellOpId());
                ps.setString(2, row.playerUuid());
                ps.setString(3, row.traderId());
                ps.setLong(4, row.amountMinor());
                ps.setString(5, row.currencyId());
                ps.setLong(6, row.beforeSaveGen());
                ps.setLong(7, row.expectedSaveGen());
                ps.setString(8, row.slotFingerprintsJson());
                ps.setString(9, row.removedItemsBase64Json());
                ps.setString(10, row.savedDatSha256OrNull());
                ps.setString(11, row.state());
                ps.setLong(12, row.createdAtMs());
                ps.setLong(13, row.updatedAtMs());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("trader sell order insert failed id=" + row.sellOpId(), ex);
            }
        }
    }

    public Optional<SellOrderRow> findSellOrder(String sellOpId) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement("SELECT * FROM trader_sell_orders WHERE sell_op_id=?")) {
                ps.setString(1, sellOpId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapSellOrder(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("trader sell order lookup failed id=" + sellOpId, ex);
            }
        }
    }

    /**
     * Promotion to {@code REMOVED_SAVED_PROVEN} is only legal together with the 64-char saved-dat
     * SHA-256 (enforced both here and by the table CHECK constraint).
     */
    public boolean promoteSellOrderToProven(String sellOpId, String savedDatSha256, long updatedAtMs) {
        if (savedDatSha256 == null || savedDatSha256.length() != 64) {
            throw new IllegalArgumentException("savedDatSha256 must be 64 chars: " + sellOpId);
        }
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    UPDATE trader_sell_orders SET state='REMOVED_SAVED_PROVEN', saved_dat_sha256=?, updated_at_ms=?
                                    WHERE sell_op_id=? AND state='PREPARING'
                                    """)) {
                ps.setString(1, savedDatSha256);
                ps.setLong(2, updatedAtMs);
                ps.setString(3, sellOpId);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("trader sell order promotion failed id=" + sellOpId, ex);
            }
        }
    }

    /** Generic state transition for sell orders; never touches a terminal row. */
    public boolean updateSellOrderState(String sellOpId, String newState, long updatedAtMs) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    UPDATE trader_sell_orders SET state=?, updated_at_ms=?
                                    WHERE sell_op_id=? AND state NOT IN ('PAID_COMPLETED','ABORTED_FENCED')
                                    """)) {
                ps.setString(1, newState);
                ps.setLong(2, updatedAtMs);
                ps.setString(3, sellOpId);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("trader sell order update failed id=" + sellOpId, ex);
            }
        }
    }

    /** Deletes a PREPARING row after a proven pre-Core synchronous restore. Terminal rows stay. */
    public boolean deletePreparingSellOrder(String sellOpId) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    "DELETE FROM trader_sell_orders WHERE sell_op_id=? AND state='PREPARING'")) {
                ps.setString(1, sellOpId);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("trader sell order delete failed id=" + sellOpId, ex);
            }
        }
    }

    /** Startup recovery set: PREPARING + REMOVED_SAVED_PROVEN. MANUAL_REVIEW is never auto-touched. */
    public List<SellOrderRow> listRecoverableSellOrders() {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    SELECT * FROM trader_sell_orders
                                    WHERE state IN ('PREPARING','REMOVED_SAVED_PROVEN') ORDER BY created_at_ms
                                    """)) {
                List<SellOrderRow> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapSellOrder(rs));
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("recoverable trader sell order listing failed", ex);
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Authoritative NPC registry + admin audit
    // -------------------------------------------------------------------------------------------------

    public record NpcRegistryRow(
            String traderId,
            String npcEntityUuid,
            String worldName,
            double x,
            double y,
            double z,
            long regGen,
            boolean active,
            String boundBy,
            long boundAtMs) {}

    public void upsertNpcRegistry(NpcRegistryRow row) {
        Objects.requireNonNull(row, "row");
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    INSERT INTO trader_npc_registry(trader_id,npc_entity_uuid,world_name,x,y,z,reg_gen,active,bound_by,bound_at_ms)
                                    VALUES(?,?,?,?,?,?,?,?,?,?)
                                    ON CONFLICT(trader_id) DO UPDATE SET npc_entity_uuid=excluded.npc_entity_uuid,
                                      world_name=excluded.world_name,x=excluded.x,y=excluded.y,z=excluded.z,
                                      reg_gen=excluded.reg_gen,active=excluded.active,bound_by=excluded.bound_by,
                                      bound_at_ms=excluded.bound_at_ms
                                    """)) {
                ps.setString(1, row.traderId());
                ps.setString(2, row.npcEntityUuid());
                ps.setString(3, row.worldName());
                ps.setDouble(4, row.x());
                ps.setDouble(5, row.y());
                ps.setDouble(6, row.z());
                ps.setLong(7, row.regGen());
                ps.setInt(8, row.active() ? 1 : 0);
                ps.setString(9, row.boundBy());
                ps.setLong(10, row.boundAtMs());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("npc registry upsert failed trader=" + row.traderId(), ex);
            }
        }
    }

    public Optional<NpcRegistryRow> findNpcRegistry(String traderId) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement("SELECT * FROM trader_npc_registry WHERE trader_id=?")) {
                ps.setString(1, traderId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapNpcRegistry(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("npc registry lookup failed trader=" + traderId, ex);
            }
        }
    }

    public List<NpcRegistryRow> listNpcRegistry() {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement("SELECT * FROM trader_npc_registry ORDER BY trader_id")) {
                List<NpcRegistryRow> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapNpcRegistry(rs));
                    }
                }
                return List.copyOf(out);
            } catch (SQLException ex) {
                throw new IllegalStateException("npc registry listing failed", ex);
            }
        }
    }

    public void insertRevokedNpcUuid(String npcEntityUuid, String traderId, String revokedBy, long revokedAtMs) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT OR IGNORE INTO trader_npc_revoked_uuids(npc_entity_uuid,trader_id,revoked_by,revoked_at_ms) VALUES(?,?,?,?)")) {
                ps.setString(1, npcEntityUuid);
                ps.setString(2, traderId);
                ps.setString(3, revokedBy);
                ps.setLong(4, revokedAtMs);
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("revoked npc uuid insert failed uuid=" + npcEntityUuid, ex);
            }
        }
    }

    public boolean isRevokedNpcUuid(String npcEntityUuid) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement("SELECT 1 FROM trader_npc_revoked_uuids WHERE npc_entity_uuid=?")) {
                ps.setString(1, npcEntityUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("revoked npc uuid lookup failed uuid=" + npcEntityUuid, ex);
            }
        }
    }

    public void insertRegistryMigration(String migrationId, String actor, long executedAtMs, String boundSummaryJson) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    "INSERT INTO trader_registry_migrations(migration_id,actor,executed_at_ms,bound_summary_json) VALUES(?,?,?,?)")) {
                ps.setString(1, migrationId);
                ps.setString(2, actor);
                ps.setLong(3, executedAtMs);
                ps.setString(4, boundSummaryJson);
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("registry migration insert failed id=" + migrationId, ex);
            }
        }
    }

    public record AdminUnlockAuditRow(
            String auditId,
            String playerUuid,
            String traderId,
            String actorType,
            String actorUuidOrNull,
            String actorName,
            String grantedPermission,
            String reason,
            String coreResult,
            long createdAtMs) {}

    public void insertAdminUnlockAudit(AdminUnlockAuditRow row) {
        Objects.requireNonNull(row, "row");
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps =
                            conn.prepareStatement(
                                    """
                                    INSERT INTO trader_admin_unlock_audit(audit_id,player_uuid,trader_id,actor_type,
                                      actor_uuid,actor_name,granted_permission,reason,core_result,created_at_ms)
                                    VALUES(?,?,?,?,?,?,?,?,?,?)
                                    """)) {
                ps.setString(1, row.auditId());
                ps.setString(2, row.playerUuid());
                ps.setString(3, row.traderId());
                ps.setString(4, row.actorType());
                ps.setString(5, row.actorUuidOrNull());
                ps.setString(6, row.actorName());
                ps.setString(7, row.grantedPermission());
                ps.setString(8, row.reason());
                ps.setString(9, row.coreResult());
                ps.setLong(10, row.createdAtMs());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("admin unlock audit insert failed id=" + row.auditId(), ex);
            }
        }
    }

    // -------------------------------------------------------------------------------------------------
    // Internals
    // -------------------------------------------------------------------------------------------------

    private Connection open() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout=5000");
            // Design §3.5/§4.1: synchronous is a per-connection pragma (the constructor's
            // setting does not persist), so every connection re-asserts FULL.
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
        }
        return conn;
    }

    private Optional<OrderRow> queryOrder(String sql, String param) {
        synchronized (lock) {
            try (Connection conn = open();
                    PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, param);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapOrder(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("equipment order lookup failed param=" + param, ex);
            }
        }
    }

    private static String orderInsertSql() {
        return """
               INSERT INTO equipment_orders(order_id,quote_id,client_request_id,player_uuid,trader_id,provider_id,
                 provider_reg_epoch,catalog_generation,view_epoch,sku_key,option_arg,quantity,bundle_amount,
                 total_price_minor,core_idempotency_key,canonical_payload_json,payload_sha256,
                 expected_core_payload_hash,expected_core_abort_hash,state,owner_epoch,core_operation_id,
                 entitlement_id,reason_code,created_at_ms,updated_at_ms)
               VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
               """;
    }

    private static void bindQuote(PreparedStatement ps, QuoteRow row) throws SQLException {
        ps.setString(1, row.quoteId());
        ps.setString(2, row.playerUuid());
        ps.setLong(3, row.connectionEpoch());
        ps.setString(4, row.traderId());
        ps.setString(5, row.providerId());
        ps.setLong(6, row.providerRegEpoch());
        ps.setLong(7, row.catalogGeneration());
        ps.setLong(8, row.viewEpoch());
        ps.setString(9, row.skuKey());
        ps.setString(10, row.optionArg());
        ps.setLong(11, row.unitPriceMinor());
        ps.setInt(12, row.bundleAmount());
        ps.setInt(13, row.quantity());
        ps.setLong(14, row.totalPriceMinor());
        ps.setString(15, row.reservedOrderId());
        ps.setString(16, row.canonicalPayloadJson());
        ps.setString(17, row.payloadSha256());
        ps.setInt(18, row.serverDataVersion());
        ps.setLong(19, row.createdAtMs());
        ps.setLong(20, row.expiresAtMs());
        ps.setInt(21, row.revoked() ? 1 : 0);
        if (row.consumedAtMsOrNull() == null) {
            ps.setNull(22, java.sql.Types.INTEGER);
        } else {
            ps.setLong(22, row.consumedAtMsOrNull());
        }
        ps.setString(23, row.itemSealOrNull());
    }

    private static void bindOrder(PreparedStatement ps, OrderRow row) throws SQLException {
        ps.setString(1, row.orderId());
        ps.setString(2, row.quoteId());
        ps.setString(3, row.clientRequestId());
        ps.setString(4, row.playerUuid());
        ps.setString(5, row.traderId());
        ps.setString(6, row.providerId());
        ps.setLong(7, row.providerRegEpoch());
        ps.setLong(8, row.catalogGeneration());
        ps.setLong(9, row.viewEpoch());
        ps.setString(10, row.skuKey());
        ps.setString(11, row.optionArg());
        ps.setInt(12, row.quantity());
        ps.setInt(13, row.bundleAmount());
        ps.setLong(14, row.totalPriceMinor());
        ps.setString(15, row.coreIdempotencyKey());
        ps.setString(16, row.canonicalPayloadJson());
        ps.setString(17, row.payloadSha256());
        ps.setString(18, row.expectedCorePayloadHash());
        ps.setString(19, row.expectedCoreAbortHash());
        ps.setString(20, row.state());
        ps.setLong(21, row.ownerEpoch());
        ps.setString(22, row.coreOperationIdOrNull());
        ps.setString(23, row.entitlementIdOrNull());
        ps.setString(24, row.reasonCodeOrNull());
        ps.setLong(25, row.createdAtMs());
        ps.setLong(26, row.updatedAtMs());
    }

    private static QuoteRow mapQuote(ResultSet rs) throws SQLException {
        long consumedBoxed = rs.getLong("consumed_at_ms");
        boolean consumedWasNull = rs.wasNull();
        Long consumed = consumedWasNull ? null : consumedBoxed;
        return new QuoteRow(
                rs.getString("quote_id"),
                rs.getString("player_uuid"),
                rs.getLong("connection_epoch"),
                rs.getString("trader_id"),
                rs.getString("provider_id"),
                rs.getLong("provider_reg_epoch"),
                rs.getLong("catalog_generation"),
                rs.getLong("view_epoch"),
                rs.getString("sku_key"),
                rs.getString("option_arg"),
                rs.getLong("unit_price_minor"),
                rs.getInt("bundle_amount"),
                rs.getInt("quantity"),
                rs.getLong("total_price_minor"),
                rs.getString("reserved_order_id"),
                rs.getString("canonical_payload_json"),
                rs.getString("payload_sha256"),
                rs.getInt("server_data_version"),
                rs.getLong("created_at_ms"),
                rs.getLong("expires_at_ms"),
                rs.getInt("revoked") != 0,
                consumed,
                rs.getString("item_seal"));
    }

    private static OrderRow mapOrder(ResultSet rs) throws SQLException {
        return new OrderRow(
                rs.getString("order_id"),
                rs.getString("quote_id"),
                rs.getString("client_request_id"),
                rs.getString("player_uuid"),
                rs.getString("trader_id"),
                rs.getString("provider_id"),
                rs.getLong("provider_reg_epoch"),
                rs.getLong("catalog_generation"),
                rs.getLong("view_epoch"),
                rs.getString("sku_key"),
                rs.getString("option_arg"),
                rs.getInt("quantity"),
                rs.getInt("bundle_amount"),
                rs.getLong("total_price_minor"),
                rs.getString("core_idempotency_key"),
                rs.getString("canonical_payload_json"),
                rs.getString("payload_sha256"),
                rs.getString("expected_core_payload_hash"),
                rs.getString("expected_core_abort_hash"),
                rs.getString("state"),
                rs.getLong("owner_epoch"),
                rs.getString("core_operation_id"),
                rs.getString("entitlement_id"),
                rs.getString("reason_code"),
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static EncounterRow mapEncounter(ResultSet rs) throws SQLException {
        return new EncounterRow(
                rs.getString("encounter_id"),
                rs.getString("player_uuid"),
                rs.getString("trader_id"),
                rs.getString("npc_entity_uuid"),
                rs.getLong("npc_reg_gen"),
                rs.getLong("connection_epoch"),
                rs.getString("request_fingerprint_sha256"),
                rs.getString("world_name"),
                rs.getDouble("x"),
                rs.getDouble("y"),
                rs.getDouble("z"),
                rs.getString("audit_state"),
                rs.getString("unlock_outcome"),
                rs.getLong("encountered_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static SellOrderRow mapSellOrder(ResultSet rs) throws SQLException {
        return new SellOrderRow(
                rs.getString("sell_op_id"),
                rs.getString("player_uuid"),
                rs.getString("trader_id"),
                rs.getLong("amount_minor"),
                rs.getString("currency_id"),
                rs.getLong("before_save_gen"),
                rs.getLong("expected_save_gen"),
                rs.getString("slot_fingerprints_json"),
                rs.getString("removed_items_base64_json"),
                rs.getString("saved_dat_sha256"),
                rs.getString("state"),
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static NpcRegistryRow mapNpcRegistry(ResultSet rs) throws SQLException {
        return new NpcRegistryRow(
                rs.getString("trader_id"),
                rs.getString("npc_entity_uuid"),
                rs.getString("world_name"),
                rs.getDouble("x"),
                rs.getDouble("y"),
                rs.getDouble("z"),
                rs.getLong("reg_gen"),
                rs.getInt("active") != 0,
                rs.getString("bound_by"),
                rs.getLong("bound_at_ms"));
    }
}
