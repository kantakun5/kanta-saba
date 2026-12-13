package dev.fugu.mob;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.LivingEntity;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Tracks Crazy Mob packs by {@code fugu:crazy_pack_id} across chunk unloads (15 min TTL), entity
 * transformations, and non-unload removals, triggering a pack-wipeout result when cleared.
 */
public final class CrazyPackTracker {
    public static final String PACK_ID_PDC_KEY = "fugu:crazy_pack_id";
    static final long PACK_TTL_MS = 15L * 60L * 1000L;

    public record Contributor(UUID playerId, String playerName, double damage) {}

    public record PackClearResult(String packId, List<Contributor> contributors, double totalDamage) {}

    public record ActivePackSnapshot(
            String packId, long createdAtMs, long expiresAtMs, List<UUID> aliveMobIds) {
        public ActivePackSnapshot {
            Objects.requireNonNull(packId, "packId");
            createdAtMs = Math.max(0L, createdAtMs);
            expiresAtMs = Math.max(0L, expiresAtMs);
            aliveMobIds = aliveMobIds == null ? List.of() : List.copyOf(aliveMobIds);
        }
    }

    private static final class PackState {
        final String packId;
        final long createdAtMs;
        final Set<UUID> aliveMobs = new HashSet<>();
        final Map<UUID, Double> damageByPlayer = new LinkedHashMap<>();
        final Map<UUID, String> namesByPlayer = new LinkedHashMap<>();

        PackState(String packId, long createdAtMs) {
            this.packId = packId;
            this.createdAtMs = createdAtMs;
        }
    }

    private final NamespacedKey packIdKey;
    private final Map<String, PackState> packsById = new ConcurrentHashMap<>();
    private final Map<UUID, String> packByMob = new ConcurrentHashMap<>();

    public CrazyPackTracker(JavaPlugin plugin) {
        this.packIdKey = NamespacedKey.fromString(PACK_ID_PDC_KEY);
    }

    CrazyPackTracker() {
        this.packIdKey = NamespacedKey.fromString(PACK_ID_PDC_KEY);
    }

    public NamespacedKey packIdKey() {
        return packIdKey;
    }

    public void registerPack(String packId, List<LivingEntity> mobs) {
        if (packId == null || packId.isBlank() || mobs == null || mobs.isEmpty()) {
            return;
        }
        List<UUID> mobIds = new ArrayList<>(mobs.size());
        for (LivingEntity mob : mobs) {
            if (mob != null && mob.isValid() && !mob.isDead()) {
                if (packIdKey != null) {
                    mob.getPersistentDataContainer()
                            .set(packIdKey, PersistentDataType.STRING, packId);
                }
                mobIds.add(mob.getUniqueId());
            }
        }
        registerPackIds(packId, mobIds, System.currentTimeMillis());
    }

    synchronized void registerPackIds(String packId, List<UUID> mobIds, long nowMs) {
        if (packId == null || packId.isBlank() || mobIds == null || mobIds.isEmpty()) {
            return;
        }
        sweepExpired(nowMs);
        PackState state = packsById.computeIfAbsent(packId, id -> new PackState(id, nowMs));
        for (UUID mobId : mobIds) {
            if (mobId != null) {
                state.aliveMobs.add(mobId);
                packByMob.put(mobId, packId);
            }
        }
    }

    public synchronized void recordDamage(
            UUID mobId, UUID playerId, String playerName, double damage) {
        recordDamage(mobId, playerId, playerName, damage, System.currentTimeMillis());
    }

    synchronized void recordDamage(
            UUID mobId, UUID playerId, String playerName, double damage, long nowMs) {
        if (mobId == null || playerId == null || damage <= 0.0) {
            return;
        }
        String packId = packByMob.get(mobId);
        if (packId == null) {
            return;
        }
        PackState state = packsById.get(packId);
        if (state == null || nowMs - state.createdAtMs > PACK_TTL_MS) {
            return;
        }
        state.damageByPlayer.merge(playerId, damage, Double::sum);
        if (playerName != null && !playerName.isBlank()) {
            state.namesByPlayer.put(playerId, playerName);
        }
    }

    public synchronized PackClearResult onMobDeath(
            UUID mobId, UUID fallbackKillerId, String fallbackKillerName) {
        return onMobDeath(mobId, fallbackKillerId, fallbackKillerName, System.currentTimeMillis());
    }

    synchronized PackClearResult onMobDeath(
            UUID mobId, UUID fallbackKillerId, String fallbackKillerName, long nowMs) {
        if (mobId == null) {
            return null;
        }
        String packId = packByMob.remove(mobId);
        if (packId == null) {
            return null;
        }
        PackState state = packsById.get(packId);
        if (state == null) {
            return null;
        }
        if (nowMs - state.createdAtMs > PACK_TTL_MS) {
            removePackState(state);
            return null;
        }
        if (fallbackKillerId != null && !state.damageByPlayer.containsKey(fallbackKillerId)) {
            state.damageByPlayer.put(fallbackKillerId, 1.0);
            if (fallbackKillerName != null && !fallbackKillerName.isBlank()) {
                state.namesByPlayer.put(fallbackKillerId, fallbackKillerName);
            }
        }
        state.aliveMobs.remove(mobId);
        if (!state.aliveMobs.isEmpty()) {
            return null;
        }
        return finishClearedPack(state);
    }

