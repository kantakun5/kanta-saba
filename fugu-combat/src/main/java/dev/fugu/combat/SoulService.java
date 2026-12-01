package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.SoulMath;
import org.bukkit.entity.Player;

/** Soul gain/spend and cap. */
public final class SoulService {
    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;

    public SoulService(CombatConfig config, PlayerCombatStore store, CombatStatsService statsService) {
        this.config = config;
        this.store = store;
        this.statsService = statsService;
    }

    public int cap(Player player) {
        CombatStats stats = statsService.stats(player);
        return SoulMath.cap(config.soulBaseCap(), stats.soulCapPercent());
    }

    public int souls(Player player) {
        return store.getOrCreate(player).souls();
    }

    public int add(Player player, int baseAmount) {
        if (baseAmount <= 0) {
            return souls(player);
        }
        CombatStats stats = statsService.stats(player);
        long scaled = Math.round(baseAmount * (1.0 + stats.soulGainPercent() / 100.0));
        int amount = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, scaled));
        CombatPlayer data = store.getOrCreate(player);
        data.souls(SoulMath.gain(data.souls(), amount, cap(player)));
        store.save(data);
        return data.souls();
    }

    public boolean spend(Player player, int baseCost) {
        if (baseCost <= 0) {
            return true;
        }
        CombatStats stats = statsService.stats(player);
        int cost = SoulMath.effectiveCost(baseCost, stats.soulCostPercent());
        CombatPlayer data = store.getOrCreate(player);
        int remaining = SoulMath.spend(data.souls(), cost);
        if (remaining < 0) {
            return false;
        }
        data.souls(remaining);
        store.save(data);
        return true;
    }

    public void set(Player player, int amount) {
        CombatPlayer data = store.getOrCreate(player);
        data.souls(Math.max(0, Math.min(cap(player), amount)));
        store.save(data);
    }
}
