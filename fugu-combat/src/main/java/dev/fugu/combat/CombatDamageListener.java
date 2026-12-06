package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.DamageMath;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;

/** Applies Hunter passives and artifact stats to vanilla damage. */
public final class CombatDamageListener implements Listener {
    private static final long COMBO_WINDOW_MS = 800L;

    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final PassiveService passives;
    private final SkillService skills;
    private final Map<UUID, Combo> combos = new ConcurrentHashMap<>();

    public CombatDamageListener(
            CombatConfig config,
            PlayerCombatStore store,
            CombatStatsService statsService,
            PassiveService passives,
            SkillService skills) {
        this.config = config;
        this.store = store;
        this.statsService = statsService;
        this.passives = passives;
        this.skills = skills;
    }

    static final String TAG_CROSSBOW_SHOT = "fugu_combat_crossbow_shot";

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShoot(org.bukkit.event.entity.EntityShootBowEvent event) {
        if (!(event.getEntity() instanceof Player)) {
            return;
        }
        ItemStack bow = event.getBow();
        if (bow != null && bow.getType() == Material.CROSSBOW && event.getProjectile() != null) {
            event.getProjectile().addScoreboardTag(TAG_CROSSBOW_SHOT);
        }
    }

    static boolean isCrossbowAttack(boolean projectile, boolean projectileFromCrossbow) {
        return projectile && projectileFromCrossbow;
    }

    // B-133: a damage-modifying handler must never sit on MONITOR (Bukkit contract).
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (skills.isSkillDamage()) {
            // BUG-034: Only confirm skill hit for Soul gain when uncancelled and finalDamage > 0.
            skills.noteSkillDamageLanded(event.getFinalDamage());
            return;
        }
        Player player;
        boolean projectile;
        boolean fromCrossbow = false;
        if (event.getDamager() instanceof Player direct) {
            player = direct;
            projectile = false;
        } else if (event.getDamager() instanceof Projectile shot
                && shot.getShooter() instanceof Player shooter) {
            player = shooter;
            projectile = true;
            fromCrossbow = isCrossbowProjectile(shot);
        } else {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim) || victim instanceof Player) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.job() != CombatJob.HUNTER) {
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        // BUG-081: Separate ranged crossbow shots from melee attacks and non-crossbow projectiles.
        boolean crossbow = isCrossbowAttack(projectile, fromCrossbow);
        boolean sword = !projectile && isSword(hand.getType());
        if (!crossbow && !sword) {
            return;
        }
        CombatStats stats = statsService.stats(player);
        int comboIndex = 0;
        if (sword) {
            long now = System.currentTimeMillis();
            Combo old = combos.get(player.getUniqueId());
            if (old != null && now - old.lastMs() <= COMBO_WINDOW_MS) {
                comboIndex = old.index() >= 2 ? 0 : old.index() + 1;
            }
            combos.put(player.getUniqueId(), new Combo(now, comboIndex));
        } else {
            combos.remove(player.getUniqueId());
        }
        double elite = victim.getScoreboardTags().contains("fugu_elite")
                        || victim.getScoreboardTags().contains("fugu_elite_leader")
                ? stats.eliteDamagePercent()
                : 0.0;
        double multiplier =
                DamageMath.basicMultiplier(
                        sword,
                        crossbow,
                        comboIndex,
                        stats.damagePercent() + elite,
                        passives.has(player, PassiveService.RANGED) ? 10.0 : 0.0,
                        passives.has(player, PassiveService.COMBO) ? 15.0 : 0.0);
        double extra =
                skills.markBonus(victim)
                        + (passives.has(player, PassiveService.MARK) ? 10.0 : 0.0)
                        + skills.consumeBackstep(player);
        if (extra > 0.0) {
            multiplier *= 1.0 + extra / 100.0;
        }
        event.setDamage(event.getDamage() * multiplier);
        if (sword && comboIndex == 2) {
            player.getWorld()
                    .spawnParticle(Particle.SWEEP_ATTACK, victim.getLocation().add(0, 1, 0), 2, 0.3, 0.2, 0.3, 0);
            player.playSound(victim.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.7f, 1.2f);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.job() != CombatJob.HUNTER) {
            return;
        }
        CombatStats stats = statsService.stats(player);
        int reduction = stats.damageReductionPercent();
        if (reduction > 0) {
            event.setDamage(event.getDamage() * (1.0 - Math.min(80, reduction) / 100.0));
        }
    }

    public void clear(UUID playerId) {
        combos.remove(playerId);
    }

    private static boolean isCrossbowProjectile(Projectile shot) {
        if (shot.getScoreboardTags().contains(TAG_CROSSBOW_SHOT)) {
            return true;
        }
        if (shot instanceof org.bukkit.entity.AbstractArrow arrow) {
            ItemStack weapon = arrow.getWeapon();
            return weapon != null && weapon.getType() == Material.CROSSBOW;
        }
        return false;
    }

    private static boolean isSword(Material material) {
        return switch (material) {
            case WOODEN_SWORD,
                    STONE_SWORD,
                    IRON_SWORD,
                    GOLDEN_SWORD,
                    DIAMOND_SWORD,
                    NETHERITE_SWORD -> true;
            default -> false;
        };
    }

    private record Combo(long lastMs, int index) {}
}
