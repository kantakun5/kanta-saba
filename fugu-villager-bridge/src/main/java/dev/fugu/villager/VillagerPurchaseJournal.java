package dev.fugu.villager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Durable purchase-order journal for {@link VillagerPurchaseService} charge paths: {@code
 * plugins/FuguVillagerBridge/purchase-orders.db} in WAL + {@code synchronous=FULL} mode (the
 * {@link EquipmentOrderStore} connection discipline).
 *
 * <p>Every charge is recorded {@code PREPARED} — with its unique order id, the original
 * idempotency (charge) key, and the refund key derived from that charge key — before the charge
 * is sent, so a service regeneration or restart can restore the non-terminal orders and keep
 * blocking re-acceptance for those players until the original transaction is reconciled by an
 * authoritative result. Creation and transitions commit durably (per-operation connections,
 * synchronous=FULL) and can be read back. Schema/init/read/write failures throw {@link
 * IllegalStateException}; callers fail purchases closed on them.
 *
 * <p>Opening is split in two (受付bf019c00 conditional P1): normal startup uses {@link
 * #openExisting(Path)} (and the plain constructor, which delegates to it) and never creates a
 * database — even when the DB, marker, consumption ledger, and both WAL sidecars are all absent,
 * normal startup fails closed instead of mistaking an operated folder whose files were all
 * deleted (or an empty/switched save destination) for a genuine first run. A missing DB, a
 * missing/mismatched generation marker or init-consumption ledger, a foreign
 * generation/schema/{@code user_version}, a corrupt file, or an isolated/unknown WAL sidecar all
 * fail closed with the original files untouched. Only {@link #initializeNew(Path, Path)}, called
 * explicitly by the plugin startup path when the DB, marker, ledger, and both WAL sidecars are
 * provably absent <em>and</em> an operator init-approval file bound to this environment, purpose,
 * and a one-time nonce is present, creates a fresh journal (see that method for the exact durable
 * consumption sequence). Normal startup never references or consumes an approval file, except
 * that a leftover approval still bearing the consumed nonce is incomplete-consumption evidence
 * and fails closed (a fresh, different-nonce approval next to a healthy DB is ignored untouched).
 *
 * <p>Barter orders additionally carry a durable snapshot of the planned give materials
 * ({@code ACQUISITION_PENDING}, recorded before any inventory removal) plus, after removal, the
 * actual consumed snapshot with its return obligation ({@code ACQUIRED_PENDING_RETURN}): a
 * terminal state is refused while acquisition is unresolved or that obligation is unconfirmed.
 * 受付318939f2 safe-side contract: production never auto-returns those materials into the
 * owner's inventory (or to the ground) and never confirms receipt from an inventory {@code
 * addItem} outcome — such a success does not prove the owner's inventory durably kept the
 * stacks, since it may revert to the pre-return state. The full snapshot therefore stays on
 * the same non-terminal order as an owner-only unreceived claim (fixed reason {@code
 * material_return_unconfirmed} in the service) held for authoritative reconciliation, with
 * no partial-remainder narrowing and no automatic re-grant/double return; {@code
 * RETURN_CONFIRMED} remains only a readable legacy state with no writer in this codebase.
 * Schema v5 ({@link #SCHEMA_VERSION}) appends the separate durable coin-refund confirmation
 * ({@code coin_refund_confirmed_at_ms} / {@code coin_refund_confirmation_key}) at the end of
 * {@code purchase_orders}, so a confirmed coin refund stays distinguishable from the still-held
 * material obligation; a v4 (or older) database is a foreign generation that fails closed here
 * (never migrated). A write whose COMMIT outcome
 * cannot be proven
 * (COMMIT failure or a failed post-COMMIT marker check) throws {@link
 * JournalCommitUnknownException} ({@code committed=true}) instead of looking like an unchanged
 * pre-commit refusal; callers must hold the order for reconciliation on it. For {@code PREPARED}
 * creation, {@link #ensurePrepared(OrderRecord)} resolves that ambiguity against the same record
 * (read-back by order id/charge key, then an idempotent re-insert of the identical record) and
 * only reports success once the row is durably present.
 *
 * <p>Every operation re-proves the generation on the operation's own connection/transaction (see
 * {@link #inTransaction(boolean, SqlOperation, String)}): startup's determined token is compared
 * with {@code purchase_journal_meta} (including its consumed-approval state) and with the marker
 * and ledger files before and after each read/write, inside {@code BEGIN IMMEDIATE} for writes,
 * so a post-startup replacement, meta tamper, or deletion fails closed without changing the
 * originals.
 */
public final class VillagerPurchaseJournal implements AutoCloseable {

    /** Purchase-order lifecycle. {@code PREPARED}/{@code CHARGE_CONFIRMED}/{@code REFUND_PENDING}
     * are non-terminal (the order stays pending and blocks the player); {@code COMPLETED}/{@code
     * REFUNDED}/{@code REJECTED} are terminal and never overwritten. */
    public enum State {
        PREPARED(false),
        CHARGE_CONFIRMED(false),
        REFUND_PENDING(false),
        COMPLETED(true),
        REFUNDED(true),
        REJECTED(true);

        private final boolean terminal;

        State(boolean terminal) {
            this.terminal = terminal;
        }

        public boolean isTerminal() {
            return terminal;
        }

        public boolean isNonTerminal() {
            return !terminal;
        }

        /** Non-terminal states keep the player blocked for re-acceptance. */
        public boolean isPending() {
            return !terminal;
        }
    }

    /**
     * Durable barter-material acquisition/return state of an order. {@code NONE}: no materials
     * are involved (non-barter orders). {@code NOT_ACQUIRED}: removal was explicitly proven not
     * to have happened (inventory removal returned empty without mutating) — the only state from
     * which a barter order may terminate without a return/delivery record, and never rewritten
     * to {@code ACQUISITION_UNKNOWN} afterwards (see {@link #markAcquisitionUnknown}). {@code
     * ACQUISITION_PENDING}: the planned give-material snapshot is durable and removal is about
     * to run (or was interrupted before its outcome was durably recorded); it blocks both billing
     * (service side) and any terminal record, and a restart never downgrades it to {@code
     * NOT_ACQUIRED} by guess. {@code ACQUISITION_UNKNOWN}: removal may have consumed materials
     * but the actual-consumed record could not be confirmed; held for reconciliation on the same
     * order, never auto-returned or terminalised by guess. {@code ACQUIRED_PENDING_RETURN}: the
     * actual consumed snapshot is durable and the materials are <em>unreceived</em> — production
     * holds the full snapshot as an owner-only claim for authoritative reconciliation (fixed
     * reason {@code material_return_unconfirmed}) and never auto-grants them into any
     * inventory, drops them, or narrows the snapshot to a remainder; the order stays
     * non-terminal/pending, blocking re-acceptance, and no terminal state is allowed while it
     * stands. Holding the claim is not receipt and must never be reported as a completed
     * return. {@code RETURN_CONFIRMED}: legacy readable state for rows confirmed by an older
     * build — this codebase has no writer for it any more, because an inventory {@code addItem}
     * success alone never proved durable owner receipt (the inventory may revert), and a mere
     * ground drop never confirmed either. {@code
     * CONSUMED_DELIVERED}: the materials were delivered as payment (successful barter), so no
     * return is owed. {@code PENDING_RETURN} is the legacy v3 spelling of {@code
     * ACQUIRED_PENDING_RETURN}, retained only so the value stays readable/recognised; new writes
     * never produce it.
     */
    public enum MaterialReturnState {
        NONE,
        NOT_ACQUIRED,
        ACQUISITION_PENDING,
        ACQUISITION_UNKNOWN,
        ACQUIRED_PENDING_RETURN,
        PENDING_RETURN,
        RETURN_CONFIRMED,
        CONSUMED_DELIVERED
    }

    /**
     * A journal operation whose COMMIT was executed but whose outcome could not be confirmed
     * afterwards — the {@code COMMIT} statement itself failed ambiguously, or the post-COMMIT
     * marker check failed. The change <em>may already be committed</em> ({@link #isCommitted()}
     * is always {@code true} for this type): callers must hold the order (and any material-return
     * obligation) for reconciliation on the same order and must never treat the failure as
     * "originals and state unchanged", re-send, re-refund, or re-grant by guess. Failures proven
     * <em>before</em> COMMIT (including rolled-back in-transaction failures) keep throwing plain
     * {@link IllegalStateException} with the originals unchanged.
     */
    public static final class JournalCommitUnknownException extends IllegalStateException {
        private final boolean committed;

        public JournalCommitUnknownException(String message, Throwable cause) {
            super(message, cause);
            this.committed = true;
        }

        /** Always {@code true}: the failure happened at/after COMMIT, so the change may stand. */
        public boolean isCommitted() {
            return committed;
        }

        /** Record-accessor form of {@link #isCommitted()}. */
        public boolean committed() {
            return committed;
        }
    }

    /**
     * One durable purchase order. {@code refundPriceMinorOrNull} is set when the order enters
     * {@code REFUND_PENDING} (the amount actually being refunded; {@code null} until then).
     * {@code deliveredAtMsOrNull} is set when delivery already happened but the {@code COMPLETED}
     * record could not be committed durably ({@code null} until then): such an order stays
     * {@code CHARGE_CONFIRMED} (non-terminal, still pending/blocking) yet is distinguishable as
     * "delivered, awaiting record reconciliation" from an undelivered confirmed charge.
     * {@code consumedMaterialsSnapshot} holds the planned (pre-removal) then actual consumed
     * barter materials ({@code ItemStack.serializeAsBytes()} values, Base64/JSON-encoded by the
     * service; empty for non-barter orders) and {@code materialReturnState} their durable
     * acquisition/return state (see {@link MaterialReturnState}).
     * {@code coinRefundConfirmedAtMsOrNull} / {@code coinRefundConfirmationKey} are the separate
     * durable coin-refund confirmation bound to {@code refundKey}; they never discharge a held
     * material obligation.
     */
    public record OrderRecord(
            String orderId,
            String playerUuid,
            String kind,
            String targetInfo,
            long priceMinor,
            String chargeKey,
            String refundKey,
            Long refundPriceMinorOrNull,
            State state,
            String reason,
            long createdAtMs,
            long updatedAtMs,
            Long deliveredAtMsOrNull,
            String consumedMaterialsSnapshot,
            MaterialReturnState materialReturnState,
            Long coinRefundConfirmedAtMsOrNull,
            String coinRefundConfirmationKey) {

        public OrderRecord {
            if (coinRefundConfirmationKey == null) {
                coinRefundConfirmationKey = "";
            }
        }

        /** Legacy 15-argument form: no confirmed coin refund ({@code null} / {@code ""}). */
        public OrderRecord(
                String orderId,
                String playerUuid,
                String kind,
                String targetInfo,
                long priceMinor,
                String chargeKey,
                String refundKey,
                Long refundPriceMinorOrNull,
                State state,
                String reason,
                long createdAtMs,
                long updatedAtMs,
                Long deliveredAtMsOrNull,
                String consumedMaterialsSnapshot,
                MaterialReturnState materialReturnState) {
            this(
                    orderId,
                    playerUuid,
                    kind,
                    targetInfo,
                    priceMinor,
                    chargeKey,
                    refundKey,
                    refundPriceMinorOrNull,
                    state,
                    reason,
                    createdAtMs,
                    updatedAtMs,
                    deliveredAtMsOrNull,
                    consumedMaterialsSnapshot,
                    materialReturnState,
                    null,
                    "");
        }

        public boolean isTerminal() {
            return state != null && state.isTerminal();
        }

        public boolean isPending() {
            return state != null && state.isPending();
        }

        /** True while items were delivered but no terminal record committed (state stays pending). */
        public boolean isDeliveredPending() {
            return state != null && !state.isTerminal() && deliveredAtMsOrNull != null;
        }

        /** True while actually-acquired materials are stored and their return is unconfirmed. */
        public boolean hasMaterialReturnObligation() {
            return consumedMaterialsSnapshot != null
                    && !consumedMaterialsSnapshot.isBlank()
                    && (materialReturnState == MaterialReturnState.ACQUIRED_PENDING_RETURN
                            || materialReturnState == MaterialReturnState.PENDING_RETURN);
        }

        /** Pending-return alias of {@link #hasMaterialReturnObligation()}. */
        public boolean isMaterialReturnPending() {
            return hasMaterialReturnObligation();
        }

        /** True while removal is planned/imminent but its outcome is not durably recorded. */
        public boolean isMaterialAcquisitionPending() {
            return materialReturnState == MaterialReturnState.ACQUISITION_PENDING;
        }

        /** True while removal may have consumed materials but the outcome was never proven. */
        public boolean isMaterialAcquisitionUnknown() {
            return materialReturnState == MaterialReturnState.ACQUISITION_UNKNOWN;
        }

        /** True while acquisition is pending or unknown (never auto-resolved on restart). */
        public boolean hasUnresolvedMaterialAcquisition() {
            return isMaterialAcquisitionPending() || isMaterialAcquisitionUnknown();
        }

        /** True only after removal was explicitly proven to have consumed nothing. */
        public boolean isMaterialNotAcquired() {
            return materialReturnState == MaterialReturnState.NOT_ACQUIRED;
        }

        /**
         * True while no terminal record may commit: acquisition is unresolved, acquired
         * materials still await a confirmed return, or the row carries the legacy {@code
         * RETURN_CONFIRMED} state. 旧RETURN_CONFIRMEDは旧ビルドの読取互換であり耐久受領証明に流用しない:
         * an older build's return-confirmation spelling is readable for compatibility only and
         * never counts as durable owner-receipt proof, so a non-terminal legacy row blocks
         * every terminal transition ({@code REFUNDED}/{@code COMPLETED}/{@code REJECTED})
         * until authoritative reconciliation on the same order resolves it. {@code
         * NOT_ACQUIRED} (explicitly proven empty removal) is the one barter state that does
         * not block termination.
         */
        public boolean blocksTerminalTransition() {
            return hasMaterialReturnObligation()
                    || hasUnresolvedMaterialAcquisition()
                    || materialReturnState == MaterialReturnState.RETURN_CONFIRMED;
        }

        /**
         * True only when a legacy row carries the old-build {@code RETURN_CONFIRMED} spelling.
         * Read-compatibility only: 旧RETURN_CONFIRMEDは旧ビルドの読取互換であり耐久受領証明に流用しない,
         * so this never proves a durable receipt and never releases the terminal hold above.
         */
        public boolean isMaterialReturnConfirmed() {
            return materialReturnState == MaterialReturnState.RETURN_CONFIRMED;
        }

        /**
         * True while a charged non-barter delivery is durably held for the owner's {@code /shop
         * claim}: the order is {@code CHARGE_CONFIRMED} and undelivered, carries no material
         * obligation, and stores the held-goods snapshot under the fixed held-for-claim reason.
         * The snapshot is the only delivery copy until the owner claims it (full fit +
         * {@code saveData()} + delivered-pending/COMPLETED records); there is no ground drop.
         */
        public boolean hasDeliveryClaimPending() {
            return state == State.CHARGE_CONFIRMED
                    && deliveredAtMsOrNull == null
                    && !"barter".equals(kind)
                    && materialReturnState == MaterialReturnState.NONE
                    && DELIVERY_HELD_FOR_CLAIM_REASON.equals(reason)
                    && consumedMaterialsSnapshot != null
                    && !consumedMaterialsSnapshot.isBlank();
        }

        /**
         * True only when the separate durable coin-refund confirmation is strictly bound to this
         * order's owning player, fixed refund key, and refund amount: a non-blank {@code
         * playerUuid}, a non-null confirmation time, a non-blank confirmation key equal to
         * {@code refundKey}, and a present {@code refundPriceMinor}. A tampered, blank, or
         * mismatched confirmation (owner included) never counts as confirmed; stored rows are
         * expected to carry a non-empty {@code playerUuid}.
         */
        public boolean isCoinRefundConfirmed() {
            return playerUuid != null
                    && !playerUuid.isBlank()
                    && coinRefundConfirmedAtMsOrNull != null
                    && coinRefundConfirmationKey != null
                    && !coinRefundConfirmationKey.isBlank()
                    && coinRefundConfirmationKey.equals(refundKey)
                    && refundPriceMinorOrNull != null;
        }
    }

    /**
     * Fixed schema version ({@code PRAGMA user_version}); anything else is another generation.
     * v5 appends the coin-refund confirmation columns at the end of {@code purchase_orders};
     * v4 (and older) databases fail closed on open and are never migrated.
     */
    public static final int SCHEMA_VERSION = 5;

    /** Fixed reason marking a charged non-barter delivery held for the owner's {@code /shop claim}. */
    public static final String DELIVERY_HELD_FOR_CLAIM_REASON = "delivery_held_for_claim";

    /** Fixed reason recorded when a held delivery was claimed after {@code saveData()} succeeded. */
    public static final String DELIVERY_CLAIMED_SAVED_REASON = "delivery_claimed_saved";

    /** Fixed reason recorded when barter materials were claimed after {@code saveData()} succeeded. */
    public static final String MATERIAL_RETURN_CLAIMED_SAVED_REASON = "material_return_claimed_saved";

    /**
     * Legacy V1 one-line init-approval token. <em>Never accepted any more</em>: it is retained
     * only so old files fail as a format mismatch instead of being silently honoured. Valid
     * approvals are the bound V2 format of {@link #formatInitApproval(Path, String)}.
     *
     * @deprecated rejected by {@link #initializeNew(Path, Path)}; use the V2 bound format.
     */
    @Deprecated
    public static final String INIT_APPROVAL_TOKEN = "FUGU_VILLAGER_PURCHASE_INIT_V1";

    /** First line of the bound V2 init-approval file format. */
    public static final String INIT_APPROVAL_HEADER = "FUGU_VILLAGER_PURCHASE_INIT_V2";

    /** Fixed purpose bound into every V2 init approval and consumption-ledger record. */
    public static final String INIT_APPROVAL_PURPOSE = "purchase-journal-init-v1";

    /** Init-approval file name in the plugin data folder (sibling of {@code purchase-orders.db}). */
    public static final String INIT_APPROVAL_FILE_NAME = "purchase-orders.init-approval";

    /** First line of the independent one-time approval-consumption ledger format. */
    private static final String INIT_CONSUMED_HEADER = "FUGU_PURCHASE_JOURNAL_INIT_CONSUMED_V1";

    /** Consumption-ledger file name in the plugin data folder (sibling of the DB). */
    public static final String INIT_CONSUMPTION_LEDGER_FILE_NAME = "purchase-orders.init-consumed";

    private static final String DDL =
            """
            CREATE TABLE purchase_orders (
              order_id TEXT PRIMARY KEY,
              player_uuid TEXT NOT NULL,
              kind TEXT NOT NULL,
              target_info TEXT NOT NULL DEFAULT '',
              price_minor INTEGER NOT NULL CHECK(price_minor >= 0),
              charge_key TEXT NOT NULL UNIQUE,
              refund_key TEXT NOT NULL,
              refund_price_minor INTEGER,
              state TEXT NOT NULL CHECK(state IN (
                'PREPARED','CHARGE_CONFIRMED','REFUND_PENDING','COMPLETED','REFUNDED','REJECTED'
              )),
              reason TEXT NOT NULL DEFAULT '',
              created_at_ms INTEGER NOT NULL,
              updated_at_ms INTEGER NOT NULL,
              delivered_at_ms INTEGER,
              consumed_materials_snapshot TEXT NOT NULL DEFAULT '',
              material_return_state TEXT NOT NULL DEFAULT 'NONE' CHECK(material_return_state IN (
                'NONE','NOT_ACQUIRED','ACQUISITION_PENDING','ACQUISITION_UNKNOWN',
                'ACQUIRED_PENDING_RETURN','PENDING_RETURN','RETURN_CONFIRMED','CONSUMED_DELIVERED'
              )),
              coin_refund_confirmed_at_ms INTEGER,
              coin_refund_confirmation_key TEXT NOT NULL DEFAULT ''
            );
            CREATE TABLE purchase_journal_meta (
              id INTEGER PRIMARY KEY CHECK(id = 1),
              generation_token TEXT NOT NULL,
              approval_state TEXT NOT NULL CHECK(approval_state IN ('PENDING','CONSUMED')),
              approval_nonce_hash TEXT NOT NULL,
              environment TEXT NOT NULL,
              purpose TEXT NOT NULL
            );
            CREATE INDEX idx_purchase_orders_pending_player
              ON purchase_orders(player_uuid, state);
            CREATE INDEX idx_purchase_orders_state_created
              ON purchase_orders(state, created_at_ms);
            """;

    /** One expected {@code PRAGMA table_info} row of the fixed schema. */
    private record ExpectedColumn(String name, String type, int notNull, String defaultValue, int pk) {}

    private static final List<ExpectedColumn> EXPECTED_PURCHASE_ORDER_COLUMNS =
            List.of(
                    new ExpectedColumn("order_id", "TEXT", 0, null, 1),
                    new ExpectedColumn("player_uuid", "TEXT", 1, null, 0),
                    new ExpectedColumn("kind", "TEXT", 1, null, 0),
                    new ExpectedColumn("target_info", "TEXT", 1, "''", 0),
                    new ExpectedColumn("price_minor", "INTEGER", 1, null, 0),
                    new ExpectedColumn("charge_key", "TEXT", 1, null, 0),
                    new ExpectedColumn("refund_key", "TEXT", 1, null, 0),
                    new ExpectedColumn("refund_price_minor", "INTEGER", 0, null, 0),
                    new ExpectedColumn("state", "TEXT", 1, null, 0),
                    new ExpectedColumn("reason", "TEXT", 1, "''", 0),
                    new ExpectedColumn("created_at_ms", "INTEGER", 1, null, 0),
                    new ExpectedColumn("updated_at_ms", "INTEGER", 1, null, 0),
                    new ExpectedColumn("delivered_at_ms", "INTEGER", 0, null, 0),
                    new ExpectedColumn("consumed_materials_snapshot", "TEXT", 1, "''", 0),
                    new ExpectedColumn("material_return_state", "TEXT", 1, "'NONE'", 0),
                    new ExpectedColumn("coin_refund_confirmed_at_ms", "INTEGER", 0, null, 0),
                    new ExpectedColumn("coin_refund_confirmation_key", "TEXT", 1, "''", 0));

    private static final List<ExpectedColumn> EXPECTED_META_COLUMNS =
            List.of(
                    new ExpectedColumn("id", "INTEGER", 0, null, 1),
                    new ExpectedColumn("generation_token", "TEXT", 1, null, 0),
                    new ExpectedColumn("approval_state", "TEXT", 1, null, 0),
                    new ExpectedColumn("approval_nonce_hash", "TEXT", 1, null, 0),
                    new ExpectedColumn("environment", "TEXT", 1, null, 0),
                    new ExpectedColumn("purpose", "TEXT", 1, null, 0));

    private static final Set<String> EXPECTED_TABLES =
            Set.of("purchase_journal_meta", "purchase_orders");

    private static final Set<String> EXPECTED_INDEXES =
            Set.of("idx_purchase_orders_pending_player", "idx_purchase_orders_state_created");

    /** Autoindexes SQLite creates for the PK / UNIQUE constraints of {@code purchase_orders}. */
    private static final Set<String> EXPECTED_AUTOINDEXES =
            Set.of(
                    "sqlite_autoindex_purchase_orders_1", "sqlite_autoindex_purchase_orders_2");

    /** Table definition SQL expected in {@code sqlite_master} (compared whitespace-normalised). */
    private static final Map<String, String> EXPECTED_TABLE_SQL =
            Map.of(
                    "purchase_orders",
                    "CREATE TABLE purchase_orders (order_id TEXT PRIMARY KEY,"
                            + " player_uuid TEXT NOT NULL, kind TEXT NOT NULL,"
                            + " target_info TEXT NOT NULL DEFAULT '',"
                            + " price_minor INTEGER NOT NULL CHECK(price_minor >= 0),"
                            + " charge_key TEXT NOT NULL UNIQUE, refund_key TEXT NOT NULL,"
                            + " refund_price_minor INTEGER,"
                            + " state TEXT NOT NULL CHECK(state IN ('PREPARED','CHARGE_CONFIRMED',"
                            + "'REFUND_PENDING','COMPLETED','REFUNDED','REJECTED')),"
                            + " reason TEXT NOT NULL DEFAULT '', created_at_ms INTEGER NOT NULL,"
                            + " updated_at_ms INTEGER NOT NULL, delivered_at_ms INTEGER,"
                            + " consumed_materials_snapshot TEXT NOT NULL DEFAULT '',"
                            + " material_return_state TEXT NOT NULL DEFAULT 'NONE'"
                            + " CHECK(material_return_state IN ('NONE','NOT_ACQUIRED',"
                            + "'ACQUISITION_PENDING','ACQUISITION_UNKNOWN',"
                            + "'ACQUIRED_PENDING_RETURN','PENDING_RETURN',"
                            + "'RETURN_CONFIRMED','CONSUMED_DELIVERED')),"
                            + " coin_refund_confirmed_at_ms INTEGER,"
                            + " coin_refund_confirmation_key TEXT NOT NULL DEFAULT '')",
                    "purchase_journal_meta",
                    "CREATE TABLE purchase_journal_meta (id INTEGER PRIMARY KEY CHECK(id = 1),"
                            + " generation_token TEXT NOT NULL,"
                            + " approval_state TEXT NOT NULL"
                            + " CHECK(approval_state IN ('PENDING','CONSUMED')),"
                            + " approval_nonce_hash TEXT NOT NULL, environment TEXT NOT NULL,"
                            + " purpose TEXT NOT NULL)");

    /** Named-index definition SQL expected in {@code sqlite_master} (whitespace-normalised). */
    private static final Map<String, String> EXPECTED_INDEX_SQL =
            Map.of(
                    "idx_purchase_orders_pending_player",
                    "CREATE INDEX idx_purchase_orders_pending_player"
                            + " ON purchase_orders(player_uuid, state)",
                    "idx_purchase_orders_state_created",
                    "CREATE INDEX idx_purchase_orders_state_created"
                            + " ON purchase_orders(state, created_at_ms)");

    /** One expected {@code PRAGMA index_info} row (column name + its cid in the table). */
    private record ExpectedIndexColumn(String name, int cid) {}

    /** Expected {@code PRAGMA index_info} columns (name + table cid, in order) per named index. */
    private static final Map<String, List<ExpectedIndexColumn>> EXPECTED_INDEX_COLUMNS =
            Map.of(
                    "idx_purchase_orders_pending_player",
                    List.of(
                            new ExpectedIndexColumn("player_uuid", 1),
                            new ExpectedIndexColumn("state", 8)),
                    "idx_purchase_orders_state_created",
                    List.of(
                            new ExpectedIndexColumn("state", 8),
                            new ExpectedIndexColumn("created_at_ms", 10)));

    /** Autoindex column sets (by column name, suffix-independent) for PK and UNIQUE indexes. */
    private static final Set<Set<String>> EXPECTED_AUTOINDEX_COLUMN_SETS =
            Set.of(Set.of("order_id"), Set.of("charge_key"));

    private static final String PENDING_STATES_SQL =
            "'PREPARED','CHARGE_CONFIRMED','REFUND_PENDING'";

    private final Path dbFile;
    private final Path markerFile;
    private final Path consumptionLedgerFile;
    private final String generationToken;
    private final String approvalNonceHash;
    private final String journalEnvironment;
    private final String initApprovalPurpose;
    private final Object lock = new Object();
    private boolean closed;

    /**
     * Test-only failure injection for the durable init sequence: invoked with the step name
     * ({@code "ledger"}, {@code "metaConsume"}, {@code "approvalDelete"}) immediately before that
     * step; a test hook throws to simulate the step failing. Always {@code null} in production.
     */
    static volatile java.util.function.Consumer<String> initStepFailureHookForTest;

    /**
     * Test-only failure injection inside {@code inTransaction}: invoked immediately after a
     * successful COMMIT and before the post-commit marker check; a test hook may tamper with the
     * marker to prove the committed-but-unconfirmed path. Always {@code null} in production.
     */
    static volatile Runnable afterCommitHookForTest;

    /**
     * Test-only failure injection inside {@code inTransaction}: invoked immediately before the
     * COMMIT statement; a throwing hook simulates an ambiguous COMMIT failure whose transaction
     * is rolled back when the connection closes (the row never lands). Always {@code null} in
     * production.
     */
    static volatile Runnable beforeCommitHookForTest;

    /** Bounded attempts for {@link #ensurePrepared(OrderRecord)} read-back/re-insert resolution. */
    private static final int ENSURE_PREPARED_MAX_ATTEMPTS = 3;

    /** Result of a fully validated existing journal (paths + generation/consumption facts). */
    private record ValidatedOpen(
            Path dbFile,
            Path markerFile,
            String generationToken,
            String approvalNonceHash,
            String environment,
            String purpose) {}

    /** Parsed {@code purchase-orders.init-approval} (one-time nonce + its SHA-256 hash). */
    private record ParsedApproval(String nonce, String nonceHash) {}

    /** Parsed {@code purchase-orders.init-consumed} consumption-ledger facts. */
    private record ParsedConsumptionLedger(
            String environment, String purpose, String generationToken, String approvalNonceHash) {}

    /** DB meta-table facts read for generation/consumption cross-checks. */
    private record MetaFacts(
            String generationToken,
            String approvalState,
            String approvalNonceHash,
            String environment,
            String purpose) {}

    /** Strict tri-state of one journal-side file (no-follow inspection). */
    private enum FilePresence {
        ABSENT,
        REGULAR_FILE,
        OTHER,
        UNKNOWN
    }

    /**
     * Normal-startup constructor: identical to {@link #openExisting(Path)}. It never creates a
     * database file — a missing/foreign/corrupt journal fails closed with {@link
     * IllegalStateException} and the original files untouched.
     */
    public VillagerPurchaseJournal(Path dbFile) {
        this(validateExisting(dbFile));
    }

    private VillagerPurchaseJournal(ValidatedOpen opened) {
        this.dbFile = opened.dbFile();
        this.markerFile = opened.markerFile();
        this.consumptionLedgerFile = initConsumptionLedgerFileFor(opened.dbFile());
        this.generationToken = opened.generationToken();
        this.approvalNonceHash = opened.approvalNonceHash();
        this.journalEnvironment = opened.environment();
        this.initApprovalPurpose = opened.purpose();
    }

    /** Marker file holding the generation token paired with {@code dbFile} in the DB meta table. */
    public static Path markerFileFor(Path dbFile) {
        Path db = absolute(dbFile);
        return db.resolveSibling(db.getFileName().toString() + ".generation");
    }

    /** SQLite WAL sidecar path paired with {@code dbFile}. */
    public static Path walFileFor(Path dbFile) {
        Path db = absolute(dbFile);
        return db.resolveSibling(db.getFileName().toString() + "-wal");
    }

    /** SQLite shared-memory sidecar path paired with {@code dbFile}. */
    public static Path shmFileFor(Path dbFile) {
        Path db = absolute(dbFile);
        return db.resolveSibling(db.getFileName().toString() + "-shm");
    }

    /** Operator init-approval file paired with {@code dbFile} in the same directory. */
    public static Path initApprovalFileFor(Path dbFile) {
        Path db = absolute(dbFile);
        return db.resolveSibling(INIT_APPROVAL_FILE_NAME);
    }

    /** Independent one-time approval-consumption ledger paired with {@code dbFile}. */
    public static Path initConsumptionLedgerFileFor(Path dbFile) {
        Path db = absolute(dbFile);
        return db.resolveSibling(INIT_CONSUMPTION_LEDGER_FILE_NAME);
    }

    /**
     * Canonical environment identity an init approval is bound to: the normalised absolute DB
     * path ({@code plugins/FuguVillagerBridge/purchase-orders.db} in production). The same value
     * is stored in the DB meta table, the consumption ledger, and required in the approval file,
     * so an approval minted for one folder can never initialise (or resurrect) another.
     */
    public static String environmentFor(Path dbFile) {
        if (dbFile == null) {
            throw new IllegalStateException("purchase-orders.db path is missing");
        }
        String environment = absolute(dbFile).toString();
        if (environment.contains("\n") || environment.contains("\r")) {
            throw new IllegalStateException(
                    "purchase-orders.db path cannot be bound into an init approval: " + dbFile);
        }
        return environment;
    }

    /**
     * Formats a valid bound V2 init-approval file content for {@code dbFile} with the given
     * one-time {@code nonce} (a canonical {@link UUID#toString()} value; generate a fresh one per
     * initialization attempt and never reuse it). Fixed format, exactly four LF-terminated lines:
     *
     * <pre>
     * FUGU_VILLAGER_PURCHASE_INIT_V2
     * environment=&lt;{@link #environmentFor(Path)} of the target DB&gt;
     * purpose=purchase-journal-init-v1
     * nonce=&lt;canonical UUID, used exactly once&gt;
     * </pre>
     *
     * @throws IllegalStateException when the nonce is not a canonical UUID string.
     */
    public static String formatInitApproval(Path dbFile, String nonce) {
        if (nonce == null || nonce.isBlank()) {
            throw new IllegalStateException("purchase journal init approval nonce is missing");
        }
        UUID parsed;
        try {
            parsed = UUID.fromString(nonce);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                    "purchase journal init approval nonce is not a UUID: " + nonce, ex);
        }
        if (!parsed.toString().equals(nonce)) {
            throw new IllegalStateException(
                    "purchase journal init approval nonce is not canonical: " + nonce);
        }
        return INIT_APPROVAL_HEADER
                + "\n"
                + "environment="
                + environmentFor(dbFile)
                + "\n"
                + "purpose="
                + INIT_APPROVAL_PURPOSE
                + "\n"
                + "nonce="
                + parsed
                + "\n";
    }

    private static String sha256Hex(String value) {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                out.append(Character.forDigit((b >> 4) & 0xF, 16));
                out.append(Character.forDigit(b & 0xF, 16));
            }
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable for init approval hashing", ex);
        }
    }

    /**
     * True only when the DB, its marker, its init-consumption ledger, and both WAL sidecars are
     * all provably {@code ABSENT} (strict tri-state, no-follow: a symlink/other/unknown state is
     * never "absent"). All-absent alone is <em>not</em> proof of a genuine first run — an operated
     * folder whose files were all deleted looks identical — so normal startup must never
     * initialise from this alone; {@link #initializeNew(Path, Path)} additionally requires a valid
     * bound operator approval file. Any existing piece (for example a marker or ledger whose DB
     * was deleted, or a half-initialised {@code PENDING} journal) means "not all-absent".
     */
    public static boolean isUninitialized(Path dbFile) {
        if (dbFile == null) {
            return false;
        }
        Path db = absolute(dbFile);
        return presenceOf(db) == FilePresence.ABSENT
                && presenceOf(markerFileFor(db)) == FilePresence.ABSENT
                && presenceOf(initConsumptionLedgerFileFor(db)) == FilePresence.ABSENT
                && presenceOf(walFileFor(db)) == FilePresence.ABSENT
                && presenceOf(shmFileFor(db)) == FilePresence.ABSENT;
    }

    /**
     * Opens an existing journal exactly as-is, creating nothing. Before any connection,
     * the DB, marker, and consumption ledger must be regular files (no symlinks), both WAL
     * sidecars must be absent (a pre-existing isolated/unknown sidecar fails closed here,
     * untouched), and the marker token must be readable. The validation read itself uses a
     * read-only connection; any empty {@code -wal}/{@code -shm} residue created by that own
     * read-only open is checkpointed away before this method returns or throws, so a later
     * strict open is not refused by this call's own residue. The DB is then validated through a
     * read-only ({@code mode=ro} + {@code query_only}) connection only: fixed {@code
     * user_version}, WAL journal mode, exact {@code table_info} for both tables, the complete
     * {@code sqlite_master} set (exactly the two tables with their definition SQL, exactly the
     * two named indexes plus the two constraint autoindexes with matching SQL/{@code
     * index_info}/{@code index_list}, and no view/trigger/extra table/index), every {@code
     * integrity_check} row {@code ok}, the singleton meta generation token equal to the marker,
     * and — the consumption proof — meta {@code approval_state} exactly {@code CONSUMED} with
     * environment/purpose/nonce-hash identical across meta, ledger, and this DB's canonical
     * environment. A half-initialised journal ({@code PENDING}, missing/mismatched ledger, or a
     * leftover approval still bearing the consumed nonce) therefore never opens for normal use.
     * Normal startup never consumes an approval file. Any miss throws {@link
     * IllegalStateException} (fail closed) without DDL, WAL mode changes, repairs, or overwrites,
     * leaving the original files unchanged.
     */
    public static VillagerPurchaseJournal openExisting(Path dbFile) {
        return new VillagerPurchaseJournal(validateExisting(dbFile, false));
    }

    /**
     * True only when {@code approvalFile} is a regular file (no-follow tri-state: absent,
     * symlink/other, and unknown states are all {@code false}) whose content is a valid bound V2
     * approval <em>for {@code dbFile}</em>: exact {@link #INIT_APPROVAL_HEADER} line,
     * {@code environment=} equal to {@link #environmentFor(Path) environmentFor(dbFile)}, {@code
     * purpose=} equal to {@link #INIT_APPROVAL_PURPOSE}, and a canonical one-time {@code nonce=}
     * UUID (see {@link #formatInitApproval(Path, String)}). The legacy fixed one-line token and
     * any environment/purpose/nonce mismatch are rejected. Never throws. There is deliberately no
     * DB-less overload: an approval cannot be judged without the environment it binds to.
     */
    public static boolean isValidInitApproval(Path dbFile, Path approvalFile) {
        try {
            parseInitApproval(dbFile, approvalFile);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static ParsedApproval parseInitApproval(Path dbFile, Path approvalFile) {
        if (dbFile == null) {
            throw new IllegalStateException("purchase-orders.db path is missing");
        }
        if (approvalFile == null) {
            throw new IllegalStateException("purchase journal init approval file is missing");
        }
        Path approval = absolute(approvalFile);
        String content = readRegularFileUtf8Strict(approval, "purchase journal init approval");
        List<String> lines = splitFixedLines(content);
        if (lines.size() != 4
                || !INIT_APPROVAL_HEADER.equals(lines.get(0))
                || !lines.get(1).startsWith("environment=")
                || !lines.get(2).startsWith("purpose=")
                || !lines.get(3).startsWith("nonce=")) {
            throw new IllegalStateException(
                    "purchase journal init approval format mismatch: " + approval);
        }
        String environment = lines.get(1).substring("environment=".length());
        if (!environmentFor(dbFile).equals(environment)) {
            throw new IllegalStateException(
                    "purchase journal init approval environment mismatch: " + approval);
        }
        String purpose = lines.get(2).substring("purpose=".length());
        if (!INIT_APPROVAL_PURPOSE.equals(purpose)) {
            throw new IllegalStateException(
                    "purchase journal init approval purpose mismatch: " + approval);
        }
        String nonce = lines.get(3).substring("nonce=".length());
        UUID parsedNonce;
        try {
            parsedNonce = UUID.fromString(nonce);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException(
                    "purchase journal init approval nonce mismatch: " + approval, ex);
        }
        if (!parsedNonce.toString().equals(nonce)) {
            throw new IllegalStateException(
                    "purchase journal init approval nonce is not canonical: " + approval);
        }
        return new ParsedApproval(parsedNonce.toString(), sha256Hex(parsedNonce.toString()));
    }

    /** Non-throwing {@link #parseInitApproval} for the consumed-approval remnant peek only. */
    private static java.util.Optional<ParsedApproval> tryParseInitApproval(
            Path dbFile, Path approvalFile) {
        try {
            return java.util.Optional.of(parseInitApproval(dbFile, approvalFile));
        } catch (RuntimeException ex) {
            return java.util.Optional.empty();
        }
    }

    private static String formatInitConsumptionLedger(
            String environment, String purpose, String generationToken, String approvalNonceHash) {
        return INIT_CONSUMED_HEADER
                + "\n"
                + "environment="
                + environment
                + "\n"
                + "purpose="
                + purpose
                + "\n"
                + "generation="
                + generationToken
                + "\n"
                + "approval_nonce_hash="
                + approvalNonceHash
                + "\n";
    }

    private static ParsedConsumptionLedger parseInitConsumptionLedger(Path ledgerFile) {
        Path ledger = absolute(ledgerFile);
        String content = readRegularFileUtf8Strict(ledger, "purchase journal init consumption");
        List<String> lines = splitFixedLines(content);
        if (lines.size() != 5
                || !INIT_CONSUMED_HEADER.equals(lines.get(0))
                || !lines.get(1).startsWith("environment=")
                || !lines.get(2).startsWith("purpose=")
                || !lines.get(3).startsWith("generation=")
                || !lines.get(4).startsWith("approval_nonce_hash=")) {
            throw new IllegalStateException(
                    "purchase journal init consumption ledger format mismatch: " + ledger);
        }
        String environment = lines.get(1).substring("environment=".length());
        String purpose = lines.get(2).substring("purpose=".length());
        String generation = lines.get(3).substring("generation=".length());
        String nonceHash = lines.get(4).substring("approval_nonce_hash=".length());
        if (environment.isBlank() || purpose.isBlank() || generation.isBlank() || nonceHash.isBlank()) {
            throw new IllegalStateException(
                    "purchase journal init consumption ledger is incomplete: " + ledger);
        }
        return new ParsedConsumptionLedger(environment, purpose, generation, nonceHash);
    }

    /** Reads a regular (no-follow) file as strict UTF-8; any other state fails closed. */
    private static String readRegularFileUtf8Strict(Path file, String label) {
        FilePresence presence = presenceOf(file);
        if (presence != FilePresence.REGULAR_FILE) {
            throw new IllegalStateException(
                    label + " missing or not a regular file (state=" + presence + "): " + file);
        }
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readAllBytes();
        } catch (IOException | RuntimeException ex) {
            throw new IllegalStateException(label + " unreadable: " + file, ex);
        }
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes))
                    .toString();
        } catch (java.nio.charset.CharacterCodingException ex) {
            throw new IllegalStateException(label + " is not valid UTF-8: " + file, ex);
        }
    }

    /**
     * Splits fixed-format file content into lines. One trailing line terminator ({@code \n},
     * {@code \r\n}, or {@code \r}) is file framing, not content; empty interior lines are kept so
     * exact line-count checks reject them.
     */
    private static List<String> splitFixedLines(String content) {
        String body = content;
        if (body.endsWith("\r\n")) {
            body = body.substring(0, body.length() - 2);
        } else if (body.endsWith("\n") || body.endsWith("\r")) {
            body = body.substring(0, body.length() - 1);
        }
        if (body.isEmpty()) {
            return List.of();
        }
        return List.of(body.split("\r\n|\n|\r", -1));
    }

    private static void consumeInitApproval(Path approvalFile) {
        Path approval = absolute(approvalFile);
        if (presenceOf(approval) != FilePresence.REGULAR_FILE) {
            throw new IllegalStateException(
                    "purchase journal init approval cannot be consumed (not a regular file): "
                            + approval);
        }
        try {
            Files.delete(approval);
        } catch (IOException | RuntimeException ex) {
            throw new IllegalStateException(
                    "purchase journal init approval consumption failed: " + approval, ex);
        }
        if (presenceOf(approval) != FilePresence.ABSENT) {
            throw new IllegalStateException(
                    "purchase journal init approval still present after deletion: " + approval);
        }
    }

    /**
     * Same operator-approved initialization as {@link #initializeNew(Path, Path)}, using the
     * default approval file location {@link #initApprovalFileFor(Path)}. The approval file is
     * still mandatory; this overload is not a bypass for normal startup.
     */
    public static VillagerPurchaseJournal initializeNew(Path dbFile) {
        if (dbFile == null) {
            throw new IllegalStateException("purchase-orders.db path is missing");
        }
        return initializeNew(dbFile, initApprovalFileFor(dbFile));
    }

    /**
     * Explicit operator-approved initialization — the only path that ever creates a journal.
     * All five files (DB/marker/consumption-ledger/{@code -wal}/{@code -shm}) must be provably
     * absent <em>and</em> {@code approvalFile} must be a valid bound V2 one-time approval for this
     * DB (regular file, no symlink, exact format of {@link #formatInitApproval(Path, String)};
     * re-checked after creating the parent directory); anything present, unknown, unapproved, or
     * bound to another environment/purpose refuses with {@link IllegalStateException} and leaves
     * the originals (including the approval file) untouched. The durable sequence is:
     *
     * <ol>
     *   <li>create the DB (fixed DDL, new generation token, meta {@code approval_state=PENDING}
     *       with the approval nonce hash, environment and purpose) and commit it durably;
     *   <li>write the generation marker ({@code CREATE_NEW}, forced, read back);
     *   <li>write the independent consumption ledger ({@code CREATE_NEW}, forced, read back) —
     *       environment, purpose, generation, and approval nonce hash;
     *   <li>flip meta {@code approval_state} to {@code CONSUMED} in its own durable commit;
     *   <li>checkpoint and clear any WAL sidecars left by the write connections, re-validate
     *       the whole journal, delete the approval file, clear sidecars again, then re-validate
     *       once more through {@link #openExisting(Path)} and clear its read-only sidecar
     *       residue for the returned instance (no {@code -wal}/{@code -shm} remains).
     * </ol>
     *
     * <p>A failure at any step throws and leaves whatever was already created in place (originals
     * preserved, approval unconsumed unless the delete step itself failed after consumption was
     * recorded): such a half-initialised journal can never be opened by {@link
     * #openExisting(Path)} — it requires {@code CONSUMED} + ledger + marker generation +
     * environment/purpose/nonce-hash full agreement, and a leftover approval bearing the consumed
     * nonce fails closed until an operator removes it and reconciles. A restored old approval is
     * thereby distinguishable from a fresh one and can never authorise a first run over existing
     * pieces. Normal startup never calls this implicitly, and an already-existing DB is opened
     * via {@link #openExisting(Path)} instead (approval untouched, never consumed).
     */
    public static VillagerPurchaseJournal initializeNew(Path dbFile, Path approvalFile) {
        if (dbFile == null) {
            throw new IllegalStateException("purchase-orders.db path is missing");
        }
        if (approvalFile == null) {
            throw new IllegalStateException("purchase journal init approval file is missing");
        }
        Path db = absolute(dbFile);
        Path approval = absolute(approvalFile);
        ensureDriver();
        Path marker = markerFileFor(db);
        Path wal = walFileFor(db);
        Path shm = shmFileFor(db);
        Path ledger = initConsumptionLedgerFileFor(db);
        requireAllAbsent(db, marker, ledger, wal, shm);
        parseInitApproval(db, approval);
        Path parent = db.getParent();
        if (parent != null) {
            try {
                Files.createDirectories(parent);
            } catch (IOException ex) {
                throw new IllegalStateException(
                        "purchase-orders.db directory unavailable: " + parent, ex);
            }
        }
        // Re-prove absence + approval after mkdir: another process may have raced us meanwhile.
        requireAllAbsent(db, marker, ledger, wal, shm);
        ParsedApproval approvalFacts = parseInitApproval(db, approval);
        String environment = environmentFor(db);
        String token = UUID.randomUUID().toString();
        try (Connection conn = DriverManager.getConnection(createUrl(db));
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            try (ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                if (!rs.next() || !"wal".equalsIgnoreCase(rs.getString(1))) {
                    throw new IllegalStateException(
                            "purchase-orders.db initial WAL mode unavailable: " + db);
                }
            }
            st.execute("PRAGMA synchronous=FULL");
            conn.setAutoCommit(false);
            try {
                for (String sql : DDL.split(";")) {
                    String trimmed = sql.trim();
                    if (!trimmed.isEmpty()) {
                        st.execute(trimmed);
                    }
                }
                st.execute("PRAGMA user_version=" + SCHEMA_VERSION);
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "INSERT INTO purchase_journal_meta(id,generation_token,"
                                        + " approval_state,approval_nonce_hash,environment,purpose)"
                                        + " VALUES(1,?,'PENDING',?,?,?)")) {
                    ps.setString(1, token);
                    ps.setString(2, approvalFacts.nonceHash());
                    ps.setString(3, environment);
                    ps.setString(4, INIT_APPROVAL_PURPOSE);
                    ps.executeUpdate();
                }
                conn.commit();
                checkpointWalTruncate(conn, db);
            } catch (SQLException | RuntimeException ex) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                    // The original failure below is the result; closing rolls back regardless.
                }
                throw ex;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("purchase-orders.db initialization failed: " + db, ex);
        }
        checkpointAndClearSidecars(db);
        writeMarkerDurable(marker, token);
        // Independent durable consumption record BEFORE the DB meta flips to CONSUMED: if this
        // write fails, the journal stays PENDING with no ledger and openExisting refuses it.
        invokeInitStepForTest("ledger");
        String ledgerContent =
                formatInitConsumptionLedger(
                        environment, INIT_APPROVAL_PURPOSE, token, approvalFacts.nonceHash());
        writeFileCreateNewDurable(ledger, ledgerContent, "purchase journal init consumption ledger");
        ParsedConsumptionLedger ledgerReadBack = parseInitConsumptionLedger(ledger);
        if (!environment.equals(ledgerReadBack.environment())
                || !INIT_APPROVAL_PURPOSE.equals(ledgerReadBack.purpose())
                || !token.equals(ledgerReadBack.generationToken())
                || !approvalFacts.nonceHash().equals(ledgerReadBack.approvalNonceHash())) {
            throw new IllegalStateException(
                    "purchase journal init consumption ledger readback mismatch: " + ledger);
        }
        // Durable consumption step 2: meta PENDING -> CONSUMED in its own commit. If this fails,
        // the ledger exists but the meta still says PENDING, so openExisting refuses the journal.
        invokeInitStepForTest("metaConsume");
        consumeInitApprovalInDb(db, token, approvalFacts.nonceHash(), environment);
        checkpointAndClearSidecars(db);
        // Re-validation (the approval file still exists at this point, so the consumed-nonce
        // remnant peek is deferred to the final openExisting after the delete below).
        VillagerPurchaseJournal created =
                new VillagerPurchaseJournal(validateExisting(db, true));
        try {
            invokeInitStepForTest("approvalDelete");
            consumeInitApproval(approval);
        } catch (RuntimeException ex) {
            created.close();
            throw ex;
        }
        try {
            checkpointAndClearSidecars(db);
            VillagerPurchaseJournal opened = openExisting(db);
            try {
                checkpointAndClearSidecars(db);
            } catch (RuntimeException ex) {
                opened.close();
                throw ex;
            }
            return opened;
        } catch (RuntimeException ex) {
            created.close();
            throw ex;
        }
    }

    private static void invokeInitStepForTest(String step) {
        java.util.function.Consumer<String> hook = initStepFailureHookForTest;
        if (hook != null) {
            hook.accept(step);
        }
    }

    /**
     * Durably flips the meta {@code approval_state} from {@code PENDING} to {@code CONSUMED},
     * guarded by generation token, nonce hash, and environment, on its own synchronous=FULL
     * commit. Any mismatch or failure leaves the journal non-openable (fail closed).
     */
    private static void consumeInitApprovalInDb(
            Path db, String token, String approvalNonceHash, String environment) {
        try (Connection conn = DriverManager.getConnection(readWriteUrl(db));
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA synchronous=FULL");
            conn.setAutoCommit(false);
            try {
                int updated;
                try (PreparedStatement ps =
                        conn.prepareStatement(
                                "UPDATE purchase_journal_meta SET approval_state='CONSUMED'"
                                        + " WHERE id=1 AND generation_token=?"
                                        + " AND approval_state='PENDING' AND approval_nonce_hash=?"
                                        + " AND environment=? AND purpose=?")) {
                    ps.setString(1, token);
                    ps.setString(2, approvalNonceHash);
                    ps.setString(3, environment);
                    ps.setString(4, INIT_APPROVAL_PURPOSE);
                    updated = ps.executeUpdate();
                }
                if (updated != 1) {
                    throw new IllegalStateException(
                            "purchase journal init approval consumption state mismatch: " + db);
                }
                conn.commit();
                checkpointWalTruncate(conn, db);
            } catch (SQLException | RuntimeException ex) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                    // The original failure below is the result; closing rolls back regardless.
                }
                throw ex;
            }
        } catch (SQLException ex) {
            throw new IllegalStateException(
                    "purchase journal init approval consumption commit failed: " + db, ex);
        }
    }

    /**
     * Runs {@code PRAGMA wal_checkpoint(TRUNCATE)} on an open write connection and proves no
     * frame remains: {@code busy} and {@code log} must both be {@code 0} (busy means another
     * connection still holds the WAL, so nothing may be removed afterwards). Callers invoke
     * this after their durable commit and before closing the connection.
     */
    private static void checkpointWalTruncate(Connection conn, Path db) throws SQLException {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA wal_checkpoint(TRUNCATE)")) {
            if (!rs.next()) {
                throw new IllegalStateException(
                        "purchase-orders.db wal_checkpoint returned no row: " + db);
            }
            int busy = rs.getInt(1);
            int logFrames = rs.getInt(2);
            if (busy != 0 || logFrames != 0) {
                throw new IllegalStateException(
                        "purchase-orders.db wal_checkpoint(TRUNCATE) incomplete (busy="
                                + busy
                                + ", log="
                                + logFrames
                                + "): "
                                + db);
            }
        }
    }

    /**
     * Checkpoint/removal of {@code -wal}/{@code -shm} residue left by this process's own just-
     * closed connections: the {@link #initializeNew(Path, Path)} write connections (after their
     * durable commits, before any {@link #openExisting(Path)} re-validation) and the read-only
     * validation open in {@code validateExisting} (whose entry absence proof already passed, so
     * anything present now was created by that own open). A successful {@code TRUNCATE}
     * checkpoint (busy/log both {@code 0}) proves no committed frame remains only in the WAL;
     * the last-connection close then normally removes both files, and the fallback below deletes
     * only a proven-empty (0-byte) WAL plus the shm index. An unknown/other sidecar state, a busy
     * or incomplete checkpoint, or a non-empty WAL fails closed with the files untouched (never
     * deleted), and a pre-existing sidecar at validation entry still fails at {@code
     * requireAbsent} before any connection — normal-startup strictness is unchanged.
     */
    private static void checkpointAndClearSidecars(Path db) {
        Path wal = walFileFor(db);
        Path shm = shmFileFor(db);
        FilePresence walPresence = presenceOf(wal);
        FilePresence shmPresence = presenceOf(shm);
        if (walPresence == FilePresence.ABSENT && shmPresence == FilePresence.ABSENT) {
            return;
        }
        if (walPresence == FilePresence.OTHER
                || walPresence == FilePresence.UNKNOWN
                || shmPresence == FilePresence.OTHER
                || shmPresence == FilePresence.UNKNOWN) {
            throw new IllegalStateException(
                    "purchase journal sidecar cleanup refused unknown sidecar state (wal="
                            + walPresence
                            + ", shm="
                            + shmPresence
                            + "): "
                            + db);
        }
        try (Connection conn = DriverManager.getConnection(readWriteUrl(db));
                Statement st = conn.createStatement()) {
            st.execute("PRAGMA synchronous=FULL");
            checkpointWalTruncate(conn, db);
        } catch (SQLException ex) {
            throw new IllegalStateException(
                    "purchase journal sidecar checkpoint failed: " + db, ex);
        }
        walPresence = presenceOf(wal);
        shmPresence = presenceOf(shm);
        if (walPresence == FilePresence.ABSENT && shmPresence == FilePresence.ABSENT) {
            return;
        }
        if (walPresence == FilePresence.OTHER
                || walPresence == FilePresence.UNKNOWN
                || shmPresence == FilePresence.OTHER
                || shmPresence == FilePresence.UNKNOWN) {
            throw new IllegalStateException(
                    "purchase journal sidecar cleanup refused unknown sidecar state (wal="
                            + walPresence
                            + ", shm="
                            + shmPresence
                            + "): "
                            + db);
        }
        try {
            if (walPresence == FilePresence.REGULAR_FILE) {
                if (Files.size(wal) != 0L) {
                    throw new IllegalStateException(
                            "purchase journal non-empty WAL remains after checkpoint; refusing"
                                    + " sidecar cleanup: "
                                    + wal);
                }
                Files.delete(wal);
            }
            if (shmPresence == FilePresence.REGULAR_FILE) {
                Files.delete(shm);
            }
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "purchase journal sidecar cleanup failed: " + db, ex);
        }
        if (presenceOf(wal) != FilePresence.ABSENT || presenceOf(shm) != FilePresence.ABSENT) {
            throw new IllegalStateException(
                    "purchase journal WAL sidecars remain after cleanup: " + db);
        }
    }

    /** Best-effort {@link #checkpointAndClearSidecars(Path)} on a validation-failure path. */
    private static void clearSidecarsSuppressing(Path db, RuntimeException primary) {
        try {
            checkpointAndClearSidecars(db);
        } catch (RuntimeException cleanupFailure) {
            primary.addSuppressed(cleanupFailure);
        }
    }

    private static Path absolute(Path path) {
        return Objects.requireNonNull(path, "dbFile").toAbsolutePath().normalize();
    }

    private static void ensureDriver() {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException(
                    "sqlite-jdbc driver unavailable for purchase-orders.db", ex);
        }
    }

    private static FilePresence presenceOf(Path path) {
        try {
            BasicFileAttributes attrs =
                    Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attrs.isSymbolicLink()) {
                return FilePresence.OTHER;
            }
            return attrs.isRegularFile() ? FilePresence.REGULAR_FILE : FilePresence.OTHER;
        } catch (NoSuchFileException ex) {
            return FilePresence.ABSENT;
        } catch (IOException | RuntimeException ex) {
            return FilePresence.UNKNOWN;
        }
    }

    private static void requireAllAbsent(Path db, Path marker, Path ledger, Path wal, Path shm) {
        requireAbsent(db, "purchase-orders.db");
        requireAbsent(marker, "purchase journal generation marker");
        requireAbsent(ledger, "purchase journal init consumption ledger");
        requireAbsent(wal, "purchase-orders.db-wal");
        requireAbsent(shm, "purchase-orders.db-shm");
    }

    private static void requireAbsent(Path path, String label) {
        FilePresence presence = presenceOf(path);
        if (presence != FilePresence.ABSENT) {
            throw new IllegalStateException(
                    "refusing to initialize purchase journal over existing/unknown "
                            + label
                            + " (state="
                            + presence
                            + "): "
                            + path);
        }
    }

    private static void requireRegularFile(Path path, String label) {
        FilePresence presence = presenceOf(path);
        if (presence != FilePresence.REGULAR_FILE) {
            throw new IllegalStateException(
                    "purchase journal "
                            + label
                            + " missing or not a regular file (state="
                            + presence
                            + "): "
                            + path);
        }
    }

    private static void writeMarkerDurable(Path marker, String token) {
        String readBack = writeFileCreateNewDurable(marker, token + "\n", "generation marker");
        if (!token.equals(readBack.trim())) {
            throw new IllegalStateException(
                    "purchase journal generation marker readback mismatch: " + marker);
        }
    }

    /**
     * Writes {@code content} to a brand-new file ({@code CREATE_NEW}), forces it to storage, and
     * reads it back, returning the read-back content. Any failure fails closed; a pre-existing
     * file at {@code file} is never overwritten.
     */
    private static String writeFileCreateNewDurable(Path file, String content, String label) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        try (FileChannel channel =
                FileChannel.open(
                        file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "purchase journal " + label + " write failed: " + file, ex);
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "purchase journal " + label + " readback failed: " + file, ex);
        }
    }

    private static ValidatedOpen validateExisting(Path dbFile) {
        return validateExisting(dbFile, false);
    }

    private static ValidatedOpen validateExisting(
            Path dbFile, boolean ignoreConsumedApprovalRemnant) {
        Path db = absolute(dbFile);
        ensureDriver();
        Path marker = markerFileFor(db);
        Path ledger = initConsumptionLedgerFileFor(db);
        // Filesystem tri-state first: no SQLite connection (hence no WAL recovery or file
        // creation) is opened until DB/marker/ledger are regular files and sidecars are absent.
        requireRegularFile(db, "database");
        requireRegularFile(marker, "generation marker");
        requireRegularFile(ledger, "init consumption ledger");
        requireAbsent(walFileFor(db), "purchase-orders.db-wal");
        requireAbsent(shmFileFor(db), "purchase-orders.db-shm");
        String markerToken = readMarkerToken(marker);
        ParsedConsumptionLedger ledgerFacts = parseInitConsumptionLedger(ledger);
        ValidatedOpen result;
        try {
            MetaFacts metaFacts;
            try (Connection conn = DriverManager.getConnection(readOnlyUrl(db));
                    Statement st = conn.createStatement()) {
                st.execute("PRAGMA query_only=ON");
                long userVersion = queryLong(st, "PRAGMA user_version");
                if (userVersion != SCHEMA_VERSION) {
                    throw new IllegalStateException(
                            "purchase-orders.db user_version "
                                    + userVersion
                                    + " is not the expected "
                                    + SCHEMA_VERSION
                                    + ": "
                                    + db);
                }
                String journalMode = queryString(st, "PRAGMA journal_mode");
                if (!"wal".equalsIgnoreCase(journalMode == null ? "" : journalMode.trim())) {
                    throw new IllegalStateException(
                            "purchase-orders.db journal_mode is not wal: " + db);
                }
                verifyExactSchema(st, db);
                verifyTableInfo(st, "purchase_orders", EXPECTED_PURCHASE_ORDER_COLUMNS, db);
                verifyTableInfo(st, "purchase_journal_meta", EXPECTED_META_COLUMNS, db);
                verifyIntegrity(st, db);
                metaFacts = readMetaFacts(st, db);
            } catch (SQLException ex) {
                throw new IllegalStateException(
                        "purchase-orders.db validation failed: " + db, ex);
            }
            String metaToken = metaFacts.generationToken();
            if (metaToken == null || metaToken.isBlank() || !metaToken.equals(markerToken)) {
                throw new IllegalStateException(
                        "purchase-orders.db generation token does not match its marker: " + db);
            }
            // Consumption proof: only a fully consumed init (CONSUMED + ledger + marker
            // generation + environment/purpose/nonce-hash agreement) may ever open for normal
            // use. A PENDING or mismatched half-initialised journal fails closed here,
            // purchases refused pre-send.
            if (!"CONSUMED".equals(metaFacts.approvalState())) {
                throw new IllegalStateException(
                        "purchase-orders.db init approval is not consumed (state="
                                + metaFacts.approvalState()
                                + "); journal is incomplete and stays closed: "
                                + db);
            }
            String environment = environmentFor(db);
            if (!environment.equals(metaFacts.environment())
                    || !INIT_APPROVAL_PURPOSE.equals(metaFacts.purpose())
                    || !environment.equals(ledgerFacts.environment())
                    || !INIT_APPROVAL_PURPOSE.equals(ledgerFacts.purpose())
                    || !metaToken.equals(ledgerFacts.generationToken())
                    || metaFacts.approvalNonceHash() == null
                    || !metaFacts.approvalNonceHash().equals(ledgerFacts.approvalNonceHash())) {
                throw new IllegalStateException(
                        "purchase-orders.db init consumption does not match its ledger/environment: "
                                + db);
            }
            if (!ignoreConsumedApprovalRemnant) {
                rejectConsumedApprovalRemnant(db, metaFacts.approvalNonceHash());
            }
            result =
                    new ValidatedOpen(
                            db,
                            marker,
                            metaToken,
                            metaFacts.approvalNonceHash(),
                            metaFacts.environment(),
                            metaFacts.purpose());
        } catch (RuntimeException primary) {
            // The read-only open above may have created empty -wal/-shm residue; remove only
            // that own residue (entry absence was proven before opening, so a pre-existing
            // sidecar never reaches here) without masking the validation failure.
            clearSidecarsSuppressing(db, primary);
            throw primary;
        }
        // Successful validation likewise leaves no read-only sidecar residue behind.
        checkpointAndClearSidecars(db);
        return result;
    }

    /**
     * A leftover approval file still bearing the exact nonce this journal consumed means the
     * approval-deletion step never completed (or an old approval was restored next to the DB):
     * consumption is not fully settled, so normal startup fails closed and leaves the file (and
     * every original) untouched. A fresh approval with a different nonce is <em>not</em> this
     * journal's business: it is ignored and never consumed by normal startup.
     */
    private static void rejectConsumedApprovalRemnant(Path db, String consumedNonceHash) {
        Path approval = initApprovalFileFor(db);
        java.util.Optional<ParsedApproval> remnant = tryParseInitApproval(db, approval);
        if (remnant.isPresent() && remnant.get().nonceHash().equals(consumedNonceHash)) {
            throw new IllegalStateException(
                    "purchase journal init approval bearing the consumed nonce is still present"
                            + " (approval deletion incomplete); fail closed: "
                            + approval);
        }
    }

    private static String readMarkerToken(Path marker) {
        String content;
        try {
            content = Files.readString(marker, StandardCharsets.UTF_8).trim();
        } catch (IOException ex) {
            throw new IllegalStateException(
                    "purchase journal generation marker unreadable: " + marker, ex);
        }
        if (content.isBlank()) {
            throw new IllegalStateException(
                    "purchase journal generation marker is blank: " + marker);
        }
        return content;
    }

    private static long queryLong(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            if (!rs.next()) {
                throw new IllegalStateException("missing result for " + sql);
            }
            return rs.getLong(1);
        }
    }

    private static String queryString(Statement st, String sql) throws SQLException {
        try (ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    /** One {@code sqlite_master} row read during strict schema verification. */
    private record MasterRow(String type, String name, String tableName, String sql) {}

    /** {@code PRAGMA index_list} facts for one index (origin may be unavailable on old drivers). */
    private record IndexListFact(String name, int unique, String origin, int partial) {}

    private static IllegalStateException schemaMismatch(String detail, Path db) {
        return new IllegalStateException(
                "purchase-orders.db schema mismatch (" + detail + "): " + db);
    }

    /**
     * Strict {@code sqlite_master} verification: exactly the two expected tables (with their
     * definition SQL), exactly the two named indexes plus the two constraint autoindexes (named
     * ones with matching definition SQL; all four with matching {@code index_info} columns and
     * {@code index_list} unique/origin/partial facts where the driver exposes them), and no
     * view, trigger, or any extra table/index at all. {@code PRAGMA table_info} exactness for
     * both tables is verified separately by the caller.
     */
    private static void verifyExactSchema(Statement st, Path db) throws SQLException {
        List<MasterRow> rows = new ArrayList<>();
        try (ResultSet rs =
                st.executeQuery("SELECT type, name, tbl_name, sql FROM sqlite_master")) {
            while (rs.next()) {
                rows.add(
                        new MasterRow(
                                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)));
            }
        }
        Set<String> tables = new LinkedHashSet<>();
        Set<String> views = new LinkedHashSet<>();
        Set<String> triggers = new LinkedHashSet<>();
        Set<String> indexes = new LinkedHashSet<>();
        Set<String> autoindexes = new LinkedHashSet<>();
        Map<String, String> tableSql = new HashMap<>();
        Map<String, String> indexSql = new HashMap<>();
        Map<String, String> indexTable = new HashMap<>();
        for (MasterRow row : rows) {
            if (row.type() == null || row.name() == null) {
                throw schemaMismatch("sqlite_master row without type/name", db);
            }
            switch (row.type()) {
                case "table" -> {
                    tables.add(row.name());
                    tableSql.put(row.name(), row.sql());
                }
                case "view" -> views.add(row.name());
                case "trigger" -> triggers.add(row.name());
                case "index" -> {
                    indexTable.put(row.name(), row.tableName());
                    indexSql.put(row.name(), row.sql());
                    if (EXPECTED_AUTOINDEXES.contains(row.name())) {
                        autoindexes.add(row.name());
                    } else {
                        indexes.add(row.name());
                    }
                }
                default -> throw schemaMismatch("unexpected sqlite_master type " + row.type(), db);
            }
        }
        if (!EXPECTED_TABLES.equals(tables)) {
            throw schemaMismatch(
                    "table set mismatch (expected " + EXPECTED_TABLES + ", found " + tables + ")",
                    db);
        }
        if (!views.isEmpty()) {
            throw schemaMismatch("unexpected view(s) " + views, db);
        }
        if (!triggers.isEmpty()) {
            throw schemaMismatch("unexpected trigger(s) " + triggers, db);
        }
        if (!EXPECTED_INDEXES.equals(indexes)) {
            throw schemaMismatch(
                    "named index set mismatch (expected "
                            + EXPECTED_INDEXES
                            + ", found "
                            + indexes
                            + ")",
                    db);
        }
        if (!EXPECTED_AUTOINDEXES.equals(autoindexes)) {
            throw schemaMismatch(
                    "autoindex set mismatch (expected "
                            + EXPECTED_AUTOINDEXES
                            + ", found "
                            + autoindexes
                            + ")",
                    db);
        }
        for (Map.Entry<String, String> expected : EXPECTED_TABLE_SQL.entrySet()) {
            String actual = tableSql.get(expected.getKey());
            if (actual == null || !normalizeSql(actual).equals(normalizeSql(expected.getValue()))) {
                throw schemaMismatch("table definition mismatch on " + expected.getKey(), db);
            }
        }
        Map<String, List<ExpectedIndexColumn>> actualIndexColumns = new HashMap<>();
        for (String index : EXPECTED_INDEXES) {
            if (!"purchase_orders".equals(indexTable.get(index))) {
                throw schemaMismatch("index " + index + " is not on purchase_orders", db);
            }
            String actualSql = indexSql.get(index);
            String expectedSql = EXPECTED_INDEX_SQL.get(index);
            if (actualSql == null
                    || expectedSql == null
                    || !normalizeSql(actualSql).equals(normalizeSql(expectedSql))) {
                throw schemaMismatch("index definition mismatch on " + index, db);
            }
            List<ExpectedIndexColumn> actualColumns = readIndexInfo(st, index, db);
            if (!EXPECTED_INDEX_COLUMNS.get(index).equals(actualColumns)) {
                throw schemaMismatch(
                        "index_info mismatch on "
                                + index
                                + " (expected "
                                + EXPECTED_INDEX_COLUMNS.get(index)
                                + ", found "
                                + actualColumns
                                + ")",
                        db);
            }
            actualIndexColumns.put(index, actualColumns);
        }
        Set<Set<String>> actualAutoindexColumnSets = new LinkedHashSet<>();
        for (String index : EXPECTED_AUTOINDEXES) {
            if (!"purchase_orders".equals(indexTable.get(index))) {
                throw schemaMismatch("autoindex " + index + " is not on purchase_orders", db);
            }
            if (indexSql.get(index) != null) {
                throw schemaMismatch("autoindex " + index + " unexpectedly carries SQL", db);
            }
            List<ExpectedIndexColumn> actualColumns = readIndexInfo(st, index, db);
            Set<String> columnNames = new LinkedHashSet<>();
            for (ExpectedIndexColumn column : actualColumns) {
                columnNames.add(column.name());
            }
            actualAutoindexColumnSets.add(columnNames);
            actualIndexColumns.put(index, actualColumns);
        }
        if (!EXPECTED_AUTOINDEX_COLUMN_SETS.equals(actualAutoindexColumnSets)) {
            throw schemaMismatch(
                    "autoindex column sets mismatch (expected "
                            + EXPECTED_AUTOINDEX_COLUMN_SETS
                            + ", found "
                            + actualAutoindexColumnSets
                            + ")",
                    db);
        }
        verifyIndexListFacts(st, db, actualIndexColumns);
        // No index may exist on the meta table (its exact index_list must be empty).
        if (!readIndexListFacts(st, "purchase_journal_meta", db).isEmpty()) {
            throw schemaMismatch("unexpected index on purchase_journal_meta", db);
        }
    }

    private static List<ExpectedIndexColumn> readIndexInfo(Statement st, String index, Path db)
            throws SQLException {
        // Index names here are the fixed expected constants above, never caller input.
        List<ExpectedIndexColumn> columns = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("PRAGMA index_info(" + index + ")")) {
            int position = 0;
            while (rs.next()) {
                int seqno = rs.getInt(1);
                int cid = rs.getInt(2);
                String name = rs.getString(3);
                if (seqno != position || name == null) {
                    throw schemaMismatch("index_info mismatch on " + index, db);
                }
                columns.add(new ExpectedIndexColumn(name, cid));
                position++;
            }
        }
        return columns;
    }

    private static void verifyIndexListFacts(
            Statement st, Path db, Map<String, List<ExpectedIndexColumn>> indexColumnsByName)
            throws SQLException {
        List<IndexListFact> facts = readIndexListFacts(st, "purchase_orders", db);
        Map<String, IndexListFact> byName = new HashMap<>();
        for (IndexListFact fact : facts) {
            byName.put(fact.name(), fact);
        }
        Set<String> expectedNames = new LinkedHashSet<>();
        expectedNames.addAll(EXPECTED_INDEXES);
        expectedNames.addAll(EXPECTED_AUTOINDEXES);
        if (!expectedNames.equals(byName.keySet())) {
            throw schemaMismatch(
                    "index_list set mismatch on purchase_orders (expected "
                            + expectedNames
                            + ", found "
                            + byName.keySet()
                            + ")",
                    db);
        }
        for (Map.Entry<String, IndexListFact> entry : byName.entrySet()) {
            String index = entry.getKey();
            IndexListFact fact = entry.getValue();
            if (fact.partial() != 0) {
                throw schemaMismatch("partial index " + index, db);
            }
            List<ExpectedIndexColumn> columns = indexColumnsByName.get(index);
            List<String> columnNames =
                    columns == null
                            ? List.of()
                            : columns.stream().map(ExpectedIndexColumn::name).toList();
            if (EXPECTED_INDEXES.contains(index)) {
                if (fact.unique() != 0 || (fact.origin() != null && !"c".equals(fact.origin()))) {
                    throw schemaMismatch(
                            "index_list mismatch on named index " + index + " " + fact, db);
                }
            } else if (columnNames.equals(List.of("order_id"))) {
                if (fact.unique() != 1
                        || (fact.origin() != null && !"pk".equals(fact.origin()))) {
                    throw schemaMismatch("index_list mismatch on PK autoindex " + index, db);
                }
            } else if (columnNames.equals(List.of("charge_key"))) {
                if (fact.unique() != 1
                        || (fact.origin() != null && !"u".equals(fact.origin()))) {
                    throw schemaMismatch("index_list mismatch on UNIQUE autoindex " + index, db);
                }
            } else {
                throw schemaMismatch("unexpected autoindex columns on " + index, db);
            }
        }
    }

    private static List<IndexListFact> readIndexListFacts(Statement st, String table, Path db)
            throws SQLException {
        List<IndexListFact> facts = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("PRAGMA index_list(" + table + ")")) {
            boolean hasOrigin = false;
            boolean hasPartial = false;
            java.sql.ResultSetMetaData meta = rs.getMetaData();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                String label = meta.getColumnLabel(i);
                if ("origin".equalsIgnoreCase(label)) {
                    hasOrigin = true;
                } else if ("partial".equalsIgnoreCase(label)) {
                    hasPartial = true;
                }
            }
            while (rs.next()) {
                int unique = rs.getInt("unique");
                String origin = hasOrigin ? rs.getString("origin") : null;
                int partial = hasPartial ? rs.getInt("partial") : 0;
                facts.add(new IndexListFact(rs.getString("name"), unique, origin, partial));
            }
        } catch (SQLException ex) {
            // index_list is a second source for named/autoindex facts already proven via
            // sqlite_master SQL + index_info; an unavailable/old-driver index_list must not be
            // silently treated as proof, so surface it as a schema failure for this table only
            // when the pragma itself cannot run. (Modern sqlite-jdbc always provides it.)
            throw schemaMismatch("index_list unavailable on " + table + ": " + ex.getMessage(), db);
        }
        return facts;
    }

    private static String normalizeSql(String sql) {
        if (sql == null) {
            return "";
        }
        String normalized = sql.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        normalized = normalized.replaceAll("\\s*;\\s*$", "");
        normalized = normalized.replaceAll("\\s*\\(\\s*", "(");
        normalized = normalized.replaceAll("\\s*\\)", ")");
        normalized = normalized.replaceAll("\\s*,\\s*", ",");
        return normalized;
    }

    private static void verifyTableInfo(
            Statement st, String table, List<ExpectedColumn> expected, Path db)
            throws SQLException {
        int position = 0;
        try (ResultSet rs = st.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (position >= expected.size()) {
                    throw new IllegalStateException(
                            "purchase-orders.db schema mismatch on table "
                                    + table
                                    + " (extra column at "
                                    + position
                                    + "): "
                                    + db);
                }
                ExpectedColumn want = expected.get(position);
                int cid = rs.getInt(1);
                String name = rs.getString(2);
                String type = rs.getString(3);
                int notNull = rs.getInt(4);
                String defaultValue = rs.getString(5);
                int pk = rs.getInt(6);
                boolean matches =
                        cid == position
                                && want.name().equals(name)
                                && want.type().equalsIgnoreCase(type == null ? "" : type.trim())
                                && want.notNull() == notNull
                                && Objects.equals(want.defaultValue(), defaultValue)
                                && want.pk() == pk;
                if (!matches) {
                    throw new IllegalStateException(
                            "purchase-orders.db schema mismatch on table "
                                    + table
                                    + " column "
                                    + position
                                    + " (expected "
                                    + want.name()
                                    + "/"
                                    + want.type()
                                    + ", found "
                                    + name
                                    + "/"
                                    + type
                                    + "): "
                                    + db);
                }
                position++;
            }
        }
        if (position != expected.size()) {
            throw new IllegalStateException(
                    "purchase-orders.db schema mismatch on table "
                            + table
                            + " (expected "
                            + expected.size()
                            + " columns, found "
                            + position
                            + "): "
                            + db);
        }
    }

    private static void verifyIntegrity(Statement st, Path db) throws SQLException {
        boolean anyRow = false;
        try (ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            while (rs.next()) {
                anyRow = true;
                String row = rs.getString(1);
                if (!"ok".equalsIgnoreCase(row == null ? "" : row.trim())) {
                    throw new IllegalStateException(
                            "purchase-orders.db integrity check failed (row: "
                                    + row
                                    + "): "
                                    + db);
                }
            }
        }
        if (!anyRow) {
            throw new IllegalStateException(
                    "purchase-orders.db integrity check returned no rows: " + db);
        }
    }

    private static MetaFacts readMetaFacts(Statement st, Path db) throws SQLException {
        int rows = 0;
        MetaFacts facts = null;
        try (ResultSet rs =
                st.executeQuery(
                        "SELECT id, generation_token, approval_state, approval_nonce_hash,"
                                + " environment, purpose FROM purchase_journal_meta")) {
            while (rs.next()) {
                rows++;
                if (rs.getInt(1) != 1) {
                    throw new IllegalStateException(
                            "purchase-orders.db meta row id is not 1: " + db);
                }
                facts =
                        new MetaFacts(
                                rs.getString(2),
                                rs.getString(3),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getString(6));
            }
        }
        if (rows != 1) {
            throw new IllegalStateException(
                    "purchase-orders.db meta must hold exactly one generation row, found "
                            + rows
                            + ": "
                            + db);
        }
        return facts;
    }

    private static String createUrl(Path db) {
        return "jdbc:sqlite:" + db;
    }

    private static String readOnlyUrl(Path db) {
        return "jdbc:sqlite:" + db.toUri() + "?mode=ro";
    }

    private static String readWriteUrl(Path db) {
        return "jdbc:sqlite:" + db.toUri() + "?mode=rw";
    }

    @Override
    public void close() {
        synchronized (lock) {
            closed = true;
        }
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    public Path dbFile() {
        return dbFile;
    }

    /** Generation marker file paired with {@link #dbFile()} (validated at open). */
    public Path markerFile() {
        return markerFile;
    }

    /** Generation token proven identical between the DB meta table and the marker at open. */
    public String generationToken() {
        return generationToken;
    }

    /** Init-consumption ledger file paired with {@link #dbFile()} (validated at open). */
    public Path initConsumptionLedgerFile() {
        return consumptionLedgerFile;
    }

    /** SHA-256 hash of the one-time init-approval nonce this journal consumed. */
    public String approvalNonceHash() {
        return approvalNonceHash;
    }

    /** Canonical environment (normalised absolute DB path) bound at initialization. */
    public String journalEnvironment() {
        return journalEnvironment;
    }

    /** Work run on the single connection/transaction of one journal operation. */
    @FunctionalInterface
    private interface SqlOperation<T> {
        T run(Connection conn) throws SQLException;
    }

    /**
     * Runs one read ({@code BEGIN}) or write ({@code BEGIN IMMEDIATE}) operation on a fresh
     * {@code mode=rw} connection, proving the generation inside that same transaction: the
     * marker/ledger files are checked before opening and after commit, and {@code
     * purchase_journal_meta} is compared with the startup-determined token (and consumed state)
     * before the work and again before COMMIT. Any missing/mismatched/other-generation evidence
     * proven <em>before</em> COMMIT (including a swapped DB file, deleted DB, or marker
     * symlink/mismatch) throws plain {@link IllegalStateException} and rolls back, so the
     * originals and order state are unchanged. A failure at or after COMMIT (the COMMIT statement
     * itself, or the post-commit marker/ledger check) instead throws {@link
     * JournalCommitUnknownException} with {@code committed=true}: the change may already stand and
     * callers must hold the order for reconciliation, never treating it as unchanged. Callers
     * must already hold {@code lock} and have called {@link #requireOpen()}.
     */
    private <T> T inTransaction(boolean write, SqlOperation<T> operation, String failureMessage) {
        verifyMarkerTokenMatches();
        Connection conn;
        try {
            conn = open();
        } catch (SQLException ex) {
            throw new IllegalStateException(failureMessage, ex);
        }
        boolean begun = false;
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute(write ? "BEGIN IMMEDIATE" : "BEGIN");
                begun = true;
            }
            verifyGenerationOnConnection(conn);
            T result = operation.run(conn);
            verifyGenerationOnConnection(conn);
            try (Statement st = conn.createStatement()) {
                Runnable beforeCommitHook = beforeCommitHookForTest;
                if (beforeCommitHook != null) {
                    try {
                        beforeCommitHook.run();
                    } catch (RuntimeException hookEx) {
                        // Simulated ambiguous COMMIT failure: the transaction is still open here,
                        // so closing the connection rolls it back (the change never lands) — yet
                        // the caller cannot prove that, which is exactly the commit-unknown state.
                        committed = true;
                        throw new JournalCommitUnknownException(
                                failureMessage + " (COMMIT outcome unknown; change may be committed)",
                                hookEx);
                    }
                }
                st.execute("COMMIT");
                begun = false;
                committed = true;
            } catch (SQLException ex) {
                // An ambiguous COMMIT failure may already have committed: never roll back by
                // guess and never report "unchanged" — surface the committed-unknown outcome.
                committed = true;
                throw new JournalCommitUnknownException(
                        failureMessage + " (COMMIT outcome unknown; change may be committed)", ex);
            }
            Runnable afterCommitHook = afterCommitHookForTest;
            if (afterCommitHook != null) {
                try {
                    afterCommitHook.run();
                } catch (RuntimeException ex) {
                    throw new JournalCommitUnknownException(
                            failureMessage
                                    + " (post-commit check failed; change may be committed)",
                            ex);
                }
            }
            // Marker/ledger after-operation check: evidence swapped/tampered during the operation
            // is reported fail-closed, but the generation-checked commit already stands on the
            // proven DB — hence JournalCommitUnknownException (committed=true), never a rollback
            // and never an "unchanged" report. Callers hold the order pending on it.
            try {
                verifyMarkerTokenMatches();
            } catch (RuntimeException ex) {
                throw new JournalCommitUnknownException(
                        failureMessage + " (post-commit check failed; change may be committed)", ex);
            }
            return result;
        } catch (SQLException ex) {
            if (begun && !committed) {
                rollbackQuietly(conn);
            }
            throw new IllegalStateException(failureMessage, ex);
        } catch (RuntimeException ex) {
            if (begun && !committed) {
                rollbackQuietly(conn);
            }
            throw ex;
        } finally {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // Closing rolls back any still-open transaction; the result above stands.
            }
        }
    }

    private static void rollbackQuietly(Connection conn) {
        try (Statement st = conn.createStatement()) {
            st.execute("ROLLBACK");
        } catch (SQLException | RuntimeException ignored) {
            // The original failure is the result; closing the connection rolls back regardless.
        }
    }

    /**
     * Marker/ledger (and DB file) proof for one operation boundary: regular files whose token /
     * consumption facts still match the startup-determined ones.
     */
    private void verifyMarkerTokenMatches() {
        requireRegularFile(dbFile, "database");
        requireRegularFile(markerFile, "generation marker");
        requireRegularFile(consumptionLedgerFile, "init consumption ledger");
        String markerToken = readMarkerToken(markerFile);
        if (!generationToken.equals(markerToken)) {
            throw new IllegalStateException(
                    "purchase journal generation token does not match its marker (operation"
                            + " refused): "
                            + dbFile);
        }
        ParsedConsumptionLedger ledgerFacts = parseInitConsumptionLedger(consumptionLedgerFile);
        if (!journalEnvironment.equals(ledgerFacts.environment())
                || !initApprovalPurpose.equals(ledgerFacts.purpose())
                || !generationToken.equals(ledgerFacts.generationToken())
                || !approvalNonceHash.equals(ledgerFacts.approvalNonceHash())) {
            throw new IllegalStateException(
                    "purchase journal init consumption ledger does not match the startup journal"
                            + " (operation refused): "
                            + dbFile);
        }
    }

    /** In-transaction DB meta generation + consumed-state proof on the operation's connection. */
    private void verifyGenerationOnConnection(Connection conn) throws SQLException {
        MetaFacts facts;
        try (Statement st = conn.createStatement()) {
            facts = readMetaFacts(st, dbFile);
        }
        if (facts.generationToken() == null
                || facts.generationToken().isBlank()
                || !generationToken.equals(facts.generationToken())
                || !"CONSUMED".equals(facts.approvalState())
                || !approvalNonceHash.equals(facts.approvalNonceHash())
                || !journalEnvironment.equals(facts.environment())
                || !initApprovalPurpose.equals(facts.purpose())) {
            throw new IllegalStateException(
                    "purchase journal DB generation/consumption does not match the startup journal"
                            + " (operation refused): "
                            + dbFile);
        }
    }

    private static Optional<OrderRecord> findByIdOnConnection(Connection conn, String orderId)
            throws SQLException {
        if (orderId == null) {
            return Optional.empty();
        }
        try (PreparedStatement ps =
                conn.prepareStatement("SELECT * FROM purchase_orders WHERE order_id=?")) {
            ps.setString(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapOrder(rs)) : Optional.empty();
            }
        }
    }

    /**
     * Durably creates a {@code PREPARED} order and reads it back. Idempotent for the same order:
     * re-creating an identical order (same ids/keys/player/kind/target/price) returns the stored
     * row instead of duplicating or erroring; a conflicting reuse fails closed.
     */
    public OrderRecord createPrepared(OrderRecord record) {
        Objects.requireNonNull(record, "record");
        validateNewRecord(record);
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        """
                                        INSERT OR IGNORE INTO purchase_orders(order_id,player_uuid,kind,
                                          target_info,price_minor,charge_key,refund_key,refund_price_minor,
                                          state,reason,created_at_ms,updated_at_ms,delivered_at_ms,
                                          consumed_materials_snapshot,material_return_state,
                                          coin_refund_confirmed_at_ms,coin_refund_confirmation_key)
                                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                                        """)) {
                            ps.setString(1, record.orderId());
                            ps.setString(2, record.playerUuid());
                            ps.setString(3, record.kind());
                            ps.setString(4, record.targetInfo() == null ? "" : record.targetInfo());
                            ps.setLong(5, record.priceMinor());
                            ps.setString(6, record.chargeKey());
                            ps.setString(7, record.refundKey());
                            bindNullableLong(ps, 8, record.refundPriceMinorOrNull());
                            ps.setString(9, State.PREPARED.name());
                            ps.setString(10, record.reason() == null ? "" : record.reason());
                            ps.setLong(11, record.createdAtMs());
                            ps.setLong(12, record.updatedAtMs());
                            bindNullableLong(ps, 13, record.deliveredAtMsOrNull());
                            ps.setString(
                                    14,
                                    record.consumedMaterialsSnapshot() == null
                                            ? ""
                                            : record.consumedMaterialsSnapshot());
                            ps.setString(
                                    15,
                                    (record.materialReturnState() == null
                                                    ? MaterialReturnState.NONE
                                                    : record.materialReturnState())
                                            .name());
                            bindNullableLong(ps, 16, record.coinRefundConfirmedAtMsOrNull());
                            ps.setString(
                                    17,
                                    record.coinRefundConfirmationKey() == null
                                            ? ""
                                            : record.coinRefundConfirmationKey());
                            ps.executeUpdate();
                        }
                        OrderRecord stored =
                                findByIdOnConnection(conn, record.orderId())
                                        .orElseThrow(
                                                () ->
                                                        new IllegalStateException(
                                                                "purchase order insert not readable order="
                                                                        + record.orderId()));
                        if (!samePreparedIdentity(stored, record)) {
                            throw new IllegalStateException(
                                    "conflicting purchase order reuse order=" + record.orderId());
                        }
                        return stored;
                    },
                    "purchase order insert failed order=" + record.orderId());
        }
    }

    /**
     * Identity comparison shared by {@link #createPrepared(OrderRecord)} conflict detection and
     * {@link #ensurePrepared(OrderRecord)} read-back verification: ids/keys/player/kind/target/
     * price plus the consumed-material snapshot and its return obligation must all match the
     * desired record (null target/snapshot/state normalise to their stored defaults).
     */
    private static boolean samePreparedIdentity(OrderRecord stored, OrderRecord desired) {
        String desiredTarget = desired.targetInfo() == null ? "" : desired.targetInfo();
        String desiredSnapshot =
                desired.consumedMaterialsSnapshot() == null ? "" : desired.consumedMaterialsSnapshot();
        MaterialReturnState desiredReturnState =
                desired.materialReturnState() == null
                        ? MaterialReturnState.NONE
                        : desired.materialReturnState();
        return stored.orderId().equals(desired.orderId())
                && stored.playerUuid().equals(desired.playerUuid())
                && stored.kind().equals(desired.kind())
                && stored.targetInfo().equals(desiredTarget)
                && stored.priceMinor() == desired.priceMinor()
                && stored.chargeKey().equals(desired.chargeKey())
                && stored.refundKey().equals(desired.refundKey())
                && stored.consumedMaterialsSnapshot().equals(desiredSnapshot)
                && stored.materialReturnState() == desiredReturnState;
    }

    /**
     * Durably ensures the {@code PREPARED} row for {@code record} and reads it back, resolving
     * ambiguous COMMIT outcomes against the <em>same</em> record (same order id, charge key,
     * material snapshot, and return obligation): each attempt first tries the idempotent
     * {@link #createPrepared(OrderRecord)}; on a {@link JournalCommitUnknownException} the row is
     * read back by order id and by charge key — a matching existing row is returned as-is (the
     * COMMIT had landed; nothing is re-inserted), while an absent row is re-inserted with the
     * identical record ({@code createPrepared} itself is idempotent, so a raced landing returns
     * the stored row instead of duplicating). At most {@link #ENSURE_PREPARED_MAX_ATTEMPTS}
     * attempts are made; success is reported only once the row is durably confirmed present.
     *
     * <p>A failure proven <em>before</em> any commit-unknown (a plain rolled-back {@link
     * IllegalStateException} from the first attempt) propagates unchanged, preserving the
     * provably-nothing-recorded meaning. Once a commit-unknown has been seen, no later failure
     * downgrades the outcome: if the row still cannot be confirmed after the bounded attempts
     * (or a conflicting row occupies the order id/charge key), a {@link
     * JournalCommitUnknownException} is thrown so callers hold the order — and any consumed
     * materials — for reconciliation instead of returning, re-sending, or re-granting by guess.
     */
    public OrderRecord ensurePrepared(OrderRecord record) {
        Objects.requireNonNull(record, "record");
        validateNewRecord(record);
        JournalCommitUnknownException lastUnknown = null;
        for (int attempt = 0; attempt < ENSURE_PREPARED_MAX_ATTEMPTS; attempt++) {
            try {
                return createPrepared(record);
            } catch (JournalCommitUnknownException ex) {
                lastUnknown = ex;
            } catch (RuntimeException ex) {
                if (lastUnknown == null) {
                    // Proven pre-commit failure on the first attempt: originals unchanged.
                    throw ex;
                }
                // After a commit-unknown, a later plain failure must never downgrade the
                // outcome to a provably-pre-send release: stay in the held/unknown state and
                // let the bounded read-back below decide.
                lastUnknown =
                        new JournalCommitUnknownException(
                                "purchase order insert failed order=" + record.orderId()
                                        + " (COMMIT outcome unknown; change may be committed)",
                                ex);
            }
            // Commit outcome unknown: read the row back on fresh connections before deciding.
            // A matching row proves the COMMIT landed (return it untouched); an absent row is
            // retried with the identical record by the next loop iteration.
            OrderRecord found = null;
            boolean conflict = false;
            try {
                Optional<OrderRecord> byId = findById(record.orderId());
                if (byId.isPresent()) {
                    if (samePreparedIdentity(byId.get(), record)) {
                        found = byId.get();
                    } else {
                        conflict = true;
                    }
                }
            } catch (JournalCommitUnknownException ex) {
                lastUnknown = ex;
            } catch (RuntimeException ex) {
                lastUnknown =
                        new JournalCommitUnknownException(
                                "purchase order read-back failed order=" + record.orderId()
                                        + " (COMMIT outcome unknown; change may be committed)",
                                ex);
            }
            if (found == null && !conflict) {
                try {
                    Optional<OrderRecord> byChargeKey = findByChargeKey(record.chargeKey());
                    if (byChargeKey.isPresent()) {
                        if (samePreparedIdentity(byChargeKey.get(), record)) {
                            found = byChargeKey.get();
                        } else {
                            conflict = true;
                        }
                    }
                } catch (JournalCommitUnknownException ex) {
                    lastUnknown = ex;
                } catch (RuntimeException ex) {
                    lastUnknown =
                            new JournalCommitUnknownException(
                                    "purchase order read-back by charge key failed order="
                                            + record.orderId()
                                            + " (COMMIT outcome unknown; change may be committed)",
                                    ex);
                }
            }
            if (found != null) {
                return found;
            }
            if (conflict) {
                throw new JournalCommitUnknownException(
                        "conflicting purchase order reuse order=" + record.orderId()
                                + " (COMMIT outcome unknown; held for reconciliation)",
                        lastUnknown);
            }
            // Readable absence: the next attempt re-inserts the identical record idempotently.
        }
        throw lastUnknown != null
                ? lastUnknown
                : new JournalCommitUnknownException(
                        "purchase order insert unconfirmed order=" + record.orderId(), null);
    }

    public Optional<OrderRecord> findById(String orderId) {
        synchronized (lock) {
            requireOpen();
            if (orderId == null) {
                return Optional.empty();
            }
            return inTransaction(
                    false,
                    conn -> findByIdOnConnection(conn, orderId),
                    "purchase order lookup failed order=" + orderId);
        }
    }

    public Optional<OrderRecord> findByChargeKey(String chargeKey) {
        synchronized (lock) {
            requireOpen();
            if (chargeKey == null) {
                return Optional.empty();
            }
            return inTransaction(
                    false,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "SELECT * FROM purchase_orders WHERE charge_key=?")) {
                            ps.setString(1, chargeKey);
                            try (ResultSet rs = ps.executeQuery()) {
                                return rs.next() ? Optional.of(mapOrder(rs)) : Optional.empty();
                            }
                        }
                    },
                    "purchase order lookup by charge key failed");
        }
    }

    /** Generic guarded transition; see {@link #isAllowedTransition(State, State)}. */
    public boolean transition(String orderId, State newState, String reason, long updatedAtMs) {
        return transitionInternal(orderId, newState, null, null, false, reason, updatedAtMs);
    }

    public boolean markChargeConfirmed(String orderId, String reason, long updatedAtMs) {
        return transition(orderId, State.CHARGE_CONFIRMED, reason, updatedAtMs);
    }

    /**
     * Durably records that delivery already happened while the order stays non-terminal
     * {@code CHARGE_CONFIRMED}: sets {@code delivered_at_ms} (and {@code reason}/
     * {@code updated_at_ms}) without any state transition, so the order remains in {@link
     * #listPending()} and keeps blocking re-acceptance, yet is distinguishable from an
     * undelivered confirmed charge. Only a {@code CHARGE_CONFIRMED} row without a delivery
     * stamp can be stamped; terminal (and {@code PREPARED}/{@code REFUND_PENDING}) rows are
     * never modified. Idempotent: a retry on an already-stamped row succeeds and preserves the
     * first delivery stamp. Never auto-completes, re-delivers, or refunds.
     */
    public boolean markDeliveredPending(String orderId, String reason, long deliveredAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET delivered_at_ms=?, reason=?,"
                                                + " updated_at_ms=? WHERE order_id=?"
                                                + " AND state='CHARGE_CONFIRMED'"
                                                + " AND delivered_at_ms IS NULL")) {
                            ps.setLong(1, deliveredAtMs);
                            ps.setString(2, reason == null ? "" : reason);
                            ps.setLong(3, deliveredAtMs);
                            ps.setString(4, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && current.get().state() == State.CHARGE_CONFIRMED
                                && current.get().deliveredAtMsOrNull() != null;
                    },
                    "purchase order delivered-pending record failed order=" + orderId);
        }
    }

    /**
     * Durably moves a planned barter order from {@code NOT_ACQUIRED} to {@code
     * ACQUISITION_PENDING} (removal is about to run). New barter orders are normally created
     * directly in {@code ACQUISITION_PENDING}; this covers a {@code NOT_ACQUIRED}-created row.
     * Idempotent while pending; never touches acquired/unknown/terminal rows.
     */
    public boolean markAcquisitionPending(String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET"
                                                + " material_return_state='ACQUISITION_PENDING',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND consumed_materials_snapshot<>''"
                                                + " AND material_return_state='NOT_ACQUIRED'")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent() && current.get().isMaterialAcquisitionPending();
                    },
                    "purchase order acquisition-pending record failed order=" + orderId);
        }
    }

    /**
     * Durably records that inventory removal was <em>explicitly proven</em> to have consumed
     * nothing (the removal call returned empty without mutating): {@code ACQUISITION_PENDING}
     * -&gt; {@code NOT_ACQUIRED}. This is the only safe-exit proof, and only the caller that
     * observed that explicit empty result may invoke it — a restart/interruption never calls it,
     * so a restored {@code ACQUISITION_PENDING}/{@code ACQUISITION_UNKNOWN} order is never
     * downgraded to not-acquired by guess. Idempotent once recorded.
     */
    public boolean confirmNotAcquired(String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET material_return_state='NOT_ACQUIRED',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND consumed_materials_snapshot<>''"
                                                + " AND material_return_state='ACQUISITION_PENDING'")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent() && current.get().isMaterialNotAcquired();
                    },
                    "purchase order not-acquired record failed order=" + orderId);
        }
    }

    /**
     * Durably records an unproven removal outcome ({@code ACQUISITION_PENDING} -&gt; {@code
     * ACQUISITION_UNKNOWN}): removal threw, may have partially consumed, or the
     * actual-consumed record could not be confirmed. The planned snapshot is retained, the order
     * stays pending/blocking, and no billing, return, or terminal record may proceed until
     * reconciliation on this same order resolves it. Idempotent once recorded (an already-{@code
     * ACQUISITION_UNKNOWN} non-terminal row returns {@code true} without a rewrite).
     *
     * <p>State guard: only non-terminal rows ({@code PREPARED}/{@code CHARGE_CONFIRMED}/{@code
     * REFUND_PENDING}) in {@code ACQUISITION_PENDING}/{@code ACQUISITION_UNKNOWN} may be marked;
     * every other material state is refused. In particular {@code NOT_ACQUIRED} — the affirmative
     * proof that an explicitly empty removal consumed nothing — is <em>never</em> downgraded to
     * {@code ACQUISITION_UNKNOWN}, terminal or not: if the terminal {@code REJECTED} record then
     * fails to commit, the row stays non-terminal {@code NOT_ACQUIRED} (still blocking, proof
     * intact) awaiting a {@code REJECTED} retry/reconciliation, instead of losing the
     * not-acquired proof to an unknown rewrite. Likewise a terminal row — e.g. {@code REJECTED}
     * after that proven empty removal — is never rewritten; the call returns {@code false} and
     * leaves the row (state, material state, reason, snapshot) untouched.
     */
    public boolean markAcquisitionUnknown(String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET"
                                                + " material_return_state='ACQUISITION_UNKNOWN',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND consumed_materials_snapshot<>''"
                                                + " AND state IN (" + PENDING_STATES_SQL + ")"
                                                + " AND material_return_state='ACQUISITION_PENDING'")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && current.get().isMaterialAcquisitionUnknown()
                                && !current.get().isTerminal();
                    },
                    "purchase order acquisition-unknown record failed order=" + orderId);
        }
    }

    /**
     * Durably records the <em>actual</em> consumed materials after a proven removal: replaces
     * the planned snapshot with {@code actualSnapshot} and moves {@code ACQUISITION_PENDING}
     * (or a reconciled {@code ACQUISITION_UNKNOWN}) to {@code ACQUIRED_PENDING_RETURN}. Callers
     * must commit this before sending any charge; a failure leaves acquisition unresolved and
     * the order held with nothing sent and nothing auto-returned. Idempotent for the identical
     * actual snapshot once acquired.
     */
    public boolean markAcquiredPendingReturn(
            String orderId, String actualSnapshot, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        if (actualSnapshot == null || actualSnapshot.isBlank()) {
            throw new IllegalArgumentException(
                    "actual consumed-material snapshot must not be blank: " + orderId);
        }
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET consumed_materials_snapshot=?,"
                                                + " material_return_state='ACQUIRED_PENDING_RETURN',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND material_return_state IN"
                                                + " ('ACQUISITION_PENDING','ACQUISITION_UNKNOWN')")) {
                            ps.setString(1, actualSnapshot);
                            ps.setString(2, reason == null ? "" : reason);
                            ps.setLong(3, updatedAtMs);
                            ps.setString(4, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && current.get().hasMaterialReturnObligation()
                                && actualSnapshot.equals(
                                        current.get().consumedMaterialsSnapshot());
                    },
                    "purchase order acquired-pending-return record failed order=" + orderId);
        }
    }

    /**
     * Durably (re-)asserts the barter material-return obligation {@code ACQUIRED_PENDING_RETURN}
     * for an order carrying an actual consumed-material snapshot, recording the unconfirmed-hold
     * step explicitly (reason/timestamp; production passes the fixed {@code
     * material_return_unconfirmed}) so a restart restores the same non-terminal order still
     * blocking re-acceptance, with the <em>full</em> snapshot retained unchanged for
     * reconciliation. There is deliberately no remainder-narrowing writer and no
     * return-confirmation writer any more (受付318939f2): a partial or exception-interrupted
     * physical grant can never prove which part (if any) durably landed in the owner's
     * inventory, so no unconfirmed range is ever excluded from the retained snapshot.
     * Idempotent while the obligation is pending; never modifies terminal rows or
     * confirmed/delivered obligations, and never asserts an obligation for a merely planned
     * ({@code ACQUISITION_PENDING}) snapshot. No guessed re-grant, no automatic re-return on
     * restart, and no terminal transition (see the guard in {@code transitionInternal}).
     */
    public boolean beginMaterialReturn(String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET"
                                                + " material_return_state='ACQUIRED_PENDING_RETURN',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND consumed_materials_snapshot<>''"
                                                + " AND material_return_state IN"
                                                + " ('ACQUIRED_PENDING_RETURN','PENDING_RETURN')")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent() && current.get().hasMaterialReturnObligation();
                    },
                    "purchase order material-return begin failed order=" + orderId);
        }
    }

    /**
     * Durably records that the pre-consumed barter materials were delivered as payment
     * ({@code ACQUIRED_PENDING_RETURN} -&gt; {@code CONSUMED_DELIVERED}): no return is owed any
     * more, so the guarded {@code COMPLETED} terminal transition may proceed. Idempotent once
     * recorded.
     */
    public boolean markMaterialsDelivered(String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET material_return_state='CONSUMED_DELIVERED',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND consumed_materials_snapshot<>''"
                                                + " AND material_return_state IN"
                                                + " ('ACQUIRED_PENDING_RETURN','PENDING_RETURN')")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && current.get().materialReturnState()
                                        == MaterialReturnState.CONSUMED_DELIVERED;
                    },
                    "purchase order materials-delivered record failed order=" + orderId);
        }
    }

    public boolean markCompleted(String orderId, String reason, long updatedAtMs) {
        return transition(orderId, State.COMPLETED, reason, updatedAtMs);
    }

    public boolean markRefunded(String orderId, String reason, long updatedAtMs) {
        return transition(orderId, State.REFUNDED, reason, updatedAtMs);
    }

    public boolean markRejected(String orderId, String reason, long updatedAtMs) {
        return transition(orderId, State.REJECTED, reason, updatedAtMs);
    }

    /**
     * Moves an order to {@code REFUND_PENDING}, binding it to the fixed refund key derived from
     * the original charge key and the amount being refunded, before any refund posting is sent.
     *
     * <p>The refund obligation is locked on first entry: {@code refundKey} must equal the fixed
     * derived key stored on the {@code PREPARED} row, and once the order is {@code REFUND_PENDING}
     * only a retry with the same key and the same refund price succeeds (idempotently, preserving
     * the stored row). A different key or price is refused ({@code false}, no-op) so the original
     * record is never rebound.
     */
    public boolean transitionToRefundPending(
            String orderId, String refundKey, long refundPriceMinor, String reason, long updatedAtMs) {
        if (refundKey == null || refundKey.isBlank()) {
            throw new IllegalArgumentException("refundKey must not be blank");
        }
        if (refundPriceMinor < 0L) {
            throw new IllegalArgumentException("refundPriceMinor must be >= 0");
        }
        return transitionInternal(
                orderId, State.REFUND_PENDING, refundKey, refundPriceMinor, true, reason, updatedAtMs);
    }

    /**
     * Durably records the separate coin-refund confirmation for one {@code REFUND_PENDING} order,
     * strictly bound by SQL conditions to that order row, its owning player, its fixed refund
     * key, and its refund amount: only a row in {@code REFUND_PENDING} with {@code player_uuid},
     * {@code refund_key}, and {@code refund_price_minor} equal to the arguments may receive
     * {@code coin_refund_confirmed_at_ms} and {@code coin_refund_confirmation_key}. The order
     * {@code state}, {@code reason}, and material-return state are never changed here, so a held
     * material obligation stays held (and keeps refusing any terminal record) even once the coin
     * refund is confirmed. Idempotent for the identical owner/key/amount (the first confirmation
     * time is preserved); a different owner, key, amount, order, state, an already-confirmed
     * different key (tamper), or a null/blank owner or key returns {@code false} without any
     * write. The write runs in {@code inTransaction(true)} with a same-transaction read-back, so
     * a failure proven before COMMIT throws plain {@link IllegalStateException} with the row
     * unchanged, while a COMMIT outcome that cannot be proven surfaces as {@link
     * JournalCommitUnknownException} and must be held as unknown by the caller.
     */
    public boolean markCoinRefundConfirmed(
            String orderId,
            String playerUuid,
            String refundKey,
            long refundPriceMinor,
            long confirmedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        if (playerUuid == null
                || playerUuid.isBlank()
                || refundKey == null
                || refundKey.isBlank()
                || refundPriceMinor < 0L) {
            return false;
        }
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET coin_refund_confirmed_at_ms=?,"
                                                + " coin_refund_confirmation_key=?"
                                                + " WHERE order_id=?"
                                                + " AND player_uuid=?"
                                                + " AND state='REFUND_PENDING'"
                                                + " AND refund_key=?"
                                                + " AND refund_price_minor=?"
                                                + " AND coin_refund_confirmed_at_ms IS NULL"
                                                + " AND coin_refund_confirmation_key=''")) {
                            ps.setLong(1, confirmedAtMs);
                            ps.setString(2, refundKey);
                            ps.setString(3, orderId);
                            ps.setString(4, playerUuid);
                            ps.setString(5, refundKey);
                            ps.setLong(6, refundPriceMinor);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && playerUuid.equals(current.get().playerUuid())
                                && current.get().state() == State.REFUND_PENDING
                                && refundKey.equals(current.get().refundKey())
                                && Objects.equals(
                                        refundPriceMinor, current.get().refundPriceMinorOrNull())
                                && current.get().isCoinRefundConfirmed();
                    },
                    "purchase order coin refund confirmation record failed");
        }
    }

    /**
     * Durably holds a charged non-barter delivery for the owner's {@code /shop claim}: stores
     * the goods snapshot and the fixed held reason on the still-undelivered {@code
     * CHARGE_CONFIRMED} row. Only a snapshot-free such row may be held; barter rows and rows
     * already carrying a snapshot are never overwritten, except that an identical retry (same
     * snapshot already held under the held-for-claim reason) succeeds idempotently. The held
     * snapshot is the only delivery copy — production never drops the goods on the ground.
     */
    public boolean holdDeliveryForClaim(
            String orderId, String deliverySnapshot, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        if (deliverySnapshot == null || deliverySnapshot.isBlank()) {
            throw new IllegalArgumentException(
                    "delivery snapshot must not be blank: " + orderId);
        }
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET consumed_materials_snapshot=?,"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND state='CHARGE_CONFIRMED'"
                                                + " AND delivered_at_ms IS NULL"
                                                + " AND kind<>'barter'"
                                                + " AND material_return_state='NONE'"
                                                + " AND consumed_materials_snapshot=''")) {
                            ps.setString(1, deliverySnapshot);
                            ps.setString(2, reason == null ? "" : reason);
                            ps.setLong(3, updatedAtMs);
                            ps.setString(4, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && current.get().state() == State.CHARGE_CONFIRMED
                                && current.get().deliveredAtMsOrNull() == null
                                && !"barter".equals(current.get().kind())
                                && current.get().materialReturnState() == MaterialReturnState.NONE
                                && deliverySnapshot.equals(
                                        current.get().consumedMaterialsSnapshot())
                                && (DELIVERY_HELD_FOR_CLAIM_REASON.equals(current.get().reason())
                                        || Objects.equals(reason, current.get().reason()));
                    },
                    "purchase order delivery hold for claim failed order=" + orderId);
        }
    }

    /**
     * Records that the owner claimed held barter materials after a full inventory grant plus a
     * successful {@code saveData()}: clears the material-return obligation ({@code NONE}) under
     * the given reason while retaining the snapshot as audit evidence. Clearing the obligation
     * is what makes a second claim impossible and the following {@code REJECTED}/{@code
     * REFUNDED} terminal record committable; the snapshot itself is never erased here. Only the
     * owning player, a still-pending {@code PREPARED}/{@code REFUND_PENDING} row, a non-blank
     * snapshot, and a pending/legacy-spelled return obligation may be cleared.
     */
    public boolean markMaterialReturnClaimedSaved(
            String orderId, String playerUuid, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        if (playerUuid == null || playerUuid.isBlank()) {
            return false;
        }
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET material_return_state='NONE',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND player_uuid=?"
                                                + " AND state IN ('PREPARED','REFUND_PENDING')"
                                                + " AND consumed_materials_snapshot<>''"
                                                + " AND material_return_state IN"
                                                + " ('ACQUIRED_PENDING_RETURN','PENDING_RETURN')")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            ps.setString(4, playerUuid);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && playerUuid.equals(current.get().playerUuid())
                                && (current.get().state() == State.PREPARED
                                        || current.get().state() == State.REFUND_PENDING)
                                && current.get().materialReturnState() == MaterialReturnState.NONE
                                && current.get().consumedMaterialsSnapshot() != null
                                && !current.get().consumedMaterialsSnapshot().isBlank()
                                && Objects.equals(reason, current.get().reason());
                    },
                    "purchase order material-return claimed-saved record failed order=" + orderId);
        }
    }

    /**
     * Operator-only resolution ({@code MARK_MATERIAL_RETURNED}): clears a pending or legacy
     * material-return obligation to {@code NONE} under the operator reason, so the order's
     * terminal block lifts only by explicit operator confirmation on this same order. This is
     * the sole writer that may clear the legacy {@code RETURN_CONFIRMED} spelling; no automatic
     * path may call it, and it never rewrites terminal rows.
     */
    public boolean resolveOperatorMaterialReturned(
            String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET material_return_state='NONE',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND state IN"
                                                + " ('PREPARED','CHARGE_CONFIRMED','REFUND_PENDING')"
                                                + " AND material_return_state IN"
                                                + " ('ACQUIRED_PENDING_RETURN','PENDING_RETURN',"
                                                + "'RETURN_CONFIRMED')")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && !current.get().isTerminal()
                                && current.get().materialReturnState() == MaterialReturnState.NONE
                                && Objects.equals(reason, current.get().reason());
                    },
                    "purchase order operator material-returned record failed order=" + orderId);
        }
    }

    /**
     * Operator-only resolution ({@code REJECT_NO_LOSS}): records {@code NOT_ACQUIRED} on a {@code
     * PREPARED} order whose acquisition is still unresolved, on the operator's explicit
     * confirmation that nothing was consumed — the only state from which that order may then
     * terminate loss-free. Never downgrades a proven {@code NOT_ACQUIRED} row and never touches
     * acquired/terminal rows.
     */
    public boolean resolveOperatorNotAcquired(String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET"
                                                + " material_return_state='NOT_ACQUIRED',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND state='PREPARED'"
                                                + " AND material_return_state IN"
                                                + " ('ACQUISITION_PENDING','ACQUISITION_UNKNOWN')")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && current.get().state() == State.PREPARED
                                && current.get().isMaterialNotAcquired()
                                && Objects.equals(reason, current.get().reason());
                    },
                    "purchase order operator not-acquired record failed order=" + orderId);
        }
    }

    /**
     * Operator-only resolution ({@code ENABLE_MATERIAL_CLAIM}): promotes an unresolved {@code
     * PREPARED} acquisition with a durable snapshot to {@code ACQUIRED_PENDING_RETURN} under the
     * given reason, which is exactly the owner-claimable hold the service records with its fixed
     * unconfirmed reason. Acquisition-pending/unknown proof is never rewritten for any other
     * state, and rows without a snapshot can never become claimable.
     */
    public boolean resolveOperatorEnableMaterialClaim(
            String orderId, String reason, long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    true,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "UPDATE purchase_orders SET"
                                                + " material_return_state='ACQUIRED_PENDING_RETURN',"
                                                + " reason=?, updated_at_ms=?"
                                                + " WHERE order_id=?"
                                                + " AND state='PREPARED'"
                                                + " AND consumed_materials_snapshot<>''"
                                                + " AND material_return_state IN"
                                                + " ('ACQUISITION_PENDING','ACQUISITION_UNKNOWN')")) {
                            ps.setString(1, reason == null ? "" : reason);
                            ps.setLong(2, updatedAtMs);
                            ps.setString(3, orderId);
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        return current.isPresent()
                                && current.get().state() == State.PREPARED
                                && current.get().hasMaterialReturnObligation()
                                && Objects.equals(reason, current.get().reason());
                    },
                    "purchase order operator enable-material-claim record failed order=" + orderId);
        }
    }

    /** Non-terminal orders ({@code PREPARED}/{@code CHARGE_CONFIRMED}/{@code REFUND_PENDING}). */
    public List<OrderRecord> listPending() {
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    false,
                    conn -> {
                        try (Statement st = conn.createStatement();
                                ResultSet rs =
                                        st.executeQuery(
                                                "SELECT * FROM purchase_orders WHERE state IN ("
                                                        + PENDING_STATES_SQL
                                                        + ") ORDER BY created_at_ms, order_id")) {
                            List<OrderRecord> out = new ArrayList<>();
                            while (rs.next()) {
                                out.add(mapOrder(rs));
                            }
                            return List.copyOf(out);
                        }
                    },
                    "pending purchase order listing failed");
        }
    }

    public List<OrderRecord> listByState(State state) {
        synchronized (lock) {
            requireOpen();
            Objects.requireNonNull(state, "state");
            return inTransaction(
                    false,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "SELECT * FROM purchase_orders WHERE state=?"
                                                + " ORDER BY created_at_ms, order_id")) {
                            ps.setString(1, state.name());
                            List<OrderRecord> out = new ArrayList<>();
                            try (ResultSet rs = ps.executeQuery()) {
                                while (rs.next()) {
                                    out.add(mapOrder(rs));
                                }
                            }
                            return List.copyOf(out);
                        }
                    },
                    "purchase order state listing failed");
        }
    }

    public List<OrderRecord> listAll() {
        synchronized (lock) {
            requireOpen();
            return inTransaction(
                    false,
                    conn -> {
                        try (Statement st = conn.createStatement();
                                ResultSet rs =
                                        st.executeQuery(
                                                "SELECT * FROM purchase_orders"
                                                        + " ORDER BY created_at_ms, order_id")) {
                            List<OrderRecord> out = new ArrayList<>();
                            while (rs.next()) {
                                out.add(mapOrder(rs));
                            }
                            return List.copyOf(out);
                        }
                    },
                    "purchase order listing failed");
        }
    }

    public boolean hasPendingForPlayer(String playerUuid) {
        synchronized (lock) {
            requireOpen();
            if (playerUuid == null) {
                return false;
            }
            return inTransaction(
                    false,
                    conn -> {
                        try (PreparedStatement ps =
                                conn.prepareStatement(
                                        "SELECT 1 FROM purchase_orders WHERE player_uuid=?"
                                                + " AND state IN ("
                                                + PENDING_STATES_SQL
                                                + ") LIMIT 1")) {
                            ps.setString(1, playerUuid);
                            try (ResultSet rs = ps.executeQuery()) {
                                return rs.next();
                            }
                        }
                    },
                    "pending purchase lookup failed");
        }
    }

    private boolean transitionInternal(
            String orderId,
            State newState,
            String refundKeyOrNull,
            Long refundPriceMinorOrNull,
            boolean updateRefundFields,
            String reason,
            long updatedAtMs) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(newState, "newState");
        synchronized (lock) {
            requireOpen();
            if (newState == State.REFUND_PENDING && !updateRefundFields) {
                // REFUND_PENDING must bind its fixed key/price via transitionToRefundPending;
                // the unbound generic transition can never enter or re-enter it.
                return false;
            }
            List<State> fromStates = allowedFromStates(newState);
            if (fromStates.isEmpty()) {
                return false;
            }
            String placeholders =
                    String.join(",", fromStates.stream().map(s -> "?").toList());
            String sql =
                    "UPDATE purchase_orders SET state=?, reason=?, updated_at_ms=?"
                            + (updateRefundFields ? ", refund_key=?, refund_price_minor=?" : "")
                            + " WHERE order_id=? AND state IN (" + placeholders + ")"
                            // First REFUND_PENDING entry must keep the PREPARED fixed derived key:
                            // the guarded UPDATE can only bind the stored key, never rebind another.
                            + (updateRefundFields ? " AND refund_key=?" : "");
            return inTransaction(
                    true,
                    conn -> {
                        // Material guard: a terminal record may never commit while acquisition
                        // is unresolved (ACQUISITION_PENDING/UNKNOWN — including a restart that
                        // never downgrades them) or while an acquired-materials return is still
                        // unconfirmed. The caller must first prove not-acquired (explicit empty
                        // removal) or record delivery as payment (CONSUMED_DELIVERED); an
                        // unconfirmed return is held for authoritative reconciliation on the
                        // same order (never auto-confirmed from an inventory addItem outcome),
                        // so the order stays pending/blocking until then.
                        Optional<OrderRecord> before = findByIdOnConnection(conn, orderId);
                        if (before.isPresent()
                                && newState.isTerminal()
                                && before.get().state() != newState
                                && before.get().blocksTerminalTransition()) {
                            return false;
                        }
                        try (PreparedStatement ps = conn.prepareStatement(sql)) {
                            int i = 1;
                            ps.setString(i++, newState.name());
                            ps.setString(i++, reason == null ? "" : reason);
                            ps.setLong(i++, updatedAtMs);
                            if (updateRefundFields) {
                                ps.setString(i++, refundKeyOrNull);
                                bindNullableLong(ps, i++, refundPriceMinorOrNull);
                            }
                            ps.setString(i++, orderId);
                            for (State from : fromStates) {
                                ps.setString(i++, from.name());
                            }
                            if (updateRefundFields) {
                                ps.setString(i++, refundKeyOrNull);
                            }
                            if (ps.executeUpdate() == 1) {
                                return true;
                            }
                        }
                        // Idempotent retry, read on this same connection/transaction: the row
                        // already durably sits in the target state. For REFUND_PENDING this
                        // succeeds only for the locked key AND price (no-op preserving the
                        // stored row); any other key/price is a refused rebinding attempt.
                        Optional<OrderRecord> current = findByIdOnConnection(conn, orderId);
                        if (current.isEmpty() || current.get().state() != newState) {
                            return false;
                        }
                        if (updateRefundFields
                                && (!Objects.equals(current.get().refundKey(), refundKeyOrNull)
                                        || !Objects.equals(
                                                current.get().refundPriceMinorOrNull(),
                                                refundPriceMinorOrNull))) {
                            return false;
                        }
                        return true;
                    },
                    "purchase order transition failed order=" + orderId);
        }
    }

    /** States a transition into {@code target} may start from (terminal rows never move). */
    static List<State> allowedFromStates(State target) {
        List<State> out = new ArrayList<>();
        for (State from : State.values()) {
            if (isAllowedTransition(from, target)) {
                out.add(from);
            }
        }
        return List.copyOf(out);
    }

    static boolean isAllowedTransition(State from, State to) {
        if (from == null || to == null) {
            return false;
        }
        if (from == to) {
            // Self-transitions are not SQL updates: idempotent retries (including a
            // REFUND_PENDING retry with the locked key/price) are decided by the guarded
            // fallback in transitionInternal, which preserves the stored row. In particular
            // REFUND_PENDING -> REFUND_PENDING must never UPDATE a different key/price in.
            return false;
        }
        return switch (from) {
            case PREPARED -> to == State.CHARGE_CONFIRMED || to == State.REJECTED;
            case CHARGE_CONFIRMED -> to == State.COMPLETED || to == State.REFUND_PENDING;
            case REFUND_PENDING -> to == State.REFUNDED;
            case COMPLETED, REFUNDED, REJECTED -> false;
        };
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("purchase journal closed");
        }
    }

    private Connection open() throws SQLException {
        // mode=rw: a validated journal is only ever opened in place — if the file vanished
        // after validation this fails instead of silently recreating an empty database.
        // journal_mode is deliberately not re-set here: WAL was proven at open, and changing
        // it would be a write; the header already persists WAL.
        Connection conn = DriverManager.getConnection(readWriteUrl(dbFile));
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA busy_timeout=5000");
            // synchronous is a per-connection pragma, so every connection re-asserts FULL.
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
        } catch (SQLException | RuntimeException ex) {
            try {
                conn.close();
            } catch (SQLException ignored) {
                // Preserve the original failure.
            }
            throw ex;
        }
        return conn;
    }

    private static void bindNullableLong(PreparedStatement ps, int index, Long value)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, java.sql.Types.INTEGER);
        } else {
            ps.setLong(index, value);
        }
    }

    private static OrderRecord mapOrder(ResultSet rs) throws SQLException {
        long refundPrice = rs.getLong("refund_price_minor");
        Long refundPriceOrNull = rs.wasNull() ? null : refundPrice;
        long deliveredAt = rs.getLong("delivered_at_ms");
        Long deliveredAtOrNull = rs.wasNull() ? null : deliveredAt;
        long coinConfirmedAt = rs.getLong("coin_refund_confirmed_at_ms");
        Long coinConfirmedAtOrNull = rs.wasNull() ? null : coinConfirmedAt;
        String snapshot = rs.getString("consumed_materials_snapshot");
        String coinConfirmationKey = rs.getString("coin_refund_confirmation_key");
        return new OrderRecord(
                rs.getString("order_id"),
                rs.getString("player_uuid"),
                rs.getString("kind"),
                rs.getString("target_info"),
                rs.getLong("price_minor"),
                rs.getString("charge_key"),
                rs.getString("refund_key"),
                refundPriceOrNull,
                State.valueOf(rs.getString("state")),
                rs.getString("reason"),
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"),
                deliveredAtOrNull,
                snapshot == null ? "" : snapshot,
                MaterialReturnState.valueOf(rs.getString("material_return_state")),
                coinConfirmedAtOrNull,
                coinConfirmationKey == null ? "" : coinConfirmationKey);
    }

    private static void validateNewRecord(OrderRecord record) {
        if (isBlank(record.orderId())
                || isBlank(record.playerUuid())
                || isBlank(record.kind())
                || isBlank(record.chargeKey())
                || isBlank(record.refundKey())) {
            throw new IllegalArgumentException("purchase order ids/keys must not be blank");
        }
        if (record.state() != State.PREPARED) {
            throw new IllegalArgumentException(
                    "new purchase orders must start PREPARED: " + record.orderId());
        }
        if (record.priceMinor() < 0L) {
            throw new IllegalArgumentException("priceMinor must be >= 0");
        }
        if (record.deliveredAtMsOrNull() != null) {
            throw new IllegalArgumentException(
                    "new purchase orders must start undelivered: " + record.orderId());
        }
        if (record.coinRefundConfirmedAtMsOrNull() != null
                || (record.coinRefundConfirmationKey() != null
                        && !record.coinRefundConfirmationKey().isBlank())) {
            throw new IllegalArgumentException(
                    "new purchase orders must start without a coin-refund confirmation: "
                            + record.orderId());
        }
        String snapshot =
                record.consumedMaterialsSnapshot() == null ? "" : record.consumedMaterialsSnapshot();
        MaterialReturnState returnState =
                record.materialReturnState() == null
                        ? MaterialReturnState.NONE
                        : record.materialReturnState();
        if (snapshot.isBlank() && returnState != MaterialReturnState.NONE) {
            throw new IllegalArgumentException(
                    "new purchase orders without a material snapshot cannot carry a return"
                            + " obligation: "
                            + record.orderId());
        }
        if (!snapshot.isBlank()
                && returnState != MaterialReturnState.NOT_ACQUIRED
                && returnState != MaterialReturnState.ACQUISITION_PENDING) {
            throw new IllegalArgumentException(
                    "new purchase orders with planned materials must start NOT_ACQUIRED or"
                            + " ACQUISITION_PENDING (never already-acquired): "
                            + record.orderId());
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
