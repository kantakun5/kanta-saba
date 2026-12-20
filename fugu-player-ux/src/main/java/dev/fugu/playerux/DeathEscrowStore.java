package dev.fugu.playerux;

import dev.fugu.api.map.DeathLifecycleSpi;
import java.io.File;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Durable death escrow store (YAML, atomic snapshot writes + expiry purge). */
public final class DeathEscrowStore {
    private record EscrowRow(
            UUID escrowId,
            UUID playerId,
            String worldName,
            double x,
            double y,
            double z,
            long createdAtMs,
            long expiresAtMs,
            String statusName,
            List<String> itemBytes) {}

    private static final Set<String> KNOWN_ROW_KEYS =
            Set.of(
                    "player",
                    "world",
                    "x",
                    "y",
                    "z",
                    "created",
                    "expires",
                    "status",
                    "items-bytes",
                    "items");

    private final JavaPlugin plugin;
    private final Path storePath;
    private final long ttlMs;
    private final Logger logger;
    private final Consumer<Runnable> asyncRunner;
    private final Object writeLock = new Object();
    private final AtomicLong saveSeq = new AtomicLong(0L);
    private final long[] lastWrittenSeq = {0L};
    private final ConcurrentHashMap<UUID, DeathEscrow> openByPlayer = new ConcurrentHashMap<>();
    /**
     * B-271 §8.5 revised: quarantined PREPARED rows by player, held <b>in memory only</b>. The
     * PREPARED intent itself is durable solely as a journal {@code PROCESSING} row (reason
     * {@code PREPARED}); {@code death-escrow.yml} keeps its OPEN/CLOSED-only format and never
     * gains a PREPARED row. PREPARED rows are never exposed through {@link #openFor} and can
     * never be paid, collected, dropped or expired; only publication to OPEN (after both-ledger
     * and death-side confirmation, OPEN save + read-back, parent CONFIRMED) moves a row into
     * {@link #openByPlayer}. An OPEN yml row left on one side by an interrupted create is also
     * demoted here at load until its op confirms.
     */
    private final ConcurrentHashMap<UUID, DeathEscrow> preparedByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, DeathEscrow> byId = new ConcurrentHashMap<>();
    private static final double MAX_ABS_XZ = 30_000_000.0;
    private static final double MAX_ABS_Y = 4_096.0;

    private volatile boolean loadBlocked;
    private volatile String loadIssue;
    /**
     * B-271 §8.5 write hold: set when an operation ended UNKNOWN (save failure, generation
     * change, mid-operation exception, leftover non-terminal op at load). While held, every
     * ledger-protecting mutator and save is refused; reads stay available. Never auto-cleared in
     * this instance.
     */
    private volatile boolean writeHeld;
    private volatile String heldReason;
    /** Bumped when the blocked state flips; saves carry the generation they snapshot under. */
    private final AtomicLong stateGeneration = new AtomicLong(0L);
    /** SHA-256/size of the exact source bytes read at load, for verified preservation copies. */
    private volatile String sourceSha256;
    private volatile long sourceSize = -1L;
    private final DeathEscrowOperationJournal operationJournal;
    /** Test seam for the atomic mover used by snapshot writes (production default otherwise). */
    private volatile AtomicMover atomicMoverForTest;
    /**
     * Test seam for world resolution (production: Bukkit world registry). A non-null seam is
     * authoritative — including returning null for an unknown world — so headless tests can
     * exercise both the resolvable and the unknown-world drop guards.
     */
    volatile Function<String, World> worldResolverForTest;

    public DeathEscrowStore(JavaPlugin plugin) {
        this(
                new File(plugin.getDataFolder(), "death-escrow.yml").toPath(),
                Math.max(
                        60_000L,
                        plugin.getConfig().getLong("deathkeep-ttl-ms", 48L * 60L * 60L * 1000L)),
                plugin.getLogger(),
                task -> PluginTasks.runAsync(plugin, task),
                plugin);
    }

    DeathEscrowStore(Path storeFile, long ttlMs, Logger logger, Consumer<Runnable> asyncRunner) {
        this(storeFile, ttlMs, logger, asyncRunner, null);
    }

    private DeathEscrowStore(
            Path storePath,
            long ttlMs,
            Logger logger,
            Consumer<Runnable> asyncRunner,
            JavaPlugin plugin) {
        this.plugin = plugin;
        this.storePath = storePath;
        this.ttlMs = ttlMs;
        this.logger =
                logger != null ? logger : Logger.getLogger(DeathEscrowStore.class.getName());
        this.asyncRunner = asyncRunner != null ? asyncRunner : Runnable::run;
        // B-271 §8.5 revised load order: the operation journal is read FIRST (its constructor
        // loads and normalizes leftovers to UNKNOWN) and its hold/quarantine information is
        // applied inside load() before any OPEN candidate is published.
        this.operationJournal =
                new DeathEscrowOperationJournal(
                        storePath.resolveSibling("death-escrow-ops.tsv"), this.logger);
        load();
    }

    /**
     * True when this ledger refuses new writes: incomplete initial load, ops-journal degradation,
     * or a write hold from an UNKNOWN operation. Reads (open escrow display) stay available.
     */
    public boolean isWriteBlocked() {
        return loadBlocked
                || writeHeld
                || (operationJournal != null && operationJournal.isDegraded());
    }

    /** Bag-ledger style alias: this ledger accepts confirmed writes right now. */
    public boolean isLedgerWritable() {
        return !isWriteBlocked();
    }

    public boolean isOpsDegraded() {
        return operationJournal != null && operationJournal.isDegraded();
    }

    public boolean isWriteHeld() {
        return writeHeld;
    }

    /** Current ledger generation; operations are bound to the generation at their ACCEPTED row. */
    public long generation() {
        return stateGeneration.get();
    }

    DeathEscrowOperationJournal operationJournal() {
        return operationJournal;
    }

    /** Test seam: replaces the atomic mover for snapshot writes (null restores production). */
    void setAtomicMoverForTest(AtomicMover mover) {
        this.atomicMoverForTest = mover;
    }

    /** Test seam: simulates a generation change (blocked/held flip) mid-operation. */
    void advanceGenerationForTest() {
        stateGeneration.incrementAndGet();
    }

    private AtomicMover atomicMover() {
        AtomicMover mover = atomicMoverForTest;
        return mover != null ? mover : PRODUCTION_MOVER;
    }

    private void holdStore(String reasonCode) {
        boolean wasHeld = writeHeld;
        writeHeld = true;
        heldReason = reasonCode;
        if (!wasHeld) {
            stateGeneration.incrementAndGet();
        }
    }

    /**
     * Begins an operation: preflight (ledger writable) then a fsynced ACCEPTED journal row bound
     * to the current generation. Returns the op id, or {@code null} when refused — in that case
     * no external side effect may be started for this operation.
     */
    public UUID beginOperation(
            String kind, UUID escrowId, String chargeKey, String refundKey, String detailHash) {
        if (refuseBlocked("beginOperation")) {
            return null;
        }
        UUID opId =
                operationJournal.begin(
                        kind, stateGeneration.get(), escrowId, chargeKey, refundKey, detailHash);
        if (opId == null) {
            holdStore("OP_BEGIN_FAILED");
            return null;
        }
        return opId;
    }

    /** ACCEPTED → PROCESSING (fsynced). Must succeed before any external side effect starts. */
    public boolean markOperationProcessing(UUID opId) {
        return markOperationProcessing(opId, null);
    }

    /**
     * {@link #markOperationProcessing(UUID)} with a durable transition reason. Death-time
     * creation passes {@code PREPARED}: that journal row is the PREPARED intent (§8.5 revised —
     * PREPARED lives in the operation journal only, never in {@code death-escrow.yml}).
     */
    public boolean markOperationProcessing(UUID opId, String reasonCode) {
        if (opId == null || operationJournal.stateOf(opId) != DeathEscrowOperationJournal.State.ACCEPTED) {
            return false;
        }
        if (!operationGenerationUnchanged(opId)) {
            return false;
        }
        return operationJournal.toProcessing(opId, reasonCode);
    }

    // ---------- DEATH_CREATE recovery evidence (Dot audit follow-up) ----------

    /**
     * Minimal reconciliation metadata journaled with the recovery payload so an interrupt before
     * OPEN publication can still be attributed (player / world / coordinates) without the yml row.
     */
    public record DeathRecoveryMeta(UUID playerId, String worldName, double x, double y, double z) {}

    /**
     * Encodes minimal recovery metadata as a single Base64 token (newline-joined player / world /
     * coordinates, Base64-wrapped so no field can break the TSV line). Returns {@code null} when
     * player or world is absent — the item payload alone is still attached in that case.
     */
    static String encodeRecoveryMeta(
            UUID playerId, String worldName, double x, double y, double z) {
        if (playerId == null || worldName == null || worldName.isBlank()) {
            return null;
        }
        String raw =
                playerId
                        + "\n"
                        + worldName
                        + "\n"
                        + Double.toString(x)
                        + "\n"
                        + Double.toString(y)
                        + "\n"
                        + Double.toString(z);
        return Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** Decodes a recovery metadata token; empty when absent or malformed (generic failures only). */
    static Optional<DeathRecoveryMeta> decodeRecoveryMeta(String token) {
        if (token == null || token.isEmpty() || "-".equals(token)) {
            return Optional.empty();
        }
        try {
            String raw =
                    new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8);
            String[] parts = raw.split("\n", -1);
            if (parts.length != 5) {
                return Optional.empty();
            }
            UUID playerId = UUID.fromString(parts[0].trim());
            double x = Double.parseDouble(parts[2].trim());
            double y = Double.parseDouble(parts[3].trim());
            double z = Double.parseDouble(parts[4].trim());
            if (parts[1].isBlank()
                    || !Double.isFinite(x)
                    || !Double.isFinite(y)
                    || !Double.isFinite(z)) {
                return Optional.empty();
            }
            return Optional.of(new DeathRecoveryMeta(playerId, parts[1], x, y, z));
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    /**
     * Generic recovery-payload encoder behind {@link #encodeRecoveryPayload}: {@code
     * v1.<count>(.<entry>)*} where an entry is {@code -} for a null/empty slot (slot order and
     * empty slots are preserved) or Base64 of the injected per-stack bytes. The injected encoder
     * is the headless test seam — production passes {@code ItemStack.serializeAsBytes}.
     */
    static <T> String encodeRecoveryItems(
            List<T> items, Predicate<? super T> isEmpty, Function<? super T, byte[]> encoder) {
        java.util.Objects.requireNonNull(encoder, "encoder");
        List<T> slots = items == null ? List.of() : items;
        StringBuilder payload = new StringBuilder("v1.").append(slots.size());
        for (T slot : slots) {
            payload.append('.');
            if (slot == null || (isEmpty != null && isEmpty.test(slot))) {
                payload.append('-');
                continue;
            }
            byte[] bytes = encoder.apply(slot);
            if (bytes == null || bytes.length == 0) {
                throw new IllegalArgumentException("empty encoded recovery item");
            }
            payload.append(Base64.getEncoder().encodeToString(bytes));
        }
        return payload.toString();
    }

    /**
     * Generic recovery-payload decoder: empty slots decode to {@code null} (the escrow slot
     * representation); every other entry is Base64-decoded and passed to the injected decoder.
     * Malformed payloads throw {@link IllegalArgumentException} with a generic message (never the
     * raw payload).
     */
    static <T> List<T> decodeRecoveryItems(
            String payload, Function<byte[], T> decoder) {
        java.util.Objects.requireNonNull(decoder, "decoder");
        if (!DeathEscrowOperationJournal.isValidRecoveryPayload(payload)) {
            throw new IllegalArgumentException("malformed recovery payload");
        }
        String[] parts = payload.split("\\.", -1);
        int count = Integer.parseInt(parts[1]);
        List<T> slots = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String entry = parts[2 + i];
            if ("-".equals(entry)) {
                slots.add(null);
                continue;
            }
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(entry);
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("malformed recovery payload");
            }
            slots.add(decoder.apply(bytes));
        }
        return slots;
    }

    /** Production encoder: Base64 of {@code ItemStack.serializeAsBytes} per non-empty slot. */
    static String encodeRecoveryPayload(List<ItemStack> items) {
        return encodeRecoveryItems(items, DeathKeepPricing::isEmpty, ItemStack::serializeAsBytes);
    }

    /** Production decoder: strict {@code ItemStack.deserializeBytes} per non-empty slot. */
    static List<ItemStack> decodeRecoveryPayload(String payload) {
        return decodeRecoveryItems(payload, DeathEscrowStore::deserializeRecoveryStack);
    }

    private static ItemStack deserializeRecoveryStack(byte[] bytes) {
        ItemStack stack;
        try {
            stack = ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException ex) {
            // Generic message only: decoder exceptions can echo the raw entry.
            throw new IllegalArgumentException("undecodable recovery item");
        }
        if (DeathKeepPricing.isEmpty(stack)) {
            throw new IllegalArgumentException("undecodable recovery item");
        }
        return stack;
    }

    /**
     * Encodes {@code items} and durably attaches the recovery payload to {@code opId} (journal
     * force + read-back inside the append, same boundary as PROCESSING). Must succeed before any
     * destructive death-side effect (vanishing-bag resolution, registration, bag lock, drop
     * removal, OPEN publication) for a DEATH_CREATE op. Encoding failure (e.g. a stack that
     * cannot be serialized) is logged by exception type only and reported as {@code false} —
     * the caller then holds the op UNKNOWN with drops untouched.
     *
     * <p>Dot follow-up: the hash of {@code items} is verified against the op-start
     * {@code detailHash} before anything is journaled — an attach whose items differ from the
     * op's recorded items is refused with the payload unchanged, so a mismatched recovery
     * payload can never be attached under this op in the first place.
     *
     * <p>This overload carries no reconciliation metadata; publication requires metadata (see
     * {@link #publishPreparedAsOpen}), so callers that must publish use the metadata overload.
     */
    public boolean attachDeathCreateRecovery(UUID opId, List<ItemStack> items) {
        return attachDeathCreateRecovery(opId, items, null, null, 0.0d, 0.0d, 0.0d);
    }

