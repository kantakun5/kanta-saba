package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.DamageMath;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Boss;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.player.PlayerAnimationEvent;
import org.bukkit.event.player.PlayerAnimationType;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** Applies Hunter passives, artifact stats (damage, healing, CC resist), combo window, and dodge interception. */
public final class CombatDamageListener implements Listener {
    public static final long COMBO_WINDOW_MS = 1800L;

    private static final class CcDebuffsHolder {
        private static final Set<PotionEffectType> VALUES =
                Set.of(
                        PotionEffectType.SLOWNESS,
                        PotionEffectType.WEAKNESS,
                        PotionEffectType.POISON,
                        PotionEffectType.WITHER,
                        PotionEffectType.BLINDNESS,
                        PotionEffectType.DARKNESS,
                        PotionEffectType.MINING_FATIGUE);
    }

    private final CombatConfig config;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;
    private final PassiveService passives;
    private final SkillService skills;
    private final Map<UUID, Combo> combos = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMeleeHitMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMageBoltMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastSoulHitMs = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> applyingCcReduced = ThreadLocal.withInitial(() -> false);
    private CombatModeService modeService;
    private ElementalReactionService elementalReactions;
    private CombatMotionBroadcaster motionBroadcaster;
    private NecroMinionManager minionManager;
    private CombatTreeService treeService;
    private SoulService souls;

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

    public void setModeService(CombatModeService modeService) {
        this.modeService = modeService;
    }

    public void setElementalReactions(ElementalReactionService elementalReactions) {
        this.elementalReactions = elementalReactions;
    }

    public void setMotionBroadcaster(CombatMotionBroadcaster motionBroadcaster) {
        this.motionBroadcaster = motionBroadcaster;
    }

