package dev.fugu.combat;

import dev.fugu.combat.core.CooldownMath;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory cooldowns. Logout resets them. */
public final class CooldownService {
    private final Map<UUID, Map<String, Long>> expiry = new ConcurrentHashMap<>();
    private final CombatConfig config;

    public CooldownService(CombatConfig config) {
        this.config = config;
    }

    public long remainingMillis(UUID playerId, String skillId) {
        if (playerId == null || skillId == null) {
            return 0L;
        }
        Map<String, Long> map = expiry.get(playerId);
        if (map == null) {
            return 0L;
        }
        Long until = map.get(skillId);
        return until == null ? 0L : CooldownMath.remainingMillis(until, System.currentTimeMillis());
    }

    public boolean ready(UUID playerId, String skillId) {
        return remainingMillis(playerId, skillId) <= 0L;
    }

    public void mark(UUID playerId, String skillId, long baseMillis, CombatStatsHolder stats) {
        if (playerId == null || skillId == null) {
            return;
        }
        int cap = config == null ? 60 : config.globalCooldownCapPercent();
        long effective =
                CooldownMath.effectiveMillis(
                        baseMillis,
                        stats == null ? 0 : stats.cooldownPercent(cap),
                        cap);
        expiry.computeIfAbsent(playerId, ignored -> new ConcurrentHashMap<>())
                .put(skillId, System.currentTimeMillis() + effective);
    }

    /** Flat reduction for skill effects such as the Ult tier III kill refund. */
    public void reduce(UUID playerId, String skillId, long reduceMillis) {
        if (playerId == null || skillId == null || reduceMillis <= 0L) {
            return;
        }
        Map<String, Long> map = expiry.get(playerId);
        if (map == null) {
            return;
        }
        long now = System.currentTimeMillis();
        map.computeIfPresent(
                skillId,
                (ignored, until) -> CooldownMath.reducedExpiry(until, reduceMillis, now));
    }

    /** Flat reduction applied to all active skill cooldowns for the player. */
    public void reduceAll(UUID playerId, long reduceMillis) {
        if (playerId == null || reduceMillis <= 0L) {
            return;
        }
        Map<String, Long> map = expiry.get(playerId);
        if (map == null || map.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (String skillId : map.keySet()) {
            map.computeIfPresent(
                    skillId,
                    (ignored, until) -> CooldownMath.reducedExpiry(until, reduceMillis, now));
        }
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            expiry.remove(playerId);
        }
    }

    public void clear() {
        expiry.clear();
    }

    /** Small adapter so this class does not depend on the Paper stats service. */
    public interface CombatStatsHolder {
        int cooldownPercent(int capPercent);
    }
}