    /**
     * {@link #attachDeathCreateRecovery(UUID, List)} plus minimal reconciliation metadata
     * (player / world / coordinates) journaled alongside the payload. Production callers always
     * pass that metadata; absent player/world attaches the item payload without metadata, which
     * {@link #publishPreparedAsOpen} then refuses (missing metadata is a publication mismatch).
     */
    public boolean attachDeathCreateRecovery(
            UUID opId, List<ItemStack> items, UUID playerId, String worldName,
            double x, double y, double z) {
        if (opId == null || operationJournal == null) {
            return false;
        }
        DeathEscrowOperationJournal.OpRecord rec = operationJournal.recordOf(opId);
        if (rec == null || rec.detailHash() == null || rec.detailHash().isEmpty()) {
            return false;
        }
        String payload;
        String itemsHash;
        try {
            itemsHash = hashEscrowItems(items);
            payload = encodeRecoveryPayload(items);
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Death escrow recovery encoding failed (" + ex.getClass().getSimpleName() + ")");
            return false;
        }
        // Dot follow-up: refuse before journaling when the attach items differ from the items
        // hashed at op start (detailHash). No RECOV line is appended and any existing payload
        // is unchanged; the caller holds the op UNKNOWN with drops untouched.
        if (!rec.detailHash().equals(itemsHash)) {
            return false;
        }
        return attachRecoveryEvidence(opId, payload, encodeRecoveryMeta(playerId, worldName, x, y, z));
    }

    /**
     * Attaches an already-encoded recovery payload (production entry is {@link
     * #attachDeathCreateRecovery}; tests attach generic-seam payloads here). Refuses when the
     * generation moved, the ledger is blocked, or the journal refuses (wrong owner/kind/state,
     * duplicate payload, fsync/read-back failure); a journal degradation also holds the store.
     *
     * <p>These hash-unchecked forms are the legacy generic seam: the publication gate
     * ({@link #publishPreparedAsOpen}) re-verifies the op detail hash, the decoded payload and
     * the metadata against the target escrow, so evidence attached here still cannot publish
     * under a mismatched op/escrow. Callers that can supply the items hash should prefer {@link
     * #attachRecoveryEvidenceWithItemsHash} / {@link #attachRecoveryEvidenceWithItems}, which
     * already refuse a mismatched attach.
     */
    boolean attachRecoveryEvidence(UUID opId, String payload) {
        return attachRecoveryEvidence(opId, payload, null);
    }

    /** {@link #attachRecoveryEvidence(UUID, String)} with an optional metadata token. */
    boolean attachRecoveryEvidence(UUID opId, String payload, String metaToken) {
        if (opId == null || payload == null || !operationGenerationUnchanged(opId)) {
            return false;
        }
        boolean attached = operationJournal.attachRecoveryPayload(opId, payload, metaToken);
        if (!attached && operationJournal.isDegraded()) {
            holdStore("RECOVERY_ATTACH_FAILED");
        }
        return attached;
    }

    /**
     * Generic-seam attach with an explicit items hash: refuses (payload unchanged, nothing
     * journaled) unless {@code itemsHash} equals the op-start {@code detailHash} recorded for
     * {@code opId}. The hash is explicit (not derived from the payload here) so headless tests
     * can supply the hash of their generic slots; publication still re-verifies the decoded
     * payload itself, so an explicit hash alone never publishes mismatched items.
     */
    boolean attachRecoveryEvidenceWithItemsHash(
            UUID opId, String payload, String metaToken, String itemsHash) {
        if (opId == null
                || payload == null
                || itemsHash == null
                || itemsHash.isEmpty()
                || operationJournal == null) {
            return false;
        }
        DeathEscrowOperationJournal.OpRecord rec = operationJournal.recordOf(opId);
        if (rec == null || !itemsHash.equals(rec.detailHash())) {
            return false;
        }
        return attachRecoveryEvidence(opId, payload, metaToken);
    }

    /**
     * Generic-seam attach deriving the items hash from {@code items} via {@link
     * #hashRecoveryItems} (the injected encoder/empty predicate are the same seam functions used
     * to build {@code payload}); same refusal rule as {@link #attachRecoveryEvidenceWithItemsHash}.
     */
    <T> boolean attachRecoveryEvidenceWithItems(
            UUID opId,
            String payload,
            String metaToken,
            List<T> items,
            Predicate<? super T> isEmpty,
            Function<? super T, byte[]> encoder) {
        if (opId == null || payload == null || items == null || encoder == null) {
            return false;
        }
        String itemsHash;
        try {
            itemsHash = hashRecoveryItems(items, isEmpty, encoder);
        } catch (RuntimeException ex) {
            return false;
        }
        return attachRecoveryEvidenceWithItemsHash(opId, payload, metaToken, itemsHash);
    }

    /**
     * Read-only recovery evidence for manual reconciliation of an interrupted DEATH_CREATE:
     * the durably journaled escrow-target stacks in slot order (empty slots as {@code null}), or
     * empty when no payload was attached or it cannot be decoded. Never auto-applied — no
     * OPEN publication, grant, drop or notification happens here — and the raw payload is never
     * logged or shown.
     */
    public Optional<List<ItemStack>> recoveryEvidence(UUID opId) {
        return recoveryEvidenceWith(opId, DeathEscrowStore::deserializeRecoveryStack);
    }

    /** {@link #recoveryEvidence(UUID)} by escrow id (for a published-but-unconfirmed OPEN row). */
    public Optional<List<ItemStack>> recoveryEvidenceForEscrow(UUID escrowId) {
        return recoveryEvidenceForEscrowWith(escrowId, DeathEscrowStore::deserializeRecoveryStack);
    }

    /** Minimal metadata journaled with the recovery evidence for {@code opId}, if any. */
    public Optional<DeathRecoveryMeta> recoveryMetadata(UUID opId) {
        if (opId == null || operationJournal == null) {
            return Optional.empty();
        }
        return decodeRecoveryMeta(operationJournal.recoveryMetaOf(opId));
    }

    /** {@link #recoveryMetadata(UUID)} by escrow id (payload-carrying DEATH_CREATE op). */
    public Optional<DeathRecoveryMeta> recoveryMetadataForEscrow(UUID escrowId) {
        if (escrowId == null || operationJournal == null) {
            return Optional.empty();
        }
        return decodeRecoveryMeta(operationJournal.recoveryMetaForEscrow(escrowId));
    }

    /** Test-seam variant of {@link #recoveryEvidence(UUID)} with an injected stack decoder. */
    <T> Optional<List<T>> recoveryEvidenceWith(UUID opId, Function<byte[], T> decoder) {
        if (opId == null || decoder == null || operationJournal == null) {
            return Optional.empty();
        }
        return decodeRecoveryQuietly(operationJournal.recoveryPayloadOf(opId), decoder);
    }

    /** Test-seam variant of {@link #recoveryEvidenceForEscrow(UUID)} with an injected decoder. */
    <T> Optional<List<T>> recoveryEvidenceForEscrowWith(
            UUID escrowId, Function<byte[], T> decoder) {
        if (escrowId == null || decoder == null || operationJournal == null) {
            return Optional.empty();
        }
        return decodeRecoveryQuietly(operationJournal.recoveryPayloadForEscrow(escrowId), decoder);
    }

    private static <T> Optional<List<T>> decodeRecoveryQuietly(
            String payload, Function<byte[], T> decoder) {
        if (payload == null || payload.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(
                    Collections.unmodifiableList(new ArrayList<>(decodeRecoveryItems(payload, decoder))));
        } catch (RuntimeException ex) {
            // Absent/undecodable evidence reads as empty; the raw payload is never logged.
            return Optional.empty();
        }
    }

    /**
     * B-271 §8.5 revised isolation predicate: true when a DEATH_CREATE op for this escrow exists
     * but never reached durable CONFIRMED. Such an escrow — memory PREPARED, a just-published
     * OPEN whose parent confirm failed, or an OPEN yml row saved on one side before an interrupt
     * — stays out of {@link #openFor}, payment, collection, drop and expiry until the same op's
     * both-ledger protection, death-side ownership transfer and durable CONFIRMED all match.
     * Journal-level only: rows with no DEATH_CREATE record return false here; whether such a row
     * may publish at all is the §8.1 startup gate in {@link #load()} (provenance-unknown legacy
     * ledgers without journal corroboration are quarantined, never auto-normalized).
     */
    public boolean hasUnconfirmedCreate(DeathEscrow escrow) {
        return escrow != null && hasUnconfirmedCreate(escrow.escrowId());
    }

    /** {@link #hasUnconfirmedCreate(DeathEscrow)} by escrow id. */
    public boolean hasUnconfirmedCreate(UUID escrowId) {
        return operationJournal != null
                && operationJournal.hasUnconfirmedCreateForEscrow(escrowId);
    }

    public DeathEscrowOperationJournal.State operationState(UUID opId) {
        return operationJournal == null ? null : operationJournal.stateOf(opId);
    }

    /**
     * True when the operation still belongs to the current generation and the ledger is writable.
     * Used at every revalidation boundary (before side effects, on async callbacks, at confirm).
     */
    public boolean operationGenerationUnchanged(UUID opId) {
        if (opId == null) {
            return false;
        }
        DeathEscrowOperationJournal.OpRecord rec = operationJournal.recordOf(opId);
        return rec != null
                && rec.generation() == stateGeneration.get()
                && !loadBlocked
                && !operationJournal.isDegraded()
                && !writeHeld;
    }

    /** PROCESSING → CONFIRMED (fsynced). Only valid for the current generation while writable. */
    public boolean confirmOperation(UUID opId) {
        if (!operationGenerationUnchanged(opId)) {
            return false;
        }
        return operationJournal.toConfirmed(opId);
    }

    /**
     * {@link #confirmOperation(UUID)} carrying durable stage evidence in the transition reason
     * (e.g. delivered effective/expected counts, P2-4) so the evidence survives restart.
     */
    public boolean confirmOperation(UUID opId, String reasonCode) {
        if (!operationGenerationUnchanged(opId)) {
            return false;
        }
        return operationJournal.toConfirmed(opId, reasonCode);
    }

    /** ACCEPTED/PROCESSING → DENIED (fsynced): no external side effect was confirmed. */
    public boolean denyOperation(UUID opId, String reasonCode) {
        if (opId == null) {
            return false;
        }
        boolean denied = operationJournal.toDenied(opId, reasonCode);
        if (!denied && operationJournal.isDegraded()) {
            holdStore("OP_DENY_FAILED");
        }
        return denied;
    }

    /**
     * ACCEPTED/PROCESSING → UNKNOWN (fsynced) and holds the store. Always sets the write hold,
     * even when the UNKNOWN row itself cannot be persisted (journal then degraded); the operation
     * is never auto re-executed and no success may be reported for it.
     */
    public boolean unknownOperation(UUID opId, String reasonCode) {
        boolean recorded = opId != null && operationJournal.toUnknown(opId, reasonCode);
        holdStore(reasonCode == null ? "UNKNOWN" : reasonCode);
        return recorded;
    }

    /**
     * Begins a stage child operation (charge/compensation) under an existing parent (§8.1):
     * fsynced {@code ACCEPTED} bound to the parent id, the current generation and the stage's own
     * fixed key. The child must reach durable {@code PROCESSING} before its single external send.
     * Returns {@code null} when refused — no external side effect may start for that stage.
     */
    public UUID beginChildOperation(
            UUID parentOpId, String kind, UUID escrowId, String chargeKey, String refundKey,
            String detailHash) {
        if (parentOpId == null || operationJournal.recordOf(parentOpId) == null) {
            return null;
        }
        if (refuseBlocked("beginChildOperation")) {
            return null;
        }
        UUID childId =
                operationJournal.beginChild(
                        parentOpId, kind, stateGeneration.get(), escrowId, chargeKey, refundKey,
                        detailHash);
        if (childId == null) {
            holdStore("OP_BEGIN_FAILED");
            return null;
        }
        return childId;
    }

    /** Stage children recorded under {@code parentOpId} (charge/compensation evidence). */
    public List<DeathEscrowOperationJournal.OpRecord> childOperationsOf(UUID parentOpId) {
        return operationJournal == null ? List.of() : operationJournal.childrenOf(parentOpId);
    }

    /**
     * Records an already-evidenced stage effect as {@code CONFIRMED} (economy charge callback /
     * refund future result) without starting any new side effect. Unlike {@link #confirmOperation}
     * this does not require the operation's generation to still be current — it journals a truth
     * that already happened (e.g. the charge whose parent generation later moved and is now being
     * compensated). Requires the journal healthy and the child still {@code PROCESSING}.
     */
    public boolean recordStageEffectConfirmed(UUID opId) {
        if (opId == null || operationJournal.isDegraded()) {
            return false;
        }
        if (operationJournal.stateOf(opId) != DeathEscrowOperationJournal.State.PROCESSING) {
            return false;
        }
        boolean recorded = operationJournal.toConfirmed(opId);
        if (!recorded && operationJournal.isDegraded()) {
            holdStore("OP_STAGE_CONFIRM_FAILED");
        }
        return recorded;
    }

    /**
     * Records a parent op {@code COMPENSATED} after its separate compensation child reached
     * {@code CONFIRMED} (§8.1). The parent's original effect record is preserved; this never
     * rewrites it to {@code CONFIRMED}.
     */
    public boolean markOperationCompensated(UUID parentOpId) {
        if (parentOpId == null) {
            return false;
        }
        // P3: never record COMPENSATED without a separate CONFIRMED compensation child under
        // this parent (the journal re-checks independently before appending).
        boolean compensationConfirmed =
                childOperationsOf(parentOpId).stream()
                        .anyMatch(
                                child ->
                                        "PAY_COMPENSATION".equals(child.kind())
                                                && child.state()
                                                        == DeathEscrowOperationJournal.State.CONFIRMED);
        if (!compensationConfirmed) {
            return false;
        }
        boolean recorded = operationJournal.toCompensated(parentOpId);
        if (!recorded && operationJournal.isDegraded()) {
            holdStore("OP_COMPENSATED_FAILED");
        }
        return recorded;
    }

