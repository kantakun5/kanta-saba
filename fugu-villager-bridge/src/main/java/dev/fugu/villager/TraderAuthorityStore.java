package dev.fugu.villager;

import dev.fugu.api.operation.OperationAuthorizationService;
import dev.fugu.api.operation.PrincipalHandle;
import dev.fugu.api.trader.TraderStateService;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Authoritative NPC registry operations (B-238 design §5.1): the {@code trader_npc_registry}
 * table in {@code equipment-orders.db} is the only source face-to-face unlocks trust. The
 * {@code trader-locations.yml} cache ({@link TraderLocationStore}) is guidance coordinates only
 * and is never auto-promoted into authority.
 *
 * <p>Every bind/revoke also mirrors into the Core-owned registry through
 * {@link OperationAuthorizationService#syncNpcAuthority} so the Core writer can re-verify the
 * NPC authority at unlock TX begin. A failed mirror leaves the Core side unsynced, which fails
 * unlocks closed — the local row alone never grants anything.
 */
public final class TraderAuthorityStore {

    private final EquipmentOrderStore store;
    private final Supplier<OperationAuthorizationService> authorizationSupplier;
    private final Supplier<PrincipalHandle> principalSupplier;
    private final Logger logger;

    public TraderAuthorityStore(
            EquipmentOrderStore store,
            Supplier<OperationAuthorizationService> authorizationSupplier,
            Supplier<PrincipalHandle> principalSupplier,
            Logger logger) {
        this.store = store;
        this.authorizationSupplier = authorizationSupplier;
        this.principalSupplier = principalSupplier;
        this.logger = logger == null ? Logger.getLogger(TraderAuthorityStore.class.getName()) : logger;
    }

    /** The active authority row for a trader, if one is bound. */
    public Optional<EquipmentOrderStore.NpcRegistryRow> findActive(String traderId) {
        return store.findNpcRegistry(traderId).filter(EquipmentOrderStore.NpcRegistryRow::active);
    }

    /** Strict face-to-face gate: trader id, entity UUID and active flag must all match. */
    public boolean isActiveMatch(String traderId, UUID npcEntityUuid) {
        if (traderId == null || npcEntityUuid == null) {
            return false;
        }
        return findActive(traderId)
                .map(row -> npcEntityUuid.toString().equals(row.npcEntityUuid()))
                .orElse(false);
    }

    /**
     * Binds (or rebinds) the authoritative NPC for a trader with a fresh {@code reg_gen}.
     * Revoked entity UUIDs can never be rebound. Returns the persisted row, or empty when the
     * UUID is revoked.
     */
    public Optional<EquipmentOrderStore.NpcRegistryRow> bind(
            String traderId,
            UUID npcEntityUuid,
            String worldName,
            double x,
            double y,
            double z,
            String boundBy) {
        if (store.isRevokedNpcUuid(npcEntityUuid.toString())) {
            logger.warning(
                    "refusing to bind revoked npc uuid=" + npcEntityUuid + " trader=" + traderId);
            return Optional.empty();
        }
        long regGen =
                store.findNpcRegistry(traderId)
                        .map(row -> row.regGen() + 1L)
                        .orElse(1L);
        EquipmentOrderStore.NpcRegistryRow row =
                new EquipmentOrderStore.NpcRegistryRow(
                        traderId,
                        npcEntityUuid.toString(),
                        worldName == null ? "" : worldName,
                        x,
                        y,
                        z,
                        regGen,
                        true,
                        boundBy == null ? "unknown" : boundBy,
                        System.currentTimeMillis());
        store.upsertNpcRegistry(row);
        syncToCore(row);
        return Optional.of(row);
    }

    /** Deactivates the authority row, tombstones the entity UUID, and mirrors the deregistration. */
    public boolean revoke(String traderId, String revokedBy) {
        Optional<EquipmentOrderStore.NpcRegistryRow> current = store.findNpcRegistry(traderId);
        if (current.isEmpty()) {
            return false;
        }
        EquipmentOrderStore.NpcRegistryRow prev = current.get();
        EquipmentOrderStore.NpcRegistryRow row =
                new EquipmentOrderStore.NpcRegistryRow(
                        prev.traderId(),
                        prev.npcEntityUuid(),
                        prev.worldName(),
                        prev.x(),
                        prev.y(),
                        prev.z(),
                        prev.regGen() + 1L,
                        false,
                        prev.boundBy(),
                        prev.boundAtMs());
        store.upsertNpcRegistry(row);
        store.insertRevokedNpcUuid(
                prev.npcEntityUuid(), traderId, revokedBy == null ? "unknown" : revokedBy,
                System.currentTimeMillis());
        syncToCore(row);
        return true;
    }

    /**
     * One-shot operator-confirmed bootstrap from already-loaded villagers (design §5.1 route ②):
     * only the explicitly confirmed {@code traderId -> npcUuid} pairs are bound, and the whole
     * batch is recorded as one migration audit row.
     */
    public int bootstrapFromLoaded(Map<String, UUID> confirmedByTrader, String actor) {
        Map<String, Object> summary = new LinkedHashMap<>();
        int bound = 0;
        for (Map.Entry<String, UUID> entry : confirmedByTrader.entrySet()) {
            Optional<EquipmentOrderStore.NpcRegistryRow> row =
                    bind(
                            entry.getKey(),
                            entry.getValue(),
                            "",
                            0.0,
                            0.0,
                            0.0,
                            "bootstrap:" + actor);
            if (row.isPresent()) {
                bound++;
                summary.put(entry.getKey(), entry.getValue().toString());
            }
        }
        store.insertRegistryMigration(
                UUID.randomUUID().toString(),
                actor == null ? "unknown" : actor,
                System.currentTimeMillis(),
                summary.toString());
        return bound;
    }

    /** Startup mirror: pushes every registry row (active and deregistered) into the Core mirror. */
    public void syncAllToCore() {
        for (EquipmentOrderStore.NpcRegistryRow row : store.listNpcRegistry()) {
            syncToCore(row);
        }
    }

    /** Mirrors one row into Core. Failures are logged; the Core side stays unsynced (fail-closed). */
    public void syncToCore(EquipmentOrderStore.NpcRegistryRow row) {
        OperationAuthorizationService auth = safeGet(authorizationSupplier);
        PrincipalHandle principal = safeGet(principalSupplier);
        if (auth == null || principal == null) {
            logger.warning(
                    "npc authority sync skipped (auth service/principal absent) trader=" + row.traderId());
            return;
        }
        try {
            auth.syncNpcAuthority(
                    principal,
                    new TraderStateService.CoreNpcAuthority(
                            row.traderId(), row.npcEntityUuid(), row.regGen(), row.active()));
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "npc authority sync to Core failed trader=" + row.traderId(),
                    ex);
        }
    }

    /** Independent audit row for an operator-granted unlock (design §5.2). */
    public void recordAdminUnlock(
            UUID playerUuid,
            String traderId,
            String actorType,
            UUID actorUuidOrNull,
            String actorName,
            String grantedPermission,
            String reason,
            String coreResult) {
        store.insertAdminUnlockAudit(
                new EquipmentOrderStore.AdminUnlockAuditRow(
                        UUID.randomUUID().toString(),
                        playerUuid.toString(),
                        traderId,
                        actorType,
                        actorUuidOrNull == null ? null : actorUuidOrNull.toString(),
                        actorName == null ? "" : actorName,
                        grantedPermission == null ? "" : grantedPermission,
                        reason == null ? "" : reason,
                        coreResult == null ? "" : coreResult,
                        System.currentTimeMillis()));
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
