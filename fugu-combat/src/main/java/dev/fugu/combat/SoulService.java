package dev.fugu.combat;

import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import dev.fugu.combat.core.SoulMath;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/** Soul gain/spend, natural regen, blood magic fallback, and cap. */
public final class SoulService {
    private static final double BASE_SOUL_REGEN_PER_SEC = 2.0;

    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final Map<UUID, Double> regenCarry = new ConcurrentHashMap<>();
    private CombatTreeService treeService;
    private BukkitTask regenTask;

    public SoulService(CombatConfig config, PlayerCombatStore store, CombatStatsService statsService) {
        this.config = config;
        this.store = store;
        this.statsService = statsService;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void start(JavaPlugin plugin) {
        if (plugin == null || regenTask != null) {
            return;
        }
        regenTask = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> tickRegen(plugin), 20L, 20L);
    }

    public void stop() {
        if (regenTask != null) {
            regenTask.cancel();
            regenTask = null;
        }
        regenCarry.clear();
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            regenCarry.remove(playerId);
        }
    }

    private void tickRegen(JavaPlugin plugin) {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!player.isOnline() || player.isDead()) {
                continue;
            }
            CombatPlayer data = store.getOrCreate(player);
            if (data.job() == null || !data.job().implemented()) {
                continue;
            }
            int cap = cap(player);
            int cur = data.souls();
            if (cur >= cap) {
                regenCarry.remove(player.getUniqueId());
                continue;
            }
            RuneModifiers mods = activeMods(player);
            double baseRate = BASE_SOUL_REGEN_PER_SEC + (mods == null ? 0.0 : mods.soulRegenPerSec());
            double scale = mods == null ? 1.0 : mods.soulRegenScale();
            double rate = baseRate * scale;
            if (cap > 0 && ((double) cur / cap) <= 0.30 && mods != null && mods.lowSoulRegenBonusPct() > 0) {
                rate *= 1.0 + mods.lowSoulRegenBonusPct() / 100.0;
            }
            if (rate <= 0.0) {
                continue;
            }
            double accum = regenCarry.getOrDefault(player.getUniqueId(), 0.0) + rate;
            int whole = (int) Math.floor(accum);
            double rem = accum - whole;
            if (rem > 1.0e-6) {
                regenCarry.put(player.getUniqueId(), rem);
            } else {
                regenCarry.remove(player.getUniqueId());
            }
            if (whole > 0) {
                data.souls(SoulMath.gain(cur, whole, cap));
                store.save(data);
            }
        }
    }

    public int cap(Player player) {
        CombatStats stats = statsService.stats(player);
        CombatPlayer data = store.getOrCreate(player);
        RuneModifiers mods = activeMods(player);
        int bonus = (data.hasPassive(PassiveService.SOUL_FLOW) ? 20 : 0)
                + (mods == null ? 0 : mods.soulCapBonus());
        return Math.max(1, SoulMath.cap(config.soulBaseCap(), stats.soulCapPercent()) + bonus);
    }

    public int souls(Player player) {
        return store.getOrCreate(player).souls();
    }

    public int add(Player player, int baseAmount) {
        if (baseAmount <= 0) {
            return souls(player);
        }
        CombatStats stats = statsService.stats(player);
        CombatPlayer data = store.getOrCreate(player);
        RuneModifiers mods = activeMods(player);
        double gainPct =
                stats.soulGainPercent()
                        + (data.hasPassive(PassiveService.SOUL_FLOW) ? 15.0 : 0.0)
                        + (mods == null ? 0.0 : mods.soulGainPct() - mods.soulGainPenaltyPct());
        double scale = Math.max(0.15, 1.0 + gainPct / 100.0);
        int cap = cap(player);
        if (cap > 0 && ((double) data.souls() / cap) <= 0.30 && mods != null && mods.lowSoulRegenBonusPct() > 0) {
            scale *= 1.0 + mods.lowSoulRegenBonusPct() / 100.0;
        }
        int amount = Math.max(1, (int) Math.round(baseAmount * scale));
        data.souls(SoulMath.gain(data.souls(), amount, cap));
        store.save(data);
        return data.souls();
    }

    public int effectiveCost(Player player, int baseCost, CombatStats stats) {
        if (baseCost <= 0) {
            return 0;
        }
        int statReduction = stats == null ? 0 : Math.min(80, Math.max(0, stats.soulCostPercent()));
        RuneModifiers mods = activeMods(player);
        int runeDelta = mods == null ? 0 : mods.soulCostPct();
        double scale = Math.max(0.20, 1.0 - statReduction / 100.0 + runeDelta / 100.0);
        return (int) Math.max(0L, Math.round(Math.ceil(baseCost * scale)));
    }

    public boolean canAffordOrBloodMagic(Player player, int exactCost) {
        if (exactCost <= 0) {
            return true;
        }
        if (player == null) {
            return false;
        }
        int current = souls(player);
        if (current >= exactCost) {
            return true;
        }
        RuneModifiers mods = activeMods(player);
        if (mods == null || !mods.bloodMagic()) {
            return false;
        }
        int missing = exactCost - current;
        double hpCost = missing * 0.4;
        return player.getHealth() - hpCost > 1.0;
    }

    public record SpendReceipt(int soulsSpent, double hpSpent) {}

    public boolean spendOrBloodMagic(Player player, int cost) {
        return spendOrBloodMagicWithReceipt(player, cost) != null;
    }

    public SpendReceipt spendOrBloodMagicWithReceipt(Player player, int cost) {
        if (cost <= 0) {
            return new SpendReceipt(0, 0.0);
        }
        if (player == null) {
            return null;
        }
        CombatPlayer data = store.getOrCreate(player);
        int current = data.souls();
        if (current >= cost) {
            data.souls(current - cost);
            store.save(data);
            return new SpendReceipt(cost, 0.0);
        }
        RuneModifiers mods = activeMods(player);
        if (mods == null || !mods.bloodMagic()) {
            return null;
        }
        int missing = cost - current;
        double hpCost = missing * 0.4;
        if (player.getHealth() - hpCost <= 1.0) {
            return null;
        }
        data.souls(0);
        store.save(data);
        player.setHealth(Math.max(1.0, player.getHealth() - hpCost));
        player.getWorld()
                .spawnParticle(
                        Particle.CRIMSON_SPORE,
                        player.getLocation().add(0, 1.0, 0),
                        18,
                        0.35,
                        0.4,
                        0.35,
                        0.02);
        player.playSound(player.getLocation(), Sound.ENTITY_WITHER_HURT, 0.55f, 1.25f);
        return new SpendReceipt(current, hpCost);
    }

    public void refundSpend(Player player, SpendReceipt receipt) {
        if (player == null || receipt == null) {
            return;
        }
        if (receipt.soulsSpent() > 0) {
            CombatPlayer data = store.getOrCreate(player);
            data.souls(SoulMath.gain(data.souls(), receipt.soulsSpent(), cap(player)));
            store.save(data);
        }
        if (receipt.hpSpent() > 0.0
                && player.isOnline()
                && !player.isDead()
                && player.getHealth() > 0.0) {
            AttributeInstance maxAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
            player.setHealth(Math.min(maxHp, player.getHealth() + receipt.hpSpent()));
        }
    }

    public boolean spend(Player player, int baseCost) {
        if (baseCost <= 0) {
            return true;
        }
        CombatStats stats = statsService.stats(player);
        int cost = effectiveCost(player, baseCost, stats);
        return spendExact(player, cost);
    }

    public boolean spendExact(Player player, int exactCost) {
        if (exactCost <= 0) {
            return true;
        }
        CombatPlayer data = store.getOrCreate(player);
        int remaining = SoulMath.spend(data.souls(), exactCost);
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

    private RuneModifiers activeMods(Player player) {
        return (treeService == null || player == null) ? null : treeService.activeModifiers(player);
    }
}