    /**
     * Durable per-bag failure evidence for a journal UNKNOWN reason (P2-3): the aggregate result
     * plus run-length-encoded per-bag stage initials (C/N/U/S/X) in call order, e.g.
     * {@code BAG_LOCK_UNKNOWN_C1U1}. The encoding rides the transition reason (max 64 chars; an
     * over-long run-length form falls back to per-type totals) so which bags confirmed and which
     * stayed UNKNOWN remains traceable after restart. No bag ids or item data are included.
     */
    static String bagLinkFailureReason(String prefix, BagSoftDep.BagLinkOutcome outcome) {
        String base = prefix == null ? "BAG_LINK" : prefix;
        if (outcome == null) {
            return base + "_UNKNOWN_NONE";
        }
        List<BagSoftDep.EscrowLinkResult> perBag = outcome.perBagResults();
        String codes;
        if (perBag == null || perBag.isEmpty()) {
            codes = "NONE";
        } else {
            StringBuilder rle = new StringBuilder();
            BagSoftDep.EscrowLinkResult runResult = null;
            int runCount = 0;
            for (BagSoftDep.EscrowLinkResult stage : perBag) {
                BagSoftDep.EscrowLinkResult normalized =
                        stage == null ? BagSoftDep.EscrowLinkResult.UNKNOWN : stage;
                if (normalized == runResult) {
                    runCount++;
                } else {
                    if (runResult != null) {
                        rle.append(bagStageInitial(runResult)).append(runCount);
                    }
                    runResult = normalized;
                    runCount = 1;
                }
            }
            if (runResult != null) {
                rle.append(bagStageInitial(runResult)).append(runCount);
            }
            codes = rle.toString();
            String reason = base + "_" + outcome.result().name() + "_" + codes;
            if (reason.length() > 64) {
                codes = bagStageTotals(perBag);
            }
        }
        return base + "_" + outcome.result().name() + "_" + codes;
    }

    private static char bagStageInitial(BagSoftDep.EscrowLinkResult stage) {
        return switch (stage) {
            case CONFIRMED -> 'C';
            case NOT_APPLIED -> 'N';
            case UNKNOWN -> 'U';
            case STALE -> 'S';
            case UNSUPPORTED -> 'X';
        };
    }

    private static String bagStageTotals(List<BagSoftDep.EscrowLinkResult> perBag) {
        StringBuilder totals = new StringBuilder();
        for (BagSoftDep.EscrowLinkResult stage : BagSoftDep.EscrowLinkResult.values()) {
            long count =
                    perBag.stream()
                            .filter(
                                    s ->
                                            (s == null
                                                            ? BagSoftDep.EscrowLinkResult.UNKNOWN
                                                            : s)
                                                    == stage)
                            .count();
            if (count > 0) {
                totals.append(bagStageInitial(stage)).append(count);
            }
        }
        return totals.length() == 0 ? "NONE" : totals.toString();
    }

    /** Generation bound to {@code opId} at its ACCEPTED row (-1 when unknown); bag-link peer value. */
    long operationGenerationOf(UUID opId) {
        if (opId == null) {
            return -1L;
        }
        DeathEscrowOperationJournal.OpRecord rec = operationJournal.recordOf(opId);
        return rec == null ? -1L : rec.generation();
    }