    public void setMinionManager(NecroMinionManager minionManager) {
        this.minionManager = minionManager;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setSoulService(SoulService souls) {
        this.souls = souls;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (skills.isSkillDamage()) {
            return;
        }
        Player player;
        boolean projectile;
        if (event.getDamager() instanceof Player direct) {
            player = direct;
            projectile = false;
        } else if (event.getDamager() instanceof Projectile shot
                && shot.getShooter() instanceof Player shooter) {
            player = shooter;
            projectile = true;
        } else {
            return;
        }
        if (!(event.getEntity() instanceof LivingEntity victim) || victim instanceof Player) {
            return;
        }
        if (victim.getScoreboardTags().contains(NecroMinionManager.TAG_MINION)
                || PetTargetGuard.isProtectedPet(victim)) {
            return;
        }
        if (!projectile) {
            lastMeleeHitMs.put(player.getUniqueId(), System.currentTimeMillis());
        }
        CombatPlayer data = store.getOrCreate(player);
        double catalyze =
                elementalReactions == null
                        ? 0.0
                        : Math.max(0.0, elementalReactions.catalyzeVulnerabilityPercent(victim));
        double vuln = skills.vulnerabilityBonus(victim);
        double debuffScale = (1.0 + catalyze / 100.0) * (1.0 + vuln / 100.0);
        double mark = skills.markBonus(victim);
        boolean hasJob = data.job() != null && data.job().implemented();
        boolean predatorCrit =
                hasJob
                        && data.job() == CombatJob.HUNTER
                        && mark > 0.0
                        && data.hasPassive(PassiveService.PREDATOR)
                        && !event.isCritical()
                        && DamageMath.rollCrit(10.0, ThreadLocalRandom.current());
        double mastery =
                data.hasNonCoreCombatRune()
                        ? 1.0d
                        : CombatPassiveTree.masteryDamageMultiplier(
                                data.passives(),
                                isUndead(victim),
                                isBossLike(victim),
                                isNight(victim.getWorld()),
                                event.isCritical() || predatorCrit);
        if (modeService != null) {
            modeService.markCombat(player);
        }
        if (hasJob && minionManager != null && data.job() == CombatJob.NECROMANCER) {
            minionManager.retargetOwnerTarget(player, victim);
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        boolean ranged =
                projectile || hand.getType() == Material.CROSSBOW || hand.getType() == Material.BOW;
        boolean meleeWeapon = !projectile && isMeleeWeapon(hand);
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        boolean inLifeMode = modeService != null && modeService.mode(player) == CombatMode.LIFE;
        double lifeScale =
                (inLifeMode && mods != null && mods.lifeAttackPenaltyPct() > 0)
                        ? Math.max(0.20, 1.0 - mods.lifeAttackPenaltyPct() / 100.0)
                        : 1.0;
        boolean bossLike = isBossLike(victim);
        boolean undeadOrNight = isUndead(victim) || isNight(victim.getWorld());
        double runeDamagePct = mods == null ? 0.0 : mods.damagePct();
        double runeBossPct = (mods != null && bossLike) ? mods.bossDamagePct() : 0.0;
        double runeUndeadNightPct = (mods != null && undeadOrNight) ? mods.undeadNightPct() : 0.0;
        boolean isDummy = victim.getScoreboardTags().contains(TrainingDummyService.TAG_DUMMY);

        if (!ranged && !meleeWeapon) {
            double globalPct = runeDamagePct + runeBossPct + runeUndeadNightPct;
            double globalScale = Math.max(0.20, 1.0 + globalPct / 100.0);
            boolean rolledRuneCrit =
                    !event.isCritical()
                            && !predatorCrit
                            && mods != null
                            && mods.critChancePct() > 0.0
                            && DamageMath.rollCrit(mods.critChancePct(), ThreadLocalRandom.current());
            if (predatorCrit || rolledRuneCrit) {
                double critDmg =
                        Math.max(
                                0.0,
                                config.critDamageBasePercent()
                                        + (mods == null ? 0.0 : mods.critDamagePct()));
                globalScale *= 1.0 + critDmg / 100.0;
                player.getWorld()
                        .spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1, 0), 8, 0.2, 0.2, 0.2, 0.1);
                player.playSound(victim.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.8f, 1.3f);
            } else if (event.isCritical() && mods != null && Math.abs(mods.critDamagePct()) > 1.0e-6) {
                globalScale *= Math.max(0.50, 1.0 + mods.critDamagePct() / 100.0);
            }
            double finalDamage = event.getDamage() * mastery * debuffScale * lifeScale * globalScale;
            if (Math.abs(finalDamage - event.getDamage()) > 1.0e-6) {
                event.setDamage(finalDamage);
            }
            applyBasicLifesteal(player, mods, finalDamage, isDummy);
            return;
        }

        CombatStats stats = hasJob ? statsService.stats(player) : CombatStats.empty();
        int comboIndex = 0;
        if (hasJob && meleeWeapon) {
            comboIndex = advanceCombo(player.getUniqueId(), data);
        } else {
            combos.remove(player.getUniqueId());
        }
        double elite = (hasJob && bossLike) ? stats.eliteDamagePercent() : 0.0;
        double runeBasicPct = mods == null ? 0.0 : mods.basicAttackPct();
        double runeCombo3Pct = mods == null ? 0.0 : mods.combo3Pct();
        double fullSoulPct = 0.0;
        if (hasJob && mods != null && mods.fullSoulDamagePct() > 0 && souls != null) {
            int soulCap = souls.cap(player);
            if (soulCap > 0 && data.souls() >= 0.7 * soulCap) {
                fullSoulPct = mods.fullSoulDamagePct();
            }
        }
        double totalDamagePct =
                stats.damagePercent()
                        + elite
                        + runeDamagePct
                        + runeBasicPct
                        + runeBossPct
                        + runeUndeadNightPct
                        + fullSoulPct;
        double negDmgScale = totalDamagePct < 0.0 ? Math.max(0.20, 1.0 + totalDamagePct / 100.0) : 1.0;
        double comboBonusPct =
                ((hasJob && passives.has(player, PassiveService.COMBO)) ? 15.0 : 0.0) + runeCombo3Pct;
        double multiplier =
                DamageMath.basicMultiplier(
                        meleeWeapon,
                        ranged,
                        comboIndex,
                        Math.max(0.0, totalDamagePct),
                        (hasJob && passives.has(player, PassiveService.RANGED)) ? 10.0 : 0.0,
                        Math.max(0.0, comboBonusPct));
        boolean behind = !projectile && isBehind(player, victim);
        double backstab =
                behind
                        ? ((hasJob && data.job() == CombatJob.ASSASSIN ? 25.0 : 0.0)
                                + (mods == null ? 0.0 : mods.backstabBonusPct()))
                        : 0.0;
        double extra = backstab;
        if (hasJob) {
            double markPassive = (mark > 0.0 && passives.has(player, PassiveService.MARK)) ? 12.0 : 0.0;
            double justDodge = modeService == null ? 0.0 : modeService.consumeJustDodgeBonus(player);
            double nextHit = skills.consumeNextHitBuff(player);
            double allyBlessing = skills.priestExecutor().allyDamageBonusPercent(player);
            double warcry = skills.warriorExecutor().warcryDamageBonusPercent(player);
            double apex = (data.hasPassive(PassiveService.KS_APEX) && data.souls() >= 60) ? 15.0 : 0.0;
            double apexUlt =
                    (data.hasPassive(PassiveService.KS_APEX) && skills.hasApexUltBuff(player)) ? 20.0 : 0.0;
            extra +=
                    mark
                            + markPassive
                            + skills.consumeBackstep(player)
                            + justDodge
                            + nextHit
                            + allyBlessing
                            + warcry
                            + apex
                            + apexUlt;
        }
        if (extra > 0.0) {
            multiplier *= 1.0 + extra / 100.0;
        }
        boolean rolledRuneCrit =
                !event.isCritical()
                        && !predatorCrit
                        && mods != null
                        && mods.critChancePct() > 0.0
                        && DamageMath.rollCrit(mods.critChancePct(), ThreadLocalRandom.current());
        if (predatorCrit || rolledRuneCrit) {
            double critDmg =
                    Math.max(
                            0.0,
                            config.critDamageBasePercent()
                                    + stats.critDamagePercent()
                                    + (mods == null ? 0.0 : mods.critDamagePct()));
            multiplier *= 1.0 + critDmg / 100.0;
            player.getWorld()
                    .spawnParticle(Particle.CRIT, victim.getLocation().add(0, 1, 0), 8, 0.2, 0.2, 0.2, 0.1);
            player.playSound(victim.getLocation(), Sound.ENTITY_PLAYER_ATTACK_CRIT, 0.8f, 1.3f);
        } else if (event.isCritical() && mods != null && Math.abs(mods.critDamagePct()) > 1.0e-6) {
            multiplier *= Math.max(0.50, 1.0 + mods.critDamagePct() / 100.0);
        }
        double finalHitDamage = event.getDamage() * multiplier * mastery * debuffScale * negDmgScale * lifeScale;
        event.setDamage(finalHitDamage);
        applyBasicLifesteal(player, mods, finalHitDamage, isDummy);
        if (hasJob && souls != null && !isDummy) {
            long now = System.currentTimeMillis();
            Long prevSoul = lastSoulHitMs.get(player.getUniqueId());
            if (prevSoul == null || now - prevSoul >= 400L) {
                lastSoulHitMs.put(player.getUniqueId(), now);
                int hitSouls;
                if (meleeWeapon && comboIndex == 2) {
                    hitSouls = 6;
                } else if (data.job() == CombatJob.ASSASSIN && backstab > 0.0) {
                    hitSouls = 5;
                } else if (data.job() == CombatJob.HUNTER && (ranged || mark > 0.0)) {
                    hitSouls = 4;
                } else {
                    hitSouls = 3;
                }
                hitSouls += (mods == null ? 0 : mods.soulOnHitBonus());
                souls.add(player, hitSouls);
            }
        }
        if (hasJob && meleeWeapon && comboIndex == 2) {
            player.getWorld()
                    .spawnParticle(
                            Particle.SWEEP_ATTACK, victim.getLocation().add(0, 1, 0), 2, 0.3, 0.2, 0.3, 0);
            player.playSound(victim.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.7f, 1.2f);
        }
        if (hasJob && meleeWeapon && motionBroadcaster != null) {
            int hitstopFrames = (comboIndex == 2 || event.isCritical() || predatorCrit) ? 3 : 1;
            motionBroadcaster.broadcastPlay(
                    player,
                    CombatMotionBroadcaster.motionIdForBasicCombo(data.job(), comboIndex),
                    1.0f,
                    hitstopFrames);
        }
    }

