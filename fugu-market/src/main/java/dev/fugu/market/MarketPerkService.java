package dev.fugu.market;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Applies Shareholder Perk buffs safely on the Bukkit main thread.
 * Never downgrades an already-active stronger or longer potion effect.
 * Tracks perk-granted ambient buffs across logout and server restart (backed by SQLite
 * {@code market_perk_claims}) and strips them when a player enters disallowed worlds (e.g. {@code fugu_raid*}).
 */
public final class MarketPerkService {
    static final long LOOKBACK_WINDOW_MS = 24L * 3_600_000L;
    static final int DURATION_TOLERANCE_TICKS = 200;

    record TrackedGrant(MarketPerks.EffectKind kind, int amplifier, int maxDurationTicks, long grantedAtMs) {}

    private static final Map<UUID, Map<MarketPerks.EffectKind, TrackedGrant>> ACTIVE_GRANTS = new ConcurrentHashMap<>();

    private MarketPerkService() {}

    public static boolean isDisallowedWorld(Player player) {
        if (player == null || player.getWorld() == null) {
            return true;
        }
        return MarketBoardGeometry.isDisallowedWorld(player.getWorld().getName());
    }

    public static void applyPerk(Player player, MarketPerks.PerkDef def, MarketPerks.Tier tier) {
        if (player == null || def == null || tier == null || tier == MarketPerks.Tier.NONE) {
            return;
        }
        long now = System.currentTimeMillis();
        List<MarketPerks.EffectSpec> applied = new ArrayList<>();
        for (MarketPerks.EffectSpec spec : def.effectsFor(tier)) {
            PotionEffectType type = toBukkitType(spec.kind());
            if (type == null || spec.durationSeconds() <= 0) {
                continue;
            }
            int durationTicks = spec.durationSeconds() * 20;
            int amplifier = Math.max(0, spec.amplifier());
            PotionEffect existing = player.getPotionEffect(type);
            if (existing != null) {
                if (existing.getAmplifier() > amplifier) {
                    continue;
                }
                if (existing.getAmplifier() == amplifier
                        && (existing.isInfinite() || existing.getDuration() >= durationTicks)) {
                    continue;
                }
            }
            player.addPotionEffect(new PotionEffect(type, durationTicks, amplifier, true, true, true));
            applied.add(spec);
        }
        if (!applied.isEmpty()) {
            recordGrants(player.getUniqueId(), applied, now);
        }
        if (def.restoresFood(tier)) {
            player.setFoodLevel(20);
            player.setSaturation(Math.max(player.getSaturation(), tier.level() >= 2 ? 12.0f : 6.0f));
        }
        player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_CHIME, 0.7f, tier.level() >= 2 ? 1.35f : 1.1f);
    }

    /**
     * Rehydrates perk buff tracking from SQLite {@code market_perk_claims} for a player (survives
     * relogs and full Paper restarts, including paused offline potion timers).
     */
    public static void hydrateFromStore(UUID playerId, MarketStore store, long nowMs) {
        if (playerId == null || store == null) {
            return;
        }
        try {
            List<MarketPerks.ClaimRecord> recent =
                    store.listRecentPerkClaimsForPlayer(playerId, Math.max(0L, nowMs - LOOKBACK_WINDOW_MS));
            hydrateFromRecentClaims(playerId, recent);
        } catch (IOException ignored) {
            // Non-fatal: in-memory grants remain intact if SQLite lookup is temporarily unavailable.
        }
    }

    static void hydrateFromRecentClaims(UUID playerId, List<MarketPerks.ClaimRecord> claims) {
        if (playerId == null || claims == null || claims.isEmpty()) {
            return;
        }
        for (MarketPerks.ClaimRecord rec : claims) {
            if (rec == null) {
                continue;
            }
            MarketPerks.PerkDef def = MarketPerks.find(rec.instrument());
            if (def == null) {
                continue;
            }
            MarketPerks.Tier tier = rec.tierLevel() >= 2 ? MarketPerks.Tier.MAJOR : MarketPerks.Tier.STANDARD;
            recordGrants(playerId, def.effectsFor(tier), rec.claimedAtMs());
        }
    }

    /**
     * Strips only active ambient potion effects that match FuguMarket perk grants when a player enters
     * a disallowed world (e.g. {@code fugu_raid*}), preserving brewed potions and stronger/longer effects.
     */
    public static boolean stripRaidBlockedPerks(Player player, MarketStore store) {
        if (player == null || !isDisallowedWorld(player)) {
            return false;
        }
        long now = System.currentTimeMillis();
        UUID playerId = player.getUniqueId();
        if (store != null && !ACTIVE_GRANTS.containsKey(playerId)) {
            hydrateFromStore(playerId, store, now);
        }
        Map<MarketPerks.EffectKind, TrackedGrant> grants = ACTIVE_GRANTS.remove(playerId);
        if (grants == null || grants.isEmpty()) {
            return false;
        }
        boolean strippedAny = false;
        for (TrackedGrant grant : grants.values()) {
            PotionEffectType type = toBukkitType(grant.kind());
            if (type == null) {
                continue;
            }
            PotionEffect existing = player.getPotionEffect(type);
            if (existing != null
                    && !existing.isInfinite()
                    && shouldStripOnRaidEntry(existing.isAmbient(), existing.getAmplifier(), existing.getDuration(), grant)) {
                player.removePotionEffect(type);
                strippedAny = true;
            }
        }
        if (strippedAny) {
            player.sendMessage("レイドエリアでは株主優待バフが解除されます");
        }
        return strippedAny;
    }

    /** Drops only stale tracking records older than 24h without discarding active relogged players. */
    public static void pruneStaleTracking(long nowMs) {
        long cutoff = nowMs - LOOKBACK_WINDOW_MS;
        ACTIVE_GRANTS.entrySet().removeIf(entry -> {
            Map<MarketPerks.EffectKind, TrackedGrant> map = entry.getValue();
            map.entrySet().removeIf(g -> g.getValue().grantedAtMs() < cutoff);
            return map.isEmpty();
        });
    }

    public static void clearTracking(UUID playerId) {
        if (playerId != null) {
            ACTIVE_GRANTS.remove(playerId);
        }
    }

    static void recordGrants(UUID playerId, List<MarketPerks.EffectSpec> specs, long grantedAtMs) {
        if (playerId == null || specs == null || specs.isEmpty()) {
            return;
        }
        ACTIVE_GRANTS.compute(playerId, (id, existing) -> {
            Map<MarketPerks.EffectKind, TrackedGrant> map =
                    existing == null ? new LinkedHashMap<>() : new LinkedHashMap<>(existing);
            for (MarketPerks.EffectSpec spec : specs) {
                if (spec == null || spec.kind() == null || spec.durationSeconds() <= 0) {
                    continue;
                }
                int maxTicks = spec.durationSeconds() * 20;
                int amp = Math.max(0, spec.amplifier());
                TrackedGrant prev = map.get(spec.kind());
                if (prev == null
                        || amp > prev.amplifier()
                        || (amp == prev.amplifier() && maxTicks > prev.maxDurationTicks())
                        || (amp == prev.amplifier() && maxTicks == prev.maxDurationTicks() && grantedAtMs > prev.grantedAtMs())) {
                    map.put(spec.kind(), new TrackedGrant(spec.kind(), amp, maxTicks, grantedAtMs));
                }
            }
            return map.isEmpty() ? null : map;
        });
    }

    static Map<MarketPerks.EffectKind, TrackedGrant> snapshotGrants(UUID playerId) {
        Map<MarketPerks.EffectKind, TrackedGrant> m = playerId == null ? null : ACTIVE_GRANTS.get(playerId);
        return m == null ? Map.of() : Map.copyOf(m);
    }

    static boolean shouldStripOnRaidEntry(
            boolean activeAmbient, int activeAmplifier, int activeDurationTicks, TrackedGrant grant) {
        if (grant == null || !activeAmbient || activeDurationTicks <= 0) {
            return false;
        }
        return activeAmplifier <= grant.amplifier()
                && activeDurationTicks <= grant.maxDurationTicks() + DURATION_TOLERANCE_TICKS;
    }

    private static PotionEffectType toBukkitType(MarketPerks.EffectKind kind) {
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            case WATER_BREATHING -> PotionEffectType.WATER_BREATHING;
            case DOLPHINS_GRACE -> PotionEffectType.DOLPHINS_GRACE;
            case LUCK -> PotionEffectType.LUCK;
            case SPEED -> PotionEffectType.SPEED;
            case JUMP_BOOST -> PotionEffectType.JUMP_BOOST;
            case HASTE -> PotionEffectType.HASTE;
            case NIGHT_VISION -> PotionEffectType.NIGHT_VISION;
            case REGENERATION -> PotionEffectType.REGENERATION;
            case HEALTH_BOOST -> PotionEffectType.HEALTH_BOOST;
            case FIRE_RESISTANCE -> PotionEffectType.FIRE_RESISTANCE;
            case RESISTANCE -> PotionEffectType.RESISTANCE;
            case STRENGTH -> PotionEffectType.STRENGTH;
            case SLOW_FALLING -> PotionEffectType.SLOW_FALLING;
        };
    }
}
