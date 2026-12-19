package dev.fugu.gacha;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Single durable SQLite ledger ({@code gacha-ledger.db}, WAL + {@code synchronous=FULL}) for
 * B-248 (design contract 1). All JDBC work is serialized through the dedicated single-thread
 * {@code gachaLedgerExecutor} and the internal {@code dbLock} around one {@link Connection};
 * Wave 1 callers should use {@link #submit(Callable)} for off-main-thread work and must never
 * call external services while holding {@code dbLock}.
 *
 * <p>Startup implements decision tree Step 1/2/3 and recovery stages 3a-3d as a framework:
 * cross-database legs (casino.db round_records / jackpot_claims) are delegated to {@link
 * RecoveryHooks} implemented by Lane A1. YAML row migration itself belongs to Lane A1 and is
 * supplied through {@link YamlMigrationCallback}; this class refuses (fail-closed) to build a
 * YAML-backed database without it.
 */
public final class GachaLedgerDb implements AutoCloseable {
    public static final String DB_FILE_NAME = "gacha-ledger.db";
    /** B-279 schema v2: additive only (see {@code migrateSchemaV1ToV2Locked}). */
    public static final int SCHEMA_VERSION = 2;
    /** B-279 D-1: pull-history rows kept per player (oldest pruned in the recording TX). */
    public static final int MAX_PULL_HISTORY_PER_PLAYER = 300;
    /** B-279 D-1: recent history entries sent in one S2C snapshot. */
    public static final int PULL_HISTORY_SNAPSHOT_LIMIT = 30;
    public static final long HIGH_WATER_TOLERANCE_MS =
            GachaLedgerTransitionManifest.HIGH_WATER_TOLERANCE_MS;

    public static final List<String> TABLE_NAMES =
            List.of(
                    "schema_meta",
                    "ticket_consumptions",
                    "drop_pity_counters",
                    "drop_pity_metrics",
                    "chest_claims",
                    "drop_attempts",
                    "delivery_entitlements",
                    "gacha_upside_pity",
                    "gacha_sessions",
                    "payment_attempts",
                    "refund_attempt_history",
                    "refund_attempt_evidence",
                    "companion_request_ledger",
                    "slot_spins",
                    "ticket_shop_daily",
                    "gokujo_wins",
                    "casino_wager_daily_settled",
                    "casino_wager_pending_holds",
                    "admin_reconcile_audit",
                    "gacha_pull_history",
                    "gokujo_prepare_attempts");

    public static final Set<String> PAYMENT_NON_TERMINAL_STATES =
            Set.of(
                    "PENDING_CHARGE",
                    "CHARGE_CONFIRMED_PENDING_FULFILL",
                    "CHARGE_UNKNOWN_FROZEN",
                    "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    "REFUND_PENDING",
                    "REFUND_UNKNOWN_FROZEN",
                    "FROZEN_AWAITING_CORE_RECONCILE",
                    "LEDGER_CONTRADICTION_FROZEN");

    static final String DDL_SCHEMA_META =
            "CREATE TABLE IF NOT EXISTS schema_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)";
    static final String DDL_TICKET_CONSUMPTIONS =
            """
            CREATE TABLE IF NOT EXISTS ticket_consumptions (
                attempt_id TEXT PRIMARY KEY,
                player_uuid TEXT NOT NULL,
                pull_mode TEXT NOT NULL,
                rarity TEXT,
                requested_count INTEGER NOT NULL,
                verified_consumed INTEGER NOT NULL DEFAULT 0,
                before_slot_fingerprints_json TEXT,
                after_slot_fingerprints_json TEXT,
                expected_marker TEXT,
                playerdata_path TEXT,
                playerdata_sha256_after TEXT,
                config_generation INTEGER NOT NULL DEFAULT 0,
                state TEXT NOT NULL,
                created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL
            )""";
    static final String DDL_DROP_PITY_COUNTERS =
            """
            CREATE TABLE IF NOT EXISTS drop_pity_counters (
                player_uuid TEXT NOT NULL,
                source_id TEXT NOT NULL,
                miss_streak INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL,
                config_generation INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (player_uuid, source_id)
            )""";
    static final String DDL_DROP_PITY_METRICS =
            """
            CREATE TABLE IF NOT EXISTS drop_pity_metrics (
                source_id TEXT NOT NULL,
                outcome_category TEXT NOT NULL,
                count INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL,
                PRIMARY KEY (source_id, outcome_category)
            )""";
    static final String DDL_CHEST_CLAIMS =
            """
            CREATE TABLE IF NOT EXISTS chest_claims (
                player_uuid TEXT NOT NULL,
                world_uuid TEXT NOT NULL,
                x INTEGER NOT NULL,
                y INTEGER NOT NULL,
                z INTEGER NOT NULL,
                canonical_coords TEXT,
                attempt_id TEXT,
                provenance_token TEXT,
                created_ms INTEGER NOT NULL,
                PRIMARY KEY (player_uuid, world_uuid, x, y, z)
            )""";
    static final String DDL_DROP_ATTEMPTS =
            """
            CREATE TABLE IF NOT EXISTS drop_attempts (
                attempt_id TEXT PRIMARY KEY,
                dedup_key TEXT UNIQUE NOT NULL,
                player_uuid TEXT NOT NULL,
                source_id TEXT NOT NULL,
                sub_source TEXT,
                outcome_category TEXT NOT NULL,
                natural_rarities_json TEXT,
                pity_triggered INTEGER NOT NULL DEFAULT 0,
                threshold_applied INTEGER NOT NULL DEFAULT 0,
                miss_streak_before INTEGER NOT NULL DEFAULT 0,
                miss_streak_after INTEGER NOT NULL DEFAULT 0,
                config_generation INTEGER NOT NULL DEFAULT 0,
                created_ms INTEGER NOT NULL
            )""";
    static final String DDL_DELIVERY =
            """
            CREATE TABLE IF NOT EXISTS delivery_entitlements (
                delivery_id TEXT PRIMARY KEY,
                idempotency_key TEXT UNIQUE,
                attempt_id TEXT,
                payment_attempt_id TEXT,
                player_uuid TEXT NOT NULL DEFAULT '',
                parent_kind TEXT,
                parent_attempt_or_session_id TEXT,
                is_free_child INTEGER NOT NULL DEFAULT 0,
                expected_qty INTEGER NOT NULL,
                confirmed_delivered_qty INTEGER NOT NULL DEFAULT 0,
                confirmed_undelivered_qty INTEGER NOT NULL,
                unknown_qty INTEGER NOT NULL DEFAULT 0,
                dispatched_qty INTEGER NOT NULL DEFAULT 0,
                prev_state TEXT,
                delivery_gen INTEGER NOT NULL DEFAULT 0,
                delivery_attempt_id TEXT,
                expected_marker TEXT,
                before_slot_fingerprints_json TEXT,
                after_slot_fingerprints_json TEXT,
                playerdata_path TEXT,
                playerdata_sha256_before TEXT,
                playerdata_sha256_after TEXT,
                item_bytes BLOB,
                state TEXT NOT NULL,
                channel_evidence TEXT,
                created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL,
                CHECK (confirmed_delivered_qty >= 0 AND confirmed_undelivered_qty >= 0 AND unknown_qty >= 0)
            )""";
    static final String DDL_UPSIDE_PITY =
            """
            CREATE TABLE IF NOT EXISTS gacha_upside_pity (
                player_uuid TEXT NOT NULL,
                rarity TEXT NOT NULL,
                streak INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL,
                config_generation INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (player_uuid, rarity)
            )""";
    static final String DDL_SESSIONS =
            """
            CREATE TABLE IF NOT EXISTS gacha_sessions (
                player_uuid TEXT PRIMARY KEY,
                session_id TEXT UNIQUE,
                version INTEGER NOT NULL DEFAULT 0,
                origin TEXT NOT NULL,
                legacy_locked INTEGER NOT NULL DEFAULT 0,
                screen_gen INTEGER NOT NULL DEFAULT 0,
                payment_attempt_id TEXT,
                last_reroll_payment_attempt_id TEXT,
                consumption_attempt_id TEXT,
                pity_forced INTEGER NOT NULL DEFAULT 0,
                revealed INTEGER NOT NULL DEFAULT 0,
                reroll_used INTEGER NOT NULL DEFAULT 0,
                free_spin INTEGER NOT NULL DEFAULT 0,
                free_spin_state TEXT,
                parent_attempt_or_session_id TEXT,
                config_generation INTEGER NOT NULL DEFAULT 0,
                prize_bytes BLOB,
                ticket_rarity TEXT,
                level INTEGER NOT NULL DEFAULT 0,
                upside INTEGER NOT NULL DEFAULT 0,
                material_name TEXT,
                enchant_label TEXT,
                enchant_key TEXT,
                created_at_ms INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL DEFAULT 0,
                prize_pool_version INTEGER NOT NULL DEFAULT 0
            )""";
    static final String DDL_PAYMENTS =
            """
            CREATE TABLE IF NOT EXISTS payment_attempts (
                attempt_id TEXT PRIMARY KEY,
                player_uuid TEXT NOT NULL,
                action_kind TEXT NOT NULL,
                currency_id TEXT,
                amount_minor INTEGER NOT NULL,
                period_id TEXT,
                ticket_qty INTEGER NOT NULL DEFAULT 0,
                unit_price_minor INTEGER NOT NULL DEFAULT 0,
                session_id TEXT,
                session_version INTEGER,
                business_fingerprint TEXT,
                charge_idem_key TEXT UNIQUE,
                charge_core_reason TEXT,
                charge_core_payload_hash TEXT,
                charge_control_epoch INTEGER,
                charge_expected_legs_json TEXT,
                charge_op_id TEXT,
                charge_status TEXT,
                charge_replay INTEGER,
                charge_evidence_json TEXT,
                refund_idem_key TEXT UNIQUE,
                refund_core_reason TEXT,
                refund_core_payload_hash TEXT,
                refund_control_epoch INTEGER,
                refund_expected_legs_json TEXT,
                refund_op_id TEXT,
                refund_status TEXT,
                refund_replay INTEGER,
                refund_evidence_json TEXT,
                state TEXT NOT NULL,
                created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL
            )""";
    static final String DDL_REFUND_HISTORY =
            """
            CREATE TABLE IF NOT EXISTS refund_attempt_history (
                attempt_id TEXT NOT NULL REFERENCES payment_attempts(attempt_id),
                refund_seq INTEGER NOT NULL,
                refund_idem_key TEXT UNIQUE NOT NULL,
                player_uuid TEXT,
                amount_minor INTEGER NOT NULL,
                currency_id TEXT,
                refund_core_reason TEXT,
                refund_core_payload_hash TEXT,
                refund_control_epoch INTEGER,
                refund_expected_legs_json TEXT,
                business_fingerprint TEXT,
                boot_generation INTEGER NOT NULL DEFAULT 0,
                reserved_ms INTEGER NOT NULL,
                PRIMARY KEY (attempt_id, refund_seq)
            )""";
    static final String DDL_REFUND_EVIDENCE =
            """
            CREATE TABLE IF NOT EXISTS refund_attempt_evidence (
                evidence_id TEXT PRIMARY KEY,
                attempt_id TEXT NOT NULL,
                refund_seq INTEGER NOT NULL,
                event_kind TEXT NOT NULL,
                status TEXT,
                error_code TEXT,
                op_id TEXT,
                replay INTEGER,
                evidence_json TEXT,
                boot_generation INTEGER NOT NULL DEFAULT 0,
                created_ms INTEGER NOT NULL
            )""";
    static final String DDL_COMPANION_LEDGER =
            """
            CREATE TABLE IF NOT EXISTS companion_request_ledger (
                player_uuid TEXT NOT NULL,
                request_id TEXT NOT NULL,
                connection_epoch INTEGER NOT NULL DEFAULT 0,
                screen_gen INTEGER NOT NULL DEFAULT 0,
                action_type TEXT NOT NULL,
                request_fingerprint TEXT,
                target_record_id TEXT,
                ack_status TEXT NOT NULL,
                result_summary_json TEXT,
                created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL,
                PRIMARY KEY (player_uuid, request_id)
            )""";
    static final String DDL_SLOT_SPINS =
            """
            CREATE TABLE IF NOT EXISTS slot_spins (
                spin_id TEXT PRIMARY KEY,
                hold_idem_key TEXT UNIQUE,
                hold_op_id TEXT UNIQUE,
                boot_generation INTEGER NOT NULL DEFAULT 0,
                player_uuid TEXT NOT NULL,
                currency_id TEXT,
                stake_minor INTEGER NOT NULL,
                control_epoch INTEGER,
                business_day_key TEXT,
                config_generation INTEGER NOT NULL DEFAULT 0,
                wager_reservation_id TEXT,
                slot_luck_active INTEGER NOT NULL DEFAULT 0,
                min_stake_minor INTEGER NOT NULL DEFAULT 0,
                streak_at_start INTEGER NOT NULL DEFAULT 0,
                hold_state TEXT NOT NULL DEFAULT 'NOT_STARTED',
                coin_win INTEGER NOT NULL DEFAULT 0,
                profit_minor INTEGER NOT NULL DEFAULT 0,
                hold_settlement_kind TEXT,
                hold_settle_idem_key TEXT,
                hold_settle_op_id TEXT,
                hold_settle_state TEXT NOT NULL DEFAULT 'NOT_STARTED',
                win_transfer_required INTEGER NOT NULL DEFAULT 0,
                win_transfer_minor INTEGER NOT NULL DEFAULT 0,
                win_transfer_idem_key TEXT,
                win_transfer_op_id TEXT,
                win_transfer_state TEXT NOT NULL DEFAULT 'NOT_STARTED',
                stats_recorded INTEGER NOT NULL DEFAULT 0,
                round_stats_snapshot TEXT,
                jackpot_required INTEGER NOT NULL DEFAULT 0,
                jackpot_slice_bps INTEGER NOT NULL DEFAULT 0,
                jackpot_min_claim_minor INTEGER NOT NULL DEFAULT 0,
                jackpot_minor INTEGER,
                jackpot_idem_key TEXT,
                jackpot_op_id TEXT,
                jackpot_state TEXT NOT NULL DEFAULT 'NOT_STARTED',
                ticket_eligible INTEGER NOT NULL DEFAULT 0,
                natural_tickets_json TEXT,
                pity_evaluated_ticket_rarity TEXT,
                ticket_count_to_grant INTEGER NOT NULL DEFAULT 0,
                state TEXT NOT NULL,
                created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL
            )""";
    static final String DDL_TICKET_SHOP =
            """
            CREATE TABLE IF NOT EXISTS ticket_shop_daily (
                player_uuid TEXT NOT NULL,
                period_id TEXT NOT NULL,
                bought_count INTEGER NOT NULL DEFAULT 0,
                last_payment_attempt_id TEXT,
                updated_ms INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (player_uuid, period_id)
            )""";
    static final String DDL_GOKUJO =
            """
            CREATE TABLE IF NOT EXISTS gokujo_wins (
                claim_id TEXT PRIMARY KEY,
                consumption_attempt_id TEXT UNIQUE,
                player_uuid TEXT NOT NULL,
                player_name TEXT,
                prize_id TEXT,
                prize_label TEXT,
                created_at_ms INTEGER NOT NULL DEFAULT 0,
                fulfilled INTEGER NOT NULL DEFAULT 0,
                fulfilled_by TEXT,
                fulfilled_at_ms INTEGER NOT NULL DEFAULT 0,
                note TEXT,
                updated_ms INTEGER NOT NULL DEFAULT 0
            )""";
    static final String DDL_WAGER_SETTLED =
            """
            CREATE TABLE IF NOT EXISTS casino_wager_daily_settled (
                player_uuid TEXT NOT NULL,
                day_key TEXT NOT NULL,
                settled_minor INTEGER NOT NULL DEFAULT 0,
                legacy_unclassified_base_minor INTEGER NOT NULL DEFAULT 0,
                updated_ms INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (player_uuid, day_key)
            )""";
    static final String DDL_WAGER_HOLDS =
            """
            CREATE TABLE IF NOT EXISTS casino_wager_pending_holds (
                reservation_id TEXT PRIMARY KEY,
                hold_op_id TEXT UNIQUE,
                spin_id TEXT,
                player_uuid TEXT NOT NULL,
                day_key TEXT NOT NULL,
                amount_minor INTEGER NOT NULL,
                game_kind TEXT,
                state TEXT NOT NULL,
                created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL
            )""";
    static final String DDL_ADMIN_AUDIT =
            """
            CREATE TABLE IF NOT EXISTS admin_reconcile_audit (
                audit_id TEXT PRIMARY KEY,
                actor TEXT,
                command_action TEXT,
                target_table TEXT,
                target_id TEXT,
                prev_state TEXT,
                next_state TEXT,
                evidence_note TEXT,
                created_ms INTEGER NOT NULL
            )""";
    /** B-279 D-1 pull history (design §3.3): one row per settled pull, kept 300 per player. */
    static final String DDL_PULL_HISTORY =
            """
            CREATE TABLE IF NOT EXISTS gacha_pull_history (
                history_id TEXT PRIMARY KEY,
                player_uuid TEXT NOT NULL,
                created_ms INTEGER NOT NULL,
                source TEXT NOT NULL,
                rarity TEXT NOT NULL,
                material_name TEXT,
                item_name_ja TEXT,
                enchant_key TEXT,
                enchant_name_ja TEXT,
                enchant_level INTEGER,
                tier TEXT,
                upside INTEGER NOT NULL DEFAULT 0,
                pity INTEGER NOT NULL DEFAULT 0,
                free_spin INTEGER NOT NULL DEFAULT 0,
                gokujo_hit INTEGER NOT NULL DEFAULT 0,
                gokujo_prize_label TEXT
            )""";
    /** B-279 A-7: gokujo prepare outcome persisted before the consumption TX (design §3.1). */
    static final String DDL_GOKUJO_PREPARE_ATTEMPTS =
            """
            CREATE TABLE IF NOT EXISTS gokujo_prepare_attempts (
                attempt_id TEXT PRIMARY KEY,
                player_uuid TEXT NOT NULL,
                hit INTEGER NOT NULL DEFAULT 0,
                claim_id TEXT,
                prize_id TEXT,
                prize_label TEXT,
                created_ms INTEGER NOT NULL,
                updated_ms INTEGER NOT NULL
            )""";

    public static final List<String> SCHEMA_DDL =
            List.of(
                    DDL_SCHEMA_META, DDL_TICKET_CONSUMPTIONS, DDL_DROP_PITY_COUNTERS,
                    DDL_DROP_PITY_METRICS, DDL_CHEST_CLAIMS, DDL_DROP_ATTEMPTS, DDL_DELIVERY,
                    DDL_UPSIDE_PITY, DDL_SESSIONS, DDL_PAYMENTS, DDL_REFUND_HISTORY,
                    DDL_REFUND_EVIDENCE, DDL_COMPANION_LEDGER, DDL_SLOT_SPINS, DDL_TICKET_SHOP,
                    DDL_GOKUJO, DDL_WAGER_SETTLED, DDL_WAGER_HOLDS, DDL_ADMIN_AUDIT,
                    DDL_PULL_HISTORY, DDL_GOKUJO_PREPARE_ATTEMPTS);

    private static final String[] SCHEMA_INDEX_DDL = {
        "CREATE INDEX IF NOT EXISTS idx_ticket_consumptions_player_state ON ticket_consumptions(player_uuid, state)",
        "CREATE INDEX IF NOT EXISTS idx_delivery_state ON delivery_entitlements(state)",
        "CREATE INDEX IF NOT EXISTS idx_delivery_payment ON delivery_entitlements(payment_attempt_id)",
        "CREATE INDEX IF NOT EXISTS idx_delivery_player ON delivery_entitlements(player_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_payments_player_state ON payment_attempts(player_uuid, state)",
        "CREATE INDEX IF NOT EXISTS idx_sessions_payment ON gacha_sessions(payment_attempt_id)",
        "CREATE INDEX IF NOT EXISTS idx_slot_spins_player_state ON slot_spins(player_uuid, state)",
        "CREATE INDEX IF NOT EXISTS idx_wager_holds_player_day ON casino_wager_pending_holds(player_uuid, day_key, state)",
        "CREATE INDEX IF NOT EXISTS idx_companion_ack ON companion_request_ledger(ack_status)",
        "CREATE INDEX IF NOT EXISTS idx_gacha_pull_history_player_created ON gacha_pull_history(player_uuid, created_ms DESC)"
    };

    // ---- nested types ----

    public static final class StartupFailClosedException extends IllegalStateException {
        public StartupFailClosedException(String message) {
            super(message);
        }

        public StartupFailClosedException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public enum InitMode {
        CLEAN_FIRST_INIT,
        YAML_MIGRATED_V1,
        REUPGRADED_FROM_YAML,
        EXISTING_SQLITE
    }

    public enum StartupStep {
        STEP1_REUPGRADE,
        STEP2_EXISTING,
        STEP3_CLEAN_INIT,
        STEP3_YAML_MIGRATED
    }

    public record StartupResult(StartupStep step, InitMode initMode, long transitionEpoch) {}

    public record CheckpointResult(long busy, long logPages, long checkpointedPages) {
        public boolean isTruncated() {
            return busy == 0L && checkpointedPages == logPages;
        }
    }

    /** Snapshot of the 7 legacy YAML files supplied by the caller's priority-rule-1 probe. */
    public record YamlSnapshot(Map<String, String> shaByFile, Set<String> priority1PassedFiles) {
        public YamlSnapshot {
            shaByFile = shaByFile == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(shaByFile));
            priority1PassedFiles = priority1PassedFiles == null ? Set.of() : Set.copyOf(priority1PassedFiles);
        }

        public boolean anyYamlPresent() {
            return !shaByFile.isEmpty();
        }

        public boolean allPresentPassPriority1() {
            return shaByFile.keySet().stream().allMatch(priority1PassedFiles::contains);
        }
    }

    @FunctionalInterface
    public interface YamlProbe {
        YamlSnapshot probe();
    }

    @FunctionalInterface
    public interface YamlMigrationCallback {
        void migrate(Connection conn, Path pluginDir, YamlSnapshot snapshot) throws SQLException;
    }

    public enum SlotStatsRedriveResult {
        RECORDED,
        CONFLICT_FROZEN,
        RETRY_LATER
    }

    public record JackpotReconcileResult(String jackpotState, String opId, Long jackpotMinor) {
        public JackpotReconcileResult {
            // Raw casino.db claim states are mapped to slot_spins.jackpot_state vocabulary here
            // (design correspondence table) so no caller can persist CLAIMED/TRANSFERRED verbatim.
            jackpotState = mapCasinoJackpotClaimState(jackpotState);
        }

        public static JackpotReconcileResult unknownFrozen() {
            return new JackpotReconcileResult("JACKPOT_UNKNOWN_FROZEN", null, null);
        }
    }

    /**
     * casino.db {@code jackpot_claims.state} -&gt; {@code slot_spins.jackpot_state} correspondence:
     * {@code CLAIMED -&gt; JACKPOT_UNKNOWN_FROZEN}, {@code TRANSFERRED -&gt; COMMITTED}; terminal
     * states pass through; anything else (missing/unknown/conflict) freezes unknown (fail-closed).
     */
    public static String mapCasinoJackpotClaimState(String casinoState) {
        if (casinoState == null || casinoState.isBlank()) {
            return "JACKPOT_UNKNOWN_FROZEN";
        }
        return switch (casinoState.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "CLAIMED" -> "JACKPOT_UNKNOWN_FROZEN";
            case "TRANSFERRED" -> "COMMITTED";
            case "COMMITTED", "SKIPPED_BELOW_MIN", "REFUNDED", "JACKPOT_UNKNOWN_FROZEN" ->
                    casinoState.trim().toUpperCase(java.util.Locale.ROOT);
            default -> "JACKPOT_UNKNOWN_FROZEN";
        };
    }

    /** B-279 D-5 (design §3.6): Core charge-lookup outcome for one {@code PENDING_CHARGE} row. */
    public enum PendingChargeLookup {
        /** Core found a COMMITTED charge whose payload hash matches this row. */
        CONFIRMED_COMMITTED,
        /**
         * Core had no such charge at lookup time. Fix-5: this observation alone never proves the
         * charge was never made, so automatic recovery treats it as {@code UNKNOWN_FREEZE}.
         */
        NOT_FOUND,
        /** Core has the key but the payload hash contradicts this row (freeze, never auto-resume). */
        PAYLOAD_MISMATCH,
        /** Unsupported / error / timeout: keep the legacy {@code CHARGE_UNKNOWN_FROZEN} outcome. */
        UNKNOWN_FREEZE
    }

    /** B-279 D-5 lookup verdict carried back to the recovery driver (S2 applies the transition). */
    public record PendingChargeDecision(
            PendingChargeLookup outcome, String chargeOpId, String chargeStatus) {
        public PendingChargeDecision {
            outcome = outcome == null ? PendingChargeLookup.UNKNOWN_FREEZE : outcome;
            chargeOpId = chargeOpId == null ? "" : chargeOpId;
            chargeStatus = chargeStatus == null ? "" : chargeStatus;
        }

        public static PendingChargeDecision unknownFreeze() {
            return new PendingChargeDecision(PendingChargeLookup.UNKNOWN_FREEZE, "", "");
        }

        public static PendingChargeDecision confirmedCommitted(String opId, String status) {
            return new PendingChargeDecision(
                    PendingChargeLookup.CONFIRMED_COMMITTED, opId, status);
        }

        public static PendingChargeDecision notFound() {
            return new PendingChargeDecision(PendingChargeLookup.NOT_FOUND, "", "");
        }

        public static PendingChargeDecision payloadMismatch() {
            return new PendingChargeDecision(PendingChargeLookup.PAYLOAD_MISMATCH, "", "");
        }
    }

    /** Cross-database recovery hooks (Lane A1 implements casino.db legs). */
    public interface RecoveryHooks {
        RecoveryHooks NONE =
                new RecoveryHooks() {};

        default SlotStatsRedriveResult redriveRoundStats(String spinId, RoundStatsSnapshot snapshot) {
            return SlotStatsRedriveResult.RETRY_LATER;
        }

        default JackpotReconcileResult reconcileJackpot(String spinId, SlotSpinRow row) {
            return JackpotReconcileResult.unknownFrozen();
        }

        /**
         * B-279 D-5 hook (design §3.6): consulted for {@code PENDING_CHARGE} rows before stage3a
         * freezes them. The default keeps the legacy behavior exactly ({@code UNKNOWN_FREEZE} ->
         * {@code CHARGE_UNKNOWN_FROZEN}); S2 overrides it with a bounded Core lookup and applies
         * the transition through the {@code markPendingCharge*} hooks below. Stage3a itself is
         * unchanged until S2 wires this hook.
         */
        default PendingChargeDecision lookupPendingCharge(PaymentAttemptRow row) {
            return PendingChargeDecision.unknownFreeze();
        }
    }

    public record RecoveryReport(
            long ticketConsumptionsFrozen,
            long deliveryEntitlementsFrozen,
            long paymentAttemptsFrozen,
            long wagerHoldsFrozen,
            long slotLegsFrozen,
            long companionRequestsReconciled,
            long statsRedriven,
            long statsConflictFrozen,
            long statsPending,
            long jackpotReconciled,
            long jackpotUnknownFrozen) {}

    public record DropPityCounter(
            UUID playerUuid, String sourceId, int missStreak, long updatedMs, long configGeneration) {}

    public record DropPityEvaluation(
            boolean duplicate,
            boolean pityTriggered,
            int streakBefore,
            int streakAfter,
            List<String> grantedRarities,
            String outcomeCategory) {
        public DropPityEvaluation {
            grantedRarities = grantedRarities == null ? List.of() : List.copyOf(grantedRarities);
            outcomeCategory = outcomeCategory == null ? "" : outcomeCategory;
        }
    }

    public record ChestClaimRow(
            UUID playerUuid, UUID worldUuid, int x, int y, int z,
            String canonicalCoords, String attemptId, String provenanceToken, long createdMs) {}

    public record TicketConsumptionRow(
            String attemptId, String playerUuid, String pullMode, String rarity,
            int requestedCount, int verifiedConsumed,
            String beforeSlotFingerprintsJson, String afterSlotFingerprintsJson,
            String expectedMarker, String playerdataPath, String playerdataSha256After,
            long configGeneration, String state, long createdMs, long updatedMs) {}

    public record DeliveryEntitlementRow(
            String deliveryId, String idempotencyKey, String attemptId, String paymentAttemptId,
            String playerUuid,
            String parentKind, String parentAttemptOrSessionId, boolean freeChild,
            int expectedQty, int confirmedDeliveredQty, int confirmedUndeliveredQty, int unknownQty,
            int dispatchedQty, String prevState, long deliveryGen, String deliveryAttemptId,
            String expectedMarker, String beforeSlotFingerprintsJson, String afterSlotFingerprintsJson,
            String playerdataPath, String playerdataSha256Before, String playerdataSha256After,
            byte[] itemBytes, String state, String channelEvidence, long createdMs, long updatedMs) {
        public DeliveryEntitlementRow {
            // Direct owner of the entitlement (design P1-3): every creation site must populate it;
            // empty means only a legacy row whose owner resolves via the indirect parent linkage.
            playerUuid = playerUuid == null ? "" : playerUuid;
            itemBytes = itemBytes == null ? null : itemBytes.clone();
        }

        /** Legacy arity (no direct owner): {@code playerUuid} stays empty and resolves indirectly. */
        public DeliveryEntitlementRow(
                String deliveryId, String idempotencyKey, String attemptId, String paymentAttemptId,
                String parentKind, String parentAttemptOrSessionId, boolean freeChild,
                int expectedQty, int confirmedDeliveredQty, int confirmedUndeliveredQty, int unknownQty,
                int dispatchedQty, String prevState, long deliveryGen, String deliveryAttemptId,
                String expectedMarker, String beforeSlotFingerprintsJson, String afterSlotFingerprintsJson,
                String playerdataPath, String playerdataSha256Before, String playerdataSha256After,
                byte[] itemBytes, String state, String channelEvidence, long createdMs, long updatedMs) {
            this(deliveryId, idempotencyKey, attemptId, paymentAttemptId, "",
                    parentKind, parentAttemptOrSessionId, freeChild,
                    expectedQty, confirmedDeliveredQty, confirmedUndeliveredQty, unknownQty,
                    dispatchedQty, prevState, deliveryGen, deliveryAttemptId,
                    expectedMarker, beforeSlotFingerprintsJson, afterSlotFingerprintsJson,
                    playerdataPath, playerdataSha256Before, playerdataSha256After,
                    itemBytes, state, channelEvidence, createdMs, updatedMs);
        }

        @Override
        public byte[] itemBytes() {
            return itemBytes == null ? null : itemBytes.clone();
        }
    }

    public record SessionRow(
            String playerUuid, String sessionId, long version, String origin, boolean legacyLocked,
            long screenGen, String paymentAttemptId, String lastRerollPaymentAttemptId,
            String consumptionAttemptId, boolean pityForced, boolean revealed, boolean rerollUsed,
            boolean freeSpin, String freeSpinState, String parentAttemptOrSessionId,
            long configGeneration, byte[] prizeBytes, String ticketRarity, int level, boolean upside,
            String materialName, String enchantLabel, String enchantKey, long createdAtMs,
            long updatedMs, int prizePoolVersion) {
        public SessionRow {
            prizeBytes = prizeBytes == null ? null : prizeBytes.clone();
            prizePoolVersion = Math.max(0, prizePoolVersion);
        }

        /**
         * Legacy arity (pre-B-279): {@code prizePoolVersion} stays 0 (unversioned). S1/S2 switch
         * call sites that record the live pool version to the canonical constructor.
         */
        public SessionRow(
                String playerUuid, String sessionId, long version, String origin, boolean legacyLocked,
                long screenGen, String paymentAttemptId, String lastRerollPaymentAttemptId,
                String consumptionAttemptId, boolean pityForced, boolean revealed, boolean rerollUsed,
                boolean freeSpin, String freeSpinState, String parentAttemptOrSessionId,
                long configGeneration, byte[] prizeBytes, String ticketRarity, int level, boolean upside,
                String materialName, String enchantLabel, String enchantKey, long createdAtMs,
                long updatedMs) {
            this(playerUuid, sessionId, version, origin, legacyLocked, screenGen, paymentAttemptId,
                    lastRerollPaymentAttemptId, consumptionAttemptId, pityForced, revealed, rerollUsed,
                    freeSpin, freeSpinState, parentAttemptOrSessionId, configGeneration, prizeBytes,
                    ticketRarity, level, upside, materialName, enchantLabel, enchantKey, createdAtMs,
                    updatedMs, 0);
        }

        @Override
        public byte[] prizeBytes() {
            return prizeBytes == null ? null : prizeBytes.clone();
        }
    }

    public record PaymentAttemptRow(
            String attemptId, String playerUuid, String actionKind, String currencyId,
            long amountMinor, String periodId, int ticketQty, int unitPriceMinor,
            String sessionId, Long sessionVersion, String businessFingerprint,
            String chargeIdemKey, String chargeCoreReason, String chargeCorePayloadHash,
            Long chargeControlEpoch, String chargeExpectedLegsJson, String chargeOpId,
            String chargeStatus, Boolean chargeReplay, String chargeEvidenceJson,
            String refundIdemKey, String refundCoreReason, String refundCorePayloadHash,
            Long refundControlEpoch, String refundExpectedLegsJson, String refundOpId,
            String refundStatus, Boolean refundReplay, String refundEvidenceJson,
            String state, long createdMs, long updatedMs) {}

    public record RefundHistoryRow(
            String attemptId, long refundSeq, String refundIdemKey, String playerUuid,
            long amountMinor, String currencyId, String refundCoreReason,
            String refundCorePayloadHash, Long refundControlEpoch, String refundExpectedLegsJson,
            String businessFingerprint, long bootGeneration, long reservedMs) {}

    public record RefundEvidenceRow(
            String evidenceId, String attemptId, long refundSeq, String eventKind, String status,
            String errorCode, String opId, Boolean replay, String evidenceJson,
            long bootGeneration, long createdMs) {}

    public record CompanionRequestRow(
            String playerUuid, String requestId, long connectionEpoch, long screenGen,
            String actionType, String requestFingerprint, String targetRecordId, String ackStatus,
            String resultSummaryJson, long createdMs, long updatedMs) {}

    public record SlotSpinRow(
            String spinId, String holdIdemKey, String holdOpId, long bootGeneration,
            String playerUuid, String currencyId, long stakeMinor, Long controlEpoch,
            String businessDayKey, long configGeneration, String wagerReservationId,
            boolean slotLuckActive, long minStakeMinor, int streakAtStart,
            String holdState, boolean coinWin, long profitMinor, String holdSettlementKind,
            String holdSettleIdemKey, String holdSettleOpId, String holdSettleState,
            boolean winTransferRequired, long winTransferMinor, String winTransferIdemKey,
            String winTransferOpId, String winTransferState, boolean statsRecorded,
            String roundStatsSnapshot, boolean jackpotRequired, int jackpotSliceBps,
            long jackpotMinClaimMinor, Long jackpotMinor, String jackpotIdemKey, String jackpotOpId,
            String jackpotState, boolean ticketEligible, String naturalTicketsJson,
            String pityEvaluatedTicketRarity, int ticketCountToGrant, String state,
            long createdMs, long updatedMs) {}

    public record TicketShopDailyRow(
            String playerUuid, String periodId, int boughtCount, String lastPaymentAttemptId,
            long updatedMs) {}

    public record GokujoWinRow(
            String claimId, String consumptionAttemptId, String playerUuid, String playerName,
            String prizeId, String prizeLabel, long createdAtMs, boolean fulfilled,
            String fulfilledBy, long fulfilledAtMs, String note, long updatedMs) {}

    /**
     * B-279 D-1 history row (design §3.3). {@code historyId} is a UUID string assigned by the
     * recording side; {@code enchantLevel} is nullable (gokujo/no-enchant pulls). Null strings
     * normalize to {@code ""}, so record equality treats SQL NULL and empty alike.
     */
    public record PullHistoryRow(
            String historyId, String playerUuid, long createdMs, String source, String rarity,
            String materialName, String itemNameJa, String enchantKey, String enchantNameJa,
            Integer enchantLevel, String tier, boolean upside, boolean pity, boolean freeSpin,
            boolean gokujoHit, String gokujoPrizeLabel) {
        public PullHistoryRow {
            historyId = historyId == null ? "" : historyId;
            playerUuid = playerUuid == null ? "" : playerUuid;
            source = source == null ? "" : source;
            rarity = rarity == null ? "" : rarity;
            materialName = materialName == null ? "" : materialName;
            itemNameJa = itemNameJa == null ? "" : itemNameJa;
            enchantKey = enchantKey == null ? "" : enchantKey;
            enchantNameJa = enchantNameJa == null ? "" : enchantNameJa;
            tier = tier == null ? "" : tier;
            gokujoPrizeLabel = gokujoPrizeLabel == null ? "" : gokujoPrizeLabel;
        }
    }

    /** B-279 A-7 gokujo prepare row (design §3.1): outcome persisted before the consumption TX. */
    public record GokujoPrepareRow(
            String attemptId, String playerUuid, boolean hit, String claimId, String prizeId,
            String prizeLabel, long createdMs, long updatedMs) {
        public GokujoPrepareRow {
            attemptId = attemptId == null ? "" : attemptId;
            playerUuid = playerUuid == null ? "" : playerUuid;
            claimId = claimId == null ? "" : claimId;
            prizeId = prizeId == null ? "" : prizeId;
            prizeLabel = prizeLabel == null ? "" : prizeLabel;
        }
    }

    public record WagerSettledRow(
            String playerUuid, String dayKey, long settledMinor, long legacyUnclassifiedBaseMinor,
            long updatedMs) {}

    public record WagerHoldRow(
            String reservationId, String holdOpId, String spinId, String playerUuid, String dayKey,
            long amountMinor, String gameKind, String state, long createdMs, long updatedMs) {}

    @FunctionalInterface
    public interface TxCallable<T> {
        T run(Connection conn) throws SQLException;
    }

    // ---- fields / lifecycle ----

    private final Path pluginDir;
    private final Logger logger;
    private final Object dbLock = new Object();
    private final ExecutorService gachaLedgerExecutor;
    private Connection conn;
    private volatile boolean open;
    private volatile boolean failClosed;
    private volatile boolean closedPermanently;
    private volatile long currentBootGeneration;

    public GachaLedgerDb(Path pluginDir, Logger logger) {
        this(pluginDir, logger, defaultExecutor());
    }

    GachaLedgerDb(Path pluginDir, Logger logger, ExecutorService executor) {
        this.pluginDir = Objects.requireNonNull(pluginDir, "pluginDir").toAbsolutePath();
        this.logger = logger == null ? Logger.getLogger("dev.fugu.gacha.ledger") : logger;
        this.gachaLedgerExecutor = Objects.requireNonNull(executor, "executor");
    }

    private static ExecutorService defaultExecutor() {
        ThreadFactory factory =
                runnable -> {
                    Thread thread = new Thread(runnable, "gacha-ledger");
                    thread.setDaemon(true);
                    return thread;
                };
        return Executors.newSingleThreadExecutor(factory);
    }

    public Path pluginDir() {
        return pluginDir;
    }

    public Path dbPath() {
        return pluginDir.resolve(DB_FILE_NAME);
    }

    public ExecutorService executor() {
        return gachaLedgerExecutor;
    }

    /** The single-thread worker field name mirrors the design contract. */
    public ExecutorService gachaLedgerExecutor() {
        return gachaLedgerExecutor;
    }

    public Object dbLock() {
        return dbLock;
    }

    public boolean isOpen() {
        synchronized (dbLock) {
            return open && conn != null;
        }
    }

    public boolean isFailClosed() {
        return failClosed;
    }

    public long currentBootGeneration() {
        return currentBootGeneration;
    }

    public <T> CompletableFuture<T> submit(Callable<T> task) {
        Objects.requireNonNull(task, "task");
        CompletableFuture<T> future = new CompletableFuture<>();
        gachaLedgerExecutor.execute(
                () -> {
                    try {
                        future.complete(task.call());
                    } catch (Throwable ex) {
                        future.completeExceptionally(ex);
                    }
                });
        return future;
    }

    public Future<?> submitRunnable(Runnable task) {
        Objects.requireNonNull(task, "task");
        return gachaLedgerExecutor.submit(task);
    }

    /** Runs {@code work} in one SQLite transaction on the ledger connection. */
    public <T> T inTransaction(TxCallable<T> work) {
        Objects.requireNonNull(work, "work");
        synchronized (dbLock) {
            Connection c = connectionLocked();
            try {
                return txLocked(c, work);
            } catch (SQLException ex) {
                throw new IllegalStateException("gacha ledger transaction failed", ex);
            }
        }
    }

    @Override
    public void close() {
        synchronized (dbLock) {
            closedPermanently = true;
            if (conn != null) {
                try {
                    CheckpointResult cp = walCheckpointTruncateLocked(conn);
                    logger.info("gacha-ledger wal_checkpoint(TRUNCATE): busy=" + cp.busy()
                            + " log=" + cp.logPages() + " checkpointed=" + cp.checkpointedPages());
                    if (!(cp.busy() == 0L && cp.checkpointedPages() == cp.logPages())) {
                        logger.log(Level.WARNING,
                                "gacha-ledger wal_checkpoint(TRUNCATE) not clean on close: busy=" + cp.busy()
                                        + " log=" + cp.logPages() + " checkpointed=" + cp.checkpointedPages());
                    }
                } catch (SQLException ex) {
                    logger.log(Level.WARNING, "gacha-ledger checkpoint on close failed", ex);
                }
                try {
                    conn.close();
                } catch (SQLException ex) {
                    logger.log(Level.WARNING, "gacha-ledger close failed", ex);
                }
                conn = null;
            }
            open = false;
        }
        gachaLedgerExecutor.shutdown();
        try {
            if (!gachaLedgerExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                gachaLedgerExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            gachaLedgerExecutor.shutdownNow();
        }
    }

    // ---- connection / pragmas ----

    public static void applyPragmas(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
    }

    public static boolean integrityCheckOk(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            if (!rs.next()) {
                return false;
            }
            return "ok".equalsIgnoreCase(rs.getString(1));
        }
    }

    public static Connection openConnection(Path dbFile) throws SQLException {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ex) {
            throw new SQLException("sqlite-jdbc driver unavailable", ex);
        }
        Path parent = dbFile.toAbsolutePath().getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException ex) {
                throw new SQLException("cannot create ledger directory: " + parent, ex);
            }
        }
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbFile.toAbsolutePath());
        applyPragmas(connection);
        return connection;
    }

    Connection connectionLocked() {
        if (closedPermanently) {
            throw new IllegalStateException("gacha ledger is closed (reconnect forbidden)");
        }
        if (failClosed) {
            throw new IllegalStateException("gacha ledger is fail-closed");
        }
        if (conn != null) {
            try {
                if (!conn.isClosed()) {
                    return conn;
                }
            } catch (SQLException ignored) {
                // reopen below
            }
            conn = null;
        }
        try {
            conn = openConnection(dbPath());
            if (!integrityCheckOk(conn)) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                    // best effort
                }
                conn = null;
                failClosed = true;
                throw new IllegalStateException("gacha-ledger integrity_check failed");
            }
            open = true;
            return conn;
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to open gacha-ledger.db: " + dbPath(), ex);
        }
    }

    /** COMMIT-unknown recovery: rollback, close, reopen clean (design contract 1.1). */
    Connection reopenCleanLocked() {
        if (conn != null) {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
                // best effort, connection is discarded anyway
            }
            try {
                conn.close();
            } catch (SQLException ignored) {
                // best effort
            }
            conn = null;
        }
        return connectionLocked();
    }

    <T> T txLocked(Connection c, TxCallable<T> work) throws SQLException {
        boolean prevAuto = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            T result = work.run(c);
            try {
                c.commit();
            } catch (SQLException commitEx) {
                // Durability outcome unknown: discard the tainted connection.
                reopenCleanLocked();
                throw commitEx;
            }
            return result;
        } catch (SQLException ex) {
            try {
                c.rollback();
            } catch (SQLException ignored) {
                // best effort
            }
            throw ex;
        } catch (RuntimeException | Error ex) {
            try {
                c.rollback();
            } catch (SQLException ignored) {
                // best effort
            }
            throw ex;
        } finally {
            try {
                c.setAutoCommit(prevAuto);
            } catch (SQLException ignored) {
                // connection may have been reopened
            }
        }
    }

    public CheckpointResult walCheckpointTruncate() {
        synchronized (dbLock) {
            try {
                return walCheckpointTruncateLocked(connectionLocked());
            } catch (SQLException ex) {
                throw new IllegalStateException("gacha-ledger wal_checkpoint failed", ex);
            }
        }
    }

    static CheckpointResult walCheckpointTruncateLocked(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (!rs.next()) {
                return new CheckpointResult(-1, -1, -1);
            }
            return new CheckpointResult(rs.getLong(1), rs.getLong(2), rs.getLong(3));
        }
    }

    public static void createSchema(Connection connection) throws SQLException {
        try (Statement st = connection.createStatement()) {
            for (String ddl : SCHEMA_DDL) {
                st.execute(ddl);
            }
            ensureDeliveryPlayerUuidColumn(connection);
            ensureSessionsPrizePoolVersionColumn(connection);
            for (String ddl : SCHEMA_INDEX_DDL) {
                st.execute(ddl);
            }
        }
    }

    /**
     * Adds {@code delivery_entitlements.player_uuid} to pre-existing tables (idempotent; existing
     * rows keep {@code ''} and resolve their owner through the indirect parent linkage fallback).
     */
    public static void ensureDeliveryPlayerUuidColumn(Connection connection) throws SQLException {
        boolean present = false;
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(delivery_entitlements)")) {
            while (rs.next()) {
                if ("player_uuid".equals(rs.getString("name"))) {
                    present = true;
                    break;
                }
            }
        }
        if (!present) {
            try (Statement st = connection.createStatement()) {
                st.execute(
                        "ALTER TABLE delivery_entitlements ADD COLUMN player_uuid TEXT NOT NULL DEFAULT ''");
            }
        }
    }

    static boolean hasColumn(Connection connection, String table, String column) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equals(rs.getString("name"))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * B-279 D-4: adds {@code gacha_sessions.prize_pool_version} to pre-existing v1 tables
     * (idempotent; existing rows keep {@code 0} = unversioned legacy).
     */
    public static void ensureSessionsPrizePoolVersionColumn(Connection connection) throws SQLException {
        if (!hasColumn(connection, "gacha_sessions", "prize_pool_version")) {
            try (Statement st = connection.createStatement()) {
                st.execute(
                        "ALTER TABLE gacha_sessions ADD COLUMN prize_pool_version INTEGER NOT NULL DEFAULT 0");
            }
        }
    }

    /**
     * B-279 schema v1 -> v2 migration (design §3.4): additive only, idempotent. Runs inside the
     * caller's single transaction; any {@link SQLException} propagates so {@code
     * startupInitialize} fails closed. Existing tables/columns/meanings/state vocabulary are
     * untouched; {@code schema_meta.schema_version} is advanced to {@link #SCHEMA_VERSION}.
     */
    static void migrateSchemaV1ToV2Locked(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(DDL_SCHEMA_META);
            st.execute(DDL_PULL_HISTORY);
            st.execute(DDL_GOKUJO_PREPARE_ATTEMPTS);
            st.execute(
                    "CREATE INDEX IF NOT EXISTS idx_gacha_pull_history_player_created "
                            + "ON gacha_pull_history(player_uuid, created_ms DESC)");
        }
        ensureSessionsPrizePoolVersionColumn(c);
        setMetaLocked(c, "schema_version", Integer.toString(SCHEMA_VERSION));
    }

    public void createSchemaIfAbsent() {
        synchronized (dbLock) {
            try {
                createSchema(connectionLocked());
            } catch (SQLException ex) {
                throw new IllegalStateException("gacha ledger schema creation failed", ex);
            }
        }
    }

    // ---- meta ----

    public Optional<String> getMeta(String key) {
        synchronized (dbLock) {
            try {
                return getMetaLocked(connectionLocked(), key);
            } catch (SQLException ex) {
                throw new IllegalStateException("gacha ledger meta read failed", ex);
            }
        }
    }

    static Optional<String> getMetaLocked(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT value FROM schema_meta WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        }
    }

    public void setMeta(String key, String value) {
        synchronized (dbLock) {
            try {
                setMetaLocked(connectionLocked(), key, value);
            } catch (SQLException ex) {
                throw new IllegalStateException("gacha ledger meta write failed", ex);
            }
        }
    }

    static void setMetaLocked(Connection c, String key, String value) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO schema_meta(key, value) VALUES(?, ?) "
                                + "ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            ps.setString(1, key);
            ps.setString(2, value == null ? "" : value);
            ps.executeUpdate();
        }
    }

    static long metaLongLocked(Connection c, String key, long fallback) throws SQLException {
        Optional<String> raw = getMetaLocked(c, key);
        if (raw.isEmpty()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.get().trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    public long transitionEpoch() {
        synchronized (dbLock) {
            try {
                return metaLongLocked(connectionLocked(), "transition_epoch", 1L);
            } catch (SQLException ex) {
                throw new IllegalStateException("gacha ledger meta read failed", ex);
            }
        }
    }

    /** Persists {@code server_boot_generation + 1} and caches it (design contract 5.4). */
    public long bumpServerBootGeneration() {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                long next =
                        txLocked(
                                c,
                                conn2 -> {
                                    long current = metaLongLocked(conn2, "server_boot_generation", 0L);
                                    long bumped = current + 1L;
                                    setMetaLocked(conn2, "server_boot_generation", Long.toString(bumped));
                                    return bumped;
                                });
                currentBootGeneration = next;
                return next;
            } catch (SQLException ex) {
                throw new IllegalStateException("gacha ledger boot generation bump failed", ex);
            }
        }
    }

    // ---- startup decision tree (Step 1/2/3) ----

    public StartupResult startupInitialize(YamlMigrationCallback migration) {
        return startupInitialize(defaultYamlProbe(pluginDir), migration);
    }

    public StartupResult startupInitialize(YamlProbe probe, YamlMigrationCallback migration) {
        return startupInitialize(probe, migration, configSchemaAtLeast2(pluginDir.resolve("config.yml")));
    }

    /**
     * Evaluates Step 1 (re-upgrade) before Step 2 (existing DB) before Step 3 (clean init vs
     * fail-closed), exactly in design order. On failure the ledger is marked fail-closed and no
     * new database file is created.
     */
    public StartupResult startupInitialize(
            YamlProbe probe, YamlMigrationCallback migration, boolean configSchemaAtLeast2) {
        Objects.requireNonNull(probe, "probe");
        synchronized (dbLock) {
            YamlSnapshot snapshot = probe.probe();
            if (snapshot == null) {
                snapshot = new YamlSnapshot(Map.of(), Set.of());
            }
            Path db = dbPath();
            Path wal = walPath(db);
            Path shm = shmPath(db);
            boolean dbExists = Files.isRegularFile(db);
            try {
                // Step 1: downgrade re-upgrade candidate (evaluated before genuine-first-init).
                if (!dbExists) {
                    Optional<GachaLedgerTransitionManifest.Manifest> manifest =
                            GachaLedgerTransitionManifest.loadCurrent(pluginDir);
                    if (manifest.isPresent()
                            && manifest.get().isExportedForDowngrade()
                            && manifest.get().transitionEpoch() >= 1L) {
                        Path archive =
                                pluginDir.resolve(
                                        DB_FILE_NAME + ".epoch" + manifest.get().transitionEpoch() + ".archived");
                        if (Files.isRegularFile(archive)) {
                            return step1ReupgradeLocked(manifest.get(), snapshot, migration);
                        }
                    }
                }
                // Step 2: existing DB.
                if (dbExists) {
                    return step2ExistingLocked(snapshot);
                }
                // Step 3: genuine first init vs missing-DB fail-closed.
                return step3FirstInitLocked(snapshot, migration, configSchemaAtLeast2, wal, shm);
            } catch (StartupFailClosedException ex) {
                failClosed = true;
                logger.log(Level.SEVERE, "gacha ledger startup fail-closed: " + ex.getMessage());
                throw ex;
            }
        }
    }

    private StartupResult step1ReupgradeLocked(
            GachaLedgerTransitionManifest.Manifest manifest,
            YamlSnapshot snapshot,
            YamlMigrationCallback migration) {
        long now = System.currentTimeMillis();
        try (var lock = GachaLedgerTransitionManifest.acquireLock(pluginDir)) {
            GachaLedgerTransitionManifest.validateHighWaterMark(manifest, now);
            var verdict =
                    GachaLedgerTransitionManifest.classifyReupgrade(
                            manifest, snapshot.shaByFile(), snapshot.priority1PassedFiles()::contains);
            if (!verdict.eligible()) {
                throw new StartupFailClosedException("re-upgrade rejected: " + verdict.reason());
            }
            if (snapshot.anyYamlPresent() && migration == null) {
                throw new StartupFailClosedException(
                        "re-upgrade from YAML requires a Lane A1 migration callback");
            }
            long newEpoch = manifest.transitionEpoch() + 1L;
            Connection c = connectionLocked();
            txLocked(
                    c,
                    conn -> {
                        createSchema(conn);
                        if (migration != null) {
                            migration.migrate(conn, pluginDir, snapshot);
                        }
                        setMetaLocked(conn, "schema_version", Integer.toString(SCHEMA_VERSION));
                        setMetaLocked(conn, "init_mode", InitMode.REUPGRADED_FROM_YAML.name());
                        setMetaLocked(conn, "transition_epoch", Long.toString(newEpoch));
                        setMetaLocked(conn, "yaml_migrated_v1", Long.toString(now));
                        setMetaLocked(conn, "high_water_mark_ms", Long.toString(now));
                        return null;
                    });
            if (!integrityCheckOk(c)) {
                throw new StartupFailClosedException("re-upgraded ledger integrity_check failed");
            }
            GachaLedgerTransitionManifest.Manifest pending =
                    new GachaLedgerTransitionManifest.Manifest(
                            GachaLedgerTransitionManifest.STATUS_MIGRATION_COMMITTED_PENDING_RENAME,
                            newEpoch, now, manifest.exportedYamlSha256(), snapshot.shaByFile());
            GachaLedgerTransitionManifest.writeCurrent(pluginDir, pending);
            renameLegacyYamlLocked(newEpoch, snapshot);
            GachaLedgerTransitionManifest.Manifest active =
                    pending.withStatus(GachaLedgerTransitionManifest.STATUS_ACTIVE_SQLITE, now);
            GachaLedgerTransitionManifest.writeCurrent(pluginDir, active);
            bumpBootGenerationLocked(c);
            return new StartupResult(
                    StartupStep.STEP1_REUPGRADE, InitMode.REUPGRADED_FROM_YAML, newEpoch);
        } catch (SQLException ex) {
            throw new StartupFailClosedException("re-upgrade failed", ex);
        } catch (GachaLedgerTransitionManifest.ManifestException ex) {
            throw new StartupFailClosedException(ex.getMessage(), ex);
        }
    }

    private StartupResult step2ExistingLocked(YamlSnapshot snapshot) {
        Connection c = connectionLocked();
        try {
            if (!integrityCheckOk(c)) {
                throw new StartupFailClosedException("existing gacha-ledger.db integrity_check failed");
            }
            // B-279 v1 -> v2 migration in one TX (fail-closed via the catch below): the full
            // idempotent createSchema plus the v2 objects/meta advance commit or roll back
            // together. A newer schema_version than this build understands is never downgraded.
            txLocked(
                    c,
                    conn -> {
                        createSchema(conn);
                        long schemaVersion = metaLongLocked(conn, "schema_version", 1L);
                        if (schemaVersion > SCHEMA_VERSION) {
                            throw new StartupFailClosedException(
                                    "existing gacha-ledger.db schema_version " + schemaVersion
                                            + " is newer than supported " + SCHEMA_VERSION);
                        }
                        migrateSchemaV1ToV2Locked(conn);
                        return null;
                    });
            long epoch = metaLongLocked(c, "transition_epoch", 1L);
            if (snapshot.anyYamlPresent()) {
                boolean resumeOk = false;
                Optional<GachaLedgerTransitionManifest.Manifest> manifest =
                        GachaLedgerTransitionManifest.loadCurrent(pluginDir);
                if (getMetaLocked(c, "yaml_migrated_v1").isPresent()
                        && manifest.isPresent()
                        && manifest.get().isMigrationCommittedPendingRename()
                        && manifest.get().transitionEpoch() == epoch) {
                    resumeOk = true;
                    for (Map.Entry<String, String> e : snapshot.shaByFile().entrySet()) {
                        String expected = manifest.get().inputYamlSha256().get(e.getKey());
                        if (expected == null || !expected.equalsIgnoreCase(e.getValue())) {
                            resumeOk = false;
                            break;
                        }
                    }
                }
                if (!resumeOk) {
                    throw new StartupFailClosedException(
                            "legacy YAML coexists with SQLite DB without a proven resume manifest");
                }
                renameLegacyYamlLocked(epoch, snapshot);
                GachaLedgerTransitionManifest.writeCurrent(
                        pluginDir,
                        manifest.get()
                                .withStatus(
                                        GachaLedgerTransitionManifest.STATUS_ACTIVE_SQLITE,
                                        System.currentTimeMillis()));
            }
            String initModeRaw = getMetaLocked(c, "init_mode").orElse(InitMode.EXISTING_SQLITE.name());
            InitMode mode;
            try {
                mode = InitMode.valueOf(initModeRaw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                mode = InitMode.EXISTING_SQLITE;
            }
            bumpBootGenerationLocked(c);
            return new StartupResult(StartupStep.STEP2_EXISTING, mode, epoch);
        } catch (SQLException ex) {
            throw new StartupFailClosedException("existing ledger startup failed", ex);
        } catch (GachaLedgerTransitionManifest.ManifestException ex) {
            throw new StartupFailClosedException(ex.getMessage(), ex);
        }
    }

    private StartupResult step3FirstInitLocked(
            YamlSnapshot snapshot,
            YamlMigrationCallback migration,
            boolean configSchemaAtLeast2,
            Path wal,
            Path shm) {
        boolean sidecarsAbsent = !Files.exists(wal) && !Files.exists(shm);
        boolean noMigratedBak = !hasMigratedBak(pluginDir);
        boolean noManifest =
                !Files.isRegularFile(GachaLedgerTransitionManifest.currentManifestPath(pluginDir))
                        && !Files.isRegularFile(
                                GachaLedgerTransitionManifest.waitingManifestPath(pluginDir));
        if (!sidecarsAbsent || !noMigratedBak || !noManifest || configSchemaAtLeast2) {
            throw new StartupFailClosedException(
                    "gacha-ledger.db is missing but first-init evidence is absent "
                            + "(wal/shm=" + sidecarsAbsent
                            + ", migratedBakAbsent=" + noMigratedBak
                            + ", manifestAbsent=" + noManifest
                            + ", configSchemaV2=" + configSchemaAtLeast2 + ")");
        }
        long now = System.currentTimeMillis();
        try {
            if (!snapshot.anyYamlPresent()) {
                Connection c = connectionLocked();
                txLocked(
                        c,
                        conn -> {
                            createSchema(conn);
                            setMetaLocked(conn, "schema_version", Integer.toString(SCHEMA_VERSION));
                            setMetaLocked(conn, "init_mode", InitMode.CLEAN_FIRST_INIT.name());
                            setMetaLocked(conn, "transition_epoch", "1");
                            setMetaLocked(conn, "high_water_mark_ms", Long.toString(now));
                            setMetaLocked(conn, "server_boot_generation", "1");
                            return null;
                        });
                currentBootGeneration = 1L;
                open = true;
                return new StartupResult(StartupStep.STEP3_CLEAN_INIT, InitMode.CLEAN_FIRST_INIT, 1L);
            }
            if (!snapshot.allPresentPassPriority1()) {
                List<String> failedFiles =
                        snapshot.shaByFile().keySet().stream()
                                .filter(name -> !snapshot.priority1PassedFiles().contains(name))
                                .sorted()
                                .toList();
                throw new StartupFailClosedException(
                        "legacy YAML failed priority rule 1: failedFiles=" + failedFiles);
            }
            if (migration == null) {
                throw new StartupFailClosedException(
                        "YAML migrated init requires a Lane A1 migration callback");
            }
            Connection c = connectionLocked();
            txLocked(
                    c,
                    conn -> {
                        createSchema(conn);
                        migration.migrate(conn, pluginDir, snapshot);
                        setMetaLocked(conn, "schema_version", Integer.toString(SCHEMA_VERSION));
                        setMetaLocked(conn, "init_mode", InitMode.YAML_MIGRATED_V1.name());
                        setMetaLocked(conn, "transition_epoch", "1");
                        setMetaLocked(conn, "yaml_migrated_v1", Long.toString(now));
                        setMetaLocked(conn, "high_water_mark_ms", Long.toString(now));
                        setMetaLocked(conn, "server_boot_generation", "1");
                        return null;
                    });
            currentBootGeneration = 1L;
            GachaLedgerTransitionManifest.Manifest pending =
                    new GachaLedgerTransitionManifest.Manifest(
                            GachaLedgerTransitionManifest.STATUS_MIGRATION_COMMITTED_PENDING_RENAME,
                            1L, now, Map.of(), snapshot.shaByFile());
            GachaLedgerTransitionManifest.writeCurrent(pluginDir, pending);
            renameLegacyYamlLocked(1L, snapshot);
            GachaLedgerTransitionManifest.writeCurrent(
                    pluginDir,
                    pending.withStatus(
                            GachaLedgerTransitionManifest.STATUS_ACTIVE_SQLITE, now));
            open = true;
            return new StartupResult(StartupStep.STEP3_YAML_MIGRATED, InitMode.YAML_MIGRATED_V1, 1L);
        } catch (SQLException ex) {
            throw new StartupFailClosedException("first-init ledger creation failed", ex);
        }
    }

    private void bumpBootGenerationLocked(Connection c) {
        try {
            currentBootGeneration =
                    txLocked(
                            c,
                            conn -> {
                                long current = metaLongLocked(conn, "server_boot_generation", 0L);
                                long bumped = current + 1L;
                                setMetaLocked(conn, "server_boot_generation", Long.toString(bumped));
                                return bumped;
                            });
        } catch (SQLException ex) {
            throw new StartupFailClosedException("boot generation bump failed", ex);
        }
    }

    private void renameLegacyYamlLocked(long epoch, YamlSnapshot snapshot) {
        for (String name : snapshot.shaByFile().keySet()) {
            Path source = pluginDir.resolve(name);
            Path target = pluginDir.resolve(name + ".epoch" + epoch + ".migrated.bak");
            try {
                if (Files.isRegularFile(source)) {
                    Files.move(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ex) {
                throw new StartupFailClosedException("legacy YAML rename failed for " + name, ex);
            }
        }
    }

    static Path walPath(Path db) {
        return Path.of(db + "-wal");
    }

    static Path shmPath(Path db) {
        return Path.of(db + "-shm");
    }

    static boolean hasMigratedBak(Path pluginDir) {
        if (!Files.isDirectory(pluginDir)) {
            return false;
        }
        try (var stream = Files.list(pluginDir)) {
            return stream.anyMatch(p -> p.getFileName().toString().endsWith(".migrated.bak"));
        } catch (IOException ex) {
            return true; // unreadable directory: fail closed
        }
    }

    static boolean configSchemaAtLeast2(Path configFile) {
        if (configFile == null || !Files.isRegularFile(configFile)) {
            return false;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(configFile.toFile());
            return yaml.getInt(GachaConfigMigration.SCHEMA_VERSION_KEY, 0) >= 2;
        } catch (RuntimeException ex) {
            return true; // corrupt config must not enable genuine first init
        }
    }

    /** Default probe: SHA-256 of existing legacy YAML; priority-1 validation is Lane A1's. */
    public static YamlProbe defaultYamlProbe(Path pluginDir) {
        return () ->
                new YamlSnapshot(
                        GachaLedgerTransitionManifest.sha256OfLegacyYamlFiles(pluginDir), Set.of());
    }

    // ---- startup recovery: 3a -> 3b -> 3c -> 3d ----

    public RecoveryReport runStartupRecovery() {
        return runStartupRecovery(RecoveryHooks.NONE);
    }

    public RecoveryReport runStartupRecovery(RecoveryHooks hooks) {
        Objects.requireNonNull(hooks, "hooks");
        // B-279 D-5 (design §3.3/§3.6): consult the pending-charge lookup hook BEFORE stage3a
        // freezes PENDING_CHARGE rows. The hook may call Core (an external service), so it runs
        // outside dbLock/the recovery TX; only the resulting decisions are applied inside the TX
        // below (each is a PENDING_CHARGE-guarded CAS, so a second application is a no-op).
        // UNKNOWN_FREEZE decisions are deliberately left for stage3a's legacy bulk freeze.
        Map<String, PendingChargeDecision> pendingDecisions = new LinkedHashMap<>();
        List<PaymentAttemptRow> pendingChargeRows;
        try {
            pendingChargeRows = listPendingChargeAttempts(1000);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "gacha-ledger pending-charge pre-recovery list failed", ex);
            pendingChargeRows = List.of();
        }
        if (pendingChargeRows.size() >= 1000) {
            logger.warning(
                    "gacha-ledger pending-charge lookup truncated at 1000 rows; the remainder keeps the legacy freeze");
        }
        for (PaymentAttemptRow row : pendingChargeRows) {
            PendingChargeDecision decision;
            try {
                decision = hooks.lookupPendingCharge(row);
            } catch (RuntimeException ex) {
                logger.log(
                        Level.WARNING,
                        "gacha-ledger pending-charge lookup hook failed attempt=" + row.attemptId(),
                        ex);
                decision = PendingChargeDecision.unknownFreeze();
            }
            pendingDecisions.put(
                    row.attemptId(), decision == null ? PendingChargeDecision.unknownFreeze() : decision);
        }
        synchronized (dbLock) {
            Connection c = connectionLocked();
            try {
                return txLocked(
                        c,
                        conn -> {
                            for (Map.Entry<String, PendingChargeDecision> e : pendingDecisions.entrySet()) {
                                PendingChargeDecision decision = e.getValue();
                                boolean applied =
                                        switch (decision.outcome()) {
                                            case CONFIRMED_COMMITTED ->
                                                    markPendingChargeConfirmedLocked(
                                                            conn,
                                                            e.getKey(),
                                                            decision.chargeOpId(),
                                                            decision.chargeStatus());
                                            // Fix-5 (D-5): NOT_FOUND is only an observation that the
                                            // charge was absent at lookup time; it never proves the
                                            // charge was never made, so no state transition is applied
                                            // here and stage3a freezes the row as CHARGE_UNKNOWN_FROZEN.
                                            case NOT_FOUND -> false;
                                            case PAYLOAD_MISMATCH ->
                                                    markPendingChargeContradictionLocked(conn, e.getKey());
                                            case UNKNOWN_FREEZE -> false;
                                        };
                                if (applied
                                        || (decision.outcome() != PendingChargeLookup.UNKNOWN_FREEZE
                                                && decision.outcome() != PendingChargeLookup.NOT_FOUND)) {
                                    logger.info(
                                            "gacha-ledger pending-charge lookup attempt="
                                                    + e.getKey()
                                                    + " outcome="
                                                    + decision.outcome()
                                                    + " applied="
                                                    + applied);
                                }
                            }
                            long[] counts = new long[11];
                            stage3aBusinessRecoveryLocked(conn, counts);
                            stage3bCompanionReconcileLocked(conn, counts);
                            stage3cSlotStatsLocked(conn, hooks, counts);
                            stage3dJackpotLocked(conn, hooks, counts);
                            return new RecoveryReport(
                                    counts[0], counts[1], counts[2], counts[3], counts[4], counts[5],
                                    counts[6], counts[7], counts[8], counts[9], counts[10]);
                        });
            } catch (SQLException ex) {
                throw new IllegalStateException("startup recovery failed", ex);
            }
        }
    }

    private void stage3aBusinessRecoveryLocked(Connection c, long[] counts) throws SQLException {
        counts[0] =
                execUpdate(
                        c,
                        "UPDATE ticket_consumptions SET state='CONSUMPTION_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='RESERVED'",
                        System.currentTimeMillis());
        // VERIFYING residue: dispatched quantity moves wholly to unknown (3-quantity invariant).
        counts[1] =
                execUpdate(
                        c,
                        "UPDATE delivery_entitlements SET unknown_qty = unknown_qty + dispatched_qty, "
                                + "confirmed_undelivered_qty = 0, state='DELIVERY_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='DELIVERY_DISPATCHED_VERIFYING'",
                        System.currentTimeMillis());
        counts[2] =
                execUpdate(
                        c,
                        "UPDATE payment_attempts SET state='CHARGE_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='PENDING_CHARGE'",
                        System.currentTimeMillis());
        counts[2] +=
                execUpdate(
                        c,
                        "UPDATE payment_attempts SET state='REFUND_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='REFUND_PENDING'",
                        System.currentTimeMillis());
        // CHARGE_CONFIRMED_PENDING_FULFILL residue: action_kind business-completion check.
        // Any partial business row -> contradiction isolation; none -> unfulfilled frozen.
        {
            List<PaymentAttemptRow> pendingFulfill = new ArrayList<>();
            try (Statement st = c.createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT * FROM payment_attempts WHERE state='CHARGE_CONFIRMED_PENDING_FULFILL'")) {
                while (rs.next()) {
                    pendingFulfill.add(paymentFromRs(rs));
                }
            }
            for (PaymentAttemptRow row : pendingFulfill) {
                String next =
                        hasBusinessCompletionLocked(c, row)
                                ? "LEDGER_CONTRADICTION_FROZEN"
                                : "CHARGE_CONFIRMED_UNFULFILLED_FROZEN";
                counts[2] +=
                        execUpdateParams(
                                c,
                                "UPDATE payment_attempts SET state=?, updated_ms=? WHERE attempt_id=? "
                                        + "AND state='CHARGE_CONFIRMED_PENDING_FULFILL'",
                                next, System.currentTimeMillis(), row.attemptId());
            }
        }
        // Slot leg1 NOT_STARTED cancellation (and its RESERVED wager release) must run BEFORE
        // the residual RESERVED -> WAGER_RESERVATION_FROZEN freeze below.
        long slotFrozen = 0L;
        slotFrozen +=
                execUpdate(
                        c,
                        "UPDATE slot_spins SET state='NOT_STARTED_CANCELLED', updated_ms=? "
                                + "WHERE state='PRE_HOLD' AND hold_state='NOT_STARTED'",
                        System.currentTimeMillis());
        execUpdate(
                c,
                "DELETE FROM casino_wager_pending_holds WHERE spin_id IN "
                        + "(SELECT spin_id FROM slot_spins WHERE state='NOT_STARTED_CANCELLED') "
                        + "AND state='RESERVED'");
        counts[3] =
                execUpdate(
                        c,
                        "UPDATE casino_wager_pending_holds SET state='WAGER_RESERVATION_FROZEN', updated_ms=? "
                                + "WHERE state='RESERVED'",
                        System.currentTimeMillis());
        // Slot legs 1-4a residues.
        slotFrozen +=
                execUpdate(
                        c,
                        "UPDATE slot_spins SET state='PRE_HOLD_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='PRE_HOLD' AND hold_state='STARTED'",
                        System.currentTimeMillis());
        slotFrozen +=
                execUpdate(
                        c,
                        "UPDATE slot_spins SET state='HOLD_SETTLE_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='SPINNING_HELD'",
                        System.currentTimeMillis());
        slotFrozen +=
                execUpdate(
                        c,
                        "UPDATE slot_spins SET state='WIN_TRANSFER_FAILED_FROZEN', updated_ms=? "
                                + "WHERE state='HOLD_SETTLED_PENDING_WIN'",
                        System.currentTimeMillis());
        slotFrozen +=
                execUpdate(
                        c,
                        "UPDATE slot_spins SET state='SETTLE_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='CORE_SETTLED_PENDING_LEDGER'",
                        System.currentTimeMillis());
        counts[4] = slotFrozen;
    }

    private void stage3bCompanionReconcileLocked(Connection c, long[] counts) throws SQLException {
        List<CompanionRequestRow> pending = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT player_uuid, request_id, connection_epoch, screen_gen, "
                                        + "action_type, request_fingerprint, target_record_id, ack_status, "
                                        + "result_summary_json, created_ms, updated_ms "
                                        + "FROM companion_request_ledger WHERE ack_status='PENDING'")) {
            while (rs.next()) {
                pending.add(companionFromRs(rs));
            }
        }
        long reconciled = 0L;
        for (CompanionRequestRow row : pending) {
            String derived = deriveCompanionAckLocked(c, row);
            if (derived != null) {
                try (PreparedStatement ps =
                        c.prepareStatement(
                                "UPDATE companion_request_ledger SET ack_status=?, updated_ms=? "
                                        + "WHERE player_uuid=? AND request_id=? AND ack_status='PENDING'")) {
                    ps.setString(1, derived);
                    ps.setLong(2, System.currentTimeMillis());
                    ps.setString(3, row.playerUuid());
                    ps.setString(4, row.requestId());
                    reconciled += ps.executeUpdate();
                }
            }
        }
        counts[5] = reconciled;
    }

    private String deriveCompanionAckLocked(Connection c, CompanionRequestRow row) throws SQLException {
        String action = row.actionType() == null ? "" : row.actionType();
        String target = row.targetRecordId();
        if (action.equals("PULL_COIN")
                || action.equals("BUY_TICKET")
                || action.startsWith("REROLL_")) {
            if (target == null || target.isBlank()) {
                return "FROZEN";
            }
            String state = singleText(c, "SELECT state FROM payment_attempts WHERE attempt_id=?", target);
            if (state == null) {
                return "FROZEN";
            }
            return switch (state) {
                case "FULFILLED", "FULFILLED_ZERO_COST", "REFUNDED" -> "OK";
                case "CHARGE_REJECTED_DEFINITIVE" -> "REJECTED_DEFINITIVE";
                default -> "FROZEN";
            };
        }
        if (action.equals("OPEN_TICKET") || action.equals("OPEN_MULTI")) {
            if (target == null || target.isBlank()) {
                return "FROZEN";
            }
            String state =
                    singleText(c, "SELECT state FROM ticket_consumptions WHERE attempt_id=?", target);
            if (state == null) {
                return "FROZEN";
            }
            return switch (state) {
                case "FULFILLED" -> "OK";
                case "NOT_CONSUMED", "NOT_CONSUMED_RECHECK_FAILED" -> "REJECTED_DEFINITIVE";
                default -> "FROZEN";
            };
        }
        if (action.equals("CLAIM")) {
            if (target == null || target.isBlank()) {
                return "FROZEN";
            }
            DeliveryEntitlementRow delivery = getDeliveryByIdLocked(c, target);
            if (delivery == null) {
                return "FROZEN";
            }
            String claimKey = derivedClaimAttemptId(row.playerUuid(), row.requestId());
            if (claimKey.equals(delivery.deliveryAttemptId())
                    && (delivery.state().equals("DELIVERED_INVENTORY_VERIFIED")
                            || delivery.state().equals("PARTIAL_DELIVERED_PAUSED"))) {
                return "OK";
            }
            if (delivery.unknownQty() == 0
                    && !claimKey.equals(delivery.deliveryAttemptId())
                    && !delivery.state().equals("DELIVERY_UNKNOWN_FROZEN")) {
                return "REJECTED_DEFINITIVE";
            }
            return "FROZEN";
        }
        if (action.equals("CONFIRM_SESSION")) {
            String key = derivedConfirmIdempotencyKey(row.playerUuid(), row.requestId());
            String found =
                    singleText(
                            c,
                            "SELECT delivery_id FROM delivery_entitlements WHERE idempotency_key=?",
                            key);
            return found != null ? "OK" : "REJECTED_DEFINITIVE";
        }
        return "FROZEN";
    }

    private void stage3cSlotStatsLocked(Connection c, RecoveryHooks hooks, long[] counts)
            throws SQLException {
        List<SlotSpinRow> rows = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs =
                        st.executeQuery(
                                "SELECT * FROM slot_spins WHERE state='SETTLED_TICKET_EVALUATED' "
                                        + "AND stats_recorded=0")) {
            while (rs.next()) {
                rows.add(slotFromRs(rs));
            }
        }
        for (SlotSpinRow row : rows) {
            RoundStatsSnapshot snapshot = null;
            boolean parseFailed = false;
            try {
                snapshot =
                        row.roundStatsSnapshot() == null
                                ? null
                                : RoundStatsSnapshot.parseCanonicalJson(row.roundStatsSnapshot());
            } catch (RuntimeException ex) {
                parseFailed = true;
            }
            if (snapshot == null || !snapshot.playerUuid().equalsIgnoreCase(row.playerUuid())) {
                execUpdateParams(
                        c,
                        "UPDATE slot_spins SET state='SLOT_STATE_CONFLICT_FROZEN', updated_ms=? "
                                + "WHERE spin_id=? AND stats_recorded=0",
                        System.currentTimeMillis(), row.spinId());
                counts[7]++;
                continue;
            }
            SlotStatsRedriveResult result = hooks.redriveRoundStats(row.spinId(), snapshot);
            switch (result) {
                case RECORDED -> {
                    execUpdateParams(
                            c,
                            "UPDATE slot_spins SET stats_recorded=1, updated_ms=? WHERE spin_id=? "
                                    + "AND state='SETTLED_TICKET_EVALUATED' AND stats_recorded=0",
                            System.currentTimeMillis(), row.spinId());
                    counts[6]++;
                }
                case CONFLICT_FROZEN -> {
                    execUpdateParams(
                            c,
                            "UPDATE slot_spins SET state='SLOT_STATE_CONFLICT_FROZEN', updated_ms=? "
                                    + "WHERE spin_id=? AND stats_recorded=0",
                            System.currentTimeMillis(), row.spinId());
                    counts[7]++;
                }
                default -> counts[8]++;
            }
            if (parseFailed) {
                counts[8]++;
            }
        }
    }

    private void stage3dJackpotLocked(Connection c, RecoveryHooks hooks, long[] counts)
            throws SQLException {
        List<SlotSpinRow> started = new ArrayList<>();
        try (Statement st = c.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM slot_spins WHERE jackpot_state='STARTED'")) {
            while (rs.next()) {
                started.add(slotFromRs(rs));
            }
        }
        for (SlotSpinRow row : started) {
            JackpotReconcileResult result = hooks.reconcileJackpot(row.spinId(), row);
            // Map casino.db claim vocabulary (CLAIMED/TRANSFERRED) onto jackpot_state here as the
            // last line of defence: raw casino states must never be persisted verbatim.
            String state =
                    mapCasinoJackpotClaimState(result == null ? null : result.jackpotState());
            if ("JACKPOT_UNKNOWN_FROZEN".equals(state)) {
                counts[10]++;
            } else {
                counts[9]++;
            }
            try (PreparedStatement ps =
                    c.prepareStatement(
                            "UPDATE slot_spins SET jackpot_state=?, jackpot_op_id=COALESCE(?, jackpot_op_id), "
                                    + "jackpot_minor=COALESCE(?, jackpot_minor), updated_ms=? "
                                    + "WHERE spin_id=? AND jackpot_state='STARTED'")) {
                ps.setString(1, state);
                ps.setString(2, result == null ? null : result.opId());
                if (result == null || result.jackpotMinor() == null) {
                    ps.setNull(3, java.sql.Types.INTEGER);
                } else {
                    ps.setLong(3, result.jackpotMinor());
                }
                ps.setLong(4, System.currentTimeMillis());
                ps.setString(5, row.spinId());
                ps.executeUpdate();
            }
        }
        long boot = currentBootGeneration;
        counts[10] +=
                execUpdateParams(
                        c,
                        "UPDATE slot_spins SET jackpot_state='JACKPOT_UNKNOWN_FROZEN', updated_ms=? "
                                + "WHERE state='SETTLED_TICKET_EVALUATED' AND stats_recorded=1 "
                                + "AND jackpot_required=1 AND jackpot_state='NOT_STARTED' AND boot_generation < ?",
                        System.currentTimeMillis(), boot);
    }

    // ---- derived companion keys / fingerprints (design contract 4.4) ----

    public static String derivedChargeIdemKey(String playerUuid, String requestId) {
        return "gacha-c2s-pay:" + SlotFingerprintSpec.sha256Hex(playerUuid + "|" + requestId);
    }

    public static String derivedTicketAttemptId(String playerUuid, String requestId) {
        return "gacha-c2s-tkt:" + SlotFingerprintSpec.sha256Hex(playerUuid + "|" + requestId);
    }

    public static String derivedConfirmIdempotencyKey(String playerUuid, String requestId) {
        return "gacha-c2s-cfm:" + SlotFingerprintSpec.sha256Hex(playerUuid + "|" + requestId);
    }

    public static String derivedClaimAttemptId(String playerUuid, String requestId) {
        return "gacha-c2s-clm:" + SlotFingerprintSpec.sha256Hex(playerUuid + "|" + requestId);
    }

    public static String requestFingerprint(
            String action, String rarity, int count, String sessionId, long sessionVersion,
            long totalCostMinor) {
        return GachaWireCodec.requestFingerprint(
                action, rarity, count, sessionId, sessionVersion, totalCostMinor);
    }

    public static boolean isDurableCompanionAction(String action) {
        return action != null
                && (action.equals("PULL_COIN")
                        || action.equals("OPEN_TICKET")
                        || action.equals("OPEN_MULTI")
                        || action.equals("BUY_TICKET")
                        || action.equals("CONFIRM_SESSION")
                        || action.equals("CLAIM")
                        || action.startsWith("REROLL_"));
    }

    public static String businessFingerprint(
            String attemptId, String playerUuid, String actionKind, String periodId, int ticketQty,
            int unitPriceMinor, String sessionId, long sessionVersion) {
        String raw =
                attemptId + "|" + playerUuid + "|" + actionKind + "|" + (periodId == null ? "" : periodId)
                        + "|" + ticketQty + "|" + unitPriceMinor + "|" + (sessionId == null ? "" : sessionId)
                        + "|" + sessionVersion;
        return SlotFingerprintSpec.sha256Hex(raw);
    }

    // ---- drop pity ----

    public Optional<DropPityCounter> getDropPityCounter(UUID playerUuid, GachaDropPitySource source) {
        synchronized (dbLock) {
            try {
                return getDropPityCounterLocked(connectionLocked(), playerUuid, source);
            } catch (SQLException ex) {
                throw new IllegalStateException("drop pity read failed", ex);
            }
        }
    }

    static Optional<DropPityCounter> getDropPityCounterLocked(
            Connection c, UUID playerUuid, GachaDropPitySource source) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT player_uuid, source_id, miss_streak, updated_ms, config_generation "
                                + "FROM drop_pity_counters WHERE player_uuid=? AND source_id=?")) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, source.sourceId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(
                        new DropPityCounter(
                                UUID.fromString(rs.getString(1)), rs.getString(2), rs.getInt(3),
                                rs.getLong(4), rs.getLong(5)));
            }
        }
    }

    public int getMissStreak(UUID playerUuid, GachaDropPitySource source) {
        return getDropPityCounter(playerUuid, source).map(DropPityCounter::missStreak).orElse(0);
    }

    public void setMissStreak(
            UUID playerUuid, GachaDropPitySource source, int streak, long configGeneration) {
        synchronized (dbLock) {
            try {
                setMissStreakLocked(
                        connectionLocked(), playerUuid, source, Math.max(0, streak), configGeneration);
            } catch (SQLException ex) {
                throw new IllegalStateException("drop pity write failed", ex);
            }
        }
    }

    static void setMissStreakLocked(
            Connection c, UUID playerUuid, GachaDropPitySource source, int streak,
            long configGeneration) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO drop_pity_counters(player_uuid, source_id, miss_streak, updated_ms, "
                                + "config_generation) VALUES(?,?,?,?,?) "
                                + "ON CONFLICT(player_uuid, source_id) DO UPDATE SET "
                                + "miss_streak=excluded.miss_streak, updated_ms=excluded.updated_ms, "
                                + "config_generation=excluded.config_generation")) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, source.sourceId());
            ps.setInt(3, streak);
            ps.setLong(4, System.currentTimeMillis());
            ps.setLong(5, configGeneration);
            ps.executeUpdate();
        }
    }

    public void incrementMetric(GachaDropPitySource source, String outcomeCategory) {
        synchronized (dbLock) {
            try {
                incrementMetricLocked(connectionLocked(), source, outcomeCategory);
            } catch (SQLException ex) {
                throw new IllegalStateException("drop pity metric write failed", ex);
            }
        }
    }

    static void incrementMetricLocked(Connection c, GachaDropPitySource source, String category)
            throws SQLException {
        incrementMetricLocked(c, source.sourceId(), category);
    }

    static void incrementMetricLocked(Connection c, String sourceId, String category) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO drop_pity_metrics(source_id, outcome_category, count, updated_ms) "
                                + "VALUES(?,?,1,?) ON CONFLICT(source_id, outcome_category) DO UPDATE SET "
                                + "count=count+1, updated_ms=excluded.updated_ms")) {
            ps.setString(1, sourceId);
            ps.setString(2, category);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    /**
     * Design 5.1 evaluation in one transaction. Callers pass only eligible attempts. {@code
     * pityRarity} is granted (once) when the pity fires; natural rarities are preserved verbatim.
     */
    public DropPityEvaluation evaluateDropPityTx(
            UUID playerUuid,
            GachaDropPitySource source,
            String dedupKey,
            String subSource,
            List<String> naturalRarities,
            String pityRarity,
            int threshold,
            long configGeneration) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(
                        c,
                        conn ->
                                evaluateDropPityTx(
                                        conn, playerUuid, source, dedupKey, subSource, naturalRarities,
                                        pityRarity, threshold, configGeneration));
            } catch (SQLException ex) {
                throw new IllegalStateException("drop pity evaluation failed", ex);
            }
        }
    }

    public DropPityEvaluation evaluateDropPityTx(
            Connection conn,
            UUID playerUuid,
            GachaDropPitySource source,
            String dedupKey,
            String subSource,
            List<String> naturalRarities,
            String pityRarity,
            int threshold,
            long configGeneration) throws SQLException {
        Objects.requireNonNull(conn, "conn");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(source, "source");
        String dedup = dedupKey == null || dedupKey.isBlank() ? UUID.randomUUID().toString() : dedupKey;
        String existing = singleText(conn, "SELECT attempt_id FROM drop_attempts WHERE dedup_key=?", dedup);
        int streakBefore = getDropPityCounterLocked(conn, playerUuid, source).map(DropPityCounter::missStreak).orElse(0);
        if (existing != null) {
            return new DropPityEvaluation(true, false, streakBefore, streakBefore, List.of(), "DUPLICATE_IGNORED");
        }
        List<String> natural = naturalRarities == null ? List.of() : List.copyOf(naturalRarities);
        boolean pity;
        int streakAfter;
        List<String> granted;
        String category;
        if (threshold <= 0) {
            pity = false;
            streakAfter = streakBefore;
            granted = natural;
            category = "INVALID_THRESHOLD";
        } else if (!natural.isEmpty()) {
            pity = false;
            streakAfter = 0;
            granted = natural;
            category = "NATURAL_HIT";
            setMissStreakLocked(conn, playerUuid, source, 0, configGeneration);
        } else {
            int next = streakBefore + 1;
            if (next >= threshold) {
                pity = true;
                streakAfter = 0;
                granted = pityRarity == null || pityRarity.isBlank() ? List.of() : List.of(pityRarity);
                category = "PITY_HIT";
            } else {
                pity = false;
                streakAfter = next;
                granted = List.of();
                category = "MISS";
            }
            setMissStreakLocked(conn, playerUuid, source, streakAfter, configGeneration);
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO drop_attempts(attempt_id, dedup_key, player_uuid, source_id, sub_source, "
                                + "outcome_category, natural_rarities_json, pity_triggered, threshold_applied, "
                                + "miss_streak_before, miss_streak_after, config_generation, created_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, dedup);
            ps.setString(3, playerUuid.toString());
            ps.setString(4, source.sourceId());
            ps.setString(5, subSource);
            ps.setString(6, category);
            ps.setString(7, toJsonArray(natural));
            ps.setInt(8, pity ? 1 : 0);
            ps.setInt(9, threshold);
            ps.setInt(10, streakBefore);
            ps.setInt(11, streakAfter);
            ps.setLong(12, configGeneration);
            ps.setLong(13, System.currentTimeMillis());
            ps.executeUpdate();
        }
        return new DropPityEvaluation(false, pity, streakBefore, streakAfter, granted, category);
    }

    // ---- chest claims ----

    public boolean tryInsertChestClaims(List<ChestClaimRow> claims) {
        if (claims == null || claims.isEmpty()) {
            return false;
        }
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(
                        c,
                        conn -> {
                            for (ChestClaimRow row : claims) {
                                try (PreparedStatement ps =
                                        conn.prepareStatement(
                                                "INSERT INTO chest_claims(player_uuid, world_uuid, x, y, z, "
                                                        + "canonical_coords, attempt_id, provenance_token, created_ms) "
                                                        + "VALUES(?,?,?,?,?,?,?,?,?)")) {
                                    ps.setString(1, row.playerUuid().toString());
                                    ps.setString(2, row.worldUuid().toString());
                                    ps.setInt(3, row.x());
                                    ps.setInt(4, row.y());
                                    ps.setInt(5, row.z());
                                    ps.setString(6, row.canonicalCoords());
                                    ps.setString(7, row.attemptId());
                                    ps.setString(8, row.provenanceToken());
                                    ps.setLong(9, row.createdMs() == 0 ? System.currentTimeMillis() : row.createdMs());
                                    ps.executeUpdate();
                                }
                            }
                            return true;
                        });
            } catch (SQLException ex) {
                return false;
            }
        }
    }

    public boolean hasChestClaim(UUID playerUuid, UUID worldUuid, int x, int y, int z) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT 1 FROM chest_claims WHERE player_uuid=? AND world_uuid=? AND x=? AND y=? AND z=?")) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, worldUuid.toString());
                ps.setInt(3, x);
                ps.setInt(4, y);
                ps.setInt(5, z);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("chest claim read failed", ex);
            }
        }
    }

    // ---- ticket consumptions ----

    public void insertTicketConsumptionReserved(TicketConsumptionRow row) {
        synchronized (dbLock) {
            try {
                insertTicketConsumptionReservedLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("ticket consumption reserve failed", ex);
            }
        }
    }

    private static void bindTicketConsumptionReserved(PreparedStatement ps, TicketConsumptionRow r)
            throws SQLException {
        long now = System.currentTimeMillis();
        ps.setString(1, r.attemptId());
        ps.setString(2, r.playerUuid());
        ps.setString(3, r.pullMode());
        ps.setString(4, r.rarity());
        ps.setInt(5, r.requestedCount());
        ps.setInt(6, r.verifiedConsumed());
        ps.setString(7, r.beforeSlotFingerprintsJson());
        ps.setString(8, r.afterSlotFingerprintsJson());
        ps.setString(9, r.expectedMarker());
        ps.setString(10, r.playerdataPath());
        ps.setString(11, r.playerdataSha256After());
        ps.setLong(12, r.configGeneration());
        ps.setString(13, r.state() == null || r.state().isBlank() ? "RESERVED" : r.state());
        ps.setLong(14, r.createdMs() == 0 ? now : r.createdMs());
        ps.setLong(15, r.updatedMs() == 0 ? now : r.updatedMs());
    }

    public Optional<TicketConsumptionRow> getTicketConsumption(String attemptId) {
        synchronized (dbLock) {
            try {
                return getTicketConsumptionLocked(connectionLocked(), attemptId);
            } catch (SQLException ex) {
                throw new IllegalStateException("ticket consumption read failed", ex);
            }
        }
    }

    static Optional<TicketConsumptionRow> getTicketConsumptionLocked(Connection c, String attemptId)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement("SELECT * FROM ticket_consumptions WHERE attempt_id=?")) {
            ps.setString(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(
                        new TicketConsumptionRow(
                                rs.getString("attempt_id"), rs.getString("player_uuid"),
                                rs.getString("pull_mode"), rs.getString("rarity"),
                                rs.getInt("requested_count"), rs.getInt("verified_consumed"),
                                rs.getString("before_slot_fingerprints_json"),
                                rs.getString("after_slot_fingerprints_json"),
                                rs.getString("expected_marker"), rs.getString("playerdata_path"),
                                rs.getString("playerdata_sha256_after"), rs.getLong("config_generation"),
                                rs.getString("state"), rs.getLong("created_ms"), rs.getLong("updated_ms")));
            }
        }
    }

    public boolean transitionTicketConsumption(
            String attemptId, String expectedState, String newState, Integer verifiedConsumed,
            String afterFingerprintsJson, String playerdataPath, String playerdataSha256After) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    boolean moved =
                                            transitionTicketConsumptionLocked(
                                                    conn, attemptId, expectedState, newState, verifiedConsumed,
                                                    afterFingerprintsJson, playerdataPath, playerdataSha256After);
                                    if (!moved) {
                                        return false;
                                    }
                                    String ack =
                                            switch (newState == null ? "" : newState) {
                                                case "FULFILLED" -> "OK";
                                                case "NOT_CONSUMED", "NOT_CONSUMED_RECHECK_FAILED" ->
                                                        "REJECTED_DEFINITIVE";
                                                case "CONSUMPTION_UNKNOWN_FROZEN" -> "FROZEN";
                                                default -> null;
                                            };
                                    if (ack != null) {
                                        updateCompanionAckByTargetLocked(conn, attemptId, null, ack);
                                    }
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("ticket consumption transition failed", ex);
            }
        }
    }

    public boolean hasUnresolvedTicketConsumption(UUID playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT 1 FROM ticket_consumptions WHERE player_uuid=? AND "
                                            + "state IN ('RESERVED','CONSUMPTION_UNKNOWN_FROZEN') LIMIT 1")) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("ticket consumption lock check failed", ex);
            }
        }
    }

    // ---- delivery entitlements ----

    public void insertDeliveryEntitlement(DeliveryEntitlementRow row) {
        synchronized (dbLock) {
            try {
                insertDeliveryLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery entitlement insert failed", ex);
            }
        }
    }

    static void insertDeliveryLocked(Connection c, DeliveryEntitlementRow r) throws SQLException {
        long now = System.currentTimeMillis();
        // Direct owner is mandatory: callers populate playerUuid; a blank owner is backfilled from
        // the parent linkage inside this TX so no creation site can persist an ownerless row that
        // is resolvable at insert time.
        String owner = resolveDeliveryOwnerLocked(c, r);
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO delivery_entitlements(delivery_id, idempotency_key, attempt_id, "
                                + "payment_attempt_id, player_uuid, parent_kind, parent_attempt_or_session_id, is_free_child, "
                                + "expected_qty, confirmed_delivered_qty, confirmed_undelivered_qty, unknown_qty, "
                                + "dispatched_qty, prev_state, delivery_gen, delivery_attempt_id, expected_marker, "
                                + "before_slot_fingerprints_json, after_slot_fingerprints_json, playerdata_path, "
                                + "playerdata_sha256_before, playerdata_sha256_after, item_bytes, state, "
                                + "channel_evidence, created_ms, updated_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, r.deliveryId());
            ps.setString(2, r.idempotencyKey());
            ps.setString(3, r.attemptId());
            ps.setString(4, r.paymentAttemptId());
            ps.setString(5, owner);
            ps.setString(6, r.parentKind());
            ps.setString(7, r.parentAttemptOrSessionId());
            ps.setInt(8, r.freeChild() ? 1 : 0);
            ps.setInt(9, r.expectedQty());
            ps.setInt(10, r.confirmedDeliveredQty());
            ps.setInt(11, r.confirmedUndeliveredQty());
            ps.setInt(12, r.unknownQty());
            ps.setInt(13, r.dispatchedQty());
            ps.setString(14, r.prevState());
            ps.setLong(15, r.deliveryGen());
            ps.setString(16, r.deliveryAttemptId());
            ps.setString(17, r.expectedMarker());
            ps.setString(18, r.beforeSlotFingerprintsJson());
            ps.setString(19, r.afterSlotFingerprintsJson());
            ps.setString(20, r.playerdataPath());
            ps.setString(21, r.playerdataSha256Before());
            ps.setString(22, r.playerdataSha256After());
            if (r.itemBytes() == null) {
                ps.setNull(23, java.sql.Types.BLOB);
            } else {
                ps.setBytes(23, r.itemBytes());
            }
            ps.setString(24, r.state() == null || r.state().isBlank() ? "PENDING_DELIVERY" : r.state());
            ps.setString(25, r.channelEvidence());
            ps.setLong(26, r.createdMs() == 0 ? now : r.createdMs());
            ps.setLong(27, r.updatedMs() == 0 ? now : r.updatedMs());
            ps.executeUpdate();
        }
    }

    private static String queryPlayerUuidLocked(Connection c, String sql, String param)
            throws SQLException {
        if (param == null || param.isBlank()) {
            return null;
        }
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /**
     * Owner resolution for a delivery row: direct {@code player_uuid} first, then the indirect
     * parent linkage (PLAYER_DELIVERY parent, payment attempt, ticket consumption, session, slot
     * spin). Returns {@code ""} when nothing resolves (legacy rows whose parents are gone).
     */
    static String resolveDeliveryOwnerLocked(Connection c, DeliveryEntitlementRow r)
            throws SQLException {
        if (r == null) {
            return "";
        }
        if (r.playerUuid() != null && !r.playerUuid().isBlank()) {
            return r.playerUuid();
        }
        if ("PLAYER_DELIVERY".equals(r.parentKind())
                && r.parentAttemptOrSessionId() != null
                && !r.parentAttemptOrSessionId().isBlank()) {
            return r.parentAttemptOrSessionId();
        }
        String owner =
                queryPlayerUuidLocked(
                        c,
                        "SELECT player_uuid FROM payment_attempts WHERE attempt_id=?",
                        r.paymentAttemptId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        owner =
                queryPlayerUuidLocked(
                        c,
                        "SELECT player_uuid FROM ticket_consumptions WHERE attempt_id=?",
                        r.attemptId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        owner =
                queryPlayerUuidLocked(
                        c,
                        "SELECT player_uuid FROM gacha_sessions WHERE session_id=?",
                        r.parentAttemptOrSessionId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        owner =
                queryPlayerUuidLocked(
                        c,
                        "SELECT player_uuid FROM slot_spins WHERE spin_id=?",
                        r.parentAttemptOrSessionId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        owner =
                queryPlayerUuidLocked(
                        c, "SELECT player_uuid FROM slot_spins WHERE spin_id=?", r.attemptId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        owner =
                queryPlayerUuidLocked(
                        c,
                        "SELECT player_uuid FROM payment_attempts WHERE attempt_id=?",
                        r.parentAttemptOrSessionId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        owner =
                queryPlayerUuidLocked(
                        c,
                        "SELECT player_uuid FROM ticket_consumptions WHERE attempt_id=?",
                        r.parentAttemptOrSessionId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        owner =
                queryPlayerUuidLocked(
                        c,
                        "SELECT player_uuid FROM gacha_sessions WHERE player_uuid=?",
                        r.parentAttemptOrSessionId());
        if (owner != null && !owner.isBlank()) {
            return owner;
        }
        return "";
    }

    /** Resolves the owning player UUID string for a delivery (direct column, then indirect). */
    public Optional<String> resolveDeliveryOwnerPlayerUuid(String deliveryId) {
        synchronized (dbLock) {
            try {
                DeliveryEntitlementRow row = getDeliveryByIdLocked(connectionLocked(), deliveryId);
                if (row == null) {
                    return Optional.empty();
                }
                String owner = resolveDeliveryOwnerLocked(connectionLocked(), row);
                return owner == null || owner.isBlank() ? Optional.empty() : Optional.of(owner);
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery owner resolution failed", ex);
            }
        }
    }

    /** Resolves the owning player UUID for a delivery (direct column, then indirect linkage). */
    public Optional<UUID> resolveDeliveryOwnerUuid(String deliveryId) {
        return resolveDeliveryOwnerPlayerUuid(deliveryId)
                .flatMap(
                        text -> {
                            try {
                                return Optional.of(UUID.fromString(text.trim()));
                            } catch (RuntimeException ex) {
                                return Optional.empty();
                            }
                        });
    }

    public Optional<DeliveryEntitlementRow> getDeliveryEntitlement(String deliveryId) {
        synchronized (dbLock) {
            try {
                DeliveryEntitlementRow row = getDeliveryByIdLocked(connectionLocked(), deliveryId);
                return Optional.ofNullable(row);
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery entitlement read failed", ex);
            }
        }
    }

    public Optional<DeliveryEntitlementRow> getDeliveryByIdempotencyKey(String key) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement("SELECT * FROM delivery_entitlements WHERE idempotency_key=?")) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(deliveryFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery entitlement read failed", ex);
            }
        }
    }

    static DeliveryEntitlementRow getDeliveryByIdLocked(Connection c, String deliveryId)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement("SELECT * FROM delivery_entitlements WHERE delivery_id=?")) {
            ps.setString(1, deliveryId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? deliveryFromRs(rs) : null;
            }
        }
    }

    /** Reads the direct owner column; legacy tables without the column yield {@code ""}. */
    private static String deliveryPlayerUuidFromRs(ResultSet rs) {
        try {
            String value = rs.getString("player_uuid");
            return value == null ? "" : value;
        } catch (SQLException ex) {
            return "";
        }
    }

    static DeliveryEntitlementRow deliveryFromRs(ResultSet rs) throws SQLException {
        return new DeliveryEntitlementRow(
                rs.getString("delivery_id"), rs.getString("idempotency_key"), rs.getString("attempt_id"),
                rs.getString("payment_attempt_id"), deliveryPlayerUuidFromRs(rs), rs.getString("parent_kind"),
                rs.getString("parent_attempt_or_session_id"), rs.getInt("is_free_child") == 1,
                rs.getInt("expected_qty"), rs.getInt("confirmed_delivered_qty"),
                rs.getInt("confirmed_undelivered_qty"), rs.getInt("unknown_qty"),
                rs.getInt("dispatched_qty"), rs.getString("prev_state"), rs.getLong("delivery_gen"),
                rs.getString("delivery_attempt_id"), rs.getString("expected_marker"),
                rs.getString("before_slot_fingerprints_json"), rs.getString("after_slot_fingerprints_json"),
                rs.getString("playerdata_path"), rs.getString("playerdata_sha256_before"),
                rs.getString("playerdata_sha256_after"), rs.getBytes("item_bytes"),
                rs.getString("state"), rs.getString("channel_evidence"), rs.getLong("created_ms"),
                rs.getLong("updated_ms"));
    }

    /**
     * Pending/partial entitlements for a player (claim path), oldest first. Ownership resolves
     * through the direct {@code delivery_entitlements.player_uuid} column; rows with an empty
     * owner (legacy) fall back to the indirect parent linkage (PLAYER_DELIVERY parent,
     * ticket-consumption / payment / session / slot-spin parents).
     */
    public List<DeliveryEntitlementRow> listPendingDeliveries(String playerUuid) {
        synchronized (dbLock) {
            List<DeliveryEntitlementRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT d.* FROM delivery_entitlements d WHERE "
                                            + "d.state IN ('PENDING_DELIVERY','PARTIAL_DELIVERED_PAUSED') AND ("
                                            + "d.player_uuid=? "
                                            + "OR (d.parent_kind='PLAYER_DELIVERY' AND d.parent_attempt_or_session_id=?) "
                                            + "OR d.attempt_id IN (SELECT attempt_id FROM ticket_consumptions WHERE player_uuid=?) "
                                            + "OR d.payment_attempt_id IN (SELECT attempt_id FROM payment_attempts WHERE player_uuid=?) "
                                            + "OR d.parent_attempt_or_session_id IN (SELECT session_id FROM gacha_sessions WHERE player_uuid=?) "
                                            + "OR d.parent_attempt_or_session_id IN (SELECT spin_id FROM slot_spins WHERE player_uuid=?) "
                                            + "OR d.attempt_id IN (SELECT spin_id FROM slot_spins WHERE player_uuid=?)) "
                                            + "ORDER BY d.created_ms ASC")) {
                ps.setString(1, playerUuid);
                ps.setString(2, playerUuid);
                ps.setString(3, playerUuid);
                ps.setString(4, playerUuid);
                ps.setString(5, playerUuid);
                ps.setString(6, playerUuid);
                ps.setString(7, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(deliveryFromRs(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery list failed", ex);
            }
            return out;
        }
    }

    /** Design 2.2 step 1: CAS into DELIVERY_DISPATCHED_VERIFYING (unknown must already be 0). */
    public boolean casDispatchDelivery(
            String deliveryId, long expectedGen, String deliveryAttemptId, String expectedMarker,
            String beforeFingerprintsJson, String playerdataPath, String playerdataShaBefore) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "UPDATE delivery_entitlements SET state='DELIVERY_DISPATCHED_VERIFYING', "
                                            + "prev_state=state, dispatched_qty=confirmed_undelivered_qty, "
                                            + "delivery_gen=delivery_gen+1, delivery_attempt_id=?, expected_marker=?, "
                                            + "before_slot_fingerprints_json=?, playerdata_path=?, "
                                            + "playerdata_sha256_before=?, updated_ms=? "
                                            + "WHERE delivery_id=? AND delivery_gen=? "
                                            + "AND state IN ('PENDING_DELIVERY','PARTIAL_DELIVERED_PAUSED') AND unknown_qty=0")) {
                ps.setString(1, deliveryAttemptId);
                ps.setString(2, expectedMarker);
                ps.setString(3, beforeFingerprintsJson);
                ps.setString(4, playerdataPath);
                ps.setString(5, playerdataShaBefore);
                ps.setLong(6, System.currentTimeMillis());
                ps.setString(7, deliveryId);
                ps.setLong(8, expectedGen);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery dispatch CAS failed", ex);
            }
        }
    }

    /** Pre-mutation failure rollback of a dispatch CAS (quantities and unknown unchanged). */
    public boolean casRollBackDispatch(String deliveryId, String deliveryAttemptId) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    int updated;
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "UPDATE delivery_entitlements SET state=prev_state, "
                                                            + "delivery_gen=delivery_gen+1, delivery_attempt_id=NULL, "
                                                            + "dispatched_qty=0, updated_ms=? WHERE delivery_id=? "
                                                            + "AND delivery_attempt_id=? "
                                                            + "AND state='DELIVERY_DISPATCHED_VERIFYING'")) {
                                        ps.setLong(1, System.currentTimeMillis());
                                        ps.setString(2, deliveryId);
                                        ps.setString(3, deliveryAttemptId);
                                        updated = ps.executeUpdate();
                                    }
                                    if (updated != 1) {
                                        return false;
                                    }
                                    updateCompanionAckByTargetLocked(
                                            conn, deliveryId, null, "REJECTED_DEFINITIVE");
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery dispatch rollback failed", ex);
            }
        }
    }

    public boolean applyDeliveryVerification(
            String deliveryId, String deliveryAttemptId, String newState,
            int confirmedDelivered, int confirmedUndelivered, int unknown, int dispatchedQty,
            String afterFingerprintsJson, String playerdataSha256After) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    int updated;
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "UPDATE delivery_entitlements SET state=?, "
                                                            + "confirmed_delivered_qty=?, confirmed_undelivered_qty=?, "
                                                            + "unknown_qty=?, dispatched_qty=?, "
                                                            + "after_slot_fingerprints_json=COALESCE(?, after_slot_fingerprints_json), "
                                                            + "playerdata_sha256_after=COALESCE(?, playerdata_sha256_after), "
                                                            + "updated_ms=? WHERE delivery_id=? AND delivery_attempt_id=? "
                                                            + "AND state='DELIVERY_DISPATCHED_VERIFYING'")) {
                                        ps.setString(1, newState);
                                        ps.setInt(2, confirmedDelivered);
                                        ps.setInt(3, confirmedUndelivered);
                                        ps.setInt(4, unknown);
                                        ps.setInt(5, dispatchedQty);
                                        ps.setString(6, afterFingerprintsJson);
                                        ps.setString(7, playerdataSha256After);
                                        ps.setLong(8, System.currentTimeMillis());
                                        ps.setString(9, deliveryId);
                                        ps.setString(10, deliveryAttemptId);
                                        updated = ps.executeUpdate();
                                    }
                                    if (updated != 1) {
                                        return false;
                                    }
                                    String ack =
                                            switch (newState == null ? "" : newState) {
                                                case "DELIVERED_INVENTORY_VERIFIED",
                                                        "PARTIAL_DELIVERED_PAUSED" -> "OK";
                                                case "DELIVERY_UNKNOWN_FROZEN" -> "FROZEN";
                                                default -> null;
                                            };
                                    if (ack != null) {
                                        updateCompanionAckByTargetLocked(conn, deliveryId, null, ack);
                                    }
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery verification update failed", ex);
            }
        }
    }

    public boolean appendDeliveryEvidence(String deliveryId, String evidence) {
        synchronized (dbLock) {
            try {
                DeliveryEntitlementRow row = getDeliveryByIdLocked(connectionLocked(), deliveryId);
                if (row == null) {
                    return false;
                }
                String next =
                        (row.channelEvidence() == null || row.channelEvidence().isBlank() ? "" : row.channelEvidence() + "\n")
                                + (evidence == null ? "" : evidence);
                try (PreparedStatement ps =
                        connectionLocked()
                                .prepareStatement(
                                        "UPDATE delivery_entitlements SET channel_evidence=?, updated_ms=? "
                                                + "WHERE delivery_id=?")) {
                    ps.setString(1, next);
                    ps.setLong(2, System.currentTimeMillis());
                    ps.setString(3, deliveryId);
                    return ps.executeUpdate() == 1;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery evidence append failed", ex);
            }
        }
    }

    // ---- upside pity ----

    public int getUpsideStreak(UUID playerUuid, String rarity) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT streak FROM gacha_upside_pity WHERE player_uuid=? AND rarity=?")) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, rarity);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("upside pity read failed", ex);
            }
        }
    }

    public void setUpsideStreak(UUID playerUuid, String rarity, int streak, long configGeneration) {
        synchronized (dbLock) {
            setUpsideStreakLocked(connectionLocked(), playerUuid, rarity, streak, configGeneration);
        }
    }

    static void setUpsideStreakLocked(Connection c, UUID playerUuid, String rarity, int streak,
            long configGeneration) {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO gacha_upside_pity(player_uuid, rarity, streak, updated_ms, config_generation) "
                                + "VALUES(?,?,?,?,?) ON CONFLICT(player_uuid, rarity) DO UPDATE SET "
                                + "streak=excluded.streak, updated_ms=excluded.updated_ms, "
                                + "config_generation=excluded.config_generation")) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, rarity);
            ps.setInt(3, Math.max(0, streak));
            ps.setLong(4, System.currentTimeMillis());
            ps.setLong(5, configGeneration);
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new IllegalStateException("upside pity write failed", ex);
        }
    }

    // ---- sessions ----

    public void upsertSession(SessionRow row) {
        synchronized (dbLock) {
            try {
                upsertSessionLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("session upsert failed", ex);
            }
        }
    }

    static void upsertSessionLocked(Connection c, SessionRow r) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO gacha_sessions(player_uuid, session_id, version, origin, legacy_locked, "
                                + "screen_gen, payment_attempt_id, last_reroll_payment_attempt_id, consumption_attempt_id, "
                                + "pity_forced, revealed, reroll_used, free_spin, free_spin_state, "
                                + "parent_attempt_or_session_id, config_generation, prize_bytes, ticket_rarity, level, "
                                + "upside, material_name, enchant_label, enchant_key, created_at_ms, updated_ms, "
                                + "prize_pool_version) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) "
                                + "ON CONFLICT(player_uuid) DO UPDATE SET session_id=excluded.session_id, "
                                + "version=excluded.version, origin=excluded.origin, legacy_locked=excluded.legacy_locked, "
                                + "screen_gen=excluded.screen_gen, payment_attempt_id=excluded.payment_attempt_id, "
                                + "last_reroll_payment_attempt_id=excluded.last_reroll_payment_attempt_id, "
                                + "consumption_attempt_id=excluded.consumption_attempt_id, pity_forced=excluded.pity_forced, "
                                + "revealed=excluded.revealed, reroll_used=excluded.reroll_used, free_spin=excluded.free_spin, "
                                + "free_spin_state=excluded.free_spin_state, "
                                + "parent_attempt_or_session_id=excluded.parent_attempt_or_session_id, "
                                + "config_generation=excluded.config_generation, prize_bytes=excluded.prize_bytes, "
                                + "ticket_rarity=excluded.ticket_rarity, level=excluded.level, upside=excluded.upside, "
                                + "material_name=excluded.material_name, enchant_label=excluded.enchant_label, "
                                + "enchant_key=excluded.enchant_key, created_at_ms=excluded.created_at_ms, "
                                + "updated_ms=excluded.updated_ms, prize_pool_version=excluded.prize_pool_version")) {
            ps.setString(1, r.playerUuid());
            ps.setString(2, r.sessionId());
            ps.setLong(3, r.version());
            ps.setString(4, r.origin());
            ps.setInt(5, r.legacyLocked() ? 1 : 0);
            ps.setLong(6, r.screenGen());
            ps.setString(7, r.paymentAttemptId());
            ps.setString(8, r.lastRerollPaymentAttemptId());
            ps.setString(9, r.consumptionAttemptId());
            ps.setInt(10, r.pityForced() ? 1 : 0);
            ps.setInt(11, r.revealed() ? 1 : 0);
            ps.setInt(12, r.rerollUsed() ? 1 : 0);
            ps.setInt(13, r.freeSpin() ? 1 : 0);
            ps.setString(14, r.freeSpinState());
            ps.setString(15, r.parentAttemptOrSessionId());
            ps.setLong(16, r.configGeneration());
            if (r.prizeBytes() == null) {
                ps.setNull(17, java.sql.Types.BLOB);
            } else {
                ps.setBytes(17, r.prizeBytes());
            }
            ps.setString(18, r.ticketRarity());
            ps.setInt(19, r.level());
            ps.setInt(20, r.upside() ? 1 : 0);
            ps.setString(21, r.materialName());
            ps.setString(22, r.enchantLabel());
            ps.setString(23, r.enchantKey());
            ps.setLong(24, r.createdAtMs());
            ps.setLong(25, r.updatedMs() == 0 ? now : r.updatedMs());
            ps.setInt(26, r.prizePoolVersion());
            ps.executeUpdate();
        }
    }

    public Optional<SessionRow> getSessionByPlayer(String playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked().prepareStatement("SELECT * FROM gacha_sessions WHERE player_uuid=?")) {
                ps.setString(1, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(sessionFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("session read failed", ex);
            }
        }
    }

    public Optional<SessionRow> getSessionById(String sessionId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked().prepareStatement("SELECT * FROM gacha_sessions WHERE session_id=?")) {
                ps.setString(1, sessionId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(sessionFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("session read failed", ex);
            }
        }
    }

    static SessionRow sessionFromRs(ResultSet rs) throws SQLException {
        return new SessionRow(
                rs.getString("player_uuid"), rs.getString("session_id"), rs.getLong("version"),
                rs.getString("origin"), rs.getInt("legacy_locked") == 1, rs.getLong("screen_gen"),
                rs.getString("payment_attempt_id"), rs.getString("last_reroll_payment_attempt_id"),
                rs.getString("consumption_attempt_id"), rs.getInt("pity_forced") == 1,
                rs.getInt("revealed") == 1, rs.getInt("reroll_used") == 1, rs.getInt("free_spin") == 1,
                rs.getString("free_spin_state"), rs.getString("parent_attempt_or_session_id"),
                rs.getLong("config_generation"), rs.getBytes("prize_bytes"), rs.getString("ticket_rarity"),
                rs.getInt("level"), rs.getInt("upside") == 1, rs.getString("material_name"),
                rs.getString("enchant_label"), rs.getString("enchant_key"), rs.getLong("created_at_ms"),
                rs.getLong("updated_ms"), intOrZero(rs, "prize_pool_version"));
    }

    public boolean deleteSession(String playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked().prepareStatement("DELETE FROM gacha_sessions WHERE player_uuid=?")) {
                ps.setString(1, playerUuid);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("session delete failed", ex);
            }
        }
    }

    // ---- payments / refunds ----

    public void insertPaymentAttempt(PaymentAttemptRow row) {
        synchronized (dbLock) {
            try {
                insertPaymentLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("payment attempt insert failed", ex);
            }
        }
    }

    static void insertPaymentLocked(Connection c, PaymentAttemptRow r) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO payment_attempts(attempt_id, player_uuid, action_kind, currency_id, amount_minor, "
                                + "period_id, ticket_qty, unit_price_minor, session_id, session_version, business_fingerprint, "
                                + "charge_idem_key, charge_core_reason, charge_core_payload_hash, charge_control_epoch, "
                                + "charge_expected_legs_json, charge_op_id, charge_status, charge_replay, charge_evidence_json, "
                                + "refund_idem_key, refund_core_reason, refund_core_payload_hash, refund_control_epoch, "
                                + "refund_expected_legs_json, refund_op_id, refund_status, refund_replay, refund_evidence_json, "
                                + "state, created_ms, updated_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, r.attemptId());
            ps.setString(2, r.playerUuid());
            ps.setString(3, r.actionKind());
            ps.setString(4, r.currencyId());
            ps.setLong(5, r.amountMinor());
            ps.setString(6, r.periodId());
            ps.setInt(7, r.ticketQty());
            ps.setInt(8, r.unitPriceMinor());
            ps.setString(9, r.sessionId());
            setLongOrNull(ps, 10, r.sessionVersion());
            ps.setString(11, r.businessFingerprint());
            ps.setString(12, r.chargeIdemKey());
            ps.setString(13, r.chargeCoreReason());
            ps.setString(14, r.chargeCorePayloadHash());
            setLongOrNull(ps, 15, r.chargeControlEpoch());
            ps.setString(16, r.chargeExpectedLegsJson());
            ps.setString(17, r.chargeOpId());
            ps.setString(18, r.chargeStatus());
            setBoolOrNull(ps, 19, r.chargeReplay());
            ps.setString(20, r.chargeEvidenceJson());
            ps.setString(21, r.refundIdemKey());
            ps.setString(22, r.refundCoreReason());
            ps.setString(23, r.refundCorePayloadHash());
            setLongOrNull(ps, 24, r.refundControlEpoch());
            ps.setString(25, r.refundExpectedLegsJson());
            ps.setString(26, r.refundOpId());
            ps.setString(27, r.refundStatus());
            setBoolOrNull(ps, 28, r.refundReplay());
            ps.setString(29, r.refundEvidenceJson());
            ps.setString(30, r.state());
            ps.setLong(31, r.createdMs() == 0 ? now : r.createdMs());
            ps.setLong(32, r.updatedMs() == 0 ? now : r.updatedMs());
            ps.executeUpdate();
        }
    }

    public Optional<PaymentAttemptRow> getPaymentAttempt(String attemptId) {
        synchronized (dbLock) {
            try {
                return getPaymentLocked(connectionLocked(), attemptId);
            } catch (SQLException ex) {
                throw new IllegalStateException("payment attempt read failed", ex);
            }
        }
    }

    static Optional<PaymentAttemptRow> getPaymentLocked(Connection c, String attemptId) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement("SELECT * FROM payment_attempts WHERE attempt_id=?")) {
            ps.setString(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(paymentFromRs(rs)) : Optional.empty();
            }
        }
    }

    static PaymentAttemptRow paymentFromRs(ResultSet rs) throws SQLException {
        return new PaymentAttemptRow(
                rs.getString("attempt_id"), rs.getString("player_uuid"), rs.getString("action_kind"),
                rs.getString("currency_id"), rs.getLong("amount_minor"), rs.getString("period_id"),
                rs.getInt("ticket_qty"), rs.getInt("unit_price_minor"), rs.getString("session_id"),
                longOrNull(rs, "session_version"), rs.getString("business_fingerprint"),
                rs.getString("charge_idem_key"), rs.getString("charge_core_reason"),
                rs.getString("charge_core_payload_hash"), longOrNull(rs, "charge_control_epoch"),
                rs.getString("charge_expected_legs_json"), rs.getString("charge_op_id"),
                rs.getString("charge_status"), boolOrNull(rs, "charge_replay"),
                rs.getString("charge_evidence_json"), rs.getString("refund_idem_key"),
                rs.getString("refund_core_reason"), rs.getString("refund_core_payload_hash"),
                longOrNull(rs, "refund_control_epoch"), rs.getString("refund_expected_legs_json"),
                rs.getString("refund_op_id"), rs.getString("refund_status"),
                boolOrNull(rs, "refund_replay"), rs.getString("refund_evidence_json"),
                rs.getString("state"), rs.getLong("created_ms"), rs.getLong("updated_ms"));
    }

    public boolean transitionPaymentState(String attemptId, String expectedState, String newState) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "UPDATE payment_attempts SET state=?, updated_ms=? "
                                            + "WHERE attempt_id=? AND state=?")) {
                ps.setString(1, newState);
                ps.setLong(2, System.currentTimeMillis());
                ps.setString(3, attemptId);
                ps.setString(4, expectedState);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("payment state transition failed", ex);
            }
        }
    }

    public boolean hasNonTerminalPayment(UUID playerUuid) {
        synchronized (dbLock) {
            try {
                return hasNonTerminalPaymentLocked(connectionLocked(), playerUuid);
            } catch (SQLException ex) {
                throw new IllegalStateException("payment lock check failed", ex);
            }
        }
    }

    static boolean hasNonTerminalPaymentLocked(Connection c, UUID playerUuid) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT 1 FROM payment_attempts WHERE player_uuid=? AND state IN "
                                + "('PENDING_CHARGE','CHARGE_CONFIRMED_PENDING_FULFILL','CHARGE_UNKNOWN_FROZEN',"
                                + "'CHARGE_CONFIRMED_UNFULFILLED_FROZEN','REFUND_PENDING','REFUND_UNKNOWN_FROZEN',"
                                + "'FROZEN_AWAITING_CORE_RECONCILE','LEDGER_CONTRADICTION_FROZEN') LIMIT 1")) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    public void insertRefundHistory(RefundHistoryRow row) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "INSERT INTO refund_attempt_history(attempt_id, refund_seq, refund_idem_key, "
                                            + "player_uuid, amount_minor, currency_id, refund_core_reason, "
                                            + "refund_core_payload_hash, refund_control_epoch, refund_expected_legs_json, "
                                            + "business_fingerprint, boot_generation, reserved_ms) "
                                            + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, row.attemptId());
                ps.setLong(2, row.refundSeq());
                ps.setString(3, row.refundIdemKey());
                ps.setString(4, row.playerUuid());
                ps.setLong(5, row.amountMinor());
                ps.setString(6, row.currencyId());
                ps.setString(7, row.refundCoreReason());
                ps.setString(8, row.refundCorePayloadHash());
                setLongOrNull(ps, 9, row.refundControlEpoch());
                ps.setString(10, row.refundExpectedLegsJson());
                ps.setString(11, row.businessFingerprint());
                ps.setLong(12, row.bootGeneration());
                ps.setLong(13, row.reservedMs());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("refund history insert failed", ex);
            }
        }
    }

    public void insertRefundEvidence(RefundEvidenceRow row) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "INSERT INTO refund_attempt_evidence(evidence_id, attempt_id, refund_seq, "
                                            + "event_kind, status, error_code, op_id, replay, evidence_json, "
                                            + "boot_generation, created_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, row.evidenceId());
                ps.setString(2, row.attemptId());
                ps.setLong(3, row.refundSeq());
                ps.setString(4, row.eventKind());
                ps.setString(5, row.status());
                ps.setString(6, row.errorCode());
                ps.setString(7, row.opId());
                setBoolOrNull(ps, 8, row.replay());
                ps.setString(9, row.evidenceJson());
                ps.setLong(10, row.bootGeneration());
                ps.setLong(11, row.createdMs());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("refund evidence insert failed", ex);
            }
        }
    }

    public List<RefundHistoryRow> listRefundHistory(String attemptId) {
        synchronized (dbLock) {
            List<RefundHistoryRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM refund_attempt_history WHERE attempt_id=? ORDER BY refund_seq")) {
                ps.setString(1, attemptId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(
                                new RefundHistoryRow(
                                        rs.getString("attempt_id"), rs.getLong("refund_seq"),
                                        rs.getString("refund_idem_key"), rs.getString("player_uuid"),
                                        rs.getLong("amount_minor"), rs.getString("currency_id"),
                                        rs.getString("refund_core_reason"),
                                        rs.getString("refund_core_payload_hash"),
                                        longOrNull(rs, "refund_control_epoch"),
                                        rs.getString("refund_expected_legs_json"),
                                        rs.getString("business_fingerprint"),
                                        rs.getLong("boot_generation"), rs.getLong("reserved_ms")));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("refund history read failed", ex);
            }
            return List.copyOf(out);
        }
    }

    public List<RefundEvidenceRow> listRefundHistoryEvidence(String attemptId) {
        synchronized (dbLock) {
            List<RefundEvidenceRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM refund_attempt_evidence WHERE attempt_id=? ORDER BY created_ms, refund_seq")) {
                ps.setString(1, attemptId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(
                                new RefundEvidenceRow(
                                        rs.getString("evidence_id"), rs.getString("attempt_id"),
                                        rs.getLong("refund_seq"), rs.getString("event_kind"),
                                        rs.getString("status"), rs.getString("error_code"),
                                        rs.getString("op_id"), boolOrNull(rs, "replay"),
                                        rs.getString("evidence_json"),
                                        rs.getLong("boot_generation"), rs.getLong("created_ms")));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("refund evidence list failed", ex);
            }
            return List.copyOf(out);
        }
    }

    public boolean hasConfirmedRefundEvidence(String attemptId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT 1 FROM refund_attempt_evidence WHERE attempt_id=? "
                                            + "AND status='COMMITTED' AND (replay IS NULL OR replay=0) LIMIT 1")) {
                ps.setString(1, attemptId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("refund evidence read failed", ex);
            }
        }
    }

    // ---- companion request ledger ----

    public void insertCompanionRequestPending(CompanionRequestRow row) {
        synchronized (dbLock) {
            try {
                insertCompanionPendingLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("companion request insert failed", ex);
            }
        }
    }

    static void insertCompanionPendingLocked(Connection c, CompanionRequestRow r) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO companion_request_ledger(player_uuid, request_id, connection_epoch, "
                                + "screen_gen, action_type, request_fingerprint, target_record_id, ack_status, "
                                + "result_summary_json, created_ms, updated_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, r.playerUuid());
            ps.setString(2, r.requestId());
            ps.setLong(3, r.connectionEpoch());
            ps.setLong(4, r.screenGen());
            ps.setString(5, r.actionType());
            ps.setString(6, r.requestFingerprint());
            ps.setString(7, r.targetRecordId());
            ps.setString(8, r.ackStatus() == null || r.ackStatus().isBlank() ? "PENDING" : r.ackStatus());
            ps.setString(9, r.resultSummaryJson());
            ps.setLong(10, r.createdMs() == 0 ? now : r.createdMs());
            ps.setLong(11, r.updatedMs() == 0 ? now : r.updatedMs());
            ps.executeUpdate();
        }
    }

    public Optional<CompanionRequestRow> getCompanionRequest(String playerUuid, String requestId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM companion_request_ledger WHERE player_uuid=? AND request_id=?")) {
                ps.setString(1, playerUuid);
                ps.setString(2, requestId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(companionFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("companion request read failed", ex);
            }
        }
    }

    static CompanionRequestRow companionFromRs(ResultSet rs) throws SQLException {
        return new CompanionRequestRow(
                rs.getString("player_uuid"), rs.getString("request_id"), rs.getLong("connection_epoch"),
                rs.getLong("screen_gen"), rs.getString("action_type"), rs.getString("request_fingerprint"),
                rs.getString("target_record_id"), rs.getString("ack_status"),
                rs.getString("result_summary_json"), rs.getLong("created_ms"), rs.getLong("updated_ms"));
    }

    public boolean updateCompanionAck(
            String playerUuid, String requestId, String expectedStatus, String newStatus,
            String resultSummaryJson) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "UPDATE companion_request_ledger SET ack_status=?, "
                                            + "result_summary_json=COALESCE(?, result_summary_json), updated_ms=? "
                                            + "WHERE player_uuid=? AND request_id=? AND ack_status=?")) {
                ps.setString(1, newStatus);
                ps.setString(2, resultSummaryJson);
                ps.setLong(3, System.currentTimeMillis());
                ps.setString(4, playerUuid);
                ps.setString(5, requestId);
                ps.setString(6, expectedStatus);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("companion ack update failed", ex);
            }
        }
    }

    // ---- slot spins ----

    public void insertSlotSpin(SlotSpinRow row) {
        synchronized (dbLock) {
            try {
                insertSlotSpinLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("slot spin insert failed", ex);
            }
        }
    }

    static void insertSlotSpinLocked(Connection c, SlotSpinRow r) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO slot_spins(spin_id, hold_idem_key, hold_op_id, boot_generation, player_uuid, "
                                + "currency_id, stake_minor, control_epoch, business_day_key, config_generation, "
                                + "wager_reservation_id, slot_luck_active, min_stake_minor, streak_at_start, hold_state, "
                                + "coin_win, profit_minor, hold_settlement_kind, hold_settle_idem_key, hold_settle_op_id, "
                                + "hold_settle_state, win_transfer_required, win_transfer_minor, win_transfer_idem_key, "
                                + "win_transfer_op_id, win_transfer_state, stats_recorded, round_stats_snapshot, "
                                + "jackpot_required, jackpot_slice_bps, jackpot_min_claim_minor, jackpot_minor, "
                                + "jackpot_idem_key, jackpot_op_id, jackpot_state, ticket_eligible, natural_tickets_json, "
                                + "pity_evaluated_ticket_rarity, ticket_count_to_grant, state, created_ms, updated_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            bindSlotSpin(ps, r, now);
            ps.executeUpdate();
        }
    }

    private static void bindSlotSpin(PreparedStatement ps, SlotSpinRow r, long now) throws SQLException {
        int i = 1;
        ps.setString(i++, r.spinId());
        ps.setString(i++, r.holdIdemKey());
        ps.setString(i++, r.holdOpId());
        ps.setLong(i++, r.bootGeneration());
        ps.setString(i++, r.playerUuid());
        ps.setString(i++, r.currencyId());
        ps.setLong(i++, r.stakeMinor());
        setLongOrNull(ps, i++, r.controlEpoch());
        ps.setString(i++, r.businessDayKey());
        ps.setLong(i++, r.configGeneration());
        ps.setString(i++, r.wagerReservationId());
        ps.setInt(i++, r.slotLuckActive() ? 1 : 0);
        ps.setLong(i++, r.minStakeMinor());
        ps.setInt(i++, r.streakAtStart());
        ps.setString(i++, r.holdState() == null || r.holdState().isBlank() ? "NOT_STARTED" : r.holdState());
        ps.setInt(i++, r.coinWin() ? 1 : 0);
        ps.setLong(i++, r.profitMinor());
        ps.setString(i++, r.holdSettlementKind());
        ps.setString(i++, r.holdSettleIdemKey());
        ps.setString(i++, r.holdSettleOpId());
        ps.setString(i++, r.holdSettleState() == null || r.holdSettleState().isBlank() ? "NOT_STARTED" : r.holdSettleState());
        ps.setInt(i++, r.winTransferRequired() ? 1 : 0);
        ps.setLong(i++, r.winTransferMinor());
        ps.setString(i++, r.winTransferIdemKey());
        ps.setString(i++, r.winTransferOpId());
        ps.setString(i++, r.winTransferState() == null || r.winTransferState().isBlank() ? "NOT_STARTED" : r.winTransferState());
        ps.setInt(i++, r.statsRecorded() ? 1 : 0);
        ps.setString(i++, r.roundStatsSnapshot());
        ps.setInt(i++, r.jackpotRequired() ? 1 : 0);
        ps.setInt(i++, r.jackpotSliceBps());
        ps.setLong(i++, r.jackpotMinClaimMinor());
        setLongOrNull(ps, i++, r.jackpotMinor());
        ps.setString(i++, r.jackpotIdemKey());
        ps.setString(i++, r.jackpotOpId());
        ps.setString(i++, r.jackpotState() == null || r.jackpotState().isBlank() ? "NOT_STARTED" : r.jackpotState());
        ps.setInt(i++, r.ticketEligible() ? 1 : 0);
        ps.setString(i++, r.naturalTicketsJson());
        ps.setString(i++, r.pityEvaluatedTicketRarity());
        ps.setInt(i++, r.ticketCountToGrant());
        ps.setString(i++, r.state());
        ps.setLong(i++, r.createdMs() == 0 ? now : r.createdMs());
        ps.setLong(i, r.updatedMs() == 0 ? now : r.updatedMs());
    }

    /** PRE_HOLD spin + RESERVED wager hold in one caller transaction (design 5.4 leg 1). */
    public void insertSlotPreHoldTx(Connection conn, SlotSpinRow spin, WagerHoldRow hold)
            throws SQLException {
        insertSlotSpinLocked(conn, spin);
        insertWagerHoldLocked(conn, hold);
    }

    public Optional<SlotSpinRow> getSlotSpin(String spinId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked().prepareStatement("SELECT * FROM slot_spins WHERE spin_id=?")) {
                ps.setString(1, spinId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(slotFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("slot spin read failed", ex);
            }
        }
    }

    static SlotSpinRow slotFromRs(ResultSet rs) throws SQLException {
        return new SlotSpinRow(
                rs.getString("spin_id"), rs.getString("hold_idem_key"), rs.getString("hold_op_id"),
                rs.getLong("boot_generation"), rs.getString("player_uuid"), rs.getString("currency_id"),
                rs.getLong("stake_minor"), longOrNull(rs, "control_epoch"),
                rs.getString("business_day_key"), rs.getLong("config_generation"),
                rs.getString("wager_reservation_id"), rs.getInt("slot_luck_active") == 1,
                rs.getLong("min_stake_minor"), rs.getInt("streak_at_start"), rs.getString("hold_state"),
                rs.getInt("coin_win") == 1, rs.getLong("profit_minor"), rs.getString("hold_settlement_kind"),
                rs.getString("hold_settle_idem_key"), rs.getString("hold_settle_op_id"),
                rs.getString("hold_settle_state"), rs.getInt("win_transfer_required") == 1,
                rs.getLong("win_transfer_minor"), rs.getString("win_transfer_idem_key"),
                rs.getString("win_transfer_op_id"), rs.getString("win_transfer_state"),
                rs.getInt("stats_recorded") == 1, rs.getString("round_stats_snapshot"),
                rs.getInt("jackpot_required") == 1, rs.getInt("jackpot_slice_bps"),
                rs.getLong("jackpot_min_claim_minor"), longOrNull(rs, "jackpot_minor"),
                rs.getString("jackpot_idem_key"), rs.getString("jackpot_op_id"),
                rs.getString("jackpot_state"), rs.getInt("ticket_eligible") == 1,
                rs.getString("natural_tickets_json"), rs.getString("pity_evaluated_ticket_rarity"),
                rs.getInt("ticket_count_to_grant"), rs.getString("state"), rs.getLong("created_ms"),
                rs.getLong("updated_ms"));
    }

    private static final Set<String> SLOT_CAS_COLUMNS =
            Set.of("state", "hold_state", "hold_settle_state", "win_transfer_state", "jackpot_state");

    public boolean casSlotColumn(String spinId, String column, String expected, String next) {
        if (!SLOT_CAS_COLUMNS.contains(column)) {
            throw new IllegalArgumentException("slot CAS column not allowed: " + column);
        }
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "UPDATE slot_spins SET " + column + "=?, updated_ms=? "
                                            + "WHERE spin_id=? AND " + column + "=?")) {
                ps.setString(1, next);
                ps.setLong(2, System.currentTimeMillis());
                ps.setString(3, spinId);
                ps.setString(4, expected);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("slot CAS failed", ex);
            }
        }
    }

    public boolean transitionSlotState(String spinId, String expectedState, String newState) {
        return casSlotColumn(spinId, "state", expectedState, newState);
    }

    /**
     * Full-row slot spin update (Wave 1 leg freezing/markers). Returns rows affected; callers guard
     * the expected {@code state} via CAS transitions around this write.
     */
    public boolean updateSlotSpinRow(SlotSpinRow row) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(
                        c,
                        conn -> {
                            try (PreparedStatement ps =
                                    conn.prepareStatement(
                                            "UPDATE slot_spins SET hold_idem_key=?, hold_op_id=?, boot_generation=?, "
                                                    + "player_uuid=?, currency_id=?, stake_minor=?, control_epoch=?, business_day_key=?, "
                                                    + "config_generation=?, wager_reservation_id=?, slot_luck_active=?, min_stake_minor=?, "
                                                    + "streak_at_start=?, hold_state=?, coin_win=?, profit_minor=?, hold_settlement_kind=?, "
                                                    + "hold_settle_idem_key=?, hold_settle_op_id=?, hold_settle_state=?, win_transfer_required=?, "
                                                    + "win_transfer_minor=?, win_transfer_idem_key=?, win_transfer_op_id=?, win_transfer_state=?, "
                                                    + "stats_recorded=?, round_stats_snapshot=?, jackpot_required=?, jackpot_slice_bps=?, "
                                                    + "jackpot_min_claim_minor=?, jackpot_minor=?, jackpot_idem_key=?, jackpot_op_id=?, "
                                                    + "jackpot_state=?, ticket_eligible=?, natural_tickets_json=?, pity_evaluated_ticket_rarity=?, "
                                                    + "ticket_count_to_grant=?, state=?, updated_ms=? WHERE spin_id=?")) {
                                bindSlotSpinUpdate(ps, row);
                                return ps.executeUpdate() == 1;
                            }
                        });
            } catch (SQLException ex) {
                throw new IllegalStateException("slot spin update failed", ex);
            }
        }
    }

    /** Tx-bound variant of {@link #updateSlotSpinRow} for caller transactions (leg 4a). */
    public boolean updateSlotSpinRowTx(Connection conn, SlotSpinRow row) throws SQLException {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "UPDATE slot_spins SET hold_idem_key=?, hold_op_id=?, boot_generation=?, "
                                + "player_uuid=?, currency_id=?, stake_minor=?, control_epoch=?, business_day_key=?, "
                                + "config_generation=?, wager_reservation_id=?, slot_luck_active=?, min_stake_minor=?, "
                                + "streak_at_start=?, hold_state=?, coin_win=?, profit_minor=?, hold_settlement_kind=?, "
                                + "hold_settle_idem_key=?, hold_settle_op_id=?, hold_settle_state=?, win_transfer_required=?, "
                                + "win_transfer_minor=?, win_transfer_idem_key=?, win_transfer_op_id=?, win_transfer_state=?, "
                                + "stats_recorded=?, round_stats_snapshot=?, jackpot_required=?, jackpot_slice_bps=?, "
                                + "jackpot_min_claim_minor=?, jackpot_minor=?, jackpot_idem_key=?, jackpot_op_id=?, "
                                + "jackpot_state=?, ticket_eligible=?, natural_tickets_json=?, pity_evaluated_ticket_rarity=?, "
                                + "ticket_count_to_grant=?, state=?, updated_ms=? WHERE spin_id=?")) {
            bindSlotSpinUpdate(ps, row);
            return ps.executeUpdate() == 1;
        }
    }

    private static void bindSlotSpinUpdate(PreparedStatement ps, SlotSpinRow r) throws SQLException {
        // Same column order as bindSlotSpin minus spin_id/created_ms, plus updated_ms/spin_id tail.
        int i = 1;
        ps.setString(i++, r.holdIdemKey());
        ps.setString(i++, r.holdOpId());
        ps.setLong(i++, r.bootGeneration());
        ps.setString(i++, r.playerUuid());
        ps.setString(i++, r.currencyId());
        ps.setLong(i++, r.stakeMinor());
        setLongOrNull(ps, i++, r.controlEpoch());
        ps.setString(i++, r.businessDayKey());
        ps.setLong(i++, r.configGeneration());
        ps.setString(i++, r.wagerReservationId());
        ps.setInt(i++, r.slotLuckActive() ? 1 : 0);
        ps.setLong(i++, r.minStakeMinor());
        ps.setInt(i++, r.streakAtStart());
        ps.setString(i++, r.holdState() == null || r.holdState().isBlank() ? "NOT_STARTED" : r.holdState());
        ps.setInt(i++, r.coinWin() ? 1 : 0);
        ps.setLong(i++, r.profitMinor());
        ps.setString(i++, r.holdSettlementKind());
        ps.setString(i++, r.holdSettleIdemKey());
        ps.setString(i++, r.holdSettleOpId());
        ps.setString(i++, r.holdSettleState() == null || r.holdSettleState().isBlank() ? "NOT_STARTED" : r.holdSettleState());
        ps.setInt(i++, r.winTransferRequired() ? 1 : 0);
        ps.setLong(i++, r.winTransferMinor());
        ps.setString(i++, r.winTransferIdemKey());
        ps.setString(i++, r.winTransferOpId());
        ps.setString(i++, r.winTransferState() == null || r.winTransferState().isBlank() ? "NOT_STARTED" : r.winTransferState());
        ps.setInt(i++, r.statsRecorded() ? 1 : 0);
        ps.setString(i++, r.roundStatsSnapshot());
        ps.setInt(i++, r.jackpotRequired() ? 1 : 0);
        ps.setInt(i++, r.jackpotSliceBps());
        ps.setLong(i++, r.jackpotMinClaimMinor());
        setLongOrNull(ps, i++, r.jackpotMinor());
        ps.setString(i++, r.jackpotIdemKey());
        ps.setString(i++, r.jackpotOpId());
        ps.setString(i++, r.jackpotState() == null || r.jackpotState().isBlank() ? "NOT_STARTED" : r.jackpotState());
        ps.setInt(i++, r.ticketEligible() ? 1 : 0);
        ps.setString(i++, r.naturalTicketsJson());
        ps.setString(i++, r.pityEvaluatedTicketRarity());
        ps.setInt(i++, r.ticketCountToGrant());
        ps.setString(i++, r.state());
        ps.setLong(i++, System.currentTimeMillis());
        ps.setString(i, r.spinId());
    }

    // ---- ticket shop / gokujo ----

    public int getTicketShopBought(String playerUuid, String periodId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT bought_count FROM ticket_shop_daily WHERE player_uuid=? AND period_id=?")) {
                ps.setString(1, playerUuid);
                ps.setString(2, periodId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("ticket shop read failed", ex);
            }
        }
    }

    public void upsertTicketShopDaily(TicketShopDailyRow row) {
        synchronized (dbLock) {
            try {
                upsertTicketShopDailyLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("ticket shop write failed", ex);
            }
        }
    }

    public void insertGokujoWin(GokujoWinRow row) {
        synchronized (dbLock) {
            try {
                insertGokujoWinLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo win insert failed", ex);
            }
        }
    }

    // ---- casino wager gate (5-game shared daily frame) ----

    public Optional<WagerSettledRow> getWagerSettled(String playerUuid, String dayKey) {
        synchronized (dbLock) {
            try {
                return getWagerSettledLocked(connectionLocked(), playerUuid, dayKey);
            } catch (SQLException ex) {
                throw new IllegalStateException("wager settled read failed", ex);
            }
        }
    }

    static Optional<WagerSettledRow> getWagerSettledLocked(Connection c, String playerUuid, String dayKey)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT player_uuid, day_key, settled_minor, legacy_unclassified_base_minor, updated_ms "
                                + "FROM casino_wager_daily_settled WHERE player_uuid=? AND day_key=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(
                        new WagerSettledRow(
                                rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                                rs.getLong(5)));
            }
        }
    }

    /** Canonical daily usage: settled + legacy-unclassified + unresolved holds (design 1.3). */
    public long dailyUsedMinor(String playerUuid, String dayKey) {
        synchronized (dbLock) {
            try {
                return dailyUsedMinorLocked(connectionLocked(), playerUuid, dayKey);
            } catch (SQLException ex) {
                throw new IllegalStateException("daily wager usage read failed", ex);
            }
        }
    }

    static long dailyUsedMinorLocked(Connection c, String playerUuid, String dayKey) throws SQLException {
        WagerSettledRow settled =
                getWagerSettledLocked(c, playerUuid, dayKey)
                        .orElse(new WagerSettledRow(playerUuid, dayKey, 0L, 0L, 0L));
        long holds = 0L;
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT COALESCE(SUM(amount_minor),0) FROM casino_wager_pending_holds "
                                + "WHERE player_uuid=? AND day_key=? AND state IN "
                                + "('RESERVED','ATTACHED','WAGER_RESERVATION_FROZEN')")) {
            ps.setString(1, playerUuid);
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    holds = rs.getLong(1);
                }
            }
        }
        return settled.settledMinor() + settled.legacyUnclassifiedBaseMinor() + holds;
    }

    public boolean tryBeginWagerHold(WagerHoldRow hold, long dailyCapMinor) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(c, conn -> tryBeginWagerHoldTx(conn, hold, dailyCapMinor));
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold begin failed", ex);
            }
        }
    }

    /** Gate {@code begin}: cap check + RESERVED insert in one transaction. */
    public boolean tryBeginWagerHoldTx(Connection conn, WagerHoldRow hold, long dailyCapMinor)
            throws SQLException {
        long used = dailyUsedMinorLocked(conn, hold.playerUuid(), hold.dayKey());
        if (dailyCapMinor < 0L || used > dailyCapMinor || hold.amountMinor() > dailyCapMinor - used) {
            return false;
        }
        insertWagerHoldLocked(conn, hold);
        return true;
    }

    static void insertWagerHoldLocked(Connection c, WagerHoldRow r) throws SQLException {
        long now = System.currentTimeMillis();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO casino_wager_pending_holds(reservation_id, hold_op_id, spin_id, "
                                + "player_uuid, day_key, amount_minor, game_kind, state, created_ms, updated_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, r.reservationId());
            ps.setString(2, r.holdOpId());
            ps.setString(3, r.spinId());
            ps.setString(4, r.playerUuid());
            ps.setString(5, r.dayKey());
            ps.setLong(6, r.amountMinor());
            ps.setString(7, r.gameKind());
            ps.setString(8, r.state() == null || r.state().isBlank() ? "RESERVED" : r.state());
            ps.setLong(9, r.createdMs() == 0 ? now : r.createdMs());
            ps.setLong(10, r.updatedMs() == 0 ? now : r.updatedMs());
            ps.executeUpdate();
        }
    }

    public boolean casWagerHoldState(String reservationId, String expectedState, String newState,
            String holdOpId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "UPDATE casino_wager_pending_holds SET state=?, hold_op_id=COALESCE(?, hold_op_id), "
                                            + "updated_ms=? WHERE reservation_id=? AND state=?")) {
                ps.setString(1, newState);
                ps.setString(2, holdOpId);
                ps.setLong(3, System.currentTimeMillis());
                ps.setString(4, reservationId);
                ps.setString(5, expectedState);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold CAS failed", ex);
            }
        }
    }

    public boolean deleteWagerHold(String reservationId, String expectedState) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "DELETE FROM casino_wager_pending_holds WHERE reservation_id=? AND state=?")) {
                ps.setString(1, reservationId);
                ps.setString(2, expectedState);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold delete failed", ex);
            }
        }
    }

    /** Gate {@code voidHold}: delete an ATTACHED hold by operation id (manual/admin path only for slots). */
    public boolean deleteWagerHoldByOp(String holdOpId, String expectedState) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "DELETE FROM casino_wager_pending_holds WHERE hold_op_id=? AND state=?")) {
                ps.setString(1, holdOpId);
                ps.setString(2, expectedState);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold delete by op failed", ex);
            }
        }
    }

    /** Admin list: non-terminal payment attempts (optionally one player), newest first. */
    public List<PaymentAttemptRow> listPaymentAttempts(String playerUuidOrNull, int limit) {
        synchronized (dbLock) {
            List<PaymentAttemptRow> out = new ArrayList<>();
            String sql =
                    "SELECT * FROM payment_attempts WHERE state IN ("
                            + "'PENDING_CHARGE','CHARGE_CONFIRMED_PENDING_FULFILL','CHARGE_UNKNOWN_FROZEN',"
                            + "'CHARGE_CONFIRMED_UNFULFILLED_FROZEN','REFUND_PENDING','REFUND_UNKNOWN_FROZEN',"
                            + "'FROZEN_AWAITING_CORE_RECONCILE','LEDGER_CONTRADICTION_FROZEN')"
                            + (playerUuidOrNull == null ? "" : " AND player_uuid=?")
                            + " ORDER BY created_ms DESC LIMIT ?";
            try (PreparedStatement ps = connectionLocked().prepareStatement(sql)) {
                int i = 1;
                if (playerUuidOrNull != null) {
                    ps.setString(i++, playerUuidOrNull);
                }
                ps.setInt(i, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(paymentFromRs(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("payment list failed", ex);
            }
            return out;
        }
    }

    /** Admin list: slot spins not in a terminal/settled state, newest first. */
    public List<SlotSpinRow> listNonTerminalSlotSpins(int limit) {
        synchronized (dbLock) {
            List<SlotSpinRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM slot_spins WHERE state NOT IN ("
                                            + "'SETTLED_TICKET_EVALUATED','PRE_HOLD_CONFIRMED_CANCELLED',"
                                            + "'NOT_STARTED_CANCELLED','ADMIN_RESOLVED') "
                                            + "ORDER BY created_ms DESC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(slotFromRs(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("slot spin list failed", ex);
            }
            return out;
        }
    }

    public Optional<WagerHoldRow> getWagerHoldByOp(String holdOpId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM casino_wager_pending_holds WHERE hold_op_id=?")) {
                ps.setString(1, holdOpId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(wagerHoldFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold by op read failed", ex);
            }
        }
    }

    /** Distinct players with a drop-pity counter row for {@code source} (admin reset ALL). */
    public List<UUID> listDropPityPlayers(GachaDropPitySource source) {
        synchronized (dbLock) {
            List<UUID> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT DISTINCT player_uuid FROM drop_pity_counters WHERE source_id=?")) {
                ps.setString(1, source.sourceId());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        try {
                            out.add(UUID.fromString(rs.getString(1)));
                        } catch (RuntimeException ignored) {
                            // skip malformed stored uuid defensively
                        }
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("drop pity player list failed", ex);
            }
            return out;
        }
    }

    public Optional<WagerHoldRow> getWagerHoldByReservation(String reservationId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM casino_wager_pending_holds WHERE reservation_id=?")) {
                ps.setString(1, reservationId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(wagerHoldFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold read failed", ex);
            }
        }
    }

    /** Gate {@code commit}: delete ATTACHED hold + settled upsert in one transaction. */
    public boolean commitWagerHold(String holdOpId) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(c, conn -> commitWagerHoldTx(conn, holdOpId));
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold commit failed", ex);
            }
        }
    }

    public boolean commitWagerHoldTx(Connection conn, String holdOpId) throws SQLException {
        WagerHoldRow hold = null;
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "SELECT * FROM casino_wager_pending_holds WHERE hold_op_id=? AND state='ATTACHED'")) {
            ps.setString(1, holdOpId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    hold = wagerHoldFromRs(rs);
                }
            }
        }
        if (hold == null) {
            return false;
        }
        int deleted;
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "DELETE FROM casino_wager_pending_holds WHERE hold_op_id=? AND state='ATTACHED'")) {
            ps.setString(1, holdOpId);
            deleted = ps.executeUpdate();
        }
        if (deleted != 1) {
            return false;
        }
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "INSERT INTO casino_wager_daily_settled(player_uuid, day_key, settled_minor, "
                                + "legacy_unclassified_base_minor, updated_ms) VALUES(?,?,?,0,?) "
                                + "ON CONFLICT(player_uuid, day_key) DO UPDATE SET "
                                + "settled_minor=settled_minor+excluded.settled_minor, updated_ms=excluded.updated_ms")) {
            ps.setString(1, hold.playerUuid());
            ps.setString(2, hold.dayKey());
            ps.setLong(3, hold.amountMinor());
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        }
        return true;
    }

    static WagerHoldRow wagerHoldFromRs(ResultSet rs) throws SQLException {
        return new WagerHoldRow(
                rs.getString("reservation_id"), rs.getString("hold_op_id"), rs.getString("spin_id"),
                rs.getString("player_uuid"), rs.getString("day_key"), rs.getLong("amount_minor"),
                rs.getString("game_kind"), rs.getString("state"), rs.getLong("created_ms"),
                rs.getLong("updated_ms"));
    }

    public void upsertWagerSettled(WagerSettledRow row) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "INSERT INTO casino_wager_daily_settled(player_uuid, day_key, settled_minor, "
                                            + "legacy_unclassified_base_minor, updated_ms) VALUES(?,?,?,?,?) "
                                            + "ON CONFLICT(player_uuid, day_key) DO UPDATE SET "
                                            + "settled_minor=excluded.settled_minor, "
                                            + "legacy_unclassified_base_minor=excluded.legacy_unclassified_base_minor, "
                                            + "updated_ms=excluded.updated_ms")) {
                ps.setString(1, row.playerUuid());
                ps.setString(2, row.dayKey());
                ps.setLong(3, row.settledMinor());
                ps.setLong(4, row.legacyUnclassifiedBaseMinor());
                ps.setLong(5, row.updatedMs() == 0 ? System.currentTimeMillis() : row.updatedMs());
                ps.executeUpdate();
            } catch (SQLException ex) {
                throw new IllegalStateException("wager settled write failed", ex);
            }
        }
    }

    // ---- admin audit ----

    public String insertAdminAudit(
            String actor, String commandAction, String targetTable, String targetId, String prevState,
            String nextState, String evidenceNote) {
        String auditId = UUID.randomUUID().toString();
        synchronized (dbLock) {
            try {
                insertAdminAuditLocked(
                        connectionLocked(), actor, commandAction, targetTable, targetId, prevState,
                        nextState, evidenceNote);
            } catch (SQLException ex) {
                throw new IllegalStateException("admin audit insert failed", ex);
            }
        }
        return auditId;
    }

    // ---- B-248 Phase3: single-TX fulfillment / refund / admin helpers ----

    /**
     * Business rows committed atomically with a payment fulfillment (design 3.3 table). The ticket
     * shop row carries only player/period/last-attempt identity: {@code ticketShopIncrement} is
     * added to the stored {@code bought_count} and validated against {@code ticketShopDailyCap}
     * inside the fulfillment TX (never an absolute value computed outside the TX).
     */
    public record PaymentFulfillment(
            String attemptId,
            SessionRow sessionUpsert,
            SessionRow sessionCasUpdate,
            String deleteSessionPlayerUuid,
            String deleteSessionId,
            java.util.UUID pityPlayerUuid,
            String pityRarity,
            Integer pityStreak,
            TicketShopDailyRow ticketShop,
            List<DeliveryEntitlementRow> deliveries,
            int ticketShopIncrement,
            int ticketShopDailyCap) {
        /** Legacy arity: a non-null shop row's {@code boughtCount} is the increment, uncapped here. */
        public PaymentFulfillment(
                String attemptId,
                SessionRow sessionUpsert,
                SessionRow sessionCasUpdate,
                String deleteSessionPlayerUuid,
                String deleteSessionId,
                java.util.UUID pityPlayerUuid,
                String pityRarity,
                Integer pityStreak,
                TicketShopDailyRow ticketShop,
                List<DeliveryEntitlementRow> deliveries) {
            this(attemptId, sessionUpsert, sessionCasUpdate, deleteSessionPlayerUuid, deleteSessionId,
                    pityPlayerUuid, pityRarity, pityStreak, ticketShop, deliveries,
                    ticketShop == null ? 0 : ticketShop.boughtCount(), 0);
        }
    }

    /** Rows committed atomically with a verified ticket consumption FULFILLED (design 1.2 table). */
    public record ConsumptionFulfillment(
            String attemptId,
            int verifiedConsumed,
            String afterFingerprintsJson,
            String playerdataPath,
            String playerdataSha256After,
            java.util.Map<String, Integer> pityStreakByRarity,
            SessionRow sessionUpsert,
            List<DeliveryEntitlementRow> deliveries,
            GokujoWinRow gokujoWin) {}

    public enum ResolveFulfilledResult {
        OK, NOT_FOUND, INVALID_STATE, CHARGE_MISMATCH, REFUND_BLOCKED, BUSINESS_EXISTS
    }

    static boolean existsLocked(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                Object p = params[i];
                if (p instanceof Number n) {
                    ps.setLong(i + 1, n.longValue());
                } else {
                    ps.setString(i + 1, p == null ? null : p.toString());
                }
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Action-kind business-completion existence (design 3.3), partial matches included. */
    public static boolean hasBusinessCompletionLocked(Connection c, PaymentAttemptRow row)
            throws SQLException {
        if (row == null) {
            return false;
        }
        String kind = row.actionKind() == null ? "" : row.actionKind().trim().toUpperCase(java.util.Locale.ROOT);
        return switch (kind) {
            case "COIN_CLASSIC", "COIN_COMPANION_NEW" ->
                    existsLocked(
                            c,
                            "SELECT 1 FROM gacha_sessions WHERE payment_attempt_id=?",
                            row.attemptId());
            case "COIN_COMPANION_LEGACY" ->
                    existsLocked(
                            c,
                            "SELECT 1 FROM delivery_entitlements WHERE payment_attempt_id=? "
                                    + "AND parent_kind='LEGACY_PULL'",
                            row.attemptId());
            case "TICKET_BUY" ->
                    existsLocked(
                                    c,
                                    "SELECT 1 FROM ticket_shop_daily WHERE last_payment_attempt_id=?",
                                    row.attemptId())
                            || existsLocked(
                                    c,
                                    "SELECT 1 FROM delivery_entitlements WHERE payment_attempt_id=?",
                                    row.attemptId());
            default -> {
                if (kind.startsWith("REROLL_")) {
                    boolean sessionHit = false;
                    if (row.sessionId() != null && !row.sessionId().isBlank()) {
                        sessionHit =
                                existsLocked(
                                        c,
                                        "SELECT 1 FROM gacha_sessions WHERE session_id=? AND "
                                                + "(last_reroll_payment_attempt_id=? OR reroll_used=1 "
                                                + "OR (? IS NOT NULL AND version > ?))",
                                        row.sessionId(), row.attemptId(), row.sessionVersion(),
                                        row.sessionVersion());
                    }
                    yield sessionHit
                            || existsLocked(
                                    c,
                                    "SELECT 1 FROM delivery_entitlements WHERE payment_attempt_id=?",
                                    row.attemptId());
                }
                yield existsLocked(
                        c,
                        "SELECT 1 FROM delivery_entitlements WHERE payment_attempt_id=?",
                        row.attemptId());
            }
        };
    }

    /**
     * Fix-5 (D-5): business-completion existence for one ticket consumption attempt (session /
     * delivery / gokujo-win rows already linked to it). Used as the double-fulfill guard in
     * {@link #fulfillConsumptionTx} and by login-time consumption recovery.
     */
    static boolean hasConsumptionBusinessCompletionLocked(Connection c, String attemptId)
            throws SQLException {
        if (attemptId == null || attemptId.isBlank()) {
            return false;
        }
        return existsLocked(c, "SELECT 1 FROM gacha_sessions WHERE consumption_attempt_id=?", attemptId)
                || existsLocked(
                        c,
                        "SELECT 1 FROM delivery_entitlements WHERE attempt_id=? "
                                + "OR parent_attempt_or_session_id=?",
                        attemptId, attemptId)
                || existsLocked(
                        c, "SELECT 1 FROM gokujo_wins WHERE consumption_attempt_id=?", attemptId);
    }

    /** Non-locked consumption business-completion probe; see {@link #hasConsumptionBusinessCompletionLocked}. */
    public boolean hasConsumptionBusinessCompletion(String attemptId) {
        if (attemptId == null || attemptId.isBlank()) {
            return false;
        }
        synchronized (dbLock) {
            try {
                return hasConsumptionBusinessCompletionLocked(connectionLocked(), attemptId);
            } catch (SQLException ex) {
                throw new IllegalStateException("consumption business completion check failed", ex);
            }
        }
    }

    /**
     * Fix-5 (D-5): Phase-2 refulfill action-kind allowlist. Only kinds whose fulfillment runs as
     * a single SQLite TX with a state CAS plus business rows ({@code fulfillPaymentAttemptTx})
     * may be auto-refulfilled.
     */
    static boolean isRefulfillAllowedActionKind(String actionKind) {
        if (actionKind == null) {
            return false;
        }
        String kind = actionKind.trim().toUpperCase(Locale.ROOT);
        return kind.equals("TICKET_BUY")
                || kind.equals("COIN_CLASSIC")
                || kind.equals("COIN_COMPANION_NEW")
                || kind.equals("COIN_COMPANION_LEGACY")
                || kind.startsWith("REROLL_");
    }

    /**
     * Fix-5 (D-5): evidence gate for Phase-2 auto-refulfill candidates — frozen-unfulfilled
     * state, a recorded COMMITTED charge operation, and an allow-listed action kind.
     */
    static boolean isRefulfillEvidenceSufficient(PaymentAttemptRow row) {
        if (row == null) {
            return false;
        }
        return "CHARGE_CONFIRMED_UNFULFILLED_FROZEN".equals(row.state())
                && row.chargeOpId() != null
                && !row.chargeOpId().isBlank()
                && "COMMITTED".equals(row.chargeStatus())
                && isRefulfillAllowedActionKind(row.actionKind());
    }

    static int updateCompanionAckByTargetLocked(
            Connection c, String target1, String target2, String newStatus) throws SQLException {
        if ((target1 == null || target1.isBlank()) && (target2 == null || target2.isBlank())) {
            return 0;
        }
        try (PreparedStatement ps =
                c.prepareStatement(
                        "UPDATE companion_request_ledger SET ack_status=?, result_summary_json='{}', updated_ms=? "
                                + "WHERE ack_status='PENDING' AND (target_record_id=? OR target_record_id=?)")) {
            ps.setString(1, newStatus);
            ps.setLong(2, System.currentTimeMillis());
            ps.setString(3, target1);
            ps.setString(4, target2);
            return ps.executeUpdate();
        }
    }

    static String companionAckForPaymentState(String paymentState) {
        if (paymentState == null) {
            return "FROZEN";
        }
        return switch (paymentState) {
            case "FULFILLED", "FULFILLED_ZERO_COST", "REFUNDED" -> "OK";
            case "CHARGE_REJECTED_DEFINITIVE" -> "REJECTED_DEFINITIVE";
            case "CHARGE_CONFIRMED_PENDING_FULFILL", "CHARGE_CONFIRMED_UNFULFILLED_FROZEN",
                    "REFUND_PENDING" -> null;
            default -> "FROZEN";
        };
    }

    /** Records a Core charge classification + projection columns in one TX (single-TX ack too). */
    public boolean recordChargeResult(
            String attemptId, String newState, String opId, String status, Boolean replay,
            String evidenceJson) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(
                        c,
                        conn -> {
                            PaymentAttemptRow row =
                                    getPaymentLocked(conn, attemptId).orElse(null);
                            if (row == null) {
                                return false;
                            }
                            int updated;
                            try (PreparedStatement ps =
                                    conn.prepareStatement(
                                            "UPDATE payment_attempts SET state=?, "
                                                    + "charge_op_id=COALESCE(?, charge_op_id), "
                                                    + "charge_status=COALESCE(?, charge_status), "
                                                    + "charge_replay=COALESCE(?, charge_replay), "
                                                    + "charge_evidence_json=COALESCE(?, charge_evidence_json), "
                                                    + "updated_ms=? WHERE attempt_id=? AND state='PENDING_CHARGE'")) {
                                ps.setString(1, newState);
                                ps.setString(2, opId);
                                ps.setString(3, status);
                                setBoolOrNull(ps, 4, replay);
                                ps.setString(5, evidenceJson);
                                ps.setLong(6, System.currentTimeMillis());
                                ps.setString(7, attemptId);
                                updated = ps.executeUpdate();
                            }
                            if (updated != 1) {
                                return false;
                            }
                            String ack = companionAckForPaymentState(newState);
                            if (ack != null) {
                                updateCompanionAckByTargetLocked(
                                        conn, row.chargeIdemKey(), attemptId, ack);
                            }
                            return true;
                        });
            } catch (SQLException ex) {
                throw new IllegalStateException("charge result record failed", ex);
            }
        }
    }

    /**
     * Pre-write guards for a payment fulfillment, evaluated inside the fulfillment TX before any
     * row is written: session CAS expectation and the ticket-shop daily cap (current count read
     * in this TX, increment added and validated here — never an absolute value from outside).
     */
    private static boolean validatePaymentBusinessGuardsLocked(Connection conn, PaymentFulfillment f)
            throws SQLException {
        if (f.sessionCasUpdate() != null) {
            SessionRow upd = f.sessionCasUpdate();
            Optional<SessionRow> cur = getSessionByPlayerLocked(conn, upd.playerUuid());
            if (cur.isEmpty()
                    || !java.util.Objects.equals(cur.get().sessionId(), upd.sessionId())
                    || cur.get().version() != upd.version() - 1L
                    || cur.get().rerollUsed()) {
                return false;
            }
        }
        if (f.ticketShop() != null) {
            if (f.ticketShopIncrement() < 0) {
                return false;
            }
            if (f.ticketShopDailyCap() > 0) {
                int current =
                        getTicketShopBoughtLocked(
                                conn, f.ticketShop().playerUuid(), f.ticketShop().periodId());
                if ((long) current + (long) f.ticketShopIncrement()
                        > (long) f.ticketShopDailyCap()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Writes the action_kind business rows of a fulfillment (guards already validated). */
    private static void applyPaymentBusinessLocked(Connection conn, PaymentFulfillment f)
            throws SQLException {
        if (f.sessionCasUpdate() != null) {
            upsertSessionLocked(conn, f.sessionCasUpdate());
        }
        if (f.sessionUpsert() != null) {
            upsertSessionLocked(conn, f.sessionUpsert());
        }
        if (f.deleteSessionPlayerUuid() != null && f.deleteSessionId() != null) {
            execUpdateParams(
                    conn,
                    "DELETE FROM gacha_sessions WHERE player_uuid=? AND session_id=?",
                    f.deleteSessionPlayerUuid(), f.deleteSessionId());
        }
        if (f.pityPlayerUuid() != null && f.pityRarity() != null && f.pityStreak() != null) {
            setUpsideStreakLocked(
                    conn, f.pityPlayerUuid(), f.pityRarity(), f.pityStreak(), 0L);
        }
        if (f.ticketShop() != null) {
            addTicketShopDailyLocked(conn, f.ticketShop(), f.ticketShopIncrement());
        }
        if (f.deliveries() != null) {
            for (DeliveryEntitlementRow d : f.deliveries()) {
                insertDeliveryLocked(conn, d);
            }
        }
    }

    private static int getTicketShopBoughtLocked(Connection c, String playerUuid, String periodId)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT bought_count FROM ticket_shop_daily WHERE player_uuid=? AND period_id=?")) {
            ps.setString(1, playerUuid);
            ps.setString(2, periodId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /** TX-internal ticket-shop addition: read-modify-write of {@code bought_count} in this TX. */
    private static void addTicketShopDailyLocked(
            Connection c, TicketShopDailyRow identity, int increment) throws SQLException {
        int current = getTicketShopBoughtLocked(c, identity.playerUuid(), identity.periodId());
        upsertTicketShopDailyLocked(
                c,
                new TicketShopDailyRow(
                        identity.playerUuid(),
                        identity.periodId(),
                        current + increment,
                        identity.lastPaymentAttemptId(),
                        System.currentTimeMillis()));
    }

    /**
     * Single-TX payment fulfillment: payment CAS to FULFILLED (or zero-cost terminal) plus the
     * action_kind business rows plus companion ack, all-or-nothing. All guards are validated
     * before the first write so a {@code false} result never leaves partial business rows.
     */
    public boolean fulfillPaymentAttemptTx(PaymentFulfillment f) {
        Objects.requireNonNull(f, "fulfillment");
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(
                        c,
                        conn -> {
                            PaymentAttemptRow row =
                                    getPaymentLocked(conn, f.attemptId()).orElse(null);
                            if (row == null) {
                                return false;
                            }
                            String fromState = row.state();
                            if (!"CHARGE_CONFIRMED_PENDING_FULFILL".equals(fromState)
                                    && !"FULFILLED_ZERO_COST".equals(fromState)) {
                                return false;
                            }
                            if (!validatePaymentBusinessGuardsLocked(conn, f)) {
                                return false;
                            }
                            if ("CHARGE_CONFIRMED_PENDING_FULFILL".equals(fromState)) {
                                int updated =
                                        execUpdateParams(
                                                conn,
                                                "UPDATE payment_attempts SET state='FULFILLED', updated_ms=? "
                                                        + "WHERE attempt_id=? AND state='CHARGE_CONFIRMED_PENDING_FULFILL'",
                                                System.currentTimeMillis(), f.attemptId());
                                if (updated != 1) {
                                    return false;
                                }
                            }
                            applyPaymentBusinessLocked(conn, f);
                            updateCompanionAckByTargetLocked(
                                    conn, row.chargeIdemKey(), f.attemptId(), "OK");
                            return true;
                        });
            } catch (SQLException ex) {
                throw new IllegalStateException("payment fulfillment TX failed", ex);
            }
        }
    }

    /**
     * Zero-cost single-TX completion (design 3.1): the {@code FULFILLED_ZERO_COST} payment row,
     * the companion {@code PENDING} row, the business completion rows and the companion
     * {@code ack OK} are committed by ONE SQLite transaction — there is no intermediate committed
     * state in which the payment is terminal but unfulfilled. Any guard/SQL failure rolls the
     * whole transaction back (nothing persists) and returns {@code false}.
     */
    public boolean insertZeroCostPaymentTx(
            PaymentAttemptRow payment, CompanionRequestRow companionPending, PaymentFulfillment f) {
        Objects.requireNonNull(payment, "payment");
        Objects.requireNonNull(f, "fulfillment");
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    if (!"FULFILLED_ZERO_COST".equals(payment.state())
                                            || payment.amountMinor() != 0L) {
                                        throw new SQLException(
                                                "zero-cost payment shape rejected: state="
                                                        + payment.state()
                                                        + " amount="
                                                        + payment.amountMinor());
                                    }
                                    if (!Objects.equals(payment.attemptId(), f.attemptId())) {
                                        throw new SQLException(
                                                "zero-cost fulfillment attempt mismatch");
                                    }
                                    if (getPaymentLocked(conn, payment.attemptId()).isPresent()) {
                                        throw new SQLException(
                                                "zero-cost payment attempt already exists");
                                    }
                                    UUID owner = UUID.fromString(payment.playerUuid());
                                    if (hasNonTerminalPaymentLocked(conn, owner)) {
                                        throw new SQLException(
                                                "zero-cost rejected: blocking payment exists");
                                    }
                                    if (!validatePaymentBusinessGuardsLocked(conn, f)) {
                                        throw new SQLException(
                                                "zero-cost business guard rejected");
                                    }
                                    insertPaymentLocked(conn, payment);
                                    if (companionPending != null) {
                                        insertCompanionPendingLocked(conn, companionPending);
                                    }
                                    applyPaymentBusinessLocked(conn, f);
                                    updateCompanionAckByTargetLocked(
                                            conn, payment.chargeIdemKey(), payment.attemptId(), "OK");
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException | RuntimeException ex) {
                // txLocked has already rolled back: no payment/companion/business row persists.
                logger.warning("zero-cost single-TX rolled back: " + ex.getMessage());
                return false;
            }
        }
    }

    /** Single-TX verified ticket-consumption fulfillment (design 1.2 table). */
    public boolean fulfillConsumptionTx(ConsumptionFulfillment f) {
        Objects.requireNonNull(f, "fulfillment");
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                return txLocked(
                        c,
                        conn -> {
                            TicketConsumptionRow tc =
                                    getTicketConsumptionLocked(conn, f.attemptId()).orElse(null);
                            if (tc == null || !"RESERVED".equals(tc.state())) {
                                return false;
                            }
                            // Fix-5 (D-5): double-fulfill guard — a business row already linked
                            // to this consumption means it was already fulfilled (or partially
                            // committed); refuse before any update so the TX rolls back.
                            if (hasConsumptionBusinessCompletionLocked(conn, f.attemptId())) {
                                return false;
                            }
                            // Fix-5 (A-7): GOKUJO fulfillments (and any fulfillment carrying a
                            // gokujo win) require a matching persisted prepare row.
                            if (!validateGokujoPrepareForFulfillLocked(conn, tc, f)) {
                                return false;
                            }
                            boolean moved =
                                    transitionTicketConsumptionLocked(
                                            conn, f.attemptId(), "RESERVED", "FULFILLED",
                                            f.verifiedConsumed(), f.afterFingerprintsJson(),
                                            f.playerdataPath(), f.playerdataSha256After());
                            if (!moved) {
                                return false;
                            }
                            if (f.pityStreakByRarity() != null) {
                                java.util.UUID pid = java.util.UUID.fromString(tc.playerUuid());
                                for (java.util.Map.Entry<String, Integer> e
                                        : f.pityStreakByRarity().entrySet()) {
                                    setUpsideStreakLocked(conn, pid, e.getKey(), e.getValue(), 0L);
                                }
                            }
                            if (f.sessionUpsert() != null) {
                                upsertSessionLocked(conn, f.sessionUpsert());
                            }
                            if (f.deliveries() != null) {
                                for (DeliveryEntitlementRow d : f.deliveries()) {
                                    insertDeliveryLocked(conn, d);
                                }
                            }
                            if (f.gokujoWin() != null) {
                                insertGokujoWinLocked(conn, f.gokujoWin());
                            }
                            updateCompanionAckByTargetLocked(conn, f.attemptId(), null, "OK");
                            return true;
                        });
            } catch (SQLException ex) {
                throw new IllegalStateException("consumption fulfillment TX failed", ex);
            }
        }
    }

    static Optional<SessionRow> getSessionByPlayerLocked(Connection c, String playerUuid)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement("SELECT * FROM gacha_sessions WHERE player_uuid=?")) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(sessionFromRs(rs)) : Optional.empty();
            }
        }
    }

    public List<SessionRow> listSessions() {
        synchronized (dbLock) {
            List<SessionRow> out = new ArrayList<>();
            try (Statement st = connectionLocked().createStatement();
                    ResultSet rs = st.executeQuery("SELECT * FROM gacha_sessions ORDER BY created_at_ms")) {
                while (rs.next()) {
                    out.add(sessionFromRs(rs));
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("session list failed", ex);
            }
            return List.copyOf(out);
        }
    }

    // ---- frozen-target queries (RCON pity-drop guard, design 7.5) ----

    private boolean queryExists(String sql, UUID playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps = connectionLocked().prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("frozen-target query failed", ex);
            }
        }
    }

    public boolean hasUnresolvedSlotSpin(UUID playerUuid) {
        return queryExists(
                "SELECT 1 FROM slot_spins WHERE player_uuid=? AND ("
                        + "state IN ('PRE_HOLD','SPINNING_HELD','HOLD_SETTLED_PENDING_WIN',"
                        + "'CORE_SETTLED_PENDING_LEDGER') "
                        + "OR state LIKE '%_FROZEN' "
                        + "OR jackpot_state IN ('STARTED','JACKPOT_UNKNOWN_FROZEN') "
                        + "OR (state='SETTLED_TICKET_EVALUATED' AND stats_recorded=0) "
                        + "OR (state='SETTLED_TICKET_EVALUATED' AND jackpot_required=1 "
                        + "AND jackpot_state='NOT_STARTED')) LIMIT 1",
                playerUuid);
    }

    public boolean hasFrozenWagerHold(UUID playerUuid) {
        return queryExists(
                "SELECT 1 FROM casino_wager_pending_holds WHERE player_uuid=? AND "
                        + "state IN ('RESERVED','WAGER_RESERVATION_FROZEN') LIMIT 1",
                playerUuid);
    }

    public boolean hasVerifyingDelivery(UUID playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT 1 FROM delivery_entitlements d WHERE "
                                            + "(d.state='DELIVERY_DISPATCHED_VERIFYING' OR d.unknown_qty>0) AND ("
                                            + "d.player_uuid=? "
                                            + "OR d.parent_attempt_or_session_id=? "
                                            + "OR d.payment_attempt_id IN (SELECT attempt_id FROM payment_attempts WHERE player_uuid=?) "
                                            + "OR d.parent_attempt_or_session_id IN (SELECT session_id FROM gacha_sessions WHERE player_uuid=?) "
                                            + "OR d.attempt_id IN (SELECT attempt_id FROM ticket_consumptions WHERE player_uuid=?) "
                                            + "OR d.parent_attempt_or_session_id IN (SELECT spin_id FROM slot_spins WHERE player_uuid=?)) LIMIT 1")) {
                String pid = playerUuid.toString();
                ps.setString(1, pid);
                ps.setString(2, pid);
                ps.setString(3, pid);
                ps.setString(4, pid);
                ps.setString(5, pid);
                ps.setString(6, pid);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("verifying delivery query failed", ex);
            }
        }
    }

    /** Delivery dispatch CAS + companion PENDING row in one TX (companion CLAIM). */
    public boolean casDispatchWithCompanion(
            String deliveryId, long expectedGen, String deliveryAttemptId, String expectedMarker,
            String beforeFingerprintsJson, String playerdataPath, String playerdataShaBefore,
            CompanionRequestRow pendingRow) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    int updated;
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "UPDATE delivery_entitlements SET state='DELIVERY_DISPATCHED_VERIFYING', "
                                                            + "prev_state=state, dispatched_qty=confirmed_undelivered_qty, "
                                                            + "delivery_gen=delivery_gen+1, delivery_attempt_id=?, expected_marker=?, "
                                                            + "before_slot_fingerprints_json=?, playerdata_path=?, "
                                                            + "playerdata_sha256_before=?, updated_ms=? "
                                                            + "WHERE delivery_id=? AND delivery_gen=? "
                                                            + "AND state IN ('PENDING_DELIVERY','PARTIAL_DELIVERED_PAUSED') AND unknown_qty=0")) {
                                        ps.setString(1, deliveryAttemptId);
                                        ps.setString(2, expectedMarker);
                                        ps.setString(3, beforeFingerprintsJson);
                                        ps.setString(4, playerdataPath);
                                        ps.setString(5, playerdataShaBefore);
                                        ps.setLong(6, System.currentTimeMillis());
                                        ps.setString(7, deliveryId);
                                        ps.setLong(8, expectedGen);
                                        updated = ps.executeUpdate();
                                    }
                                    if (updated != 1) {
                                        return false;
                                    }
                                    if (pendingRow != null) {
                                        insertCompanionPendingLocked(conn, pendingRow);
                                    }
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("delivery dispatch CAS failed", ex);
            }
        }
    }

    public long countNonTerminalSlotSpins(UUID playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT COUNT(*) FROM slot_spins WHERE player_uuid=? AND ("
                                            + "state IN ('PRE_HOLD','SPINNING_HELD','HOLD_SETTLED_PENDING_WIN',"
                                            + "'CORE_SETTLED_PENDING_LEDGER') OR state LIKE '%_FROZEN' "
                                            + "OR jackpot_state IN ('STARTED','JACKPOT_UNKNOWN_FROZEN') "
                                            + "OR (state='SETTLED_TICKET_EVALUATED' AND stats_recorded=0))")) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("slot spin count failed", ex);
            }
        }
    }

    public long countUnresolvedWagerHolds(UUID playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT COUNT(*) FROM casino_wager_pending_holds WHERE player_uuid=? "
                                            + "AND state IN ('RESERVED','ATTACHED','WAGER_RESERVATION_FROZEN')")) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("wager hold count failed", ex);
            }
        }
    }

    // ---- admin single-TX operations (design 7.5) ----

    static void insertAdminAuditLocked(
            Connection c, String actor, String commandAction, String targetTable, String targetId,
            String prevState, String nextState, String evidenceNote) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO admin_reconcile_audit(audit_id, actor, command_action, target_table, "
                                + "target_id, prev_state, next_state, evidence_note, created_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, actor);
            ps.setString(3, commandAction);
            ps.setString(4, targetTable);
            ps.setString(5, targetId);
            ps.setString(6, prevState);
            ps.setString(7, nextState);
            ps.setString(8, evidenceNote);
            ps.setLong(9, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    public ResolveFulfilledResult resolveFulfilledTx(
            String attemptId, String coreOpId, String actor, String evidence) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                ResolveFulfilledResult[] result = {ResolveFulfilledResult.INVALID_STATE};
                txLocked(
                        c,
                        conn -> {
                            PaymentAttemptRow row =
                                    getPaymentLocked(conn, attemptId).orElse(null);
                            if (row == null) {
                                result[0] = ResolveFulfilledResult.NOT_FOUND;
                                return null;
                            }
                            if (!"CHARGE_CONFIRMED_PENDING_FULFILL".equals(row.state())) {
                                result[0] = ResolveFulfilledResult.INVALID_STATE;
                                return null;
                            }
                            boolean chargeOk =
                                    row.chargeOpId() != null
                                            && row.chargeOpId().equals(coreOpId)
                                            && "COMMITTED".equals(row.chargeStatus())
                                            && !Boolean.TRUE.equals(row.chargeReplay());
                            if (!chargeOk) {
                                result[0] = ResolveFulfilledResult.CHARGE_MISMATCH;
                                return null;
                            }
                            var guard =
                                    GachaPaymentPolicy.evaluateRefundGuard(
                                            listRefundHistoryLocked(conn, attemptId),
                                            listRefundEvidenceLocked(conn, attemptId),
                                            hasConfirmedRefundLocked(conn, attemptId),
                                            row.refundStatus());
                            if (!guard.allowed()) {
                                result[0] = ResolveFulfilledResult.REFUND_BLOCKED;
                                return null;
                            }
                            if (hasBusinessCompletionLocked(conn, row)) {
                                result[0] = ResolveFulfilledResult.BUSINESS_EXISTS;
                                return null;
                            }
                            int updated =
                                    execUpdateParams(
                                            conn,
                                            "UPDATE payment_attempts SET state='FULFILLED', updated_ms=? "
                                                    + "WHERE attempt_id=? AND state='CHARGE_CONFIRMED_PENDING_FULFILL'",
                                            System.currentTimeMillis(), attemptId);
                            if (updated != 1) {
                                result[0] = ResolveFulfilledResult.INVALID_STATE;
                                return null;
                            }
                            insertAdminAuditLocked(
                                    conn, actor, "payments-resolve-fulfilled", "payment_attempts",
                                    attemptId, "CHARGE_CONFIRMED_PENDING_FULFILL", "FULFILLED", evidence);
                            updateCompanionAckByTargetLocked(conn, row.chargeIdemKey(), attemptId, "OK");
                            result[0] = ResolveFulfilledResult.OK;
                            return null;
                        });
                return result[0];
            } catch (SQLException ex) {
                throw new IllegalStateException("resolve-fulfilled TX failed", ex);
            }
        }
    }

    public boolean markRejectedTx(String attemptId, String actor, String evidence) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    PaymentAttemptRow row =
                                            getPaymentLocked(conn, attemptId).orElse(null);
                                    if (row == null) {
                                        return false;
                                    }
                                    // Design 7.5: REFUND_UNKNOWN_FROZEN is never released by a manual
                                    // mark-rejected (a refund may already be in flight at Core).
                                    String allowed =
                                            switch (row.state() == null ? "" : row.state()) {
                                                case "CHARGE_UNKNOWN_FROZEN",
                                                        "FROZEN_AWAITING_CORE_RECONCILE",
                                                        "PENDING_CHARGE" -> "yes";
                                                default -> "";
                                            };
                                    if (allowed.isEmpty() || hasBusinessCompletionLocked(conn, row)) {
                                        return false;
                                    }
                                    // Re-verify inside this TX that no refund attempt was ever started:
                                    // any refund_attempt_history row means the refund is not provably
                                    // unstarted, so the manual reject must refuse.
                                    if (existsLocked(
                                            conn,
                                            "SELECT 1 FROM refund_attempt_history WHERE attempt_id=?",
                                            attemptId)) {
                                        return false;
                                    }
                                    String prev = row.state();
                                    int updated =
                                            execUpdateParams(
                                                    conn,
                                                    "UPDATE payment_attempts SET state='CHARGE_REJECTED_DEFINITIVE', "
                                                            + "updated_ms=? WHERE attempt_id=? AND state=?",
                                                    System.currentTimeMillis(), attemptId, prev);
                                    if (updated != 1) {
                                        return false;
                                    }
                                    insertAdminAuditLocked(
                                            conn, actor, "payments-mark-rejected", "payment_attempts",
                                            attemptId, prev, "CHARGE_REJECTED_DEFINITIVE", evidence);
                                    updateCompanionAckByTargetLocked(
                                            conn, row.chargeIdemKey(), attemptId, "REJECTED_DEFINITIVE");
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("mark-rejected TX failed", ex);
            }
        }
    }

    /**
     * Reserves one refund attempt in a single TX: history row + RESERVED evidence + projection
     * CAS to REFUND_PENDING + audit. Returns the new refund_seq, or -1 when guards/CAS reject
     * (nothing is written in that case).
     */
    public long reserveRefundTx(
            String attemptId, String refundIdem, String refundHash, Long controlEpoch, long bootGen,
            String actor, String evidence) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Long seq =
                        txLocked(
                                c,
                                conn -> {
                                    PaymentAttemptRow row =
                                            getPaymentLocked(conn, attemptId).orElse(null);
                                    if (row == null) {
                                        return -1L;
                                    }
                                    String prev = row.state() == null ? "" : row.state();
                                    if (!"CHARGE_CONFIRMED_UNFULFILLED_FROZEN".equals(prev)
                                            && !"CHARGE_CONFIRMED_PENDING_FULFILL".equals(prev)) {
                                        return -1L;
                                    }
                                    if (hasBusinessCompletionLocked(conn, row)) {
                                        return -1L;
                                    }
                                    List<RefundHistoryRow> hist = listRefundHistoryLocked(conn, attemptId);
                                    var guard =
                                            GachaPaymentPolicy.evaluateRefundGuard(
                                                    hist,
                                                    listRefundEvidenceLocked(conn, attemptId),
                                                    hasConfirmedRefundLocked(conn, attemptId),
                                                    row.refundStatus());
                                    if (!guard.allowed()) {
                                        return -1L;
                                    }
                                    long nextSeq =
                                            hist.stream().mapToLong(RefundHistoryRow::refundSeq).max().orElse(0L)
                                                    + 1L;
                                    long now = System.currentTimeMillis();
                                    insertRefundHistoryLocked(
                                            conn,
                                            new RefundHistoryRow(
                                                    attemptId, nextSeq, refundIdem, row.playerUuid(),
                                                    row.amountMinor(), row.currencyId(),
                                                    GachaPaymentPolicy.REASON_REFUND, refundHash, controlEpoch,
                                                    GachaPaymentPolicy.refundExpectedLegsJson(
                                                            row.playerUuid(), row.amountMinor()),
                                                    row.businessFingerprint(), bootGen, now));
                                    insertRefundEvidenceLocked(
                                            conn,
                                            new RefundEvidenceRow(
                                                    UUID.randomUUID().toString(), attemptId, nextSeq, "RESERVED",
                                                    "", "", null, null, evidence, bootGen, now));
                                    int updated;
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "UPDATE payment_attempts SET state='REFUND_PENDING', "
                                                            + "refund_idem_key=?, refund_core_reason=?, "
                                                            + "refund_core_payload_hash=?, refund_control_epoch=?, "
                                                            + "refund_expected_legs_json=?, refund_status='REFUND_PENDING', "
                                                            + "updated_ms=? WHERE attempt_id=? AND state=?")) {
                                        ps.setString(1, refundIdem);
                                        ps.setString(2, GachaPaymentPolicy.REASON_REFUND);
                                        ps.setString(3, refundHash);
                                        setLongOrNull(ps, 4, controlEpoch);
                                        ps.setString(
                                                5,
                                                GachaPaymentPolicy.refundExpectedLegsJson(
                                                        row.playerUuid(), row.amountMinor()));
                                        ps.setLong(6, now);
                                        ps.setString(7, attemptId);
                                        ps.setString(8, prev);
                                        updated = ps.executeUpdate();
                                    }
                                    if (updated != 1) {
                                        throw new SQLException("refund reserve CAS failed");
                                    }
                                    insertAdminAuditLocked(
                                            conn, actor, "payments-reissue-refund", "payment_attempts",
                                            attemptId, prev, "REFUND_PENDING", evidence);
                                    return nextSeq;
                                });
                return seq == null ? -1L : seq;
            } catch (SQLException ex) {
                return -1L;
            }
        }
    }

    /** Records a refund RESULT evidence + projection transition in one TX. */
    public boolean recordRefundResultTx(
            String attemptId, long seq, String classifiedState, String opId, String errorCode,
            Boolean replay, String evidenceJson, long bootGen) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    PaymentAttemptRow row =
                                            getPaymentLocked(conn, attemptId).orElse(null);
                                    if (row == null) {
                                        return false;
                                    }
                                    insertRefundEvidenceLocked(
                                            conn,
                                            new RefundEvidenceRow(
                                                    UUID.randomUUID().toString(), attemptId, seq, "RESULT",
                                                    classifiedState, errorCode, opId, replay, evidenceJson,
                                                    bootGen, System.currentTimeMillis()));
                                    int updated;
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "UPDATE payment_attempts SET state=?, refund_status=?, "
                                                            + "refund_op_id=COALESCE(?, refund_op_id), refund_replay=?, "
                                                            + "refund_evidence_json=?, updated_ms=? "
                                                            + "WHERE attempt_id=? AND state='REFUND_PENDING'")) {
                                        ps.setString(1, classifiedState);
                                        ps.setString(2, classifiedState);
                                        ps.setString(3, opId);
                                        setBoolOrNull(ps, 4, replay);
                                        ps.setString(5, evidenceJson);
                                        ps.setLong(6, System.currentTimeMillis());
                                        ps.setString(7, attemptId);
                                        updated = ps.executeUpdate();
                                    }
                                    if (updated != 1) {
                                        return false;
                                    }
                                    String ack =
                                            "REFUNDED".equals(classifiedState) ? "OK" : "FROZEN";
                                    updateCompanionAckByTargetLocked(
                                            conn, row.chargeIdemKey(), attemptId, ack);
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("refund result TX failed", ex);
            }
        }
    }

    /** Admin casino release-hold: permitted hold states only, linked spin CAS in the same TX. */
    public boolean releaseHoldTx(String reservationId, String actor, String evidence) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    WagerHoldRow hold = getWagerHoldByReservationLocked(conn, reservationId);
                                    if (hold == null) {
                                        return false;
                                    }
                                    if (!"RESERVED".equals(hold.state())
                                            && !"WAGER_RESERVATION_FROZEN".equals(hold.state())) {
                                        return false;
                                    }
                                    SlotSpinRow spin = null;
                                    String spinId = hold.spinId();
                                    if (spinId == null || spinId.isBlank()) {
                                        spinId =
                                                singleText(
                                                        conn,
                                                        "SELECT spin_id FROM slot_spins WHERE wager_reservation_id=?",
                                                        reservationId);
                                    }
                                    if (spinId != null && !spinId.isBlank()) {
                                        spin = getSlotSpinLocked(conn, spinId);
                                        if (spin != null) {
                                            boolean preHoldStage =
                                                    java.util.Set.of(
                                                                    "PRE_HOLD", "NOT_STARTED_CANCELLED",
                                                                    "PRE_HOLD_CONFIRMED_CANCELLED")
                                                            .contains(spin.state())
                                                    && "NOT_STARTED".equals(spin.holdSettleState())
                                                    && "NOT_STARTED".equals(spin.winTransferState())
                                                    && "NOT_STARTED".equals(spin.jackpotState())
                                                    && !spin.statsRecorded();
                                            if (!preHoldStage) {
                                                return false;
                                            }
                                        }
                                    }
                                    int deleted =
                                            execUpdateParams(
                                                    conn,
                                                    "DELETE FROM casino_wager_pending_holds WHERE reservation_id=? AND state=?",
                                                    reservationId, hold.state());
                                    if (deleted != 1) {
                                        return false;
                                    }
                                    if (spin != null) {
                                        int updated =
                                                execUpdateParams(
                                                        conn,
                                                        "UPDATE slot_spins SET state='ADMIN_RESOLVED_RELEASED', "
                                                                + "updated_ms=? WHERE spin_id=? AND state=?",
                                                        System.currentTimeMillis(), spin.spinId(), spin.state());
                                        if (updated != 1) {
                                            return false;
                                        }
                                    }
                                    insertAdminAuditLocked(
                                            conn, actor, "casino-release-hold",
                                            "casino_wager_pending_holds", reservationId, hold.state(),
                                            "RELEASED", evidence);
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("release-hold TX failed", ex);
            }
        }
    }

    /** Admin casino mark-spin-resolved: frozen states only, jackpot freeze resolved together. */
    public boolean markSpinResolvedTx(String spinId, String actor, String evidence) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn -> {
                                    SlotSpinRow spin = getSlotSpinLocked(conn, spinId);
                                    if (spin == null) {
                                        return false;
                                    }
                                    boolean frozenState =
                                            spin.state() != null && spin.state().contains("_FROZEN");
                                    boolean jackpotFrozen =
                                            "JACKPOT_UNKNOWN_FROZEN".equals(spin.jackpotState());
                                    if (!frozenState && !jackpotFrozen) {
                                        return false;
                                    }
                                    int updated;
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "UPDATE slot_spins SET state='ADMIN_RESOLVED', "
                                                            + "jackpot_state=CASE WHEN jackpot_state='JACKPOT_UNKNOWN_FROZEN' "
                                                            + "THEN 'ADMIN_RESOLVED' ELSE jackpot_state END, updated_ms=? "
                                                            + "WHERE spin_id=? AND state=?")) {
                                        ps.setLong(1, System.currentTimeMillis());
                                        ps.setString(2, spinId);
                                        ps.setString(3, spin.state());
                                        updated = ps.executeUpdate();
                                    }
                                    if (updated != 1) {
                                        return false;
                                    }
                                    insertAdminAuditLocked(
                                            conn, actor, "casino-mark-spin-resolved", "slot_spins", spinId,
                                            spin.state(), "ADMIN_RESOLVED", evidence);
                                    return true;
                                });
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("mark-spin-resolved TX failed", ex);
            }
        }
    }

    static WagerHoldRow getWagerHoldByReservationLocked(Connection c, String reservationId)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT * FROM casino_wager_pending_holds WHERE reservation_id=?")) {
            ps.setString(1, reservationId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? wagerHoldFromRs(rs) : null;
            }
        }
    }

    static SlotSpinRow getSlotSpinLocked(Connection c, String spinId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM slot_spins WHERE spin_id=?")) {
            ps.setString(1, spinId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? slotFromRs(rs) : null;
            }
        }
    }

    static List<RefundHistoryRow> listRefundHistoryLocked(Connection c, String attemptId)
            throws SQLException {
        List<RefundHistoryRow> out = new ArrayList<>();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT * FROM refund_attempt_history WHERE attempt_id=? ORDER BY refund_seq")) {
            ps.setString(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(
                            new RefundHistoryRow(
                                    rs.getString("attempt_id"), rs.getLong("refund_seq"),
                                    rs.getString("refund_idem_key"), rs.getString("player_uuid"),
                                    rs.getLong("amount_minor"), rs.getString("currency_id"),
                                    rs.getString("refund_core_reason"),
                                    rs.getString("refund_core_payload_hash"),
                                    longOrNull(rs, "refund_control_epoch"),
                                    rs.getString("refund_expected_legs_json"),
                                    rs.getString("business_fingerprint"),
                                    rs.getLong("boot_generation"), rs.getLong("reserved_ms")));
                }
            }
        }
        return List.copyOf(out);
    }

    static List<RefundEvidenceRow> listRefundEvidenceLocked(Connection c, String attemptId)
            throws SQLException {
        List<RefundEvidenceRow> out = new ArrayList<>();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "SELECT * FROM refund_attempt_evidence WHERE attempt_id=? ORDER BY created_ms, refund_seq")) {
            ps.setString(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(
                            new RefundEvidenceRow(
                                    rs.getString("evidence_id"), rs.getString("attempt_id"),
                                    rs.getLong("refund_seq"), rs.getString("event_kind"),
                                    rs.getString("status"), rs.getString("error_code"),
                                    rs.getString("op_id"), boolOrNull(rs, "replay"),
                                    rs.getString("evidence_json"), rs.getLong("boot_generation"),
                                    rs.getLong("created_ms")));
                }
            }
        }
        return List.copyOf(out);
    }

    static boolean hasConfirmedRefundLocked(Connection c, String attemptId) throws SQLException {
        return existsLocked(
                c,
                "SELECT 1 FROM refund_attempt_evidence WHERE attempt_id=? AND status='COMMITTED' "
                        + "AND (replay IS NULL OR replay=0)",
                attemptId);
    }

    static void insertRefundHistoryLocked(Connection c, RefundHistoryRow row) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO refund_attempt_history(attempt_id, refund_seq, refund_idem_key, "
                                + "player_uuid, amount_minor, currency_id, refund_core_reason, "
                                + "refund_core_payload_hash, refund_control_epoch, refund_expected_legs_json, "
                                + "business_fingerprint, boot_generation, reserved_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, row.attemptId());
            ps.setLong(2, row.refundSeq());
            ps.setString(3, row.refundIdemKey());
            ps.setString(4, row.playerUuid());
            ps.setLong(5, row.amountMinor());
            ps.setString(6, row.currencyId());
            ps.setString(7, row.refundCoreReason());
            ps.setString(8, row.refundCorePayloadHash());
            setLongOrNull(ps, 9, row.refundControlEpoch());
            ps.setString(10, row.refundExpectedLegsJson());
            ps.setString(11, row.businessFingerprint());
            ps.setLong(12, row.bootGeneration());
            ps.setLong(13, row.reservedMs());
            ps.executeUpdate();
        }
    }

    static void insertRefundEvidenceLocked(Connection c, RefundEvidenceRow row) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO refund_attempt_evidence(evidence_id, attempt_id, refund_seq, "
                                + "event_kind, status, error_code, op_id, replay, evidence_json, "
                                + "boot_generation, created_ms) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, row.evidenceId());
            ps.setString(2, row.attemptId());
            ps.setLong(3, row.refundSeq());
            ps.setString(4, row.eventKind());
            ps.setString(5, row.status());
            ps.setString(6, row.errorCode());
            ps.setString(7, row.opId());
            setBoolOrNull(ps, 8, row.replay());
            ps.setString(9, row.evidenceJson());
            ps.setLong(10, row.bootGeneration());
            ps.setLong(11, row.createdMs());
            ps.executeUpdate();
        }
    }

    static void upsertTicketShopDailyLocked(Connection c, TicketShopDailyRow row) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO ticket_shop_daily(player_uuid, period_id, bought_count, "
                                + "last_payment_attempt_id, updated_ms) VALUES(?,?,?,?,?) "
                                + "ON CONFLICT(player_uuid, period_id) DO UPDATE SET "
                                + "bought_count=excluded.bought_count, "
                                + "last_payment_attempt_id=excluded.last_payment_attempt_id, "
                                + "updated_ms=excluded.updated_ms")) {
            ps.setString(1, row.playerUuid());
            ps.setString(2, row.periodId());
            ps.setInt(3, row.boughtCount());
            ps.setString(4, row.lastPaymentAttemptId());
            ps.setLong(5, row.updatedMs() == 0 ? System.currentTimeMillis() : row.updatedMs());
            ps.executeUpdate();
        }
    }

    static void insertGokujoWinLocked(Connection c, GokujoWinRow row) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO gokujo_wins(claim_id, consumption_attempt_id, player_uuid, "
                                + "player_name, prize_id, prize_label, created_at_ms, fulfilled, "
                                + "fulfilled_by, fulfilled_at_ms, note, updated_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, row.claimId());
            ps.setString(2, row.consumptionAttemptId());
            ps.setString(3, row.playerUuid());
            ps.setString(4, row.playerName());
            ps.setString(5, row.prizeId());
            ps.setString(6, row.prizeLabel());
            ps.setLong(7, row.createdAtMs());
            ps.setInt(8, row.fulfilled() ? 1 : 0);
            ps.setString(9, row.fulfilledBy());
            ps.setLong(10, row.fulfilledAtMs());
            ps.setString(11, row.note());
            ps.setLong(12, row.updatedMs() == 0 ? System.currentTimeMillis() : row.updatedMs());
            ps.executeUpdate();
        }
    }

    public Optional<GokujoWinRow> getGokujoWin(String claimId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement("SELECT * FROM gokujo_wins WHERE claim_id=?")) {
                ps.setString(1, claimId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(gokujoFromRs(rs)) : Optional.empty();
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo win read failed", ex);
            }
        }
    }

    public List<GokujoWinRow> listGokujoWins() {
        synchronized (dbLock) {
            List<GokujoWinRow> out = new ArrayList<>();
            try (Statement st = connectionLocked().createStatement();
                    ResultSet rs = st.executeQuery("SELECT * FROM gokujo_wins ORDER BY created_at_ms")) {
                while (rs.next()) {
                    out.add(gokujoFromRs(rs));
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo win list failed", ex);
            }
            return List.copyOf(out);
        }
    }

    public boolean updateGokujoFulfilled(String claimId, String by, String note, long nowMs) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "UPDATE gokujo_wins SET fulfilled=1, fulfilled_by=?, fulfilled_at_ms=?, "
                                            + "note=?, updated_ms=? WHERE claim_id=?")) {
                ps.setString(1, by);
                ps.setLong(2, nowMs);
                ps.setString(3, note);
                ps.setLong(4, nowMs);
                ps.setString(5, claimId);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo win fulfill failed", ex);
            }
        }
    }

    static GokujoWinRow gokujoFromRs(ResultSet rs) throws SQLException {
        return new GokujoWinRow(
                rs.getString("claim_id"), rs.getString("consumption_attempt_id"),
                rs.getString("player_uuid"), rs.getString("player_name"), rs.getString("prize_id"),
                rs.getString("prize_label"), rs.getLong("created_at_ms"),
                rs.getInt("fulfilled") == 1, rs.getString("fulfilled_by"),
                rs.getLong("fulfilled_at_ms"), rs.getString("note"), rs.getLong("updated_ms"));
    }

    // ---- B-279 D-1 pull history ----

    /**
     * Inserts one history row and prunes the player back to {@link #MAX_PULL_HISTORY_PER_PLAYER}
     * rows, all in the caller's transaction (S2 calls this from the recording TX). A blank {@code
     * historyId} is assigned a fresh UUID; {@code createdMs == 0} means now.
     */
    static void insertPullHistoryLocked(Connection c, PullHistoryRow row) throws SQLException {
        Objects.requireNonNull(row, "row");
        long now = System.currentTimeMillis();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO gacha_pull_history(history_id, player_uuid, created_ms, source, "
                                + "rarity, material_name, item_name_ja, enchant_key, enchant_name_ja, "
                                + "enchant_level, tier, upside, pity, free_spin, gokujo_hit, "
                                + "gokujo_prize_label) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, row.historyId().isBlank() ? UUID.randomUUID().toString() : row.historyId());
            ps.setString(2, row.playerUuid());
            ps.setLong(3, row.createdMs() == 0L ? now : row.createdMs());
            ps.setString(4, row.source());
            ps.setString(5, row.rarity());
            ps.setString(6, row.materialName());
            ps.setString(7, row.itemNameJa());
            ps.setString(8, row.enchantKey());
            ps.setString(9, row.enchantNameJa());
            if (row.enchantLevel() == null) {
                ps.setNull(10, java.sql.Types.INTEGER);
            } else {
                ps.setInt(10, row.enchantLevel());
            }
            ps.setString(11, row.tier());
            ps.setInt(12, row.upside() ? 1 : 0);
            ps.setInt(13, row.pity() ? 1 : 0);
            ps.setInt(14, row.freeSpin() ? 1 : 0);
            ps.setInt(15, row.gokujoHit() ? 1 : 0);
            ps.setString(16, row.gokujoPrizeLabel());
            ps.executeUpdate();
        }
        prunePullHistoryLocked(c, row.playerUuid(), MAX_PULL_HISTORY_PER_PLAYER);
    }

    /** Deletes all but the newest {@code keepMax} history rows of one player. Caller owns the TX. */
    static int prunePullHistoryLocked(Connection c, String playerUuid, int keepMax) throws SQLException {
        int keep = Math.max(0, keepMax);
        try (PreparedStatement ps =
                c.prepareStatement(
                        "DELETE FROM gacha_pull_history WHERE player_uuid=? AND history_id NOT IN ("
                                + "SELECT history_id FROM gacha_pull_history WHERE player_uuid=? "
                                + "ORDER BY created_ms DESC, rowid DESC LIMIT ?)")) {
            ps.setString(1, playerUuid);
            ps.setString(2, playerUuid);
            ps.setInt(3, keep);
            return ps.executeUpdate();
        }
    }

    /** Standalone insert+prune in one transaction (convenience wrapper of the Locked form). */
    public void insertPullHistory(PullHistoryRow row) {
        Objects.requireNonNull(row, "row");
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                txLocked(
                        c,
                        conn -> {
                            insertPullHistoryLocked(conn, row);
                            return null;
                        });
            } catch (SQLException ex) {
                throw new IllegalStateException("pull history insert failed", ex);
            }
        }
    }

    /** Standalone prune in one transaction; returns the number of deleted rows. */
    public int prunePullHistory(String playerUuid, int keepMax) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Integer deleted =
                        txLocked(c, conn -> prunePullHistoryLocked(conn, playerUuid, keepMax));
                return deleted == null ? 0 : deleted;
            } catch (SQLException ex) {
                throw new IllegalStateException("pull history prune failed", ex);
            }
        }
    }

    /** Newest-first history for one player; {@code limit} is clamped to {@code [0, 300]}. */
    public List<PullHistoryRow> listPullHistory(String playerUuid, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        int capped = Math.min(limit, MAX_PULL_HISTORY_PER_PLAYER);
        synchronized (dbLock) {
            List<PullHistoryRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM gacha_pull_history WHERE player_uuid=? "
                                            + "ORDER BY created_ms DESC, rowid DESC LIMIT ?")) {
                ps.setString(1, playerUuid);
                ps.setInt(2, capped);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(pullHistoryFromRs(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("pull history list failed", ex);
            }
            return List.copyOf(out);
        }
    }

    /** Newest {@link #PULL_HISTORY_SNAPSHOT_LIMIT} rows (the S2C history payload size). */
    public List<PullHistoryRow> listRecentPullHistory(String playerUuid) {
        return listPullHistory(playerUuid, PULL_HISTORY_SNAPSHOT_LIMIT);
    }

    public long countPullHistory(String playerUuid) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT COUNT(*) FROM gacha_pull_history WHERE player_uuid=?")) {
                ps.setString(1, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("pull history count failed", ex);
            }
        }
    }

    /**
     * B-279 D-1 codex aggregation: distinct owned prize combinations ({@code material_name} x
     * {@code enchant_key}) per rarity over the player's retained history (at most 300 rows).
     * The sum over rarities is the distinct-owned total shown by the codex. B-07: GOKUJO rarity
     * rows only count actual wins ({@code gokujo_hit=1}); miss rows (PAPER / NETHER_STAR
     * placeholders) never inflate the owned count.
     */
    public Map<String, Integer> countDistinctOwnedByRarity(String playerUuid) {
        synchronized (dbLock) {
            Map<String, Integer> out = new LinkedHashMap<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT rarity, COUNT(DISTINCT COALESCE(material_name,'') || '|' "
                                            + "|| COALESCE(enchant_key,'')) AS owned FROM gacha_pull_history "
                                            + "WHERE player_uuid=? "
                                            + "AND (rarity<>'GOKUJO' OR gokujo_hit=1) GROUP BY rarity")) {
                ps.setString(1, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(rs.getString(1), (int) Math.min(Integer.MAX_VALUE, rs.getLong(2)));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("pull history codex aggregation failed", ex);
            }
            return Map.copyOf(out);
        }
    }

    /** B-279 D-1 codex: prize ids with a fulfilled gokujo win row for this player. */
    public Set<String> listWonGokujoPrizeIds(String playerUuid) {
        synchronized (dbLock) {
            Set<String> out = new java.util.HashSet<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT DISTINCT prize_id FROM gokujo_wins WHERE player_uuid=? "
                                            + "AND prize_id IS NOT NULL AND prize_id<>''")) {
                ps.setString(1, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo won prize id list failed", ex);
            }
            return Set.copyOf(out);
        }
    }

    /** B-279 D-1 codex: prize labels with a fulfilled gokujo win row for this player. */
    public Set<String> listWonGokujoPrizeLabels(String playerUuid) {
        synchronized (dbLock) {
            Set<String> out = new java.util.HashSet<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT DISTINCT prize_label FROM gokujo_wins WHERE player_uuid=? "
                                            + "AND prize_label IS NOT NULL AND prize_label<>''")) {
                ps.setString(1, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo won prize label list failed", ex);
            }
            return Set.copyOf(out);
        }
    }

    /** Non-locked business-completion probe (D-5 refulfill filter); see {@link #hasBusinessCompletionLocked}. */
    public boolean hasBusinessCompletion(PaymentAttemptRow row) {
        if (row == null) {
            return false;
        }
        synchronized (dbLock) {
            try {
                return hasBusinessCompletionLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("business completion check failed", ex);
            }
        }
    }

    /**
     * Fix-5 (D-5): startup refulfill candidates, oldest first. Only {@code
     * CHARGE_CONFIRMED_UNFULFILLED_FROZEN} rows qualify here; Phase-2 callers additionally
     * require charge evidence and an allow-listed action kind (see {@link
     * #isRefulfillEvidenceSufficient}).
     */
    public List<PaymentAttemptRow> listChargeConfirmedAttempts(int limit) {
        synchronized (dbLock) {
            List<PaymentAttemptRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM payment_attempts WHERE state="
                                            + "'CHARGE_CONFIRMED_UNFULFILLED_FROZEN' "
                                            + "ORDER BY created_ms ASC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(paymentFromRs(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("charge-confirmed attempt list failed", ex);
            }
            return List.copyOf(out);
        }
    }

    static PullHistoryRow pullHistoryFromRs(ResultSet rs) throws SQLException {
        return new PullHistoryRow(
                rs.getString("history_id"), rs.getString("player_uuid"), rs.getLong("created_ms"),
                rs.getString("source"), rs.getString("rarity"), rs.getString("material_name"),
                rs.getString("item_name_ja"), rs.getString("enchant_key"),
                rs.getString("enchant_name_ja"), intOrNull(rs, "enchant_level"),
                rs.getString("tier"), rs.getInt("upside") == 1, rs.getInt("pity") == 1,
                rs.getInt("free_spin") == 1, rs.getInt("gokujo_hit") == 1,
                rs.getString("gokujo_prize_label"));
    }

    static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    // ---- B-279 A-7 gokujo prepare attempts ----

    static Optional<GokujoPrepareRow> getGokujoPrepareAttemptLocked(Connection c, String attemptId)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement("SELECT * FROM gokujo_prepare_attempts WHERE attempt_id=?")) {
            ps.setString(1, attemptId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(gokujoPrepareFromRs(rs)) : Optional.empty();
            }
        }
    }

    /**
     * Fix-5 (A-7): validates the persisted prepare row for a GOKUJO consumption fulfillment.
     * A {@code GOKUJO} pull mode always requires the same-attempt prepare row with a matching
     * player; {@code hit=0} requires no win row and empty claim/prize fields, {@code hit=1}
     * requires non-empty claim/prize fields and a win row matching
     * claim/prize/player/attempt exactly. Any fulfillment carrying a win row (even outside
     * GOKUJO mode) must match its prepare row the same way. Non-GOKUJO consumptions without a
     * win row are unaffected.
     */
    static boolean validateGokujoPrepareForFulfillLocked(
            Connection c, TicketConsumptionRow tc, ConsumptionFulfillment f) throws SQLException {
        boolean gokujoMode =
                tc.pullMode() != null
                        && "GOKUJO".equals(tc.pullMode().trim().toUpperCase(Locale.ROOT));
        if (!gokujoMode && f.gokujoWin() == null) {
            return true;
        }
        Optional<GokujoPrepareRow> preparedOpt = getGokujoPrepareAttemptLocked(c, f.attemptId());
        if (preparedOpt.isEmpty()) {
            return false;
        }
        GokujoPrepareRow prepared = preparedOpt.get();
        if (!Objects.equals(prepared.playerUuid(), tc.playerUuid())) {
            return false;
        }
        if (!prepared.hit()) {
            return f.gokujoWin() == null
                    && isEmptyPrepareField(prepared.claimId())
                    && isEmptyPrepareField(prepared.prizeId())
                    && isEmptyPrepareField(prepared.prizeLabel());
        }
        GokujoWinRow win = f.gokujoWin();
        if (win == null) {
            return false;
        }
        return !isEmptyPrepareField(prepared.claimId())
                && !isEmptyPrepareField(prepared.prizeId())
                && !isEmptyPrepareField(prepared.prizeLabel())
                && Objects.equals(prepared.claimId(), win.claimId())
                && Objects.equals(prepared.prizeId(), win.prizeId())
                && Objects.equals(prepared.prizeLabel(), win.prizeLabel())
                && Objects.equals(prepared.playerUuid(), win.playerUuid())
                && Objects.equals(f.attemptId(), win.consumptionAttemptId());
    }

    private static boolean isEmptyPrepareField(String value) {
        return value == null || value.isBlank();
    }

    /** Upserts the prepare outcome; on conflict {@code created_ms} is preserved, rest refreshed. */
    static void upsertGokujoPrepareAttemptLocked(Connection c, GokujoPrepareRow row)
            throws SQLException {
        Objects.requireNonNull(row, "row");
        long now = System.currentTimeMillis();
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO gokujo_prepare_attempts(attempt_id, player_uuid, hit, claim_id, "
                                + "prize_id, prize_label, created_ms, updated_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(attempt_id) DO UPDATE SET "
                                + "player_uuid=excluded.player_uuid, hit=excluded.hit, "
                                + "claim_id=excluded.claim_id, prize_id=excluded.prize_id, "
                                + "prize_label=excluded.prize_label, updated_ms=excluded.updated_ms")) {
            ps.setString(1, row.attemptId());
            ps.setString(2, row.playerUuid());
            ps.setInt(3, row.hit() ? 1 : 0);
            ps.setString(4, row.claimId());
            ps.setString(5, row.prizeId());
            ps.setString(6, row.prizeLabel());
            ps.setLong(7, row.createdMs() == 0L ? now : row.createdMs());
            ps.setLong(8, row.updatedMs() == 0L ? now : row.updatedMs());
            ps.executeUpdate();
        }
    }

    public void upsertGokujoPrepareAttempt(GokujoPrepareRow row) {
        synchronized (dbLock) {
            try {
                upsertGokujoPrepareAttemptLocked(connectionLocked(), row);
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo prepare upsert failed", ex);
            }
        }
    }

    public Optional<GokujoPrepareRow> getGokujoPrepareAttempt(String attemptId) {
        synchronized (dbLock) {
            try {
                return getGokujoPrepareAttemptLocked(connectionLocked(), attemptId);
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo prepare read failed", ex);
            }
        }
    }

    /** Newest-first prepare attempts of one player (S2 recovery/admin surfaces). */
    public List<GokujoPrepareRow> listGokujoPrepareAttempts(String playerUuid) {
        synchronized (dbLock) {
            List<GokujoPrepareRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM gokujo_prepare_attempts WHERE player_uuid=? "
                                            + "ORDER BY created_ms DESC")) {
                ps.setString(1, playerUuid);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(gokujoPrepareFromRs(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo prepare list failed", ex);
            }
            return List.copyOf(out);
        }
    }

    public boolean deleteGokujoPrepareAttempt(String attemptId) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "DELETE FROM gokujo_prepare_attempts WHERE attempt_id=?")) {
                ps.setString(1, attemptId);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("gokujo prepare delete failed", ex);
            }
        }
    }

    static GokujoPrepareRow gokujoPrepareFromRs(ResultSet rs) throws SQLException {
        return new GokujoPrepareRow(
                rs.getString("attempt_id"), rs.getString("player_uuid"), rs.getInt("hit") == 1,
                rs.getString("claim_id"), rs.getString("prize_id"), rs.getString("prize_label"),
                rs.getLong("created_ms"), rs.getLong("updated_ms"));
    }

    // ---- B-279 B-3 pending deliveries / A-5 corrupt sessions / D-5 pending charge ----

    /** Owner linkage of {@link #countPendingDeliveries} (6 bound player-uuid parameters). */
    private static final String DELIVERY_OWNER_PREDICATE =
            "(d.player_uuid=? "
                    + "OR d.parent_attempt_or_session_id=? "
                    + "OR d.payment_attempt_id IN (SELECT attempt_id FROM payment_attempts WHERE player_uuid=?) "
                    + "OR d.parent_attempt_or_session_id IN (SELECT session_id FROM gacha_sessions WHERE player_uuid=?) "
                    + "OR d.attempt_id IN (SELECT attempt_id FROM ticket_consumptions WHERE player_uuid=?) "
                    + "OR d.parent_attempt_or_session_id IN (SELECT spin_id FROM slot_spins WHERE player_uuid=?))";

    /**
     * B-3: ledger-backed pending-delivery count for one player. Counts the undelivered states
     * (PENDING_DELIVERY / DELIVERY_DISPATCHED_VERIFYING / DELIVERED_INVENTORY_VERIFYING /
     * DELIVERY_UNKNOWN_FROZEN / PARTIAL_DELIVERED_PAUSED) owned directly or through the indirect
     * parent linkage (same owner resolution as {@link #hasVerifyingDelivery(UUID)}).
     */
    public long countPendingDeliveries(UUID playerUuid) {
        return countDeliveriesByStates(
                playerUuid,
                "'PENDING_DELIVERY','DELIVERY_DISPATCHED_VERIFYING',"
                        + "'DELIVERED_INVENTORY_VERIFYING','DELIVERY_UNKNOWN_FROZEN',"
                        + "'PARTIAL_DELIVERED_PAUSED'");
    }

    /**
     * B-03 split of {@link #countPendingDeliveries}: only the states CLAIM can actually advance
     * ({@code PENDING_DELIVERY} / {@code PARTIAL_DELIVERED_PAUSED}, the same pair
     * {@code listPendingDeliveries} dispatches). The remainder (verifying / unknown-frozen) is
     * confirmation-pending and must never be described to the player as an inventory shortage.
     * Both counts use the identical owner linkage, so claimable + remainder partition the total.
     */
    public long countClaimableDeliveries(UUID playerUuid) {
        return countDeliveriesByStates(playerUuid, "'PENDING_DELIVERY','PARTIAL_DELIVERED_PAUSED'");
    }

    private long countDeliveriesByStates(UUID playerUuid, String statesCsv) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT COUNT(*) FROM delivery_entitlements d WHERE "
                                            + "d.state IN ("
                                            + statesCsv
                                            + ") AND "
                                            + DELIVERY_OWNER_PREDICATE)) {
                String pid = playerUuid.toString();
                for (int i = 1; i <= 6; i++) {
                    ps.setString(i, pid);
                }
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getLong(1) : 0L;
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("pending delivery count failed", ex);
            }
        }
    }

    /**
     * Fix-5 (A-5): corrupt-session deletion is disabled. This method never deletes the session
     * row (or any related payment/ticket/prize/delivery ledger row) and always returns {@code
     * false}; the original row is preserved for an offline recovery procedure with rights
     * verification and separate approval. Blank evidence is still rejected here (fail-closed).
     */
    public boolean discardCorruptSession(String playerUuid, String actor, String evidence) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        if (playerUuid.isBlank()) {
            throw new IllegalArgumentException("playerUuid must not be blank");
        }
        if (evidence == null || evidence.isBlank()) {
            throw new IllegalArgumentException("evidence is required to discard a corrupt session");
        }
        logger.warning(
                "gacha-ledger corrupt-session deletion disabled (original row preserved) player="
                        + playerUuid
                        + " actor="
                        + actor);
        return false;
    }

    /** All {@code PENDING_CHARGE} attempts, oldest first (D-5 startup lookup order). */
    public List<PaymentAttemptRow> listPendingChargeAttempts(int limit) {
        synchronized (dbLock) {
            List<PaymentAttemptRow> out = new ArrayList<>();
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "SELECT * FROM payment_attempts WHERE state='PENDING_CHARGE' "
                                            + "ORDER BY created_ms ASC LIMIT ?")) {
                ps.setInt(1, Math.max(1, limit));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(paymentFromRs(rs));
                    }
                }
            } catch (SQLException ex) {
                throw new IllegalStateException("pending charge list failed", ex);
            }
            return List.copyOf(out);
        }
    }

    static boolean markPendingChargeConfirmedLocked(
            Connection c, String attemptId, String chargeOpId, String chargeStatus)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "UPDATE payment_attempts SET state='CHARGE_CONFIRMED_PENDING_FULFILL', "
                                + "charge_op_id=?, charge_status=COALESCE(?, charge_status), updated_ms=? "
                                + "WHERE attempt_id=? AND state='PENDING_CHARGE'")) {
            ps.setString(1, chargeOpId);
            ps.setString(2, chargeStatus);
            ps.setLong(3, System.currentTimeMillis());
            ps.setString(4, attemptId);
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * Fix-5: retained for manual/offline transitions only. Automatic startup recovery never
     * calls this — a Core {@code NOT_FOUND} verdict freezes unknown instead of rejecting.
     */
    static boolean markPendingChargeRejectedLocked(Connection c, String attemptId) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "UPDATE payment_attempts SET state='CHARGE_REJECTED_DEFINITIVE', updated_ms=? "
                                + "WHERE attempt_id=? AND state='PENDING_CHARGE'")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, attemptId);
            return ps.executeUpdate() == 1;
        }
    }

    static boolean markPendingChargeContradictionLocked(Connection c, String attemptId)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "UPDATE payment_attempts SET state='LEDGER_CONTRADICTION_FROZEN', updated_ms=? "
                                + "WHERE attempt_id=? AND state='PENDING_CHARGE'")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, attemptId);
            return ps.executeUpdate() == 1;
        }
    }

    /** D-5 FOUND(COMMITTED) transition; {@code charge_replay} is deliberately left untouched. */
    public boolean markPendingChargeConfirmed(String attemptId, String chargeOpId, String chargeStatus) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(
                                c,
                                conn ->
                                        markPendingChargeConfirmedLocked(
                                                conn, attemptId, chargeOpId, chargeStatus));
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("pending charge confirm failed", ex);
            }
        }
    }

    /**
     * D-5 NOT_FOUND transition (definitive rejection). Fix-5: retained for manual/offline use
     * only — the automatic startup-recovery paths ({@code runStartupRecovery} and the Phase-1
     * lookup phase) never call this method, because a Core {@code NOT_FOUND} verdict only proves
     * the charge was absent at lookup time and therefore freezes as {@code CHARGE_UNKNOWN_FROZEN}.
     */
    public boolean markPendingChargeRejectedDefinitive(String attemptId) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(c, conn -> markPendingChargeRejectedLocked(conn, attemptId));
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("pending charge rejection failed", ex);
            }
        }
    }

    /** D-5 PAYLOAD_MISMATCH transition (contradiction freeze; never auto-resumed). */
    public boolean markPendingChargeContradiction(String attemptId) {
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean ok =
                        txLocked(c, conn -> markPendingChargeContradictionLocked(conn, attemptId));
                return Boolean.TRUE.equals(ok);
            } catch (SQLException ex) {
                throw new IllegalStateException("pending charge contradiction freeze failed", ex);
            }
        }
    }

    /**
     * B-279 Patrol-A A-01 rollback (Fix-1 contract): demotes a promoted
     * {@code CHARGE_CONFIRMED_PENDING_FULFILL} row back to {@code CHARGE_CONFIRMED_UNFULFILLED_FROZEN}
     * when the refulfill attempt that promoted it failed, so the frozen state is restored within
     * the same run instead of waiting for the next startup's stage3a.
     *
     * <p>Returns {@code false} (no transition) when the attempt is blank/unknown, when the row is
     * not in {@code CHARGE_CONFIRMED_PENDING_FULFILL} (CAS/state mismatch), or when a business
     * completion row already exists (the fulfillment actually landed; stage3a will isolate it as
     * {@code LEDGER_CONTRADICTION_FROZEN} on the next startup). The completion check and the CAS
     * run in one transaction under {@code dbLock}.
     */
    public boolean demoteConfirmedPendingFulfillToFrozen(String attemptId) {
        if (attemptId == null || attemptId.isBlank()) {
            return false;
        }
        synchronized (dbLock) {
            try {
                Connection c = connectionLocked();
                Boolean demoted =
                        txLocked(
                                c,
                                conn -> {
                                    Optional<PaymentAttemptRow> current = getPaymentLocked(conn, attemptId);
                                    if (current.isEmpty()) {
                                        return false;
                                    }
                                    PaymentAttemptRow row = current.get();
                                    if (!"CHARGE_CONFIRMED_PENDING_FULFILL".equals(row.state())) {
                                        return false;
                                    }
                                    if (hasBusinessCompletionLocked(conn, row)) {
                                        return false;
                                    }
                                    try (PreparedStatement ps =
                                            conn.prepareStatement(
                                                    "UPDATE payment_attempts SET "
                                                            + "state='CHARGE_CONFIRMED_UNFULFILLED_FROZEN', updated_ms=? "
                                                            + "WHERE attempt_id=? "
                                                            + "AND state='CHARGE_CONFIRMED_PENDING_FULFILL'")) {
                                        ps.setLong(1, System.currentTimeMillis());
                                        ps.setString(2, attemptId);
                                        return ps.executeUpdate() == 1;
                                    }
                                });
                boolean ok = Boolean.TRUE.equals(demoted);
                if (ok) {
                    logger.info(
                            "gacha-ledger demoted attempt="
                                    + attemptId
                                    + " CHARGE_CONFIRMED_PENDING_FULFILL -> CHARGE_CONFIRMED_UNFULFILLED_FROZEN");
                }
                return ok;
            } catch (SQLException ex) {
                throw new IllegalStateException("demote confirmed pending fulfill failed", ex);
            }
        }
    }

    /** D-4 helper: stamps the prize-pool version onto the player's live session row. */
    public boolean setSessionPrizePoolVersion(String playerUuid, int poolVersion) {
        synchronized (dbLock) {
            try (PreparedStatement ps =
                    connectionLocked()
                            .prepareStatement(
                                    "UPDATE gacha_sessions SET prize_pool_version=? WHERE player_uuid=?")) {
                ps.setInt(1, Math.max(0, poolVersion));
                ps.setString(2, playerUuid);
                return ps.executeUpdate() == 1;
            } catch (SQLException ex) {
                throw new IllegalStateException("session prize pool version update failed", ex);
            }
        }
    }

    public boolean casWagerHoldStateTx(
            Connection conn, String reservationId, String expectedState, String newState,
            String holdOpId) throws SQLException {
        try (PreparedStatement ps =
                conn.prepareStatement(
                        "UPDATE casino_wager_pending_holds SET state=?, hold_op_id=COALESCE(?, hold_op_id), "
                                + "updated_ms=? WHERE reservation_id=? AND state=?")) {
            ps.setString(1, newState);
            ps.setString(2, holdOpId);
            ps.setLong(3, System.currentTimeMillis());
            ps.setString(4, reservationId);
            ps.setString(5, expectedState);
            return ps.executeUpdate() == 1;
        }
    }

    public boolean tryInsertChestClaimsTx(Connection conn, List<ChestClaimRow> claims)
            throws SQLException {
        for (ChestClaimRow row : claims) {
            try (PreparedStatement ps =
                    conn.prepareStatement(
                            "INSERT INTO chest_claims(player_uuid, world_uuid, x, y, z, "
                                    + "canonical_coords, attempt_id, provenance_token, created_ms) "
                                    + "VALUES(?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, row.playerUuid().toString());
                ps.setString(2, row.worldUuid().toString());
                ps.setInt(3, row.x());
                ps.setInt(4, row.y());
                ps.setInt(5, row.z());
                ps.setString(6, row.canonicalCoords());
                ps.setString(7, row.attemptId());
                ps.setString(8, row.provenanceToken());
                ps.setLong(9, row.createdMs() == 0 ? System.currentTimeMillis() : row.createdMs());
                ps.executeUpdate();
            }
        }
        return true;
    }

    static boolean transitionTicketConsumptionLocked(
            Connection c, String attemptId, String expectedState, String newState,
            Integer verifiedConsumed, String afterFingerprintsJson, String playerdataPath,
            String playerdataSha256After) throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "UPDATE ticket_consumptions SET state=?, "
                                + "verified_consumed=COALESCE(?, verified_consumed), "
                                + "after_slot_fingerprints_json=COALESCE(?, after_slot_fingerprints_json), "
                                + "playerdata_path=COALESCE(?, playerdata_path), "
                                + "playerdata_sha256_after=COALESCE(?, playerdata_sha256_after), "
                                + "updated_ms=? WHERE attempt_id=? AND state=?")) {
            ps.setString(1, newState);
            if (verifiedConsumed == null) {
                ps.setNull(2, java.sql.Types.INTEGER);
            } else {
                ps.setInt(2, verifiedConsumed);
            }
            ps.setString(3, afterFingerprintsJson);
            ps.setString(4, playerdataPath);
            ps.setString(5, playerdataSha256After);
            ps.setLong(6, System.currentTimeMillis());
            ps.setString(7, attemptId);
            ps.setString(8, expectedState);
            return ps.executeUpdate() == 1;
        }
    }

    public static void insertTicketConsumptionReservedLocked(Connection c, TicketConsumptionRow row)
            throws SQLException {
        try (PreparedStatement ps =
                c.prepareStatement(
                        "INSERT INTO ticket_consumptions(attempt_id, player_uuid, pull_mode, rarity, "
                                + "requested_count, verified_consumed, before_slot_fingerprints_json, "
                                + "after_slot_fingerprints_json, expected_marker, playerdata_path, "
                                + "playerdata_sha256_after, config_generation, state, created_ms, updated_ms) "
                                + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            bindTicketConsumptionReserved(ps, row);
            ps.executeUpdate();
        }
    }

    // ---- small helpers ----

    static int execUpdate(Connection c, String sql, Object... params) throws SQLException {
        return execUpdateParams(c, sql, params);
    }

    static int execUpdateParams(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                Object p = params[i];
                if (p instanceof Number n) {
                    ps.setLong(i + 1, n.longValue());
                } else {
                    ps.setString(i + 1, p == null ? null : p.toString());
                }
            }
            return ps.executeUpdate();
        }
    }

    static String singleText(Connection c, String sql, String param) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, param);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    static void setLongOrNull(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setLong(index, value);
        }
    }

    static void setBoolOrNull(PreparedStatement ps, int index, Boolean value) throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setInt(index, value ? 1 : 0);
        }
    }

    static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    static Boolean boolOrNull(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v == 1;
    }

    /** Column-tolerant int read for additive columns (pre-v2 rows without the column read as 0). */
    static int intOrZero(ResultSet rs, String column) {
        try {
            int v = rs.getInt(column);
            return rs.wasNull() ? 0 : v;
        } catch (SQLException ex) {
            return 0;
        }
    }

    static String toJsonArray(List<String> values) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"');
            String v = values.get(i) == null ? "" : values.get(i);
            for (int j = 0; j < v.length(); j++) {
                char ch = v.charAt(j);
                if (ch == '"' || ch == '\\') {
                    sb.append('\\');
                }
                sb.append(ch);
            }
            sb.append('"');
        }
        sb.append(']');
        return sb.toString();
    }

    /** Test/maintenance helper: verify every Wave-0 table exists. */
    public boolean hasAllTables() {
        synchronized (dbLock) {
            try (Statement st = connectionLocked().createStatement();
                    ResultSet rs =
                            st.executeQuery(
                                    "SELECT name FROM sqlite_master WHERE type='table'")) {
                java.util.Set<String> found = new java.util.HashSet<>();
                while (rs.next()) {
                    found.add(rs.getString(1));
                }
                return found.containsAll(TABLE_NAMES);
            } catch (SQLException ex) {
                return false;
            }
        }
    }

}