    private static void applyBasicLifesteal(
            Player player, RuneModifiers mods, double finalHitDamage, boolean isDummy) {
        if (isDummy || mods == null) {
            return;
        }
        double basicLifesteal =
                mods.bloodMagic() ? Math.max(0.0, mods.lifestealPct() - 5.0) : mods.lifestealPct();
        if (basicLifesteal > 0.0 && !player.isDead() && player.getHealth() > 0.0) {
            double heal = Math.max(0.0, finalHitDamage * (basicLifesteal / 100.0));
            if (heal > 0.01) {
                AttributeInstance maxAttr = player.getAttribute(Attribute.MAX_HEALTH);
                double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
                player.setHealth(Math.min(maxHp, player.getHealth() + heal));
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (modeService != null
                && (event instanceof EntityDamageByEntityEvent
                        || modeService.mode(player) == CombatMode.COMBAT)) {
            modeService.markCombat(player);
        }
        CombatPlayer data = store.getOrCreate(player);
        boolean hasJob = data.job() != null && data.job().implemented();
        if (hasJob) {
            if (modeService != null && modeService.tryHandleDodgeInvulnerability(player, event)) {
                event.setCancelled(true);
                return;
            }
            if (skills.isSkillInvulnerable(player, event)) {
                event.setCancelled(true);
                return;
            }
            if (skills.warriorExecutor().tryTriggerCounter(player, event)) {
                event.setCancelled(true);
                return;
            }
            if (event instanceof EntityDamageByEntityEvent byEntity) {
                if (minionManager != null && data.job() == CombatJob.NECROMANCER) {
                    minionManager.onOwnerDamaged(player, byEntity.getDamager());
                }
                if (event.getCause() != EntityDamageEvent.DamageCause.THORNS && !skills.isSkillDamage()) {
                    skills.necromancerExecutor().onOwnerDamaged(player, byEntity.getDamager());
                    skills.warriorExecutor().onGuardDamaged(player, byEntity.getDamager());
                }
            }
        }
        CombatStats stats = hasJob ? statsService.stats(player) : CombatStats.empty();
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        int reduction =
                stats.damageReductionPercent()
                        + (hasJob && data.hasPassive(PassiveService.VANGUARD) ? 8 : 0)
                        + (mods == null ? 0 : mods.damageReductionPct());
        double mult = 1.0 - Math.min(80, reduction) / 100.0;
        if (hasJob) {
            mult *= skills.warriorExecutor().incomingDamageMultiplier(player);
            mult *= skills.priestExecutor().incomingDamageMultiplier(player);
            mult *= skills.necromancerExecutor().incomingDamageMultiplier(player);
        }
        if (Math.abs(mult - 1.0) > 1.0e-6) {
            event.setDamage(event.getDamage() * Math.max(0.05, Math.min(2.5, mult)));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onMageLeftClick(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.LEFT_CLICK_AIR && action != Action.LEFT_CLICK_BLOCK) {
            return;
        }
        scheduleMageBoltIfAir(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMageSwing(PlayerAnimationEvent event) {
        if (event.getAnimationType() != PlayerAnimationType.ARM_SWING) {
            return;
        }
        scheduleMageBoltIfAir(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onRegainHealth(EntityRegainHealthEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        boolean hasJob = data.job() != null && data.job().implemented();
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        int statsHealing = hasJob ? statsService.stats(player).healingPercent() : 0;
        int healing = statsHealing + (mods == null ? 0 : mods.healingPct());
        double healMult = Math.max(0.20, 1.0 + Math.min(300, healing) / 100.0);
        if (mods != null
                && mods.potionNaturalHealScale() < 0.999
                && event.getRegainReason() != EntityRegainHealthEvent.RegainReason.CUSTOM) {
            healMult *= mods.potionNaturalHealScale();
        }
        if (Math.abs(healMult - 1.0) > 1.0e-6) {
            event.setAmount(Math.max(0.0, event.getAmount() * healMult));
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPotionEffect(EntityPotionEffectEvent event) {
        if (Boolean.TRUE.equals(applyingCcReduced.get())) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (event.getAction() != EntityPotionEffectEvent.Action.ADDED
                && event.getAction() != EntityPotionEffectEvent.Action.CHANGED) {
            return;
        }
        PotionEffect effect = event.getNewEffect();
        if (effect == null || effect.isInfinite() || !CcDebuffsHolder.VALUES.contains(effect.getType())) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        boolean hasJob = data.job() != null && data.job().implemented();
        RuneModifiers mods = treeService == null ? null : treeService.activeModifiers(player);
        int statsCc = hasJob ? statsService.stats(player).effectiveCcResistPercent() : 0;
        int vanguardCc = (hasJob && data.hasPassive(PassiveService.VANGUARD)) ? 15 : 0;
        int resist =
                Math.min(
                        75,
                        statsCc
                                + vanguardCc
                                + (mods == null ? 0 : mods.ccResistPct()));
        if (resist <= 0) {
            return;
        }
        int reducedTicks = Math.max(1, (int) Math.round(effect.getDuration() * (1.0 - resist / 100.0)));
        if (reducedTicks >= effect.getDuration()) {
            return;
        }
        event.setCancelled(true);
        PotionEffect shortened =
                new PotionEffect(
                        effect.getType(),
                        reducedTicks,
                        effect.getAmplifier(),
                        effect.isAmbient(),
                        effect.hasParticles(),
                        effect.hasIcon());
        applyingCcReduced.set(true);
        try {
            player.addPotionEffect(shortened);
        } finally {
            applyingCcReduced.remove();
        }
    }

    public int comboIndex(UUID playerId) {
        if (playerId == null) {
            return 0;
        }
        Combo combo = combos.get(playerId);
        if (combo == null) {
            return 0;
        }
        if (System.currentTimeMillis() - combo.lastMs() > comboWindowMs(playerId)) {
            combos.remove(playerId);
            return 0;
        }
        return combo.index();
    }

    public long comboRemainMillis(UUID playerId) {
        if (playerId == null) {
            return 0L;
        }
        Combo combo = combos.get(playerId);
        if (combo == null) {
            return 0L;
        }
        long remain = comboWindowMs(playerId) - (System.currentTimeMillis() - combo.lastMs());
        if (remain <= 0L) {
            combos.remove(playerId);
            return 0L;
        }
        return remain;
    }

    public void keepComboAlive(UUID playerId) {
        if (playerId == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Combo combo = combos.get(playerId);
        if (combo != null && now - combo.lastMs() <= comboWindowMs(playerId)) {
            combos.put(playerId, new Combo(now, combo.index()));
        }
    }

    public void clear(UUID playerId) {
        combos.remove(playerId);
        lastMeleeHitMs.remove(playerId);
        lastMageBoltMs.remove(playerId);
        lastSoulHitMs.remove(playerId);
    }

    private int advanceCombo(UUID playerId, CombatPlayer data) {
        long now = System.currentTimeMillis();
        long comboWindow = comboWindowMs(data);
        int comboIndex = 0;
        Combo old = combos.get(playerId);
        if (old != null && now - old.lastMs() <= comboWindow) {
            comboIndex = old.index() >= 2 ? 0 : old.index() + 1;
        }
        combos.put(playerId, new Combo(now, comboIndex));
        return comboIndex;
    }

    private void scheduleMageBoltIfAir(Player player) {
        if (player == null || !player.isOnline() || modeService == null) {
            return;
        }
        if (modeService.mode(player) != CombatMode.COMBAT) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (data.job() != CombatJob.MAGE) {
            return;
        }
        ItemStack hand = player.getInventory().getItemInMainHand();
        if (!isMageWeapon(hand)) {
            return;
        }
        long now = System.currentTimeMillis();
        UUID id = player.getUniqueId();
        if (now - lastMageBoltMs.getOrDefault(id, 0L) < 420L) {
            return;
        }
        lastMageBoltMs.put(id, now);
        if (skills.plugin() == null) {
            return;
        }
        skills.plugin()
                .getServer()
                .getScheduler()
                .runTask(
                        skills.plugin(),
                        () -> {
                            if (!player.isOnline() || player.isDead()) {
                                return;
                            }
                            if (modeService.mode(player) != CombatMode.COMBAT) {
                                return;
                            }
                            CombatPlayer latest = store.getOrCreate(player);
                            if (latest.job() != CombatJob.MAGE || !isMageWeapon(player.getInventory().getItemInMainHand())) {
                                return;
                            }
                            long cur = System.currentTimeMillis();
                            if (cur - lastMeleeHitMs.getOrDefault(id, 0L) <= 120L) {
                                return;
                            }
                            int comboIndex = advanceCombo(id, latest);
                            modeService.markCombat(player);
                            skills.mageExecutor().mageBasicBolt(player, comboIndex);
                            if (motionBroadcaster != null) {
                                motionBroadcaster.broadcastPlay(
                                        player,
                                        CombatMotionBroadcaster.motionIdForBasicCombo(CombatJob.MAGE, comboIndex),
                                        1.0f,
                                        comboIndex == 2 ? 2 : 1);
                            }
                        });
    }

    static boolean isMeleeWeapon(ItemStack hand) {
        if (hand == null || CombatEnchantGuard.isAir(hand.getType())) {
            return false;
        }
        Material type = hand.getType();
        return WeaponPowerMath.isWeapon(hand)
                && type != Material.CROSSBOW
                && type != Material.BOW;
    }

    private static boolean isMageWeapon(ItemStack hand) {
        if (hand == null || CombatEnchantGuard.isAir(hand.getType())) {
            return false;
        }
        Material type = hand.getType();
        return type == Material.BLAZE_ROD
                || type == Material.BREEZE_ROD
                || type == Material.BOOK
                || type == Material.ENCHANTED_BOOK
                || type == Material.TRIDENT
                || isSword(type)
                || isSpear(type);
    }

    private static boolean isBehind(Player attacker, LivingEntity victim) {
        Vector victimForward = victim.getLocation().getDirection().setY(0);
        Vector victimToAttacker = attacker.getLocation().toVector().subtract(victim.getLocation().toVector()).setY(0);
        if (victimForward.lengthSquared() < 1.0e-4 || victimToAttacker.lengthSquared() < 1.0e-4) {
            return false;
        }
        return victimToAttacker.normalize().dot(victimForward.normalize()) < -0.2;
    }

    public long comboWindowMs(Player player) {
        if (player == null) {
            return COMBO_WINDOW_MS;
        }
        return comboWindowMs(store.getOrCreate(player));
    }

    public long comboWindowMs(UUID playerId) {
        if (playerId == null) {
            return COMBO_WINDOW_MS;
        }
        return comboWindowMs(store.get(playerId));
    }

    private static long comboWindowMs(CombatPlayer data) {
        return DamageMath.comboWindowMs(
                COMBO_WINDOW_MS, data != null && data.hasPassive(PassiveService.COMBO));
    }

    private static boolean isUndead(LivingEntity victim) {
        EntityType t = victim.getType();
        return t == EntityType.ZOMBIE
                || t == EntityType.ZOMBIE_VILLAGER
                || t == EntityType.HUSK
                || t == EntityType.DROWNED
                || t == EntityType.SKELETON
                || t == EntityType.STRAY
                || t == EntityType.WITHER_SKELETON
                || t == EntityType.PHANTOM
                || t == EntityType.WITHER
                || t == EntityType.ZOGLIN
                || t == EntityType.SKELETON_HORSE
                || t == EntityType.ZOMBIE_HORSE
                || t == EntityType.BOGGED;
    }

    private static boolean isBossLike(LivingEntity victim) {
        if (victim instanceof Boss) {
            return true;
        }
        EntityType t = victim.getType();
        if (t == EntityType.WARDEN
                || t == EntityType.ELDER_GUARDIAN
                || t == EntityType.RAVAGER
                || t == EntityType.WITHER
                || t == EntityType.ENDER_DRAGON) {
            return true;
        }
        Set<String> tags = victim.getScoreboardTags();
        if (tags.contains("fugu_hunt_boss")
                || tags.contains("boss")
                || tags.contains("fugu_elite")
                || tags.contains("fugu_elite_leader")
                || tags.contains("fugu_combat_crazy_elite")) {
            return true;
        }
        return victim.isCustomNameVisible() && victim.customName() != null;
    }

    private static boolean isNight(World world) {
        if (world == null) {
            return false;
        }
        long t = world.getTime() % 24000L;
        return t >= 13000L && t < 23000L;
    }

    private static boolean isSword(Material material) {
        return material != null && material.name().endsWith("_SWORD");
    }

    private static boolean isSpear(Material material) {
        return material != null && material.name().endsWith("_SPEAR");
    }

    private record Combo(long lastMs, int index) {}
}
