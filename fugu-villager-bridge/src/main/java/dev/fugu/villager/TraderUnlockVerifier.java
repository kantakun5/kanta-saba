package dev.fugu.villager;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.codec.Sha256;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Face-to-face NPC unlock verification (B-238 design §5.2): records a {@code CORE_PENDING}
 * encounter row, then delegates to {@link TraderStateService#unlockTraderAsync} whose single Core
 * TX separates {@code NEWLY_UNLOCKED} from {@code ALREADY_UNLOCKED} and appends the V15 durable
 * encounter result. On response loss the same encounter id is read back through
 * {@link TraderStateService#findEncounterResultAsync}; when the Core result cannot be confirmed
 * the local row stays {@code CORE_UNKNOWN} with a {@code NULL} outcome — an outcome is never
 * inferred from existing unlock state, and a later encounter never overwrites the first row.
 */
public final class TraderUnlockVerifier implements AutoCloseable {

    public static final double MAX_DISTANCE = 6.0;

    /** Facts sampled on the main thread at encounter time (design §5.2 reception checks). */
    public record EncounterRequest(
            UUID playerId,
            String traderId,
            UUID npcEntityUuid,
            long npcRegGen,
            long connectionEpoch,
            String worldName,
            double x,
            double y,
            double z,
            double distance,
            boolean npcAlive,
            boolean sameWorld) {}

    private final EquipmentOrderStore store;
    private final TraderAuthorityStore authorityStore;
    private final Supplier<TraderStateService> stateSupplier;
    private final Logger logger;
    private final ExecutorService worker;

    public TraderUnlockVerifier(
            EquipmentOrderStore store,
            TraderAuthorityStore authorityStore,
            Supplier<TraderStateService> stateSupplier,
            Logger logger) {
        this.store = store;
        this.authorityStore = authorityStore;
        this.stateSupplier = stateSupplier;
        this.logger = logger == null ? Logger.getLogger(TraderUnlockVerifier.class.getName()) : logger;
        ThreadFactory factory =
                runnable -> {
                    Thread thread = new Thread(runnable, "trader-unlock-worker");
                    thread.setDaemon(true);
                    return thread;
                };
        this.worker = Executors.newSingleThreadExecutor(factory);
    }

    @Override
    public void close() {
        worker.shutdownNow();
    }

    /** Deterministic request fingerprint binding the sampled reception facts (design §3.6). */
    public static String requestFingerprint(EncounterRequest req) {
        return Sha256.hexOfUtf8(
                "encounter-v1|"
                        + req.playerId()
                        + "|"
                        + req.traderId()
                        + "|"
                        + req.npcEntityUuid()
                        + "|"
                        + req.npcRegGen()
                        + "|"
                        + req.connectionEpoch()
                        + "|"
                        + String.format(Locale.ROOT, "%.3f", req.distance())
                        + "|"
                        + (req.distance() <= MAX_DISTANCE)
                        + "|"
                        + req.npcAlive()
                        + "|"
                        + req.sameWorld());
    }

    /**
     * Runs one encounter. Returns the durable Core outcome when confirmed; an empty result means
     * the outcome remains {@code CORE_UNKNOWN} locally (repair happens through
     * {@link #recoverPendingAsync()} once Core answers again — never by inference).
     */
    public CompletableFuture<Optional<TraderStateService.EncounterOutcome>> verifyAsync(EncounterRequest req) {
        return CompletableFuture.supplyAsync(() -> verifySync(req), worker);
    }

    private Optional<TraderStateService.EncounterOutcome> verifySync(EncounterRequest req) {
        if (!req.npcAlive() || !req.sameWorld() || req.distance() > MAX_DISTANCE) {
            return Optional.of(TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION);
        }
        if (authorityStore != null
                && authorityStore
                        .findActive(req.traderId())
                        .filter(
                                row ->
                                        row.npcEntityUuid().equals(req.npcEntityUuid().toString())
                                                && row.regGen() == req.npcRegGen())
                        .isEmpty()) {
            return Optional.of(TraderStateService.EncounterOutcome.REJECTED_STALE_PRECONDITION);
        }
        String encounterId = UUID.randomUUID().toString();
        String fingerprint = requestFingerprint(req);
        long now = System.currentTimeMillis();
        try {
            store.insertEncounter(
                    new EquipmentOrderStore.EncounterRow(
                            encounterId,
                            req.playerId().toString(),
                            req.traderId(),
                            req.npcEntityUuid().toString(),
                            req.npcRegGen(),
                            req.connectionEpoch(),
                            fingerprint,
                            req.worldName() == null ? "" : req.worldName(),
                            req.x(),
                            req.y(),
                            req.z(),
                            "CORE_PENDING",
                            null,
                            now,
                            now));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "npc encounter persist failed id=" + encounterId, ex);
            return Optional.empty();
        }

        TraderStateService state = safeGet(stateSupplier);
        if (state == null) {
            markUnknown(encounterId);
            return Optional.empty();
        }
        TraderStateService.UnlockTraderRequest coreReq =
                new TraderStateService.UnlockTraderRequest(
                        encounterId,
                        new PlayerId(req.playerId().toString()),
                        req.traderId(),
                        req.npcEntityUuid().toString(),
                        req.npcRegGen(),
                        req.connectionEpoch(),
                        fingerprint);
        TraderStateService.UnlockTraderResult result;
        try {
            result = state.unlockTraderAsync(coreReq).get(15, TimeUnit.SECONDS);
        } catch (Exception ex) {
            result = null;
        }
        if (result != null && result.errorCode().isOk() && result.outcomeOrNull() != null) {
            complete(encounterId, result.outcomeOrNull());
            return Optional.of(result.outcomeOrNull());
        }
        // Response loss / conflict / error: read back the durable V15 result for this encounter id.
        Optional<TraderStateService.EncounterCoreResult> durable = findDurable(state, encounterId, fingerprint);
        if (durable.isPresent()) {
            complete(encounterId, durable.get().outcome());
            return Optional.of(durable.get().outcome());
        }
        markUnknown(encounterId);
        return Optional.empty();
    }

    /** Startup/read repair: confirms CORE_UNKNOWN rows from Core only; never infers outcomes. */
    public CompletableFuture<Void> recoverPendingAsync() {
        return CompletableFuture.runAsync(
                () -> {
                    TraderStateService state = safeGet(stateSupplier);
                    if (state == null) {
                        return;
                    }
                    for (EquipmentOrderStore.EncounterRow row :
                            store.listEncountersByAuditState("CORE_UNKNOWN")) {
                        Optional<TraderStateService.EncounterCoreResult> durable =
                                findDurable(state, row.encounterId(), row.requestFingerprintSha256());
                        durable.ifPresent(
                                coreRow -> complete(row.encounterId(), coreRow.outcome()));
                    }
                    for (EquipmentOrderStore.EncounterRow row :
                            store.listEncountersByAuditState("CORE_PENDING")) {
                        Optional<TraderStateService.EncounterCoreResult> durable =
                                findDurable(state, row.encounterId(), row.requestFingerprintSha256());
                        if (durable.isPresent()) {
                            complete(row.encounterId(), durable.get().outcome());
                        } else {
                            markUnknown(row.encounterId());
                        }
                    }
                },
                worker);
    }

    private Optional<TraderStateService.EncounterCoreResult> findDurable(
            TraderStateService state, String encounterId, String fingerprint) {
        try {
            CompletableFuture<Optional<TraderStateService.EncounterCoreResult>> future =
                    state.findEncounterResultAsync(encounterId, fingerprint);
            if (future == null) {
                return Optional.empty();
            }
            Optional<TraderStateService.EncounterCoreResult> found =
                    future.get(15, TimeUnit.SECONDS);
            return found == null ? Optional.empty() : found;
        } catch (Exception ex) {
            logger.log(Level.WARNING, "encounter result readback failed id=" + encounterId, ex);
            return Optional.empty();
        }
    }

    private void complete(String encounterId, TraderStateService.EncounterOutcome outcome) {
        store.updateEncounterOutcome(encounterId, "COMPLETED", outcome.name(), System.currentTimeMillis());
    }

    private void markUnknown(String encounterId) {
        store.updateEncounterOutcome(encounterId, "CORE_UNKNOWN", null, System.currentTimeMillis());
    }

    private static <T> T safeGet(Supplier<T> supplier) {
        if (supplier == null) {
            return null;
        }
        try {
            return supplier.get();
        } catch (RuntimeException ex) {
            return null;
        }
    }
}
