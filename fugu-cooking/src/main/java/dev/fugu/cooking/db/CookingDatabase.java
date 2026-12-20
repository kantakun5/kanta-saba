package dev.fugu.cooking.db;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.UtensilType;
import dev.fugu.cooking.core.CookingRank;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Thread-safe SQLite store ({@code plugins/FuguCooking/cooking.db}) enforcing WAL,
 * {@code synchronous=FULL}, {@code foreign_keys=ON}, and startup {@code integrity_check}.
 */
public final class CookingDatabase implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(CookingDatabase.class.getName());

    public record DexEntry(
            String playerUuid, String dishId, int bestStars, int cookCount, long firstCookedAtMs) {}

    public record ProfileRow(
            String playerUuid,
            long xp,
            int rankLevel,
            boolean minigameEnabled,
            Set<String> claimedMilestones,
            String title,
            String dailyBonusDay,
            long updatedAtMs,
            int threeStarCooks,
            int feastGuestsServed,
            Set<String> masteredStations) {

        public ProfileRow {
            claimedMilestones = claimedMilestones == null ? Set.of() : Set.copyOf(claimedMilestones);
            masteredStations = masteredStations == null ? Set.of() : Set.copyOf(masteredStations);
            threeStarCooks = Math.max(0, threeStarCooks);
            feastGuestsServed = Math.max(0, feastGuestsServed);
        }

        /** Backwards-compatible pre-B-185 constructor (journal counters default to empty). */
        public ProfileRow(
                String playerUuid,
                long xp,
                int rankLevel,
                boolean minigameEnabled,
                Set<String> claimedMilestones,
                String title,
                String dailyBonusDay,
                long updatedAtMs) {
            this(playerUuid, xp, rankLevel, minigameEnabled, claimedMilestones, title, dailyBonusDay,
                    updatedAtMs, 0, 0, Set.of());
        }

        public boolean hasClaimedMilestone(String milestoneId) {
            return claimedMilestones != null && claimedMilestones.contains(milestoneId);
        }

        public boolean hasMasteredStation(DishStation station) {
            return station != null && masteredStations != null && masteredStations.contains(station.name());
        }
    }

    public record PlacedFeastRow(
            String id,
            String world,
            int x,
            int y,
            int z,
            float yaw,
            String ownerUuid,
            String ownerName,
            String dishId,
            String displayName,
            int stars,
            int servingsLeft,
            int maxServings,
            String vesselKey,
            String fishCredit,
            String fishHabitat,
            String aiComboHash,
            List<String> eaters,
            long placedAtMs,
            List<BuffSpec> buffs,
            boolean satiety,
            boolean bizarre,
            String aiComment,
            String visualId) {

        public PlacedFeastRow {
            buffs = buffs == null ? List.of() : List.copyOf(buffs);
            aiComment = Objects.requireNonNullElse(aiComment, "");
            visualId = Objects.requireNonNullElse(visualId, "");
        }

        /** Backwards-compatible pre-B-240 constructor (visualId defaults to empty). */
        public PlacedFeastRow(
                String id,
                String world,
                int x,
                int y,
                int z,
                float yaw,
                String ownerUuid,
                String ownerName,
                String dishId,
                String displayName,
                int stars,
                int servingsLeft,
                int maxServings,
                String vesselKey,
                String fishCredit,
                String fishHabitat,
                String aiComboHash,
                List<String> eaters,
                long placedAtMs,
                List<BuffSpec> buffs,
                boolean satiety,
                boolean bizarre,
                String aiComment) {
            this(
                    id, world, x, y, z, yaw, ownerUuid, ownerName, dishId, displayName, stars,
                    servingsLeft, maxServings, vesselKey, fishCredit, fishHabitat, aiComboHash,
                    eaters, placedAtMs, buffs, satiety, bizarre, aiComment, "");
        }

        public PlacedFeastRow(
                String id,
                String world,
                int x,
                int y,
                int z,
                float yaw,
                String ownerUuid,
                String ownerName,
                String dishId,
                String displayName,
                int stars,
                int servingsLeft,
                int maxServings,
                String vesselKey,
                String fishCredit,
                String fishHabitat,
                String aiComboHash,
                List<String> eaters,
                long placedAtMs) {
            this(
                    id,
                    world,
                    x,
                    y,
                    z,
                    yaw,
                    ownerUuid,
                    ownerName,
                    dishId,
                    displayName,
                    stars,
                    servingsLeft,
                    maxServings,
                    vesselKey,
                    fishCredit,
                    fishHabitat,
                    aiComboHash,
                    eaters,
                    placedAtMs,
                    List.of(),
                    false,
                    false,
                    "",
                    "");
        }
    }

    public record PendingDeliveryRow(
            String id,
            String playerUuid,
            String itemKind,
            String itemId,
            int amount,
            long coinsPaid,
            long createdAtMs,
            int deliveredCount) {

        public PendingDeliveryRow {
            deliveredCount = Math.max(0, deliveredCount);
        }

        /** Backwards-compatible constructor: {@code deliveredCount} defaults to 0. */
        public PendingDeliveryRow(
                String id,
                String playerUuid,
                String itemKind,
                String itemId,
                int amount,
                long coinsPaid,
                long createdAtMs) {
            this(id, playerUuid, itemKind, itemId, amount, coinsPaid, createdAtMs, 0);
        }
    }

    /**
     * One item destined for the durable pending-delivery outbox (R2-P1-2). {@code kind} maps to
     * {@code pending_deliveries.item_kind} and {@code itemId} to {@code item_id}.
     */
    public record OutboxEntry(UUID playerUuid, String kind, String itemId, int amount) {}

    /** Result of a single-transaction outbox operation (R2-P1-2 / R2-P2-2). */
    public record OutboxCommitResult(boolean committed, List<Long> deliveryIds) {
        public OutboxCommitResult {
            deliveryIds = deliveryIds == null ? List.of() : List.copyOf(deliveryIds);
        }
    }

    /**
     * Result of a single-transaction deterministic-id batch insert (R3-P1-2). {@code deliveryIds}
     * holds the stable {@code batchKey:index} ids in entry order.
     */
    public record AtomicPendingBatchResult(boolean committed, List<String> deliveryIds) {
        public AtomicPendingBatchResult {
            deliveryIds = deliveryIds == null ? List.of() : List.copyOf(deliveryIds);
        }
    }

    /**
     * Test-only fault-injection hook invoked between the two statements of the single-transaction
     * delete/outbox methods, so tests can raise a genuine {@link RuntimeException} on a real
     * connection and verify rollback + autoCommit restoration (R2-P2-2).
     */
    @FunctionalInterface
    public interface TxHook {
        void beforeSecondStatement() throws SQLException;
    }

    public record PlacedSkilletRow(
            String id, String world, int x, int y, int z, float yaw, String ownerUuid, long placedAtMs) {}

    public record PlantedCropRow(
            String id,
            String world,
            int x,
            int y,
            int z,
            String cropType,
            int stage,
            String ownerUuid,
            long plantedAtMs,
            long nextGrowAtMs) {}

    /**
     * One placed utensil station (B-185 v2). {@code stationType} is the
     * {@link DishStation#name()} (e.g. {@code SMOKER_HEARTH}); see the overload below.
     */
    public record PlacedStationRow(
            String id,
            String stationType,
            String world,
            int x,
            int y,
            int z,
            float yaw,
            String ownerUuid,
            long placedAtMs) {

        public PlacedStationRow(
                String id,
                DishStation stationType,
                String world,
                int x,
                int y,
                int z,
                float yaw,
                String ownerUuid,
                long placedAtMs) {
            this(id,
                    stationType == null ? DishStation.CAULDRON.name() : stationType.name(),
                    world, x, y, z, yaw, ownerUuid, placedAtMs);
        }

        /** Convenience overload storing the utensil's station name (e.g. IRON_SKILLET -&gt; SKILLET). */
        public PlacedStationRow(
                String id,
                UtensilType utensilType,
                String world,
                int x,
                int y,
                int z,
                float yaw,
                String ownerUuid,
                long placedAtMs) {
            this(id,
                    utensilType == null ? DishStation.CAULDRON.name() : utensilType.station().name(),
                    world, x, y, z, yaw, ownerUuid, placedAtMs);
        }

        public Optional<DishStation> station() {
            if (stationType == null || stationType.isBlank()) {
                return Optional.empty();
            }
            try {
                return Optional.of(DishStation.valueOf(stationType.strip().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                return Optional.empty();
            }
        }
    }

    /** One persistent smoker-aging job (B-185 v2 §3.4). JSON payloads are opaque snapshots. */
    public record SmokerJobRow(
            String stationId,
            String ownerUuid,
            String ownerName,
            String ingredientsJson,
            String seasoningsJson,
            String fishJson,
            int rankLevel,
            long startedAtMs) {

        public SmokerJobRow {
            ownerName = Objects.requireNonNullElse(ownerName, "");
            ingredientsJson = Objects.requireNonNullElse(ingredientsJson, "[]");
            seasoningsJson = Objects.requireNonNullElse(seasoningsJson, "[]");
            fishJson = Objects.requireNonNullElse(fishJson, "{}");
        }
    }

    /** One durable pending refund obligation (B-222), retried under the same idempotency key. */
    public record PendingRefundRow(
            String idempotencyKey,
            String playerUuid,
            long coins,
            String reason,
            long createdAtMs) {

        public PendingRefundRow {
            coins = Math.max(0L, coins);
            reason = Objects.requireNonNullElse(reason, "");
        }
    }

    public record AiDailyUsageRow(String playerUuid, String dayKey, int count, long lastUsedMs) {}

    /** B-240 dish visual row ({@code dish_visuals}); {@code deleted=1} rows are tombstones. */
    public record DishVisualRow(
            String visualKey,
            String source,
            String ownerUuid,
            String ownerName,
            String dishName,
            String comboHash,
            byte[] pngBytes,
            int pngWidth,
            int pngHeight,
            String vessel,
            String vesselColor,
            String vesselRimColor,
            String fillColor,
            String voxelJson,
            int revision,
            int rerollCount,
            boolean deleted,
            long createdAtMs,
            long updatedAtMs) {

        public DishVisualRow {
            visualKey = Objects.requireNonNullElse(visualKey, "");
            source = Objects.requireNonNullElse(source, "ai");
            ownerUuid = Objects.requireNonNullElse(ownerUuid, "");
            ownerName = Objects.requireNonNullElse(ownerName, "");
            dishName = Objects.requireNonNullElse(dishName, "");
            comboHash = Objects.requireNonNullElse(comboHash, "");
            pngBytes = pngBytes == null ? new byte[0] : pngBytes.clone();
            pngWidth = Math.max(0, pngWidth);
            pngHeight = Math.max(0, pngHeight);
            vessel = Objects.requireNonNullElse(vessel, "plate");
            vesselColor = Objects.requireNonNullElse(vesselColor, "");
            vesselRimColor = Objects.requireNonNullElse(vesselRimColor, "");
            fillColor = Objects.requireNonNullElse(fillColor, "");
            voxelJson = Objects.requireNonNullElse(voxelJson, "");
            revision = Math.max(1, revision);
            rerollCount = Math.max(0, rerollCount);
        }

        @Override
        public byte[] pngBytes() {
            return pngBytes == null ? new byte[0] : pngBytes.clone();
        }

        public DishVisualRow withRevision(int newRevision) {
            return new DishVisualRow(
                    visualKey, source, ownerUuid, ownerName, dishName, comboHash, pngBytes,
                    pngWidth, pngHeight, vessel, vesselColor, vesselRimColor, fillColor,
                    voxelJson, newRevision, rerollCount, deleted, createdAtMs, updatedAtMs);
        }
    }

    /** B-240 visual-AI daily usage row ({@code ai_visual_daily_usage}). */
    public record VisualDailyUsageRow(String playerUuid, String dayKey, int count, long lastUsedMs) {}

    /** Atomic paid-overflow cooldown reservation result (P1-5). */
    public record PaidOverflowReservation(boolean reserved, long previousLastUsedMs, long cooldownRemainingMs) {}

    /** B-262 daily-request claim row ({@code daily_request_claims}); {@code status} is PENDING/COMPLETED/REFUNDED/REFUND_PENDING. */
    public record DailyRequestClaimRow(
            String dayKey,
            String playerUuid,
            String ingredientId,
            int requiredCount,
            long rewardCoins,
            String rewardSeedId,
            String status,
            long createdAtMs,
            long completedAtMs) {

        public DailyRequestClaimRow {
            dayKey = Objects.requireNonNullElse(dayKey, "");
            playerUuid = Objects.requireNonNullElse(playerUuid, "");
            ingredientId = Objects.requireNonNullElse(ingredientId, "");
            requiredCount = Math.max(1, requiredCount);
            rewardCoins = Math.max(0L, rewardCoins);
            rewardSeedId = Objects.requireNonNullElse(rewardSeedId, "");
            status = Objects.requireNonNullElse(status, STATUS_PENDING);
        }

        public static final String STATUS_PENDING = "PENDING";
        public static final String STATUS_COMPLETED = "COMPLETED";
        public static final String STATUS_REFUNDED = "REFUNDED";
        public static final String STATUS_REFUND_PENDING = "REFUND_PENDING";

        public boolean completed() {
            return STATUS_COMPLETED.equals(status);
        }

        public boolean refunded() {
            return STATUS_REFUNDED.equals(status);
        }

        public boolean pending() {
            return STATUS_PENDING.equals(status);
        }

        public boolean refundPending() {
            return STATUS_REFUND_PENDING.equals(status);
        }
    }

    /** One durable unresolved AI-overflow charge awaiting same-key reconciliation (P1-6). */
    public record PendingAiChargeRow(
            String chargeKey, String refundKey, String playerUuid, long coins, String reason, long createdAtMs) {

        public PendingAiChargeRow {
            coins = Math.max(0L, coins);
            reason = Objects.requireNonNullElse(reason, "");
        }
    }

    public enum QuotaDenyReason {
        NONE,
        COOLDOWN,
        DAILY_LIMIT
    }

    public record QuotaCheckResult(
            boolean allowed, QuotaDenyReason denyReason, int countToday, int remainingToday, long retryAfterMs) {}

    private static final String[] DDL = {
        """
        CREATE TABLE IF NOT EXISTS cook_dex(
          player_uuid TEXT NOT NULL,
          dish_id TEXT NOT NULL,
          best_stars INTEGER NOT NULL,
          cook_count INTEGER NOT NULL,
          first_cooked_at INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, dish_id))
        """,
        """
        CREATE TABLE IF NOT EXISTS cook_profile(
          player_uuid TEXT PRIMARY KEY,
          xp INTEGER NOT NULL,
          rank_level INTEGER NOT NULL,
          minigame_enabled INTEGER NOT NULL,
          claimed_milestones TEXT NOT NULL,
          title TEXT NOT NULL,
          daily_bonus_day TEXT NOT NULL,
          updated_at INTEGER NOT NULL,
          three_star_cooks INTEGER NOT NULL DEFAULT 0,
          feast_guests_served INTEGER NOT NULL DEFAULT 0,
          mastered_stations TEXT NOT NULL DEFAULT '')
        """,
        """
        CREATE TABLE IF NOT EXISTS placed_feasts(
          id TEXT PRIMARY KEY,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          yaw REAL NOT NULL,
          owner_uuid TEXT NOT NULL,
          owner_name TEXT NOT NULL,
          dish_id TEXT NOT NULL,
          display_name TEXT NOT NULL,
          stars INTEGER NOT NULL,
          servings_left INTEGER NOT NULL,
          max_servings INTEGER NOT NULL,
          vessel_key TEXT NOT NULL,
          fish_credit TEXT NOT NULL,
          fish_habitat TEXT NOT NULL,
          ai_combo_hash TEXT NOT NULL,
          eaters_json TEXT NOT NULL,
          placed_at INTEGER NOT NULL,
          buffs_json TEXT NOT NULL DEFAULT '[]',
          satiety INTEGER NOT NULL DEFAULT 0,
          bizarre INTEGER NOT NULL DEFAULT 0,
          ai_comment TEXT NOT NULL DEFAULT '',
          visual_id TEXT NOT NULL DEFAULT '')
        """,
        """
        CREATE TABLE IF NOT EXISTS pending_deliveries(
          id TEXT PRIMARY KEY,
          player_uuid TEXT NOT NULL,
          item_kind TEXT NOT NULL,
          item_id TEXT NOT NULL,
          amount INTEGER NOT NULL,
          coins_paid INTEGER NOT NULL,
          created_at INTEGER NOT NULL,
          delivered_count INTEGER NOT NULL DEFAULT 0)
        """,
        """
        CREATE TABLE IF NOT EXISTS pending_delivery_seq(
          k INTEGER PRIMARY KEY CHECK(k = 1),
          last_id INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS placed_skillets(
          id TEXT PRIMARY KEY,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          yaw REAL NOT NULL,
          owner_uuid TEXT NOT NULL,
          placed_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS planted_crops(
          id TEXT PRIMARY KEY,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          crop_type TEXT NOT NULL,
          stage INTEGER NOT NULL,
          owner_uuid TEXT NOT NULL,
          planted_at INTEGER NOT NULL,
          next_grow_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS ai_recipes(
          combo_hash TEXT PRIMARY KEY,
          station TEXT NOT NULL,
          ingredients_json TEXT NOT NULL,
          display_name TEXT NOT NULL,
          comment TEXT NOT NULL,
          synergy INTEGER NOT NULL,
          vessel TEXT NOT NULL,
          bizarre INTEGER NOT NULL,
          buffs_json TEXT NOT NULL,
          discoverer_uuid TEXT NOT NULL,
          discoverer_name TEXT NOT NULL,
          times_cooked INTEGER NOT NULL,
          created_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS ai_daily_usage(
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          count INTEGER NOT NULL,
          last_used_ms INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, day_key))
        """,
        "CREATE INDEX IF NOT EXISTS idx_feasts_owner ON placed_feasts(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_feasts_world ON placed_feasts(world, x, y, z)",
        "CREATE INDEX IF NOT EXISTS idx_skillets_owner ON placed_skillets(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_skillets_world ON placed_skillets(world, x, y, z)",
        "CREATE INDEX IF NOT EXISTS idx_crops_owner ON planted_crops(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_crops_world ON planted_crops(world, x, y, z)",
        "CREATE INDEX IF NOT EXISTS idx_crops_due ON planted_crops(next_grow_at)",
        "CREATE INDEX IF NOT EXISTS idx_ai_recipes_created ON ai_recipes(created_at DESC)",
        "CREATE INDEX IF NOT EXISTS idx_pending_deliveries_player ON pending_deliveries(player_uuid, created_at ASC)",
        """
        CREATE TABLE IF NOT EXISTS placed_stations(
          id TEXT PRIMARY KEY,
          station_type TEXT NOT NULL,
          world TEXT NOT NULL,
          x INTEGER NOT NULL,
          y INTEGER NOT NULL,
          z INTEGER NOT NULL,
          yaw REAL NOT NULL,
          owner_uuid TEXT NOT NULL,
          placed_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS smoker_jobs(
          station_id TEXT PRIMARY KEY,
          owner_uuid TEXT NOT NULL,
          owner_name TEXT NOT NULL,
          ingredients_json TEXT NOT NULL,
          seasonings_json TEXT NOT NULL,
          fish_json TEXT NOT NULL,
          rank_level INTEGER NOT NULL,
          started_at_ms INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS pending_refunds(
          idempotency_key TEXT PRIMARY KEY,
          player_uuid TEXT NOT NULL,
          coins INTEGER NOT NULL,
          reason TEXT NOT NULL,
          created_at INTEGER NOT NULL)
        """,
        """
        CREATE TABLE IF NOT EXISTS pending_ai_charges(
          charge_key TEXT PRIMARY KEY,
          refund_key TEXT NOT NULL,
          player_uuid TEXT NOT NULL,
          coins INTEGER NOT NULL,
          reason TEXT NOT NULL,
          created_at INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS idx_placed_stations_owner ON placed_stations(owner_uuid, station_type)",
        "CREATE INDEX IF NOT EXISTS idx_placed_stations_world ON placed_stations(world, x, y, z)",
        "CREATE INDEX IF NOT EXISTS idx_smoker_jobs_owner ON smoker_jobs(owner_uuid)",
        "CREATE INDEX IF NOT EXISTS idx_pending_refunds_player ON pending_refunds(player_uuid, created_at ASC)",
        "CREATE INDEX IF NOT EXISTS idx_pending_ai_charges_player ON pending_ai_charges(player_uuid, created_at ASC)",
        """
        CREATE TABLE IF NOT EXISTS dish_visuals(
          visual_key TEXT PRIMARY KEY,
          source TEXT NOT NULL,
          owner_uuid TEXT NOT NULL DEFAULT '',
          owner_name TEXT NOT NULL DEFAULT '',
          dish_name TEXT NOT NULL DEFAULT '',
          combo_hash TEXT NOT NULL DEFAULT '',
          png_bytes BLOB NOT NULL,
          png_width INTEGER NOT NULL,
          png_height INTEGER NOT NULL,
          vessel TEXT NOT NULL DEFAULT 'plate',
          vessel_color TEXT NOT NULL DEFAULT '#E6DFD3',
          vessel_rim_color TEXT NOT NULL DEFAULT '#B8AD9E',
          fill_color TEXT NOT NULL DEFAULT '',
          voxel_json TEXT NOT NULL DEFAULT '',
          revision INTEGER NOT NULL DEFAULT 1,
          reroll_count INTEGER NOT NULL DEFAULT 0,
          deleted INTEGER NOT NULL DEFAULT 0,
          created_at INTEGER NOT NULL,
          updated_at INTEGER NOT NULL)
        """,
        "CREATE INDEX IF NOT EXISTS idx_dish_visuals_owner ON dish_visuals(owner_uuid, source, deleted)",
        "CREATE INDEX IF NOT EXISTS idx_dish_visuals_combo ON dish_visuals(combo_hash, deleted)",
        """
        CREATE TABLE IF NOT EXISTS ai_visual_daily_usage(
          player_uuid TEXT NOT NULL,
          day_key TEXT NOT NULL,
          count INTEGER NOT NULL,
          last_used_ms INTEGER NOT NULL,
          PRIMARY KEY(player_uuid, day_key))
        """,
        """
        CREATE TABLE IF NOT EXISTS daily_request_claims(
          day_key TEXT NOT NULL,
          player_uuid TEXT NOT NULL,
          ingredient_id TEXT NOT NULL,
          required_count INTEGER NOT NULL,
          reward_coins INTEGER NOT NULL,
          reward_seed_id TEXT NOT NULL,
          status TEXT NOT NULL,
          created_at_ms INTEGER NOT NULL,
          completed_at_ms INTEGER NOT NULL DEFAULT 0,
          PRIMARY KEY(day_key, player_uuid))
        """
    };

    /** Default journal line count at which successful pending-row deletes trigger compaction (R3-P2-1). */
    public static final int DEFAULT_JOURNAL_COMPACT_THRESHOLD = 256;

    private final Path dbFile;
    private final Connection connection;
    private final DurabilityJournal durabilityJournal;
    /**
     * B-271 revised §8.3: operation-lifecycle journal in its own file
     * ({@code cooking-durability-ops.tsv}); assigned during construction (before the
     * connection is published) so a failed construction can release its writer lock.
     */
    private CookingOperationJournal operationJournal;
    private volatile TxHook txHook = () -> {};
    private volatile int journalCompactThreshold = DEFAULT_JOURNAL_COMPACT_THRESHOLD;
    private boolean closed;

    public CookingDatabase(Path dbFile) throws IOException {
        this.dbFile = Objects.requireNonNull(dbFile, "dbFile").toAbsolutePath();
        Path journalParent = this.dbFile.getParent();
        // Dot監査 4482520f: snapshot of history evidence BEFORE any journal/DB creation (the
        // operation journal's writer lock and SQLite both create files as a side effect).
        // A missing operation journal is a proven true first run only when none of these
        // traces exist and no pre-existing DB/legacy-journal history is present.
        Path opsJournalPath = journalParent == null
                ? Path.of(CookingOperationJournal.FILE_NAME)
                : journalParent.resolve(CookingOperationJournal.FILE_NAME);
        boolean dbWalTraceBefore = Files.exists(Path.of(this.dbFile + "-wal"))
                || Files.exists(Path.of(this.dbFile + "-shm"));
        boolean opsLockTraceBefore = Files.exists(opsJournalPath.resolveSibling(
                CookingOperationJournal.FILE_NAME + ".lock"));
        boolean opsSiblingTraceBefore = Files.exists(opsJournalPath.resolveSibling(
                CookingOperationJournal.PENDING_FILE_NAME))
                || hasSiblingFileNamePrefix(journalParent,
                        CookingOperationJournal.FILE_NAME + ".corrupt-");
        // Dot 受付c2181385 (P2): DurabilityJournal compaction's real temp name is
        // ...jsonl.compact.tmp; keep the legacy ...jsonl.tmp prefix for compatibility.
        boolean legacySiblingTraceBefore = hasSiblingFileNamePrefix(journalParent,
                        "cooking-durability-journal.jsonl.corrupt-")
                || hasSiblingFileNamePrefix(journalParent,
                        "cooking-durability-journal.jsonl.compact.tmp")
                || hasSiblingFileNamePrefix(journalParent,
                        "cooking-durability-journal.jsonl.tmp");
        this.durabilityJournal = new DurabilityJournal(
                journalParent == null
                        ? Path.of("cooking-durability-journal.jsonl")
                        : journalParent.resolve("cooking-durability-journal.jsonl"));
        boolean existedBefore = Files.exists(this.dbFile);
        if (existedBefore) {
            if (Files.isDirectory(this.dbFile)) {
                throw new IOException("cooking db path is a directory: " + this.dbFile);
            }
            if (Files.size(this.dbFile) == 0L) {
                throw new IOException("cooking db file is empty: " + this.dbFile);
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
            throw new IOException("failed to open cooking db: " + this.dbFile, ex);
        }

        try {
            // B-271 revised §8.3: separate operation journal next to the DB file.
            this.operationJournal = new CookingOperationJournal(
                    journalParent == null
                            ? Path.of(CookingOperationJournal.FILE_NAME)
                            : journalParent.resolve(CookingOperationJournal.FILE_NAME));
            configurePragmas(conn);
            if (!integrityCheckConn(conn)) {
                throw new IOException("cooking db integrity check failed: " + this.dbFile);
            }
            try (Statement st = conn.createStatement()) {
                for (String sql : DDL) {
                    st.execute(sql);
                }
            }
            migratePlacedFeastsColumns(conn);
            migrateCookProfileColumns(conn);
            migratePendingDeliveriesColumns(conn);
            this.connection = conn;
            // Dot監査 4482520f: reconcile the operation journal with canonical history before
            // anything is published — a proven true first run durably initializes it here,
            // while any pre-existing DB/legacy-journal history or sibling trace with the
            // journal missing degrades it (missing-journal) without recreating an empty file.
            reconcileOperationJournalWithCanonical(existedBefore || dbWalTraceBefore,
                    opsLockTraceBefore, opsSiblingTraceBefore, legacySiblingTraceBefore);
            // B-271 revised §8.1 startup order: both journals were strictly loaded and
            // DB integrity + schema migrations have completed before this point, and
            // compactDurabilityJournal() refuses to run while the lifecycle is blocked
            // (incomplete legacy load or degraded ops journal), so startup compaction
            // never replaces a blocked generation. Legacy compaction never touches
            // cooking-durability-ops.tsv, so retained UNKNOWN/confirmed/compensated
            // evidence there is unaffected; the plugin's retained-first retry trigger
            // runs after construction, before anything is published.
            compactDurabilityJournalSafe();
        } catch (IOException ex) {
            closeOperationJournalQuietly();
            closeQuietly(conn);
            throw ex;
        } catch (SQLException | RuntimeException ex) {
            closeOperationJournalQuietly();
            closeQuietly(conn);
            throw new IOException("failed to initialize cooking db: " + this.dbFile, ex);
        }
    }

    private static void configurePragmas(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA synchronous=FULL");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA busy_timeout=5000");
        }
    }

    private static void migratePlacedFeastsColumns(Connection conn) throws SQLException {
        Set<String> cols = new LinkedHashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(placed_feasts)")) {
            while (rs.next()) {
                String name = rs.getString("name");
                if (name != null) {
                    cols.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        try (Statement st = conn.createStatement()) {
            if (!cols.contains("buffs_json")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN buffs_json TEXT NOT NULL DEFAULT '[]'");
            }
            if (!cols.contains("satiety")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN satiety INTEGER NOT NULL DEFAULT 0");
            }
            if (!cols.contains("bizarre")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN bizarre INTEGER NOT NULL DEFAULT 0");
            }
            if (!cols.contains("ai_comment")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN ai_comment TEXT NOT NULL DEFAULT ''");
            }
            if (!cols.contains("visual_id")) {
                st.execute("ALTER TABLE placed_feasts ADD COLUMN visual_id TEXT NOT NULL DEFAULT ''");
            }
        }
    }

    /** B-185 v2: add Chef's Journal columns to pre-existing {@code cook_profile} rows (§7.2). */
    private static void migrateCookProfileColumns(Connection conn) throws SQLException {
        Set<String> cols = new LinkedHashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(cook_profile)")) {
            while (rs.next()) {
                String name = rs.getString("name");
                if (name != null) {
                    cols.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        try (Statement st = conn.createStatement()) {
            if (!cols.contains("three_star_cooks")) {
                st.execute("ALTER TABLE cook_profile ADD COLUMN three_star_cooks INTEGER NOT NULL DEFAULT 0");
            }
            if (!cols.contains("feast_guests_served")) {
                st.execute("ALTER TABLE cook_profile ADD COLUMN feast_guests_served INTEGER NOT NULL DEFAULT 0");
            }
            if (!cols.contains("mastered_stations")) {
                st.execute("ALTER TABLE cook_profile ADD COLUMN mastered_stations TEXT NOT NULL DEFAULT ''");
            }
        }
    }

    /** R2-P1-1: add {@code delivered_count} to pre-existing {@code pending_deliveries} tables. */
    private static void migratePendingDeliveriesColumns(Connection conn) throws SQLException {
        Set<String> cols = new LinkedHashSet<>();
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA table_info(pending_deliveries)")) {
            while (rs.next()) {
                String name = rs.getString("name");
                if (name != null) {
                    cols.add(name.toLowerCase(Locale.ROOT));
                }
            }
        }
        if (!cols.contains("delivered_count")) {
            try (Statement st = conn.createStatement()) {
                st.execute("ALTER TABLE pending_deliveries ADD COLUMN delivered_count INTEGER NOT NULL DEFAULT 0");
            }
        }
    }

    private static boolean integrityCheckConn(Connection conn) {
        try (Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {
            if (!rs.next()) {
                return false;
            }
            return "ok".equalsIgnoreCase(rs.getString(1));
        } catch (SQLException ex) {
            return false;
        }
    }

    private static boolean hasSiblingFileNamePrefix(Path parent, String prefix) {
        if (parent == null || !Files.isDirectory(parent)) {
            return false;
        }
        try (java.util.stream.Stream<Path> entries = Files.list(parent)) {
            return entries.anyMatch(entry -> entry.getFileName() != null
                    && entry.getFileName().toString().startsWith(prefix));
        } catch (IOException | RuntimeException ex) {
            return true; // traces cannot be ruled out: fail closed
        }
    }

    /**
     * Startup-gate reconciliation (Dot監査 4482520f), run in the constructor after both files
     * were loaded, DB integrity + schema migrations completed, and before the store is
     * published or any startup compaction runs:
     *
     * <ul>
     *   <li>operation journal degraded (incl. marker-present/journal-missing at load) or
     *       established: left exactly as loaded; never recreated or healed here.
     *   <li>operation journal missing + no marker + any history evidence — a pre-existing
     *       {@code cooking.db} (which may hold rows, sequences, and pending delivery/charge/
     *       refund obligations), recorded legacy {@code cooking-durability-journal.jsonl}
     *       entries, or pre-construction lock/tmp/corrupt sibling traces: provenance-unknown
     *       journal loss. Degrade ({@code missing-journal}) without creating an empty journal;
     *       dependent writes/compaction/confirms stay refused via
     *       {@link #isOperationLifecycleBlocked()} and only safe reads remain.
     *   <li>operation journal missing + no marker + no DB + no legacy-journal records + no
     *       traces: the proven true first run. The journal (header + INIT + force + read-back)
     *       and its bound existence marker are created durably before publication.
     * </ul>
     */
    private void reconcileOperationJournalWithCanonical(
            boolean dbExistedBefore,
            boolean opsLockTraceBefore,
            boolean opsSiblingTraceBefore,
            boolean legacySiblingTraceBefore) {
        CookingOperationJournal ops = operationJournal;
        if (ops == null || ops.isDegraded() || ops.isEstablished()) {
            return;
        }
        if (ops.fileExistedAtLoad() || ops.markerExistedAtLoad()) {
            // Unreachable today (an existing valid journal establishes at load; a missing one
            // with a marker degrades at load) — fail closed rather than guess provenance.
            ops.degradeWithReason("missing-journal");
            return;
        }
        boolean legacyHasRecords = durabilityJournal.trackedEntryCount() > 0
                || durabilityJournal.totalAppliedLines() > 0
                || durabilityJournal.maxNumericDeliveryId() > 0L;
        if (dbExistedBefore || legacyHasRecords || opsLockTraceBefore
                || opsSiblingTraceBefore || legacySiblingTraceBefore) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=OPS_JOURNAL_MISSING_WITH_HISTORY "
                    + "operation journal missing despite existing DB/legacy history; "
                    + "degrading without recreating an empty journal");
            ops.degradeWithReason("missing-journal");
            return;
        }
        ops.initializeDurably();
    }

    public Path dbFile() {
        return dbFile;
    }

    /** Append-only file journal next to the DB file (R2-P1-1 / R2-P1-3 fallback durability). */
    public DurabilityJournal durabilityJournal() {
        return durabilityJournal;
    }

    /**
     * B-271 revised §8.3: separate operation-lifecycle journal
     * ({@code cooking-durability-ops.tsv}, header {@code FUGUCOOKOPS1}). Legacy readers of
     * {@code cooking-durability-journal.jsonl} never open this file, so downgrade/compaction
     * of the legacy journal can never erase operation state recorded here.
     */
    public CookingOperationJournal operationJournal() {
        return operationJournal;
    }

    /**
     * True when ledger-dependent irreversible operations must refuse before any side effect:
     * the legacy durability load is incomplete/frozen, or the operation journal is degraded
     * (corrupt/truncated/read/identity/fsync/readback failure, writer conflict, or a missing
     * journal detected against existing DB/legacy history/marker evidence — Dot監査 4482520f).
     * Safe read-only queries are unaffected. (§8.1/§8.3, revised.) This is also the
     * FuguCookingPlugin startup publication gate (§8.7-2): the constructor has already
     * loaded both journals and checked DB integrity by the time callers consult it, and a
     * genuine first run passes.
     */
    public boolean isOperationLifecycleBlocked() {
        CookingOperationJournal ops = operationJournal;
        return durabilityJournal.isLoadIncomplete() || ops == null || ops.isDegraded();
    }

    /** Test-only: lowers/raises the auto-compaction threshold for the durability journal (R3-P2-1). */
    public void setJournalCompactThresholdForTest(int threshold) {
        this.journalCompactThreshold = threshold;
    }

    /**
     * R3-P2-1: compacts the durability journal against the live DB row sets. Lock order is
     * always CookingDatabase -&gt; DurabilityJournal (this method is synchronized on the DB and
     * {@link DurabilityJournal#compact} synchronizes on the journal).
     *
     * @return {@code true} when the journal file was replaced by its compacted form
     */
    public synchronized boolean compactDurabilityJournal() throws SQLException {
        ensureOpen();
        // B-271 (LCO01): never compact an incomplete/frozen journal generation. The journal
        // re-checks again immediately before replacement; this guard additionally keeps the
        // startup/periodic callers from even attempting compaction while incomplete.
        // B-271 revised §8.3: while the operation journal is degraded, compaction (like
        // delete/confirm) is refused as well; the legacy original stays byte-identical.
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=COMPACT_REFUSED_BLOCKED "
                    + "lifecycle blocked; keeping the original journal unchanged");
            return false;
        }
        Set<String> activeDeliveries = new HashSet<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT id FROM pending_deliveries")) {
            while (rs.next()) {
                activeDeliveries.add(rs.getString(1));
            }
        }
        Set<String> activeCharges = new HashSet<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT charge_key FROM pending_ai_charges")) {
            while (rs.next()) {
                activeCharges.add(rs.getString(1));
            }
        }
        Set<String> activeRefunds = new HashSet<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT idempotency_key FROM pending_refunds")) {
            while (rs.next()) {
                activeRefunds.add(rs.getString(1));
            }
        }
        return durabilityJournal.compact(activeDeliveries, activeCharges, activeRefunds);
    }

    /** Compaction that never fails the caller: failures are logged at WARNING (R3-P2-1). */
    private void compactDurabilityJournalSafe() {
        try {
            boolean compacted = compactDurabilityJournal();
            if (!compacted) {
                // Includes the B-271 incomplete-load refusal (already logged at SEVERE by
                // the guard/journal); record the refused startup/periodic attempt here too
                // so the caller's outcome is never mistaken for a successful compaction.
                LOGGER.log(Level.WARNING, "b271-cooking-db reason=COMPACT_DID_NOT_RUN "
                        + "incomplete load or failed rewrite; keeping the original journal");
            }
        } catch (Exception ex) {
            LOGGER.log(Level.WARNING, "b271-cooking-db reason=COMPACT_FAILED ex="
                    + ex.getClass().getSimpleName());
        }
    }

    /** After a successful pending-row delete, compact once the journal history overflows (R3-P2-1). */
    private void maybeCompactDurabilityJournal() {
        if (isOperationLifecycleBlocked()) {
            return; // B-271: periodic compaction never runs on an incomplete/blocked generation
        }
        if (durabilityJournal.totalAppliedLines() >= journalCompactThreshold) {
            compactDurabilityJournalSafe();
        }
    }

    /** Test-only fault injection between the statements of the single-TX delete/outbox methods. */
    public void setTxHookForTest(TxHook hook) {
        this.txHook = hook == null ? () -> {} : hook;
    }

    private void invokeTxHook() throws SQLException {
        TxHook hook = txHook;
        if (hook != null) {
            hook.beforeSecondStatement();
        }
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

    public synchronized String journalMode() throws SQLException {
        ensureOpen();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
            return rs.next() ? rs.getString(1) : "";
        }
    }

    // =========================================================================
    // 1. cook_dex
    // =========================================================================

    public synchronized DexEntry recordCook(
            UUID playerUuid, String dishId, int stars, long nowMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dishId, "dishId");
        int clampedStars = Math.max(1, Math.min(3, stars));
        String p = playerUuid.toString();
        String upsert = """
                INSERT INTO cook_dex(player_uuid, dish_id, best_stars, cook_count, first_cooked_at)
                VALUES(?, ?, ?, 1, ?)
                ON CONFLICT(player_uuid, dish_id) DO UPDATE SET
                  best_stars = MAX(cook_dex.best_stars, excluded.best_stars),
                  cook_count = cook_dex.cook_count + 1
                """;
        try (PreparedStatement ps = connection.prepareStatement(upsert)) {
            ps.setString(1, p);
            ps.setString(2, dishId);
            ps.setInt(3, clampedStars);
            ps.setLong(4, nowMs);
            ps.executeUpdate();
        }
        return getDexEntry(playerUuid, dishId).orElseThrow();
    }

    public synchronized Optional<DexEntry> getDexEntry(UUID playerUuid, String dishId) throws SQLException {
        ensureOpen();
        String sql = "SELECT player_uuid, dish_id, best_stars, cook_count, first_cooked_at "
                + "FROM cook_dex WHERE player_uuid = ? AND dish_id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dishId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(readDexEntry(rs));
                }
                return Optional.empty();
            }
        }
    }

    public synchronized List<DexEntry> listDexEntries(UUID playerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT player_uuid, dish_id, best_stars, cook_count, first_cooked_at "
                + "FROM cook_dex WHERE player_uuid = ? ORDER BY first_cooked_at ASC";
        List<DexEntry> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readDexEntry(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countStandardDishesCooked(UUID playerUuid, Set<String> standardIds)
            throws SQLException {
        int count = 0;
        for (DexEntry entry : listDexEntries(playerUuid)) {
            if (standardIds.contains(entry.dishId())) {
                count++;
            }
        }
        return count;
    }

    public synchronized int countStandardDishesThreeStar(UUID playerUuid, Set<String> standardIds)
            throws SQLException {
        int count = 0;
        for (DexEntry entry : listDexEntries(playerUuid)) {
            if (entry.bestStars() >= 3 && standardIds.contains(entry.dishId())) {
                count++;
            }
        }
        return count;
    }

    private static DexEntry readDexEntry(ResultSet rs) throws SQLException {
        return new DexEntry(
                rs.getString("player_uuid"),
                rs.getString("dish_id"),
                rs.getInt("best_stars"),
                rs.getInt("cook_count"),
                rs.getLong("first_cooked_at"));
    }

    // =========================================================================
    // 2. cook_profile
    // =========================================================================

    public synchronized ProfileRow getOrCreateProfile(UUID playerUuid, long nowMs) throws SQLException {
        ensureOpen();
        String p = playerUuid.toString();
        Optional<ProfileRow> existing = findProfile(p);
        if (existing.isPresent()) {
            return existing.get();
        }
        String sql = """
                INSERT OR IGNORE INTO cook_profile(
                  player_uuid, xp, rank_level, minigame_enabled, claimed_milestones, title, daily_bonus_day, updated_at)
                VALUES(?, 0, 1, 1, '', '', '', ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, p);
            ps.setLong(2, nowMs);
            ps.executeUpdate();
        }
        return findProfile(p).orElseThrow();
    }

    public synchronized ProfileRow addXpAndUpdateRank(UUID playerUuid, long xpDelta, long nowMs)
            throws SQLException {
        ProfileRow current = getOrCreateProfile(playerUuid, nowMs);
        long nextXp = Math.max(0L, current.xp() + Math.max(0L, xpDelta));
        int nextRank = CookingRank.forXp(nextXp).level();
        String sql = "UPDATE cook_profile SET xp = ?, rank_level = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, nextXp);
            ps.setInt(2, nextRank);
            ps.setLong(3, nowMs);
            ps.setString(4, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow setRankLevel(UUID playerUuid, int rankLevel, long nowMs) throws SQLException {
        CookingRank rank = CookingRank.forLevel(rankLevel);
        getOrCreateProfile(playerUuid, nowMs);
        String sql = "UPDATE cook_profile SET xp = ?, rank_level = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, rank.requiredXp());
            ps.setInt(2, rank.level());
            ps.setLong(3, nowMs);
            ps.setString(4, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow setMinigameEnabled(UUID playerUuid, boolean enabled, long nowMs)
            throws SQLException {
        getOrCreateProfile(playerUuid, nowMs);
        String sql = "UPDATE cook_profile SET minigame_enabled = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, enabled ? 1 : 0);
            ps.setLong(2, nowMs);
            ps.setString(3, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow markMilestoneClaimed(
            UUID playerUuid, String milestoneId, String optionalTitle, long nowMs) throws SQLException {
        ProfileRow current = getOrCreateProfile(playerUuid, nowMs);
        Set<String> merged = new LinkedHashSet<>(current.claimedMilestones());
        if (milestoneId != null && !milestoneId.isBlank()) {
            merged.add(milestoneId.strip());
        }
        String nextTitle = (optionalTitle != null && !optionalTitle.isBlank())
                ? optionalTitle.strip()
                : current.title();
        String sql = "UPDATE cook_profile SET claimed_milestones = ?, title = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, String.join(",", merged));
            ps.setString(2, nextTitle);
            ps.setLong(3, nowMs);
            ps.setString(4, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    public synchronized ProfileRow setTitle(UUID playerUuid, String title, long nowMs) throws SQLException {
        getOrCreateProfile(playerUuid, nowMs);
        String sql = "UPDATE cook_profile SET title = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, title == null ? "" : title.strip());
            ps.setLong(2, nowMs);
            ps.setString(3, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    /** Chef's Journal: set the active (equipped) title. Alias of {@link #setTitle}. */
    public synchronized ProfileRow setActiveTitle(UUID playerUuid, String title, long nowMs) throws SQLException {
        return setTitle(playerUuid, title, nowMs);
    }

    /**
     * Counts non-bizarre AI discoveries by this player (§4.3: bizarre recipes excluded).
     */
    public synchronized int countAiDiscoveriesByPlayer(UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "SELECT COUNT(*) FROM ai_recipes WHERE discoverer_uuid = ? AND bizarre = 0";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    /**
     * Records one non-bizarre ★★★ cook: increments {@code three_star_cooks} and adds the
     * station to {@code mastered_stations} (§4.3 STATION_MASTERY / THREE_STAR_COOKS axes).
     */
    public synchronized ProfileRow recordThreeStarCook(UUID playerUuid, DishStation station, long nowMs)
            throws SQLException {
        ProfileRow current = getOrCreateProfile(playerUuid, nowMs);
        Set<String> mastered = new LinkedHashSet<>(current.masteredStations());
        if (station != null) {
            mastered.add(station.name());
        }
        String sql = "UPDATE cook_profile SET three_star_cooks = three_star_cooks + 1, "
                + "mastered_stations = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, String.join(",", mastered));
            ps.setLong(2, nowMs);
            ps.setString(3, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    /** §4.3 FEAST_HOSPITALITY: +1 guest served by this player's feast plates. */
    public synchronized ProfileRow incrementFeastGuestsServed(UUID playerUuid, long nowMs) throws SQLException {
        getOrCreateProfile(playerUuid, nowMs);
        String sql = "UPDATE cook_profile SET feast_guests_served = feast_guests_served + 1, "
                + "updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, nowMs);
            ps.setString(2, playerUuid.toString());
            ps.executeUpdate();
        }
        return getOrCreateProfile(playerUuid, nowMs);
    }

    /**
     * Records one paid AI-overflow usage in {@code ai_daily_usage} (count +1, last_used = now).
     * SQLite only; never waits on futures or external I/O while holding the lock (§7.2).
     */
    public synchronized AiDailyUsageRow recordPaidAiUsage(UUID playerUuid, String dayKey, long nowMs)
            throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        String sql = """
                INSERT INTO ai_daily_usage(player_uuid, day_key, count, last_used_ms)
                VALUES(?, ?, 1, ?)
                ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                  count = ai_daily_usage.count + 1,
                  last_used_ms = excluded.last_used_ms
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dayKey);
            ps.setLong(3, nowMs);
            ps.executeUpdate();
        }
        return getAiUsage(playerUuid, dayKey)
                .orElseGet(() -> new AiDailyUsageRow(playerUuid.toString(), dayKey, 1, nowMs));
    }

    public synchronized boolean tryClaimDailyBonusDay(UUID playerUuid, String dayKey, long nowMs)
            throws SQLException {
        ProfileRow current = getOrCreateProfile(playerUuid, nowMs);
        if (dayKey.equals(current.dailyBonusDay())) {
            return false;
        }
        String sql = "UPDATE cook_profile SET daily_bonus_day = ?, updated_at = ? WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, dayKey);
            ps.setLong(2, nowMs);
            ps.setString(3, playerUuid.toString());
            ps.executeUpdate();
        }
        return true;
    }

    private Optional<ProfileRow> findProfile(String playerUuid) throws SQLException {
        String sql = "SELECT player_uuid, xp, rank_level, minigame_enabled, claimed_milestones, "
                + "title, daily_bonus_day, updated_at, three_star_cooks, feast_guests_served, mastered_stations "
                + "FROM cook_profile WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new ProfileRow(
                        rs.getString("player_uuid"),
                        rs.getLong("xp"),
                        rs.getInt("rank_level"),
                        rs.getInt("minigame_enabled") != 0,
                        parseCsvSet(rs.getString("claimed_milestones")),
                        rs.getString("title"),
                        rs.getString("daily_bonus_day"),
                        rs.getLong("updated_at"),
                        rs.getInt("three_star_cooks"),
                        rs.getInt("feast_guests_served"),
                        parseCsvSet(rs.getString("mastered_stations"))));
            }
        }
    }

    // =========================================================================
    // 3. placed_feasts
    // =========================================================================

    public synchronized void insertFeast(PlacedFeastRow row) throws SQLException {
        tryInsertFeast(row);
    }

    /**
     * B-271 (受付244d64ef): feast-row insert boundary returning whether the row was
     * actually written. While the operation lifecycle is blocked the row is never
     * written and {@code false} is returned (fixed reason log only).
     */
    public synchronized boolean tryInsertFeast(PlacedFeastRow row) throws SQLException {
        ensureOpen();
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=FEAST_INSERT_REFUSED_BLOCKED rows kept");
            return false;
        }
        String sql = """
                INSERT INTO placed_feasts(
                  id, world, x, y, z, yaw, owner_uuid, owner_name, dish_id, display_name,
                  stars, servings_left, max_servings, vessel_key, fish_credit, fish_habitat,
                  ai_combo_hash, eaters_json, placed_at, buffs_json, satiety, bizarre, ai_comment, visual_id)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.world());
            ps.setInt(3, row.x());
            ps.setInt(4, row.y());
            ps.setInt(5, row.z());
            ps.setFloat(6, row.yaw());
            ps.setString(7, row.ownerUuid());
            ps.setString(8, row.ownerName());
            ps.setString(9, row.dishId());
            ps.setString(10, row.displayName());
            ps.setInt(11, row.stars());
            ps.setInt(12, row.servingsLeft());
            ps.setInt(13, row.maxServings());
            ps.setString(14, row.vesselKey());
            ps.setString(15, row.fishCredit());
            ps.setString(16, row.fishHabitat());
            ps.setString(17, row.aiComboHash());
            ps.setString(18, encodeStringList(row.eaters()));
            ps.setLong(19, row.placedAtMs());
            ps.setString(20, encodeBuffs(row.buffs()));
            ps.setInt(21, row.satiety() ? 1 : 0);
            ps.setInt(22, row.bizarre() ? 1 : 0);
            ps.setString(23, row.aiComment());
            ps.setString(24, row.visualId() == null ? "" : row.visualId());
            return ps.executeUpdate() > 0;
        }
    }

    public synchronized Optional<PlacedFeastRow> findFeast(String id) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_feasts WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readFeast(rs)) : Optional.empty();
            }
        }
    }

    public synchronized Optional<PlacedFeastRow> findFeastAt(String world, int x, int y, int z)
            throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_feasts WHERE world = ? AND x = ? AND y = ? AND z = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, world);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readFeast(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<PlacedFeastRow> listFeastsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_feasts WHERE owner_uuid = ? ORDER BY placed_at ASC";
        List<PlacedFeastRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readFeast(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<PlacedFeastRow> listAllFeasts() throws SQLException {
        ensureOpen();
        List<PlacedFeastRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM placed_feasts ORDER BY placed_at ASC")) {
            while (rs.next()) {
                out.add(readFeast(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countFeastsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT COUNT(*) FROM placed_feasts WHERE owner_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized void updateFeastServings(String id, int servingsLeft, List<String> eaters)
            throws SQLException {
        tryUpdateFeastServings(id, servingsLeft, eaters);
    }

    /**
     * B-271 (受付244d64ef): servings-update boundary returning whether a row was
     * actually updated. While the operation lifecycle is blocked no row is touched
     * and {@code false} is returned (fixed reason log only), so callers can tell a
     * refused update from an applied one before any handoff.
     */
    public synchronized boolean tryUpdateFeastServings(String id, int servingsLeft, List<String> eaters)
            throws SQLException {
        ensureOpen();
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=FEAST_UPDATE_REFUSED_BLOCKED rows kept");
            return false;
        }
        String sql = "UPDATE placed_feasts SET servings_left = ?, eaters_json = ? WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, Math.max(0, servingsLeft));
            ps.setString(2, encodeStringList(eaters));
            ps.setString(3, id);
            return ps.executeUpdate() > 0;
        }
    }

    public synchronized boolean deleteFeast(String id) throws SQLException {
        ensureOpen();
        // B-271 (Dot監査 c2181385): while the operation lifecycle is blocked, feast rows
        // are never deleted — startup/periodic/direct callers all refuse here before
        // the DELETE is prepared, keeping the frozen ledger byte-identical.
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=FEAST_DELETE_REFUSED_BLOCKED rows kept");
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM placed_feasts WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static PlacedFeastRow readFeast(ResultSet rs) throws SQLException {
        return new PlacedFeastRow(
                rs.getString("id"),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                rs.getFloat("yaw"),
                rs.getString("owner_uuid"),
                rs.getString("owner_name"),
                rs.getString("dish_id"),
                rs.getString("display_name"),
                rs.getInt("stars"),
                rs.getInt("servings_left"),
                rs.getInt("max_servings"),
                rs.getString("vessel_key"),
                rs.getString("fish_credit"),
                rs.getString("fish_habitat"),
                rs.getString("ai_combo_hash"),
                decodeStringList(rs.getString("eaters_json")),
                rs.getLong("placed_at"),
                decodeBuffs(rs.getString("buffs_json")),
                rs.getInt("satiety") != 0,
                rs.getInt("bizarre") != 0,
                Objects.requireNonNullElse(rs.getString("ai_comment"), ""),
                safeColumnString(rs, "visual_id"));
    }

    private static String safeColumnString(ResultSet rs, String column) throws SQLException {
        try {
            return Objects.requireNonNullElse(rs.getString(column), "");
        } catch (SQLException ex) {
            return "";
        }
    }

    // =========================================================================
    // 4. placed_skillets
    // =========================================================================

    public synchronized void insertSkillet(PlacedSkilletRow row) throws SQLException {
        ensureOpen();
        String sql = """
                INSERT INTO placed_skillets(id, world, x, y, z, yaw, owner_uuid, placed_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.world());
            ps.setInt(3, row.x());
            ps.setInt(4, row.y());
            ps.setInt(5, row.z());
            ps.setFloat(6, row.yaw());
            ps.setString(7, row.ownerUuid());
            ps.setLong(8, row.placedAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized Optional<PlacedSkilletRow> findSkillet(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM placed_skillets WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readSkillet(rs)) : Optional.empty();
            }
        }
    }

    public synchronized Optional<PlacedSkilletRow> findSkilletAt(String world, int x, int y, int z)
            throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_skillets WHERE world = ? AND x = ? AND y = ? AND z = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, world);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readSkillet(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<PlacedSkilletRow> listAllSkillets() throws SQLException {
        ensureOpen();
        List<PlacedSkilletRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM placed_skillets ORDER BY placed_at ASC")) {
            while (rs.next()) {
                out.add(readSkillet(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countSkilletsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM placed_skillets WHERE owner_uuid = ?")) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized boolean deleteSkillet(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM placed_skillets WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static PlacedSkilletRow readSkillet(ResultSet rs) throws SQLException {
        return new PlacedSkilletRow(
                rs.getString("id"),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                rs.getFloat("yaw"),
                rs.getString("owner_uuid"),
                rs.getLong("placed_at"));
    }

    // =========================================================================
    // 5. planted_crops
    // =========================================================================

    public synchronized void insertCrop(PlantedCropRow row) throws SQLException {
        ensureOpen();
        String sql = """
                INSERT INTO planted_crops(id, world, x, y, z, crop_type, stage, owner_uuid, planted_at, next_grow_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.world());
            ps.setInt(3, row.x());
            ps.setInt(4, row.y());
            ps.setInt(5, row.z());
            ps.setString(6, row.cropType());
            ps.setInt(7, row.stage());
            ps.setString(8, row.ownerUuid());
            ps.setLong(9, row.plantedAtMs());
            ps.setLong(10, row.nextGrowAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized Optional<PlantedCropRow> findCrop(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM planted_crops WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readCrop(rs)) : Optional.empty();
            }
        }
    }

    public synchronized Optional<PlantedCropRow> findCropAt(String world, int x, int y, int z)
            throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM planted_crops WHERE world = ? AND x = ? AND y = ? AND z = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, world);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readCrop(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<PlantedCropRow> listAllCrops() throws SQLException {
        ensureOpen();
        List<PlantedCropRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM planted_crops ORDER BY planted_at ASC")) {
            while (rs.next()) {
                out.add(readCrop(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<PlantedCropRow> listDueCrops(long nowMs) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM planted_crops WHERE stage < 3 AND next_grow_at <= ?";
        List<PlantedCropRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, nowMs);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readCrop(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countCropsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM planted_crops WHERE owner_uuid = ?")) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized void updateCropStage(String id, int stage, long nextGrowAtMs) throws SQLException {
        ensureOpen();
        String sql = "UPDATE planted_crops SET stage = ?, next_grow_at = ? WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, Math.max(0, Math.min(3, stage)));
            ps.setLong(2, nextGrowAtMs);
            ps.setString(3, id);
            ps.executeUpdate();
        }
    }

    public synchronized boolean deleteCrop(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM planted_crops WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static PlantedCropRow readCrop(ResultSet rs) throws SQLException {
        return new PlantedCropRow(
                rs.getString("id"),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                rs.getString("crop_type"),
                rs.getInt("stage"),
                rs.getString("owner_uuid"),
                rs.getLong("planted_at"),
                rs.getLong("next_grow_at"));
    }

    // =========================================================================
    // 6. ai_recipes
    // =========================================================================

    public synchronized boolean insertAiRecipeIfAbsent(AiRecipeRecord record) throws SQLException {
        ensureOpen();
        String sql = """
                INSERT OR IGNORE INTO ai_recipes(
                  combo_hash, station, ingredients_json, display_name, comment, synergy,
                  vessel, bizarre, buffs_json, discoverer_uuid, discoverer_name, times_cooked, created_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, record.comboHash());
            ps.setString(2, record.station().name());
            ps.setString(3, encodeStringList(record.ingredientTokens()));
            ps.setString(4, record.displayName());
            ps.setString(5, record.comment());
            ps.setInt(6, record.synergy());
            ps.setString(7, record.vessel().id());
            ps.setInt(8, record.bizarre() ? 1 : 0);
            ps.setString(9, encodeBuffs(record.buffs()));
            ps.setString(10, record.discovererUuid());
            ps.setString(11, record.discovererName());
            ps.setInt(12, record.timesCooked());
            ps.setLong(13, record.createdAtMs());
            return ps.executeUpdate() > 0;
        }
    }

    public synchronized Optional<AiRecipeRecord> findAiRecipe(String comboHash) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM ai_recipes WHERE combo_hash = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, comboHash);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readAiRecipe(rs)) : Optional.empty();
            }
        }
    }

    public synchronized int incrementAiCookCount(String comboHash) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE ai_recipes SET times_cooked = times_cooked + 1 WHERE combo_hash = ?")) {
            ps.setString(1, comboHash);
            ps.executeUpdate();
        }
        return findAiRecipe(comboHash).map(AiRecipeRecord::timesCooked).orElse(1);
    }

    public synchronized List<AiRecipeRecord> listAiRecipes(int limit, int offset) throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM ai_recipes ORDER BY created_at DESC LIMIT ? OFFSET ?";
        List<AiRecipeRecord> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, Math.max(1, limit));
            ps.setInt(2, Math.max(0, offset));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readAiRecipe(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countAiRecipes() throws SQLException {
        ensureOpen();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM ai_recipes")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static AiRecipeRecord readAiRecipe(ResultSet rs) throws SQLException {
        DishStation station = DishStation.CAULDRON;
        try {
            station = DishStation.valueOf(rs.getString("station").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
        }
        return new AiRecipeRecord(
                rs.getString("combo_hash"),
                station,
                decodeStringList(rs.getString("ingredients_json")),
                rs.getString("display_name"),
                rs.getString("comment"),
                rs.getInt("synergy"),
                AiVesselType.fromId(rs.getString("vessel")),
                rs.getInt("bizarre") != 0,
                decodeBuffs(rs.getString("buffs_json")),
                rs.getString("discoverer_uuid"),
                rs.getString("discoverer_name"),
                rs.getInt("times_cooked"),
                rs.getLong("created_at"),
                true,
                true);
    }

    // =========================================================================
    // 7. ai_daily_usage (atomic cooldown + daily cap)
    // =========================================================================

    public synchronized Optional<AiDailyUsageRow> getAiUsage(UUID playerUuid, String dayKey) throws SQLException {
        ensureOpen();
        String sql = "SELECT player_uuid, day_key, count, last_used_ms FROM ai_daily_usage "
                + "WHERE player_uuid = ? AND day_key = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new AiDailyUsageRow(
                        rs.getString("player_uuid"),
                        rs.getString("day_key"),
                        rs.getInt("count"),
                        rs.getLong("last_used_ms")));
            }
        }
    }

    public synchronized QuotaCheckResult tryConsumeAiQuota(
            UUID playerUuid, String dayKey, long nowMs, long cooldownMs, int dailyLimit) throws SQLException {
        ensureOpen();
        String p = playerUuid.toString();
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int count = 0;
            long lastUsed = 0L;
            try (PreparedStatement sel = connection.prepareStatement(
                    "SELECT count, last_used_ms FROM ai_daily_usage WHERE player_uuid = ? AND day_key = ?")) {
                sel.setString(1, p);
                sel.setString(2, dayKey);
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        count = rs.getInt("count");
                        lastUsed = rs.getLong("last_used_ms");
                    }
                }
            }
            if (count >= dailyLimit) {
                connection.rollback();
                return new QuotaCheckResult(false, QuotaDenyReason.DAILY_LIMIT, count, 0, 0L);
            }
            long elapsed = nowMs - lastUsed;
            if (lastUsed > 0L && elapsed < cooldownMs) {
                long retry = Math.max(1L, cooldownMs - elapsed);
                connection.rollback();
                return new QuotaCheckResult(
                        false, QuotaDenyReason.COOLDOWN, count, Math.max(0, dailyLimit - count), retry);
            }
            int nextCount = count + 1;
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO ai_daily_usage(player_uuid, day_key, count, last_used_ms)
                    VALUES(?, ?, ?, ?)
                    ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                      count = excluded.count,
                      last_used_ms = excluded.last_used_ms
                    """)) {
                upsert.setString(1, p);
                upsert.setString(2, dayKey);
                upsert.setInt(3, nextCount);
                upsert.setLong(4, nowMs);
                upsert.executeUpdate();
            }
            connection.commit();
            return new QuotaCheckResult(
                    true, QuotaDenyReason.NONE, nextCount, Math.max(0, dailyLimit - nextCount), 0L);
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * P1-5: atomically reserves a paid-overflow attempt. In one transaction, re-checks the
     * cooldown against the persisted {@code last_used_ms}; when it has elapsed, reserves by
     * setting {@code last_used_ms = nowMs} immediately ({@code count} unchanged) so a parallel
     * request cannot also pass. When still cooling down, nothing is updated.
     *
     * @return {@code (true, previousLastUsedMs, 0)} when reserved, otherwise
     *         {@code (false, lastUsedMs, cooldownRemainingMs)}
     */
    public synchronized PaidOverflowReservation tryReservePaidOverflow(
            UUID playerUuid, String dayKey, long nowMs, long cooldownMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        String p = playerUuid.toString();
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            long lastUsedMs = 0L;
            try (PreparedStatement sel = connection.prepareStatement(
                    "SELECT last_used_ms FROM ai_daily_usage WHERE player_uuid = ? AND day_key = ?")) {
                sel.setString(1, p);
                sel.setString(2, dayKey);
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        lastUsedMs = rs.getLong("last_used_ms");
                    }
                }
            }
            long elapsed = nowMs - lastUsedMs;
            if (lastUsedMs > 0L && elapsed < cooldownMs) {
                connection.rollback();
                return new PaidOverflowReservation(false, lastUsedMs, cooldownMs - elapsed);
            }
            long prevLastUsedMs = lastUsedMs;
            try (PreparedStatement upsert = connection.prepareStatement(
                    "INSERT INTO ai_daily_usage(player_uuid, day_key, count, last_used_ms) VALUES(?,?,0,?) "
                            + "ON CONFLICT(player_uuid, day_key) DO UPDATE SET last_used_ms = excluded.last_used_ms")) {
                upsert.setString(1, p);
                upsert.setString(2, dayKey);
                upsert.setLong(3, nowMs);
                upsert.executeUpdate();
            }
            connection.commit();
            return new PaidOverflowReservation(true, prevLastUsedMs, 0L);
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * P1-5: releases a paid-overflow reservation, restoring {@code previousLastUsedMs} only
     * while this reservation is still the latest {@code last_used_ms} value.
     */
    public synchronized void releasePaidOverflowReservation(
            UUID playerUuid, String dayKey, long expectedReservedMs, long previousLastUsedMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        String sql = "UPDATE ai_daily_usage SET last_used_ms = ? "
                + "WHERE player_uuid = ? AND day_key = ? AND last_used_ms = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, previousLastUsedMs);
            ps.setString(2, playerUuid.toString());
            ps.setString(3, dayKey);
            ps.setLong(4, expectedReservedMs);
            ps.executeUpdate();
        }
    }

    // =========================================================================
    // 7b. B-240 dish_visuals + ai_visual_daily_usage
    // =========================================================================

    public synchronized Optional<DishVisualRow> findDishVisual(String visualKey) throws SQLException {
        return findDishVisualInternal(visualKey, false);
    }

    public synchronized Optional<DishVisualRow> findDishVisualIncludingDeleted(String visualKey)
            throws SQLException {
        return findDishVisualInternal(visualKey, true);
    }

    private Optional<DishVisualRow> findDishVisualInternal(String visualKey, boolean includingDeleted)
            throws SQLException {
        ensureOpen();
        if (visualKey == null || visualKey.isBlank()) {
            return Optional.empty();
        }
        String sql = includingDeleted
                ? "SELECT * FROM dish_visuals WHERE visual_key = ?"
                : "SELECT * FROM dish_visuals WHERE visual_key = ? AND deleted = 0";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, visualKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readDishVisual(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<DishVisualRow> listCustomVisualsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        String sql = "SELECT * FROM dish_visuals WHERE owner_uuid = ? AND source = 'custom' AND deleted = 0 "
                + "ORDER BY created_at DESC";
        List<DishVisualRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readDishVisual(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized int countCustomVisualsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        String sql = "SELECT COUNT(*) FROM dish_visuals WHERE owner_uuid = ? AND source = 'custom' AND deleted = 0";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized Optional<VisualDailyUsageRow> getVisualDailyUsage(UUID playerUuid, String dayKey)
            throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(dayKey, "dayKey");
        String sql = "SELECT player_uuid, day_key, count, last_used_ms FROM ai_visual_daily_usage "
                + "WHERE player_uuid = ? AND day_key = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dayKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new VisualDailyUsageRow(
                        rs.getString("player_uuid"), rs.getString("day_key"),
                        rs.getInt("count"), rs.getLong("last_used_ms")));
            }
        }
    }

    /** B-240: latest {@code last_used_ms} across every day key (30s CD survives the JST 02:00 rollover). */
    public synchronized long getLatestVisualLastUsedMs(UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "SELECT COALESCE(MAX(last_used_ms), 0) FROM ai_visual_daily_usage WHERE player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private void upsertVisualCooldownInTx(UUID playerUuid, String dayKey, long nowMs) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO ai_visual_daily_usage(player_uuid, day_key, count, last_used_ms)
                VALUES(?, ?, 0, ?)
                ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                  last_used_ms = excluded.last_used_ms
                """)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dayKey);
            ps.setLong(3, nowMs);
            ps.executeUpdate();
        }
    }

    private void upsertVisualUsageInTx(UUID playerUuid, String dayKey, long nowMs) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO ai_visual_daily_usage(player_uuid, day_key, count, last_used_ms)
                VALUES(?, ?, 1, ?)
                ON CONFLICT(player_uuid, day_key) DO UPDATE SET
                  count = ai_visual_daily_usage.count + 1,
                  last_used_ms = excluded.last_used_ms
                """)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, dayKey);
            ps.setLong(3, nowMs);
            ps.executeUpdate();
        }
    }

    /**
     * B-240: atomically persists a validated AI visual and (only in the same transaction)
     * consumes one daily visual quota use and/or the free reroll. A {@code deleted=1}
     * tombstone always wins: the commit is rejected and nothing is consumed.
     *
     * @return {@code true} when committed
     */
    public synchronized boolean commitAiVisualWithQuota(
            DishVisualRow row, UUID playerUuid, String dayKey,
            boolean consumeQuota, boolean isReroll, long nowMs) throws SQLException {
        ensureOpen();
        if (row == null || row.visualKey() == null || row.visualKey().isBlank()) {
            return false;
        }
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int existingRevision = 0;
            int existingReroll = 0;
            boolean exists = false;
            boolean deleted = false;
            try (PreparedStatement sel = connection.prepareStatement(
                    "SELECT revision, reroll_count, deleted FROM dish_visuals WHERE visual_key = ?")) {
                sel.setString(1, row.visualKey());
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        exists = true;
                        existingRevision = rs.getInt("revision");
                        existingReroll = rs.getInt("reroll_count");
                        deleted = rs.getInt("deleted") != 0;
                    }
                }
            }
            if (deleted) {
                connection.rollback();
                return false;
            }
            if (exists) {
                String sql = """
                        UPDATE dish_visuals SET source = ?, owner_uuid = ?, owner_name = ?,
                          dish_name = ?, combo_hash = ?, png_bytes = ?, png_width = ?, png_height = ?,
                          vessel = ?, vessel_color = ?, vessel_rim_color = ?, fill_color = ?,
                          voxel_json = ?, revision = ?, reroll_count = ?, updated_at = ?
                        WHERE visual_key = ?
                        """;
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    bindDishVisual(ps, row, existingRevision + 1, existingReroll + (isReroll ? 1 : 0), nowMs);
                    ps.setString(17, row.visualKey());
                    ps.executeUpdate();
                }
            } else {
                String sql = """
                        INSERT INTO dish_visuals(visual_key, source, owner_uuid, owner_name, dish_name,
                          combo_hash, png_bytes, png_width, png_height, vessel, vessel_color,
                          vessel_rim_color, fill_color, voxel_json, revision, reroll_count, deleted,
                          created_at, updated_at)
                        VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                        """;
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setString(1, row.visualKey());
                    bindDishVisualTail(ps, row, Math.max(1, row.revision()), isReroll ? 1 : 0, 1);
                    ps.setLong(17, row.createdAtMs() > 0L ? row.createdAtMs() : nowMs);
                    ps.setLong(18, nowMs);
                    ps.executeUpdate();
                }
            }
            if (consumeQuota) {
                upsertVisualUsageInTx(
                        Objects.requireNonNull(playerUuid, "playerUuid"), dayKey, nowMs);
            } else if (isReroll) {
                // Free reroll: daily count untouched, but the 30s cooldown timestamp still advances.
                upsertVisualCooldownInTx(
                        Objects.requireNonNull(playerUuid, "playerUuid"), dayKey, nowMs);
            }
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    private static void bindDishVisual(PreparedStatement ps, DishVisualRow row,
            int revision, int rerollCount, long nowMs) throws SQLException {
        bindDishVisualTail(ps, row, revision, rerollCount, 0);
        ps.setLong(16, nowMs);
    }

    private static void bindDishVisualTail(PreparedStatement ps, DishVisualRow row,
            int revision, int rerollCount, int offset) throws SQLException {
        ps.setString(offset + 1, row.source());
        ps.setString(offset + 2, row.ownerUuid());
        ps.setString(offset + 3, row.ownerName());
        ps.setString(offset + 4, row.dishName());
        ps.setString(offset + 5, row.comboHash());
        ps.setBytes(offset + 6, row.pngBytes());
        ps.setInt(offset + 7, row.pngWidth());
        ps.setInt(offset + 8, row.pngHeight());
        ps.setString(offset + 9, row.vessel());
        ps.setString(offset + 10, row.vesselColor());
        ps.setString(offset + 11, row.vesselRimColor());
        ps.setString(offset + 12, row.fillColor());
        ps.setString(offset + 13, row.voxelJson());
        ps.setInt(offset + 14, revision);
        ps.setInt(offset + 15, rerollCount);
    }

    /** B-240: inserts or updates a custom (user-uploaded) visual; tombstones reject the save. */
    public synchronized boolean saveCustomVisual(DishVisualRow row) throws SQLException {
        return saveCustomVisualWithLimit(row, Integer.MAX_VALUE);
    }

    /**
     * B-240: like {@link #saveCustomVisual} but a brand-new custom row is inserted only when the
     * owner's live custom count is below {@code maxPerOwner}, checked and inserted in the same
     * transaction (no TOCTOU race). Updates of an existing row are not counted.
     *
     * @return {@code true} when saved; {@code false} when tombstoned or over the per-owner limit
     */
    public synchronized boolean saveCustomVisualWithLimit(DishVisualRow row, int maxPerOwner) throws SQLException {
        ensureOpen();
        if (row == null || row.visualKey() == null || row.visualKey().isBlank()) {
            return false;
        }
        long nowMs = row.updatedAtMs() > 0L ? row.updatedAtMs() : System.currentTimeMillis();
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            boolean exists = false;
            boolean deleted = false;
            int existingRevision = 0;
            try (PreparedStatement sel = connection.prepareStatement(
                    "SELECT revision, deleted FROM dish_visuals WHERE visual_key = ?")) {
                sel.setString(1, row.visualKey());
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        exists = true;
                        existingRevision = rs.getInt("revision");
                        deleted = rs.getInt("deleted") != 0;
                    }
                }
            }
            if (deleted) {
                connection.rollback();
                return false;
            }
            if (exists) {
                String sql = """
                        UPDATE dish_visuals SET source = ?, owner_uuid = ?, owner_name = ?,
                          dish_name = ?, combo_hash = ?, png_bytes = ?, png_width = ?, png_height = ?,
                          vessel = ?, vessel_color = ?, vessel_rim_color = ?, fill_color = ?,
                          voxel_json = ?, revision = ?, updated_at = ?
                        WHERE visual_key = ?
                        """;
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setString(1, row.source());
                    ps.setString(2, row.ownerUuid());
                    ps.setString(3, row.ownerName());
                    ps.setString(4, row.dishName());
                    ps.setString(5, row.comboHash());
                    ps.setBytes(6, row.pngBytes());
                    ps.setInt(7, row.pngWidth());
                    ps.setInt(8, row.pngHeight());
                    ps.setString(9, row.vessel());
                    ps.setString(10, row.vesselColor());
                    ps.setString(11, row.vesselRimColor());
                    ps.setString(12, row.fillColor());
                    ps.setString(13, row.voxelJson());
                    ps.setInt(14, existingRevision + 1);
                    ps.setLong(15, nowMs);
                    ps.setString(16, row.visualKey());
                    ps.executeUpdate();
                }
            } else {
                int ownerCustomCount;
                try (PreparedStatement cnt = connection.prepareStatement(
                        "SELECT COUNT(*) FROM dish_visuals WHERE owner_uuid = ? AND source = 'custom' AND deleted = 0")) {
                    cnt.setString(1, row.ownerUuid());
                    try (ResultSet rs = cnt.executeQuery()) {
                        ownerCustomCount = rs.next() ? rs.getInt(1) : 0;
                    }
                }
                if (ownerCustomCount >= maxPerOwner) {
                    connection.rollback();
                    return false;
                }
                String sql = """
                        INSERT INTO dish_visuals(visual_key, source, owner_uuid, owner_name, dish_name,
                          combo_hash, png_bytes, png_width, png_height, vessel, vessel_color,
                          vessel_rim_color, fill_color, voxel_json, revision, reroll_count, deleted,
                          created_at, updated_at)
                        VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                        """;
                try (PreparedStatement ps = connection.prepareStatement(sql)) {
                    ps.setString(1, row.visualKey());
                    bindDishVisualTail(ps, row, Math.max(1, row.revision()), 0, 1);
                    ps.setLong(17, row.createdAtMs() > 0L ? row.createdAtMs() : nowMs);
                    ps.setLong(18, nowMs);
                    ps.executeUpdate();
                }
            }
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    public synchronized boolean updateDishVisualVessel(
            String visualKey, String vessel, String vesselColor, String vesselRimColor,
            String fillColor, long nowMs) throws SQLException {
        return updateDishVisualVessel(
                visualKey, vessel, vesselColor, vesselRimColor, fillColor, null, nowMs);
    }

    /**
     * Updates vessel metadata and, when {@code voxelJson} is non-null, updates {@code voxel_json}
     * atomically in the same statement (used when re-grounding parts for a new vessel).
     */
    public synchronized boolean updateDishVisualVessel(
            String visualKey, String vessel, String vesselColor, String vesselRimColor,
            String fillColor, String voxelJson, long nowMs) throws SQLException {
        ensureOpen();
        if (visualKey == null || visualKey.isBlank()) {
            return false;
        }
        boolean updateVoxel = voxelJson != null;
        String sql = updateVoxel
                ? """
                  UPDATE dish_visuals SET vessel = ?, vessel_color = ?, vessel_rim_color = ?,
                    fill_color = ?, voxel_json = ?, revision = revision + 1, updated_at = ?
                  WHERE visual_key = ? AND deleted = 0
                  """
                : """
                  UPDATE dish_visuals SET vessel = ?, vessel_color = ?, vessel_rim_color = ?,
                    fill_color = ?, revision = revision + 1, updated_at = ?
                  WHERE visual_key = ? AND deleted = 0
                  """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, vessel == null ? "plate" : vessel);
            ps.setString(2, vesselColor == null ? "" : vesselColor);
            ps.setString(3, vesselRimColor == null ? "" : vesselRimColor);
            ps.setString(4, fillColor == null ? "" : fillColor);
            int idx = 5;
            if (updateVoxel) {
                ps.setString(idx++, voxelJson);
            }
            ps.setLong(idx++, nowMs);
            ps.setString(idx, visualKey);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * B-240 PNG-to-voxel update: refreshes vessel/colors/voxel_json (keeping the source PNG)
     * and, in the same transaction, consumes one visual quota use when requested.
     */
    public synchronized boolean updateDishVisualVoxelWithQuota(
            String visualKey, String vessel, String vesselColor, String vesselRimColor,
            String fillColor, String voxelJson, UUID playerUuid, String dayKey,
            boolean consumeQuota, long nowMs) throws SQLException {
        ensureOpen();
        if (visualKey == null || visualKey.isBlank()) {
            return false;
        }
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            boolean exists = false;
            boolean deleted = false;
            try (PreparedStatement sel = connection.prepareStatement(
                    "SELECT deleted FROM dish_visuals WHERE visual_key = ?")) {
                sel.setString(1, visualKey);
                try (ResultSet rs = sel.executeQuery()) {
                    if (rs.next()) {
                        exists = true;
                        deleted = rs.getInt("deleted") != 0;
                    }
                }
            }
            if (!exists || deleted) {
                connection.rollback();
                return false;
            }
            String sql = """
                    UPDATE dish_visuals SET vessel = ?, vessel_color = ?, vessel_rim_color = ?,
                      fill_color = ?, voxel_json = ?, revision = revision + 1, updated_at = ?
                    WHERE visual_key = ?
                    """;
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.setString(1, vessel == null ? "plate" : vessel);
                ps.setString(2, vesselColor == null ? "" : vesselColor);
                ps.setString(3, vesselRimColor == null ? "" : vesselRimColor);
                ps.setString(4, fillColor == null ? "" : fillColor);
                ps.setString(5, voxelJson == null ? "" : voxelJson);
                ps.setLong(6, nowMs);
                ps.setString(7, visualKey);
                ps.executeUpdate();
            }
            if (consumeQuota) {
                upsertVisualUsageInTx(
                        Objects.requireNonNull(playerUuid, "playerUuid"), dayKey, nowMs);
            }
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * B-240 tombstone delete: keeps the row with {@code deleted=1}, empty PNG and
     * {@code revision + 1} so a late async save can never resurrect the visual.
     */
    public synchronized boolean markDishVisualDeleted(String visualKey, long nowMs) throws SQLException {
        ensureOpen();
        if (visualKey == null || visualKey.isBlank()) {
            return false;
        }
        String sql = "UPDATE dish_visuals SET deleted = 1, png_bytes = X'', voxel_json = '', dish_name = '', "
                + "revision = revision + 1, updated_at = ? WHERE visual_key = ?";
        int updated;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, nowMs);
            ps.setString(2, visualKey);
            updated = ps.executeUpdate();
        }
        if (updated > 0) {
            return true;
        }
        String source = visualKey.startsWith("u_") ? "custom" : "ai";
        String combo = source.equals("ai") ? visualKey : "";
        String insert = """
                INSERT INTO dish_visuals(visual_key, source, owner_uuid, owner_name, dish_name,
                  combo_hash, png_bytes, png_width, png_height, vessel, vessel_color,
                  vessel_rim_color, fill_color, voxel_json, revision, reroll_count, deleted,
                  created_at, updated_at)
                VALUES(?, ?, '', '', '', ?, X'', 0, 0, 'plate', '', '', '', '', 1, 0, 1, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(insert)) {
            ps.setString(1, visualKey);
            ps.setString(2, source);
            ps.setString(3, combo);
            ps.setLong(4, nowMs);
            ps.setLong(5, nowMs);
            ps.executeUpdate();
        }
        return true;
    }

    /** B-240: clears/updates {@code placed_feasts.visual_id} for one feast (delete refresh). */
    public synchronized boolean updatePlacedFeastVisualId(String feastId, String visualId)
            throws SQLException {
        ensureOpen();
        if (feastId == null || feastId.isBlank()) {
            return false;
        }
        // B-271 (受付244d64ef): while the operation lifecycle is blocked the visual
        // id is never rewritten — report the refusal so callers skip the handoff.
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=FEAST_VISUAL_ID_UPDATE_REFUSED_BLOCKED rows kept");
            return false;
        }
        String sql = "UPDATE placed_feasts SET visual_id = ? WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, visualId == null ? "" : visualId);
            ps.setString(2, feastId);
            return ps.executeUpdate() > 0;
        }
    }

    private static DishVisualRow readDishVisual(ResultSet rs) throws SQLException {
        byte[] png = rs.getBytes("png_bytes");
        return new DishVisualRow(
                rs.getString("visual_key"),
                rs.getString("source"),
                Objects.requireNonNullElse(rs.getString("owner_uuid"), ""),
                Objects.requireNonNullElse(rs.getString("owner_name"), ""),
                Objects.requireNonNullElse(rs.getString("dish_name"), ""),
                Objects.requireNonNullElse(rs.getString("combo_hash"), ""),
                png == null ? new byte[0] : png,
                rs.getInt("png_width"),
                rs.getInt("png_height"),
                Objects.requireNonNullElse(rs.getString("vessel"), "plate"),
                Objects.requireNonNullElse(rs.getString("vessel_color"), ""),
                Objects.requireNonNullElse(rs.getString("vessel_rim_color"), ""),
                Objects.requireNonNullElse(rs.getString("fill_color"), ""),
                Objects.requireNonNullElse(rs.getString("voxel_json"), ""),
                rs.getInt("revision"),
                rs.getInt("reroll_count"),
                rs.getInt("deleted") != 0,
                rs.getLong("created_at"),
                rs.getLong("updated_at"));
    }

    // =========================================================================
    // 7b. daily_request_claims (B-262 daily ingredient request)
    // =========================================================================

    public synchronized Optional<DailyRequestClaimRow> findDailyRequestClaim(
            String dayKey, UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "SELECT day_key, player_uuid, ingredient_id, required_count, reward_coins, "
                + "reward_seed_id, status, created_at_ms, completed_at_ms "
                + "FROM daily_request_claims WHERE day_key = ? AND player_uuid = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, dayKey);
            ps.setString(2, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(readDailyRequestClaim(rs));
                }
                return Optional.empty();
            }
        }
    }

    /** Atomically reserves today's request for {@code row.playerUuid()}; {@code false} when a row already exists. */
    public synchronized boolean insertDailyRequestClaim(DailyRequestClaimRow row) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(row, "row");
        String sql = """
                INSERT OR IGNORE INTO daily_request_claims(
                  day_key, player_uuid, ingredient_id, required_count, reward_coins,
                  reward_seed_id, status, created_at_ms, completed_at_ms)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.dayKey());
            ps.setString(2, row.playerUuid());
            ps.setString(3, row.ingredientId());
            ps.setInt(4, Math.max(1, row.requiredCount()));
            ps.setLong(5, Math.max(0L, row.rewardCoins()));
            ps.setString(6, row.rewardSeedId());
            ps.setString(7, row.status() == null || row.status().isBlank()
                    ? DailyRequestClaimRow.STATUS_PENDING : row.status());
            ps.setLong(8, row.createdAtMs());
            ps.setLong(9, Math.max(0L, row.completedAtMs()));
            return ps.executeUpdate() == 1;
        }
    }

    /** Marks a PENDING claim COMPLETED; {@code false} when no PENDING row matches. */
    public synchronized boolean markDailyRequestCompleted(
            String dayKey, UUID playerUuid, long completedAtMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "UPDATE daily_request_claims SET status = ?, completed_at_ms = ? "
                + "WHERE day_key = ? AND player_uuid = ? AND status = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, DailyRequestClaimRow.STATUS_COMPLETED);
            ps.setLong(2, Math.max(0L, completedAtMs));
            ps.setString(3, dayKey);
            ps.setString(4, playerUuid.toString());
            ps.setString(5, DailyRequestClaimRow.STATUS_PENDING);
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * Marks a PENDING/REFUND_PENDING claim REFUNDED (reward clawed back, confirmed);
     * {@code false} when no matching in-flight row exists.
     */
    public synchronized boolean markDailyRequestRefunded(
            String dayKey, UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "UPDATE daily_request_claims SET status = ? "
                + "WHERE day_key = ? AND player_uuid = ? AND status IN (?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, DailyRequestClaimRow.STATUS_REFUNDED);
            ps.setString(2, dayKey);
            ps.setString(3, playerUuid.toString());
            ps.setString(4, DailyRequestClaimRow.STATUS_PENDING);
            ps.setString(5, DailyRequestClaimRow.STATUS_REFUND_PENDING);
            return ps.executeUpdate() == 1;
        }
    }

    /** Marks a PENDING claim REFUND_PENDING (clawback outcome unknown, re-query on next claim). */
    public synchronized boolean markDailyRequestRefundPending(
            String dayKey, UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "UPDATE daily_request_claims SET status = ? "
                + "WHERE day_key = ? AND player_uuid = ? AND status = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, DailyRequestClaimRow.STATUS_REFUND_PENDING);
            ps.setString(2, dayKey);
            ps.setString(3, playerUuid.toString());
            ps.setString(4, DailyRequestClaimRow.STATUS_PENDING);
            return ps.executeUpdate() == 1;
        }
    }

    /** Reverts a REFUND_PENDING claim back to PENDING (re-query proved the clawback never charged). */
    public synchronized boolean markDailyRequestPending(
            String dayKey, UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "UPDATE daily_request_claims SET status = ? "
                + "WHERE day_key = ? AND player_uuid = ? AND status = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, DailyRequestClaimRow.STATUS_PENDING);
            ps.setString(2, dayKey);
            ps.setString(3, playerUuid.toString());
            ps.setString(4, DailyRequestClaimRow.STATUS_REFUND_PENDING);
            return ps.executeUpdate() == 1;
        }
    }

    /**
     * B-262 P1-1: atomically (single TX) marks the PENDING claim COMPLETED and inserts the
     * reward-seed pending-delivery row ({@code item_kind="seed"}). Either both commit or
     * neither does; {@code false} means the claim was not PENDING (nothing written).
     */
    public synchronized boolean completeDailyRequestWithSeedDelivery(
            String dayKey, UUID playerUuid, long completedAtMs, String deliveryId, String seedCropId)
            throws SQLException {
        ensureOpen();
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(deliveryId, "deliveryId");
        Objects.requireNonNull(seedCropId, "seedCropId");
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int updated;
            String updateSql = "UPDATE daily_request_claims SET status = ?, completed_at_ms = ? "
                    + "WHERE day_key = ? AND player_uuid = ? AND status = ?";
            try (PreparedStatement ps = connection.prepareStatement(updateSql)) {
                ps.setString(1, DailyRequestClaimRow.STATUS_COMPLETED);
                ps.setLong(2, Math.max(0L, completedAtMs));
                ps.setString(3, dayKey);
                ps.setString(4, playerUuid.toString());
                ps.setString(5, DailyRequestClaimRow.STATUS_PENDING);
                updated = ps.executeUpdate();
            }
            if (updated != 1) {
                connection.rollback();
                return false;
            }
            String insertSql = """
                    INSERT INTO pending_deliveries(id, player_uuid, item_kind, item_id, amount, coins_paid, created_at, delivered_count)
                    VALUES(?, ?, ?, ?, ?, ?, ?, 0)
                    """;
            try (PreparedStatement ps = connection.prepareStatement(insertSql)) {
                ps.setString(1, deliveryId);
                ps.setString(2, playerUuid.toString());
                ps.setString(3, "seed");
                ps.setString(4, seedCropId);
                ps.setInt(5, 1);
                ps.setLong(6, 0L);
                ps.setLong(7, Math.max(0L, completedAtMs));
                ps.executeUpdate();
            }
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /** Deletes a claim row only while PENDING/REFUND_PENDING (COMPLETED/REFUNDED are terminal records). */
    public synchronized boolean deleteDailyRequestClaim(String dayKey, UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(dayKey, "dayKey");
        Objects.requireNonNull(playerUuid, "playerUuid");
        String sql = "DELETE FROM daily_request_claims WHERE day_key = ? AND player_uuid = ? "
                + "AND status IN (?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, dayKey);
            ps.setString(2, playerUuid.toString());
            ps.setString(3, DailyRequestClaimRow.STATUS_PENDING);
            ps.setString(4, DailyRequestClaimRow.STATUS_REFUND_PENDING);
            return ps.executeUpdate() == 1;
        }
    }

    private static DailyRequestClaimRow readDailyRequestClaim(ResultSet rs) throws SQLException {
        return new DailyRequestClaimRow(
                rs.getString("day_key"),
                rs.getString("player_uuid"),
                rs.getString("ingredient_id"),
                rs.getInt("required_count"),
                rs.getLong("reward_coins"),
                rs.getString("reward_seed_id"),
                rs.getString("status"),
                rs.getLong("created_at_ms"),
                rs.getLong("completed_at_ms"));
    }

    // =========================================================================
    // 8. pending_deliveries (offline shop purchase durability)
    // =========================================================================

    public synchronized void insertPendingDelivery(PendingDeliveryRow row) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(row, "row");
        String sql = """
                INSERT OR IGNORE INTO pending_deliveries(id, player_uuid, item_kind, item_id, amount, coins_paid, created_at, delivered_count)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.playerUuid());
            ps.setString(3, row.itemKind());
            ps.setString(4, row.itemId());
            ps.setInt(5, Math.max(1, row.amount()));
            ps.setLong(6, Math.max(0L, row.coinsPaid()));
            ps.setLong(7, row.createdAtMs());
            ps.setInt(8, Math.max(0, row.deliveredCount()));
            ps.executeUpdate();
        }
    }

    /**
     * R3-P1-2: inserts a whole batch of outbox entries into {@code pending_deliveries} in ONE
     * transaction under stable deterministic ids ({@code batchKey:index}). A failure on any
     * entry (SQL or runtime) rolls back the entire prefix, and retrying with the same
     * {@code batchKey} reuses the same ids ({@code INSERT OR IGNORE}), so a retry can never
     * duplicate an already-inserted prefix. The test hook fires before the second entry.
     */
    public synchronized AtomicPendingBatchResult insertPendingDeliveriesAtomic(
            String batchKey, List<OutboxEntry> outboxEntries, long nowMs) throws SQLException {
        if (outboxEntries == null || outboxEntries.isEmpty()) {
            return new AtomicPendingBatchResult(true, List.of());
        }
        if (batchKey == null || batchKey.isBlank()) {
            throw new IllegalArgumentException("batchKey must not be null or blank");
        }
        ensureOpen();
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            List<String> ids = new ArrayList<>(outboxEntries.size());
            String sql = """
                    INSERT OR IGNORE INTO pending_deliveries(id, player_uuid, item_kind, item_id, amount, coins_paid, created_at, delivered_count)
                    VALUES(?, ?, ?, ?, ?, 0, ?, 0)
                    """;
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                for (int idx = 0; idx < outboxEntries.size(); idx++) {
                    if (idx > 0) {
                        invokeTxHook();
                    }
                    OutboxEntry entry = Objects.requireNonNull(outboxEntries.get(idx), "outbox entry");
                    String id = batchKey + ":" + idx;
                    ps.setString(1, id);
                    ps.setString(2, Objects.requireNonNull(entry.playerUuid(), "outbox entry playerUuid").toString());
                    ps.setString(3, entry.kind() == null ? "" : entry.kind());
                    ps.setString(4, entry.itemId() == null ? "" : entry.itemId());
                    ps.setInt(5, Math.max(1, entry.amount()));
                    ps.setLong(6, nowMs);
                    ps.executeUpdate();
                    ids.add(id);
                }
            }
            connection.commit();
            return new AtomicPendingBatchResult(true, List.copyOf(ids));
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * R4-P1-1/P1-3 shared contract: tries the single-transaction SQLite batch first; on any
     * {@link SQLException} or {@link RuntimeException} (the SQLite transaction has already been
     * fully rolled back, so no prefix survives) the same deterministic ids
     * ({@code batchKey:index}) are fsynced into the durability journal as fallback rows.
     * Returns {@code true} only when the batch is durable in either store. Lock order is always
     * {@code CookingDatabase -> DurabilityJournal}.
     */
    public synchronized boolean persistPendingDeliveriesAtomicWithJournalFallback(
            String batchKey,
            List<OutboxEntry> outboxEntries,
            long nowMs,
            java.util.function.Consumer<String> warnLogger) {
        if (outboxEntries == null || outboxEntries.isEmpty()) {
            return true;
        }
        try {
            AtomicPendingBatchResult result = insertPendingDeliveriesAtomic(batchKey, outboxEntries, nowMs);
            return result.committed();
        } catch (SQLException | RuntimeException ex) {
            String message = "b271-cooking-db reason=ATOMIC_DELIVERY_INSERT_FAILED ex="
                    + ex.getClass().getSimpleName() + " count=" + outboxEntries.size()
                    + "; falling back to durability journal";
            if (warnLogger != null) {
                try {
                    warnLogger.accept(message);
                } catch (RuntimeException ignored) {
                    // A broken warn logger must never block the durable journal fallback.
                }
            }
            LOGGER.log(Level.SEVERE, message);
            List<PendingDeliveryRow> fallbackRows = new ArrayList<>(outboxEntries.size());
            try {
                for (int idx = 0; idx < outboxEntries.size(); idx++) {
                    OutboxEntry entry = Objects.requireNonNull(outboxEntries.get(idx), "outbox entry");
                    fallbackRows.add(new PendingDeliveryRow(
                            batchKey + ":" + idx,
                            Objects.requireNonNull(entry.playerUuid(), "outbox entry playerUuid").toString(),
                            entry.kind() == null ? "" : entry.kind(),
                            entry.itemId() == null ? "" : entry.itemId(),
                            Math.max(1, entry.amount()),
                            0L,
                            nowMs));
                }
            } catch (RuntimeException generationEx) {
                LOGGER.log(Level.SEVERE, "b271-cooking-db reason=FALLBACK_ROWS_BUILD_FAILED ex="
                        + generationEx.getClass().getSimpleName() + " count=" + outboxEntries.size()
                        + "; deliveries are NOT durable");
                return false;
            }
            return durabilityJournal.appendPendingDeliveryFallbackBatch(fallbackRows);
        }
    }

    public synchronized List<PendingDeliveryRow> listPendingDeliveries(UUID playerUuid) throws SQLException {
        ensureOpen();
        String sql = "SELECT id, player_uuid, item_kind, item_id, amount, coins_paid, created_at, delivered_count "
                + "FROM pending_deliveries WHERE player_uuid = ? ORDER BY created_at ASC";
        Map<String, PendingDeliveryRow> merged = new LinkedHashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    PendingDeliveryRow row = readPendingDelivery(rs);
                    merged.put(row.id(), row);
                }
            }
        }
        for (PendingDeliveryRow row : durabilityJournal.readPendingDeliveryFallbacks(playerUuid)) {
            merged.putIfAbsent(row.id(), row);
        }
        List<PendingDeliveryRow> out = new ArrayList<>(merged.values());
        out.sort(Comparator.comparingLong(PendingDeliveryRow::createdAtMs));
        return List.copyOf(out);
    }

    /**
     * Finds one pending delivery by numeric id (outbox rows use numeric-string ids, R2-P1-1).
     * Delegates to the string-keyed variant so UUID-string shop ids work the same way.
     */
    public synchronized Optional<PendingDeliveryRow> findPendingDelivery(long id) throws SQLException {
        return findPendingDelivery(String.valueOf(id));
    }

    /** Finds one pending delivery by its exact {@code pending_deliveries.id} string. */
    public synchronized Optional<PendingDeliveryRow> findPendingDelivery(String id) throws SQLException {
        ensureOpen();
        String sql = "SELECT id, player_uuid, item_kind, item_id, amount, coins_paid, created_at, delivered_count "
                + "FROM pending_deliveries WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(readPendingDelivery(rs));
                }
            }
        }
        return durabilityJournal.readPendingDeliveryFallbackById(id);
    }

    /**
     * R2-P1-1: monotonically records how many units of a pending delivery were already handed
     * over, so a failure after partial handover never re-delivers the whole amount.
     *
     * @return {@code true} when a row was updated
     */
    public synchronized boolean updatePendingDeliveryProgress(long id, int deliveredCount) throws SQLException {
        return updatePendingDeliveryProgress(String.valueOf(id), deliveredCount);
    }

    /** String-keyed variant covering UUID-string shop-purchase ids as well as numeric outbox ids. */
    public synchronized boolean updatePendingDeliveryProgress(String id, int deliveredCount) throws SQLException {
        ensureOpen();
        // B-271 §8.3 (revised): progress mirrors are not confirmed while the operation
        // lifecycle is blocked (legacy load incomplete or operation journal degraded).
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=PROGRESS_UPDATE_REFUSED_BLOCKED progress kept");
            return false;
        }
        String sql = "UPDATE pending_deliveries SET delivered_count = MAX(delivered_count, ?) WHERE id = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, Math.max(0, deliveredCount));
            ps.setString(2, id);
            return ps.executeUpdate() > 0;
        }
    }

    private static PendingDeliveryRow readPendingDelivery(ResultSet rs) throws SQLException {
        return new PendingDeliveryRow(
                rs.getString("id"),
                rs.getString("player_uuid"),
                rs.getString("item_kind"),
                rs.getString("item_id"),
                rs.getInt("amount"),
                rs.getLong("coins_paid"),
                rs.getLong("created_at"),
                rs.getInt("delivered_count"));
    }

    public synchronized boolean deletePendingDelivery(String id) throws SQLException {
        ensureOpen();
        // B-271 §8.3 (revised): while the operation lifecycle is blocked, rows are never
        // deleted or confirmed from this store; callers keep them for a repaired restart.
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=DELETE_DELIVERY_REFUSED_BLOCKED rows kept");
            return false;
        }
        boolean deleted;
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM pending_deliveries WHERE id = ?")) {
            ps.setString(1, id);
            deleted = ps.executeUpdate() > 0;
        }
        if (!deleted) {
            deleted = durabilityJournal.consumeCompletedFallbackDelivery(id);
        }
        if (deleted) {
            maybeCompactDurabilityJournal();
        }
        return deleted;
    }

    // =========================================================================
    // 8. placed_stations (B-185 v2: all placeable utensil stations)
    // =========================================================================

    public synchronized void insertPlacedStation(PlacedStationRow row) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(row, "row");
        String sql = """
                INSERT INTO placed_stations(id, station_type, world, x, y, z, yaw, owner_uuid, placed_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.id());
            ps.setString(2, row.stationType());
            ps.setString(3, row.world());
            ps.setInt(4, row.x());
            ps.setInt(5, row.y());
            ps.setInt(6, row.z());
            ps.setFloat(7, row.yaw());
            ps.setString(8, row.ownerUuid());
            ps.setLong(9, row.placedAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized Optional<PlacedStationRow> findPlacedStation(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM placed_stations WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readPlacedStation(rs)) : Optional.empty();
            }
        }
    }

    public synchronized Optional<PlacedStationRow> findPlacedStationAt(String world, int x, int y, int z)
            throws SQLException {
        ensureOpen();
        String sql = "SELECT * FROM placed_stations WHERE world = ? AND x = ? AND y = ? AND z = ? LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, world);
            ps.setInt(2, x);
            ps.setInt(3, y);
            ps.setInt(4, z);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readPlacedStation(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<PlacedStationRow> listAllPlacedStations() throws SQLException {
        ensureOpen();
        List<PlacedStationRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM placed_stations ORDER BY placed_at ASC")) {
            while (rs.next()) {
                out.add(readPlacedStation(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<PlacedStationRow> listPlacedStationsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        List<PlacedStationRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM placed_stations WHERE owner_uuid = ? ORDER BY placed_at ASC")) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readPlacedStation(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    /** Count of stations of one type owned by a player (per-type cap: limits.max-stations-per-type-per-player). */
    public synchronized int countOwnedByType(UUID ownerUuid, String stationType) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        String sql = "SELECT COUNT(*) FROM placed_stations WHERE owner_uuid = ? AND station_type = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            ps.setString(2, stationType == null ? "" : stationType);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized int countOwnedByType(UUID ownerUuid, DishStation stationType) throws SQLException {
        return countOwnedByType(ownerUuid, stationType == null ? "" : stationType.name());
    }

    /**
     * Count variant keyed by utensil; matches rows stored under the station name
     * (canonical), the utensil enum name, or the utensil id.
     */
    public synchronized int countOwnedByType(UUID ownerUuid, UtensilType utensilType) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        if (utensilType == null) {
            return 0;
        }
        String sql = "SELECT COUNT(*) FROM placed_stations WHERE owner_uuid = ? AND station_type IN (?, ?, ?)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, ownerUuid.toString());
            ps.setString(2, utensilType.station().name());
            ps.setString(3, utensilType.name());
            ps.setString(4, utensilType.id());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized int countPlacedStationsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM placed_stations WHERE owner_uuid = ?")) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    public synchronized boolean deletePlacedStation(String id) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM placed_stations WHERE id = ?")) {
            ps.setString(1, id);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * P1-3 support / R2-P2-2: atomically deletes a smoker job and its placed station in one
     * transaction, so a failure cannot leave a stale job that resurrects refunded ingredients
     * after restart. Rolls back on {@link SQLException} <b>or</b> {@link RuntimeException} and
     * always restores the previous autoCommit value.
     *
     * @return {@code true} when the placed station existed and both rows were deleted;
     *         {@code false} (after rollback) when no station row matched
     */
    public synchronized boolean deleteStationAndSmokerJob(String stationId) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(stationId, "stationId");
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM smoker_jobs WHERE station_id = ?")) {
                ps.setString(1, stationId);
                ps.executeUpdate();
            }
            invokeTxHook();
            int removedStations;
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM placed_stations WHERE id = ?")) {
                ps.setString(1, stationId);
                removedStations = ps.executeUpdate();
            }
            if (removedStations == 0) {
                connection.rollback();
                return false;
            }
            connection.commit();
            return true;
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * R2-P1-2 durable outbox: deletes the smoker job and inserts every refund entry into
     * {@code pending_deliveries} in ONE transaction. Either the job survives untouched (no
     * entries written) or both the deletion and all outbox rows commit, so a crash can never
     * lose the refund obligation. Generated delivery ids are numeric (stored as numeric strings
     * in the legacy TEXT id column) and are returned for progress tracking / journal correlation.
     */
    public synchronized OutboxCommitResult cancelSmokerJobToOutbox(
            String stationId, List<OutboxEntry> refundEntries, long nowMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(stationId, "stationId");
        List<OutboxEntry> entries = refundEntries == null ? List.of() : refundEntries;
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int removedJobs;
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM smoker_jobs WHERE station_id = ?")) {
                ps.setString(1, stationId);
                removedJobs = ps.executeUpdate();
            }
            if (removedJobs == 0) {
                connection.rollback();
                return new OutboxCommitResult(false, List.of());
            }
            invokeTxHook();
            List<Long> deliveryIds = new ArrayList<>();
            for (OutboxEntry entry : entries) {
                deliveryIds.add(insertOutboxEntry(entry, nowMs));
            }
            if (!deliveryIds.isEmpty()) {
                persistPendingDeliverySeq(deliveryIds.get(deliveryIds.size() - 1));
            }
            connection.commit();
            return new OutboxCommitResult(true, deliveryIds);
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * R2-P1-2 durable outbox: deletes the smoker job and inserts the finished result into
     * {@code pending_deliveries} in ONE transaction (a {@code null} result entry deletes the job
     * with an empty outbox). Nothing is handed over in-game by this method.
     */
    public synchronized OutboxCommitResult claimSmokerJobToOutbox(
            String stationId, OutboxEntry resultEntry, long nowMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(stationId, "stationId");
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            int removedJobs;
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM smoker_jobs WHERE station_id = ?")) {
                ps.setString(1, stationId);
                removedJobs = ps.executeUpdate();
            }
            if (removedJobs == 0) {
                connection.rollback();
                return new OutboxCommitResult(false, List.of());
            }
            invokeTxHook();
            List<Long> deliveryIds = new ArrayList<>();
            if (resultEntry != null) {
                deliveryIds.add(insertOutboxEntry(resultEntry, nowMs));
            }
            if (!deliveryIds.isEmpty()) {
                persistPendingDeliverySeq(deliveryIds.get(deliveryIds.size() - 1));
            }
            connection.commit();
            return new OutboxCommitResult(true, deliveryIds);
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * R2-P1-2 durable outbox: deletes the smoker job and the placed station and inserts every
     * outbox entry (material refunds + utensil return) into {@code pending_deliveries} in ONE
     * transaction. Rolls back (job restored) when no station row matched.
     */
    public synchronized OutboxCommitResult removeStationAndJobToOutbox(
            String stationId, List<OutboxEntry> outboxEntries, long nowMs) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(stationId, "stationId");
        List<OutboxEntry> entries = outboxEntries == null ? List.of() : outboxEntries;
        boolean prevAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM smoker_jobs WHERE station_id = ?")) {
                ps.setString(1, stationId);
                ps.executeUpdate();
            }
            invokeTxHook();
            int removedStations;
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM placed_stations WHERE id = ?")) {
                ps.setString(1, stationId);
                removedStations = ps.executeUpdate();
            }
            if (removedStations == 0) {
                connection.rollback();
                return new OutboxCommitResult(false, List.of());
            }
            List<Long> deliveryIds = new ArrayList<>();
            for (OutboxEntry entry : entries) {
                deliveryIds.add(insertOutboxEntry(entry, nowMs));
            }
            if (!deliveryIds.isEmpty()) {
                persistPendingDeliverySeq(deliveryIds.get(deliveryIds.size() - 1));
            }
            connection.commit();
            return new OutboxCommitResult(true, deliveryIds);
        } catch (SQLException | RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackEx) {
                ex.addSuppressed(rollbackEx);
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(prevAutoCommit);
            } catch (SQLException ignored) {
            }
        }
    }

    /**
     * Inserts one outbox row under the next numeric-string id and returns that numeric id.
     * Caller must already be inside the outbox transaction (autoCommit off); all database
     * methods are synchronized on this single connection, so the max+1 computation cannot race.
     */
    private long insertOutboxEntry(OutboxEntry entry, long nowMs) throws SQLException {
        Objects.requireNonNull(entry, "outbox entry");
        Objects.requireNonNull(entry.playerUuid(), "outbox entry playerUuid");
        long deliveryId = nextPendingDeliveryNumericId();
        String sql = """
                INSERT INTO pending_deliveries(id, player_uuid, item_kind, item_id, amount, coins_paid, created_at, delivered_count)
                VALUES(?, ?, ?, ?, ?, 0, ?, 0)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, String.valueOf(deliveryId));
            ps.setString(2, entry.playerUuid().toString());
            ps.setString(3, entry.kind() == null ? "" : entry.kind());
            ps.setString(4, entry.itemId() == null ? "" : entry.itemId());
            ps.setInt(5, Math.max(1, entry.amount()));
            ps.setLong(6, nowMs);
            ps.executeUpdate();
        }
        return deliveryId;
    }

    /**
     * Strictly monotonic outbox id allocation: max of (persisted sequence value, live
     * {@code pending_deliveries} ids, ids recorded in the durability journal) + 1. The
     * persisted sequence keeps ids unique even after completed deliveries empty the table,
     * so an id the journal already holds as {@code DELIVERY_DONE} is never reissued.
     */
    private long nextPendingDeliveryNumericId() throws SQLException {
        long lastSeq = 0L;
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT COALESCE(last_id, 0) FROM pending_delivery_seq WHERE k = 1")) {
            if (rs.next()) {
                lastSeq = rs.getLong(1);
            }
        }
        long maxPending = 0L;
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT COALESCE(MAX(CAST(id AS INTEGER)), 0) FROM pending_deliveries")) {
            if (rs.next()) {
                maxPending = rs.getLong(1);
            }
        }
        long maxJournal = durabilityJournal.maxNumericDeliveryId();
        return Math.max(Math.max(lastSeq, maxPending), maxJournal) + 1L;
    }

    /**
     * Persists the highest id allocated by the current outbox transaction. Call inside that
     * transaction (before commit): rollback also rolls the sequence back with it, while every
     * committed id is guaranteed never to be reissued.
     */
    private void persistPendingDeliverySeq(long lastAllocatedId) throws SQLException {
        String sql = "INSERT INTO pending_delivery_seq(k, last_id) VALUES(1, ?) "
                + "ON CONFLICT(k) DO UPDATE SET last_id = MAX(last_id, excluded.last_id)";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setLong(1, lastAllocatedId);
            ps.executeUpdate();
        }
    }

    private static PlacedStationRow readPlacedStation(ResultSet rs) throws SQLException {
        return new PlacedStationRow(
                rs.getString("id"),
                rs.getString("station_type"),
                rs.getString("world"),
                rs.getInt("x"),
                rs.getInt("y"),
                rs.getInt("z"),
                rs.getFloat("yaw"),
                rs.getString("owner_uuid"),
                rs.getLong("placed_at"));
    }

    // =========================================================================
    // 9. smoker_jobs (B-185 v2 §3.4: wall-clock aging survives restarts/unloads)
    // =========================================================================

    public synchronized void upsertSmokerJob(SmokerJobRow row) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(row, "row");
        String sql = """
                INSERT INTO smoker_jobs(
                  station_id, owner_uuid, owner_name, ingredients_json, seasonings_json,
                  fish_json, rank_level, started_at_ms)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(station_id) DO UPDATE SET
                  owner_uuid = excluded.owner_uuid,
                  owner_name = excluded.owner_name,
                  ingredients_json = excluded.ingredients_json,
                  seasonings_json = excluded.seasonings_json,
                  fish_json = excluded.fish_json,
                  rank_level = excluded.rank_level,
                  started_at_ms = excluded.started_at_ms
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.stationId());
            ps.setString(2, row.ownerUuid());
            ps.setString(3, row.ownerName());
            ps.setString(4, row.ingredientsJson());
            ps.setString(5, row.seasoningsJson());
            ps.setString(6, row.fishJson());
            ps.setInt(7, row.rankLevel());
            ps.setLong(8, row.startedAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized Optional<SmokerJobRow> findSmokerJob(String stationId) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("SELECT * FROM smoker_jobs WHERE station_id = ?")) {
            ps.setString(1, stationId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(readSmokerJob(rs)) : Optional.empty();
            }
        }
    }

    public synchronized List<SmokerJobRow> listAllSmokerJobs() throws SQLException {
        ensureOpen();
        List<SmokerJobRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM smoker_jobs ORDER BY started_at_ms ASC")) {
            while (rs.next()) {
                out.add(readSmokerJob(rs));
            }
        }
        return List.copyOf(out);
    }

    public synchronized List<SmokerJobRow> listSmokerJobsByOwner(UUID ownerUuid) throws SQLException {
        ensureOpen();
        List<SmokerJobRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM smoker_jobs WHERE owner_uuid = ? ORDER BY started_at_ms ASC")) {
            ps.setString(1, ownerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readSmokerJob(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized boolean deleteSmokerJob(String stationId) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement("DELETE FROM smoker_jobs WHERE station_id = ?")) {
            ps.setString(1, stationId);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * Admin fast-forward (§3.4): moves every job's start {@code deltaMs} into the past.
     *
     * @return number of jobs updated
     */
    public synchronized int fastForwardAll(long deltaMs) throws SQLException {
        ensureOpen();
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE smoker_jobs SET started_at_ms = started_at_ms - ?")) {
            ps.setLong(1, deltaMs);
            return ps.executeUpdate();
        }
    }

    private static SmokerJobRow readSmokerJob(ResultSet rs) throws SQLException {
        return new SmokerJobRow(
                rs.getString("station_id"),
                rs.getString("owner_uuid"),
                rs.getString("owner_name"),
                rs.getString("ingredients_json"),
                rs.getString("seasonings_json"),
                rs.getString("fish_json"),
                rs.getInt("rank_level"),
                rs.getLong("started_at_ms"));
    }

    // =========================================================================
    // 10. pending_refunds (B-222: durable refund obligations, same-key retry)
    // =========================================================================

    public synchronized void insertPendingRefund(PendingRefundRow row) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(row, "row");
        String sql = """
                INSERT OR IGNORE INTO pending_refunds(idempotency_key, player_uuid, coins, reason, created_at)
                VALUES(?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.idempotencyKey());
            ps.setString(2, row.playerUuid());
            ps.setLong(3, Math.max(0L, row.coins()));
            ps.setString(4, row.reason());
            ps.setLong(5, row.createdAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized void insertPendingRefund(
            String idempotencyKey, UUID playerUuid, long coins, String reason, long createdAtMs)
            throws SQLException {
        insertPendingRefund(new PendingRefundRow(
                idempotencyKey,
                playerUuid == null ? "" : playerUuid.toString(),
                coins,
                reason == null ? "" : reason,
                createdAtMs));
    }

    public synchronized List<PendingRefundRow> listAllPendingRefunds() throws SQLException {
        ensureOpen();
        List<PendingRefundRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM pending_refunds ORDER BY created_at ASC")) {
            while (rs.next()) {
                out.add(readPendingRefund(rs));
            }
        }
        return List.copyOf(out);
    }

    /** Alias for {@link #listAllPendingRefunds()}. */
    public synchronized List<PendingRefundRow> listPendingRefunds() throws SQLException {
        return listAllPendingRefunds();
    }

    public synchronized List<PendingRefundRow> listPendingRefundsForPlayer(UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        List<PendingRefundRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM pending_refunds WHERE player_uuid = ? ORDER BY created_at ASC")) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readPendingRefund(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    /** Alias for {@link #listPendingRefundsForPlayer(UUID)}. */
    public synchronized List<PendingRefundRow> listForPlayer(UUID playerUuid) throws SQLException {
        return listPendingRefundsForPlayer(playerUuid);
    }

    public synchronized boolean deletePendingRefund(String idempotencyKey) throws SQLException {
        ensureOpen();
        // B-271 §8.3 (revised): never delete/confirm a pending refund while blocked.
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=DELETE_REFUND_REFUSED_BLOCKED row kept");
            return false;
        }
        boolean removed;
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM pending_refunds WHERE idempotency_key = ?")) {
            ps.setString(1, idempotencyKey);
            removed = ps.executeUpdate() > 0;
        }
        if (removed) {
            maybeCompactDurabilityJournal();
        }
        return removed;
    }

    private static PendingRefundRow readPendingRefund(ResultSet rs) throws SQLException {
        return new PendingRefundRow(
                rs.getString("idempotency_key"),
                rs.getString("player_uuid"),
                rs.getLong("coins"),
                rs.getString("reason"),
                rs.getLong("created_at"));
    }

    // =========================================================================
    // 11. pending_ai_charges (P1-6: unresolved COMMIT_UNKNOWN overflow charges)
    // =========================================================================

    public synchronized void insertPendingAiCharge(PendingAiChargeRow row) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(row, "row");
        String sql = """
                INSERT OR IGNORE INTO pending_ai_charges(charge_key, refund_key, player_uuid, coins, reason, created_at)
                VALUES(?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, row.chargeKey());
            ps.setString(2, row.refundKey());
            ps.setString(3, row.playerUuid());
            ps.setLong(4, Math.max(0L, row.coins()));
            ps.setString(5, row.reason());
            ps.setLong(6, row.createdAtMs());
            ps.executeUpdate();
        }
    }

    public synchronized void insertPendingAiCharge(
            String chargeKey, String refundKey, String playerUuid, long coins, String reason, long createdAtMs)
            throws SQLException {
        insertPendingAiCharge(new PendingAiChargeRow(chargeKey, refundKey, playerUuid, coins, reason, createdAtMs));
    }

    public synchronized void insertPendingAiCharge(
            String chargeKey, String refundKey, UUID playerUuid, long coins, String reason, long createdAtMs)
            throws SQLException {
        insertPendingAiCharge(new PendingAiChargeRow(
                chargeKey, refundKey, playerUuid == null ? "" : playerUuid.toString(), coins, reason, createdAtMs));
    }

    public synchronized List<PendingAiChargeRow> listAllPendingAiCharges() throws SQLException {
        ensureOpen();
        List<PendingAiChargeRow> out = new ArrayList<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery("SELECT * FROM pending_ai_charges ORDER BY created_at ASC")) {
            while (rs.next()) {
                out.add(readPendingAiCharge(rs));
            }
        }
        return List.copyOf(out);
    }

    /** Alias for {@link #listAllPendingAiCharges()}. */
    public synchronized List<PendingAiChargeRow> listPendingAiCharges() throws SQLException {
        return listAllPendingAiCharges();
    }

    public synchronized List<PendingAiChargeRow> listPendingAiChargesForPlayer(UUID playerUuid) throws SQLException {
        ensureOpen();
        Objects.requireNonNull(playerUuid, "playerUuid");
        List<PendingAiChargeRow> out = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT * FROM pending_ai_charges WHERE player_uuid = ? ORDER BY created_at ASC")) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(readPendingAiCharge(rs));
                }
            }
        }
        return List.copyOf(out);
    }

    public synchronized boolean deletePendingAiCharge(String chargeKey) throws SQLException {
        ensureOpen();
        // B-271 §8.3 (revised): never delete/confirm a pending charge while blocked.
        if (isOperationLifecycleBlocked()) {
            LOGGER.log(Level.SEVERE, "b271-cooking-db reason=DELETE_CHARGE_REFUSED_BLOCKED row kept");
            return false;
        }
        boolean removed;
        try (PreparedStatement ps = connection.prepareStatement(
                "DELETE FROM pending_ai_charges WHERE charge_key = ?")) {
            ps.setString(1, chargeKey);
            removed = ps.executeUpdate() > 0;
        }
        if (removed) {
            maybeCompactDurabilityJournal();
        }
        return removed;
    }

    private static PendingAiChargeRow readPendingAiCharge(ResultSet rs) throws SQLException {
        return new PendingAiChargeRow(
                rs.getString("charge_key"),
                rs.getString("refund_key"),
                rs.getString("player_uuid"),
                rs.getLong("coins"),
                rs.getString("reason"),
                rs.getLong("created_at"));
    }

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        IOException failure = null;
        try {
            connection.close();
        } catch (SQLException ex) {
            failure = new IOException("failed to close cooking db", ex);
        } finally {
            // Always release the operation journal writer lock, even when the DB close fails.
            closeOperationJournalQuietly();
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void closeOperationJournalQuietly() {
        CookingOperationJournal ops = operationJournal;
        if (ops != null) {
            try {
                ops.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void ensureOpen() throws SQLException {
        if (closed) {
            throw new SQLException("cooking db is closed");
        }
    }

    private static void closeQuietly(Connection conn) {
        if (conn != null) {
            try {
                conn.close();
            } catch (SQLException ignored) {
            }
        }
    }

    private static Set<String> parseCsvSet(String raw) {
        if (raw == null || raw.isBlank()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.strip();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    static String encodeStringList(List<String> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(escapeJson(items.get(i))).append('"');
        }
        return sb.append(']').toString();
    }

    static List<String> decodeStringList(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.strip())) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        String s = json.strip();
        int i = 0;
        while (i < s.length()) {
            if (s.charAt(i) == '"') {
                int[] nextIdx = new int[1];
                String parsed = readJsonString(s, i, nextIdx);
                out.add(parsed);
                i = nextIdx[0];
            } else {
                i++;
            }
        }
        return List.copyOf(out);
    }

    static String encodeBuffs(List<BuffSpec> buffs) {
        if (buffs == null || buffs.isEmpty()) {
            return "[]";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < buffs.size(); i++) {
            BuffSpec b = buffs.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"t\":\"").append(escapeJson(b.effectType())).append("\",")
                    .append("\"a\":").append(b.amplifier()).append(',')
                    .append("\"d\":").append(b.durationSeconds()).append(',')
                    .append("\"s\":").append(b.satiety()).append('}');
        }
        return sb.append(']').toString();
    }

    static List<BuffSpec> decodeBuffs(String json) {
        if (json == null || json.isBlank() || "[]".equals(json.strip())) {
            return List.of();
        }
        List<BuffSpec> out = new ArrayList<>();
        int idx = 0;
        while ((idx = json.indexOf('{', idx)) >= 0) {
            int end = json.indexOf('}', idx);
            if (end < 0) break;
            String obj = json.substring(idx + 1, end);
            String t = extractStringField(obj, "t");
            int a = extractIntField(obj, "a", 0);
            int d = extractIntField(obj, "d", 180);
            boolean s = extractBoolField(obj, "s");
            if (!t.isEmpty() || s) {
                out.add(new BuffSpec(t, a, d, s));
            }
            idx = end + 1;
        }
        return List.copyOf(out);
    }

    private static String extractStringField(String obj, String key) {
        String pat = "\"" + key + "\":\"";
        int p = obj.indexOf(pat);
        if (p < 0) return "";
        int[] nextIdx = new int[1];
        return readJsonString(obj, p + pat.length() - 1, nextIdx);
    }

    private static int extractIntField(String obj, String key, int def) {
        String pat = "\"" + key + "\":";
        int p = obj.indexOf(pat);
        if (p < 0) return def;
        int start = p + pat.length();
        int end = start;
        while (end < obj.length() && (Character.isDigit(obj.charAt(end)) || obj.charAt(end) == '-')) end++;
        try {
            return Integer.parseInt(obj.substring(start, end));
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private static boolean extractBoolField(String obj, String key) {
        String pat = "\"" + key + "\":";
        int p = obj.indexOf(pat);
        if (p < 0) return false;
        return obj.regionMatches(p + pat.length(), "true", 0, 4);
    }

    private static String readJsonString(String src, int openQuotePos, int[] nextPos) {
        StringBuilder sb = new StringBuilder();
        int i = openQuotePos + 1;
        while (i < src.length()) {
            char c = src.charAt(i++);
            if (c == '"') {
                nextPos[0] = i;
                return sb.toString();
            }
            if (c == '\\' && i < src.length()) {
                char esc = src.charAt(i++);
                switch (esc) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    default -> sb.append(esc);
                }
            } else {
                sb.append(c);
            }
        }
        nextPos[0] = src.length();
        return sb.toString();
    }

    private static String escapeJson(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
