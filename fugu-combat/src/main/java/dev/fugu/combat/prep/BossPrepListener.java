package dev.fugu.combat.prep;

import dev.fugu.api.combat.BossPrepService.Kind;
import dev.fugu.api.combat.BossPrepService.Snapshot;
import dev.fugu.combat.SkillService;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * 対ボス準備品（B-251）の被ダメージ・属性軽減・防具耐久・ライフサイクルを担うリスナー。
 *
 * <p>与ダメージ（通常攻撃）は {@code CombatDamageListener} が適用する。本リスナーは
 * そこを素通りするスキルダメージ（{@link SkillService#isSkillDamage()} 中）についてのみ
 * 与ダメ補正を 1 回適用し、二重適用を防ぐ。被ダメージは本リスナーが唯一の適用箇所である。
 * すべての補正は {@link BossPrepTarget} の厳格判定（ハント/レイドボスタグのみ）でのみ発動し、
 * 通常 MOB・PvP・ペット・村人には効果ゼロである。</p>
 *
 * <p><b>既知の制約</b>: 状態異常時間の短縮と防具耐久の軽減は「直近 10 秒以内にボスと
 * 戦闘した」という推定窓で判定するため、窓の間は PvP・通常 MOB 起源のデバフ付与や
 * 耐久消費にも発動し得る。また本リスナーが扱うのは
 * {@link EntityDamageByEntityEvent} のみであり、炎ダメージ ticks・溶岩・窒息など
 * damager を持たないボス由来の被ダメージは属性軽減（被ダメ軽減）の対象外である。</p>
 */
public final class BossPrepListener implements Listener {

    private final BossPrepServiceImpl prep;
    private final SkillService skills;

    public BossPrepListener(BossPrepServiceImpl prep, SkillService skills) {
        this.prep = prep;
        this.skills = skills;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamageByEntity(EntityDamageByEntityEvent event) {
        if (prep == null || event == null) {
            return;
        }
        Entity victim = event.getEntity();
        Entity damager = event.getDamager();

        // 被ダメージ: ボス -> プレイヤー（被ダメ倍率 + 属性軽減）。
        if (victim instanceof Player victimPlayer) {
            Entity source = resolveSource(damager);
            if (!BossPrepTarget.isBossEntity(source)) {
                return;
            }
            UUID playerId = victimPlayer.getUniqueId();
            prep.noteBossCombat(playerId, source.getUniqueId());
            Snapshot snapshot = prep.snapshot(playerId);
            double multiplier = BossPrepDamageMath.incomingMultiplier(
                    snapshot, true, elementOf(event.getCause()));
            if (Math.abs(multiplier - 1.0) > 1.0e-9) {
                event.setDamage(event.getDamage() * multiplier);
            }
            return;
        }

        // 与ダメージ（スキル経路のみ）: プレイヤー -> ボス。
        // 通常攻撃は CombatDamageListener が既に 1 回適用済みのため、ここでは扱わない。
        if (!BossPrepTarget.isBossEntity(victim)) {
            return;
        }
        Player attacker = resolvePlayer(damager);
        if (attacker == null) {
            return;
        }
        UUID attackerId = attacker.getUniqueId();
        prep.noteBossCombat(attackerId, victim.getUniqueId());
        boolean skillDamage = skills != null && skills.isSkillDamage();
        if (!skillDamage) {
            return;
        }
        Snapshot snapshot = prep.snapshot(attackerId);
        double multiplier = snapshot.outgoingBossMultiplier();
        if (Math.abs(multiplier - 1.0) > 1.0e-9) {
            event.setDamage(event.getDamage() * multiplier);
        }
    }

    /**
     * ボス討伐時（計画書 §3.2.5「20 分経過またはボス 1 体討伐で消費」）に、
     * 直近 10 秒以内にそのボスへ与ダメ等をした貢献者と討伐者の
     * {@link Kind#WHETSTONE} / {@link Kind#REINFORCE} のみを解除する。
     * PDC 目印の除去は呼び出し側（fugu-crafting）の責務であり、ここでは行わない。
     * ハントのスクリプト討伐など通常の死亡イベントが抑止される経路は
     * {@code HuntBossPrepBridgeListener} が補う。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onBossDeath(EntityDeathEvent event) {
        if (prep == null || event == null) {
            return;
        }
        LivingEntity entity = event.getEntity();
        if (!BossPrepTarget.isBossEntity(entity)) {
            return;
        }
        UUID bossId = entity.getUniqueId();
        Set<UUID> contributors = new HashSet<>(prep.contributorsWithin(bossId));
        prep.forgetBoss(bossId);
        Player killer = entity.getKiller();
        if (killer != null) {
            contributors.add(killer.getUniqueId());
        }
        for (UUID contributorId : contributors) {
            prep.clearKind(contributorId, Kind.WHETSTONE);
            prep.clearKind(contributorId, Kind.REINFORCE);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent event) {
        if (prep == null || event == null || event.getPlayer() == null) {
            return;
        }
        UUID playerId = event.getPlayer().getUniqueId();
        if (!prep.isBossCombatRecent(playerId)) {
            return;
        }
        double multiplier = prep.snapshot(playerId).armorDurabilityMultiplier();
        int scaled = BossPrepDamageMath.scaledWear(event.getDamage(), multiplier, true);
        if (scaled == event.getDamage()) {
            return;
        }
        if (scaled <= 0) {
            event.setCancelled(true);
        } else {
            event.setDamage(scaled);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onQuit(PlayerQuitEvent event) {
        if (prep != null && event != null && event.getPlayer() != null) {
            prep.clear(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (prep != null && event != null && event.getEntity() != null) {
            prep.clear(event.getEntity().getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        if (prep != null && event != null && event.getPlayer() != null) {
            prep.clear(event.getPlayer().getUniqueId());
        }
    }

    /** 投射物の発射元も含めてダメージ源エンティティを解決する。 */
    private static Entity resolveSource(Entity damager) {
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Entity shooter) {
            return shooter;
        }
        return damager;
    }

    /** 直接攻撃・投射物のいずれでも攻撃プレイヤーを解決する。 */
    private static Player resolvePlayer(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Player shooter) {
            return shooter;
        }
        return null;
    }

    /**
     * Bukkit のダメージ原因から炎/氷を判別する。判別できる場合のみ属性軽減を適用し、
     * 推測では当てない（{@code MAGIC} 等は OTHER）。
     */
    private static BossPrepDamageMath.Element elementOf(EntityDamageEvent.DamageCause cause) {
        if (cause == null) {
            return BossPrepDamageMath.Element.OTHER;
        }
        return switch (cause) {
            case FIRE, FIRE_TICK, LAVA, HOT_FLOOR -> BossPrepDamageMath.Element.FIRE;
            case FREEZE -> BossPrepDamageMath.Element.ICE;
            default -> BossPrepDamageMath.Element.OTHER;
        };
    }
}
