package dev.fugu.cooking.feast;

import dev.fugu.cooking.ai.AiRecipeRecord;
import dev.fugu.cooking.ai.AiVesselType;
import dev.fugu.cooking.buff.CookingBuffManager;
import dev.fugu.cooking.catalog.BuffSpec;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.DishDefinition;
import dev.fugu.cooking.catalog.DishStation;
import dev.fugu.cooking.catalog.FishBonusLogic;
import dev.fugu.cooking.core.CookingBuffCaps;
import dev.fugu.cooking.core.ChefJournalMilestone;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.core.CookingKeys;
import dev.fugu.cooking.core.CookingRegionGuard;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.cooking.db.CookingDatabase.PlacedFeastRow;
import dev.fugu.cooking.db.CookingOperationJournal;
import dev.fugu.cooking.gui.CookingTexts;
import dev.fugu.cooking.items.CookingItems;
import dev.fugu.cooking.items.CookingItems.StoredDishMeta;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserPrincipal;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Manages SQLite-persisted placed feast platters ({@link ItemDisplay} + {@link TextDisplay} + {@link Interaction}),
 * progressive 3D model swaps ({@code full -> mid -> low}), 3-second eat debouncing,
 * gathering bonuses (+120s for 2+ players), chunk resync, and clean shutdown.
 */
public final class FeastDisplayManager {
    public static final String ENTITY_KIND_FEAST = "feast";

    private record BlockPosKey(String world, int x, int y, int z) {}

    private static final class FeastVisuals {
        UUID itemDisplayUuid;
        UUID textDisplayUuid;
        UUID interactionUuid;
    }

    private final Plugin plugin;
    private final CookingConfig config;
    private final CookingDatabase database;
    private final CookingBuffManager buffManager;
    private final Map<String, PlacedFeastRow> feastsById = new HashMap<>();
    private final Map<BlockPosKey, String> idByPos = new HashMap<>();
    private final Map<String, FeastVisuals> visualsById = new HashMap<>();
    private final Map<UUID, Long> lastEatMsByPlayer = new HashMap<>();
    private final Set<String> inProgressFeasts = new HashSet<>();
    /**
     * B-271 (受付244d64ef): feast ids with an unresolved FEAST_* journal operation
     * (effective ACCEPTED/PROCESSING/UNKNOWN). Held feasts are never deleted,
     * synced, cleaned up or operated on until manual reconciliation; there is no
     * automatic re-grant, re-execution or rollback.
     */
    private final Set<String> heldFeastIds = new HashSet<>();
    /**
     * Set only when the startup held-set collection itself fails: the held set is
     * then unknown, so every lifecycle-guarded path fails closed (see
     * {@link #isLifecycleBlocked()}) instead of continuing with an empty set.
     */
    private boolean heldCollectionFailed;
    private volatile boolean loadedSuccessfully;
    private volatile long loadGeneration;
    private BukkitTask ambientTask;

    public FeastDisplayManager(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingBuffManager buffManager) {
        this(plugin, config, database, buffManager, false);
    }

