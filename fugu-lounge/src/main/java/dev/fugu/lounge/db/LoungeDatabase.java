package dev.fugu.lounge.db;

import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeType;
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
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Single-connection SQLite persistence for FuguLounge ({@code plugins/FuguLounge/lounge.db}).
 * Enforces WAL, synchronous=FULL, busy_timeout=5000, integrity_check on open,
 * and 10-generation VACUUM INTO startup backup rotation.
 */
public final class LoungeDatabase implements AutoCloseable {
    public static final int SCHEMA_VERSION = 3;
    public static final int SCHEMA_VERSION_V2 = 2;
    public static final int SCHEMA_VERSION_V1 = 1;
    public static final int DEFAULT_BACKUP_GENERATIONS = 10;

    private static final DateTimeFormatter BACKUP_TS_FMT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);
    private static final AtomicLong BACKUP_SEQ = new AtomicLong(0L);

    private static final String[] SCHEMA_V1_DDL = {
        """
        CREATE TABLE lounge_installations(
          id TEXT PRIMARY KEY,
          type TEXT NOT NULL,
          owner_uuid TEXT NOT NULL,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          facing TEXT NOT NULL,
          felt_theme TEXT NOT NULL,
          lamp_enabled INTEGER NOT NULL,
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX lounge_installations_owner ON lounge_installations(owner_uuid, type)",
        "CREATE INDEX lounge_installations_world ON lounge_installations(world)",
        """
        CREATE TABLE lounge_stats(
          player_uuid TEXT PRIMARY KEY,
          player_name TEXT NOT NULL,
          billiards_games INTEGER NOT NULL DEFAULT 0,
          billiards_wins INTEGER NOT NULL DEFAULT 0,
          billiards_8ball_wins INTEGER NOT NULL DEFAULT 0,
          billiards_9ball_wins INTEGER NOT NULL DEFAULT 0,
          billiards_runouts INTEGER NOT NULL DEFAULT 0,
          darts_games INTEGER NOT NULL DEFAULT 0,
          darts_wins INTEGER NOT NULL DEFAULT 0,
          darts_best_countup INTEGER NOT NULL DEFAULT 0,
          darts_180_count INTEGER NOT NULL DEFAULT 0,
          darts_bulls_count INTEGER NOT NULL DEFAULT 0,
          wager_net_minor INTEGER NOT NULL DEFAULT 0,
          updated_at_ms INTEGER NOT NULL,
          uno_wins INTEGER NOT NULL DEFAULT 0,
          daifugo_wins INTEGER NOT NULL DEFAULT 0,
          old_maid_wins INTEGER NOT NULL DEFAULT 0,
          sevens_wins INTEGER NOT NULL DEFAULT 0,
          speed_wins INTEGER NOT NULL DEFAULT 0,
          poker_wins INTEGER NOT NULL DEFAULT 0,
          poker_hands_won INTEGER NOT NULL DEFAULT 0,
          card_games_played INTEGER NOT NULL DEFAULT 0,
          card_wager_net_minor INTEGER NOT NULL DEFAULT 0,
          roulette_spins INTEGER NOT NULL DEFAULT 0,
          roulette_wins INTEGER NOT NULL DEFAULT 0,
          roulette_best_payout_minor INTEGER NOT NULL DEFAULT 0,
          roulette_net_minor INTEGER NOT NULL DEFAULT 0,
          blackjack_hands INTEGER NOT NULL DEFAULT 0,
          blackjack_wins INTEGER NOT NULL DEFAULT 0,
          blackjack_naturals INTEGER NOT NULL DEFAULT 0,
          blackjack_net_minor INTEGER NOT NULL DEFAULT 0,
          cointoss_games INTEGER NOT NULL DEFAULT 0,
          cointoss_wins INTEGER NOT NULL DEFAULT 0,
          cointoss_net_minor INTEGER NOT NULL DEFAULT 0,
          chinchiro_games INTEGER NOT NULL DEFAULT 0,
          chinchiro_wins INTEGER NOT NULL DEFAULT 0,
          chinchiro_net_minor INTEGER NOT NULL DEFAULT 0,
          lifegame_games INTEGER NOT NULL DEFAULT 0,
          lifegame_wins INTEGER NOT NULL DEFAULT 0,
          lifegame_best_asset INTEGER NOT NULL DEFAULT 0,
          lifegame_net_minor INTEGER NOT NULL DEFAULT 0)
        """,
        "CREATE INDEX lounge_stats_billiards ON lounge_stats(billiards_wins DESC, billiards_games ASC)",
        "CREATE INDEX lounge_stats_darts_cu ON lounge_stats(darts_best_countup DESC, darts_wins DESC)",
        "CREATE INDEX lounge_stats_darts_wins ON lounge_stats(darts_wins DESC, darts_180_count DESC)",
        "CREATE INDEX lounge_stats_cards ON lounge_stats(uno_wins DESC, card_games_played ASC)",
        "CREATE INDEX lounge_stats_poker ON lounge_stats(poker_wins DESC, poker_hands_won DESC)",
        "CREATE INDEX lounge_stats_roulette ON lounge_stats(roulette_wins DESC, roulette_spins ASC)",
        "CREATE INDEX lounge_stats_blackjack ON lounge_stats(blackjack_wins DESC, blackjack_hands ASC)",
        """
        CREATE TABLE IF NOT EXISTS lounge_roulette_daily_wager(
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          wagered_minor INTEGER NOT NULL DEFAULT 0,
          updated_at_ms INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, day_key))
        """,
        """
        CREATE TABLE IF NOT EXISTS lounge_blackjack_daily_wager(
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          wagered_minor INTEGER NOT NULL DEFAULT 0,
          updated_at_ms INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, day_key))
        """,
        """
        CREATE TABLE lounge_pending_ops(
          op_id TEXT PRIMARY KEY,
          kind TEXT NOT NULL,
          player_uuid TEXT NOT NULL,
          opponent_uuid TEXT NOT NULL,
          amount_minor INTEGER NOT NULL,
          hold_op_id TEXT NOT NULL,
          payload TEXT NOT NULL,
          attempts INTEGER NOT NULL DEFAULT 0,
          next_retry_ms INTEGER NOT NULL,
          created_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX lounge_pending_retry ON lounge_pending_ops(next_retry_ms ASC)",
        "CREATE INDEX IF NOT EXISTS lounge_stats_cointoss ON lounge_stats(cointoss_wins DESC, cointoss_games ASC)",
        "CREATE INDEX IF NOT EXISTS lounge_stats_chinchiro ON lounge_stats(chinchiro_wins DESC, chinchiro_games ASC)",
        "CREATE INDEX IF NOT EXISTS lounge_stats_lifegame ON lounge_stats(lifegame_wins DESC, lifegame_games ASC)",
        """
        CREATE TABLE IF NOT EXISTS lounge_wager_tx(
          tx_id TEXT PRIMARY KEY,
          match_id TEXT NOT NULL,
          player_uuid TEXT NOT NULL,
          opponent_uuid TEXT NOT NULL,
          kind TEXT NOT NULL,
          currency_id TEXT NOT NULL DEFAULT 'fugu_coin',
          amount_minor INTEGER NOT NULL DEFAULT 0,
          hold_op_id TEXT NOT NULL DEFAULT '',
          hold_step TEXT NOT NULL DEFAULT '',
          idempotency_key TEXT NOT NULL DEFAULT '',
          state TEXT NOT NULL,
          payload TEXT NOT NULL DEFAULT '',
          attempts INTEGER NOT NULL DEFAULT 0,
          next_retry_ms INTEGER NOT NULL DEFAULT 0,
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS lounge_wager_tx_match ON lounge_wager_tx(match_id, created_at_ms ASC)",
        "CREATE INDEX IF NOT EXISTS lounge_wager_tx_player ON lounge_wager_tx(player_uuid, state)",
        "CREATE INDEX IF NOT EXISTS lounge_wager_tx_state ON lounge_wager_tx(state, next_retry_ms ASC)",
        "CREATE INDEX IF NOT EXISTS lounge_wager_tx_hold ON lounge_wager_tx(hold_op_id)",
        """
        CREATE TABLE IF NOT EXISTS lounge_wager_legs(
          leg_id TEXT PRIMARY KEY,
          tx_id TEXT NOT NULL,
          match_id TEXT NOT NULL,
          player_uuid TEXT NOT NULL,
          opponent_uuid TEXT NOT NULL,
          leg_kind TEXT NOT NULL,
          amount_minor INTEGER NOT NULL DEFAULT 0,
          hold_op_id TEXT NOT NULL DEFAULT '',
          depends_on_hold_op_id TEXT NOT NULL DEFAULT '',
          depends_on_leg_id TEXT NOT NULL DEFAULT '',
          idempotency_key TEXT NOT NULL DEFAULT '',
          step TEXT NOT NULL DEFAULT '',
          state TEXT NOT NULL,
          payload TEXT NOT NULL DEFAULT '',
          attempts INTEGER NOT NULL DEFAULT 0,
          next_retry_ms INTEGER NOT NULL DEFAULT 0,
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS lounge_wager_legs_tx ON lounge_wager_legs(tx_id, created_at_ms ASC)",
        "CREATE INDEX IF NOT EXISTS lounge_wager_legs_match ON lounge_wager_legs(match_id, state)",
        "CREATE INDEX IF NOT EXISTS lounge_wager_legs_state ON lounge_wager_legs(state, next_retry_ms ASC)",
        """
        CREATE TABLE IF NOT EXISTS lounge_claims(
          claim_id TEXT PRIMARY KEY,
          op_id TEXT NOT NULL UNIQUE,
          player_uuid TEXT NOT NULL,
          lounge_type TEXT NOT NULL DEFAULT '',
          source_kind TEXT NOT NULL,
          state TEXT NOT NULL,
          amount_minor INTEGER NOT NULL DEFAULT 0,
          payload TEXT NOT NULL DEFAULT '',
          attempts INTEGER NOT NULL DEFAULT 0,
          next_retry_ms INTEGER NOT NULL DEFAULT 0,
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS lounge_claims_player ON lounge_claims(player_uuid, state, created_at_ms ASC)",
        "CREATE INDEX IF NOT EXISTS lounge_claims_state ON lounge_claims(state, next_retry_ms ASC)",
        """
        CREATE TABLE IF NOT EXISTS lounge_claims_legacy_quarantine(
          op_id TEXT PRIMARY KEY,
          reason_code TEXT NOT NULL,
          evidence_notes TEXT NOT NULL DEFAULT '',
          quarantined_at_ms INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS lounge_claims_legacy_archive(
          claim_id TEXT PRIMARY KEY,
          op_id TEXT NOT NULL UNIQUE,
          player_uuid TEXT NOT NULL,
          lounge_type TEXT NOT NULL DEFAULT '',
          source_kind TEXT NOT NULL,
          state TEXT NOT NULL,
          amount_minor INTEGER NOT NULL DEFAULT 0,
          payload TEXT NOT NULL DEFAULT '',
          attempts INTEGER NOT NULL DEFAULT 0,
          next_retry_ms INTEGER NOT NULL DEFAULT 0,
          created_at_ms INTEGER NOT NULL,
          updated_at_ms INTEGER NOT NULL,
          archived_at_ms INTEGER NOT NULL,
          archive_reason TEXT NOT NULL DEFAULT '')
        """
    };

    public record InstallationRecord(
            String id,
            LoungeType type,
            UUID owner,
            String world,
            int x,
            int y,
            int z,
            Facing facing,
            FeltTheme feltTheme,
            boolean lampEnabled,
            long createdAtMs,
            long updatedAtMs) {
        public InstallationRecord {
            id = Objects.requireNonNull(id, "id");
            type = Objects.requireNonNull(type, "type");
            owner = Objects.requireNonNull(owner, "owner");
            world = Objects.requireNonNull(world, "world");
            facing = Objects.requireNonNull(facing, "facing");
            feltTheme = feltTheme == null ? FeltTheme.GREEN : feltTheme;
        }

        public BlockPos origin() {
            return new BlockPos(x, y, z);
        }
    }

    public record StatsRecord(
            UUID playerUuid,
            String playerName,
            int billiardsGames,
            int billiardsWins,
            int billiards8BallWins,
            int billiards9BallWins,
            int billiardsRunouts,
            int dartsGames,
            int dartsWins,
            int dartsBestCountup,
            int darts180Count,
            int dartsBullsCount,
            long wagerNetMinor,
            long updatedAtMs,
            int unoWins,
            int daifugoWins,
            int oldMaidWins,
            int sevensWins,
            int speedWins,
            int pokerWins,
            int pokerHandsWon,
            int cardGamesPlayed,
            long cardWagerNetMinor,
            int rouletteSpins,
            int rouletteWins,
            long rouletteBestPayoutMinor,
            long rouletteNetMinor,
            int blackjackHands,
            int blackjackWins,
            int blackjackNaturals,
            long blackjackNetMinor,
            int cointossGames,
            int cointossWins,
            long cointossNetMinor,
            int chinchiroGames,
            int chinchiroWins,
            long chinchiroNetMinor,
            int lifegameGames,
            int lifegameWins,
            long lifegameBestAsset,
            long lifegameNetMinor) {
        public StatsRecord(
                UUID playerUuid,
                String playerName,
                int billiardsGames,
                int billiardsWins,
                int billiards8BallWins,
                int billiards9BallWins,
                int billiardsRunouts,
                int dartsGames,
                int dartsWins,
                int dartsBestCountup,
                int darts180Count,
                int dartsBullsCount,
                long wagerNetMinor,
                long updatedAtMs,
                int unoWins,
                int daifugoWins,
                int oldMaidWins,
                int sevensWins,
                int speedWins,
                int pokerWins,
                int pokerHandsWon,
                int cardGamesPlayed,
                long cardWagerNetMinor,
                int rouletteSpins,
                int rouletteWins,
                long rouletteBestPayoutMinor,
                long rouletteNetMinor) {
            this(
                    playerUuid,
                    playerName,
                    billiardsGames,
                    billiardsWins,
                    billiards8BallWins,
                    billiards9BallWins,
                    billiardsRunouts,
                    dartsGames,
                    dartsWins,
                    dartsBestCountup,
                    darts180Count,
                    dartsBullsCount,
                    wagerNetMinor,
                    updatedAtMs,
                    unoWins,
                    daifugoWins,
                    oldMaidWins,
                    sevensWins,
                    speedWins,
                    pokerWins,
                    pokerHandsWon,
                    cardGamesPlayed,
                    cardWagerNetMinor,
                    rouletteSpins,
                    rouletteWins,
                    rouletteBestPayoutMinor,
                    rouletteNetMinor,
                    0,
                    0,
                    0,
                    0L,
                    0,
                    0,
                    0L,
                    0,
                    0,
                    0L,
                    0,
                    0,
                    0L,
                    0L);
        }
        public StatsRecord(
                UUID playerUuid,
                String playerName,
                int billiardsGames,
                int billiardsWins,
                int billiards8BallWins,
                int billiards9BallWins,
                int billiardsRunouts,
                int dartsGames,
                int dartsWins,
                int dartsBestCountup,
                int darts180Count,
                int dartsBullsCount,
                long wagerNetMinor,
                long updatedAtMs,
                int unoWins,
                int daifugoWins,
                int oldMaidWins,
                int sevensWins,
                int speedWins,
                int pokerWins,
                int pokerHandsWon,
                int cardGamesPlayed,
                long cardWagerNetMinor) {
            this(
                    playerUuid,
                    playerName,
                    billiardsGames,
                    billiardsWins,
                    billiards8BallWins,
                    billiards9BallWins,
                    billiardsRunouts,
                    dartsGames,
                    dartsWins,
                    dartsBestCountup,
                    darts180Count,
                    dartsBullsCount,
                    wagerNetMinor,
                    updatedAtMs,
                    unoWins,
                    daifugoWins,
                    oldMaidWins,
                    sevensWins,
                    speedWins,
                    pokerWins,
                    pokerHandsWon,
                    cardGamesPlayed,
                    cardWagerNetMinor,
                    0,
                    0,
                    0L,
                    0L);
        }

        public StatsRecord(
                UUID playerUuid,
                String playerName,
                int billiardsGames,
                int billiardsWins,
                int billiards8BallWins,
                int billiards9BallWins,
                int billiardsRunouts,
                int dartsGames,
                int dartsWins,
                int dartsBestCountup,
                int darts180Count,
                int dartsBullsCount,
                long wagerNetMinor,
                long updatedAtMs) {
            this(
                    playerUuid,
                    playerName,
                    billiardsGames,
                    billiardsWins,
                    billiards8BallWins,
                    billiards9BallWins,
                    billiardsRunouts,
                    dartsGames,
                    dartsWins,
                    dartsBestCountup,
                    darts180Count,
                    dartsBullsCount,
                    wagerNetMinor,
                    updatedAtMs,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0,
                    0L);
        }
    }

    public enum PendingOpKind {
        CAPTURE_HOLD,
        RELEASE_HOLD,
        SOURCE_REFUND,
        GROUP_TRANSFER,
        TREASURY_PAYOUT,
        ROULETTE_PARTIAL_SETTLE,
        BLACKJACK_PARTIAL_SETTLE
    }

    public record PendingOpRecord(
            String opId,
            PendingOpKind kind,
            UUID playerUuid,
            UUID opponentUuid,
            long amountMinor,
            String holdOpId,
            String payload,
            int attempts,
            long nextRetryMs,
            long createdAtMs) {
        public PendingOpRecord {
            opId = Objects.requireNonNull(opId, "opId");
            kind = Objects.requireNonNull(kind, "kind");
            playerUuid = Objects.requireNonNull(playerUuid, "playerUuid");
            opponentUuid = opponentUuid == null ? new UUID(0L, 0L) : opponentUuid;
            holdOpId = holdOpId == null ? "" : holdOpId;
            payload = payload == null ? "" : payload;
        }
    }

    /** Durable wager transaction states (B-228a §2.4 Write-Ahead contract). */
    public enum WagerTxState {
        INTENT,
        HELD,
        SETTLEMENT_DECIDED,
        CAPTURED,
        PAYOUT_PENDING,
        SETTLED,
        RELEASE_PENDING,
        RELEASED,
        QUARANTINED;

        public boolean isTerminal() {
            return this == SETTLED || this == RELEASED;
        }
    }

    /** One durable wager transaction ({@code lounge_wager_tx} row): a single hold or a settlement decision. */
    public record WagerTxRecord(
            String txId,
            UUID matchId,
            UUID playerUuid,
            UUID opponentUuid,
            String kind,
            String currencyId,
            long amountMinor,
            String holdOpId,
            String holdStep,
            String idempotencyKey,
            WagerTxState state,
            String payload,
            int attempts,
            long nextRetryMs,
            long createdAtMs,
            long updatedAtMs) {
        public WagerTxRecord {
            txId = Objects.requireNonNull(txId, "txId");
            matchId = Objects.requireNonNull(matchId, "matchId");
            playerUuid = Objects.requireNonNull(playerUuid, "playerUuid");
            opponentUuid = opponentUuid == null ? new UUID(0L, 0L) : opponentUuid;
            kind = kind == null || kind.isBlank() ? "HOLD" : kind.trim();
            currencyId = currencyId == null || currencyId.isBlank() ? "fugu_coin" : currencyId.trim();
            holdOpId = holdOpId == null ? "" : holdOpId;
            holdStep = holdStep == null ? "" : holdStep;
            idempotencyKey = idempotencyKey == null ? "" : idempotencyKey;
            state = Objects.requireNonNull(state, "state");
            payload = payload == null ? "" : payload;
        }
    }

    /** Durable settlement-leg states ({@code lounge_wager_legs} row). */
    public enum WagerLegState {
        INTENT,
        PAYOUT_PENDING,
        CAPTURED,
        SETTLED,
        RELEASE_PENDING,
        RELEASED;

        public boolean isTerminal() {
            return this == SETTLED || this == RELEASED || this == CAPTURED;
        }
    }

    /** One durable settlement leg: a capture, a release, or an escrow-funded transfer slice. */
    public record WagerLegRecord(
            String legId,
            String txId,
            UUID matchId,
            UUID playerUuid,
            UUID opponentUuid,
            String legKind,
            long amountMinor,
            String holdOpId,
            String dependsOnHoldOpId,
            String dependsOnLegId,
            String idempotencyKey,
            String step,
            WagerLegState state,
            String payload,
            int attempts,
            long nextRetryMs,
            long createdAtMs,
            long updatedAtMs) {
        public WagerLegRecord {
            legId = Objects.requireNonNull(legId, "legId");
            txId = Objects.requireNonNull(txId, "txId");
            matchId = Objects.requireNonNull(matchId, "matchId");
            playerUuid = Objects.requireNonNull(playerUuid, "playerUuid");
            opponentUuid = opponentUuid == null ? new UUID(0L, 0L) : opponentUuid;
            legKind = Objects.requireNonNull(legKind, "legKind");
            holdOpId = holdOpId == null ? "" : holdOpId;
            dependsOnHoldOpId = dependsOnHoldOpId == null ? "" : dependsOnHoldOpId;
            dependsOnLegId = dependsOnLegId == null ? "" : dependsOnLegId;
            idempotencyKey = idempotencyKey == null ? "" : idempotencyKey;
            step = step == null ? "" : step;
            state = Objects.requireNonNull(state, "state");
            payload = payload == null ? "" : payload;
        }
    }

    /** Furniture purchase / pickup claim states ({@code lounge_claims} row). */
    public enum ClaimState {
        INTENT,
        ENTITLED,
        DELIVERING,
        DELIVERED,
        REFUND_PENDING,
        REFUNDED;

        public boolean isTerminal() {
            return this == DELIVERED || this == REFUNDED;
        }
    }

    public enum ClaimSourceKind {
        PURCHASE,
        PICKUP
    }

    /** Idempotent furniture claim (受取権): exactly one of ENTITLED-delivery or REFUNDED may follow a charge. */
    public record ClaimRecord(
            String claimId,
            UUID opId,
            UUID playerUuid,
            LoungeType loungeType,
            ClaimSourceKind sourceKind,
            ClaimState state,
            long amountMinor,
            String payload,
            int attempts,
            long nextRetryMs,
            long createdAtMs,
            long updatedAtMs) {
        public ClaimRecord {
            claimId = Objects.requireNonNull(claimId, "claimId");
            opId = Objects.requireNonNull(opId, "opId");
            playerUuid = Objects.requireNonNull(playerUuid, "playerUuid");
            sourceKind = Objects.requireNonNull(sourceKind, "sourceKind");
            state = Objects.requireNonNull(state, "state");
            payload = payload == null ? "" : payload;
        }
    }

    /**
     * One quarantined legacy {@code PURCHASE} claim (B-238 design §8.2). Quarantine rows live in
     * {@code lounge_claims_legacy_quarantine} only: the original {@code lounge_claims} row is kept
     * byte-for-byte (no undefined state value is ever written into the legacy table) until an
     * administrator explicitly migrates it.
     */
    public record LegacyQuarantineRecord(
            UUID opId, String reasonCode, String evidenceNotes, long quarantinedAtMs) {
        public LegacyQuarantineRecord {
            opId = Objects.requireNonNull(opId, "opId");
            reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
            evidenceNotes = evidenceNotes == null ? "" : evidenceNotes;
        }
    }

    /** One archived legacy claim row (terminal copy kept after the live row is deleted). */
    public record ArchivedClaimRecord(ClaimRecord claim, long archivedAtMs, String archiveReason) {
        public ArchivedClaimRecord {
            claim = Objects.requireNonNull(claim, "claim");
            archiveReason = archiveReason == null ? "" : archiveReason;
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run(Connection conn) throws SQLException;
    }

    private final Path dbFile;
    private final Connection connection;
    private final ExecutorService dbExecutor = Executors.newSingleThreadExecutor(dbThreadFactory());
    private volatile boolean closed;
    private volatile boolean acceptingFinancialOps;
    private volatile boolean startupRecoveryComplete;
    private volatile boolean dbFailed;
    private volatile String dbFailureReason = "";

    private static ThreadFactory dbThreadFactory() {
        return runnable -> {
            Thread thread = new Thread(runnable, "fugu-lounge-db");
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Financial gate: closed on DB failure / shutdown / before startup recovery completes. */
    public boolean isAcceptingFinancialOps() {
        return acceptingFinancialOps && !closed && !dbFailed;
    }

    public void setAcceptingFinancialOps(boolean accepting) {
        if (accepting) {
            openFinancialGate();
        } else {
            closeFinancialGate();
        }
    }

    public void openFinancialGate() {
        if (!closed && !dbFailed && startupRecoveryComplete) {
            acceptingFinancialOps = true;
        }
    }

    public void closeFinancialGate() {
        acceptingFinancialOps = false;
    }

    public boolean isStartupRecoveryComplete() {
        return startupRecoveryComplete;
    }

    /** Marks migration + recorded-state recovery complete and (re)opens the financial gate. */
    public void completeStartupRecovery() {
        startupRecoveryComplete = true;
        openFinancialGate();
    }

    public boolean isDbFailed() {
        return dbFailed;
    }

    public String dbFailureReason() {
        return dbFailureReason;
    }

    /** Closes the financial gate permanently for this instance (DB failure). Reason must not contain secrets. */
    public void markDbFailure(String reason) {
        dbFailed = true;
        acceptingFinancialOps = false;
        dbFailureReason = reason == null ? "" : reason;
    }

    /** Runs work on the single dedicated DB thread (WAL + synchronous=FULL preserved). */
    @FunctionalInterface
    public interface IoSupplier<T> {
        T get() throws IOException;
    }

    @FunctionalInterface
    public interface IoRunnable {
        void run() throws IOException;
    }

    public <T> CompletableFuture<T> callAsync(IoSupplier<T> work) {
        Objects.requireNonNull(work, "work");
        if (closed) {
            return CompletableFuture.failedFuture(new IOException("lounge db is closed"));
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return work.get();
                } catch (IOException ex) {
                    throw new CompletionException(ex);
                }
            }, dbExecutor);
        } catch (RejectedExecutionException ex) {
            return CompletableFuture.failedFuture(new IOException("lounge db executor is shut down", ex));
        }
    }

    public CompletableFuture<Void> runAsync(IoRunnable work) {
        Objects.requireNonNull(work, "work");
        return callAsync(() -> {
            work.run();
            return null;
        });
    }

    public CompletableFuture<Void> insertInstallationAsync(InstallationRecord rec) {
        return runAsync(() -> insertInstallation(rec));
    }

    public CompletableFuture<Boolean> deleteInstallationAsync(String id) {
        return callAsync(() -> deleteInstallation(id));
    }

    public CompletableFuture<Void> recordLifeGameResultAsync(
            UUID playerUuid, String playerName, boolean won, long bestAsset, long netDeltaMinor, long nowMs) {
        return runAsync(() -> recordLifeGameResult(playerUuid, playerName, won, bestAsset, netDeltaMinor, nowMs));
    }

    public CompletableFuture<Void> recordLifeGameResultAsync(
            UUID playerUuid, String playerName, boolean won, long finalNetWorth, long nowMs) {
        return recordLifeGameResultAsync(playerUuid, playerName, won, finalNetWorth, 0L, nowMs);
    }

    /** {@code PRAGMA synchronous} on this connection: 2 == FULL (never NORMAL). */
    public int synchronousMode() throws IOException {
        return inRead(conn -> {
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("PRAGMA synchronous")) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        });
    }

    /** {@code PRAGMA journal_mode} on this connection: expected {@code wal}. */
    public String journalMode() throws IOException {
        return inRead(conn -> {
            try (Statement st = conn.createStatement();
                    ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                return rs.next() ? rs.getString(1) : "";
            }
        });
    }

    public LoungeDatabase(Path dbFile) throws IOException {
        this(dbFile, DEFAULT_BACKUP_GENERATIONS);
    }

    public LoungeDatabase(Path dbFile, int backupGenerations) throws IOException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        boolean existedBefore = Files.exists(this.dbFile);
        if (existedBefore) {
            if (Files.isDirectory(this.dbFile)) {
                throw new IOException("lounge db path is a directory: " + this.dbFile);
            }
            if (Files.size(this.dbFile) == 0L) {
                throw new IOException("lounge db file is empty: " + this.dbFile);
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
            throw new IOException("failed to open lounge db: " + this.dbFile, ex);
        }

        try {
            configurePragmas(conn);
            int version = readUserVersion(conn);
            if (version == 0) {
                if (existedBefore) {
                    throw new IOException("existing lounge db has uninitialized schema (user_version=0)");
                }
                createSchemaLatest(conn);
            } else if (version == SCHEMA_VERSION_V1 || version == SCHEMA_VERSION_V2 || version == SCHEMA_VERSION) {
                // Lossless in-place migration v1/v2 -> v3 (idempotent CREATE IF NOT EXISTS / ADD COLUMN).
                ensureCardStatsColumns(conn);
                ensureRouletteSchema(conn);
                ensureBlackjackSchema(conn);
                ensureLane0ASchema(conn);
            } else {
                throw new IOException("unsupported lounge db schema version: " + version);
            }
            if (!integrityCheckConn(conn)) {
                throw new IOException("lounge db integrity check failed: " + this.dbFile);
            }
            this.connection = conn;
            // Financial gate stays CLOSED after construction: it opens only via
            // completeStartupRecovery() once recorded-state recovery (WagerEscrowCoordinator)
            // has confirmed every open-hold query. acceptingFinancialOps defaults to false.
            if (existedBefore && backupGenerations > 0) {
                rotateStartupBackup(backupGenerations);
            }
        } catch (IOException ex) {
            closeQuietly(conn);
            dbExecutor.shutdownNow();
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw ex;
        } catch (SQLException | RuntimeException ex) {
            closeQuietly(conn);
            dbExecutor.shutdownNow();
            if (!existedBefore) {
                deleteDbFiles(this.dbFile);
            }
            throw new IOException("failed to initialize lounge db: " + this.dbFile, ex);
        }
    }

    public Path dbFile() {
        return dbFile;
    }

    public Path backupsDir() {
        Path parent = dbFile.getParent();
        return (parent == null ? Path.of(".") : parent).resolve("backups");
    }

    public synchronized boolean integrityCheck() {
        if (closed) {
            return false;
        }
        return integrityCheckConn(connection);
    }

    public synchronized Path rotateStartupBackup(int maxGenerations) throws IOException {
        ensureOpen();
        Path dir = backupsDir();
        Files.createDirectories(dir);
        String stamp = BACKUP_TS_FMT.format(Instant.now()) + "-" + BACKUP_SEQ.incrementAndGet();
        Path target = dir.resolve("lounge-" + stamp + ".db");
        backupTo(target);
        pruneBackups(dir, Math.max(1, maxGenerations));
        return target;
    }

    public synchronized void backupTo(Path target) throws IOException {
        ensureOpen();
        Objects.requireNonNull(target, "target");
        Path abs = target.toAbsolutePath();
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.deleteIfExists(abs);
        String escaped = abs.toString().replace("'", "''");
        try (Statement st = connection.createStatement()) {
            st.execute("VACUUM INTO '" + escaped + "'");
        } catch (SQLException ex) {
            throw new IOException("failed to backup lounge db to " + abs, ex);
        }
    }

    private static void pruneBackups(Path dir, int maxGenerations) throws IOException {
        List<Path> backups;
        try (Stream<Path> stream = Files.list(dir)) {
            backups = stream
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".db"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }
        int toDelete = backups.size() - maxGenerations;
        for (int i = 0; i < toDelete; i++) {
            Files.deleteIfExists(backups.get(i));
        }
    }

    // ---- Installations CRUD ----

    public void insertInstallation(InstallationRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_installations(
                      id, type, owner_uuid, world, x, y, z, facing, felt_theme, lamp_enabled, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, rec.id());
                ps.setString(2, rec.type().name());
                ps.setString(3, rec.owner().toString());
                ps.setString(4, rec.world());
                ps.setInt(5, rec.x());
                ps.setInt(6, rec.y());
                ps.setInt(7, rec.z());
                ps.setString(8, rec.facing().name());
                ps.setString(9, rec.feltTheme().key());
                ps.setInt(10, rec.lampEnabled() ? 1 : 0);
                ps.setLong(11, rec.createdAtMs());
                ps.setLong(12, rec.updatedAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<InstallationRecord> findInstallation(String id) throws IOException {
        Objects.requireNonNull(id, "id");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, id);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readInstallation(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<InstallationRecord> listInstallations() throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                List<InstallationRecord> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(readInstallation(rs));
                }
                return List.copyOf(out);
            }
        });
    }

    public List<InstallationRecord> listInstallationsByWorld(String world) throws IOException {
        Objects.requireNonNull(world, "world");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations WHERE world = ? ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, world);
                try (ResultSet rs = ps.executeQuery()) {
                    List<InstallationRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readInstallation(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<InstallationRecord> listInstallationsByOwner(UUID owner) throws IOException {
        Objects.requireNonNull(owner, "owner");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_installations WHERE owner_uuid = ? ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, owner.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    List<InstallationRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readInstallation(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public int countInstallationsByOwnerAndType(UUID owner, LoungeType type) throws IOException {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(type, "type");
        return inRead(conn -> {
            String sql = "SELECT COUNT(*) FROM lounge_installations WHERE owner_uuid = ? AND type = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, owner.toString());
                ps.setString(2, type.name());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    public boolean updateInstallationThemeAndLamp(String id, FeltTheme theme, boolean lampEnabled, long updatedAtMs)
            throws IOException {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(theme, "theme");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_installations SET felt_theme = ?, lamp_enabled = ?, updated_at_ms = ? WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, theme.key());
                ps.setInt(2, lampEnabled ? 1 : 0);
                ps.setLong(3, updatedAtMs);
                ps.setString(4, id);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean deleteInstallation(String id) throws IOException {
        Objects.requireNonNull(id, "id");
        return inWriteTransaction(conn -> {
            String sql = "DELETE FROM lounge_installations WHERE id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, id);
                return ps.executeUpdate() > 0;
            }
        });
    }

    // ---- Stats & Rankings ----

    public Optional<StatsRecord> getStats(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE player_uuid = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readStats(rs)) : Optional.empty();
                }
            }
        });
    }

    /**
     * Read-only case-insensitive name lookup (replaces {@code Bukkit.getOfflinePlayer(String)}
     * UUID minting in {@code /lounge stats} / {@code admin list}). Returns the most recently
     * updated row for the name, or empty when no stats exist under it.
     */
    public Optional<StatsRecord> findStatsByName(String playerName) throws IOException {
        if (playerName == null || playerName.isBlank()) {
            return Optional.empty();
        }
        return inRead(conn -> {
            String sql = """
                    SELECT * FROM lounge_stats
                    WHERE LOWER(player_name) = LOWER(?)
                    ORDER BY updated_at_ms DESC LIMIT 1
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerName);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readStats(rs)) : Optional.empty();
                }
            }
        });
    }

    public void recordBilliardsGame(
            UUID playerUuid,
            String playerName,
            boolean win,
            boolean eightBallWin,
            boolean nineBallWin,
            boolean runout,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, billiards_games, billiards_wins,
                      billiards_8ball_wins, billiards_9ball_wins, billiards_runouts,
                      wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      billiards_games = lounge_stats.billiards_games + 1,
                      billiards_wins = lounge_stats.billiards_wins + excluded.billiards_wins,
                      billiards_8ball_wins = lounge_stats.billiards_8ball_wins + excluded.billiards_8ball_wins,
                      billiards_9ball_wins = lounge_stats.billiards_9ball_wins + excluded.billiards_9ball_wins,
                      billiards_runouts = lounge_stats.billiards_runouts + excluded.billiards_runouts,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, win ? 1 : 0);
                ps.setInt(4, eightBallWin ? 1 : 0);
                ps.setInt(5, nineBallWin ? 1 : 0);
                ps.setInt(6, runout ? 1 : 0);
                ps.setLong(7, wagerDeltaMinor);
                ps.setLong(8, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordDartsGame(
            UUID playerUuid,
            String playerName,
            boolean win,
            int countUpScore,
            int oneEighties,
            int bullsCount,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int cu = Math.max(0, countUpScore);
        int c180 = Math.max(0, oneEighties);
        int bulls = Math.max(0, bullsCount);
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, darts_games, darts_wins,
                      darts_best_countup, darts_180_count, darts_bulls_count,
                      wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      darts_games = lounge_stats.darts_games + 1,
                      darts_wins = lounge_stats.darts_wins + excluded.darts_wins,
                      darts_best_countup = MAX(lounge_stats.darts_best_countup, excluded.darts_best_countup),
                      darts_180_count = lounge_stats.darts_180_count + excluded.darts_180_count,
                      darts_bulls_count = lounge_stats.darts_bulls_count + excluded.darts_bulls_count,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, win ? 1 : 0);
                ps.setInt(4, cu);
                ps.setInt(5, c180);
                ps.setInt(6, bulls);
                ps.setLong(7, wagerDeltaMinor);
                ps.setLong(8, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByBilliardsWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE billiards_games > 0 ORDER BY billiards_wins DESC, billiards_games ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topByDartsBestCountUp(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE darts_best_countup > 0 ORDER BY darts_best_countup DESC, darts_wins DESC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topByDartsWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE darts_games > 0 ORDER BY darts_wins DESC, darts_180_count DESC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public void recordCardGame(
            UUID playerId,
            String name,
            CardGameType gameType,
            boolean won,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        recordCardGame(playerId, name, gameType, won, 0, wagerDeltaMinor, nowMs);
    }

    public void recordCardGame(
            UUID playerId,
            String name,
            CardGameType gameType,
            boolean won,
            int pokerHandsWonDelta,
            long wagerDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(gameType, "gameType");
        String safeName = name == null || name.isBlank() ? playerId.toString() : name;
        int unoWin = won && gameType == CardGameType.UNO ? 1 : 0;
        int daifugoWin = won && gameType == CardGameType.DAIFUGO ? 1 : 0;
        int oldMaidWin = won && gameType == CardGameType.OLD_MAID ? 1 : 0;
        int sevensWin = won && gameType == CardGameType.SEVENS ? 1 : 0;
        int speedWin = won && gameType == CardGameType.SPEED ? 1 : 0;
        int pokerWin = won && gameType == CardGameType.TEXAS_HOLDEM ? 1 : 0;
        int safeHandsWon = Math.max(0, pokerHandsWonDelta);

        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, uno_wins, daifugo_wins, old_maid_wins,
                      sevens_wins, speed_wins, poker_wins, poker_hands_won,
                      card_games_played, card_wager_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      uno_wins = lounge_stats.uno_wins + excluded.uno_wins,
                      daifugo_wins = lounge_stats.daifugo_wins + excluded.daifugo_wins,
                      old_maid_wins = lounge_stats.old_maid_wins + excluded.old_maid_wins,
                      sevens_wins = lounge_stats.sevens_wins + excluded.sevens_wins,
                      speed_wins = lounge_stats.speed_wins + excluded.speed_wins,
                      poker_wins = lounge_stats.poker_wins + excluded.poker_wins,
                      poker_hands_won = lounge_stats.poker_hands_won + excluded.poker_hands_won,
                      card_games_played = lounge_stats.card_games_played + 1,
                      card_wager_net_minor = lounge_stats.card_wager_net_minor + excluded.card_wager_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerId.toString());
                ps.setString(2, safeName);
                ps.setInt(3, unoWin);
                ps.setInt(4, daifugoWin);
                ps.setInt(5, oldMaidWin);
                ps.setInt(6, sevensWin);
                ps.setInt(7, speedWin);
                ps.setInt(8, pokerWin);
                ps.setInt(9, safeHandsWon);
                ps.setLong(10, wagerDeltaMinor);
                ps.setLong(11, wagerDeltaMinor);
                ps.setLong(12, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByCardWins(CardGameType gameType, int limit) throws IOException {
        Objects.requireNonNull(gameType, "gameType");
        int clamped = Math.max(1, Math.min(100, limit));
        String winCol = switch (gameType) {
            case UNO -> "uno_wins";
            case DAIFUGO -> "daifugo_wins";
            case OLD_MAID -> "old_maid_wins";
            case SEVENS -> "sevens_wins";
            case SPEED -> "speed_wins";
            case TEXAS_HOLDEM -> "poker_wins";
        };
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE " + winCol + " > 0 ORDER BY "
                    + winCol + " DESC, card_games_played ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topByPokerWins(int limit) throws IOException {
        return topByCardWins(CardGameType.TEXAS_HOLDEM, limit);
    }

    public void recordRouletteSpin(
            UUID playerUuid,
            String playerName,
            boolean won,
            long payoutMinor,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        long safePayout = Math.max(0L, payoutMinor);
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, roulette_spins, roulette_wins,
                      roulette_best_payout_minor, roulette_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      roulette_spins = lounge_stats.roulette_spins + 1,
                      roulette_wins = lounge_stats.roulette_wins + excluded.roulette_wins,
                      roulette_best_payout_minor = MAX(lounge_stats.roulette_best_payout_minor, excluded.roulette_best_payout_minor),
                      roulette_net_minor = lounge_stats.roulette_net_minor + excluded.roulette_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, won ? 1 : 0);
                ps.setLong(4, safePayout);
                ps.setLong(5, netDeltaMinor);
                ps.setLong(6, netDeltaMinor);
                ps.setLong(7, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByRouletteWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE roulette_spins > 0 ORDER BY roulette_wins DESC, roulette_spins ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public long getRouletteDailyWagerMinor(UUID playerUuid, String dayKey) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        return inRead(conn -> {
            String sql = "SELECT wagered_minor FROM lounge_roulette_daily_wager WHERE player_uuid = ? AND day_key = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Math.max(0L, rs.getLong(1)) : 0L;
                }
            }
        });
    }

    public void addRouletteDailyWagerMinor(UUID playerUuid, String dayKey, long deltaMinor, long nowMs)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_roulette_daily_wager(player_uuid, day_key, wagered_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                      wagered_minor = MAX(0, lounge_roulette_daily_wager.wagered_minor + ?),
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                ps.setLong(3, Math.max(0L, deltaMinor));
                ps.setLong(4, nowMs);
                ps.setLong(5, deltaMinor);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordBlackjackRound(
            UUID playerUuid,
            String playerName,
            int handsPlayedDelta,
            int handsWonDelta,
            int naturalsDelta,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int safeHands = Math.max(0, handsPlayedDelta);
        int safeWins = Math.max(0, handsWonDelta);
        int safeNaturals = Math.max(0, naturalsDelta);
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, blackjack_hands, blackjack_wins,
                      blackjack_naturals, blackjack_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      blackjack_hands = lounge_stats.blackjack_hands + excluded.blackjack_hands,
                      blackjack_wins = lounge_stats.blackjack_wins + excluded.blackjack_wins,
                      blackjack_naturals = lounge_stats.blackjack_naturals + excluded.blackjack_naturals,
                      blackjack_net_minor = lounge_stats.blackjack_net_minor + excluded.blackjack_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, safeHands);
                ps.setInt(4, safeWins);
                ps.setInt(5, safeNaturals);
                ps.setLong(6, netDeltaMinor);
                ps.setLong(7, netDeltaMinor);
                ps.setLong(8, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordCoinTossResult(
            UUID playerUuid,
            String playerName,
            boolean won,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int winsDelta = won ? 1 : 0;
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, cointoss_games, cointoss_wins,
                      cointoss_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      cointoss_games = lounge_stats.cointoss_games + 1,
                      cointoss_wins = lounge_stats.cointoss_wins + excluded.cointoss_wins,
                      cointoss_net_minor = lounge_stats.cointoss_net_minor + excluded.cointoss_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, winsDelta);
                ps.setLong(4, netDeltaMinor);
                ps.setLong(5, netDeltaMinor);
                ps.setLong(6, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordChinchiroResult(
            UUID playerUuid,
            String playerName,
            boolean won,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int winsDelta = won ? 1 : 0;
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, chinchiro_games, chinchiro_wins,
                      chinchiro_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      chinchiro_games = lounge_stats.chinchiro_games + 1,
                      chinchiro_wins = lounge_stats.chinchiro_wins + excluded.chinchiro_wins,
                      chinchiro_net_minor = lounge_stats.chinchiro_net_minor + excluded.chinchiro_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, winsDelta);
                ps.setLong(4, netDeltaMinor);
                ps.setLong(5, netDeltaMinor);
                ps.setLong(6, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void recordLifeGameResult(
            UUID playerUuid,
            String playerName,
            boolean won,
            long bestAssetMinor,
            long netDeltaMinor,
            long nowMs) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        String safeName = playerName == null || playerName.isBlank() ? playerUuid.toString() : playerName;
        int winsDelta = won ? 1 : 0;
        long safeBest = Math.max(0L, bestAssetMinor);
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_stats(
                      player_uuid, player_name, lifegame_games, lifegame_wins,
                      lifegame_best_asset, lifegame_net_minor, wager_net_minor, updated_at_ms)
                    VALUES (?, ?, 1, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                      player_name = excluded.player_name,
                      lifegame_games = lounge_stats.lifegame_games + 1,
                      lifegame_wins = lounge_stats.lifegame_wins + excluded.lifegame_wins,
                      lifegame_best_asset = MAX(lounge_stats.lifegame_best_asset, excluded.lifegame_best_asset),
                      lifegame_net_minor = lounge_stats.lifegame_net_minor + excluded.lifegame_net_minor,
                      wager_net_minor = lounge_stats.wager_net_minor + excluded.wager_net_minor,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, safeName);
                ps.setInt(3, winsDelta);
                ps.setLong(4, safeBest);
                ps.setLong(5, netDeltaMinor);
                ps.setLong(6, netDeltaMinor);
                ps.setLong(7, nowMs);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<StatsRecord> topByCoinTossWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE cointoss_games > 0 ORDER BY cointoss_wins DESC, cointoss_games ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topByChinchiroWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE chinchiro_games > 0 ORDER BY chinchiro_wins DESC, chinchiro_games ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public void recordLifeGameResult(
            UUID playerUuid, String playerName, boolean won, long finalNetWorth, long nowMs) throws IOException {
        recordLifeGameResult(playerUuid, playerName, won, finalNetWorth, 0L, nowMs);
    }

    public List<StatsRecord> topByLifeGameWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE lifegame_games > 0 ORDER BY lifegame_wins DESC, lifegame_best_asset DESC, lifegame_games ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<StatsRecord> topLifeGamePlayers(int limit) throws IOException {
        return topByLifeGameWins(limit);
    }

    public List<StatsRecord> topByBlackjackWins(int limit) throws IOException {
        int clamped = Math.max(1, Math.min(100, limit));
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_stats WHERE blackjack_hands > 0 ORDER BY blackjack_wins DESC, blackjack_hands ASC LIMIT ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, clamped);
                try (ResultSet rs = ps.executeQuery()) {
                    List<StatsRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readStats(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public long getBlackjackDailyWagerMinor(UUID playerUuid, String dayKey) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        return inRead(conn -> {
            String sql = "SELECT wagered_minor FROM lounge_blackjack_daily_wager WHERE player_uuid = ? AND day_key = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Math.max(0L, rs.getLong(1)) : 0L;
                }
            }
        });
    }

    public void addBlackjackDailyWagerMinor(UUID playerUuid, String dayKey, long deltaMinor, long nowMs)
            throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_blackjack_daily_wager(player_uuid, day_key, wagered_minor, updated_at_ms)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                      wagered_minor = MAX(0, lounge_blackjack_daily_wager.wagered_minor + ?),
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, dayKey);
                ps.setLong(3, Math.max(0L, deltaMinor));
                ps.setLong(4, nowMs);
                ps.setLong(5, deltaMinor);
                ps.executeUpdate();
            }
            return null;
        });
    }

    // ---- Wager Tx / Legs (B-228a Write-Ahead durable state) ----

    public void upsertWagerTx(WagerTxRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_wager_tx(
                      tx_id, match_id, player_uuid, opponent_uuid, kind, currency_id, amount_minor,
                      hold_op_id, hold_step, idempotency_key, state, payload, attempts, next_retry_ms,
                      created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(tx_id) DO UPDATE SET
                      match_id = excluded.match_id,
                      player_uuid = excluded.player_uuid,
                      opponent_uuid = excluded.opponent_uuid,
                      kind = excluded.kind,
                      currency_id = excluded.currency_id,
                      amount_minor = excluded.amount_minor,
                      hold_op_id = CASE WHEN excluded.hold_op_id <> '' THEN excluded.hold_op_id ELSE lounge_wager_tx.hold_op_id END,
                      hold_step = excluded.hold_step,
                      idempotency_key = excluded.idempotency_key,
                      state = excluded.state,
                      payload = excluded.payload,
                      attempts = excluded.attempts,
                      next_retry_ms = excluded.next_retry_ms,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                bindWagerTx(ps, rec);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public boolean insertWagerTxIfAbsent(WagerTxRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        return inWriteTransaction(conn -> {
            String sql = """
                    INSERT OR IGNORE INTO lounge_wager_tx(
                      tx_id, match_id, player_uuid, opponent_uuid, kind, currency_id, amount_minor,
                      hold_op_id, hold_step, idempotency_key, state, payload, attempts, next_retry_ms,
                      created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                bindWagerTx(ps, rec);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public Optional<WagerTxRecord> findWagerTx(String txId) throws IOException {
        Objects.requireNonNull(txId, "txId");
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM lounge_wager_tx WHERE tx_id = ?")) {
                ps.setString(1, txId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readWagerTx(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<WagerTxRecord> findWagerTxByHoldOpId(String holdOpId) throws IOException {
        if (holdOpId == null || holdOpId.isBlank()) {
            return Optional.empty();
        }
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_tx WHERE hold_op_id = ? ORDER BY created_at_ms ASC LIMIT 1";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, holdOpId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readWagerTx(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<WagerTxRecord> listWagerTxByMatch(UUID matchId) throws IOException {
        Objects.requireNonNull(matchId, "matchId");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_tx WHERE match_id = ? ORDER BY created_at_ms ASC, tx_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, matchId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    List<WagerTxRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readWagerTx(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<WagerTxRecord> listWagerTxByPlayer(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_tx WHERE player_uuid = ? ORDER BY created_at_ms ASC, tx_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    List<WagerTxRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readWagerTx(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    /** Non-terminal wager transactions (excludes SETTLED / RELEASED), oldest first. */
    public List<WagerTxRecord> listOpenWagerTx() throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_tx WHERE state NOT IN ('SETTLED', 'RELEASED') ORDER BY created_at_ms ASC, tx_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                List<WagerTxRecord> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(readWagerTx(rs));
                }
                return List.copyOf(out);
            }
        });
    }

    /** Transitions a tx; a blank {@code holdOpId} keeps the stored hold id. */
    public boolean transitionWagerTxState(String txId, WagerTxState newState, String holdOpId, long updatedAtMs)
            throws IOException {
        Objects.requireNonNull(txId, "txId");
        Objects.requireNonNull(newState, "newState");
        return inWriteTransaction(conn -> {
            String sql = """
                    UPDATE lounge_wager_tx
                    SET state = ?,
                        hold_op_id = CASE WHEN ? <> '' THEN ? ELSE hold_op_id END,
                        updated_at_ms = ?
                    WHERE tx_id = ?
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                String hold = holdOpId == null ? "" : holdOpId;
                ps.setString(1, newState.name());
                ps.setString(2, hold);
                ps.setString(3, hold);
                ps.setLong(4, updatedAtMs);
                ps.setString(5, txId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean bumpWagerTxRetry(String txId, int attempts, long nextRetryMs, long updatedAtMs) throws IOException {
        Objects.requireNonNull(txId, "txId");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_wager_tx SET attempts = ?, next_retry_ms = ?, updated_at_ms = ? WHERE tx_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, attempts);
                ps.setLong(2, nextRetryMs);
                ps.setLong(3, updatedAtMs);
                ps.setString(4, txId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    /**
     * Persists a settlement decision and all of its legs in ONE transaction.
     * Existing rows are never regressed ({@code INSERT OR IGNORE}), so re-driving a
     * recorded decision after a crash is idempotent.
     */
    /**
     * Atomically persists a settlement plan. Returns true only when the settlement tx row was
     * actually inserted by this call; legs are inserted only in that case, so re-saving an
     * existing (even settled) plan can never append new legs or double-pay.
     */
    public boolean saveWagerSettlementPlan(WagerTxRecord tx, List<WagerLegRecord> legs) throws IOException {
        Objects.requireNonNull(tx, "tx");
        Objects.requireNonNull(legs, "legs");
        return inWriteTransaction(conn -> {
            String txSql = """
                    INSERT OR IGNORE INTO lounge_wager_tx(
                      tx_id, match_id, player_uuid, opponent_uuid, kind, currency_id, amount_minor,
                      hold_op_id, hold_step, idempotency_key, state, payload, attempts, next_retry_ms,
                      created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            boolean inserted;
            try (PreparedStatement ps = conn.prepareStatement(txSql)) {
                bindWagerTx(ps, tx);
                inserted = ps.executeUpdate() > 0;
            }
            if (!inserted) {
                return false;
            }
            String legSql = """
                    INSERT OR IGNORE INTO lounge_wager_legs(
                      leg_id, tx_id, match_id, player_uuid, opponent_uuid, leg_kind, amount_minor,
                      hold_op_id, depends_on_hold_op_id, depends_on_leg_id, idempotency_key, step,
                      state, payload, attempts, next_retry_ms, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(legSql)) {
                for (WagerLegRecord leg : legs) {
                    bindWagerLeg(ps, leg);
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            return true;
        });
    }

    public List<WagerLegRecord> listWagerLegsByPlayer(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_legs WHERE player_uuid = ? ORDER BY created_at_ms ASC, leg_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    List<WagerLegRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readWagerLeg(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public void upsertWagerLeg(WagerLegRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_wager_legs(
                      leg_id, tx_id, match_id, player_uuid, opponent_uuid, leg_kind, amount_minor,
                      hold_op_id, depends_on_hold_op_id, depends_on_leg_id, idempotency_key, step,
                      state, payload, attempts, next_retry_ms, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(leg_id) DO UPDATE SET
                      tx_id = excluded.tx_id,
                      match_id = excluded.match_id,
                      player_uuid = excluded.player_uuid,
                      opponent_uuid = excluded.opponent_uuid,
                      leg_kind = excluded.leg_kind,
                      amount_minor = excluded.amount_minor,
                      hold_op_id = excluded.hold_op_id,
                      depends_on_hold_op_id = excluded.depends_on_hold_op_id,
                      depends_on_leg_id = excluded.depends_on_leg_id,
                      idempotency_key = excluded.idempotency_key,
                      step = excluded.step,
                      state = excluded.state,
                      payload = excluded.payload,
                      attempts = excluded.attempts,
                      next_retry_ms = excluded.next_retry_ms,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                bindWagerLeg(ps, rec);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<WagerLegRecord> findWagerLeg(String legId) throws IOException {
        Objects.requireNonNull(legId, "legId");
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM lounge_wager_legs WHERE leg_id = ?")) {
                ps.setString(1, legId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readWagerLeg(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<WagerLegRecord> listWagerLegsByTx(String txId) throws IOException {
        Objects.requireNonNull(txId, "txId");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_legs WHERE tx_id = ? ORDER BY created_at_ms ASC, leg_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, txId);
                try (ResultSet rs = ps.executeQuery()) {
                    List<WagerLegRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readWagerLeg(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<WagerLegRecord> listWagerLegsByMatch(UUID matchId) throws IOException {
        Objects.requireNonNull(matchId, "matchId");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_legs WHERE match_id = ? ORDER BY created_at_ms ASC, leg_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, matchId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    List<WagerLegRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readWagerLeg(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<WagerLegRecord> listOpenWagerLegs() throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_wager_legs WHERE state NOT IN ('SETTLED', 'RELEASED', 'CAPTURED') ORDER BY created_at_ms ASC, leg_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                List<WagerLegRecord> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(readWagerLeg(rs));
                }
                return List.copyOf(out);
            }
        });
    }

    public boolean transitionWagerLegState(String legId, WagerLegState newState, long updatedAtMs) throws IOException {
        Objects.requireNonNull(legId, "legId");
        Objects.requireNonNull(newState, "newState");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_wager_legs SET state = ?, updated_at_ms = ? WHERE leg_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, newState.name());
                ps.setLong(2, updatedAtMs);
                ps.setString(3, legId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean bumpWagerLegRetry(String legId, int attempts, long nextRetryMs, long updatedAtMs) throws IOException {
        Objects.requireNonNull(legId, "legId");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_wager_legs SET attempts = ?, next_retry_ms = ?, updated_at_ms = ? WHERE leg_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, attempts);
                ps.setLong(2, nextRetryMs);
                ps.setLong(3, updatedAtMs);
                ps.setString(4, legId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    // ---- Claims (furniture purchase / pickup 受取権) ----

    /** Inserts the claim only when absent (keyed by unique {@code op_id}); returns true when inserted. */
    public boolean insertClaimIfAbsent(ClaimRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        return inWriteTransaction(conn -> {
            String sql = """
                    INSERT OR IGNORE INTO lounge_claims(
                      claim_id, op_id, player_uuid, lounge_type, source_kind, state, amount_minor,
                      payload, attempts, next_retry_ms, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                bindClaim(ps, rec);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public void upsertClaim(ClaimRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_claims(
                      claim_id, op_id, player_uuid, lounge_type, source_kind, state, amount_minor,
                      payload, attempts, next_retry_ms, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(op_id) DO UPDATE SET
                      claim_id = excluded.claim_id,
                      player_uuid = excluded.player_uuid,
                      lounge_type = excluded.lounge_type,
                      source_kind = excluded.source_kind,
                      state = excluded.state,
                      amount_minor = excluded.amount_minor,
                      payload = excluded.payload,
                      attempts = excluded.attempts,
                      next_retry_ms = excluded.next_retry_ms,
                      updated_at_ms = excluded.updated_at_ms
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                bindClaim(ps, rec);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public Optional<ClaimRecord> findClaimByOpId(UUID opId) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM lounge_claims WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readClaim(rs)) : Optional.empty();
                }
            }
        });
    }

    public Optional<ClaimRecord> findClaim(String claimId) throws IOException {
        Objects.requireNonNull(claimId, "claimId");
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT * FROM lounge_claims WHERE claim_id = ?")) {
                ps.setString(1, claimId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readClaim(rs)) : Optional.empty();
                }
            }
        });
    }

    public List<ClaimRecord> listClaimsByPlayer(UUID playerUuid) throws IOException {
        Objects.requireNonNull(playerUuid, "playerUuid");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_claims WHERE player_uuid = ? ORDER BY created_at_ms ASC, claim_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    List<ClaimRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readClaim(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<ClaimRecord> listClaimsByState(ClaimState state) throws IOException {
        Objects.requireNonNull(state, "state");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_claims WHERE state = ? ORDER BY created_at_ms ASC, claim_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, state.name());
                try (ResultSet rs = ps.executeQuery()) {
                    List<ClaimRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readClaim(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<ClaimRecord> listDueClaims(long nowMs) throws IOException {
        return inRead(conn -> {
            String sql = """
                    SELECT * FROM lounge_claims
                    WHERE next_retry_ms <= ? AND state IN ('INTENT', 'REFUND_PENDING', 'DELIVERING')
                    ORDER BY next_retry_ms ASC, created_at_ms ASC
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, nowMs);
                try (ResultSet rs = ps.executeQuery()) {
                    List<ClaimRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readClaim(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public boolean transitionClaimState(UUID opId, ClaimState newState, long updatedAtMs) throws IOException {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(newState, "newState");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_claims SET state = ?, updated_at_ms = ? WHERE op_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, newState.name());
                ps.setLong(2, updatedAtMs);
                ps.setString(3, opId.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    /**
     * Compare-and-swap claim transition: updates only when the current state is one of
     * {@code expectedFrom}. Returns true when this call performed the transition.
     */
    public boolean compareAndTransitionClaimState(
            UUID opId, Set<ClaimState> expectedFrom, ClaimState target, long updatedAtMs) throws IOException {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(expectedFrom, "expectedFrom");
        Objects.requireNonNull(target, "target");
        if (expectedFrom.isEmpty()) {
            return false;
        }
        return inWriteTransaction(conn -> {
            StringBuilder sql = new StringBuilder("UPDATE lounge_claims SET state = ?, updated_at_ms = ? WHERE op_id = ? AND state IN (");
            for (int i = 0; i < expectedFrom.size(); i++) {
                if (i > 0) {
                    sql.append(", ");
                }
                sql.append('?');
            }
            sql.append(')');
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                ps.setString(1, target.name());
                ps.setLong(2, updatedAtMs);
                ps.setString(3, opId.toString());
                int index = 4;
                for (ClaimState from : expectedFrom) {
                    ps.setString(index++, from.name());
                }
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean bumpClaimRetry(UUID opId, int attempts, long nextRetryMs, long updatedAtMs) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_claims SET attempts = ?, next_retry_ms = ?, updated_at_ms = ? WHERE op_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, attempts);
                ps.setLong(2, nextRetryMs);
                ps.setLong(3, updatedAtMs);
                ps.setString(4, opId.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean deleteClaim(UUID opId) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM lounge_claims WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    // ---- Legacy PURCHASE migration gate (B-238 design §8.2) ----

    /**
     * By-source-kind claim listing used by the legacy migration gate scan. The gate scans
     * {@code PURCHASE} rows only; {@code PICKUP} rows are never scanned, quarantined, or archived.
     */
    public List<ClaimRecord> listClaimsBySourceKind(ClaimSourceKind sourceKind) throws IOException {
        Objects.requireNonNull(sourceKind, "sourceKind");
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_claims WHERE source_kind = ? ORDER BY created_at_ms ASC, claim_id ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, sourceKind.name());
                try (ResultSet rs = ps.executeQuery()) {
                    List<ClaimRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readClaim(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    /** Count of non-terminal {@code PURCHASE} claims still live in {@code lounge_claims}. */
    public long countOpenPurchaseClaims() throws IOException {
        return inRead(conn -> {
            String sql = "SELECT COUNT(*) FROM lounge_claims WHERE source_kind = 'PURCHASE' "
                    + "AND state NOT IN ('DELIVERED', 'REFUNDED')";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
    }

    /** Count of unresolved legacy quarantine rows. */
    public long countLegacyQuarantine() throws IOException {
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*) FROM lounge_claims_legacy_quarantine");
                    ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
    }

    /**
     * Legacy gate clear condition (design §8.1-4 / §8.2): zero open {@code PURCHASE} claims and
     * zero unresolved quarantine rows. Both counts are read in one synchronized snapshot.
     */
    public boolean isLegacyPurchaseGateClear() throws IOException {
        return inRead(conn -> {
            long open;
            try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*) FROM lounge_claims WHERE source_kind = 'PURCHASE' "
                                    + "AND state NOT IN ('DELIVERED', 'REFUNDED')");
                    ResultSet rs = ps.executeQuery()) {
                open = rs.next() ? rs.getLong(1) : 0L;
            }
            long quarantined;
            try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT COUNT(*) FROM lounge_claims_legacy_quarantine");
                    ResultSet rs = ps.executeQuery()) {
                quarantined = rs.next() ? rs.getLong(1) : 0L;
            }
            return open == 0L && quarantined == 0L;
        });
    }

    /**
     * Records a quarantine row without touching {@code lounge_claims} at all (the legacy row keeps
     * its exact state — no undefined value is written). Returns true when this call inserted it.
     */
    public boolean quarantineLegacyClaim(LegacyQuarantineRecord rec) throws IOException {
        Objects.requireNonNull(rec, "rec");
        return inWriteTransaction(conn -> {
            String sql = """
                    INSERT OR IGNORE INTO lounge_claims_legacy_quarantine(
                      op_id, reason_code, evidence_notes, quarantined_at_ms)
                    VALUES (?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, rec.opId().toString());
                ps.setString(2, rec.reasonCode());
                ps.setString(3, rec.evidenceNotes());
                ps.setLong(4, rec.quarantinedAtMs());
                return ps.executeUpdate() > 0;
            }
        });
    }

    public Optional<LegacyQuarantineRecord> findLegacyQuarantine(UUID opId) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM lounge_claims_legacy_quarantine WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readLegacyQuarantine(rs)) : Optional.empty();
                }
            }
        });
    }

    public boolean isLegacyQuarantined(UUID opId) throws IOException {
        return findLegacyQuarantine(opId).isPresent();
    }

    public List<LegacyQuarantineRecord> listLegacyQuarantine() throws IOException {
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                            "SELECT * FROM lounge_claims_legacy_quarantine ORDER BY quarantined_at_ms ASC, op_id ASC");
                    ResultSet rs = ps.executeQuery()) {
                List<LegacyQuarantineRecord> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(readLegacyQuarantine(rs));
                }
                return List.copyOf(out);
            }
        });
    }

    public boolean deleteLegacyQuarantine(UUID opId) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM lounge_claims_legacy_quarantine WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    /**
     * Atomically archives one legacy claim and deletes the live row plus any quarantine row in a
     * single TX. {@code terminalStateOrNull} is the state recorded on the archive copy ({@code null}
     * preserves the live row's state, used for tombstoned {@code INTENT} rows whose archive reason
     * carries the fencing proof). Idempotent: when the live row is already gone but the archive
     * copy exists, returns true (and clears any orphan quarantine row).
     */
    public boolean archiveAndDeleteClaim(
            UUID opId, ClaimState terminalStateOrNull, String archiveReason, long archivedAtMs)
            throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            ClaimRecord live = null;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM lounge_claims WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        live = readClaim(rs);
                    }
                }
            }
            if (live == null) {
                boolean archived;
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT 1 FROM lounge_claims_legacy_archive WHERE op_id = ?")) {
                    ps.setString(1, opId.toString());
                    try (ResultSet rs = ps.executeQuery()) {
                        archived = rs.next();
                    }
                }
                if (!archived) {
                    return false;
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "DELETE FROM lounge_claims_legacy_quarantine WHERE op_id = ?")) {
                    ps.setString(1, opId.toString());
                    ps.executeUpdate();
                }
                return true;
            }
            String archivedState = terminalStateOrNull != null ? terminalStateOrNull.name() : live.state().name();
            String insertSql = """
                    INSERT OR IGNORE INTO lounge_claims_legacy_archive(
                      claim_id, op_id, player_uuid, lounge_type, source_kind, state, amount_minor,
                      payload, attempts, next_retry_ms, created_at_ms, updated_at_ms,
                      archived_at_ms, archive_reason)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement ps = conn.prepareStatement(insertSql)) {
                ps.setString(1, live.claimId());
                ps.setString(2, live.opId().toString());
                ps.setString(3, live.playerUuid().toString());
                ps.setString(4, live.loungeType() == null ? "" : live.loungeType().name());
                ps.setString(5, live.sourceKind().name());
                ps.setString(6, archivedState);
                ps.setLong(7, live.amountMinor());
                ps.setString(8, live.payload());
                ps.setInt(9, live.attempts());
                ps.setLong(10, live.nextRetryMs());
                ps.setLong(11, live.createdAtMs());
                ps.setLong(12, live.updatedAtMs());
                ps.setLong(13, archivedAtMs);
                ps.setString(14, archiveReason == null ? "" : archiveReason);
                ps.executeUpdate();
            }
            int deleted;
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM lounge_claims WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                deleted = ps.executeUpdate();
            }
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM lounge_claims_legacy_quarantine WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                ps.executeUpdate();
            }
            return deleted > 0;
        });
    }

    public Optional<ArchivedClaimRecord> findArchivedClaim(UUID opId) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inRead(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT * FROM lounge_claims_legacy_archive WHERE op_id = ?")) {
                ps.setString(1, opId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(readArchivedClaim(rs)) : Optional.empty();
                }
            }
        });
    }

    private static LegacyQuarantineRecord readLegacyQuarantine(ResultSet rs) throws SQLException {
        return new LegacyQuarantineRecord(
                UUID.fromString(rs.getString("op_id")),
                rs.getString("reason_code"),
                rs.getString("evidence_notes"),
                rs.getLong("quarantined_at_ms"));
    }

    private static ArchivedClaimRecord readArchivedClaim(ResultSet rs) throws SQLException {
        ClaimRecord claim = readClaim(rs);
        ClaimState archivedState = claim.state();
        // readClaim already parsed the archived state string via ClaimState.valueOf.
        return new ArchivedClaimRecord(
                new ClaimRecord(
                        claim.claimId(), claim.opId(), claim.playerUuid(), claim.loungeType(),
                        claim.sourceKind(), archivedState, claim.amountMinor(), claim.payload(),
                        claim.attempts(), claim.nextRetryMs(), claim.createdAtMs(), claim.updatedAtMs()),
                rs.getLong("archived_at_ms"),
                rs.getString("archive_reason"));
    }

    // ---- Pending Ops (Crash-safe Escrow / Refund Recovery) ----

    public void upsertPendingOp(PendingOpRecord op) throws IOException {
        Objects.requireNonNull(op, "op");
        inWriteTransaction(conn -> {
            String sql = """
                    INSERT INTO lounge_pending_ops(
                      op_id, kind, player_uuid, opponent_uuid, amount_minor, hold_op_id, payload, attempts, next_retry_ms, created_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT(op_id) DO UPDATE SET
                      attempts = excluded.attempts,
                      next_retry_ms = excluded.next_retry_ms,
                      hold_op_id = excluded.hold_op_id,
                      payload = excluded.payload
                    """;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, op.opId());
                ps.setString(2, op.kind().name());
                ps.setString(3, op.playerUuid().toString());
                ps.setString(4, op.opponentUuid().toString());
                ps.setLong(5, op.amountMinor());
                ps.setString(6, op.holdOpId());
                ps.setString(7, op.payload());
                ps.setInt(8, op.attempts());
                ps.setLong(9, op.nextRetryMs());
                ps.setLong(10, op.createdAtMs());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public List<PendingOpRecord> listDuePendingOps(long nowMs) throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_pending_ops WHERE next_retry_ms <= ? ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, nowMs);
                try (ResultSet rs = ps.executeQuery()) {
                    List<PendingOpRecord> out = new ArrayList<>();
                    while (rs.next()) {
                        out.add(readPendingOp(rs));
                    }
                    return List.copyOf(out);
                }
            }
        });
    }

    public List<PendingOpRecord> listAllPendingOps() throws IOException {
        return inRead(conn -> {
            String sql = "SELECT * FROM lounge_pending_ops ORDER BY created_at_ms ASC";
            try (PreparedStatement ps = conn.prepareStatement(sql);
                    ResultSet rs = ps.executeQuery()) {
                List<PendingOpRecord> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(readPendingOp(rs));
                }
                return List.copyOf(out);
            }
        });
    }

    public boolean bumpPendingOpRetry(String opId, int attempts, long nextRetryMs) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            String sql = "UPDATE lounge_pending_ops SET attempts = ?, next_retry_ms = ? WHERE op_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setInt(1, attempts);
                ps.setLong(2, nextRetryMs);
                ps.setString(3, opId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean deletePendingOp(String opId) throws IOException {
        Objects.requireNonNull(opId, "opId");
        return inWriteTransaction(conn -> {
            String sql = "DELETE FROM lounge_pending_ops WHERE op_id = ?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, opId);
                return ps.executeUpdate() > 0;
            }
        });
    }

    /**
     * Drains the single DB lane (all queued writes complete) and only then closes the connection.
     * Idempotent. Must not hold the DB monitor while awaiting, or queued tasks could never run.
     */
    @Override
    public void close() throws IOException {
        synchronized (this) {
            if (closed) {
                return;
            }
        }
        closeFinancialGate();
        dbExecutor.shutdown();
        if (Thread.currentThread().getName().equals("fugu-lounge-db")) {
            // Called from the DB lane itself: queued work is behind us; do not self-deadlock.
        } else {
            try {
                if (!dbExecutor.awaitTermination(30L, TimeUnit.SECONDS)) {
                    dbExecutor.shutdownNow();
                    dbExecutor.awaitTermination(5L, TimeUnit.SECONDS);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                dbExecutor.shutdownNow();
            }
        }
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            acceptingFinancialOps = false;
            try {
                connection.close();
            } catch (SQLException ex) {
                throw new IOException("failed to close lounge db", ex);
            }
        }
    }

    /** Alias of {@link #close()}: drains unprocessed writes before closing the connection. */
    public void shutdown() throws IOException {
        close();
    }

    private synchronized <T> T inWriteTransaction(SqlWork<T> work) throws IOException {
        ensureOpen();
        boolean committed = false;
        try {
            try (Statement st = connection.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
            }
            T result = work.run(connection);
            try (Statement st = connection.createStatement()) {
                st.execute("COMMIT");
            }
            committed = true;
            return result;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = connection.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            if (ex instanceof SQLException sqlEx && isDbFailure(sqlEx)) {
                markDbFailure("write:" + sqlEx.getClass().getSimpleName());
            }
            throw new IOException("sqlite write transaction failed", ex);
        }
    }

    private synchronized <T> T inRead(SqlWork<T> work) throws IOException {
        ensureOpen();
        try {
            return work.run(connection);
        } catch (SQLException | RuntimeException ex) {
            if (ex instanceof SQLException sqlEx && isDbFailure(sqlEx)) {
                markDbFailure("read:" + sqlEx.getClass().getSimpleName());
            }
            throw new IOException("sqlite read failed", ex);
        }
    }

    /** Connection/disk-level failures close the financial gate; plain constraint violations do not. */
    static boolean isDbFailure(SQLException ex) {
        if (ex == null) {
            return false;
        }
        int baseCode = ex.getErrorCode() & 0xFF;
        // SQLITE_BUSY(5) / READONLY(8) / IOERR(10) / FULL(13) / CANTOPEN(14) / PROTOCOL(15) / NOTADB(26)
        if (baseCode == 5 || baseCode == 8 || baseCode == 10 || baseCode == 13
                || baseCode == 14 || baseCode == 15 || baseCode == 26) {
            return true;
        }
        String msg = ex.getMessage() == null ? "" : ex.getMessage().toLowerCase(java.util.Locale.ROOT);
        return msg.contains("locked")
                || msg.contains("disk")
                || msg.contains("corrupt")
                || msg.contains("ioerr")
                || msg.contains("ioerror")
                || msg.contains("readonly")
                || msg.contains("cantopen")
                || msg.contains("unable to open")
                || msg.contains("not a database")
                || msg.contains("protocol")
                || msg.contains("busy")
                || msg.contains("full")
                || msg.contains("closed")
                || msg.contains("not open");
    }

    private void ensureOpen() throws IOException {
        if (closed) {
            throw new IOException("lounge db is closed");
        }
    }

    private static InstallationRecord readInstallation(ResultSet rs) throws SQLException {
        return new InstallationRecord(
                rs.getString("id"),
                LoungeType.valueOf(rs.getString("type")),
                UUID.fromString(rs.getString("owner_uuid")),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                Facing.valueOf(rs.getString("facing")),
                FeltTheme.parse(rs.getString("felt_theme")),
                rs.getInt("lamp_enabled") != 0,
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static StatsRecord readStats(ResultSet rs) throws SQLException {
        return new StatsRecord(
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("player_name"),
                rs.getInt("billiards_games"),
                rs.getInt("billiards_wins"),
                rs.getInt("billiards_8ball_wins"),
                rs.getInt("billiards_9ball_wins"),
                rs.getInt("billiards_runouts"),
                rs.getInt("darts_games"),
                rs.getInt("darts_wins"),
                rs.getInt("darts_best_countup"),
                rs.getInt("darts_180_count"),
                rs.getInt("darts_bulls_count"),
                rs.getLong("wager_net_minor"),
                rs.getLong("updated_at_ms"),
                rs.getInt("uno_wins"),
                rs.getInt("daifugo_wins"),
                rs.getInt("old_maid_wins"),
                rs.getInt("sevens_wins"),
                rs.getInt("speed_wins"),
                rs.getInt("poker_wins"),
                rs.getInt("poker_hands_won"),
                rs.getInt("card_games_played"),
                rs.getLong("card_wager_net_minor"),
                rs.getInt("roulette_spins"),
                rs.getInt("roulette_wins"),
                rs.getLong("roulette_best_payout_minor"),
                rs.getLong("roulette_net_minor"),
                rs.getInt("blackjack_hands"),
                rs.getInt("blackjack_wins"),
                rs.getInt("blackjack_naturals"),
                rs.getLong("blackjack_net_minor"),
                colInt(rs, "cointoss_games"),
                colInt(rs, "cointoss_wins"),
                colLong(rs, "cointoss_net_minor"),
                colInt(rs, "chinchiro_games"),
                colInt(rs, "chinchiro_wins"),
                colLong(rs, "chinchiro_net_minor"),
                colInt(rs, "lifegame_games"),
                colInt(rs, "lifegame_wins"),
                colLong(rs, "lifegame_best_asset"),
                colLong(rs, "lifegame_net_minor"));
    }

    private static int colInt(ResultSet rs, String column) throws SQLException {
        try {
            return rs.getInt(column);
        } catch (SQLException ex) {
            return 0;
        }
    }

    private static long colLong(ResultSet rs, String column) throws SQLException {
        try {
            return rs.getLong(column);
        } catch (SQLException ex) {
            return 0L;
        }
    }

    private static void bindWagerTx(PreparedStatement ps, WagerTxRecord rec) throws SQLException {
        ps.setString(1, rec.txId());
        ps.setString(2, rec.matchId().toString());
        ps.setString(3, rec.playerUuid().toString());
        ps.setString(4, rec.opponentUuid().toString());
        ps.setString(5, rec.kind());
        ps.setString(6, rec.currencyId());
        ps.setLong(7, rec.amountMinor());
        ps.setString(8, rec.holdOpId());
        ps.setString(9, rec.holdStep());
        ps.setString(10, rec.idempotencyKey());
        ps.setString(11, rec.state().name());
        ps.setString(12, rec.payload());
        ps.setInt(13, rec.attempts());
        ps.setLong(14, rec.nextRetryMs());
        ps.setLong(15, rec.createdAtMs());
        ps.setLong(16, rec.updatedAtMs());
    }

    private static WagerTxRecord readWagerTx(ResultSet rs) throws SQLException {
        return new WagerTxRecord(
                rs.getString("tx_id"),
                UUID.fromString(rs.getString("match_id")),
                UUID.fromString(rs.getString("player_uuid")),
                UUID.fromString(rs.getString("opponent_uuid")),
                rs.getString("kind"),
                rs.getString("currency_id"),
                rs.getLong("amount_minor"),
                rs.getString("hold_op_id"),
                rs.getString("hold_step"),
                rs.getString("idempotency_key"),
                WagerTxState.valueOf(rs.getString("state")),
                rs.getString("payload"),
                rs.getInt("attempts"),
                rs.getLong("next_retry_ms"),
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static void bindWagerLeg(PreparedStatement ps, WagerLegRecord rec) throws SQLException {
        ps.setString(1, rec.legId());
        ps.setString(2, rec.txId());
        ps.setString(3, rec.matchId().toString());
        ps.setString(4, rec.playerUuid().toString());
        ps.setString(5, rec.opponentUuid().toString());
        ps.setString(6, rec.legKind());
        ps.setLong(7, rec.amountMinor());
        ps.setString(8, rec.holdOpId());
        ps.setString(9, rec.dependsOnHoldOpId());
        ps.setString(10, rec.dependsOnLegId());
        ps.setString(11, rec.idempotencyKey());
        ps.setString(12, rec.step());
        ps.setString(13, rec.state().name());
        ps.setString(14, rec.payload());
        ps.setInt(15, rec.attempts());
        ps.setLong(16, rec.nextRetryMs());
        ps.setLong(17, rec.createdAtMs());
        ps.setLong(18, rec.updatedAtMs());
    }

    private static WagerLegRecord readWagerLeg(ResultSet rs) throws SQLException {
        return new WagerLegRecord(
                rs.getString("leg_id"),
                rs.getString("tx_id"),
                UUID.fromString(rs.getString("match_id")),
                UUID.fromString(rs.getString("player_uuid")),
                UUID.fromString(rs.getString("opponent_uuid")),
                rs.getString("leg_kind"),
                rs.getLong("amount_minor"),
                rs.getString("hold_op_id"),
                rs.getString("depends_on_hold_op_id"),
                rs.getString("depends_on_leg_id"),
                rs.getString("idempotency_key"),
                rs.getString("step"),
                WagerLegState.valueOf(rs.getString("state")),
                rs.getString("payload"),
                rs.getInt("attempts"),
                rs.getLong("next_retry_ms"),
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static void bindClaim(PreparedStatement ps, ClaimRecord rec) throws SQLException {
        ps.setString(1, rec.claimId());
        ps.setString(2, rec.opId().toString());
        ps.setString(3, rec.playerUuid().toString());
        ps.setString(4, rec.loungeType() == null ? "" : rec.loungeType().name());
        ps.setString(5, rec.sourceKind().name());
        ps.setString(6, rec.state().name());
        ps.setLong(7, rec.amountMinor());
        ps.setString(8, rec.payload());
        ps.setInt(9, rec.attempts());
        ps.setLong(10, rec.nextRetryMs());
        ps.setLong(11, rec.createdAtMs());
        ps.setLong(12, rec.updatedAtMs());
    }

    private static ClaimRecord readClaim(ResultSet rs) throws SQLException {
        String typeRaw = rs.getString("lounge_type");
        LoungeType type = null;
        if (typeRaw != null && !typeRaw.isBlank()) {
            try {
                type = LoungeType.valueOf(typeRaw.trim());
            } catch (IllegalArgumentException ignored) {
                type = null;
            }
        }
        return new ClaimRecord(
                rs.getString("claim_id"),
                UUID.fromString(rs.getString("op_id")),
                UUID.fromString(rs.getString("player_uuid")),
                type,
                ClaimSourceKind.valueOf(rs.getString("source_kind")),
                ClaimState.valueOf(rs.getString("state")),
                rs.getLong("amount_minor"),
                rs.getString("payload"),
                rs.getInt("attempts"),
                rs.getLong("next_retry_ms"),
                rs.getLong("created_at_ms"),
                rs.getLong("updated_at_ms"));
    }

    private static PendingOpRecord readPendingOp(ResultSet rs) throws SQLException {
        return new PendingOpRecord(
                rs.getString("op_id"),
                PendingOpKind.valueOf(rs.getString("kind")),
                UUID.fromString(rs.getString("player_uuid")),
                UUID.fromString(rs.getString("opponent_uuid")),
                rs.getLong("amount_minor"),
                rs.getString("hold_op_id"),
                rs.getString("payload"),
                rs.getInt("attempts"),
                rs.getLong("next_retry_ms"),
                rs.getLong("created_at_ms"));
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
                throw new SQLException("missing PRAGMA user_version result");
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
                if (rows == 1 && "ok".equalsIgnoreCase(result == null ? "" : result.trim())) {
                    ok = true;
                } else {
                    ok = false;
                }
            }
            return rows == 1 && ok;
        } catch (SQLException ex) {
            return false;
        }
    }

    private static void ensureCardStatsColumns(Connection conn) throws SQLException {
        Set<String> existing = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(lounge_stats)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                if (col != null) {
                    existing.add(col.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        String[] cardColumns = {
            "uno_wins",
            "daifugo_wins",
            "old_maid_wins",
            "sevens_wins",
            "speed_wins",
            "poker_wins",
            "poker_hands_won",
            "card_games_played",
            "card_wager_net_minor"
        };
        List<String> missing = new ArrayList<>();
        for (String col : cardColumns) {
            if (!existing.contains(col)) {
                missing.add(col);
            }
        }
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String col : missing) {
                    st.execute("ALTER TABLE lounge_stats ADD COLUMN " + col + " INTEGER NOT NULL DEFAULT 0");
                }
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_cards ON lounge_stats(uno_wins DESC, card_games_played ASC)");
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_poker ON lounge_stats(poker_wins DESC, poker_hands_won DESC)");
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void ensureRouletteSchema(Connection conn) throws SQLException {
        Set<String> existing = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(lounge_stats)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                if (col != null) {
                    existing.add(col.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        String[] rouletteColumns = {
            "roulette_spins",
            "roulette_wins",
            "roulette_best_payout_minor",
            "roulette_net_minor"
        };
        List<String> missing = new ArrayList<>();
        for (String col : rouletteColumns) {
            if (!existing.contains(col)) {
                missing.add(col);
            }
        }
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String col : missing) {
                    st.execute("ALTER TABLE lounge_stats ADD COLUMN " + col + " INTEGER NOT NULL DEFAULT 0");
                }
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_roulette ON lounge_stats(roulette_wins DESC, roulette_spins ASC)");
                st.execute("""
                        CREATE TABLE IF NOT EXISTS lounge_roulette_daily_wager(
                          player_uuid TEXT NOT NULL,
                          day_key TEXT NOT NULL,
                          wagered_minor INTEGER NOT NULL DEFAULT 0,
                          updated_at_ms INTEGER NOT NULL,
                          PRIMARY KEY(player_uuid, day_key))
                        """);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void ensureBlackjackSchema(Connection conn) throws SQLException {
        Set<String> existing = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(lounge_stats)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                if (col != null) {
                    existing.add(col.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        String[] blackjackColumns = {
            "blackjack_hands",
            "blackjack_wins",
            "blackjack_naturals",
            "blackjack_net_minor",
            "cointoss_games",
            "cointoss_wins",
            "cointoss_net_minor",
            "chinchiro_games",
            "chinchiro_wins",
            "chinchiro_net_minor"
        };
        List<String> missing = new ArrayList<>();
        for (String col : blackjackColumns) {
            if (!existing.contains(col)) {
                missing.add(col);
            }
        }
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String col : missing) {
                    st.execute("ALTER TABLE lounge_stats ADD COLUMN " + col + " INTEGER NOT NULL DEFAULT 0");
                }
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_blackjack ON lounge_stats(blackjack_wins DESC, blackjack_hands ASC)");
                st.execute("""
                        CREATE TABLE IF NOT EXISTS lounge_blackjack_daily_wager(
                          player_uuid TEXT NOT NULL,
                          day_key TEXT NOT NULL,
                          wagered_minor INTEGER NOT NULL DEFAULT 0,
                          updated_at_ms INTEGER NOT NULL,
                          PRIMARY KEY(player_uuid, day_key))
                        """);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void ensureLane0ASchema(Connection conn) throws SQLException {
        Set<String> existing = new HashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(lounge_stats)")) {
            while (rs.next()) {
                String col = rs.getString("name");
                if (col != null) {
                    existing.add(col.toLowerCase(java.util.Locale.ROOT));
                }
            }
        }
        String[] lane0aColumns = {
            "cointoss_games",
            "cointoss_wins",
            "cointoss_net_minor",
            "chinchiro_games",
            "chinchiro_wins",
            "chinchiro_net_minor",
            "lifegame_games",
            "lifegame_wins",
            "lifegame_best_asset",
            "lifegame_net_minor"
        };
        List<String> missing = new ArrayList<>();
        for (String col : lane0aColumns) {
            if (!existing.contains(col)) {
                missing.add(col);
            }
        }
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String col : missing) {
                    st.execute("ALTER TABLE lounge_stats ADD COLUMN " + col + " INTEGER NOT NULL DEFAULT 0");
                }
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_cointoss ON lounge_stats(cointoss_wins DESC, cointoss_games ASC)");
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_chinchiro ON lounge_stats(chinchiro_wins DESC, chinchiro_games ASC)");
                st.execute("CREATE INDEX IF NOT EXISTS lounge_stats_lifegame ON lounge_stats(lifegame_wins DESC, lifegame_games ASC)");
                for (String ddl : SCHEMA_V1_DDL) {
                    if (ddl.contains("lounge_wager_tx") || ddl.contains("lounge_wager_legs")
                            || ddl.contains("lounge_claims")) {
                        st.execute(ddl);
                    }
                }
                st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
        }
    }

    private static void createSchemaLatest(Connection conn) throws SQLException {
        boolean committed = false;
        try {
            try (Statement st = conn.createStatement()) {
                st.execute("BEGIN IMMEDIATE");
                for (String ddl : SCHEMA_V1_DDL) {
                    st.execute(ddl);
                }
                st.execute("PRAGMA user_version = " + SCHEMA_VERSION);
                st.execute("COMMIT");
            }
            committed = true;
        } catch (SQLException | RuntimeException ex) {
            if (!committed) {
                try (Statement st = conn.createStatement()) {
                    st.execute("ROLLBACK");
                } catch (SQLException ignored) {
                }
            }
            throw ex;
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

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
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
}
