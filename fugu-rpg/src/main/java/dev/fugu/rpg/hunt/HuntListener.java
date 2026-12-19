package dev.fugu.rpg.hunt;

import dev.fugu.api.combat.BossHitContext;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Sound;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.projectiles.ProjectileSource;

public final class HuntListener implements Listener {
    private final HuntService hunt;
    private final Map<java.util.UUID, Long> handledJustDodgeAtMs = new ConcurrentHashMap<>();

    public HuntListener(HuntService hunt) {
        this.hunt = hunt;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBossVanillaMelee(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player)) {
            return;
        }
        if (!isHuntBossDamager(event) || HuntKitDamage.isKitHit()) {
            return;
        }
        event.setCancelled(true);
        if (event.getEntity() instanceof Player player) {
            hunt.debug("melee player=" + player.getName() + " cancelled=true");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBossIncoming(EntityDamageByEntityEvent event) {
        if (!hunt.isHuntBoss(event.getEntity())) {
            return;
        }
        double m = hunt.incomingBossMultiplier();
        if (m != 1.0d) {
            hunt.debug("stance incoming multiplier=" + m);
            event.setDamage(event.getDamage() * m);
        }
    }

    /**
     * B-241 just-dodge parry: a cancelled Hunt kit hit against a player who
     * just-dodge triggered within 250ms feeds the Ashvald stance tracker.
     * Runs at MONITOR with cancelled events delivered; deduplicated per
     * just-dodge timestamp so multiple hits in one dodge window fire once.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = false)
    public void onBossAttackDodged(EntityDamageByEntityEvent event) {
        if (!event.isCancelled() || !HuntKitDamage.isKitHit() || !isHuntBossDamager(event)) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        long now = System.currentTimeMillis();
        Long justDodgeAt = null;
        for (var meta : player.getMetadata("fugu_just_dodge_at_ms")) {
            long at = meta.asLong();
            long age = now - at;
            if (age >= 0L && age <= 250L) {
                justDodgeAt = at;
                break;
            }
        }
        if (justDodgeAt == null) {
            return;
        }
        Long alreadyHandled = handledJustDodgeAtMs.get(player.getUniqueId());
        if (alreadyHandled != null && alreadyHandled.equals(justDodgeAt)) {
            return;
        }
        handledJustDodgeAtMs.put(player.getUniqueId(), justDodgeAt);
        LivingEntity damagerLiving = null;
        if (event.getDamager() instanceof LivingEntity living) {
            damagerLiving = living;
        } else if (event.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof LivingEntity living) {
            damagerLiving = living;
        }
        hunt.onPlayerParriedBoss(player, damagerLiving);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBossLethal(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof LivingEntity living) || !hunt.isHuntEntity(living)) {
            return;
        }
        if (hunt.isDyingBoss(living) || HuntDefeat.environmental(event.getCause().name())) {
            event.setCancelled(true);
            return;
        }
        if (!hunt.isHuntBoss(living)) {
            return;
        }
        if (hunt.hasVirtualHealthPool(living)) {
            if (hunt.incomingBossMultiplier() <= 0.0d) {
                event.setCancelled(true);
                return;
            }
            if (isInVirtualNoDamageWindow(living.getNoDamageTicks(), living.getMaximumNoDamageTicks())) {
                event.setCancelled(true);
                return;
            }
            double rawDamage = Math.max(event.getDamage(), event.getFinalDamage());
            HuntService.VirtualDamageOutcome outcome = hunt.applyVirtualBossDamage(living, rawDamage);
            if (outcome.handled()) {
                event.setCancelled(true);
                living.setNoDamageTicks(nextVirtualNoDamageTicks(living.getMaximumNoDamageTicks()));
                living.playHurtAnimation(0.0f);
                if (event instanceof EntityDamageByEntityEvent by) {
                    Player attacker = resolvePlayer(by);
                    if (attacker != null && outcome.appliedDamage() > 0.0d) {
                        hunt.onDamage(attacker.getUniqueId(), living.getUniqueId(), outcome.appliedDamage());
                        // Damage was already scaled once by incomingBossMultiplier()
                        // in onBossIncoming (1.5x while staggered); never scale here.
                        boolean staggeredBefore = hunt.isAshvaldStaggered();
                        hunt.onBossDamagedForStance(attacker, living, outcome.appliedDamage());
                        if (staggeredBefore) {
                            attacker.playSound(attacker.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.8f);
                            attacker.playSound(attacker.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 1.0f, 1.2f);
                        }
                    }
                }
            }
            return;
        }
        double absorb = living.getAbsorptionAmount();
        if (!HuntDefeat.lethal(
                living.getHealth(),
                absorb,
                Math.max(event.getDamage(), event.getFinalDamage()))) {
            return;
        }
        if (!hunt.beginDefeat(living)) {
            return;
        }
        if (event instanceof EntityDamageByEntityEvent by) {
            Player attacker = resolvePlayer(by);
            if (attacker != null) {
                hunt.onDamage(attacker.getUniqueId(), living.getUniqueId(), event.getFinalDamage());
            }
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof LivingEntity victim)) {
            return;
        }
        if (!hunt.isHuntEntity(victim)) {
            return;
        }
        Player attacker = resolvePlayer(event);
        if (attacker == null) {
            return;
        }
        hunt.onDamage(attacker.getUniqueId(), victim.getUniqueId(), event.getFinalDamage());
        // B-275: 非 Ashvald の共通体勢蓄積（Ashvald は仮想 HP 経路のみで二重計上しない）。
        // 0ダメージ（最終ダメージ0）ヒットでは蓄積しない（レイド側 MONITOR と整合）。
        if (event.getFinalDamage() > 0.0d) {
            hunt.onBossStanceHit(attacker, victim, BossHitContext.current());
        }
    }

    /**
     * グラキエス氷牢の肩代わり: 囚われたプレイヤーへの他プレイヤーの攻撃は氷殻が受け、
     * ダメージ・ノックバックなしで耐久を減らす（PvP 無効時は下の右クリック経路が代替）。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPrisonShellDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player target)) {
            return;
        }
        Player attacker = resolvePlayer(event);
        if (attacker == null || attacker.equals(target)) {
            return;
        }
        if (hunt.absorbPrisonShellHit(attacker, target)) {
            event.setCancelled(true);
            event.setDamage(0.0d);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPrisonInteract(PlayerInteractEntityEvent event) {
        if (!(event.getRightClicked() instanceof Player target)) {
            return;
        }
        Player attacker = event.getPlayer();
        if (attacker == null || attacker.equals(target)) {
            return;
        }
        if (hunt.interactPrisonShell(attacker, target)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDeath(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        if (!hunt.isHuntEntity(entity)) {
            return;
        }
        event.getDrops().clear();
        event.setDroppedExp(0);
        if (hunt.isHuntBoss(entity) && hunt.beginDefeat(entity)) {
            if (event instanceof org.bukkit.event.Cancellable cancellable) {
                cancellable.setCancelled(true);
            }
            return;
        }
        if (hunt.isHuntBoss(entity)) {
            hunt.onBossDeath(entity.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null) {
            return;
        }
        hunt.containIfOutside(event);
        if (event.getFrom().getWorld() != event.getTo().getWorld()) {
            return;
        }
        double dx = event.getTo().getX() - event.getFrom().getX();
        double dz = event.getTo().getZ() - event.getFrom().getZ();
        if (dx * dx + dz * dz < 0.04) {
            return;
        }
        hunt.onMove(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerVoidDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (event.getCause() == EntityDamageEvent.DamageCause.VOID && hunt.rescueVoidDamage(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        handledJustDodgeAtMs.remove(event.getPlayer().getUniqueId());
        hunt.onPlayerQuit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        hunt.onPlayerJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onExplode(EntityExplodeEvent event) {
        if (hunt.isHuntEntity(event.getEntity()) || hunt.isProtectedColosseum(event.getLocation())) {
            event.blockList().clear();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        HuntGroundAoE.sweepOrphanDisplays(event.getEntities());
        HuntFx.sweepOrphanDisplays(event.getEntities());
    }

    private boolean isHuntBossDamager(EntityDamageByEntityEvent event) {
        if (hunt.isHuntBoss(event.getDamager())) {
            return true;
        }
        if (event.getDamager() instanceof Projectile projectile) {
            ProjectileSource src = projectile.getShooter();
            return src instanceof LivingEntity living && hunt.isHuntBoss(living);
        }
        return false;
    }

    static boolean isInVirtualNoDamageWindow(int noDamageTicks, int maxNoDamageTicks) {
        int half = Math.max(0, maxNoDamageTicks) / 2;
        return noDamageTicks > half;
    }

    static int nextVirtualNoDamageTicks(int maxNoDamageTicks) {
        return Math.max(1, maxNoDamageTicks);
    }

    private static Player resolvePlayer(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player p) {
            return p;
        }
        if (event.getDamager() instanceof Projectile projectile) {
            ProjectileSource src = projectile.getShooter();
            if (src instanceof Player p) {
                return p;
            }
        }
        return null;
    }
}