    /** SHA-256 over the encoded item rows; stored as the operation detail hash (no item data). */
    static String hashEscrowItems(List<ItemStack> items) {
        List<String> encoded = encodeItems(items == null ? List.of() : items);
        return sha256Hex(String.join("\n", encoded).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Generic-seam counterpart of {@link #hashEscrowItems}: SHA-256 over the generic recovery
     * payload produced by {@link #encodeRecoveryItems} with the injected encoder/empty
     * predicate. Headless tests use it as the op detail hash for fake slots so attach and
     * publication can verify the same items the payload was built from (production keeps using
     * {@link #hashEscrowItems} over the real {@code ItemStack} rows).
     */
    static <T> String hashRecoveryItems(
            List<T> items, Predicate<? super T> isEmpty, Function<? super T, byte[]> encoder) {
        return sha256Hex(
                encodeRecoveryItems(items, isEmpty, encoder).getBytes(StandardCharsets.UTF_8));
    }

    public String loadIssue() {
        return loadIssue;
    }

    public Optional<DeathEscrow> openFor(UUID playerId) {
        DeathEscrow escrow = openByPlayer.get(playerId);
        if (escrow == null || !escrow.isOpen() || hasUnconfirmedCreate(escrow)) {
            // §8.5 revised: an unconfirmed-create OPEN is quarantined from listing/GUI as well
            // as from payment, collection and expiry (it stays reachable only via preparedFor).
            return Optional.empty();
        }
        return Optional.of(escrow);
    }

    /**
     * B-271 §8.5: the quarantined PREPARED row for a player, if any. Diagnostic/reconciliation
     * use only — PREPARED rows are never published through {@link #openFor} or the GUI.
     */
    public Optional<DeathEscrow> preparedFor(UUID playerId) {
        DeathEscrow escrow = preparedByPlayer.get(playerId);
        if (escrow == null || escrow.status() != DeathEscrow.Status.PREPARED) {
            return Optional.empty();
        }
        return Optional.of(escrow);
    }

    /**
     * True when the player already occupies the escrow slot. An expired-but-unswept OPEN-status
     * row still occupies it (P2-8): {@link #openFor} hides expired rows, so deciding occupancy
     * from {@code openFor} alone would let {@code create} save a second row for the player and
     * the next load would reject the file as duplicate-per-player. The periodic expiry sweep
     * drops the expired row and frees the slot.
     */
    public boolean hasActiveEscrowFor(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        for (DeathEscrow escrow : byId.values()) {
            if (playerId.equals(escrow.playerId())
                    && (escrow.status() == DeathEscrow.Status.OPEN
                            || escrow.status() == DeathEscrow.Status.PREPARED)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Registers a new PREPARED (quarantined) escrow under a caller-chosen id (used by the
     * death-time op flow, §8.5). The row is <b>memory-only</b>: the durable PREPARED intent is the
     * caller's journal {@code PROCESSING} row (fsynced + read back before registration), and the
     * row itself is never written to {@code death-escrow.yml}. It is not visible through
     * {@link #openFor}, cannot be paid/collected/dropped/expired, and becomes OPEN solely via
     * {@link #publishPreparedAsOpen} after both-ledger confirmation and the effective death-side
     * result are verified under the same operation. Returns {@code null} without touching any
     * existing OPEN/PREPARED escrow when writes are blocked or the player's slot is occupied.
     * Does not save — there is intentionally no PREPARED save to make.
     */
    DeathEscrow registerPreparedEscrow(
            Player player, Location location, List<ItemStack> items, UUID escrowId) {
        if (refuseBlocked("create")) {
            return null;
        }
        UUID playerId = player.getUniqueId();
        if (hasActiveEscrowFor(playerId) || byId.containsKey(escrowId)) {
            return null;
        }
        long now = System.currentTimeMillis();
        String worldName = location.getWorld() == null ? "world" : location.getWorld().getName();
        DeathEscrow escrow =
                new DeathEscrow(
                        escrowId,
                        playerId,
                        worldName,
                        location.getX(),
                        location.getY(),
                        location.getZ(),
                        now,
                        now + ttlMs,
                        items,
                        DeathEscrow.Status.PREPARED);
        byId.put(escrowId, escrow);
        preparedByPlayer.put(playerId, escrow);
        return escrow;
    }

    /**
     * Publishes a PREPARED row as OPEN under the caller's PROCESSING operation (§8.5): flips the
     * in-memory row, durably saves the OPEN snapshot (the first and only yml write of the create
     * flow) and reads the persisted status back. On any save/readback failure the row reverts to
     * quarantined PREPARED in memory (never left half-published) and false is returned so the
     * caller can hold the operation UNKNOWN without notifying. §8.5 revised: no corrective
     * PREPARED yml save is attempted — the yml format is OPEN/CLOSED only; an OPEN row that
     * landed on disk while only the read-back failed is isolated at load by its unconfirmed
     * DEATH_CREATE op (journal applied first, quarantine until same-op CONFIRMED matches).
     *
     * <p>Publication requires durable recovery evidence under the publishing op (journal {@code
     * RECOV} attached before any destructive effect; see {@link #attachDeathCreateRecovery}).
     *
     * <p>Dot follow-up (strict pre-publication verification): before the row is flipped OPEN,
     * the recovery evidence is proven to belong to <b>this</b> escrow — the op exists, is a
     * {@code DEATH_CREATE} for exactly this escrowId at the current store generation, is still
     * {@code PROCESSING} under this journal instance's own writer, carries a payload whose op
     * detail hash equals {@code hashEscrowItems(escrow.items())}, decodes (production {@code
     * serializeAsBytes}/{@code deserializeBytes}) to exactly the escrow slots (order, empties,
     * amounts, contents), and carries metadata matching the escrow player/world/coordinates.
     * Any single mismatch refuses publication, holds the store ({@code
     * RECOVERY_MISMATCH_UNKNOWN}), leaves the row quarantined PREPARED with no OPEN yml save,
     * no success notification and the payload unchanged — the same op is never auto-recovered
     * by a retry (the hold also moves the generation past the op). A missing/non-PREPARED row
     * is a caller error and simply returns false without holding.
     *
     * <p>Publication alone is not collectibility: the caller must still journal the parent op
     * CONFIRMED, and {@link #openFor}/settlement paths quarantine the row until then (see
     * {@link #hasUnconfirmedCreate(DeathEscrow)}).
     */
    public boolean publishPreparedAsOpen(UUID escrowId, UUID opId) {
        DeathEscrow escrow = escrowId == null ? null : byId.get(escrowId);
        if (escrow == null || escrow.status() != DeathEscrow.Status.PREPARED) {
            return false;
        }
        return publishPreparedAsOpenInternal(
                escrow,
                opId,
                escrow.items(),
                DeathEscrowStore::deserializeRecoveryStack,
                DeathKeepPricing::isEmpty,
                ItemStack::serializeAsBytes,
                DeathEscrowStore::hashEscrowItems);
    }

    /**
     * Generic-seam variant of {@link #publishPreparedAsOpen} for headless tests (same
     * verification and hold rules; {@code expectedSlots} is the generic representation of the
     * escrow slots and must have the same slot count as {@code escrow.items()}, {@code decoder}
     * / {@code encoder} / {@code isEmpty} are the generic recovery codec seam, and {@code
     * itemsHash} hashes the generic slots as the op detail hash). Production code must use
     * {@link #publishPreparedAsOpen}.
     */
    <T> boolean publishPreparedAsOpenWith(
            UUID escrowId,
            UUID opId,
            List<T> expectedSlots,
            Function<byte[], T> decoder,
            Predicate<? super T> isEmpty,
            Function<? super T, byte[]> encoder,
            Function<List<T>, String> itemsHash) {
        DeathEscrow escrow = escrowId == null ? null : byId.get(escrowId);
        if (escrow == null || escrow.status() != DeathEscrow.Status.PREPARED) {
            return false;
        }
        return publishPreparedAsOpenInternal(
                escrow, opId, expectedSlots, decoder, isEmpty, encoder, itemsHash);
    }

    /** Shared publication core: strict verification first, only then flip/save/read-back. */
    private <T> boolean publishPreparedAsOpenInternal(
            DeathEscrow escrow,
            UUID opId,
            List<T> expectedSlots,
            Function<byte[], T> decoder,
            Predicate<? super T> isEmpty,
            Function<? super T, byte[]> encoder,
            Function<List<T>, String> itemsHash) {
        if (!verifyRecoveryEvidenceForPublication(
                escrow, opId, expectedSlots, decoder, isEmpty, encoder, itemsHash)) {
            // Dot follow-up: any mismatch (op identity/kind/generation/state/owner, payload
            // hash, decoded contents or metadata) refuses publication and holds the store.
            // The row stays quarantined PREPARED, no OPEN yml row is written, no success is
            // notified by callers, and the journaled payload is left exactly as-is.
            holdStore("RECOVERY_MISMATCH_UNKNOWN");
            return false;
        }
        if (!escrow.markOpen()) {
            return false;
        }
        preparedByPlayer.remove(escrow.playerId(), escrow);
        openByPlayer.put(escrow.playerId(), escrow);
        boolean published =
                saveSyncForOperation(opId)
                        && persistedStatusIs(escrow.escrowId(), DeathEscrow.Status.OPEN);
        if (!published) {
            demoteOpenToPrepared(escrow.escrowId());
            return false;
        }
        return true;
    }

    /**
     * Strict publication verification (Dot follow-up): proves the recovery evidence under
     * {@code opId} is evidence for <b>this</b> escrow — existing own-writer {@code PROCESSING}
     * {@code DEATH_CREATE} op at the current generation for this escrowId, payload present and
     * structurally valid, op detail hash equal to the hash of the expected escrow slots,
     * payload decoding to exactly those slots, and metadata present and equal to the escrow
     * player/world/coordinates. Pure check: never mutates the escrow, the journal or the yml.
     */
    private <T> boolean verifyRecoveryEvidenceForPublication(
            DeathEscrow escrow,
            UUID opId,
            List<T> expectedSlots,
            Function<byte[], T> decoder,
            Predicate<? super T> isEmpty,
            Function<? super T, byte[]> encoder,
            Function<List<T>, String> itemsHash) {
        if (escrow == null
                || opId == null
                || operationJournal == null
                || expectedSlots == null
                || decoder == null
                || isEmpty == null
                || encoder == null
                || itemsHash == null) {
            return false;
        }
        if (loadBlocked || writeHeld || operationJournal.isDegraded()) {
            return false;
        }
        DeathEscrowOperationJournal.OpRecord rec = operationJournal.recordOf(opId);
        if (rec == null || !"DEATH_CREATE".equals(rec.kind())) {
            return false;
        }
        if (rec.escrowId() == null || !escrow.escrowId().equals(rec.escrowId())) {
            return false;
        }
        if (rec.generation() != stateGeneration.get()) {
            return false;
        }
        if (rec.state() != DeathEscrowOperationJournal.State.PROCESSING) {
            return false;
        }
        if (rec.writerId() == null || !rec.writerId().equals(operationJournal.writerId())) {
            // Loaded records (writerId null) and other instances' ops are never the current
            // owner's op, even when the journal file itself is intact.
            return false;
        }
        if (!rec.hasRecoveryPayload()) {
            return false;
        }
        String payload = rec.recoveryPayload();
        if (!DeathEscrowOperationJournal.isValidRecoveryPayload(payload)) {
            return false;
        }
        if (expectedSlots.size() != escrow.items().size()) {
            return false;
        }
        String expectedHash;
        try {
            expectedHash = itemsHash.apply(expectedSlots);
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
        if (expectedHash == null || expectedHash.isEmpty() || !expectedHash.equals(rec.detailHash())) {
            return false;
        }
        List<T> decoded;
        try {
            decoded = decodeRecoveryItems(payload, decoder);
        } catch (RuntimeException | LinkageError ex) {
            // Undecodable/tampered payload: generic refusal only (never log the payload).
            return false;
        }
        if (decoded == null || decoded.size() != expectedSlots.size()) {
            return false;
        }
        try {
            for (int i = 0; i < expectedSlots.size(); i++) {
                T decodedSlot = decoded.get(i);
                T expectedSlot = expectedSlots.get(i);
                boolean decodedEmpty = decodedSlot == null || isEmpty.test(decodedSlot);
                boolean expectedEmpty = expectedSlot == null || isEmpty.test(expectedSlot);
                if (decodedEmpty != expectedEmpty) {
                    return false;
                }
                if (decodedEmpty) {
                    continue;
                }
                byte[] decodedBytes = encoder.apply(decodedSlot);
                byte[] expectedBytes = encoder.apply(expectedSlot);
                if (decodedBytes == null
                        || expectedBytes == null
                        || !Arrays.equals(decodedBytes, expectedBytes)) {
                    return false;
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
        Optional<DeathRecoveryMeta> meta = decodeRecoveryMeta(rec.recoveryMeta());
        if (meta.isEmpty()) {
            // Production attach always journals metadata; missing metadata cannot be
            // attributed to this escrow and refuses publication.
            return false;
        }
        DeathRecoveryMeta m = meta.get();
        return escrow.playerId().equals(m.playerId())
                && escrow.worldName().equals(m.worldName())
                && Double.compare(escrow.x(), m.x()) == 0
                && Double.compare(escrow.y(), m.y()) == 0
                && Double.compare(escrow.z(), m.z()) == 0;
    }

    /**
     * Memory-only quarantine of a just-published OPEN row whose parent op could not CONFIRM
     * (or whose publication save/read-back failed): the row leaves {@link #openFor} and every
     * settlement path immediately. Nothing is rewritten in {@code death-escrow.yml} — a PREPARED
     * row must never appear there; an OPEN row already on disk stays isolated across restarts by
     * its unconfirmed DEATH_CREATE op until same-op evidence matches.
     */
    public boolean demoteOpenToPrepared(UUID escrowId) {
        DeathEscrow escrow = escrowId == null ? null : byId.get(escrowId);
        if (escrow == null || escrow.status() != DeathEscrow.Status.OPEN) {
            return false;
        }
        openByPlayer.remove(escrow.playerId(), escrow);
        escrow.markPreparedAgain();
        preparedByPlayer.put(escrow.playerId(), escrow);
        return true;
    }

    /**
     * Read-back check: re-reads the store file and verifies the persisted status of one row.
     * A successful in-memory save alone never proves publication (§8.5 escrow 保存+読戻し).
     */
    public boolean persistedStatusIs(UUID escrowId, DeathEscrow.Status expected) {
        if (escrowId == null || expected == null || !Files.exists(storePath)) {
            return false;
        }
        try {
            String raw = Files.readString(storePath, StandardCharsets.UTF_8);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(raw);
            Object status = yaml.get("escrows." + escrowId + ".status");
            return expected.name().equals(status);
        } catch (IOException | InvalidConfigurationException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to verify persisted death escrow status (" + ex.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /**
     * Creates an escrow as one confirmed operation (ACCEPTED → durable {@code RECOV} recovery
     * evidence → journal PREPARED intent
     * {@code PROCESSING} fsync+readback → memory-only PREPARED registration → bag-lock
     * confirmation when the bag service is connected → publish OPEN save + readback → parent
     * CONFIRMED). B-271 §8.5 revised: PREPARED is held in the operation journal only and
     * {@code death-escrow.yml} keeps its OPEN/CLOSED-only format — there is no PREPARED yml save;
     * the first yml write is the published OPEN row. An existing OPEN/PREPARED escrow is never
     * dropped or replaced here — creation is refused ({@code null}) so the death-time caller
     * leaves the vanilla drops untouched. Any save/lock/generation failure ends the op UNKNOWN,
     * holds the store, leaves the row quarantined PREPARED in memory (never collectible) and
     * returns {@code null} (no success may be reported).
     */
    public DeathEscrow create(Player player, Location location, List<ItemStack> items) {
        if (refuseBlocked("create")) {
            return null;
        }
        UUID playerId = player.getUniqueId();
        if (hasActiveEscrowFor(playerId)) {
            return null;
        }
        UUID escrowId = UUID.randomUUID();
        UUID opId =
                beginOperation(
                        "DEATH_CREATE", escrowId, null, null, hashEscrowItems(items));
        if (opId == null) {
            return null;
        }
        // Dot audit follow-up: durable recovery evidence (RECOV, force + read-back) must land
        // before the PREPARED PROCESSING row and before registration/bag lock/publication, so
        // an interrupt after any destructive step can still reconcile the exact stacks. Failure
        // holds the op UNKNOWN with no registration and no bag effect.
        String metaWorld =
                location.getWorld() == null ? "world" : location.getWorld().getName();
        if (!attachDeathCreateRecovery(
                opId, items, playerId, metaWorld, location.getX(), location.getY(), location.getZ())) {
            unknownOperation(opId, "RECOVERY_FAILED");
            return null;
        }
        // §8.5 revised: the durable PREPARED intent is this PROCESSING journal row (reason
        // PREPARED, fsynced + read back by the append). No death-escrow.yml write happens here.
        if (!markOperationProcessing(opId, "PREPARED")) {
            unknownOperation(opId, "PROCESSING_FAILED");
            return null;
        }
        DeathEscrow escrow = registerPreparedEscrow(player, location, items, escrowId);
        if (escrow == null) {
            denyOperation(opId, "REGISTER_REFUSED");
            return null;
        }
        if (BagSoftDep.available()) {
            BagSoftDep.BagLinkOutcome lock =
                    BagSoftDep.lockEscrowForDeathKeep(
                            escrow.items(), opId.toString(), operationGenerationOf(opId));
            if (!lock.confirmed()) {
                unknownOperation(opId, bagLinkFailureReason("BAG_LOCK", lock));
                return null;
            }
        }
        if (!publishPreparedAsOpen(escrowId, opId)) {
            unknownOperation(opId, "PUBLISH_FAILED");
            return null;
        }
        if (!confirmOperation(opId)) {
            // OPEN may already be durable in yml, but without the parent CONFIRMED it must not
            // be listed, collected or expired: quarantine it in memory now (load re-isolates it).
            demoteOpenToPrepared(escrowId);
            unknownOperation(opId, "CONFIRM_FAILED");
            return null;
        }
        return escrow;
    }

    /**
     * Pay success: selected already given. Drop the rest. Caller must have trySettle()'d.
     * Returns true only after the close's synchronous save and CONFIRMED journal row succeed;
     * on failure the operation is UNKNOWN, the store is held and no notification is sent.
     */
    public boolean closeAfterPaid(DeathEscrow escrow) {
        if (refuseBlocked("closeAfterPaid")) {
            return false;
        }
        if (escrow == null || escrow.status() != DeathEscrow.Status.OPEN || hasUnconfirmedCreate(escrow)) {
            // B-271 §8.5: a PREPARED row — and any OPEN whose DEATH_CREATE never CONFIRMED — can
            // never be closed/collected through any path.
            return false;
        }
        return closeAfterPaid(escrow, escrow.unselectedItems());
    }

    /** Pay success with a pre-snapshotted unselected list; see {@link #closeAfterPaid(DeathEscrow)}. */
    public boolean closeAfterPaid(DeathEscrow escrow, List<ItemStack> unselectedSnapshot) {
        if (refuseBlocked("closeAfterPaid")) {
            return false;
        }
        if (escrow == null || escrow.status() != DeathEscrow.Status.OPEN || hasUnconfirmedCreate(escrow)) {
            return false;
        }
        UUID opId =
                beginOperation(
                        "CLOSE_AFTER_PAID",
                        escrow.escrowId(),
                        null,
                        null,
                        hashEscrowItems(unselectedSnapshot));
        if (opId == null) {
            return false;
        }
        if (!markOperationProcessing(opId)) {
            unknownOperation(opId, "PROCESSING_FAILED");
            return false;
        }
        DropOutcome<ItemStack> outcome = closeAfterPaidForOperation(escrow, unselectedSnapshot, opId);
        if (outcome == null) {
            return false;
        }
        if (!confirmOperation(opId)) {
            unknownOperation(opId, "CONFIRM_FAILED");
            return false;
        }
        notifyCloseAfterPaidOutcome(escrow, unselectedSnapshot, outcome);
        return true;
    }

    /**
     * Joined close used inside a caller-owned operation (DeathKeepService DELIVER): unlocks bags
     * (confirmed), drops the unselected stacks, closes/removes the escrow and performs the
     * synchronous confirmed save — all bound to {@code opId}. Returns the drop outcome on success
     * (caller confirms the op, then notifies); returns {@code null} after marking the op UNKNOWN
     * and holding the store on any failure.
     */
    DropOutcome<ItemStack> closeAfterPaidForOperation(
            DeathEscrow escrow, List<ItemStack> unselectedSnapshot, UUID opId) {
        if (opId == null
                || operationState(opId) != DeathEscrowOperationJournal.State.PROCESSING) {
            return null;
        }
        if (escrow == null || escrow.status() != DeathEscrow.Status.OPEN || hasUnconfirmedCreate(escrow)) {
            unknownOperation(opId, "PREPARED_QUARANTINED");
            return null;
        }
        boolean anyToDrop =
                unselectedSnapshot != null
                        && unselectedSnapshot.stream().anyMatch(s -> !DeathKeepPricing.isEmpty(s));
        if (anyToDrop && resolveWorld(escrow.worldName()) == null) {
            // Savant P2: with unselected items left to drop, an unknown world would make
            // executeJoinedDrops return an empty outcome and the close would CONFIRM
            // CLOSED with those items vanished. Refuse before any side effect (no
            // unlock/drop/close/save) under the fixed UNKNOWN_WORLD reason: the caller
            // op goes UNKNOWN, the store is held, and the escrow row stays OPEN with
            // its items intact. Items the caller already delivered stay delivered under
            // the UNKNOWN op (no auto re-deliver/refund) for reconciliation. An empty
            // drop list needs no world and still closes (nothing can vanish).
            unknownOperation(opId, "UNKNOWN_WORLD");
            return null;
        }
        try {
            BagSoftDep.BagLinkOutcome unlock =
                    BagSoftDep.unlockEscrowForDeathKeep(
                            escrow.items(), opId.toString(), operationGenerationOf(opId));
            if (!unlock.confirmed()) {
                unknownOperation(opId, bagLinkFailureReason("BAG_UNLOCK", unlock));
                return null;
            }
            if (anyToDrop && resolveWorld(escrow.worldName()) == null) {
                // The world vanished mid-operation: zero drops must never confirm CLOSED.
                unknownOperation(opId, "UNKNOWN_WORLD");
                return null;
            }
            List<ItemStack> toDrop =
                    unselectedSnapshot == null ? List.of() : List.copyOf(unselectedSnapshot);
            DropOutcome<ItemStack> outcome = executeJoinedDrops(escrow, toDrop);
            if (outcome.failedDrops() > 0) {
                // Savant P2 re-confirm: a resolved world whose dropItemNaturally returns
                // null (or partially fails) must never confirm CLOSED — the unspawned
                // stacks would vanish and any spawned ones make this UNKNOWN arbitration
                // (selected items already delivered stay delivered; no auto re-deliver).
                // The row stays OPEN in the maps and the store is held via UNKNOWN.
                unknownOperation(opId, dropFailureReason(outcome));
                return null;
            }
            escrow.markClosed();
            byId.remove(escrow.escrowId());
            openByPlayer.remove(escrow.playerId(), escrow);
            preparedByPlayer.remove(escrow.playerId(), escrow);
            if (!saveSyncForOperation(opId)) {
                unknownOperation(opId, "SAVE_FAILED");
                return null;
            }
            return outcome;
        } catch (RuntimeException ex) {
            unknownOperation(opId, "DROP_OR_CLOSE_FAILED");
            return null;
        }
    }

    /** Post-CONFIRMED notification for a close-after-paid: resolved(true) when nothing was dropped. */
    static void notifyCloseAfterPaidOutcome(
            DeathEscrow escrow, List<ItemStack> unselectedSnapshot, DropOutcome<?> outcome) {
        boolean anyToDrop =
                unselectedSnapshot != null
                        && unselectedSnapshot.stream().anyMatch(s -> !DeathKeepPricing.isEmpty(s));
        DeathLifecycleSpi spi = DeathKeepListener.loadDeathLifecycleSpi();
        if (!anyToDrop) {
            DeathItemSummaryBuilder.notifyResolved(
                    spi,
                    DeathItemSummaryBuilder.resolvedEvent(
                            escrow.escrowId(),
                            escrow.playerId(),
                            true,
                            System.currentTimeMillis()));
            return;
        }
        notifyDropOutcome(spi, escrow, outcome, System.currentTimeMillis());
    }

    /**
     * Close / expire: drop every unpaid item as one confirmed operation. Returns true only after
     * drops, synchronous save and CONFIRMED succeed (notifications sent last). Save failure,
     * drop failure or generation change ends the op UNKNOWN with the store held.
     */
    public boolean dropAllAndClose(DeathEscrow escrow) {
        if (refuseBlocked("dropAllAndClose")) {
            return false;
        }
        if (escrow == null || escrow.status() != DeathEscrow.Status.OPEN || hasUnconfirmedCreate(escrow)) {
            // B-271 §8.5: PREPARED rows and unconfirmed-create OPEN rows are quarantined —
            // never dropped/expired/closed here.
            return false;
        }
        if (escrow.isPaying()) {
            // B-271 additional fix: an escrow mid-payment is never expiry-dropped/closed
            // here (the next sweep revisits it after the payment settles). Closing it
            // under the payment would race the charge callback into CLOSED-no-refund.
            logger.warning("Refusing death escrow dropAllAndClose; escrow is paying");
            return false;
        }
        if (resolveWorld(escrow.worldName()) == null) {
            // Unknown world: dropping would spawn nothing, so the row must not be
            // confirmed CLOSED with zero drops. Refuse before any side effect (no op,
            // no settle, no hold) and leave the row OPEN for a later retry once the
            // world resolves again. Fixed reason only — no world name is logged here.
            logger.warning("Refusing death escrow dropAllAndClose; unknown world");
            return false;
        }
        UUID opId =
                beginOperation(
                        "DROP_ALL_AND_CLOSE",
                        escrow.escrowId(),
                        null,
                        null,
                        hashEscrowItems(escrow.allItems()));
        if (opId == null) {
            return false;
        }
        if (!markOperationProcessing(opId)) {
            unknownOperation(opId, "PROCESSING_FAILED");
            return false;
        }
        if (!escrow.trySettle()) {
            denyOperation(opId, "ALREADY_SETTLED");
            byId.remove(escrow.escrowId());
            openByPlayer.remove(escrow.playerId(), escrow);
            preparedByPlayer.remove(escrow.playerId(), escrow);
            return false;
        }
        try {
            BagSoftDep.BagLinkOutcome unlock =
                    BagSoftDep.unlockEscrowForDeathKeep(
                            escrow.items(), opId.toString(), operationGenerationOf(opId));
            if (!unlock.confirmed()) {
                unknownOperation(opId, bagLinkFailureReason("BAG_UNLOCK", unlock));
                return false;
            }
            if (resolveWorld(escrow.worldName()) == null) {
                // The world vanished mid-operation: zero drops must never confirm CLOSED.
                unknownOperation(opId, "UNKNOWN_WORLD");
                return false;
            }
            DropOutcome<ItemStack> outcome = executeJoinedDrops(escrow, escrow.allItems());
            if (outcome.failedDrops() > 0) {
                // Savant P2 re-confirm: partial/total spawn failure (dropper returned
                // null) must never confirm CLOSED with unspawned items vanished. Hold
                // UNKNOWN, keep the row OPEN (no close/remove/save/confirm/notify) for
                // manual arbitration; spawned stacks are not auto re-dropped.
                unknownOperation(opId, dropFailureReason(outcome));
                return false;
            }
            escrow.markClosed();
            byId.remove(escrow.escrowId());
            openByPlayer.remove(escrow.playerId(), escrow);
            preparedByPlayer.remove(escrow.playerId(), escrow);
            if (!saveSyncForOperation(opId)) {
                unknownOperation(opId, "SAVE_FAILED");
                return false;
            }
            if (!confirmOperation(opId)) {
                unknownOperation(opId, "CONFIRM_FAILED");
                return false;
            }
            notifyDropOutcome(
                    DeathKeepListener.loadDeathLifecycleSpi(),
                    escrow,
                    outcome,
                    System.currentTimeMillis());
            return true;
        } catch (RuntimeException ex) {
            unknownOperation(opId, "DROP_OR_CLOSE_FAILED");
            return false;
        }
    }

    public boolean finalizeEscrow(DeathEscrow escrow, boolean ignored) {
        return dropAllAndClose(escrow);
    }

    /**
     * Drops stacks at the escrow location as its own operation. Returns true when the drop was
     * accepted for execution on the main thread; completion (CONFIRMED/UNKNOWN) is journaled by
     * the scheduled task. No-op returning false when writes are blocked/held.
     */
    public boolean dropItems(DeathEscrow escrow, List<ItemStack> stacks) {
        if (refuseBlocked("dropItems")) {
            return false;
        }
        if (escrow == null || escrow.status() != DeathEscrow.Status.OPEN || hasUnconfirmedCreate(escrow)) {
            return false;
        }
        if (resolveWorld(escrow.worldName()) == null) {
            // Unknown world: nothing can spawn, so the drop must not reach CONFIRMED.
            // Refuse before any side effect and leave the row untouched for a later retry.
            logger.warning("Refusing death escrow dropItems; unknown world");
            return false;
        }
        UUID opId =
                beginOperation("DROP_ITEMS", escrow.escrowId(), null, null, hashEscrowItems(stacks));
        if (opId == null) {
            return false;
        }
        if (!markOperationProcessing(opId)) {
            unknownOperation(opId, "PROCESSING_FAILED");
            return false;
        }
        boolean[] dropFailed = {false};
        Runnable task =
                () -> {
                    try {
                        if (resolveWorld(escrow.worldName()) == null) {
                            // Vanished mid-operation: zero spawns must never confirm.
                            unknownOperation(opId, "UNKNOWN_WORLD");
                            return;
                        }
                        DropOutcome<ItemStack> outcome = executeJoinedDrops(escrow, stacks);
                        if (outcome.failedDrops() > 0) {
                            // Savant P2 re-confirm: partial/total spawn failure must
                            // never CONFIRM or notify success. UNKNOWN + hold instead;
                            // the row stays OPEN for manual arbitration (no re-drop).
                            dropFailed[0] = true;
                            unknownOperation(opId, dropFailureReason(outcome));
                            return;
                        }
                        if (!confirmOperation(opId)) {
                            unknownOperation(opId, "CONFIRM_FAILED");
                            return;
                        }
                        notifyDropOutcome(
                                DeathKeepListener.loadDeathLifecycleSpi(),
                                escrow,
                                outcome,
                                System.currentTimeMillis());
                    } catch (RuntimeException ex) {
                        dropFailed[0] = true;
                        unknownOperation(opId, "DROP_FAILED");
                    }
                };
        if (plugin == null) {
            task.run();
        } else {
            PluginTasks.runSync(plugin, task);
        }
        // Scheduled tasks return true (accepted; completion is journaled by the task).
        // A task that already ran inline (no plugin / primary thread) reports its
        // drop-failure UNKNOWN as false instead of a false success.
        return !dropFailed[0];
    }

    /**
     * Synchronous joined drop execution on the calling (main) thread: spawns stacks at the escrow
     * location and returns the aggregated outcome without notifying. Callers notify after their
     * operation is CONFIRMED. An unknown world yields an outcome with every non-empty stack
     * counted as failed (null dropper) at this level; the production {@link #dropAllAndClose} /
     * {@link #dropItems} / {@link #closeAfterPaidForOperation} entry points guard unknown
     * worlds before confirming and likewise refuse to confirm any positive {@code failedDrops}
     * (an empty/failed outcome there must never confirm a close with items still to drop).
     */
    private DropOutcome<ItemStack> executeJoinedDrops(DeathEscrow escrow, List<ItemStack> stacks) {
        World world = resolveWorld(escrow.worldName());
        if (world == null) {
            logger.warning("deathkeep drop skipped — unknown world " + escrow.worldName());
            return executeDrops(
                    escrow,
                    stacks,
                    null,
                    DeathKeepPricing::isEmpty,
                    ItemStack::getAmount,
                    DeathItemSummaryBuilder::inputOf);
        }
        Location loc = escrow.toLocation(world);
        return executeDrops(
                escrow,
                stacks,
                stack -> {
                    Item dropped = world.dropItemNaturally(loc, stack.clone());
                    return dropped == null ? null : dropped.getUniqueId();
                },
                DeathKeepPricing::isEmpty,
                ItemStack::getAmount,
                DeathItemSummaryBuilder::inputOf);
    }

    /**
     * Core drop path used by {@link #dropItems} (and unit tests with a fake dropper).
     *
     * <p>Only stacks whose {@code dropper} returned a non-null {@link Item} count as spawned:
     * ids, stack/item counts and key items are aggregated from those stacks alone. When the
     * dropper is {@code null} (world unavailable) or no stack materialised, the escrow is
     * resolved as not-recovered instead of dropped so the map side cannot retain a stale
     * {@code ESCROW_HELD} row forever.
     */
    static void dropItemsWith(
            DeathEscrow escrow,
            List<ItemStack> stacks,
            Function<ItemStack, Item> dropper,
            Supplier<DeathLifecycleSpi> spiSupplier,
            LongSupplier nowMs) {
        dropItemsWith(
                escrow,
                stacks,
                dropper == null
                        ? null
                        : stack -> {
                            Item dropped = dropper.apply(stack.clone());
                            return dropped == null ? null : dropped.getUniqueId();
                        },
                DeathKeepPricing::isEmpty,
                ItemStack::getAmount,
                DeathItemSummaryBuilder::inputOf,
                spiSupplier,
                nowMs);
    }

    /**
     * Generic core behind {@link #dropItemsWith(DeathEscrow, List, Function, Supplier,
     * LongSupplier)}. Item inspection/extraction is injected so headless unit tests can drive the
     * exact production aggregation/notification logic with pure fake stacks (Paper {@code
     * ItemStack} cannot be constructed without a server, cf. {@code DeathKeepPricingTest}'s
     * {@code AppraisalItem} precedent) while production passes the real Bukkit functions.
     */
    /**
     * Aggregated result of a drop execution, before any SPI notification is sent. {@code
     * failedDrops} counts the non-empty stacks that did not spawn (dropper absent or returned
     * {@code null}); empty/null slots never count. Production close paths must refuse to
     * CONFIRM/CLOSED when it is positive (Savant P2 re-confirm).
     */
    record DropOutcome<T>(
            List<T> spawnedStacks,
            List<UUID> spawnedItemEntityIds,
            int droppedItems,
            List<DeathItemSummaryBuilder.ItemInput> inputs,
            int failedDrops) {

        /** Legacy 4-arg form without drop-failure evidence ({@code failedDrops} = 0). */
        DropOutcome(
                List<T> spawnedStacks,
                List<UUID> spawnedItemEntityIds,
                int droppedItems,
                List<DeathItemSummaryBuilder.ItemInput> inputs) {
            this(spawnedStacks, spawnedItemEntityIds, droppedItems, inputs, 0);
        }
    }

    /** Fixed UNKNOWN reason for a failed drop execution: partial when some stacks spawned. */
    private static String dropFailureReason(DropOutcome<?> outcome) {
        return outcome != null
                        && outcome.failedDrops() > 0
                        && !outcome.spawnedStacks().isEmpty()
                ? "DROP_PARTIAL_FAILED"
                : "DROP_FAILED";
    }

    /**
     * Executes drops and aggregates the outcome without notifying. Only stacks whose dropper
     * returned a non-null id count as spawned (same rule as {@link #dropItemsWith}); every
     * other non-empty stack — dropper {@code null} (all of them) or a {@code null} dropper
     * result — is counted in {@code failedDrops} instead of being silently excluded.
     */
    static <T> DropOutcome<T> executeDrops(
            DeathEscrow escrow,
            List<T> stacks,
            Function<T, UUID> dropper,
            Predicate<? super T> emptyFn,
            ToIntFunction<? super T> amountFn,
            Function<? super T, DeathItemSummaryBuilder.ItemInput> inputFn) {
        List<UUID> spawnedItemEntityIds = new ArrayList<>();
        List<T> spawnedStacks = new ArrayList<>();
        int failedDrops = 0;
        if (stacks != null) {
            for (T stack : stacks) {
                if (stack == null || (emptyFn != null && emptyFn.test(stack))) {
                    continue;
                }
                if (dropper == null) {
                    failedDrops++;
                    continue;
                }
                UUID spawnedId = dropper.apply(stack);
                if (spawnedId != null) {
                    spawnedStacks.add(stack);
                    spawnedItemEntityIds.add(spawnedId);
                } else {
                    failedDrops++;
                }
            }
        }
        List<DeathItemSummaryBuilder.ItemInput> inputs = new ArrayList<>();
        int droppedItems = 0;
        for (T stack : spawnedStacks) {
            droppedItems += amountFn.applyAsInt(stack);
            DeathItemSummaryBuilder.ItemInput input = inputFn.apply(stack);
            if (input != null) {
                inputs.add(input);
            }
        }
        return new DropOutcome<>(
                List.copyOf(spawnedStacks),
                List.copyOf(spawnedItemEntityIds),
                droppedItems,
                List.copyOf(inputs),
                failedDrops);
    }

    /** Sends the post-drop SPI notification: dropped event, or resolved(false) when nothing spawned. */
    static void notifyDropOutcome(
            DeathLifecycleSpi spi, DeathEscrow escrow, DropOutcome<?> outcome, long nowMs) {
        if (outcome == null || outcome.spawnedStacks().isEmpty()) {
            DeathItemSummaryBuilder.notifyResolved(
                    spi,
                    DeathItemSummaryBuilder.resolvedEvent(
                            escrow.escrowId(), escrow.playerId(), false, nowMs));
            return;
        }
        DeathItemSummaryBuilder.notifyDropped(
                spi,
                DeathItemSummaryBuilder.droppedEvent(
                        escrow.escrowId(),
                        escrow.playerId(),
                        escrow.worldName(),
                        escrow.x(),
                        escrow.y(),
                        escrow.z(),
                        outcome.spawnedStacks().size(),
                        outcome.droppedItems(),
                        DeathItemSummaryBuilder.buildKeyItems(outcome.inputs()),
                        outcome.spawnedItemEntityIds(),
                        nowMs));
    }

    static <T> void dropItemsWith(
            DeathEscrow escrow,
            List<T> stacks,
            Function<T, UUID> dropper,
            Predicate<? super T> emptyFn,
            ToIntFunction<? super T> amountFn,
            Function<? super T, DeathItemSummaryBuilder.ItemInput> inputFn,
            Supplier<DeathLifecycleSpi> spiSupplier,
            LongSupplier nowMs) {
        DropOutcome<T> outcome = executeDrops(escrow, stacks, dropper, emptyFn, amountFn, inputFn);
        DeathLifecycleSpi spi = spiSupplier == null ? null : spiSupplier.get();
        notifyDropOutcome(spi, escrow, outcome, nowMs.getAsLong());
    }

    /**
     * Settles expired OPEN escrows. Does nothing at all while the ledger is blocked/held/degraded
     * (no settle, drop or purge). Returns false in that case, and also when a drop failed and the
     * store became held during the sweep.
     */
    public boolean expireSweep() {
        if (refuseBlocked("expireSweep")) {
            return false;
        }
        sweepEntries(byId, openByPlayer, System.currentTimeMillis(), this::dropAllAndClose);
        return !isWriteBlocked();
    }

    /** Logs a generic refusal (no player/item data) and reports whether writes are refused. */
    private boolean refuseBlocked(String operation) {
        if (!isWriteBlocked()) {
            return false;
        }
        logger.warning("Refusing death escrow " + operation + "; ledger is not writable");
        return true;
    }

    /**
     * Settles expired OPEN escrows and purges closed/expired remnants from both {@code byId} and
     * {@code openByPlayer} so long-running servers do not leak closed escrow objects.
     */
    static int sweepEntries(
            Map<UUID, DeathEscrow> byId,
            Map<UUID, DeathEscrow> openByPlayer,
            long nowMs,
            Consumer<DeathEscrow> onExpired) {
        List<DeathEscrow> expired = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            // B-271 additional fix: an escrow mid-payment is skipped (not expired,
            // settled or purged) and revisited by the next sweep — expiring it here
            // would race the charge callback into CLOSED with no refund.
            if (escrow.status() == DeathEscrow.Status.OPEN
                    && nowMs >= escrow.expiresAtMs()
                    && !escrow.isPaying()) {
                expired.add(escrow);
            }
        }
        for (DeathEscrow escrow : expired) {
            if (onExpired != null) {
                onExpired.accept(escrow);
            }
        }
        // B-271 §8.5: only CLOSED rows are purged. PREPARED rows stay registered (quarantined)
        // forever until manual reconciliation — an expiry sweep must never purge or settle them.
        byId.entrySet().removeIf(entry -> entry.getValue().status() == DeathEscrow.Status.CLOSED);
        openByPlayer
                .entrySet()
                .removeIf(entry -> entry.getValue().status() == DeathEscrow.Status.CLOSED);
        return expired.size();
    }

    /**
     * Legacy public save entry (§8.5 revised, public-API compatibility): the original {@code void}
     * signature is preserved for binary/source compatibility. A void return carries <b>no</b>
     * confirmation — approved death-escrow callers must use {@link #saveAsyncConfirmed()} /
     * {@link #saveSyncConfirmed()} (or the operation-joined {@code saveSyncForOperation}) and act
     * on their result. This entry simply delegates to the confirmed boundary and discards the
     * result; a refused/failed save still holds the store and refuses later writes.
     */
    public void saveAsync() {
        saveAsyncConfirmed();
    }

    /** Legacy public counterpart of {@link #saveAsyncConfirmed()}; see {@link #saveAsync()}. */
    public void saveSync() {
        saveSyncConfirmed();
    }

    /**
     * Queues an async snapshot write as its own operation. Returns true only when the task was
     * accepted (ACCEPTED+PROCESSING journaled); the op is CONFIRMED when the write lands and
     * UNKNOWN (store held) when it fails or the generation moved — queueing is never success.
     * Failures are reported as {@code false} after the UNKNOWN/hold transition (never swallowed
     * into success), so callers can refuse dependent effects on the result.
     */
    boolean saveAsyncConfirmed() {
        if (refuseBlocked("save")) {
            return false;
        }
        UUID opId = beginOperation("SAVE_ASYNC", null, null, null, null);
        if (opId == null) {
            return false;
        }
        if (!markOperationProcessing(opId)) {
            unknownOperation(opId, "PROCESSING_FAILED");
            return false;
        }
        long generation = stateGeneration.get();
        long seq = saveSeq.incrementAndGet();
        List<EscrowRow> snapshot = snapshotOpenRows();
        if (generation != stateGeneration.get() || isWriteBlocked()) {
            unknownOperation(opId, "GENERATION_CHANGED");
            return false;
        }
        try {
            asyncRunner.accept(
                    () -> {
                        if (!writeSnapshot(seq, snapshot, generation)) {
                            unknownOperation(opId, "SAVE_FAILED");
                            return;
                        }
                        if (!confirmOperation(opId)) {
                            unknownOperation(opId, "CONFIRM_FAILED");
                        }
                    });
        } catch (RuntimeException ex) {
            unknownOperation(opId, "SAVE_FAILED");
            return false;
        }
        return true;
    }

    /**
     * Synchronous confirmed save as its own operation. Returns false (never swallowed as success)
     * when refused, when the write fails, or when the generation changed; failures end the op
     * UNKNOWN and hold the store. This is the result boundary behind the public {@code void}
     * {@link #saveSync()}: exceptions from the write are converted to the UNKNOWN/hold result
     * here (logged by exception type only), never reported as a successful save.
     */
    boolean saveSyncConfirmed() {
        if (refuseBlocked("save")) {
            return false;
        }
        UUID opId = beginOperation("SAVE", null, null, null, null);
        if (opId == null) {
            return false;
        }
        if (!markOperationProcessing(opId)) {
            unknownOperation(opId, "PROCESSING_FAILED");
            return false;
        }
        if (!saveSyncForOperation(opId)) {
            unknownOperation(opId, "SAVE_FAILED");
            return false;
        }
        if (!confirmOperation(opId)) {
            unknownOperation(opId, "CONFIRM_FAILED");
            return false;
        }
        return true;
    }

    /**
     * Synchronous confirmed snapshot write joined to the caller's PROCESSING operation. Checks
     * the generation before snapshotting and again before the atomic replace. On any failure the
     * store is held immediately; the caller is responsible for journaling UNKNOWN (which also
     * holds). Returns the real write result — failures are never reported as success.
     */
    public boolean saveSyncForOperation(UUID opId) {
        if (opId == null
                || operationState(opId) != DeathEscrowOperationJournal.State.PROCESSING
                || !operationGenerationUnchanged(opId)) {
            holdStore("SAVE_REFUSED");
            return false;
        }
        long generation = stateGeneration.get();
        long seq = saveSeq.incrementAndGet();
        List<EscrowRow> snapshot = snapshotOpenRows();
        if (generation != stateGeneration.get() || isWriteBlocked()) {
            holdStore("GENERATION_CHANGED");
            refuseBlocked("save");
            return false;
        }
        boolean written = writeSnapshot(seq, snapshot, generation);
        if (!written) {
            holdStore("SAVE_FAILED");
        }
        return written;
    }

    /**
     * Durable rows to persist: OPEN rows only (§8.5 revised — PREPARED is journal/memory-only and
     * must never be written to {@code death-escrow.yml}; CLOSED rows are omitted as before, so
     * the yml format stays OPEN/CLOSED). A quarantined row therefore simply has no yml row until
     * publication writes it as OPEN; if an OPEN row already landed on disk, load-time quarantine
     * by its unconfirmed DEATH_CREATE op keeps it isolated.
     */
    private List<EscrowRow> snapshotOpenRows() {
        List<EscrowRow> rows = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() != DeathEscrow.Status.OPEN) {
                continue;
            }
            rows.add(
                    new EscrowRow(
                            escrow.escrowId(),
                            escrow.playerId(),
                            escrow.worldName(),
                            escrow.x(),
                            escrow.y(),
                            escrow.z(),
                            escrow.createdAtMs(),
                            escrow.expiresAtMs(),
                            escrow.status().name(),
                            encodeItems(escrow.items())));
        }
        return List.copyOf(rows);
    }

    /**
     * Writes one snapshot generation-checked (before building content and again immediately
     * before the atomic replace). Returns the real result: false on refusal, generation change
     * or I/O failure (logged by exception type only, never with file contents). No non-atomic
     * fallback exists.
     */
    private boolean writeSnapshot(long seq, List<EscrowRow> rows, long generation) {
        if (loadBlocked || generation != stateGeneration.get()) {
            refuseBlocked("save");
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        for (EscrowRow row : rows) {
            String base = "escrows." + row.escrowId();
            yaml.set(base + ".player", row.playerId().toString());
            yaml.set(base + ".world", row.worldName());
            yaml.set(base + ".x", row.x());
            yaml.set(base + ".y", row.y());
            yaml.set(base + ".z", row.z());
            yaml.set(base + ".created", row.createdAtMs());
            yaml.set(base + ".expires", row.expiresAtMs());
            yaml.set(base + ".status", row.statusName());
            yaml.set(base + ".items-bytes", row.itemBytes());
        }
        try {
            String content = yaml.saveToString();
            if (content == null || content.isBlank()) {
                content = "{}\n";
            }
            if (loadBlocked || generation != stateGeneration.get()) {
                refuseBlocked("save");
                return false;
            }
            return writeTextIfNewer(storePath, seq, lastWrittenSeq, writeLock, content, atomicMover());
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to save death escrow (" + ex.getClass().getSimpleName() + ")");
            return false;
        }
    }

    /** Moves {@code tmp} onto {@code target}; production uses a true atomic move only. */
    @FunctionalInterface
    interface AtomicMover {
        void move(Path tmp, Path target) throws IOException;
    }

    private static final AtomicMover PRODUCTION_MOVER =
            (tmp, dest) ->
                    Files.move(
                            tmp,
                            dest,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);

    static boolean writeTextIfNewer(
            Path target, long seq, long[] lastWrittenSeq, Object writeLock, String content)
            throws IOException {
        return writeTextIfNewer(target, seq, lastWrittenSeq, writeLock, content, PRODUCTION_MOVER);
    }

    /**
     * Writes via a sibling temp file and an atomic move. When the atomic move is unsupported or
     * otherwise fails, the failure is propagated and the target is left untouched — there is
     * deliberately no non-atomic overwrite fallback, and {@code lastWrittenSeq} is not advanced
     * so the same sequence may be retried.
     */
    static boolean writeTextIfNewer(
            Path target,
            long seq,
            long[] lastWrittenSeq,
            Object writeLock,
            String content,
            AtomicMover mover)
            throws IOException {
        synchronized (writeLock) {
            if (seq <= lastWrittenSeq[0]) {
                return false;
            }
            Path parent = target.getParent();
            if (parent != null && !Files.exists(parent)) {
                Files.createDirectories(parent);
            }
            Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
            try {
                // P2-10: force the temp file to storage before the atomic move so a crash cannot
                // rename a zero-filled/unflushed snapshot over the last good ledger.
                byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
                try (FileChannel channel =
                        FileChannel.open(
                                tmp,
                                java.nio.file.StandardOpenOption.CREATE,
                                java.nio.file.StandardOpenOption.WRITE,
                                java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
                    ByteBuffer buffer = ByteBuffer.wrap(contentBytes);
                    while (buffer.hasRemaining()) {
                        channel.write(buffer);
                    }
                    channel.force(true);
                }
                mover.move(tmp, target);
                syncParentDirectoryBestEffort(target.getParent());
            } catch (IOException | RuntimeException ex) {
                deleteQuietly(tmp);
                throw ex;
            }
            lastWrittenSeq[0] = seq;
            return true;
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) {
            // Best effort: a leftover temp file is preferable to masking the real failure.
        }
    }

    /**
     * Best-effort fsync of the parent directory after the atomic rename (P2-10). Platforms that
     * reject directory force keep the temp-file force as the durability gate; failures are ignored
     * here because the rename already succeeded and must not be reported as a failed save.
     */
    private static void syncParentDirectoryBestEffort(Path parent) {
        if (parent == null) {
            return;
        }
        try (FileChannel dirChannel =
                FileChannel.open(parent, java.nio.file.StandardOpenOption.READ)) {
            dirChannel.force(true);
        } catch (IOException | RuntimeException ignored) {
            // Best effort only (e.g. Windows rejects directory handles).
        }
    }

    private void load() {
        byId.clear();
        openByPlayer.clear();
        preparedByPlayer.clear();
        loadBlocked = false;
        loadIssue = null;
        sourceSha256 = null;
        sourceSize = -1L;
        // B-271 §8.5: a degraded ops journal or any UNKNOWN leftover (including PROCESSING ops
        // converted to UNKNOWN at journal load) holds this store from the first read on.
        writeHeld =
                operationJournal != null
                        && (operationJournal.isDegraded() || operationJournal.hasUnknown());
        heldReason = writeHeld ? "JOURNAL_AT_LOAD" : null;
        if (!Files.exists(storePath)) {
            // §3.4 strict first-run (B-271 revised): a missing ledger is a normal first run ONLY
            // when no existing generation can be confirmed absent. Journal records/history (or a
            // journal that cannot even be confirmed) prove a generation existed and disappeared:
            // degrade fail-closed — no new saves and no automatic OPEN resurrection.
            if (hasHistoryWithoutLedger()) {
                markLoadBlocked(
                        "death-escrow.yml is missing but operation journal history exists", null);
            } else if (!operationJournal.initializeDurable()) {
                // §8.1 genuine first run: the INIT meta record + existence marker must be durable
                // (force + read-back + parent sync) before this run may be treated as writable.
                // Failure fails closed instead of publishing an apparently clean first run.
                markLoadBlocked("first-run operation journal initialization is not durable", null);
            }
            return;
        }
        // §8.1 startup/public gate (Dot改訂): pair the canonical ledger with its operation journal
        // BEFORE any OPEN row is published. A degraded journal, a generation mismatch, or a
        // missing journal file beside an existing ledger (provenance-unknown loss — including a
        // pre-journal legacy ledger) fails the gate: the journal is degraded without recreating
        // it empty, validated OPEN rows are quarantined as PREPARED diagnostics below (never
        // published as collectible OPEN), and every save/settlement/effect is refused while safe
        // diagnostic reads (preparedFor / loadIssue / isOpsDegraded) stay available.
        boolean gateFailed = operationJournal.isDegraded();
        String gateIssue = gateFailed ? "operation journal degraded at load" : null;
        if (!operationJournal.fileExistedAtLoad()) {
            if (!gateFailed) {
                operationJournal.degradeForMissingJournal();
            }
            gateFailed = true;
            if (gateIssue == null) {
                gateIssue = "existing death-escrow.yml without operation journal (provenance unknown)";
            }
        } else if (!gateFailed && operationJournal.hasGenerationMismatch(stateGeneration.get())) {
            operationJournal.degradeWithReason("generation mismatch between ledger and operation journal");
            gateFailed = true;
            gateIssue = "operation journal generation mismatch";
        }
        byte[] rawBytes;
        try {
            rawBytes = Files.readAllBytes(storePath);
        } catch (IOException | RuntimeException ex) {
            markLoadBlocked("failed to read death-escrow.yml", ex);
            return;
        }
        sourceSize = rawBytes.length;
        sourceSha256 = sha256Hex(rawBytes);
        String raw;
        try {
            raw = decodeUtf8Strict(rawBytes);
        } catch (CharacterCodingException ex) {
            markLoadBlocked("death-escrow.yml is not valid UTF-8", ex);
            return;
        }
        if (raw.isBlank()) {
            markLoadBlocked("existing death-escrow.yml is empty", null);
            return;
        }
        boolean duplicateKeys = containsDuplicateOrCollidingKey(raw);
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(raw);
        } catch (InvalidConfigurationException | RuntimeException ex) {
            markLoadBlocked("failed to parse death-escrow.yml", ex);
            return;
        }
        Set<String> rootKeys = yaml.getKeys(false);
        if (rootKeys.isEmpty()) {
            if (!raw.trim().equals("{}")) {
                markLoadBlocked(
                        "death-escrow.yml has no root keys but is not the normal empty {}",
                        null);
            } else if (Files.exists(storePath.resolveSibling(storeFileName() + ".tmp"))) {
                // §8.1: even a normal empty ledger is a midway generation switch when its
                // snapshot temp file remains — degrade instead of treating it as clean.
                markLoadBlocked("interrupted snapshot temp file remains", null);
            } else if (gateFailed) {
                // §8.1 gate: the empty ledger itself is intact, but its journal pair failed —
                // degrade via the journal flag (already set) and surface the fixed reason.
                loadIssue = gateIssue;
            }
            return;
        }
        int rejected = 0;
        String firstIssue = null;
        if (duplicateKeys) {
            rejected++;
            firstIssue = "duplicate or colliding key";
        }
        for (String key : rootKeys) {
            if (!"escrows".equals(key)) {
                rejected++;
                if (firstIssue == null) {
                    firstIssue = "unknown root key";
                }
            }
        }
        if (!yaml.contains("escrows")) {
            markLoadBlocked(
                    "death-escrow.yml is missing the required escrows section"
                            + (firstIssue != null ? " (" + firstIssue + ")" : ""),
                    null);
            return;
        }
        if (!yaml.isConfigurationSection("escrows")) {
            markLoadBlocked("death-escrow.yml escrows is not a section", null);
            return;
        }
        ConfigurationSection root = yaml.getConfigurationSection("escrows");
        // Validate into temporary maps first; nothing is published until every row has been
        // checked, so a half-loaded state is never visible to readers.
        Map<UUID, DeathEscrow> tempById = new LinkedHashMap<>();
        Map<UUID, DeathEscrow> tempOpenByPlayer = new LinkedHashMap<>();
        Map<UUID, DeathEscrow> tempPreparedByPlayer = new LinkedHashMap<>();
        Set<UUID> seenRowIds = new HashSet<>();
        // §8.1 startup gate: a snapshot temp file left beside the ledger means a generation
        // switch was interrupted mid-write (forced tmp, never atomically renamed). That is a
        // degraded generation, not a clean one: block writes and keep the ledger byte-identical
        // (the temp is never renamed over the ledger at load either).
        boolean snapshotTmpRemains =
                Files.exists(storePath.resolveSibling(storeFileName() + ".tmp"));
        if (snapshotTmpRemains) {
            rejected++;
            firstIssue = "interrupted snapshot temp file remains";
        }
        for (String idStr : root.getKeys(false)) {
            try {
                UUID id = parseUuid(idStr);
                if (!seenRowIds.add(id)) {
                    throw new IllegalArgumentException("duplicate escrow id");
                }
                ConfigurationSection sec = root.getConfigurationSection(idStr);
                if (sec == null) {
                    throw new IllegalArgumentException("escrow row is not a section");
                }
                Object statusRawValue = sec.get("status");
                if (!(statusRawValue instanceof String statusRaw) || statusRaw.isBlank()) {
                    throw new IllegalArgumentException("missing status");
                }
                DeathEscrow.Status status;
                if ("OPEN".equals(statusRaw)) {
                    status = DeathEscrow.Status.OPEN;
                } else if ("CLOSED".equals(statusRaw)) {
                    // §8.5 revised: death-escrow.yml is OPEN/CLOSED only. A PREPARED status in
                    // yml is not a writable format (§3.4 row check), so it falls into "unknown
                    // status" below and the row is rejected (loadBlocked, original preserved).
                    status = DeathEscrow.Status.CLOSED;
                } else {
                    throw new IllegalArgumentException("unknown status");
                }
                // §3.4: EVERY row — CLOSED included — is validated below (known keys, key UUID,
                // section shape, player/world/coordinate/time types and values, strict items
                // decode). A CLOSED row is excluded from user processing only after it passes
                // that validation and is tied to no unconfirmed operation (see below); unknown
                // keys, invalid values and retained rows are never silently hidden.
                for (String key : sec.getKeys(false)) {
                    if (!KNOWN_ROW_KEYS.contains(key)) {
                        throw new IllegalArgumentException("unknown escrow key");
                    }
                }
                Object playerRaw = sec.get("player");
                if (!(playerRaw instanceof String playerStr) || playerStr.isBlank()) {
                    throw new IllegalArgumentException("missing or invalid player");
                }
                UUID playerId = parseUuid(playerStr);
                if (status == DeathEscrow.Status.OPEN
                        && (tempOpenByPlayer.containsKey(playerId)
                                || tempPreparedByPlayer.containsKey(playerId))) {
                    throw new IllegalArgumentException("duplicate open escrow for player");
                }
                if (tempById.containsKey(id)) {
                    throw new IllegalArgumentException("duplicate escrow id");
                }
                Object worldRaw = sec.get("world");
                if (!(worldRaw instanceof String world) || world.isBlank()) {
                    throw new IllegalArgumentException("missing or invalid world");
                }
                double x = requireDouble(sec, "x");
                double y = requireDouble(sec, "y");
                double z = requireDouble(sec, "z");
                if (Math.abs(x) > MAX_ABS_XZ || Math.abs(z) > MAX_ABS_XZ || Math.abs(y) > MAX_ABS_Y) {
                    throw new IllegalArgumentException("coordinate out of range");
                }
                long created = requireLong(sec, "created");
                long expires = requireLong(sec, "expires");
                if (created < 0L || expires < created) {
                    throw new IllegalArgumentException("invalid created/expires range");
                }
                List<ItemStack> items = decodeItemsStrict(sec);
                if (status == DeathEscrow.Status.CLOSED) {
                    // Normal old-format CLOSED, fully validated above and tied to no
                    // indeterminate operation or reconciliation history: excluded from maps
                    // (never listed/paid/collected/expired) exactly as before. A CLOSED row
                    // tied to an unconfirmed DEATH_CREATE or any UNKNOWN op for this escrow is
                    // retained evidence instead — reject the row so the load blocks with the
                    // original preserved rather than hiding it.
                    if (hasUnconfirmedCreate(id)
                            || operationJournal.hasUnknownForEscrow(null, id)) {
                        throw new IllegalArgumentException(
                                "CLOSED row retained by unconfirmed operation");
                    }
                    continue;
                }
                // §8.5 revised (supersedes P2-7 UNKNOWN-only check): the journal was read first
                // and leftovers normalized to UNKNOWN. An OPEN disk row whose DEATH_CREATE op
                // exists but never reached durable CONFIRMED — interrupted both-sides-saved
                // before parent CONFIRMED, PROCESSING/UNKNOWN leftover, or a publish whose
                // read-back failed — is quarantined in memory until same-op/generation
                // both-ledger protection, death-side ownership transfer/effective result and the
                // parent's durable CONFIRMED all match. It is never rewritten in yml (no
                // PREPARED format); this memory demotion + the unconfirmed-create checks in
                // openFor/settlement paths keep it out of listing, payment, collection and
                // expiry. OPEN rows under a CONFIRMED create load normally. Dot改訂 §8.1: when
                // the startup gate failed (journal degraded/missing/mismatched beside this
                // ledger), even validated OPEN rows — including pre-journal legacy rows with no
                // create record — are quarantined the same way instead of being auto-normalized:
                // canonical-only publication is one-sided publication and stays prohibited until
                // authoritative reconciliation. They remain diagnostic-readable via preparedFor.
                // Savant P3-adjacent: an OPEN row tied to ANY UNKNOWN op for the escrow (e.g. a
                // joined close that went UNKNOWN after delivery) is quarantined the same way,
                // mirroring the CLOSED-retention check above — never resurrected as OPEN.
                DeathEscrow.Status effectiveStatus = status;
                if (status == DeathEscrow.Status.OPEN
                        && (gateFailed
                                || hasUnconfirmedCreate(id)
                                || (operationJournal != null
                                        && operationJournal.hasUnknownForEscrow(null, id)))) {
                    effectiveStatus = DeathEscrow.Status.PREPARED;
                    logger.warning(
                            "Quarantining death escrow row published under an unconfirmed create operation");
                }
                DeathEscrow escrow =
                        new DeathEscrow(
                                id, playerId, world, x, y, z, created, expires, items, effectiveStatus);
                tempById.put(id, escrow);
                if (effectiveStatus == DeathEscrow.Status.PREPARED) {
                    tempPreparedByPlayer.put(playerId, escrow);
                } else {
                    tempOpenByPlayer.put(playerId, escrow);
                }
            } catch (RuntimeException ex) {
                rejected++;
                String safeIssue =
                        ex instanceof IllegalArgumentException && ex.getMessage() != null
                                ? ex.getMessage()
                                : "corrupt escrow row";
                if (firstIssue == null) {
                    firstIssue = safeIssue;
                }
                logger.log(Level.WARNING, "Skipping corrupt escrow row: " + safeIssue);
            }
        }
        byId.putAll(tempById);
        openByPlayer.putAll(tempOpenByPlayer);
        preparedByPlayer.putAll(tempPreparedByPlayer);
        if (rejected > 0) {
            markLoadBlocked(
                    "incomplete death escrow load: rejected=" + rejected + " first=" + firstIssue,
                    null);
        } else if (gateFailed && loadIssue == null) {
            // §8.1 gate failure with fully validated rows: writes are refused via the degraded
            // journal flag; surface the fixed gate reason as the diagnostic load issue.
            loadIssue = gateIssue;
        }
    }

    /**
     * §3.4 strict first-run evidence check used only when {@code death-escrow.yml} is absent:
     * true when the operation journal is degraded (including a fragment/marker loss), holds any
     * record beyond the durable INIT meta record, exists as a file beyond that INIT-only journal,
     * its existence marker remains without the INIT journal, a preserved {@code .corrupt-*}
     * sibling of the ledger exists — or when that absence cannot be confirmed (existing parent
     * directory cannot be listed). A verified first run (no journal file or INIT-only journal, no
     * other records, no corrupt siblings/temp, listable parent) returns false.
     */
    private boolean hasHistoryWithoutLedger() {
        if (operationJournal == null) {
            return true;
        }
        if (operationJournal.isDegraded()) {
            return true;
        }
        boolean initOnly = operationJournal.hasOnlyInitializationRecord();
        if (operationJournal.size() > 0 && !initOnly) {
            return true;
        }
        try {
            if (Files.exists(operationJournal.path()) && !initOnly) {
                return true;
            }
        } catch (RuntimeException ignored) {
            return true;
        }
        try {
            if (Files.exists(operationJournal.markerPath()) && !initOnly) {
                return true;
            }
        } catch (RuntimeException ignored) {
            return true;
        }
        // §8.1: a snapshot temp file without the ledger is an interrupted generation switch,
        // not a verified first run.
        try {
            if (Files.exists(storePath.resolveSibling(storeFileName() + ".tmp"))) {
                return true;
            }
        } catch (RuntimeException ignored) {
            return true;
        }
        Path parent = storePath.getParent();
        if (parent == null || !Files.exists(parent)) {
            return false;
        }
        String prefix = storeFileName() + ".corrupt-";
        try (var stream = Files.list(parent)) {
            return stream.anyMatch(
                    candidate ->
                            candidate.getFileName() != null
                                    && candidate.getFileName().toString().startsWith(prefix));
        } catch (IOException | RuntimeException ex) {
            // Existence of a prior generation cannot be confirmed: fail closed (§3.4).
            return true;
        }
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw.trim());
        } catch (RuntimeException ex) {
            // Deliberately drops the parser message (it echoes the raw value) from logs.
            throw new IllegalArgumentException("invalid uuid");
        }
    }

    private static double requireDouble(ConfigurationSection sec, String key) {
        Object value = sec.get(key);
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) {
            throw new IllegalArgumentException("missing or non-numeric " + key);
        }
        return number.doubleValue();
    }

    private static long requireLong(ConfigurationSection sec, String key) {
        Object value = sec.get(key);
        if (!(value instanceof Number number)) {
            throw new IllegalArgumentException("missing or non-numeric " + key);
        }
        if (value instanceof BigInteger big) {
            try {
                return big.longValueExact();
            } catch (ArithmeticException ex) {
                throw new IllegalArgumentException("numeric " + key + " out of range");
            }
        }
        if (value instanceof Double || value instanceof Float) {
            double d = number.doubleValue();
            if (!Double.isFinite(d) || d != Math.rint(d) || d < Long.MIN_VALUE || d > Long.MAX_VALUE) {
                throw new IllegalArgumentException("non-integral or out-of-range " + key);
            }
        }
        return number.longValue();
    }

    private static List<ItemStack> decodeItemsStrict(ConfigurationSection sec) {
        boolean hasBytes = sec.contains("items-bytes");
        boolean hasLegacy = sec.contains("items");
        if (hasBytes && hasLegacy) {
            // Both encodings present: their precedence is unknowable, so the row is incomplete
            // rather than silently keeping one side and losing the other on the next save.
            throw new IllegalArgumentException("both items-bytes and legacy items present");
        }
        if (hasBytes) {
            Object rawItems = sec.get("items-bytes");
            if (!(rawItems instanceof List<?> list)) {
                throw new IllegalArgumentException("items-bytes is not a list");
            }
            List<ItemStack> items = new ArrayList<>();
            for (Object element : list) {
                if (element == null) {
                    throw new IllegalArgumentException("null items-bytes entry");
                }
                if (!(element instanceof String row)) {
                    throw new IllegalArgumentException("non-string items-bytes entry");
                }
                if (row.isBlank()) {
                    items.add(null);
                    continue;
                }
                ItemStack stack;
                try {
                    stack = ItemStack.deserializeBytes(Base64.getDecoder().decode(row));
                } catch (RuntimeException ex) {
                    // Generic message only: decoder exceptions can echo the raw entry.
                    throw new IllegalArgumentException("failed to decode items-bytes entry");
                }
                if (DeathKeepPricing.isEmpty(stack)) {
                    throw new IllegalArgumentException("undecodable items-bytes entry");
                }
                items.add(stack);
            }
            return items;
        }
        if (hasLegacy) {
            Object rawItems = sec.get("items");
            if (!(rawItems instanceof List<?> list)) {
                throw new IllegalArgumentException("legacy items is not a list");
            }
            List<ItemStack> items = new ArrayList<>();
            for (Object element : list) {
                if (element == null) {
                    items.add(null);
                } else if (element instanceof Map<?, ?> map) {
                    validateLegacyItemMap(map);
                    ItemStack stack;
                    try {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> typedMap = (Map<String, Object>) map;
                        stack = ItemStack.deserialize(typedMap);
                    } catch (RuntimeException ex) {
                        throw new IllegalArgumentException("failed to decode legacy items entry");
                    }
                    if (DeathKeepPricing.isEmpty(stack)) {
                        throw new IllegalArgumentException("undecodable legacy items entry");
                    }
                    items.add(stack);
                } else {
                    throw new IllegalArgumentException("unsupported legacy items entry");
                }
            }
            return items;
        }
        throw new IllegalArgumentException("missing items-bytes/items");
    }

    /** Rejects nested legacy-item shapes that {@code ItemStack.deserialize} would silently mangle. */
    private static void validateLegacyItemMap(Map<?, ?> map) {
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                throw new IllegalArgumentException("non-string legacy items key");
            }
        }
        Object type = map.get("type");
        if (type != null) {
            if (!(type instanceof String typeName)) {
                throw new IllegalArgumentException("invalid legacy items type");
            }
            try {
                if (org.bukkit.Material.valueOf(typeName).isAir()) {
                    throw new IllegalArgumentException("invalid legacy items type");
                }
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("invalid legacy items type");
            }
        }
        Object amount = map.get("amount");
        if (amount != null) {
            if (!(amount instanceof Number number)
                    || !Double.isFinite(number.doubleValue())
                    || number.doubleValue() != Math.rint(number.doubleValue())
                    || number.doubleValue() <= 0.0) {
                throw new IllegalArgumentException("invalid legacy items amount");
            }
        }
        Object meta = map.get("meta");
        if (meta != null && !(meta instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("invalid legacy items meta");
        }
    }

    private void markLoadBlocked(String reason, Throwable cause) {
        if (loadBlocked) {
            return;
        }
        loadBlocked = true;
        loadIssue = reason;
        stateGeneration.incrementAndGet();
        Path backup = copyCorruptBestEffort();
        String fileName = storeFileName();
        String message =
                "Blocking death escrow writes after incomplete load of "
                        + fileName
                        + ": "
                        + reason
                        + (backup != null
                                ? " (verified preserved copy: " + backup.getFileName() + ")"
                                : " (no verified preserved copy)");
        // Only the exception type is logged: parser/decoder messages can echo file contents.
        logger.log(
                Level.SEVERE,
                message + (cause != null ? " cause=" + cause.getClass().getSimpleName() : ""));
    }

    private String storeFileName() {
        return storePath.getFileName() == null
                ? "death-escrow.yml"
                : storePath.getFileName().toString();
    }

    /**
     * Copies the exact source generation read at load to a new {@code .corrupt-<epochMillis>}
     * sibling without ever overwriting an existing file, then verifies size and SHA-256 of both
     * the copy and the (still unchanged) source. Any mismatch, symlink, generation change or
     * I/O failure yields {@code null} (not a verified copy) while the write block stays in place.
     * Logs contain no file contents or player identifiers.
     */
    private Path copyCorruptBestEffort() {
        String expectedSha = sourceSha256;
        long expectedSize = sourceSize;
        if (expectedSha == null || expectedSize < 0L) {
            return null;
        }
        try {
            if (Files.isSymbolicLink(storePath)
                    || !Files.isRegularFile(storePath, LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            if (!sourceMatchesGeneration(expectedSha, expectedSize)) {
                return null;
            }
            long ts = System.currentTimeMillis();
            for (int attempt = 0; attempt < 100; attempt++) {
                String suffix = attempt == 0 ? "" : "-" + attempt;
                Path backup =
                        storePath.resolveSibling(storeFileName() + ".corrupt-" + ts + suffix);
                try {
                    Files.copy(storePath, backup);
                } catch (FileAlreadyExistsException exists) {
                    continue;
                }
                byte[] copyBytes = Files.readAllBytes(backup);
                boolean verified =
                        !Files.isSymbolicLink(backup)
                                && Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)
                                && copyBytes.length == expectedSize
                                && sha256Hex(copyBytes).equals(expectedSha)
                                && sourceMatchesGeneration(expectedSha, expectedSize);
                if (verified) {
                    return backup;
                }
                deleteQuietly(backup);
                logger.warning(
                        "Preserved death escrow copy failed verification for " + storeFileName());
                return null;
            }
            return null;
        } catch (IOException | RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "Failed to preserve corrupt death-escrow.yml copy ("
                            + ex.getClass().getSimpleName()
                            + ")");
            return null;
        }
    }

    private boolean sourceMatchesGeneration(String expectedSha, long expectedSize) throws IOException {
        byte[] current = Files.readAllBytes(storePath);
        return current.length == expectedSize && sha256Hex(current).equals(expectedSha);
    }

    private static String decodeUtf8Strict(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /**
     * Raw-text duplicate/collision scan over mapping keys. The YAML parser silently keeps only
     * the last value for a repeated key, so duplicates (and keys colliding after normalization:
     * UUID letter case, integer leading zeros, quoting) must be detected on the raw text before
     * the parsed tree is compacted. Sequence items (for example legacy {@code items} maps) each
     * get a fresh key set, so legitimately repeated keys in different items do not collide.
     */
    static boolean containsDuplicateOrCollidingKey(String raw) {
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        Deque<KeyFrame> stack = new ArrayDeque<>();
        stack.push(new KeyFrame(0, false));
        for (String line : raw.split("\\r\\n|\\r|\\n", -1)) {
            if (line.isBlank()) {
                continue;
            }
            int indent = 0;
            while (indent < line.length() && line.charAt(indent) == ' ') {
                indent++;
            }
            if (indent < line.length() && line.charAt(indent) == '\t') {
                continue;
            }
            String content = line.substring(indent);
            if (content.startsWith("#")) {
                continue;
            }
            if (content.equals("...")) {
                continue;
            }
            if (content.equals("---") || content.startsWith("--- ")) {
                content = content.substring(3).trim();
                if (content.isEmpty()) {
                    continue;
                }
            }
            boolean dash = content.equals("-") || content.startsWith("- ");
            if (dash) {
                int restOffset = 1;
                while (restOffset < content.length() && content.charAt(restOffset) == ' ') {
                    restOffset++;
                }
                String rest = content.substring(restOffset).trim();
                int effectiveIndent = indent + restOffset;
                while (!stack.isEmpty()
                        && (stack.peek().indent > effectiveIndent
                                || (stack.peek().sequenceItem
                                        && stack.peek().indent == effectiveIndent))) {
                    stack.pop();
                }
                if (stack.isEmpty()) {
                    stack.push(new KeyFrame(0, false));
                }
                if (rest.isEmpty() || rest.startsWith("#")) {
                    stack.push(new KeyFrame(effectiveIndent, true));
                    continue;
                }
                String key = mappingKey(rest);
                if (key != null) {
                    KeyFrame item = new KeyFrame(effectiveIndent, true);
                    stack.push(item);
                    item.keys.add(normalizeKey(key));
                    String value = mappingValue(rest);
                    if (value != null && flowHasDuplicate(value)) {
                        return true;
                    }
                } else if (flowHasDuplicate(rest)) {
                    return true;
                }
                continue;
            }
            String key = mappingKey(content);
            if (key == null) {
                if (flowHasDuplicate(content)) {
                    return true;
                }
                continue;
            }
            while (!stack.isEmpty() && stack.peek().indent > indent) {
                stack.pop();
            }
            if (stack.isEmpty()) {
                stack.push(new KeyFrame(indent, false));
            }
            if (stack.peek().indent < indent) {
                stack.push(new KeyFrame(indent, false));
            }
            if (!stack.peek().keys.add(normalizeKey(key))) {
                return true;
            }
            String value = mappingValue(content);
            if (value != null && flowHasDuplicate(value)) {
                return true;
            }
        }
        return false;
    }

    private static final class KeyFrame {
        private final int indent;
        private final boolean sequenceItem;
        private final Set<String> keys = new HashSet<>();

        private KeyFrame(int indent, boolean sequenceItem) {
            this.indent = indent;
            this.sequenceItem = sequenceItem;
        }
    }

    /** Key at the first top-level mapping colon of {@code content}, or {@code null} if none. */
    private static String mappingKey(String content) {
        int colon = mappingColonIndex(content);
        if (colon < 0) {
            return null;
        }
        String rawKey = content.substring(0, colon).trim();
        return rawKey.isEmpty() ? null : unquoteKey(rawKey);
    }

    private static String mappingValue(String content) {
        int colon = mappingColonIndex(content);
        if (colon < 0 || colon + 1 >= content.length()) {
            return "";
        }
        return content.substring(colon + 1).trim();
    }

    private static int mappingColonIndex(String content) {
        boolean inSingle = false;
        boolean inDouble = false;
        int depth = 0;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (inDouble) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (inSingle) {
                if (c == '\'') {
                    inSingle = false;
                }
                continue;
            }
            switch (c) {
                case '"' -> inDouble = true;
                case '\'' -> inSingle = true;
                case '{', '[' -> depth++;
                case '}', ']' -> depth = Math.max(0, depth - 1);
                case ':' -> {
                    if (depth == 0
                            && (i + 1 >= content.length() || content.charAt(i + 1) == ' ')) {
                        return i;
                    }
                }
                default -> {
                    // Plain scalar content.
                }
            }
        }
        return -1;
    }

    private static String unquoteKey(String rawKey) {
        if (rawKey.length() >= 2
                && ((rawKey.startsWith("\"") && rawKey.endsWith("\""))
                        || (rawKey.startsWith("'") && rawKey.endsWith("'")))) {
            String inner = rawKey.substring(1, rawKey.length() - 1);
            return rawKey.startsWith("\"")
                    ? inner.replace("\\\"", "\"").replace("\\\\", "\\")
                    : inner;
        }
        return rawKey;
    }

    /**
     * Normalizes a mapping key for collision detection: parsed UUIDs compare canonically (letter
     * case/dash variants collide), integer keys compare without leading zeros, everything else
     * compares case-insensitively.
     */
    private static String normalizeKey(String rawKey) {
        String key = unquoteKey(rawKey.trim());
        try {
            return UUID.fromString(key).toString();
        } catch (RuntimeException ignored) {
            // Not a UUID: fall through to the generic normalizations.
        }
        boolean digits = !key.isEmpty();
        int start = key.startsWith("-") ? 1 : 0;
        if (start >= key.length()) {
            digits = false;
        }
        for (int i = start; digits && i < key.length(); i++) {
            digits = Character.isDigit(key.charAt(i));
        }
        if (digits) {
            int firstNonZero = start;
            while (firstNonZero < key.length() - 1 && key.charAt(firstNonZero) == '0') {
                firstNonZero++;
            }
            String stripped = key.substring(firstNonZero);
            boolean negative = start == 1 && !stripped.equals("0");
            return negative ? "-" + stripped : stripped;
        }
        return key.toLowerCase(Locale.ROOT);
    }

    /**
     * Detects duplicate keys inside flow mappings ({@code {a: 1, a: 2}}) anywhere in {@code text},
     * including mappings nested in flow sequences. Block-style keys are handled by the caller.
     */
    private static boolean flowHasDuplicate(String text) {
        if (text == null || !text.contains("{")) {
            return false;
        }
        Deque<FlowFrame> stack = new ArrayDeque<>();
        int i = 0;
        int len = text.length();
        while (i < len) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || c == ',') {
                i++;
                continue;
            }
            if (c == '{') {
                stack.push(new FlowFrame(true));
                i++;
                continue;
            }
            if (c == '[') {
                stack.push(new FlowFrame(false));
                i++;
                continue;
            }
            if (c == '}' || c == ']') {
                if (!stack.isEmpty()) {
                    stack.pop();
                }
                if (!stack.isEmpty() && stack.peek().mapping) {
                    stack.peek().expectingKey = true;
                }
                i++;
                continue;
            }
            if (c == ':') {
                if (!stack.isEmpty() && stack.peek().mapping) {
                    stack.peek().expectingKey = false;
                }
                i++;
                continue;
            }
            if (c == '#') {
                break;
            }
            // Scalar token (plain or quoted), up to the next structural character.
            StringBuilder token = new StringBuilder();
            if (c == '"' || c == '\'') {
                char quote = c;
                i++;
                while (i < len) {
                    char t = text.charAt(i);
                    if (quote == '"' && t == '\\' && i + 1 < len) {
                        token.append(text.charAt(i + 1));
                        i += 2;
                        continue;
                    }
                    if (t == quote) {
                        i++;
                        break;
                    }
                    token.append(t);
                    i++;
                }
            } else {
                while (i < len && ",:{}[]#".indexOf(text.charAt(i)) < 0) {
                    token.append(text.charAt(i));
                    i++;
                }
            }
            String scalar = token.toString().trim();
            if (!scalar.isEmpty()
                    && !stack.isEmpty()
                    && stack.peek().mapping
                    && stack.peek().expectingKey) {
                if (!stack.peek().keys.add(normalizeKey(scalar))) {
                    return true;
                }
                stack.peek().expectingKey = false;
            } else if (!stack.isEmpty() && stack.peek().mapping) {
                stack.peek().expectingKey = true;
            }
        }
        return false;
    }

    private static final class FlowFrame {
        private final boolean mapping;
        private boolean expectingKey = true;
        private final Set<String> keys = new HashSet<>();

        private FlowFrame(boolean mapping) {
            this.mapping = mapping;
        }
    }

    static List<String> encodeItems(List<ItemStack> items) {
        List<String> encoded = new ArrayList<>();
        for (ItemStack stack : items) {
            if (DeathKeepPricing.isEmpty(stack)) {
                encoded.add("");
                continue;
            }
            encoded.add(Base64.getEncoder().encodeToString(stack.serializeAsBytes()));
        }
        return encoded;
    }

    static List<ItemStack> decodeItems(ConfigurationSection sec) {
        List<ItemStack> items = new ArrayList<>();
        if (sec.contains("items-bytes")) {
            for (String row : sec.getStringList("items-bytes")) {
                if (row == null || row.isBlank()) {
                    items.add(null);
                    continue;
                }
                try {
                    items.add(ItemStack.deserializeBytes(Base64.getDecoder().decode(row)));
                } catch (RuntimeException ex) {
                    items.add(null);
                }
            }
            return items;
        }
        List<?> rawItems = sec.getList("items");
        if (rawItems == null) {
            return items;
        }
        for (Object o : rawItems) {
            if (o == null) {
                items.add(null);
            } else if (o instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                ItemStack stack = ItemStack.deserialize((Map<String, Object>) map);
                items.add(stack);
            }
        }
        return items;
    }

    private World resolveWorld(String worldName) {
        Function<String, World> seam = worldResolverForTest;
        if (seam != null) {
            try {
                return seam.apply(worldName);
            } catch (RuntimeException | LinkageError ignored) {
                return null;
            }
        }
        try {
            World named = Bukkit.getWorld(worldName);
            if (named != null) {
                return named;
            }
            for (World world : Bukkit.getWorlds()) {
                if (DeathCoordMessages.worldDisplayName(world).equals(worldName)) {
                    return world;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            // No server (headless tests) or unavailable world registry: treat as unknown world.
        }
        return null;
    }
}