    private FeastDisplayManager(
            Plugin plugin,
            CookingConfig config,
            CookingDatabase database,
            CookingBuffManager buffManager,
            boolean allowNullBuffManager) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = config == null ? CookingConfig.defaults() : config;
        this.database = Objects.requireNonNull(database, "database");
        this.buffManager = allowNullBuffManager
                ? buffManager
                : Objects.requireNonNull(buffManager, "buffManager");
    }

    /**
     * Headless-test factory: builds a manager without ever initializing
     * {@link CookingBuffManager} (its static init touches {@code PotionEffectType},
     * which fails without a registry in unit tests). Production code must use the
     * four-argument constructor, which keeps {@code buffManager} mandatory; every
     * {@code buffManager} use site null-guards this test-only instance instead.
     */
    public static FeastDisplayManager withoutBuffManagerForHeadlessTest(
            Plugin plugin, CookingConfig config, CookingDatabase database) {
        return new FeastDisplayManager(plugin, config, database, null, true);
    }

    /**
     * B-271 (Dot監査 c2181385): {@code true} when feast maintenance (startup/periodic
     * cleanup, DB row deletion, world visual sync/generation) must be held because the
     * operation lifecycle is blocked. {@code null} database fails closed. Headless-
     * testable without Bukkit; this check itself fails closed (logging only the
     * exception type name, never its message) when the lifecycle probe throws,
     * and the instance gate {@link #isLifecycleBlocked()} wraps it likewise.
     */
    public static boolean isMaintenanceBlocked(CookingDatabase database) {
        try {
            return database == null || database.isOperationLifecycleBlocked();
        } catch (RuntimeException | LinkageError ex) {
            Logger.getLogger(FeastDisplayManager.class.getName()).log(Level.WARNING,
                    "b271-feast reason=FEAST_LIFECYCLE_CHECK_FAILED ex=" + ex.getClass().getSimpleName());
            return true;
        }
    }

    private boolean isLifecycleBlocked() {
        if (heldCollectionFailed) {
            return true;
        }
        try {
            return isMaintenanceBlocked(database);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_LIFECYCLE_CHECK_FAILED ex=" + ex.getClass().getSimpleName());
            return true;
        }
    }

    // ---- B-271 (受付244d64ef): staged feast operations over the operation journal ----

    private static final String KIND_FEAST_EAT = "FEAST_EAT";
    private static final String KIND_FEAST_RECLAIM = "FEAST_RECLAIM";
    private static final String KIND_FEAST_PLACE = "FEAST_PLACE";
    private static final String KIND_FEAST_CLEAR = "FEAST_CLEAR";
    private static final String KIND_FEAST_CLEAR_VISUAL = "FEAST_CLEAR_VISUAL";

    /** Outcome of one staged feast operation (durable DB stage + handoff stage). */
    public enum FeastStageOutcome {
        CONFIRMED,
        DENIED,
        UNKNOWN
    }

    /** Durable-result stage: applies the DB write and reports whether it landed. */
    @FunctionalInterface
    public interface FeastDbStage {
        boolean apply() throws SQLException;
    }

    /**
     * B-271 P2-3 / 受付2e7a8185 P1: recovery snapshot taken durably <em>before</em>
     * the DB stage of every feast mutation that changes a durable row (remaining-
     * serving decrement, last-serving eat delete, reclaim delete, clearAll delete,
     * startup expired delete) so a one-sided UNKNOWN outcome can still be
     * reconciled manually (§8.1 minimum recovery data). It carries the full
     * pre-image {@code row} plus the expected post-image: exactly one of
     * {@code expectedRow} (the row after a remaining-servings decrement:
     * {@code servingsLeft - 1} and the updated eaters) or {@code expectedDeleted}
     * (the row is deleted). {@code itemBase64} is the Base64 serialized form of
     * the reconstructable dish item when serialization was possible (headless /
     * unavailable stays {@code null} with a fixed {@code itemUnavailableReason}
     * code instead). The eight-argument auxiliary constructor keeps the legacy
     * no-expected-image form for backwards-compatible decoding of 32-field lines.
     */
    public record FeastRecoverySnapshot(
            String parentOpId,
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            PlacedFeastRow row,
            String itemBase64,
            String itemUnavailableReason,
            PlacedFeastRow expectedRow,
            boolean expectedDeleted) {

        /** Legacy form without an expected post-image (32-field encoding). */
        public FeastRecoverySnapshot(
                String parentOpId,
                String kind,
                String feastId,
                String playerUuid,
                String itemKey,
                PlacedFeastRow row,
                String itemBase64,
                String itemUnavailableReason) {
            this(parentOpId, kind, feastId, playerUuid, itemKey, row, itemBase64,
                    itemUnavailableReason, null, false);
        }
    }

    /** Builds the recovery snapshot for a parent op id before its destructive DB stage. */
    @FunctionalInterface
    public interface FeastSnapshotProvider {
        FeastRecoverySnapshot snapshotFor(String parentOpId);
    }

    /**
     * Durable snapshot store seam: production ({@link #DEFAULT_FEAST_SNAPSHOT_STORE})
     * proves the destination (parent) directory owner-only <em>before</em> creating a
     * new snapshot file, creates that file owner-only from creation (POSIX creation
     * permissions, or an ACL inherited from the already-proven parent on ACL
     * platforms), read-only verifies the created file's effective permissions and
     * its identity <em>before</em> writing through the held {@code CREATE_NEW}
     * channel, then writes + {@code force(true)} + read-back verification.
     * Identical existing content is reused only when its owner-only effective
     * permissions also strictly re-verify (re-tightening is retained for reuse
     * only, and only under a confirmed non-null trusted {@code fileKey});
     * conflicting content is refused. Any creation-time proof failure
     * refuses the save ({@code false}) with no content written (the created
     * file is removed best-effort only while the trusted {@code fileKey}
     * captured at creation still matches, with a cleanup-only strict
     * owner-only restore + trusted re-proof + delete retry when the first
     * trusted delete fails on permissions; where the provider exposes no
     * fileKey -- Windows JDK 25 measured {@code null} -- {@code creationTime}
     * is never substituted, so no delete or restore runs and the refused
     * file is retained untouched for manual reconciliation). Tests inject
     * failing/throwing stores to prove the destructive stage and the handoff
     * then never run.
     */
    @FunctionalInterface
    public interface FeastSnapshotStore {
        boolean save(Path target, byte[] content);
    }

    /** Production snapshot store; see {@link #saveFeastSnapshotDurably(Path, byte[])}. */
    public static final FeastSnapshotStore DEFAULT_FEAST_SNAPSHOT_STORE =
            (target, content) -> saveFeastSnapshotDurably(target, content);

    /**
     * Owner-only permission seam for <em>pre-existing</em> snapshot files
     * (identical-content reuse only; Dot 受付f9492460): production
     * ({@link #DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE}) strictly restricts an
     * existing file to owner-only effective access <em>and verifies it by
     * read-back</em> (POSIX {@code rw-------} measured and, where an ACL view also
     * exists, an owner-only effective ACL measured — both views must prove).
     * Newly created files never use this seam after creation: their owner-only
     * effective permissions are proven at creation time via
     * {@link FeastSnapshotCreationPermissionStore} and read-only verification,
     * never by post-creation tightening. The legacy three-argument save overload
     * consults a custom store as the pre-creation parent gate for new files.
     * On the reuse path a custom store is an <em>additional</em> gate only when a
     * non-null trusted {@code fileKey} confirms the entity: the
     * production strict restriction + read-back
     * ({@link #restrictFeastSnapshotAccessStrict(Path)}) always runs ANDed
     * after it, so a store returning {@code true} never suffices for
     * unproven/widened permissions, while {@code false} or a throwing store
     * still refuses. Permission changes on a pre-existing file run only when
     * a non-null trusted {@code fileKey} confirms the entity
     * (受付e1916442); without one no store/restriction touches the file, a
     * non-production custom store is refused without being called (its
     * contract may change permissions), and reuse is allowed only for the
     * production store when a read-only owner-only measurement already
     * proves the effective permissions.
     * Tests inject a failing store to prove pre-write permission failure leaves
     * no file content, DB change or handoff behind.
     */
    @FunctionalInterface
    public interface FeastSnapshotPermissionStore {
        /** Strictly enforces owner-only access on an existing {@code target} and proves it; {@code false} = unproven. */
        boolean enforceOwnerOnly(Path target);
    }

    /** Production strict owner-only permission store (reuse path); see {@link #restrictFeastSnapshotAccessStrict(Path)}. */
    public static final FeastSnapshotPermissionStore DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE =
            target -> restrictFeastSnapshotAccessStrict(target);

    /**
     * Creation-time owner-only proof seam for <em>new</em> snapshot files
     * (Dot 受付f9492460): {@link #ensureAndVerifyParentOwnerOnly(Path)} runs
     * <em>before</em> the snapshot file is created (the destination directory is
     * prepared strictly owner-only when needed and measured back);
     * {@link #verifyCreatedFileOwnerOnly(Path, Path)} runs after
     * {@code CREATE_NEW} but before the first content byte and is strictly
     * read-only — it measures the parent and the just-created file through
     * NOFOLLOW views and must never tighten permissions after creation.
     * {@code false} (including unverifiable state) deletes the created file
     * (same-entity NOFOLLOW identity required) and refuses the save, so no DB
     * change or handoff may follow.
     * Tests inject failing/throwing stores for both phases.
     * <p>
     * A custom store is an <em>additional</em> gate only: after it returns, the
     * production read-only owner-only measurement of the parent (before creation)
     * and of the created file (before writing) always runs as well, so a store
     * that unconditionally returns {@code true} can never make a save succeed
     * while measured permissions are unproven. The failing direction is
     * unchanged: custom {@code false} or a throwing store still refuses.
     */
    @FunctionalInterface
    public interface FeastSnapshotCreationPermissionStore {
        /** Proves that {@code parent} is owner-only effective (preparing it when needed); {@code false} = unproven, do not create the file. */
        boolean ensureAndVerifyParentOwnerOnly(Path parent);

        /** Read-only proof that the just-created empty {@code target} (and its {@code parent}) are owner-only effective from creation. */
        default boolean verifyCreatedFileOwnerOnly(Path parent, Path target) {
            return verifyFeastSnapshotCreatedOwnerOnly(parent, target);
        }
    }

    /** Production creation-time permission store; see {@link #ensureFeastSnapshotParentOwnerOnly(Path)}. */
    public static final FeastSnapshotCreationPermissionStore
            DEFAULT_FEAST_SNAPSHOT_CREATION_PERMISSION_STORE =
                    parent -> ensureFeastSnapshotParentOwnerOnly(parent);

    /**
     * Test-only channel hook for durable snapshot writes (injected write/force
     * failures in tests): invoked through the held {@code CREATE_NEW} channel
     * before the first content byte and again before {@code force(true)}.
     * Production code never installs a hook; a throwing hook is treated exactly
     * like a write/force failure (same-entity cleanup, save refused). A hook
     * can only make a save fail or leave mismatched bytes that read-back
     * verification then refuses -- it can never make an unverified save succeed.
     */
    @FunctionalInterface
    public interface FeastSnapshotChannelHook {
        /** Runs before the first content byte is written through {@code channel}. */
        void beforeWrite(Path target, FileChannel channel) throws IOException;

        /** Runs after all content bytes are written, immediately before {@code force(true)}. */
        default void beforeForce(Path target, FileChannel channel) throws IOException {
        }
    }

    private static volatile FeastSnapshotChannelHook feastSnapshotChannelHook;

    /** Test-only: installs (or clears, with {@code null}) the snapshot channel hook. */
    public static void setFeastSnapshotChannelHookForTest(FeastSnapshotChannelHook hook) {
        feastSnapshotChannelHook = hook;
    }

    private static final String FEAST_SNAPSHOT_HEADER = "FEAST_SNAPSHOT_V1";

    /** Dedicated snapshot directory name below the journal directory (creation-time protection scope). */
    private static final String FEAST_SNAPSHOT_DIRECTORY_NAME = "feast-recovery-snapshots";

    /** Exact owner-only POSIX permissions a newly created snapshot file must measure (creation-time proof). */
    private static final java.util.Set<java.nio.file.attribute.PosixFilePermission>
            FEAST_SNAPSHOT_FILE_POSIX_PERMISSIONS = java.util.Set.of(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE);

    /** Exact owner-only POSIX permissions a snapshot destination directory must measure. */
    private static final java.util.Set<java.nio.file.attribute.PosixFilePermission>
            FEAST_SNAPSHOT_DIRECTORY_POSIX_PERMISSIONS = java.util.Set.of(
                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                    java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);

    private boolean isFeastHeld(String feastId) {
        return feastId != null && heldFeastIds.contains(feastId);
    }

    /**
     * B-271 (受付244d64ef): recollects held feast ids from the operation journal
     * (read-only). Unresolved FEAST_* operations (effective ACCEPTED/PROCESSING/
     * UNKNOWN, parent or child) hold the feast id recorded as their fixed key.
     *
     * @return {@code true} only when the held set was fully recollected. On any
     *         failure (missing journal, read exception) the previous held set is
     *         kept, {@link #heldCollectionFailed} is set and {@code false} is
     *         returned, so callers fail closed instead of continuing with an
     *         empty held set (no startup cleanup, expired-row deletion or sync).
     */
    private boolean refreshHeldFeasts() {
        try {
            CookingOperationJournal ops = database == null ? null : database.operationJournal();
            if (ops == null) {
                heldCollectionFailed = true;
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_HELD_COLLECT_FAILED ex=NullOperationJournal");
                return false;
            }
            Set<String> collected = collectHeldFeastIds(ops.readOperations());
            heldFeastIds.clear();
            heldFeastIds.addAll(collected);
            heldCollectionFailed = false;
            return true;
        } catch (RuntimeException | LinkageError ex) {
            heldCollectionFailed = true;
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_HELD_COLLECT_FAILED ex=" + ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Pure held-set derivation used at startup and by tests: every record whose
     * kind is {@code FEAST_*} with an unresolved effective status
     * (ACCEPTED/PROCESSING/UNKNOWN) holds its feast id ({@code fixedKey}, falling
     * back to {@code chargeKey}). CONFIRMED/DENIED-only feasts are not held.
     */
    public static Set<String> collectHeldFeastIds(Collection<CookingOperationJournal.OperationRecord> records) {
        Set<String> held = new HashSet<>();
        if (records == null) {
            return held;
        }
        for (CookingOperationJournal.OperationRecord record : records) {
            if (record == null || record.kind() == null || !record.kind().startsWith("FEAST_")) {
                continue;
            }
            CookingOperationJournal.OperationStatus status = record.status();
            if (status != CookingOperationJournal.OperationStatus.ACCEPTED
                    && status != CookingOperationJournal.OperationStatus.PROCESSING
                    && status != CookingOperationJournal.OperationStatus.UNKNOWN) {
                continue;
            }
            String feastId = record.fixedKey();
            if (!isJournalKey(feastId)) {
                feastId = record.chargeKey();
            }
            if (isJournalKey(feastId)) {
                held.add(feastId);
            }
        }
        return held;
    }

    private static boolean isJournalKey(String value) {
        return value != null && !value.isBlank() && !"-".equals(value)
                && !value.contains("\t") && !value.contains("\n") && !value.contains("\r");
    }

    /**
     * Executes one feast mutation as a parent op with separated durable (DB) and
     * handoff child ops. The DB stage runs first (outside the journal lock) and is
     * confirmed before any delivery; the handoff (buffs, healing, item delivery,
     * world visuals) runs only after a synchronized re-check of lifecycle +
     * journal generation immediately before delivery, serialized on the journal
     * monitor. A refused DB stage (proven non-application, DENIED) hands off
     * nothing; a DB stage that throws after the DB was called is not proven
     * non-application and leaves the parent UNKNOWN (see below). A one-sided
     * outcome leaves the parent UNKNOWN — never auto-retried, re-granted or rolled
     * back. A parent that cannot be confirmed stays retained UNKNOWN even when
     * both children confirmed (fail-closed). Nothing else is logged here; callers
     * log fixed reasons per outcome.
     * <p>
     * Lock order (B-271 P2): {@code synchronized (ops)} is held while {@code handoff}
     * runs, so the handoff must never call {@code CookingDatabase} — synchronized DB
     * methods acquire the DB lock first and then the journal lock (lifecycle check),
     * which would invert the order and can deadlock. Callers therefore pre-resolve
     * every DB-dependent read before this method (dish meta / reclaimed item / AI
     * record lookup) and defer every DB-profile write to after the parent CONFIRMED
     * has been returned, outside the journal monitor.
     * <p>
     * B-271 P2-3 / 受付2e7a8185 P1: when a {@code snapshotProvider} is given, the
     * recovery snapshot (pre-image feast row + expected post-image row or DELETED
     * + reconstructable item bytes when available) is durably saved after the
     * parent is PROCESSING and <em>before</em> the DB child / DB stage begins. A
     * snapshot save/verify failure (or a provider that throws or mismatches the
     * parent/kind/feast/row id/player/item key, or carries no consistent expected
     * post-image) marks the parent DENIED with the fixed
     * {@code FEAST_SNAPSHOT_FAILED} reason and runs neither the DB stage nor the
     * handoff, so the feast row and item stay untouched. On success the journal
     * item key carries the snapshot reference ({@code <itemKey>+snapshot:<parentOpId>}).
     * The snapshot stage itself runs outside the journal monitor (its provider may
     * read the DB lock for AI-record resolution, exactly like the pre-resolution
     * above), so it must still never be invoked from inside the handoff.
     * <p>
     * 受付2e7a8185 P1: a DB stage that throws ({@link SQLException} or
     * {@link RuntimeException}) after the DB was called is never proof of
     * non-application, so the DB child is UNKNOWN ({@code FEAST_DB_UNKNOWN}) and
     * the parent stays UNKNOWN ({@code FEAST_PARTIAL_DB_ONLY}), held — exactly
     * like a runtime failure. Only an explicit {@code applied == false} answer
     * from the DB boundary (blocked/no-row refusal), entry/lifecycle refusals and
     * other failures proven to precede any side effect are DENIED.
     */
    public static FeastStageOutcome executeStagedOperation(
            CookingOperationJournal ops,
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            long nowMs,
            BooleanSupplier lifecycleCurrent,
            FeastDbStage dbStage,
            Runnable handoff) {
        return executeStagedOperation(ops, kind, feastId, playerUuid, itemKey, nowMs,
                lifecycleCurrent, dbStage, handoff, null, null);
    }

    /** Snapshot-aware overload of {@link #executeStagedOperation(CookingOperationJournal, String, String, String, String, long, BooleanSupplier, FeastDbStage, Runnable)}. */
    public static FeastStageOutcome executeStagedOperation(
            CookingOperationJournal ops,
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            long nowMs,
            BooleanSupplier lifecycleCurrent,
            FeastDbStage dbStage,
            Runnable handoff,
            FeastSnapshotProvider snapshotProvider,
            FeastSnapshotStore snapshotStore) {
        if (ops == null || kind == null || dbStage == null || handoff == null
                || lifecycleCurrent == null || !isJournalKey(feastId)) {
            return FeastStageOutcome.DENIED;
        }
        String playerField = playerUuid == null || playerUuid.isBlank() ? "-" : playerUuid;
        String itemField = itemKey == null || itemKey.isBlank() ? "-" : itemKey;
        FeastSnapshotStore effectiveSnapshotStore = snapshotStore == null
                ? DEFAULT_FEAST_SNAPSHOT_STORE : snapshotStore;
        String parentId = UUID.randomUUID().toString();
        String journalItemField = snapshotProvider == null
                ? itemField : itemField + "+snapshot:" + parentId;
        String dbChildId = CookingOperationJournal.stageOpId(parentId, "DB");
        String handoffChildId = CookingOperationJournal.stageOpId(parentId, "HANDOFF");
        boolean parentBegun = false;
        boolean dbApplied = false;
        boolean handoffAttempted = false;
        try {
            long generation = ops.generation();
            if (generation != 1L || !lifecycleCurrent.getAsBoolean()) {
                return FeastStageOutcome.DENIED;
            }
            if (!ops.beginOperation(parentId, "-", kind, kind, "-", "-", feastId,
                    playerField, journalItemField, 0L, nowMs)) {
                return FeastStageOutcome.DENIED;
            }
            parentBegun = true;
            if (!ops.markOperationProcessing(parentId)) {
                ops.markOperationDenied(parentId, "FEAST_JOURNAL_REFUSED");
                return FeastStageOutcome.DENIED;
            }
            // B-271 P2-3 / 受付2e7a8185 P1: durable recovery snapshot (pre-image +
            // expected post-image) before any DB change — decrement or delete.
            // Failure here has had no side effect yet (no DB child, no DB write,
            // no handoff), so the parent is DENIED — never UNKNOWN.
            if (snapshotProvider != null) {
                boolean snapshotSaved = false;
                String snapshotEx = "-";
                try {
                    FeastRecoverySnapshot snap = snapshotProvider.snapshotFor(parentId);
                    Path snapshotTarget = feastRecoverySnapshotPath(ops, parentId);
                    if (snapshotTarget != null && feastSnapshotMatches(
                            snap, parentId, kind, feastId, playerField, itemField)) {
                        snapshotSaved = effectiveSnapshotStore.save(snapshotTarget,
                                encodeFeastRecoverySnapshotBytes(snap));
                    }
                } catch (RuntimeException | LinkageError ex) {
                    snapshotEx = ex.getClass().getSimpleName();
                }
                if (!snapshotSaved) {
                    Logger.getLogger(FeastDisplayManager.class.getName()).log(Level.WARNING,
                            "b271-feast reason=FEAST_SNAPSHOT_FAILED ex=" + snapshotEx);
                    ops.markOperationDenied(parentId, "FEAST_SNAPSHOT_FAILED");
                    return FeastStageOutcome.DENIED;
                }
            }
            if (!ops.beginOperation(dbChildId, parentId, "DB", kind, "-", "-", feastId,
                    playerField, journalItemField, 0L, nowMs)
                    || !ops.markOperationProcessing(dbChildId)) {
                ops.markOperationDenied(dbChildId, "FEAST_JOURNAL_REFUSED");
                ops.markOperationDenied(parentId, "FEAST_JOURNAL_REFUSED");
                return FeastStageOutcome.DENIED;
            }
            if (!lifecycleCurrent.getAsBoolean() || !ops.isGenerationCurrent(generation)) {
                ops.markOperationDenied(dbChildId, "FEAST_LIFECYCLE_REFUSED");
                ops.markOperationDenied(parentId, "FEAST_LIFECYCLE_REFUSED");
                return FeastStageOutcome.DENIED;
            }
            boolean applied;
            try {
                applied = dbStage.apply();
            } catch (SQLException ex) {
                // 受付2e7a8185 P1: an SQLException raised after the DB was called
                // does not prove non-application (the statement may have landed
                // before the failure surfaced), so — exactly like the runtime
                // branch below — the child and parent stay UNKNOWN and held.
                // Only an explicit applied == false answer is a proven DENIED.
                ops.markOperationUnknown(dbChildId, "FEAST_DB_UNKNOWN");
                ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                return FeastStageOutcome.UNKNOWN;
            } catch (RuntimeException ex) {
                ops.markOperationUnknown(dbChildId, "FEAST_DB_UNKNOWN");
                ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                return FeastStageOutcome.UNKNOWN;
            }
            if (!applied) {
                ops.markOperationDenied(dbChildId, "FEAST_DB_REFUSED");
                ops.markOperationDenied(parentId, "FEAST_DB_REFUSED");
                return FeastStageOutcome.DENIED;
            }
            dbApplied = true;
            if (!ops.markOperationConfirmed(dbChildId)) {
                ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                return FeastStageOutcome.UNKNOWN;
            }
            if (!ops.beginOperation(handoffChildId, parentId, "HANDOFF", kind, "-", "-", feastId,
                    playerField, journalItemField, 0L, nowMs)
                    || !ops.markOperationProcessing(handoffChildId)) {
                ops.markOperationDenied(handoffChildId, "FEAST_JOURNAL_REFUSED");
                ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                return FeastStageOutcome.UNKNOWN;
            }
            synchronized (ops) {
                if (!lifecycleCurrent.getAsBoolean() || !ops.isGenerationCurrent(generation)) {
                    ops.markOperationDenied(handoffChildId, "FEAST_HANDOFF_REFUSED");
                    ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                    return FeastStageOutcome.UNKNOWN;
                }
                handoffAttempted = true;
                try {
                    handoff.run();
                } catch (RuntimeException | LinkageError ex) {
                    ops.markOperationUnknown(handoffChildId, "FEAST_HANDOFF_FAILED");
                    ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                    return FeastStageOutcome.UNKNOWN;
                }
                if (!ops.markOperationConfirmed(handoffChildId)) {
                    ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                    return FeastStageOutcome.UNKNOWN;
                }
            }
            if (!ops.markOperationConfirmed(parentId)) {
                return FeastStageOutcome.UNKNOWN;
            }
            return FeastStageOutcome.CONFIRMED;
        } catch (RuntimeException | LinkageError ex) {
            if (!parentBegun) {
                return FeastStageOutcome.DENIED;
            }
            try {
                if (dbApplied || handoffAttempted) {
                    ops.markOperationUnknown(parentId, "FEAST_PARTIAL_DB_ONLY");
                } else {
                    ops.markOperationDenied(parentId, "FEAST_JOURNAL_REFUSED");
                }
            } catch (RuntimeException | LinkageError ignored) {
                // Retention basis remains the durable PROCESSING record.
            }
            return dbApplied || handoffAttempted ? FeastStageOutcome.UNKNOWN : FeastStageOutcome.DENIED;
        }
    }

    /**
     * 受付2e7a8185 P3: a provider snapshot is accepted only when it binds the exact
     * parent op, kind, feast, pre-image row id, player and item key of this staged
     * operation (null/blank player/item keys normalize to {@code -}, matching the
     * journal fields) and carries exactly one consistent expected post-image
     * (an expected row for the same feast, or {@code DELETED}). Anything else is a
     * mismatch: the caller DENIES before the DB child, DB write and handoff.
     */
    private static boolean feastSnapshotMatches(
            FeastRecoverySnapshot snap,
            String parentId,
            String kind,
            String feastId,
            String playerField,
            String itemField) {
        if (snap == null || snap.row() == null
                || !parentId.equals(snap.parentOpId())
                || !kind.equals(snap.kind())
                || !feastId.equals(snap.feastId())
                || !feastId.equals(snap.row().id())
                || !Objects.equals(playerField, normalizeJournalField(snap.playerUuid()))
                || !Objects.equals(itemField, normalizeJournalField(snap.itemKey()))) {
            return false;
        }
        if (snap.expectedDeleted()) {
            return snap.expectedRow() == null;
        }
        return snap.expectedRow() != null && feastId.equals(snap.expectedRow().id());
    }

    private static String normalizeJournalField(String value) {
        return value == null || value.isBlank() ? "-" : value;
    }

    // ---- B-271 P2-3: durable feast recovery snapshots (before DB changes) ----

    /**
     * Builds the recovery snapshot for one feast DB change. The snapshot always
     * carries the pre-image {@code row} plus the expected post-image
     * ({@code expectedRow} for a remaining-servings decrement, or
     * {@code expectedDeleted} for a delete). A prebuilt item (reclaim) is
     * serialized directly; otherwise the dish item is rebuilt from the row via
     * {@link #reconstructDishItem(PlacedFeastRow)} when {@code reconstructIfAbsent}
     * is set. Rebuild/serialize failures never abort the snapshot itself: the row
     * snapshot is still complete and the item stays unavailable with a fixed
     * reason code (headless-safe).
     */
    private FeastRecoverySnapshot buildFeastRecoverySnapshot(
            String parentOpId,
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            PlacedFeastRow row,
            PlacedFeastRow expectedRow,
            boolean expectedDeleted,
            ItemStack prebuiltItem,
            boolean reconstructIfAbsent) {
        if (prebuiltItem != null) {
            return snapshotOf(parentOpId, kind, feastId, playerUuid, itemKey, row, prebuiltItem, null,
                    expectedRow, expectedDeleted);
        }
        if (!reconstructIfAbsent) {
            return snapshotOf(parentOpId, kind, feastId, playerUuid, itemKey, row, null, "ITEM_UNAVAILABLE",
                    expectedRow, expectedDeleted);
        }
        try {
            ItemStack rebuilt = reconstructDishItem(row);
            return snapshotOf(parentOpId, kind, feastId, playerUuid, itemKey, row, rebuilt, null,
                    expectedRow, expectedDeleted);
        } catch (RuntimeException | LinkageError ex) {
            return snapshotOf(parentOpId, kind, feastId, playerUuid, itemKey, row, null,
                    "ITEM_RECONSTRUCT_FAILED", expectedRow, expectedDeleted);
        }
    }

    /** Snapshot from a row and an optional already-rebuilt item (serialized when possible). */
    public static FeastRecoverySnapshot snapshotOf(
            String parentOpId,
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            PlacedFeastRow row,
            ItemStack item) {
        return snapshotOf(parentOpId, kind, feastId, playerUuid, itemKey, row, item, null, null, false);
    }

    /** Snapshot with an explicit expected post-image (row after the DB change, or DELETED). */
    public static FeastRecoverySnapshot snapshotOf(
            String parentOpId,
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            PlacedFeastRow row,
            ItemStack item,
            PlacedFeastRow expectedRow,
            boolean expectedDeleted) {
        return snapshotOf(parentOpId, kind, feastId, playerUuid, itemKey, row, item, null,
                expectedRow, expectedDeleted);
    }

    private static FeastRecoverySnapshot snapshotOf(
            String parentOpId,
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            PlacedFeastRow row,
            ItemStack item,
            String unavailableReason,
            PlacedFeastRow expectedRow,
            boolean expectedDeleted) {
        String itemB64 = null;
        String reason = unavailableReason;
        if (item != null) {
            try {
                byte[] bytes = item.serializeAsBytes();
                if (bytes != null && bytes.length > 0) {
                    itemB64 = Base64.getEncoder().encodeToString(bytes);
                    reason = null;
                } else {
                    reason = "ITEM_SERIALIZE_FAILED";
                }
            } catch (RuntimeException | LinkageError ex) {
                itemB64 = null;
                reason = "ITEM_SERIALIZE_FAILED";
            }
        } else if (reason == null || reason.isBlank()) {
            reason = "ITEM_UNAVAILABLE";
        }
        return new FeastRecoverySnapshot(parentOpId, kind, feastId, playerUuid, itemKey, row,
                itemB64, itemB64 == null ? reason : null, expectedRow, expectedDeleted);
    }

    /**
     * Direct (non-staged) snapshot-before-delete used by startup expired-row
     * cleanup: {@code false} leaves the durable row untouched (caller keeps the
     * row loaded for position ownership and retries on a later start).
     */
    private boolean saveFeastRecoverySnapshotBeforeDelete(
            String kind,
            String feastId,
            String playerUuid,
            String itemKey,
            PlacedFeastRow row,
            ItemStack prebuiltItem,
            boolean reconstructIfAbsent) {
        if (row == null || database == null) {
            return false;
        }
        try {
            String parentId = UUID.randomUUID().toString();
            FeastRecoverySnapshot snap = buildFeastRecoverySnapshot(parentId, kind, feastId,
                    playerUuid, itemKey, row, null, true, prebuiltItem, reconstructIfAbsent);
            Path target = feastRecoverySnapshotPath(database.operationJournal(), parentId);
            if (target == null) {
                return false;
            }
            return DEFAULT_FEAST_SNAPSHOT_STORE.save(target, encodeFeastRecoverySnapshotBytes(snap));
        } catch (RuntimeException | LinkageError ex) {
            Logger.getLogger(FeastDisplayManager.class.getName()).log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_FAILED ex=" + ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Snapshot file for one parent op in the dedicated snapshot directory below
     * the operation journal directory
     * ({@code feast-recovery-snapshots/cooking-feast-recovery-<parentOpId>.snapshot};
     * Dot 受付f9492460 — the dedicated directory is the creation-time protection
     * scope, so preparing it owner-only never widens/tightens the shared journal
     * directory. Snapshots saved directly next to the journal before this change
     * remain readable through {@link #readFeastRecoverySnapshot(Path)} with their
     * explicit old path). {@code null} for a missing journal or an unsafe parent
     * id (never a traversable name). The path is never logged (it sits next to a
     * journal path and the file holds owner names/UUIDs).
     */
    public static Path feastRecoverySnapshotPath(CookingOperationJournal ops, String parentOpId) {
        if (ops == null) {
            return null;
        }
        try {
            return feastRecoverySnapshotPath(ops.journalPath(), parentOpId);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Snapshot file for one parent op next to the given journal file; see above. */
    public static Path feastRecoverySnapshotPath(Path journalPath, String parentOpId) {
        if (journalPath == null || parentOpId == null || parentOpId.isBlank()
                || parentOpId.contains("/") || parentOpId.contains("\\")
                || parentOpId.contains("\t") || parentOpId.contains("\n") || parentOpId.contains("\r")
                || ".".equals(parentOpId) || "..".equals(parentOpId)) {
            return null;
        }
        Path parent = journalPath.toAbsolutePath().getParent();
        if (parent == null) {
            return null;
        }
        return parent.resolve(FEAST_SNAPSHOT_DIRECTORY_NAME)
                .resolve("cooking-feast-recovery-" + parentOpId + ".snapshot");
    }

    /**
     * Encodes a snapshot as one fixed-format line: every string field is canonical
     * Base64 ({@code -} = null, empty token = empty string), numbers/flags are
     * plain, list/buff fields use {@code ,}/{@code :} sub-delimiters over Base64
     * tokens — so no field can contain a tab or newline and break the format.
     * Backwards-compatible extension: the legacy 32-field form (header + meta +
     * pre-image row + item fields) is unchanged; a snapshot with an expected
     * post-image appends {@code DELETED} (33 fields, row deleted) or {@code ROW}
     * plus the full expected row (57 fields, remaining-servings decrement).
     */
    public static String encodeFeastRecoverySnapshot(FeastRecoverySnapshot snap) {
        if (snap == null || snap.row() == null) {
            throw new IllegalArgumentException("feast recovery snapshot row required");
        }
        if (snap.itemBase64() != null) {
            requireCanonicalBase64(snap.itemBase64());
        }
        if (snap.expectedDeleted() && snap.expectedRow() != null) {
            throw new IllegalArgumentException("feast recovery snapshot expected image conflict");
        }
        List<String> f = new ArrayList<>(57);
        f.add(FEAST_SNAPSHOT_HEADER);
        f.add(encField(snap.parentOpId()));
        f.add(encField(snap.kind()));
        f.add(encField(snap.feastId()));
        f.add(encField(snap.playerUuid()));
        f.add(encField(snap.itemKey()));
        addFeastRowFields(f, snap.row());
        f.add(snap.itemBase64() == null ? "-" : snap.itemBase64());
        f.add(encField(snap.itemUnavailableReason()));
        if (snap.expectedDeleted()) {
            f.add("DELETED");
        } else if (snap.expectedRow() != null) {
            f.add("ROW");
            addFeastRowFields(f, snap.expectedRow());
        }
        return String.join("\t", f);
    }

    private static void addFeastRowFields(List<String> f, PlacedFeastRow r) {
        f.add(encField(r.id()));
        f.add(encField(r.world()));
        f.add(Integer.toString(r.x()));
        f.add(Integer.toString(r.y()));
        f.add(Integer.toString(r.z()));
        f.add(Float.toString(r.yaw()));
        f.add(encField(r.ownerUuid()));
        f.add(encField(r.ownerName()));
        f.add(encField(r.dishId()));
        f.add(encField(r.displayName()));
        f.add(Integer.toString(r.stars()));
        f.add(Integer.toString(r.servingsLeft()));
        f.add(Integer.toString(r.maxServings()));
        f.add(encField(r.vesselKey()));
        f.add(encField(r.fishCredit()));
        f.add(encField(r.fishHabitat()));
        f.add(encField(r.aiComboHash()));
        f.add(encStringList(r.eaters()));
        f.add(Long.toString(r.placedAtMs()));
        f.add(encBuffs(r.buffs()));
        f.add(flag(r.satiety()));
        f.add(flag(r.bizarre()));
        f.add(encField(r.aiComment()));
        f.add(encField(r.visualId()));
    }

    private static PlacedFeastRow decodeFeastRowFields(String[] f, int offset) {
        return new PlacedFeastRow(
                decField(f[offset]),
                decField(f[offset + 1]),
                Integer.parseInt(f[offset + 2]),
                Integer.parseInt(f[offset + 3]),
                Integer.parseInt(f[offset + 4]),
                Float.parseFloat(f[offset + 5]),
                decField(f[offset + 6]),
                decField(f[offset + 7]),
                decField(f[offset + 8]),
                decField(f[offset + 9]),
                Integer.parseInt(f[offset + 10]),
                Integer.parseInt(f[offset + 11]),
                Integer.parseInt(f[offset + 12]),
                decField(f[offset + 13]),
                decField(f[offset + 14]),
                decField(f[offset + 15]),
                decField(f[offset + 16]),
                decStringList(f[offset + 17]),
                Long.parseLong(f[offset + 18]),
                decBuffs(f[offset + 19]),
                parseFlag(f[offset + 20]),
                parseFlag(f[offset + 21]),
                decField(f[offset + 22]),
                decField(f[offset + 23]));
    }

    /** Snapshot bytes: the encoded line plus one trailing newline (single-line file). */
    public static byte[] encodeFeastRecoverySnapshotBytes(FeastRecoverySnapshot snap) {
        return (encodeFeastRecoverySnapshot(snap) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** Strict decode of one encoded snapshot line; any corruption reads as empty. */
    public static Optional<FeastRecoverySnapshot> decodeFeastRecoverySnapshot(String line) {
        if (line == null || line.isEmpty() || line.contains("\n") || line.contains("\r")) {
            return Optional.empty();
        }
        try {
            String[] f = line.split("\t", -1);
            if (!FEAST_SNAPSHOT_HEADER.equals(f[0])) {
                return Optional.empty();
            }
            PlacedFeastRow expectedRow = null;
            boolean expectedDeleted = false;
            if (f.length == 33 && "DELETED".equals(f[32])) {
                expectedDeleted = true;
            } else if (f.length == 57 && "ROW".equals(f[32])) {
                expectedRow = decodeFeastRowFields(f, 33);
            } else if (f.length != 32) {
                return Optional.empty();
            }
            PlacedFeastRow row = decodeFeastRowFields(f, 6);
            String itemB64 = "-".equals(f[30]) ? null : f[30];
            if (itemB64 != null) {
                requireCanonicalBase64(itemB64);
            }
            return Optional.of(new FeastRecoverySnapshot(
                    decField(f[1]), decField(f[2]), decField(f[3]), decField(f[4]), decField(f[5]),
                    row, itemB64, decField(f[31]), expectedRow, expectedDeleted));
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    /** Strict decode of snapshot file bytes (one optional trailing newline tolerated). */
    public static Optional<FeastRecoverySnapshot> decodeFeastRecoverySnapshot(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return Optional.empty();
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException | RuntimeException ex) {
            return Optional.empty();
        }
        if (text.endsWith("\n")) {
            text = text.substring(0, text.length() - 1);
        }
        if (text.endsWith("\r")) {
            text = text.substring(0, text.length() - 1);
        }
        return decodeFeastRecoverySnapshot(text);
    }

    /**
     * Reads one snapshot file back (manual reconciliation / restart). A missing,
     * symlinked, unreadable or corrupt file reads as empty; nothing about the
     * path or content is ever logged here.
     */
    public static Optional<FeastRecoverySnapshot> readFeastRecoverySnapshot(Path target) {
        try {
            // NOFOLLOW only: a symlinked (or swapped-in) path is never followed
            // into its victim, and the bytes come from a NOFOLLOW read channel.
            if (target == null || feastSnapshotStrictIdentity(target) == null) {
                return Optional.empty();
            }
            byte[] bytes = readFeastSnapshotBytesNoFollow(target);
            return bytes == null ? Optional.empty() : decodeFeastRecoverySnapshot(bytes);
        } catch (RuntimeException | LinkageError ex) {
            return Optional.empty();
        }
    }

    /**
     * Durably saves one snapshot file with owner-only effective permissions as a
     * success condition (Dot 受付65da006d, creation-time proof 受付f9492460):
     * for a <em>new</em> file the destination (parent) directory is first proven
     * owner-only effective (preparing/tightening that still content-free
     * directory when needed, then measuring it back), the empty file is then
     * created with {@code CREATE_NEW} <em>owner-only from creation</em> (POSIX
     * creation permissions {@code rw-------} where a POSIX view exists; on ACL
     * platforms the ACL inherited from the already-proven parent), and the
     * parent + created file effective permissions and the file/directory
     * identities are verified read-only through NOFOLLOW views <em>before</em>
     * a single content byte is written — post-creation tightening of a new file
     * is never relied on. Content is then written through the held
     * {@code CREATE_NEW} channel only, {@code force(true)} + read-back
     * exact-match verified. An existing file with identical content is reused
     * only when it is a regular non-symlink file whose owner-only effective
     * permissions verify (strictly re-restricted first — the reuse path only,
     * and only under a confirmed non-null trusted {@code fileKey}; without
     * one the file is never touched and only a read-only owner-only proof
     * can reuse it — then read back and exact-matched: a widened ACL may deny
     * the read channel to its owner while still allowing ACL replacement
     * through the attribute view); conflicting content, a symlink, a
     * non-regular file, any creation-time/permission proof failure or any
     * I/O failure refuses ({@code false}) without overwriting — and for a
     * newly created file, cleanup runs only while the trusted {@code fileKey}
     * captured at creation still matches (a write/force failure after the
     * first byte removes the partial/complete created file best-effort on
     * that trusted match only; when the first trusted delete fails on
     * permissions, strict owner-only access is restored for that cleanup
     * only after a trusted re-proof, the trusted identity is re-proven, and
     * the delete is retried — the refused save itself never succeeds). Where
     * no trusted fileKey exists (Windows), {@code creationTime} never
     * substitutes: the refused file is retained untouched and the save still
     * refuses.
     * Symlink/path-swap hardening (NOFOLLOW attributes + opens, a
     * held CREATE_NEW channel as the write handle, and NOFOLLOW parent/file
     * identity re-checks): content is never written through a path re-open, so
     * a path swapped for a symlink cannot redirect snapshot bytes into a
     * victim, and a changed verified-vs-written identity fails closed. Logs
     * carry fixed reasons and the exception type name only, never the path or
     * content.
     */
    public static boolean saveFeastSnapshotDurably(Path target, byte[] content) {
        return saveFeastSnapshotDurably(target, content,
                DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE,
                DEFAULT_FEAST_SNAPSHOT_CREATION_PERMISSION_STORE);
    }

    /**
     * Permission-store-aware overload of {@link #saveFeastSnapshotDurably(Path, byte[])}
     * (test seam for permission-enforcement failure injection; {@code null} selects the
     * production strict store). For pre-existing files the supplied store is only
     * an additional reuse gate: the production strict re-tightening + read-back
     * proof ({@link #restrictFeastSnapshotAccessStrict(Path)}) always runs ANDed
     * after it. For new files a custom (non-production) store
     * is consulted only as an additional pre-creation parent gate — the production
     * read-only owner-only measurement of the parent and of the created file always
     * runs too, so a custom store can only make a new save fail, never make an
     * unproven parent or created file pass. Prefer the four-argument overload with
     * an explicit {@link FeastSnapshotCreationPermissionStore} for creation-phase
     * injection.
     */
    public static boolean saveFeastSnapshotDurably(Path target, byte[] content,
            FeastSnapshotPermissionStore permissionStore) {
        if (permissionStore == null || permissionStore == DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE) {
            return saveFeastSnapshotDurably(target, content,
                    DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE,
                    DEFAULT_FEAST_SNAPSHOT_CREATION_PERMISSION_STORE);
        }
        FeastSnapshotCreationPermissionStore legacyCreationGate =
                parent -> permissionStore.enforceOwnerOnly(parent);
        return saveFeastSnapshotDurably(target, content, permissionStore, legacyCreationGate);
    }

    /**
     * Full overload with separate reuse and creation-time permission seams
     * ({@code null} selects the production stores). New files are proven
     * owner-only at creation through {@code creationPermissionStore} as an
     * additional gate (parent first, then read-only verification of the created
     * file) <em>and</em> through the production read-only owner-only measurement
     * of the parent and the created file, which always runs; a custom store
     * returning {@code true} therefore never suffices for unproven permissions.
     * New files are written through the held {@code CREATE_NEW} channel;
     * pre-existing identical content is proven through {@code permissionStore}
     * as an additional gate <em>and</em> through the production strict
     * owner-only restriction + read-back
     * ({@link #restrictFeastSnapshotAccessStrict(Path)}), which always runs
     * ANDed on reuse -- a custom {@code true} alone never suffices.
     */
    public static boolean saveFeastSnapshotDurably(Path target, byte[] content,
            FeastSnapshotPermissionStore permissionStore,
            FeastSnapshotCreationPermissionStore creationPermissionStore) {
        if (target == null || content == null || content.length == 0) {
            return false;
        }
        FeastSnapshotPermissionStore effectivePermissions = permissionStore == null
                ? DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE : permissionStore;
        FeastSnapshotCreationPermissionStore effectiveCreationPermissions =
                creationPermissionStore == null
                        ? DEFAULT_FEAST_SNAPSHOT_CREATION_PERMISSION_STORE
                        : creationPermissionStore;
        Logger log = Logger.getLogger(FeastDisplayManager.class.getName());
        try {
            if (Files.isSymbolicLink(target)) {
                log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_SAVE_FAILED ex=SymbolicLink");
                return false;
            }
            Path parent = target.toAbsolutePath().getParent();
            if (parent == null) {
                return false;
            }
            boolean targetExists = feastSnapshotExistsNoFollow(target);
            FileChannel createdChannel = null;
            boolean created = false;
            Object parentIdentity = null;
            if (!targetExists) {
                // Creation-time proof, phase 1 (Dot 受付f9492460): the destination
                // directory must be proven owner-only effective BEFORE the snapshot
                // file is created — a new file is then created owner-only from
                // creation (POSIX creation permissions / parent-inherited ACL),
                // never tightened after the fact. An unprovable parent (symlink,
                // non-directory, unverifiable or untightenable permissions, a
                // failing creation store) refuses before anything is created.
                if (!ensureCreationParentOwnerOnly(effectiveCreationPermissions, parent, log)) {
                    return false;
                }
                if (Files.isSymbolicLink(target)) {
                    log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_SAVE_FAILED ex=SymbolicLink");
                    return false;
                }
                parentIdentity = feastSnapshotDirectoryIdentity(parent);
                if (parentIdentity == null) {
                    log.log(Level.WARNING,
                            "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
                    return false;
                }
                try {
                    // NOFOLLOW_LINKS: a pre-existing symlink (dangling or not) is never
                    // followed into its victim, even if the path was swapped in after
                    // the checks above. On platforms where NOFOLLOW+CREATE_NEW on a
                    // symlink surfaces as a plain IOException instead of
                    // FileAlreadyExistsException, the outer catch refuses likewise.
                    // Creation attributes request owner-only (rw-------) from the
                    // first instant on POSIX platforms; on ACL platforms no creation
                    // attribute exists, so the file inherits the proven parent ACL
                    // and is measured read-only below (phase 2) before any write.
                    java.util.Set<java.nio.file.OpenOption> createOptions = new java.util.HashSet<>();
                    createOptions.add(StandardOpenOption.CREATE_NEW);
                    createOptions.add(StandardOpenOption.WRITE);
                    createOptions.add(LinkOption.NOFOLLOW_LINKS);
                    createdChannel = FileChannel.open(target, createOptions,
                            feastSnapshotCreationFileAttributes());
                    created = true;
                } catch (FileAlreadyExistsException exists) {
                    // Raced pre-existing file: reuse/conflict decision below
                    // (identical content + verified permissions only).
                }
            }
            if (!created) {
                Object strictIdentity = feastSnapshotStrictIdentity(target);
                if (strictIdentity == null) {
                    return false;
                }
                // Re-tighten BEFORE reading the existing bytes: content equality
                // alone never succeeds (Dot 受付65da006d), and a widened ACL can
                // make the file unreadable to its owner (Windows: an owner entry
                // without SYNCHRONIZE denies the read channel) while the owner
                // can still replace the ACL through the attribute view -- reading
                // first would refuse forever without ever re-tightening.
                // Enforcement only restricts permissions and never writes
                // content, so a conflicting file is still refused below with its
                // bytes untouched. The NOFOLLOW entity identity is re-checked
                // around that path-based permission step, and the bytes are read
                // through a NOFOLLOW channel only after the proof. Without a
                // non-null trusted fileKey the wrapper never touches the file
                // (受付e1916442): only an already-proven read-only owner-only
                // measurement can reuse it, otherwise this refuses.
                if (!enforceOwnerOnly(effectivePermissions, target, log)) {
                    return false;
                }
                if (!hasSameFeastSnapshotStrictIdentity(target, strictIdentity)) {
                    return false;
                }
                byte[] existing = readFeastSnapshotBytesNoFollow(target);
                if (existing == null || !Arrays.equals(existing, content)) {
                    if (existing != null) {
                        log.log(Level.WARNING,
                                "b271-feast reason=FEAST_SNAPSHOT_CONFLICT ex=FileAlreadyExistsException");
                    }
                    return false;
                }
                return hasSameFeastSnapshotStrictIdentity(target, strictIdentity);
            }
            // New file: the CREATE_NEW channel stays open and is the write handle.
            // Creation-time proof, phase 2 (Dot 受付f9492460): the still-empty file's
            // parent and its own effective permissions are measured read-only
            // through NOFOLLOW views (POSIX creation permissions / parent-inherited
            // ACL) and the parent/file identities are re-checked — all before a
            // single content byte is written, and never by tightening the created
            // file after the fact. Failure removes the created file best-effort
            // and refuses -- any failure after the first content byte (partial
            // write, failed force, throwing hook) removes the partial/complete
            // file too, but only while the trusted fileKey captured at creation
            // still matches (受付e1916442); with no trusted fileKey the refused
            // file is retained untouched and the save still refuses. Writing
            // through the held channel (never a by-path re-open) means a path
            // swapped for a symlink after creation cannot redirect snapshot bytes
            // into a victim; the NOFOLLOW identity checks fail closed instead of
            // claiming success for a replaced path, so the verified target and
            // the written entity are the same.
            Object strictIdentity = feastSnapshotStrictIdentity(target);
            Object fileIdentity = feastSnapshotFileIdentity(target);
            // 受付e1916442: only a non-null trusted fileKey captured now may
            // later authorize cleanup delete/restore; it never gates the
            // held-channel write itself (content goes through the channel).
            Object trustedFileKey = feastSnapshotTrustedFileKey(target);
            boolean written = false;
            boolean refused = strictIdentity == null || fileIdentity == null || parentIdentity == null;
            try {
                if (!refused) {
                    if (!verifyCreationFileOwnerOnly(
                            effectiveCreationPermissions, parent, target, log)) {
                        refused = true;
                    } else if (!hasSameFeastSnapshotStrictIdentity(target, strictIdentity)
                            || !hasSameFeastSnapshotDirectoryIdentity(parent, parentIdentity)
                            || createdChannel.size() != 0L) {
                        refused = true;
                    } else {
                        FeastSnapshotChannelHook hook = feastSnapshotChannelHook;
                        if (hook != null) {
                            hook.beforeWrite(target, createdChannel);
                        }
                        ByteBuffer buffer = ByteBuffer.wrap(content);
                        while (buffer.hasRemaining()) {
                            createdChannel.write(buffer);
                        }
                        if (hook != null) {
                            hook.beforeForce(target, createdChannel);
                        }
                        createdChannel.force(true);
                        written = true;
                    }
                }
            } catch (IOException | RuntimeException | LinkageError ex) {
                // Write/force (or hook) failure after content bytes may already
                // have reached the file: refused below, and the same-entity
                // cleanup removes the partial/complete file regardless of size.
                refused = true;
            } finally {
                try {
                    createdChannel.close();
                } catch (IOException | RuntimeException | LinkageError ignored) {
                    // The written/refused outcome below still decides success.
                }
            }
            if (refused || !written) {
                deleteCreatedSnapshotIfSameEntity(target, trustedFileKey);
                return false;
            }
            if (!hasSameFeastSnapshotIdentity(target, fileIdentity)) {
                // Path swapped for another entity after the write: never delete
                // the replacement through this path. (This non-destructive
                // verification token may fall back to creationTime; cleanup
                // authorization below/above uses the trusted fileKey only.)
                return false;
            }
            byte[] readBack = readFeastSnapshotBytesNoFollow(target);
            boolean verified = readBack != null && Arrays.equals(readBack, content)
                    && hasSameFeastSnapshotIdentity(target, fileIdentity);
            if (!verified) {
                deleteCreatedSnapshotIfSameEntity(target, trustedFileKey);
                return false;
            }
            return true;
        } catch (IOException | RuntimeException | LinkageError ex) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_SAVE_FAILED ex=" + ex.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Reuse permission wrapper: the supplied store is only an additional gate --
     * a throwing or {@code false} store is a verification failure, never
     * success -- and the production strict owner-only restriction + read-back
     * ({@link #restrictFeastSnapshotAccessStrict(Path)}) always runs ANDed
     * afterwards, so an always-{@code true} custom store can never accept a
     * widened/unproven pre-existing file unverified. When the supplied store
     * is the production store the strict step simply runs again idempotently.
     * <p>
     * Trusted-identity gate (受付e1916442): no store or production restriction
     * touches a pre-existing file unless a non-null trusted {@code fileKey}
     * was just confirmed (and is re-confirmed after the restriction). Without
     * one (Windows), the file is never permission-changed: a non-production
     * custom store is refused without being called (its contract may change
     * permissions and no re-measurement follows it), while the production
     * store (or {@code null} selecting it) reuses only when the read-only
     * owner-only measurement already proves it; the production restriction
     * is skipped there, never replaced by a {@code creationTime} fallback.
     * With a trusted fileKey the custom gate still runs first, so its
     * {@code false}/throw refuses before the production restriction.
     */
    private static boolean enforceOwnerOnly(FeastSnapshotPermissionStore store, Path target, Logger log) {
        Object trustedFileKey = feastSnapshotTrustedFileKey(target);
        if (trustedFileKey == null) {
            // No trusted identity = no permission change at all: a
            // non-production store may change permissions under its
            // contract and is never re-measured, so refuse it uncalled.
            // Only the production store (or null selecting it) may reuse,
            // and only on the read-only measurement below.
            if (store != null && store != DEFAULT_FEAST_SNAPSHOT_PERMISSION_STORE) {
                log.log(Level.WARNING,
                        "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
                return false;
            }
            if (!isFeastSnapshotOwnerOnlyEffective(
                    target, FEAST_SNAPSHOT_FILE_POSIX_PERMISSIONS)) {
                log.log(Level.WARNING,
                        "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
                return false;
            }
            return true;
        }
        boolean ok;
        try {
            ok = store.enforceOwnerOnly(target);
        } catch (RuntimeException | LinkageError ex) {
            log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex="
                    + ex.getClass().getSimpleName());
            return false;
        }
        if (!ok) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
            return false;
        }
        boolean productionOk;
        try {
            productionOk = restrictFeastSnapshotAccessStrict(target);
        } catch (RuntimeException | LinkageError ex) {
            log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex="
                    + ex.getClass().getSimpleName());
            return false;
        }
        if (!productionOk
                || !hasSameTrustedFeastSnapshotFileKey(target, trustedFileKey)) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
            return false;
        }
        return true;
    }

    /**
     * Creation parent wrapper: a throwing store is a proof failure, never
     * success. The store is only an additional gate -- the production read-only
     * owner-only measurement of {@code parent} always runs afterwards, so a
     * store returning {@code true} never suffices for an unproven parent
     * (fixed reason + type only).
     */
    private static boolean ensureCreationParentOwnerOnly(
            FeastSnapshotCreationPermissionStore store, Path parent, Logger log) {
        boolean ok;
        try {
            ok = store.ensureAndVerifyParentOwnerOnly(parent);
        } catch (RuntimeException | LinkageError ex) {
            log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex="
                    + ex.getClass().getSimpleName());
            return false;
        }
        if (!ok) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
            return false;
        }
        if (!isFeastSnapshotParentOwnerOnlyReadOnly(parent)) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
            return false;
        }
        return true;
    }

    /**
     * Created-file verification wrapper: read-only proof only; a throwing store
     * is a proof failure. The store is only an additional gate -- the production
     * read-only owner-only verification of the parent and the created file
     * always runs afterwards, so a store returning {@code true} never suffices
     * for unmeasured/unproven permissions.
     */
    private static boolean verifyCreationFileOwnerOnly(
            FeastSnapshotCreationPermissionStore store, Path parent, Path target, Logger log) {
        boolean ok;
        try {
            ok = store.verifyCreatedFileOwnerOnly(parent, target);
        } catch (RuntimeException | LinkageError ex) {
            log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex="
                    + ex.getClass().getSimpleName());
            return false;
        }
        if (!ok) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
            return false;
        }
        if (!verifyFeastSnapshotCreatedOwnerOnly(parent, target)) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_PERMISSION_FAILED ex=Unverified");
            return false;
        }
        return true;
    }

    /**
     * Removes the snapshot file this call just created after a failed new-file
     * save, regardless of its size: a failure during the write loop or
     * {@code force(true)} can leave partial or complete content behind, and a
     * refused save must leave no snapshot file at all -- <em>but only under a
     * trusted identity</em> (受付e1916442). The file is deleted only while the
     * non-null trusted {@code fileKey} captured at creation still equals the
     * current NOFOLLOW {@code fileKey}; a path swapped for another regular
     * file (or a symlink/non-regular path) never matches. Where no trusted
     * fileKey exists at creation or now (Windows providers return
     * {@code null}, mismatched, or unobtainable), {@code creationTime} and
     * every other fallback are refused as authorization: no delete and no
     * strict restore run at all, and the refused file is retained untouched
     * (still creation-time owner-only unless externally tampered) for manual
     * reconciliation while the save stays refused ({@code false}). If the
     * first trusted delete fails (for example the file's ACL was widened
     * after creation so the owner lost {@code DELETE}), the trusted fileKey
     * is re-confirmed, strict owner-only access is restored <em>for cleanup
     * only</em> (never as a pre-write tightening and never to rescue the
     * already-refused save), the trusted fileKey is re-confirmed again, and
     * the delete is retried once. Best-effort only (a still-failing delete
     * leaves the save refused, {@code false}).
     */
    private static void deleteCreatedSnapshotIfSameEntity(Path target, Object expectedTrustedFileKey) {
        try {
            if (target == null || expectedTrustedFileKey == null) {
                return;
            }
            // NOFOLLOW trusted fileKey only: a null/unobtainable current key,
            // a swapped regular file, or a symlink/non-regular path never
            // matches, so such a path is never deleted through its victim.
            if (!hasSameTrustedFeastSnapshotFileKey(target, expectedTrustedFileKey)) {
                return;
            }
            try {
                Files.deleteIfExists(target);
                return;
            } catch (IOException | RuntimeException | LinkageError deleteFailure) {
                // Fall through to the cleanup-only recovery below.
            }
            // Cleanup-only recovery: the refused file may sit under an ACL
            // widened after creation (owner without DELETE), so the delete
            // above failed while the owner can still replace the ACL. Restore
            // strict owner-only access only after the trusted fileKey match
            // is re-confirmed, re-confirm it again, then retry the delete
            // once; the save stays refused. Without that re-confirmed match
            // the strict restore never runs.
            if (!hasSameTrustedFeastSnapshotFileKey(target, expectedTrustedFileKey)) {
                return;
            }
            try {
                restrictFeastSnapshotAccessStrict(target);
            } catch (RuntimeException | LinkageError ignored) {
                // The trusted re-check below still decides the delete retry.
            }
            if (!hasSameTrustedFeastSnapshotFileKey(target, expectedTrustedFileKey)) {
                return;
            }
            Files.deleteIfExists(target);
        } catch (IOException | RuntimeException | LinkageError ignored) {
            // Best-effort cleanup; the save has already failed closed.
        }
    }

    /**
     * NOFOLLOW identity token of a regular non-symlink snapshot file: the provider
     * {@code fileKey} where one is exposed (POSIX), otherwise the creation time
     * (Windows providers return a {@code null} fileKey). Content writes change
     * neither component, so this token is stable across our own write. {@code null}
     * when the path is missing, symlinked or non-regular.
     * <p>
     * This token is for <em>non-destructive</em> post-write verification only
     * (a mismatch merely refuses the save). It must never authorize a delete
     * or a permission change: those require {@link #feastSnapshotTrustedFileKey}
     * (受付e1916442 -- the creation-time fallback above is not entity proof).
     */
    private static Object feastSnapshotFileIdentity(Path target) {
        try {
            if (target == null) {
                return null;
            }
            BasicFileAttributes attrs = Files.readAttributes(
                    target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                return null;
            }
            Object key = attrs.fileKey();
            return key != null ? key : attrs.creationTime();
        } catch (IOException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static boolean hasSameFeastSnapshotIdentity(Path target, Object expectedIdentity) {
        return expectedIdentity != null
                && expectedIdentity.equals(feastSnapshotFileIdentity(target));
    }

    /**
     * Trusted NOFOLLOW identity of a regular non-symlink snapshot file: only a
     * non-null provider {@code fileKey} (受付e1916442). Creation time, size and
     * every other fallback are deliberately <em>not</em> identity proof for
     * deletion or permission changes -- on Windows JDK 25 {@code fileKey()} is
     * measured {@code null}, so this returns {@code null} there and callers
     * must retain/refuse without touching the file. {@code null} also when the
     * path is missing, symlinked, non-regular or the attributes are unreadable.
     */
    private static Object feastSnapshotTrustedFileKey(Path target) {
        try {
            if (target == null) {
                return null;
            }
            BasicFileAttributes attrs = Files.readAttributes(
                    target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                return null;
            }
            return attrs.fileKey();
        } catch (IOException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * {@code true} only when {@code expectedTrustedFileKey} is non-null and still
     * equals the current NOFOLLOW trusted {@code fileKey} of {@code target}.
     */
    private static boolean hasSameTrustedFeastSnapshotFileKey(
            Path target, Object expectedTrustedFileKey) {
        return expectedTrustedFileKey != null
                && expectedTrustedFileKey.equals(feastSnapshotTrustedFileKey(target));
    }

    /**
     * Stricter NOFOLLOW entity fingerprint (fileKey-or-marker + creation + size)
     * for windows that include permission enforcement (identical-content reuse,
     * strict restriction): a path swapped for another regular file inside such a
     * window changes the fingerprint even where the provider exposes no fileKey.
     * Modification time is deliberately excluded: it is not entity identity, and
     * owner-initiated tightening is a metadata operation whose timestamp effects
     * are provider-dependent, so a fingerprint spanning re-tightening must not
     * depend on it -- content integrity across the window is proven by the exact
     * byte read-back comparisons, not by timestamps. {@code null} when missing,
     * symlinked or non-regular.
     */
    private static Object feastSnapshotStrictIdentity(Path target) {
        try {
            if (target == null) {
                return null;
            }
            BasicFileAttributes attrs = Files.readAttributes(
                    target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                return null;
            }
            Object key = attrs.fileKey();
            List<Object> token = new ArrayList<>(3);
            token.add(key != null ? key : "nokey");
            token.add(attrs.creationTime());
            token.add(attrs.size());
            return token;
        } catch (IOException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static boolean hasSameFeastSnapshotStrictIdentity(Path target, Object expectedToken) {
        return expectedToken != null
                && expectedToken.equals(feastSnapshotStrictIdentity(target));
    }

    /** NOFOLLOW existence probe: {@code true} when anything occupies {@code target} (even a symlink). */
    private static boolean feastSnapshotExistsNoFollow(Path target) {
        try {
            Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return true;
        } catch (java.nio.file.NoSuchFileException missing) {
            return false;
        } catch (IOException | RuntimeException | LinkageError ignored) {
            // Let the CREATE_NEW / strict-identity decision below fail closed on its own probes.
            return true;
        }
    }

    /**
     * NOFOLLOW identity token of a snapshot destination directory (provider
     * {@code fileKey} where exposed, otherwise creation time). {@code null} when
     * missing, symlinked or not a directory.
     */
    private static Object feastSnapshotDirectoryIdentity(Path directory) {
        try {
            if (directory == null) {
                return null;
            }
            BasicFileAttributes attrs = Files.readAttributes(
                    directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isSymbolicLink()) {
                return null;
            }
            Object key = attrs.fileKey();
            List<Object> token = new ArrayList<>(2);
            token.add(key != null ? key : "nokey");
            token.add(attrs.creationTime());
            return token;
        } catch (IOException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    private static boolean hasSameFeastSnapshotDirectoryIdentity(Path directory, Object expectedToken) {
        return expectedToken != null
                && expectedToken.equals(feastSnapshotDirectoryIdentity(directory));
    }

    private static boolean feastSnapshotPosixSupported() {
        try {
            return java.nio.file.FileSystems.getDefault().supportedFileAttributeViews()
                    .contains("posix");
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * Creation-time file attributes for a new snapshot file: owner-only
     * {@code rw-------} from the first instant where a POSIX view exists. On ACL
     * platforms (no POSIX creation attribute) the file instead inherits the ACL
     * of the already-proven parent directory and is measured read-only after
     * creation — neither path tightens a created file afterwards.
     */
    private static java.nio.file.attribute.FileAttribute<?>[] feastSnapshotCreationFileAttributes() {
        if (feastSnapshotPosixSupported()) {
            return new java.nio.file.attribute.FileAttribute<?>[] {
                java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
            };
        }
        return new java.nio.file.attribute.FileAttribute<?>[0];
    }

    /** Creation-time directory attributes: owner-only {@code rwx------} where a POSIX view exists. */
    private static java.nio.file.attribute.FileAttribute<?>[] feastSnapshotDirectoryCreationFileAttributes() {
        if (feastSnapshotPosixSupported()) {
            return new java.nio.file.attribute.FileAttribute<?>[] {
                java.nio.file.attribute.PosixFilePermissions.asFileAttribute(
                        java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
            };
        }
        return new java.nio.file.attribute.FileAttribute<?>[0];
    }

    /**
     * Read-only owner-only effective measurement through NOFOLLOW views: every
     * view the platform exposes must prove against {@code expectedPosixPermissions}
     * (POSIX exact match) / an owner-only effective ACL — a present-but-unmeasurable
     * or disproven view is never proven. Never modifies permissions.
     */
    private static boolean isFeastSnapshotOwnerOnlyEffective(
            Path target,
            java.util.Set<java.nio.file.attribute.PosixFilePermission> expectedPosixPermissions) {
        boolean posixPresent = false;
        boolean posixProven = false;
        boolean aclPresent = false;
        boolean aclProven = false;
        try {
            java.nio.file.attribute.PosixFileAttributeView posixView = Files.getFileAttributeView(
                    target, java.nio.file.attribute.PosixFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (posixView != null) {
                posixPresent = true;
                try {
                    java.util.Set<java.nio.file.attribute.PosixFilePermission> measured =
                            posixView.readAttributes().permissions();
                    posixProven = measured != null && measured.equals(expectedPosixPermissions);
                } catch (IOException | RuntimeException | LinkageError ignored) {
                    posixProven = false;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            posixPresent = true;
        }
        try {
            AclFileAttributeView aclView = Files.getFileAttributeView(
                    target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (aclView != null) {
                aclPresent = true;
                try {
                    UserPrincipal owner = aclView.getOwner();
                    aclProven = owner != null && isOwnerOnlyAclEffective(owner, aclView.getAcl());
                } catch (IOException | RuntimeException | LinkageError ignored) {
                    aclProven = false;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            aclPresent = true;
        }
        if ((posixPresent && !posixProven) || (aclPresent && !aclProven)) {
            return false;
        }
        return posixProven || aclProven;
    }

    /**
     * Read-only owner-only measurement of a snapshot destination directory:
     * a non-symlink directory measuring owner-only effective through NOFOLLOW
     * views. Never modifies permissions; unverifiable state is {@code false}.
     */
    private static boolean isFeastSnapshotParentOwnerOnlyReadOnly(Path parent) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                    parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isDirectory() || attrs.isSymbolicLink()) {
                return false;
            }
            return isFeastSnapshotOwnerOnlyEffective(
                    parent, FEAST_SNAPSHOT_DIRECTORY_POSIX_PERMISSIONS);
        } catch (IOException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /**
     * Creation-time proof, phase 2 (read-only): the destination directory is
     * still a non-symlink directory measuring owner-only effective, and the
     * just-created still-empty regular non-symlink file measures owner-only
     * effective through NOFOLLOW views. This method never modifies permissions;
     * an unverifiable or mismatched state is {@code false}.
     */
    public static boolean verifyFeastSnapshotCreatedOwnerOnly(Path parent, Path target) {
        if (parent == null || target == null) {
            return false;
        }
        try {
            BasicFileAttributes parentAttrs = Files.readAttributes(
                    parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!parentAttrs.isDirectory() || parentAttrs.isSymbolicLink()) {
                return false;
            }
            if (!isFeastSnapshotOwnerOnlyEffective(
                    parent, FEAST_SNAPSHOT_DIRECTORY_POSIX_PERMISSIONS)) {
                return false;
            }
            BasicFileAttributes attrs = Files.readAttributes(
                    target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.size() != 0L) {
                return false;
            }
            return isFeastSnapshotOwnerOnlyEffective(target, FEAST_SNAPSHOT_FILE_POSIX_PERMISSIONS);
        } catch (IOException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /**
     * Creation-time proof, phase 1: prepares (when missing) and proves the
     * snapshot destination directory owner-only effective <em>before</em> the
     * snapshot file is created. An already-proven directory is left untouched;
     * otherwise the still content-free directory itself is tightened (single
     * owner ALLOW ACL entry with inherit flags where an ACL view exists, then
     * POSIX {@code rwx------} where a POSIX view exists) and measured back
     * strictly read-only. A symlinked/non-directory/unprovable destination is
     * {@code false} — the caller must not create the snapshot file then.
     */
    public static boolean ensureFeastSnapshotParentOwnerOnly(Path parent) {
        if (parent == null) {
            return false;
        }
        try {
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(
                        parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (java.nio.file.NoSuchFileException missing) {
                createFeastSnapshotParentDirectories(parent);
                attrs = Files.readAttributes(
                        parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            }
            if (!attrs.isDirectory() || attrs.isSymbolicLink()) {
                return false;
            }
            if (isFeastSnapshotOwnerOnlyEffective(
                    parent, FEAST_SNAPSHOT_DIRECTORY_POSIX_PERMISSIONS)) {
                return true;
            }
            tightenFeastSnapshotDirectoryOwnerOnly(parent);
            return isFeastSnapshotOwnerOnlyEffective(
                    parent, FEAST_SNAPSHOT_DIRECTORY_POSIX_PERMISSIONS);
        } catch (IOException | RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** Creates the missing destination directory (owner-only at creation on POSIX), falling back to ancestors-first creation. */
    private static void createFeastSnapshotParentDirectories(Path parent) throws IOException {
        try {
            Files.createDirectory(parent, feastSnapshotDirectoryCreationFileAttributes());
            return;
        } catch (FileAlreadyExistsException exists) {
            return;
        } catch (java.nio.file.NoSuchFileException missingAncestor) {
            Files.createDirectories(parent);
        }
    }

    /** Tightens the content-free destination directory before any snapshot file exists inside it. */
    private static void tightenFeastSnapshotDirectoryOwnerOnly(Path directory) {
        try {
            AclFileAttributeView aclView = Files.getFileAttributeView(
                    directory, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (aclView != null) {
                UserPrincipal owner = null;
                try {
                    owner = aclView.getOwner();
                } catch (IOException | RuntimeException | LinkageError ignored) {
                    owner = null;
                }
                if (owner != null) {
                    try {
                        aclView.setAcl(List.of(ownerOnlyDirectoryAclEntry(owner)));
                    } catch (IOException | RuntimeException | LinkageError ignored) {
                        try {
                            aclView.setAcl(List.of(ownerOnlyAclEntry(owner)));
                        } catch (IOException | RuntimeException | LinkageError ignoredAgain) {
                            // The strict read-back measurement in the caller decides.
                        }
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // View acquisition failed: the strict read-back measurement decides.
        }
        try {
            java.nio.file.attribute.PosixFileAttributeView posixView = Files.getFileAttributeView(
                    directory, java.nio.file.attribute.PosixFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (posixView != null) {
                try {
                    posixView.setPermissions(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
                } catch (IOException | RuntimeException | LinkageError ignored) {
                    // The strict read-back measurement in the caller decides.
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // View acquisition failed: the strict read-back measurement decides.
        }
    }

    /** Single owner ALLOW directory entry whose permissions children created afterwards inherit. */
    private static AclEntry ownerOnlyDirectoryAclEntry(UserPrincipal owner) {
        try {
            return AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setFlags(java.nio.file.attribute.AclEntryFlag.FILE_INHERIT,
                            java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT)
                    .setPermissions(
                            AclEntryPermission.READ_DATA,
                            AclEntryPermission.WRITE_DATA,
                            AclEntryPermission.APPEND_DATA,
                            AclEntryPermission.READ_NAMED_ATTRS,
                            AclEntryPermission.WRITE_NAMED_ATTRS,
                            AclEntryPermission.READ_ATTRIBUTES,
                            AclEntryPermission.WRITE_ATTRIBUTES,
                            AclEntryPermission.DELETE,
                            AclEntryPermission.READ_ACL,
                            AclEntryPermission.WRITE_ACL,
                            AclEntryPermission.SYNCHRONIZE)
                    .build();
        } catch (RuntimeException | LinkageError ignored) {
            return ownerOnlyAclEntry(owner);
        }
    }

    /**
     * Reads a snapshot file through a NOFOLLOW channel (a swapped-in symlink is
     * refused by the open itself, never followed). {@code null} on any failure.
     */
    private static byte[] readFeastSnapshotBytesNoFollow(Path target) {
        try (FileChannel channel = FileChannel.open(
                target, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteBuffer buffer = ByteBuffer.allocate(8192);
            while (channel.read(buffer) >= 0) {
                buffer.flip();
                out.write(buffer.array(), 0, buffer.remaining());
                buffer.clear();
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * Effective owner-only test for measured ACL entries: the owner principal must
     * hold an ALLOW granting {@code READ_DATA}, no ALLOW entry for any other
     * principal may grant read/write access to the snapshot content or any
     * control permission over it, and no DENY entry may touch read/write (DENY
     * precedence is platform-defined, so a DENY-bearing ACL is never proven).
     * "Control" covers every non-owner ALLOW permission that can read or alter
     * the file or its metadata -- {@code READ_ACL}/{@code WRITE_ACL},
     * {@code WRITE_ATTRIBUTES}/{@code WRITE_NAMED_ATTRS}, {@code DELETE}/
     * {@code DELETE_CHILD} and the named-attribute/execute access bits; only a
     * lone {@code SYNCHRONIZE} bit grants nothing by itself and is inert.
     * Non-owner entries granting none of these (e.g. the inert POSIX-ACL
     * {@code group::---} / {@code other::---} entries a Linux ACL view always
     * reports) do not break the proof. {@code null}/empty ACLs, a {@code null}
     * owner and malformed entries are never proven.
     */
    public static boolean isOwnerOnlyAclEffective(UserPrincipal owner, List<AclEntry> acl) {
        if (owner == null || acl == null || acl.isEmpty()) {
            return false;
        }
        boolean ownerRead = false;
        for (AclEntry entry : acl) {
            if (entry == null || entry.type() == null || entry.principal() == null
                    || entry.permissions() == null) {
                return false;
            }
            boolean reads = entry.permissions().contains(AclEntryPermission.READ_DATA)
                    || entry.permissions().contains(AclEntryPermission.READ_ACL);
            boolean writes = entry.permissions().contains(AclEntryPermission.WRITE_DATA)
                    || entry.permissions().contains(AclEntryPermission.APPEND_DATA);
            // Control permissions let another principal rewrite the ACL, alter
            // metadata, or delete the file/its children -- owner-only access is
            // disproven even when no content read/write bit is present.
            boolean controls = entry.permissions().contains(AclEntryPermission.WRITE_ACL)
                    || entry.permissions().contains(AclEntryPermission.WRITE_ATTRIBUTES)
                    || entry.permissions().contains(AclEntryPermission.WRITE_NAMED_ATTRS)
                    || entry.permissions().contains(AclEntryPermission.READ_NAMED_ATTRS)
                    || entry.permissions().contains(AclEntryPermission.READ_ATTRIBUTES)
                    || entry.permissions().contains(AclEntryPermission.DELETE)
                    || entry.permissions().contains(AclEntryPermission.DELETE_CHILD)
                    || entry.permissions().contains(AclEntryPermission.EXECUTE);
            if (entry.type() == AclEntryType.DENY) {
                if (reads || writes) {
                    return false;
                }
                continue;
            }
            if (entry.type() != AclEntryType.ALLOW) {
                return false;
            }
            if (samePrincipal(owner, entry.principal())) {
                if (entry.permissions().contains(AclEntryPermission.READ_DATA)) {
                    ownerRead = true;
                }
            } else if (reads || writes || controls) {
                return false;
            }
        }
        return ownerRead;
    }

    /**
     * Strict owner-only restriction + read-back proof for a snapshot file (Dot
     * 受付65da006d): every view the platform exposes is enforced and measured
     * back — POSIX {@code rw-------} exactly, and (where an ACL view also exists)
     * an owner-only effective ACL with no other principal granted read/write of
     * the content. On dual-view systems a successful POSIX result alone therefore
     * never suffices: an ACL still granting another principal read access fails
     * the whole proof. A present view whose enforcement/measurement <em>throws</em>
     * is unverifiable rather than disproven; it may only be carried by a proven
     * ACL view when the POSIX view itself could not be applied or measured (the
     * pre-existing ACL fallthrough), never the reverse. Returns {@code true} only
     * when effective owner-only access is proven by the applicable views; no view,
     * no owner, a measured mismatch or a NOFOLLOW identity change is {@code false}
     * — never a best-effort success. The snapshot holds owner names/UUIDs and
     * item data, so other local accounts must not read it.
     */
    public static boolean restrictFeastSnapshotAccessStrict(Path target) {
        if (target == null) {
            return false;
        }
        Object strictIdentity = feastSnapshotStrictIdentity(target);
        if (strictIdentity == null) {
            return false;
        }
        boolean posixProven = false;
        boolean posixDisproven = false;
        boolean aclPresent = false;
        boolean aclProven = false;
        boolean aclDisproven = false;
        AclFileAttributeView aclView = null;
        // ACL view first (when present): replace the ACL with a single owner ALLOW
        // entry. A POSIX chmod alone would only mask named POSIX-ACL entries, not
        // remove them, so on dual-view systems both enforcements must run and both
        // effective views must be measured back below.
        try {
            aclView = Files.getFileAttributeView(
                    target, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (aclView != null) {
                aclPresent = true;
                UserPrincipal aclOwner = aclView.getOwner();
                if (aclOwner != null) {
                    try {
                        aclView.setAcl(List.of(ownerOnlyAclEntry(aclOwner)));
                    } catch (IOException | RuntimeException | LinkageError ignored) {
                        // The final ACL measurement below decides this view: an ACL
                        // that already measures owner-only effective access can
                        // still prove; one still granting another principal read
                        // is disproven there.
                    }
                }
            }
        } catch (IOException | RuntimeException | LinkageError ignored) {
            aclView = null;
        }
        // POSIX view: chmod rw------- after the ACL step (so the measured mode is
        // the final mode on POSIX-ACL systems), then measure it back exactly. A
        // measurement that completes but differs is disproof; an exception while
        // applying/measuring leaves the view merely unverifiable.
        try {
            java.nio.file.attribute.PosixFileAttributeView posixView =
                    Files.getFileAttributeView(
                            target, java.nio.file.attribute.PosixFileAttributeView.class,
                            LinkOption.NOFOLLOW_LINKS);
            if (posixView != null) {
                try {
                    posixView.setPermissions(
                            java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                    java.util.Set<java.nio.file.attribute.PosixFilePermission> measured =
                            posixView.readAttributes().permissions();
                    posixProven = measured != null
                            && measured.equals(java.util.Set.of(
                                    java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                                    java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
                    posixDisproven = !posixProven;
                } catch (IOException | RuntimeException | LinkageError ignored) {
                    // Present but unverifiable: neither proven nor disproven.
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // View acquisition itself failed: no POSIX proof can be claimed.
        }
        // Final ACL measurement after the POSIX chmod: the chmod must not leave
        // (or resurrect) another principal's read access in the ACL view.
        if (aclPresent && aclView != null) {
            try {
                UserPrincipal measuredOwner = aclView.getOwner();
                if (measuredOwner == null) {
                    aclDisproven = true;
                } else {
                    aclProven = isOwnerOnlyAclEffective(measuredOwner, aclView.getAcl());
                    aclDisproven = !aclProven;
                }
            } catch (IOException | RuntimeException | LinkageError ignored) {
                // Unverifiable: neither proven nor disproven by measurement.
            }
        }
        if (!hasSameFeastSnapshotStrictIdentity(target, strictIdentity)) {
            return false;
        }
        if (posixDisproven || aclDisproven) {
            return false;
        }
        if (posixProven && aclPresent) {
            // Both views exist and POSIX proved owner-only: ACL must prove too --
            // a remaining other-principal ACL read (or an unverifiable ACL view)
            // fails the whole proof instead of trusting the POSIX bits alone.
            return aclProven;
        }
        if (posixProven || aclProven) {
            return true;
        }
        return false;
    }

    /** Owner-principal equality by identity/equality, falling back to case-insensitive name. */
    private static boolean samePrincipal(java.nio.file.attribute.UserPrincipal first,
            java.nio.file.attribute.UserPrincipal second) {
        if (first == second) {
            return true;
        }
        if (first == null || second == null) {
            return false;
        }
        if (first.equals(second)) {
            return true;
        }
        String firstName = first.getName();
        String secondName = second.getName();
        return firstName != null && secondName != null && firstName.equalsIgnoreCase(secondName);
    }

    /** Single ALLOW ACL entry granting the owner principal full snapshot-file access. */
    private static java.nio.file.attribute.AclEntry ownerOnlyAclEntry(
            java.nio.file.attribute.UserPrincipal owner) {
        return java.nio.file.attribute.AclEntry.newBuilder()
                .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(
                        java.nio.file.attribute.AclEntryPermission.READ_DATA,
                        java.nio.file.attribute.AclEntryPermission.WRITE_DATA,
                        java.nio.file.attribute.AclEntryPermission.APPEND_DATA,
                        java.nio.file.attribute.AclEntryPermission.READ_NAMED_ATTRS,
                        java.nio.file.attribute.AclEntryPermission.WRITE_NAMED_ATTRS,
                        java.nio.file.attribute.AclEntryPermission.READ_ATTRIBUTES,
                        java.nio.file.attribute.AclEntryPermission.WRITE_ATTRIBUTES,
                        java.nio.file.attribute.AclEntryPermission.DELETE,
                        java.nio.file.attribute.AclEntryPermission.READ_ACL,
                        java.nio.file.attribute.AclEntryPermission.WRITE_ACL,
                        java.nio.file.attribute.AclEntryPermission.SYNCHRONIZE)
                .build();
    }

    /**
     * Best-effort owner-only restriction of a snapshot file (same pattern as
     * {@code DeathEscrowOperationJournal}): POSIX {@code rw-------} where a POSIX
     * view exists, otherwise a single-owner ALLOW ACL where an ACL view exists.
     * The snapshot holds owner names/UUIDs and item data, so other local accounts
     * must not read it. Never throws and never fails the caller's durable save;
     * failures log a fixed reason with the exception type name only. The durable
     * snapshot save itself no longer relies on this best-effort helper: new files
     * require the creation-time proof of {@link #verifyFeastSnapshotCreatedOwnerOnly}
     * and reuse requires {@link #restrictFeastSnapshotAccessStrict(Path)} proof
     * (Dot 受付65da006d / 受付f9492460).
     */
    public static void restrictFeastSnapshotAccessBestEffort(Path target) {
        if (target == null || feastSnapshotStrictIdentity(target) == null) {
            return;
        }
        Logger log = Logger.getLogger(FeastDisplayManager.class.getName());
        try {
            java.nio.file.attribute.PosixFileAttributeView posixView =
                    Files.getFileAttributeView(
                            target, java.nio.file.attribute.PosixFileAttributeView.class,
                            LinkOption.NOFOLLOW_LINKS);
            if (posixView != null) {
                posixView.setPermissions(
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                return;
            }
        } catch (IOException | RuntimeException | LinkageError ignored) {
            // Fall through to the ACL attempt (e.g. a platform exposing both views).
        }
        try {
            java.nio.file.attribute.AclFileAttributeView aclView =
                    Files.getFileAttributeView(
                            target, java.nio.file.attribute.AclFileAttributeView.class,
                            LinkOption.NOFOLLOW_LINKS);
            if (aclView == null) {
                log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_ACL_FAILED ex=NoAclAttributeView");
                return;
            }
            java.nio.file.attribute.UserPrincipal owner = aclView.getOwner();
            if (owner == null) {
                log.log(Level.WARNING, "b271-feast reason=FEAST_SNAPSHOT_ACL_FAILED ex=NoOwner");
                return;
            }
            aclView.setAcl(List.of(ownerOnlyAclEntry(owner)));
        } catch (IOException | RuntimeException | LinkageError ex) {
            log.log(Level.WARNING,
                    "b271-feast reason=FEAST_SNAPSHOT_ACL_FAILED ex=" + ex.getClass().getSimpleName());
        }
    }

    private static String encField(String value) {
        return value == null ? "-"
                : Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String decField(String token) {
        if ("-".equals(token)) {
            return null;
        }
        byte[] bytes = Base64.getDecoder().decode(token);
        if (!Base64.getEncoder().encodeToString(bytes).equals(token)) {
            throw new IllegalArgumentException("non-canonical base64 field");
        }
        // 受付2e7a8185 P3: strict REPORT decoding, exactly like the whole-file
        // decode — invalid UTF-8 is corruption (the caller reads it as empty),
        // never a replacement-character string.
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            throw new IllegalArgumentException("invalid utf-8 field", ex);
        }
    }

    private static void requireCanonicalBase64(String token) {
        byte[] bytes = Base64.getDecoder().decode(token);
        if (!Base64.getEncoder().encodeToString(bytes).equals(token)) {
            throw new IllegalArgumentException("non-canonical base64 token");
        }
    }

    private static String flag(boolean value) {
        return value ? "1" : "0";
    }

    private static boolean parseFlag(String token) {
        if ("1".equals(token)) {
            return true;
        }
        if ("0".equals(token)) {
            return false;
        }
        throw new IllegalArgumentException("invalid flag field");
    }

    private static String encStringList(List<String> values) {
        if (values == null) {
            return "-";
        }
        if (values.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            String v = values.get(i);
            if (v == null) {
                sb.append('-');
            } else if (v.isEmpty()) {
                sb.append('!');
            } else {
                sb.append(Base64.getEncoder().encodeToString(v.getBytes(StandardCharsets.UTF_8)));
            }
        }
        return sb.toString();
    }

    private static List<String> decStringList(String token) {
        if ("-".equals(token)) {
            return null;
        }
        if (token.isEmpty()) {
            return List.of();
        }
        String[] parts = token.split(",", -1);
        List<String> out = new ArrayList<>(parts.length);
        for (String part : parts) {
            if ("-".equals(part)) {
                out.add(null);
            } else if ("!".equals(part)) {
                out.add("");
            } else {
                out.add(decField(part));
            }
        }
        return out;
    }

    private static String encBuffs(List<BuffSpec> buffs) {
        if (buffs == null || buffs.isEmpty()) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < buffs.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            BuffSpec buff = buffs.get(i);
            sb.append(encField(buff.effectType()))
                    .append(':').append(buff.amplifier())
                    .append(':').append(buff.durationSeconds())
                    .append(':').append(flag(buff.satiety()));
        }
        return sb.toString();
    }

    private static List<BuffSpec> decBuffs(String token) {
        if ("-".equals(token)) {
            return List.of();
        }
        String[] entries = token.split(",", -1);
        List<BuffSpec> out = new ArrayList<>(entries.length);
        for (String entry : entries) {
            String[] p = entry.split(":", -1);
            if (p.length != 4) {
                throw new IllegalArgumentException("invalid buff field");
            }
            String effect = decField(p[0]);
            out.add(new BuffSpec(effect == null ? "" : effect,
                    Integer.parseInt(p[1]), Integer.parseInt(p[2]), parseFlag(p[3])));
        }
        return out;
    }

    public void start() {
        // B-271 (受付244d64ef): recollect held feasts from the journal first (read-only).
        // Held rows load for position ownership but are never expired-deleted,
        // orphan-cleaned, synced or given ambient effects. If the collection itself
        // fails, the held set is unknown: fail closed and touch neither the world
        // nor DB rows (an empty set must never be mistaken for "nothing held").
        if (!refreshHeldFeasts()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_HELD_COLLECT_FAILED startup cleanup/sync/periodic skipped");
            feastsById.clear();
            idByPos.clear();
            visualsById.clear();
            return;
        }
        // B-271 (Dot監査 c2181385): while blocked, startup must not touch the world or
        // DB rows — no orphan cleanup, no expired-row deleteFeast, no visual sync and
        // no periodic ambient task. Only the in-memory maps are cleared; normal
        // cooking publication elsewhere is unaffected (dependent-operation-only gate).
        if (isLifecycleBlocked()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED startup cleanup/sync/periodic skipped");
            feastsById.clear();
            idByPos.clear();
            visualsById.clear();
            return;
        }
        if (heldFeastIds.isEmpty()) {
            cleanupOrphanEntitiesInLoadedWorlds();
        } else {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_HELD startup orphan cleanup skipped");
        }
        feastsById.clear();
        idByPos.clear();
        visualsById.clear();
        try {
            for (PlacedFeastRow row : database.listAllFeasts()) {
                if (isFeastHeld(row.id())) {
                    // Held: preserve the durable row verbatim (no expired-row delete).
                    feastsById.put(row.id(), row);
                    idByPos.put(new BlockPosKey(row.world(), row.x(), row.y(), row.z()), row.id());
                    continue;
                }
                if (row.servingsLeft() <= 0) {
                    // B-271 P2-3: snapshot before the destructive expired-row
                    // delete; on failure the row stays (loaded for position
                    // ownership) and the delete is skipped this start.
                    if (!saveFeastRecoverySnapshotBeforeDelete(KIND_FEAST_CLEAR, row.id(), "-",
                            "feast-expired", row, null, true)) {
                        plugin.getLogger().log(Level.WARNING,
                                "b271-feast reason=FEAST_SNAPSHOT_FAILED startup expired delete skipped");
                        feastsById.put(row.id(), row);
                        idByPos.put(new BlockPosKey(row.world(), row.x(), row.y(), row.z()), row.id());
                        continue;
                    }
                    database.deleteFeast(row.id());
                    continue;
                }
                feastsById.put(row.id(), row);
                idByPos.put(new BlockPosKey(row.world(), row.x(), row.y(), row.z()), row.id());
            }
            loadedSuccessfully = true;
            loadGeneration++;
        } catch (SQLException ex) {
            loadedSuccessfully = false;
            plugin.getLogger().log(Level.WARNING, "Failed to load placed_feasts from database", ex);
        }

        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            if (isFeastHeld(row.id())) {
                continue;
            }
            World world = plugin.getServer().getWorld(row.world());
            if (world != null && world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
                syncLoadedFeast(world, row);
            }
        }
        if (ambientTask == null) {
            ambientTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickAmbientEffects, 20L, 20L);
        }
    }

    public void stop() {
        if (ambientTask != null) {
            ambientTask.cancel();
            ambientTask = null;
        }
        // B-271 (Dot監査 c2181385): while blocked, stop still cancels the periodic task
        // and clears the in-memory maps, but skips unproven world-entity removal and
        // orphan cleanup (no world changes against the frozen ledger).
        boolean lifecycleBlocked = isLifecycleBlocked();
        if (!lifecycleBlocked) {
            for (Map.Entry<String, FeastVisuals> entry : visualsById.entrySet()) {
                if (isFeastHeld(entry.getKey())) {
                    continue;
                }
                FeastVisuals visuals = entry.getValue();
                removeEntityByUuid(visuals.itemDisplayUuid);
                removeEntityByUuid(visuals.textDisplayUuid);
                removeEntityByUuid(visuals.interactionUuid);
            }
        }
        visualsById.clear();
        if (lifecycleBlocked) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED stop world cleanup skipped");
        } else if (!heldFeastIds.isEmpty()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_HELD stop orphan cleanup skipped");
        } else {
            cleanupOrphanEntitiesInLoadedWorlds();
        }
        feastsById.clear();
        idByPos.clear();
        lastEatMsByPlayer.clear();
        inProgressFeasts.clear();
    }

    public int countLoadedVisualEntities() {
        int count = 0;
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class, Interaction.class)) {
                if (isFeastEntity(entity)) {
                    count++;
                }
            }
        }
        return count;
    }

    /** B-243a QoL bridge pure reads. */
    public boolean isLoadedSuccessfully() {
        return loadedSuccessfully;
    }

    public long loadGeneration() {
        return loadGeneration;
    }

    /** Feasts have no minigame session; always {@code false} (pure read). */
    public boolean isPlayerMinigaming(UUID playerId) {
        return false;
    }

    public Optional<PlacedFeastRow> findFeast(String feastId) {
        return feastId == null ? Optional.empty() : Optional.ofNullable(feastsById.get(feastId));
    }

    public Optional<PlacedFeastRow> findFeastAt(World world, int x, int y, int z) {
        if (world == null) {
            return Optional.empty();
        }
        String id = idByPos.get(new BlockPosKey(world.getName(), x, y, z));
        return id == null ? Optional.empty() : Optional.ofNullable(feastsById.get(id));
    }

    public List<PlacedFeastRow> listFeastsByOwner(UUID ownerUuid) {
        if (ownerUuid == null) {
            return List.of();
        }
        String target = ownerUuid.toString();
        List<PlacedFeastRow> out = new ArrayList<>();
        for (PlacedFeastRow row : feastsById.values()) {
            if (target.equalsIgnoreCase(row.ownerUuid())) {
                out.add(row);
            }
        }
        return List.copyOf(out);
    }

    public Optional<String> resolveFeastId(Entity entity) {
        if (!isFeastEntity(entity)) {
            return Optional.empty();
        }
        String id = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? Optional.empty() : Optional.of(id);
    }

    /**
     * B-304 P1-1: {@code true} when the dish came from practice-kit materials
     * ({@code fugu:trial_kit_item} tag present, any PDC type). Such dishes must
     * never become a placed feast: reclaiming one via {@code reconstructDishItem}
     * would regenerate an untagged, sellable/tradable dish and launder the
     * practice-kit material. Pure static guard for {@link #placeFeast}.
     */
    public static boolean isTrialDishBlockedForFeast(ItemStack handItem) {
        return handItem != null && CookingItems.hasTrialKitTag(handItem);
    }

    public boolean placeFeast(Player player, Block supportBlock, ItemStack handItem, EquipmentSlot hand) {
        if (isLifecycleBlocked()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED place refused");
            return false;
        }
        if (player == null || supportBlock == null || handItem == null) {
            return false;
        }
        Optional<StoredDishMeta> metaOpt = CookingItems.readDishMeta(handItem);
        if (metaOpt.isEmpty() || !metaOpt.get().feastTable()) {
            return false;
        }
        // B-304 P1-1: fail closed before any DB insert / journal stage. A trial-kit
        // dish placed as a feast could be reclaimed as a fresh untagged dish
        // (reconstructDishItem), so it must never reach PlacedFeastRow.
        if (isTrialDishBlockedForFeast(handItem)) {
            CookingTexts.sendWarn(player, "練習キット素材で作った料理は大皿として設置できません。");
            return false;
        }
        StoredDishMeta meta = metaOpt.get();
        World world = supportBlock.getWorld();
        if (FeastLogic.isRaidWorld(world.getName())) {
            CookingTexts.sendError(player, "レイドワールドではごちそう大皿を設置できません。");
            return false;
        }
        if (isDisallowedSupportBlock(supportBlock.getType())) {
            CookingTexts.sendWarn(player, "大釜や焚き火の上には大皿を設置できません。");
            return false;
        }
        if (!supportBlock.getType().isSolid()) {
            CookingTexts.sendWarn(player, "固体ブロックの上面に設置してください。");
            return false;
        }
        Block above = supportBlock.getRelative(BlockFace.UP);
        if (!above.getType().isAir()) {
            CookingTexts.sendWarn(player, "設置先の上に空きスペースが必要です。");
            return false;
        }
        if (!CookingRegionGuard.canPlace(player, above, supportBlock, handItem, hand)) {
            CookingTexts.sendWarn(player, "保護領域のため、ここには設置できません。");
            return false;
        }
        BlockPosKey posKey = new BlockPosKey(world.getName(), above.getX(), above.getY(), above.getZ());
        if (idByPos.containsKey(posKey)) {
            CookingTexts.sendWarn(player, "その場所にはすでに料理が置かれています。");
            return false;
        }

        int owned = countOwnedFeasts(player.getUniqueId());
        if (!FeastLogic.canPlaceMore(owned, config.maxFeastsPerPlayer())) {
            CookingTexts.sendWarn(player, "大皿の設置上限（" + config.maxFeastsPerPlayer() + " 皿）に達しています。");
            return false;
        }

        int maxServings = Math.max(1, meta.servings());
        long nowMs = System.currentTimeMillis();
        String id = UUID.randomUUID().toString();
        float yaw = normalizeYaw(player.getLocation().getYaw() + 180.0f);
        PlacedFeastRow row = new PlacedFeastRow(
                id,
                world.getName(),
                above.getX(),
                above.getY(),
                above.getZ(),
                yaw,
                player.getUniqueId().toString(),
                player.getName(),
                meta.dishId(),
                meta.displayName(),
                meta.stars(),
                maxServings,
                maxServings,
                meta.aiVessel(),
                meta.fishCredit(),
                meta.fishHabitat(),
                meta.aiComboHash(),
                List.of(),
                nowMs,
                meta.buffs(),
                meta.satiety(),
                meta.bizarre(),
                meta.aiComment(),
                CookingItems.resolveVisualKey(handItem));

        // B-271 (受付244d64ef): durable insert and world/inventory handoff are separate
        // journal stages; a one-sided outcome is retained UNKNOWN (held), never
        // auto-retried, re-granted or rolled back. The handoff below is DB-free
        // (visual spawn, inventory consume and notices only), so it may run under
        // the journal monitor without inverting the lock order.
        FeastStageOutcome outcome = executeStagedOperation(
                database.operationJournal(),
                KIND_FEAST_PLACE,
                id,
                player.getUniqueId().toString(),
                "feast-table",
                nowMs,
                () -> !isLifecycleBlocked(),
                () -> database.tryInsertFeast(row),
                () -> {
                    feastsById.put(id, row);
                    idByPos.put(posKey, id);
                    spawnVisuals(world, row);

                    if (player.getGameMode() != GameMode.CREATIVE && hand != null) {
                        ItemStack used = player.getInventory().getItem(hand);
                        if (used != null && used.getAmount() > 0) {
                            used.setAmount(used.getAmount() - 1);
                            player.getInventory().setItem(hand, used.getAmount() <= 0 ? null : used);
                        }
                    }

                    Location fxLoc = new Location(world, above.getX() + 0.5, above.getY() + 0.35, above.getZ() + 0.5);
                    world.playSound(fxLoc, Sound.BLOCK_WOOD_PLACE, 0.8f, 1.15f);
                    world.playSound(fxLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.45f, 1.25f);
                    world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 6, 0.25, 0.15, 0.25, 0.0);
                    CookingTexts.sendSuccess(player, "「" + row.displayName() + "」を設置しました（全" + maxServings + "人前・右クリックで取り分け）");
                });
        if (outcome == FeastStageOutcome.DENIED) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_DB_NOT_APPLIED place aborted");
            CookingTexts.sendError(player, "大皿の設置保存に失敗しました。");
            return false;
        }
        if (outcome == FeastStageOutcome.UNKNOWN) {
            heldFeastIds.add(id);
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_PARTIAL_UNKNOWN place held");
            CookingTexts.sendError(player, "大皿の設置保存に失敗しました。");
            return false;
        }
        return true;
    }

    /**
     * Expected post-image of one eat on the durable row: exactly the columns
     * {@code tryUpdateFeastServings} writes change ({@code servingsLeft} and the
     * eaters), every other field is the pre-image verbatim. Shared by the
     * pre-DB recovery snapshot and the post-confirm in-memory handoff so the
     * two can never diverge.
     */
    private static PlacedFeastRow feastRowAfterServing(
            PlacedFeastRow row, int nextServings, List<String> updatedEaters) {
        return new PlacedFeastRow(
                row.id(),
                row.world(),
                row.x(),
                row.y(),
                row.z(),
                row.yaw(),
                row.ownerUuid(),
                row.ownerName(),
                row.dishId(),
                row.displayName(),
                row.stars(),
                nextServings,
                row.maxServings(),
                row.vesselKey(),
                row.fishCredit(),
                row.fishHabitat(),
                row.aiComboHash(),
                updatedEaters,
                row.placedAtMs(),
                row.buffs(),
                row.satiety(),
                row.bizarre(),
                row.aiComment(),
                row.visualId());
    }

    public boolean eatServing(Player player, String feastId) {
        if (isLifecycleBlocked()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED eat refused");
            return false;
        }
        if (player == null || feastId == null || feastId.isBlank()) {
            return false;
        }
        if (!inProgressFeasts.add(feastId)) {
            return false;
        }
        try {
            if (isFeastHeld(feastId)) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_HELD eat refused");
                return false;
            }
            PlacedFeastRow row = feastsById.get(feastId);
            if (row == null || row.servingsLeft() <= 0) {
                return false;
            }
            long nowMs = System.currentTimeMillis();
            long lastEat = lastEatMsByPlayer.getOrDefault(player.getUniqueId(), -1L);
            if (!FeastLogic.canEatNow(lastEat, nowMs, FeastLogic.DEFAULT_EAT_DEBOUNCE_MS)) {
                long remMs = FeastLogic.remainingDebounceMs(lastEat, nowMs, FeastLogic.DEFAULT_EAT_DEBOUNCE_MS);
                long remSec = Math.max(1L, (remMs + 999L) / 1000L);
                CookingTexts.actionBar(player, "取り分け待機中（あと " + remSec + " 秒）", NamedTextColor.YELLOW);
                return false;
            }

            int nextServings = row.servingsLeft() - 1;
            FeastLogic.GatheringBonusOutcome gathering = FeastLogic.evaluateGathering(
                    row.eaters(), player.getUniqueId().toString(), config.feastGatheringBonusSeconds());
            // B-271 P2: resolve every DB-dependent read (dish meta, AI record lookup)
            // here, before the staged operation, so the synchronized handoff never
            // calls the database. A resolution failure aborts before the durable
            // stage, so nothing is applied and nothing needs holding.
            StoredDishMeta dishMeta;
            try {
                dishMeta = reconstructDishMeta(row);
            } catch (RuntimeException | LinkageError ex) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_META_RESOLVE_FAILED eat aborted ex="
                                + ex.getClass().getSimpleName());
                return false;
            }
            // B-271 (受付244d64ef): both servings branches share one staged boundary.
            // The durable stage (servings update or last-serving delete) is confirmed
            // first; the handoff then runs under a synchronized lifecycle+generation
            // re-check. A DB refusal (DENIED) hands off nothing; a one-sided outcome
            // (UNKNOWN) is retained and held — never re-granted or rolled back.
            // B-271 P2-3 / 受付2e7a8185 P1: BOTH branches first durably snapshot the
            // pre-image row (+ reconstructable item when possible) together with the
            // expected post-image (the decremented row, or DELETED for the last
            // serving); a snapshot failure DENIES the parent before the DB
            // decrement/delete and handoff, leaving the row untouched.
            PlacedFeastRow expectedAfterEat = nextServings > 0
                    ? feastRowAfterServing(row, nextServings, gathering.updatedEaters())
                    : null;
            FeastSnapshotProvider feastSnapshot =
                    parentId -> buildFeastRecoverySnapshot(parentId, KIND_FEAST_EAT, feastId,
                            player.getUniqueId().toString(), "serving", row, expectedAfterEat,
                            nextServings == 0, null, true);
            FeastStageOutcome outcome = executeStagedOperation(
                    database.operationJournal(),
                    KIND_FEAST_EAT,
                    feastId,
                    player.getUniqueId().toString(),
                    "serving",
                    nowMs,
                    () -> !isLifecycleBlocked(),
                    () -> nextServings > 0
                            ? database.tryUpdateFeastServings(feastId, nextServings, gathering.updatedEaters())
                            : database.deleteFeast(feastId),
                    () -> applyEatHandoff(row, player, feastId, nextServings, gathering, nowMs, dishMeta),
                    feastSnapshot,
                    DEFAULT_FEAST_SNAPSHOT_STORE);
            if (outcome == FeastStageOutcome.DENIED) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_DB_NOT_APPLIED eat aborted");
                return false;
            }
            if (outcome == FeastStageOutcome.UNKNOWN) {
                heldFeastIds.add(feastId);
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_PARTIAL_UNKNOWN eat held");
                return false;
            }
            // B-271 P2: the hospitality profile write + owner milestone notice run
            // only after the parent CONFIRMED, outside the journal monitor; its
            // failure is swallowed there (fixed log only) and never undoes the eat.
            recordFeastHospitality(row, player.getUniqueId().toString(), nowMs);
            return true;
        } finally {
            inProgressFeasts.remove(feastId);
        }
    }

    /**
     * B-271 (受付244d64ef): eat handoff stage — buffs, healing, gathering bonus,
     * map/visual updates and notices. Runs only after the durable stage confirmed
     * and the lifecycle/generation re-check passed. The dish meta is pre-resolved
     * by the caller before the staged operation and the hospitality profile write
     * runs after the parent CONFIRMED, so this stage (executed under the journal
     * monitor) performs no DB access at all.
     */
    private void applyEatHandoff(
            PlacedFeastRow row,
            Player player,
            String feastId,
            int nextServings,
            FeastLogic.GatheringBonusOutcome gathering,
            long nowMs,
            StoredDishMeta dishMeta) {
        lastEatMsByPlayer.put(player.getUniqueId(), nowMs);
        // Headless-test instances have no buffManager: skip buff application
        // explicitly rather than dereferencing null (production is never null here).
        CookingBuffManager.ApplyResult applyResult = buffManager == null
                ? null
                : buffManager.applyDishBuff(player, dishMeta);
        boolean hasProtectedEffects = applyResult != null
                && applyResult.protectedEffects() != null
                && !applyResult.protectedEffects().isEmpty();

        boolean fullRestore = !dishMeta.bizarre()
                && (row.stars() >= 3
                        || "LEGENDARY".equals(row.fishHabitat())
                        || FishBonusLogic.isBigCatchCredit(row.fishCredit()));
        if (fullRestore) {
            player.setFoodLevel(20);
            player.setSaturation(20.0f);
        } else if (!dishMeta.bizarre()) {
            player.setFoodLevel(Math.min(20, player.getFoodLevel() + 8));
            player.setSaturation(Math.min(20.0f, player.getSaturation() + 8.0f));
        }

        World world = plugin.getServer().getWorld(row.world());
        Location fxLoc = world != null
                ? new Location(world, row.x() + 0.5, row.y() + 0.45, row.z() + 0.5)
                : player.getLocation().add(0.0, 1.0, 0.0);

        if (world != null) {
            world.playSound(fxLoc, Sound.ENTITY_PLAYER_BURP, 0.7f, 1.15f);
            world.spawnParticle(Particle.HAPPY_VILLAGER, fxLoc, 8, 0.25, 0.2, 0.25, 0.0);
        }

        if (gathering.active() && !dishMeta.bizarre() && gathering.bonusSeconds() > 0) {
            boolean extendedSelf = buffManager != null
                    && buffManager.extendActiveBuffs(player, gathering.bonusSeconds());
            if (extendedSelf) {
                if (world != null) {
                    world.playSound(fxLoc, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.8f, 1.25f);
                    world.spawnParticle(Particle.HEART, fxLoc, 6, 0.35, 0.25, 0.35, 0.02);
                }
                CookingTexts.sendHighlight(player, "乾杯！団らんボーナス +2分（仲間と食卓を囲みました）");
            } else if (hasProtectedEffects) {
                CookingTexts.sendInfo(player, "既存の上位バフ効果を維持しました。");
            }
            if (gathering.newlyActivated()) {
                notifyAndExtendPriorEaters(row, player, gathering.bonusSeconds());
            }
        } else if (hasProtectedEffects) {
            CookingTexts.sendInfo(player, "既存の上位バフ効果を維持しました。");
        }

        if (nextServings > 0) {
            PlacedFeastRow updated = feastRowAfterServing(row, nextServings, gathering.updatedEaters());
            feastsById.put(feastId, updated);
            if (world != null && world.isChunkLoaded(updated.x() >> 4, updated.z() >> 4)) {
                syncVisuals(world, updated);
            }
            CookingTexts.actionBar(
                    player,
                    updated.displayName()
                            + " "
                            + CookingTexts.starsSolid(updated.stars())
                            + " を取り分け（"
                            + FeastLogic.formatServingsLabel(nextServings, updated.maxServings())
                            + "）",
                    NamedTextColor.GOLD);
        } else {
            removeFeastVisualsAndMaps(row);
            if (world != null) {
                world.spawnParticle(Particle.TOTEM_OF_UNDYING, fxLoc, 10, 0.3, 0.25, 0.3, 0.06);
                world.playSound(fxLoc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.35f);
            }
            CookingTexts.sendSuccess(player, "「" + row.displayName() + "」をきれいに平らげました！");
        }
    }

    public boolean reclaimFeast(Player player, String feastId) {
        if (isLifecycleBlocked()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED reclaim refused");
            return false;
        }
        if (player == null || feastId == null || feastId.isBlank()) {
            return false;
        }
        if (!inProgressFeasts.add(feastId)) {
            return false;
        }
        try {
            if (isFeastHeld(feastId)) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_HELD reclaim refused");
                return false;
            }
            PlacedFeastRow row = feastsById.get(feastId);
            if (row == null) {
                return false;
            }
            if (!row.ownerUuid().equalsIgnoreCase(player.getUniqueId().toString())) {
                CookingTexts.sendWarn(player, "この大皿の設置者のみ回収できます。");
                return false;
            }
            if (!FeastLogic.canOwnerReclaim(
                    row.ownerUuid(), player.getUniqueId().toString(), row.servingsLeft(), row.maxServings())) {
                CookingTexts.sendWarn(player, "すでに取り分けられた大皿は回収できません。");
                return false;
            }
            // B-271 P2: rebuild the reclaimed dish item (dish meta + AI record
            // lookup) here, before the staged operation, so the synchronized
            // handoff never calls the database. A rebuild failure aborts before
            // the durable delete, so nothing is applied or granted.
            ItemStack dishStack;
            try {
                dishStack = reconstructDishItem(row);
            } catch (RuntimeException | LinkageError ex) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_META_RESOLVE_FAILED reclaim aborted ex="
                                + ex.getClass().getSimpleName());
                return false;
            }
            // B-271 (受付244d64ef): durable delete and item/visual handoff are separate
            // journal stages; a refused delete (DENIED) hands off nothing, a
            // one-sided outcome (UNKNOWN) is held — never re-granted automatically.
            // B-271 P2-3: the delete first durably snapshots the row plus the
            // already-rebuilt dishStack (serialized when possible); a snapshot
            // failure DENIES before the delete/handoff, so nothing is granted.
            FeastSnapshotProvider feastSnapshot = parentId -> buildFeastRecoverySnapshot(
                    parentId, KIND_FEAST_RECLAIM, feastId, player.getUniqueId().toString(),
                    "feast-item", row, null, true, dishStack, false);
            FeastStageOutcome outcome = executeStagedOperation(
                    database.operationJournal(),
                    KIND_FEAST_RECLAIM,
                    feastId,
                    player.getUniqueId().toString(),
                    "feast-item",
                    System.currentTimeMillis(),
                    () -> !isLifecycleBlocked(),
                    () -> database.deleteFeast(feastId),
                    () -> {
                        removeFeastVisualsAndMaps(row);
                        Map<Integer, ItemStack> overflow = player.getInventory().addItem(dishStack);
                        for (ItemStack extra : overflow.values()) {
                            player.getWorld().dropItemNaturally(player.getLocation(), extra);
                        }
                        player.playSound(player.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.7f, 1.15f);
                        CookingTexts.sendSuccess(player, "未食の「" + row.displayName() + "」を回収しました。");
                    },
                    feastSnapshot,
                    DEFAULT_FEAST_SNAPSHOT_STORE);
            if (outcome == FeastStageOutcome.DENIED) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_DELETE_NOT_APPLIED reclaim aborted");
                return false;
            }
            if (outcome == FeastStageOutcome.UNKNOWN) {
                heldFeastIds.add(feastId);
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_PARTIAL_UNKNOWN reclaim held");
                return false;
            }
            return true;
        } finally {
            inProgressFeasts.remove(feastId);
        }
    }

    public int clearAllFeasts() {
        if (isLifecycleBlocked()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED clearAll refused");
            return 0;
        }
        List<PlacedFeastRow> snapshot = new ArrayList<>(feastsById.values());
        int removed = 0;
        for (PlacedFeastRow row : snapshot) {
            if (isFeastHeld(row.id())) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_HELD clearAll skipped");
                continue;
            }
            // B-271 (受付244d64ef): per-feast staged delete+handoff. A refused delete
            // (DENIED) leaves visuals/maps untouched and is not counted; a one-sided
            // outcome (UNKNOWN) holds the feast without counting or retrying it.
            // B-271 P2-3: each row is snapshotted durably before its delete; a
            // snapshot failure DENIES that feast only (row/visuals untouched).
            FeastSnapshotProvider feastSnapshot = parentId -> buildFeastRecoverySnapshot(
                    parentId, KIND_FEAST_CLEAR, row.id(), "-", "feast-clear", row, null, true, null, true);
            FeastStageOutcome outcome = executeStagedOperation(
                    database.operationJournal(),
                    KIND_FEAST_CLEAR,
                    row.id(),
                    "-",
                    "feast-clear",
                    System.currentTimeMillis(),
                    () -> !isLifecycleBlocked(),
                    () -> database.deleteFeast(row.id()),
                    () -> removeFeastVisualsAndMaps(row),
                    feastSnapshot,
                    DEFAULT_FEAST_SNAPSHOT_STORE);
            if (outcome == FeastStageOutcome.CONFIRMED) {
                removed++;
            } else if (outcome == FeastStageOutcome.DENIED) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_DB_NOT_APPLIED clearAll skipped");
            } else {
                heldFeastIds.add(row.id());
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_PARTIAL_UNKNOWN clearAll held");
            }
        }
        if (isLifecycleBlocked()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED clearAll orphan cleanup skipped");
        } else if (!heldFeastIds.isEmpty()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_HELD clearAll orphan cleanup skipped");
        } else {
            cleanupOrphanEntitiesInLoadedWorlds();
        }
        return removed;
    }

    public void onEntitiesLoad(EntitiesLoadEvent event) {
        // B-271 (Dot監査 c2181385): while blocked, do not remove/generate/tag feast
        // entities and do not sync visuals into the world.
        if (isLifecycleBlocked()) {
            return;
        }
        Chunk chunk = event.getChunk();
        World world = chunk.getWorld();
        String worldName = world.getName();
        int cx = chunk.getX();
        int cz = chunk.getZ();

        for (Entity entity : event.getEntities()) {
            if (!isFeastEntity(entity)) {
                continue;
            }
            Optional<String> optId = resolveFeastId(entity);
            // B-271 P3: a held feast keeps its entities untouched — never removed
            // as an orphan/duplicate, even when its row is not currently loaded.
            if (optId.isPresent() && isFeastHeld(optId.get())) {
                continue;
            }
            if (optId.isEmpty() || !feastsById.containsKey(optId.get())) {
                entity.remove();
                continue;
            }
            FeastVisuals tracked = visualsById.get(optId.get());
            UUID uuid = entity.getUniqueId();
            if (tracked == null
                    || (!uuid.equals(tracked.itemDisplayUuid)
                            && !uuid.equals(tracked.textDisplayUuid)
                            && !uuid.equals(tracked.interactionUuid))) {
                entity.remove();
            }
        }

        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            if (isFeastHeld(row.id())) {
                continue;
            }
            if (worldName.equals(row.world()) && (row.x() >> 4) == cx && (row.z() >> 4) == cz) {
                syncLoadedFeast(world, row);
            }
        }
    }

    /**
     * §4.3 FEAST_HOSPITALITY: only a non-owner eating this plate for the first time
     * counts (+1 guest to the owner), notifying the owner of a newly achieved milestone.
     */
    private void recordFeastHospitality(PlacedFeastRow row, String eaterUuid, long nowMs) {
        if (row == null || eaterUuid == null || eaterUuid.equalsIgnoreCase(row.ownerUuid())) {
            return;
        }
        boolean firstOnThisPlate = row.eaters().stream().noneMatch(eaterUuid::equalsIgnoreCase);
        if (!firstOnThisPlate) {
            return;
        }
        UUID ownerUuid;
        try {
            ownerUuid = UUID.fromString(row.ownerUuid());
        } catch (RuntimeException ex) {
            return;
        }
        try {
            CookingDatabase.ProfileRow before = database.getOrCreateProfile(ownerUuid, nowMs);
            int aiDiscoveries = database.countAiDiscoveriesByPlayer(ownerUuid);
            java.util.Set<ChefJournalMilestone> beforeUnlocked = new HashSet<>(ChefJournalMilestone.newlyUnlocked(
                    before.claimedMilestones(),
                    aiDiscoveries,
                    before.threeStarCooks(),
                    before.feastGuestsServed(),
                    before.masteredStations().size()));
            CookingDatabase.ProfileRow after = database.incrementFeastGuestsServed(ownerUuid, nowMs);
            List<ChefJournalMilestone> newly = new ArrayList<>();
            for (ChefJournalMilestone milestone : ChefJournalMilestone.newlyUnlocked(
                    after.claimedMilestones(),
                    aiDiscoveries,
                    after.threeStarCooks(),
                    after.feastGuestsServed(),
                    after.masteredStations().size())) {
                if (milestone.axis() == ChefJournalMilestone.Axis.FEAST_HOSPITALITY
                        && !beforeUnlocked.contains(milestone)) {
                    newly.add(milestone);
                }
            }
            if (!newly.isEmpty()) {
                Player owner = plugin.getServer().getPlayer(ownerUuid);
                if (owner != null && owner.isOnline()) {
                    ChefJournalMilestone milestone = newly.get(0);
                    CookingTexts.sendHighlight(
                            owner,
                            "もてなし達成！シェフ手帳「" + milestone.title() + "」を解放しました。"
                                    + "「/cook rank」で特典を受け取れます！");
                    owner.playSound(owner.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.7f, 1.25f);
                }
            }
        } catch (SQLException | RuntimeException | LinkageError ex) {
            // Post-confirmation side record: swallow every failure with a fixed
            // log only (exception type name, never its message); the confirmed
            // eat itself is already durable and must never be broken by this.
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_HOSPITALITY_RECORD_FAILED ex=" + ex.getClass().getSimpleName());
        }
    }

    private void notifyAndExtendPriorEaters(PlacedFeastRow row, Player joiner, int bonusSeconds) {
        if (buffManager == null) {
            return; // headless-test instance: no buffs to extend
        }
        String joinerId = joiner.getUniqueId().toString();
        for (String prevIdStr : row.eaters()) {
            if (prevIdStr == null || prevIdStr.equalsIgnoreCase(joinerId)) {
                continue;
            }
            try {
                UUID prevUuid = UUID.fromString(prevIdStr);
                Player online = plugin.getServer().getPlayer(prevUuid);
                if (online != null && online.isOnline() && !online.isDead()) {
                    Optional<CookingBuffManager.ActiveCookingBuff> activeOpt = buffManager.getActiveBuff(prevUuid);
                    if (activeOpt.isPresent()
                            && row.dishId().equals(activeOpt.get().dishId())
                            && buffManager.extendActiveBuffs(online, bonusSeconds)) {
                        online.playSound(online.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.7f, 1.25f);
                        online.getWorld().spawnParticle(
                                Particle.HEART, online.getLocation().add(0.0, 1.3, 0.0), 5, 0.3, 0.2, 0.3, 0.02);
                        CookingTexts.sendHighlight(
                                online,
                                "乾杯！団らんボーナス +2分（" + joiner.getName() + " が「" + row.displayName() + "」を囲みました）");
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    private void tickAmbientEffects() {
        // B-271 (Dot監査 c2181385): while blocked, spawn no ambient particles. The
        // per-row re-check also stops the tick if the block begins mid-tick.
        if (isLifecycleBlocked()) {
            return;
        }
        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            if (isLifecycleBlocked()) {
                return;
            }
            if (isFeastHeld(row.id())) {
                continue;
            }
            World world = plugin.getServer().getWorld(row.world());
            if (world == null || !world.isChunkLoaded(row.x() >> 4, row.z() >> 4)) {
                continue;
            }
            Location fx = new Location(world, row.x() + 0.5, row.y() + 0.35, row.z() + 0.5);
            world.spawnParticle(Particle.CAMPFIRE_COSY_SMOKE, fx, 1, 0.14, 0.06, 0.14, 0.008);
            if (row.stars() >= 3) {
                world.spawnParticle(Particle.END_ROD, fx.clone().add(0.0, 0.12, 0.0), 1, 0.22, 0.12, 0.22, 0.004);
            }
        }
    }

    private void syncLoadedFeast(World world, PlacedFeastRow row) {
        ensureVisuals(world, row);
    }

    private void ensureVisuals(World world, PlacedFeastRow row) {
        FeastVisuals visuals = visualsById.computeIfAbsent(row.id(), ignored -> new FeastVisuals());
        String modelId = FeastLogic.resolveFeastModelId(
                row.dishId(), row.vesselKey(), row.servingsLeft(), row.maxServings());

        ItemDisplay itemDisplay = findEntity(visuals.itemDisplayUuid, ItemDisplay.class);
        if (itemDisplay == null || !itemDisplay.isValid()) {
            itemDisplay = spawnItemDisplay(world, row, modelId);
            visuals.itemDisplayUuid = itemDisplay.getUniqueId();
        } else {
            itemDisplay.setItemStack(displayItemFor(row, modelId));
        }

        TextDisplay textDisplay = findEntity(visuals.textDisplayUuid, TextDisplay.class);
        if (textDisplay == null || !textDisplay.isValid()) {
            textDisplay = spawnTextDisplay(world, row);
            visuals.textDisplayUuid = textDisplay.getUniqueId();
        } else {
            textDisplay.text(buildHologramComponent(row));
        }

        Interaction hitbox = findEntity(visuals.interactionUuid, Interaction.class);
        if (hitbox == null || !hitbox.isValid()) {
            hitbox = spawnInteraction(world, row);
            visuals.interactionUuid = hitbox.getUniqueId();
        }
    }

    private void syncVisuals(World world, PlacedFeastRow row) {
        FeastVisuals visuals = visualsById.get(row.id());
        if (visuals == null) {
            ensureVisuals(world, row);
            return;
        }
        String modelId = FeastLogic.resolveFeastModelId(
                row.dishId(), row.vesselKey(), row.servingsLeft(), row.maxServings());
        ItemDisplay itemDisplay = findEntity(visuals.itemDisplayUuid, ItemDisplay.class);
        if (itemDisplay != null && itemDisplay.isValid()) {
            itemDisplay.setItemStack(displayItemFor(row, modelId));
        } else {
            ensureVisuals(world, row);
        }
        TextDisplay textDisplay = findEntity(visuals.textDisplayUuid, TextDisplay.class);
        if (textDisplay != null && textDisplay.isValid()) {
            textDisplay.text(buildHologramComponent(row));
        } else {
            ensureVisuals(world, row);
        }
    }

    /**
     * B-240: feast display item carrying the persisted {@code visual_id} (and
     * {@code ai_combo_hash} for AI dishes) so the Companion renderer resolves the
     * same visual after restart.
     */
    private static ItemStack displayItemFor(PlacedFeastRow row, String modelId) {
        ItemStack item = CookingItems.createDisplayModelItem(modelId);
        if (row.visualId() != null && !row.visualId().isBlank()) {
            item = CookingItems.withVisualId(item, row.visualId());
        }
        if (row.aiComboHash() != null && !row.aiComboHash().isBlank()) {
            item = CookingItems.withAiComboHash(item, row.aiComboHash());
        }
        return item;
    }

    /**
     * B-240: clears the persisted/displayed {@code visual_id} on every placed feast
     * referencing {@code visualKey} (explicit id match, or the resolved {@code ai:<hash>}).
     * Display entities are refreshed in place. Returns the number of feasts cleared.
     */
    public int clearVisualIdOnPlacedFeasts(String visualKey) {
        if (isLifecycleBlocked()) {
            plugin.getLogger().log(Level.WARNING,
                    "b271-feast reason=FEAST_MAINTENANCE_BLOCKED clearVisualId refused");
            return 0;
        }
        String key = visualKey == null ? "" : visualKey.strip();
        if (key.isEmpty()) {
            return 0;
        }
        int cleared = 0;
        for (PlacedFeastRow row : new ArrayList<>(feastsById.values())) {
            String resolved = row.visualId() != null && !row.visualId().isBlank()
                    ? row.visualId()
                    : CookingItems.normalizeAiVisualKey(row.aiComboHash());
            if (!key.equals(resolved)) {
                continue;
            }
            if (isFeastHeld(row.id())) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_HELD clearVisualId skipped");
                continue;
            }
            PlacedFeastRow updated = new PlacedFeastRow(
                    row.id(), row.world(), row.x(), row.y(), row.z(), row.yaw(),
                    row.ownerUuid(), row.ownerName(), row.dishId(), row.displayName(),
                    row.stars(), row.servingsLeft(), row.maxServings(), row.vesselKey(),
                    row.fishCredit(), row.fishHabitat(), row.aiComboHash(), row.eaters(),
                    row.placedAtMs(), row.buffs(), row.satiety(), row.bizarre(),
                    row.aiComment(), "");
            // B-271 (受付244d64ef): durable visual-id clear and map/world handoff are
            // separate stages. DENIED keeps the map entry untouched; UNKNOWN holds.
            FeastStageOutcome outcome = executeStagedOperation(
                    database.operationJournal(),
                    KIND_FEAST_CLEAR_VISUAL,
                    row.id(),
                    "-",
                    "visual-clear",
                    System.currentTimeMillis(),
                    () -> !isLifecycleBlocked(),
                    () -> database.updatePlacedFeastVisualId(row.id(), ""),
                    () -> {
                        feastsById.put(row.id(), updated);
                        World world = plugin.getServer().getWorld(updated.world());
                        if (world != null && world.isChunkLoaded(updated.x() >> 4, updated.z() >> 4)) {
                            syncVisuals(world, updated);
                        }
                    });
            if (outcome == FeastStageOutcome.CONFIRMED) {
                cleared++;
            } else if (outcome == FeastStageOutcome.DENIED) {
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_VISUAL_ID_CLEAR_NOT_APPLIED");
            } else {
                heldFeastIds.add(row.id());
                plugin.getLogger().log(Level.WARNING,
                        "b271-feast reason=FEAST_PARTIAL_UNKNOWN clearVisualId held");
            }
        }
        return cleared;
    }

    private void spawnVisuals(World world, PlacedFeastRow row) {
        FeastVisuals visuals = new FeastVisuals();
        String modelId = FeastLogic.resolveFeastModelId(
                row.dishId(), row.vesselKey(), row.servingsLeft(), row.maxServings());
        visuals.itemDisplayUuid = spawnItemDisplay(world, row, modelId).getUniqueId();
        visuals.textDisplayUuid = spawnTextDisplay(world, row).getUniqueId();
        visuals.interactionUuid = spawnInteraction(world, row).getUniqueId();
        visualsById.put(row.id(), visuals);
    }

    private ItemDisplay spawnItemDisplay(World world, PlacedFeastRow row, String modelId) {
        // Model [0..16] bottom sits at y=0 while ItemDisplay origin is model center (8,8,8).
        Location loc = new Location(world, row.x() + 0.5, row.y() + 0.5, row.z() + 0.5, row.yaw(), 0.0f);
        return world.spawn(loc, ItemDisplay.class, display -> {
            display.setItemStack(displayItemFor(row, modelId));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setGravity(false);
            display.setShadowRadius(0f);
            display.setShadowStrength(0f);
            display.setViewRange(0.75f);
            tagEntity(display.getPersistentDataContainer(), row.id());
        });
    }

    private TextDisplay spawnTextDisplay(World world, PlacedFeastRow row) {
        Location loc = new Location(world, row.x() + 0.5, row.y() + 0.98, row.z() + 0.5);
        return world.spawn(loc, TextDisplay.class, display -> {
            display.text(buildHologramComponent(row));
            display.setBillboard(Display.Billboard.CENTER);
            display.setAlignment(TextDisplay.TextAlignment.CENTER);
            display.setShadowed(true);
            display.setSeeThrough(false);
            display.setDefaultBackground(false);
            display.setBackgroundColor(Color.fromARGB(130, 26, 26, 28));
            display.setLineWidth(200);
            display.setViewRange(0.45f);
            display.setPersistent(false);
            display.setInvulnerable(true);
            display.setGravity(false);
            display.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f(0f, 0f, 1f, 0f),
                    new Vector3f(0.75f, 0.75f, 0.75f),
                    new AxisAngle4f(0f, 0f, 1f, 0f)));
            tagEntity(display.getPersistentDataContainer(), row.id());
        });
    }

    private Interaction spawnInteraction(World world, PlacedFeastRow row) {
        Location loc = new Location(world, row.x() + 0.5, row.y(), row.z() + 0.5);
        return world.spawn(loc, Interaction.class, interaction -> {
            interaction.setInteractionWidth(0.95f);
            interaction.setInteractionHeight(0.65f);
            interaction.setResponsive(true);
            interaction.setPersistent(false);
            interaction.setInvulnerable(true);
            tagEntity(interaction.getPersistentDataContainer(), row.id());
        });
    }

    private static Component buildHologramComponent(PlacedFeastRow row) {
        NamedTextColor titleColor = row.stars() >= 3
                ? NamedTextColor.GOLD
                : (row.stars() == 2 ? NamedTextColor.YELLOW : NamedTextColor.WHITE);
        Component line1 = Component.text(
                        row.displayName() + " " + CookingTexts.starsSolid(row.stars()), titleColor)
                .decoration(TextDecoration.BOLD, row.stars() >= 3);

        String credit = (row.ownerName().isBlank() ? "名もなき料理人" : row.ownerName()) + " 作";
        if (!row.fishCredit().isBlank()) {
            credit += " / 釣獲: " + row.fishCredit();
        }
        Component line2 = Component.text(credit, NamedTextColor.GRAY);

        String servingsText = FeastLogic.formatServingsLabel(row.servingsLeft(), row.maxServings());
        boolean gatheringActive = FeastLogic.isDandanBonusActive(row.eaters());
        Component line3 = gatheringActive
                ? Component.text(servingsText + " [団らんボーナス中]", NamedTextColor.GREEN)
                : Component.text(servingsText + " (右クリックで取り分け)", NamedTextColor.AQUA);

        return line1.append(Component.newline()).append(line2).append(Component.newline()).append(line3);
    }

    private StoredDishMeta reconstructDishMeta(PlacedFeastRow row) {
        boolean hasPersisted = !row.buffs().isEmpty() || row.satiety() || row.bizarre();
        List<BuffSpec> buffs = !row.buffs().isEmpty()
                ? row.buffs()
                : (hasPersisted ? List.of() : resolveScaledBuffs(row));
        boolean bizarre = hasPersisted ? row.bizarre() : findAiRecord(row).map(AiRecipeRecord::bizarre).orElse(false);
        boolean satiety = !bizarre && (hasPersisted ? row.satiety() : resolveSatiety(row, buffs));
        String comment = !row.aiComment().isBlank()
                ? row.aiComment()
                : findAiRecord(row).map(AiRecipeRecord::comment).orElse("");
        return new StoredDishMeta(
                row.dishId(),
                row.displayName(),
                row.stars(),
                row.maxServings(),
                row.ownerUuid(),
                row.ownerName(),
                true,
                row.aiComboHash(),
                row.vesselKey(),
                comment,
                bizarre,
                row.fishCredit(),
                row.fishHabitat(),
                buffs,
                satiety);
    }

    private ItemStack reconstructDishItem(PlacedFeastRow row) {
        UUID chefUuid = null;
        try {
            if (!row.ownerUuid().isBlank()) {
                chefUuid = UUID.fromString(row.ownerUuid());
            }
        } catch (IllegalArgumentException ignored) {
        }
        StoredDishMeta meta = reconstructDishMeta(row);
        FishBonusLogic.FishEvaluation fishEval = new FishBonusLogic.FishEvaluation(
                0,
                false,
                0,
                List.of(),
                false,
                FishBonusLogic.isBigCatchCredit(row.fishCredit()),
                "LEGENDARY".equals(row.fishHabitat()),
                false,
                row.fishCredit(),
                row.fishHabitat(),
                false,
                "");
        Optional<DishDefinition> stdOpt = DishCatalog.byId(row.dishId());
        if (stdOpt.isPresent()) {
            ItemStack dish = CookingItems.createStandardDish(
                    stdOpt.get(),
                    row.stars(),
                    row.maxServings(),
                    chefUuid,
                    row.ownerName(),
                    fishEval,
                    meta.buffs(),
                    meta.satiety());
            return row.visualId() == null || row.visualId().isBlank()
                    ? dish : CookingItems.withVisualId(dish, row.visualId());
        }
        AiRecipeRecord record = findAiRecord(row).orElseGet(() -> new AiRecipeRecord(
                row.aiComboHash().isBlank() ? row.dishId() : row.aiComboHash(),
                DishStation.CAULDRON,
                List.of(),
                row.displayName(),
                meta.aiComment(),
                3,
                AiVesselType.fromId(row.vesselKey()),
                meta.bizarre(),
                meta.buffs(),
                row.ownerUuid(),
                row.ownerName(),
                1,
                row.placedAtMs(),
                !meta.aiComment().isBlank(),
                false));
        ItemStack dish = CookingItems.createAiDish(
                record, row.stars(), row.maxServings(), chefUuid, row.ownerName(), fishEval, meta.buffs(), meta.satiety());
        return row.visualId() == null || row.visualId().isBlank()
                ? dish : CookingItems.withVisualId(dish, row.visualId());
    }

    private List<BuffSpec> resolveScaledBuffs(PlacedFeastRow row) {
        double mult = row.stars() >= 3 ? 1.5 : (row.stars() == 2 ? 1.25 : 1.0);
        boolean ampUpgrade = row.stars() >= 2;
        List<BuffSpec> raw = new ArrayList<>();

        Optional<DishDefinition> stdOpt = DishCatalog.byId(row.dishId());
        if (stdOpt.isPresent()) {
            for (BuffSpec spec : stdOpt.get().buffs()) {
                if (spec.hasPotionEffect()) {
                    int nextAmp = ampUpgrade ? spec.amplifier() + 1 : spec.amplifier();
                    int nextDur = (int) Math.round(spec.durationSeconds() * mult);
                    CookingBuffCaps.clamp(new BuffSpec(spec.effectType(), nextAmp, nextDur, spec.satiety()))
                            .ifPresent(raw::add);
                }
            }
        } else {
            Optional<AiRecipeRecord> aiOpt = findAiRecord(row);
            if (aiOpt.isPresent()) {
                if (aiOpt.get().bizarre()) {
                    return aiOpt.get().buffs();
                }
                for (BuffSpec spec : aiOpt.get().buffs()) {
                    if (spec.hasPotionEffect()) {
                        int nextAmp = ampUpgrade ? spec.amplifier() + 1 : spec.amplifier();
                        int nextDur = (int) Math.round(spec.durationSeconds() * mult);
                        CookingBuffCaps.clamp(new BuffSpec(spec.effectType(), nextAmp, nextDur, spec.satiety()))
                                .ifPresent(raw::add);
                    }
                }
            }
        }

        if ("NETHER_LAVA".equals(row.fishHabitat())) {
            int dur = (int) Math.round(240 * mult);
            CookingBuffCaps.clamp(BuffSpec.potion("FIRE_RESISTANCE", 0, dur)).ifPresent(raw::add);
        } else if ("END".equals(row.fishHabitat())) {
            int dur = (int) Math.round(240 * mult);
            CookingBuffCaps.clamp(BuffSpec.potion("NIGHT_VISION", 0, dur)).ifPresent(raw::add);
            CookingBuffCaps.clamp(BuffSpec.potion("SLOW_FALLING", 0, dur)).ifPresent(raw::add);
        }
        if (raw.isEmpty()) {
            CookingBuffCaps.clamp(BuffSpec.withSatiety("SPEED", 0, (int) Math.round(240 * mult)))
                    .ifPresent(raw::add);
        }
        return CookingBuffCaps.clampAll(raw);
    }

    private boolean resolveSatiety(PlacedFeastRow row, List<BuffSpec> resolvedBuffs) {
        Optional<DishDefinition> stdOpt = DishCatalog.byId(row.dishId());
        if (stdOpt.isPresent() && stdOpt.get().satiety()) {
            return true;
        }
        Optional<AiRecipeRecord> aiOpt = findAiRecord(row);
        if (aiOpt.isPresent()) {
            if (aiOpt.get().bizarre()) {
                return false;
            }
            if (aiOpt.get().buffs().stream().anyMatch(BuffSpec::satiety)) {
                return true;
            }
        }
        return resolvedBuffs.stream().anyMatch(BuffSpec::satiety);
    }

    private Optional<AiRecipeRecord> findAiRecord(PlacedFeastRow row) {
        String hash = !row.aiComboHash().isBlank() ? row.aiComboHash() : row.dishId();
        if (hash == null || !hash.startsWith("ai:")) {
            return Optional.empty();
        }
        try {
            return database.findAiRecipe(hash);
        } catch (SQLException ex) {
            return Optional.empty();
        }
    }

    private void removeFeastVisualsAndMaps(PlacedFeastRow row) {
        feastsById.remove(row.id());
        idByPos.remove(new BlockPosKey(row.world(), row.x(), row.y(), row.z()));
        FeastVisuals visuals = visualsById.remove(row.id());
        if (visuals != null) {
            removeEntityByUuid(visuals.itemDisplayUuid);
            removeEntityByUuid(visuals.textDisplayUuid);
            removeEntityByUuid(visuals.interactionUuid);
        }
    }

    private int countOwnedFeasts(UUID ownerUuid) {
        try {
            return database.countFeastsByOwner(ownerUuid);
        } catch (SQLException ex) {
            String key = ownerUuid.toString();
            int count = 0;
            for (PlacedFeastRow row : feastsById.values()) {
                if (key.equalsIgnoreCase(row.ownerUuid())) {
                    count++;
                }
            }
            return count;
        }
    }

    private void cleanupOrphanEntitiesInLoadedWorlds() {
        for (World world : plugin.getServer().getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class, Interaction.class)) {
                if (isFeastEntity(entity)) {
                    entity.remove();
                }
            }
        }
    }

    private static void tagEntity(PersistentDataContainer pdc, String feastId) {
        pdc.set(CookingKeys.ENTITY_KIND, PersistentDataType.STRING, ENTITY_KIND_FEAST);
        pdc.set(CookingKeys.ENTITY_REF_ID, PersistentDataType.STRING, feastId);
    }

    private static boolean isFeastEntity(Entity entity) {
        if (entity == null) {
            return false;
        }
        String kind = entity.getPersistentDataContainer().get(CookingKeys.ENTITY_KIND, PersistentDataType.STRING);
        return ENTITY_KIND_FEAST.equals(kind);
    }

    private <T extends Entity> T findEntity(UUID uuid, Class<T> type) {
        if (uuid == null) {
            return null;
        }
        Entity entity = plugin.getServer().getEntity(uuid);
        return type.isInstance(entity) ? type.cast(entity) : null;
    }

    private void removeEntityByUuid(UUID uuid) {
        if (uuid == null) {
            return;
        }
        Entity entity = plugin.getServer().getEntity(uuid);
        if (entity != null) {
            entity.remove();
        }
    }

    private static float normalizeYaw(float rawYaw) {
        float yaw = rawYaw % 360.0f;
        if (yaw < 0.0f) {
            yaw += 360.0f;
        }
        return yaw;
    }

    public static boolean isDisallowedSupportBlock(Material type) {
        return type == Material.WATER_CAULDRON
                || type == Material.CAULDRON
                || type == Material.CAMPFIRE
                || type == Material.SOUL_CAMPFIRE;
    }
}