    /** Removes a despawned/removed mob from tracking; returns clear result if remaining mobs were already player-damaged. */
    public synchronized PackClearResult onMobRemoved(UUID mobId) {
        return onMobRemoved(mobId, System.currentTimeMillis());
    }

    synchronized PackClearResult onMobRemoved(UUID mobId, long nowMs) {
        if (mobId == null) {
            return null;
        }
        String packId = packByMob.remove(mobId);
        if (packId == null) {
            return null;
        }
        PackState state = packsById.get(packId);
        if (state == null) {
            return null;
        }
        if (nowMs - state.createdAtMs > PACK_TTL_MS) {
            removePackState(state);
            return null;
        }
        state.aliveMobs.remove(mobId);
        if (!state.aliveMobs.isEmpty()) {
            return null;
        }
        return finishClearedPack(state);
    }

    /** Transfers pack tracking and {@code fugu:crazy_pack_id} PDC when a mob transforms (e.g. Zombie -> Drowned). */
    public synchronized boolean onMobTransformed(UUID oldMobId, LivingEntity newMob) {
        if (oldMobId == null || newMob == null) {
            return false;
        }
        String packId = onMobTransformed(oldMobId, newMob.getUniqueId(), System.currentTimeMillis());
        if (packId != null && packIdKey != null) {
            newMob.getPersistentDataContainer().set(packIdKey, PersistentDataType.STRING, packId);
            return true;
        }
        return packId != null;
    }

    synchronized String onMobTransformed(UUID oldMobId, UUID newMobId, long nowMs) {
        if (oldMobId == null || newMobId == null) {
            return null;
        }
        String packId = packByMob.remove(oldMobId);
        if (packId == null) {
            return null;
        }
        PackState state = packsById.get(packId);
        if (state == null || nowMs - state.createdAtMs > PACK_TTL_MS) {
            if (state != null) {
                removePackState(state);
            }
            return null;
        }
        state.aliveMobs.remove(oldMobId);
        state.aliveMobs.add(newMobId);
        packByMob.put(newMobId, packId);
        return packId;
    }

    private PackClearResult finishClearedPack(PackState state) {
        packsById.remove(state.packId);
        if (state.damageByPlayer.isEmpty()) {
            return null;
        }
        List<Contributor> list = new ArrayList<>(state.damageByPlayer.size());
        double total = 0.0;
        for (Map.Entry<UUID, Double> e : state.damageByPlayer.entrySet()) {
            double dmg = Math.max(0.1, e.getValue());
            total += dmg;
            String name =
                    state.namesByPlayer.getOrDefault(
                            e.getKey(), e.getKey().toString().substring(0, 8));
            list.add(new Contributor(e.getKey(), name, dmg));
        }
        list.sort(Comparator.comparingDouble(Contributor::damage).reversed());
        return new PackClearResult(state.packId, List.copyOf(list), total);
    }

    synchronized int sweepExpired(long nowMs) {
        int removed = 0;
        List<String> expiredIds = new ArrayList<>();
        for (PackState state : packsById.values()) {
            if (nowMs - state.createdAtMs > PACK_TTL_MS) {
                expiredIds.add(state.packId);
            }
        }
        for (String id : expiredIds) {
            PackState state = packsById.remove(id);
            if (state != null) {
                for (UUID mobId : state.aliveMobs) {
                    packByMob.remove(mobId, id);
                }
                removed++;
            }
        }
        return removed;
    }

    /** Sweeps expired packs and returns an immutable snapshot of active packs with alive mobs. */
    public synchronized List<ActivePackSnapshot> activePacks(long nowMs) {
        sweepExpired(nowMs);
        if (packsById.isEmpty()) {
            return List.of();
        }
        List<ActivePackSnapshot> out = new ArrayList<>(packsById.size());
        for (PackState state : packsById.values()) {
            if (state.aliveMobs.isEmpty()) {
                continue;
            }
            long createdAt = Math.max(0L, state.createdAtMs);
            long expiresAt = Math.max(createdAt, createdAt + PACK_TTL_MS);
            List<UUID> mobIds = state.aliveMobs.stream().sorted().toList();
            out.add(new ActivePackSnapshot(state.packId, createdAt, expiresAt, mobIds));
        }
        out.sort(
                Comparator.comparingLong(ActivePackSnapshot::createdAtMs)
                        .thenComparing(ActivePackSnapshot::packId));
        return List.copyOf(out);
    }

    public List<ActivePackSnapshot> activePacks() {
        return activePacks(System.currentTimeMillis());
    }

    synchronized int activePackCount() {
        return packsById.size();
    }

    synchronized int remainingInPack(String packId) {
        PackState state = packsById.get(packId);
        return state == null ? 0 : state.aliveMobs.size();
    }

    private void removePackState(PackState state) {
        packsById.remove(state.packId);
        for (UUID mobId : state.aliveMobs) {
            packByMob.remove(mobId, state.packId);
        }
    }

    public synchronized void clear() {
        packsById.clear();
        packByMob.clear();
    }

    /** Resolves packId from PDC if entity wasn't registered in-memory (defensive helper). */
    public String readPackId(LivingEntity entity) {
        if (entity == null || packIdKey == null) {
            return null;
        }
        return entity.getPersistentDataContainer().get(packIdKey, PersistentDataType.STRING);
    }
}
