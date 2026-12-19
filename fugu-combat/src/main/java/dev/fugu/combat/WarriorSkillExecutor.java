package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.combat.BossStanceSignals;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/** Executes all 8 Warrior skills, evolutions, heavy attack, guard DR, and counter stance. */
final class WarriorSkillExecutor {
    private final SkillService skills;
    private final Map<UUID, GuardState> guards = new ConcurrentHashMap<>();
    private final Map<UUID, Long> guardThornsIcdUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> guardSoulIcdUntilMs = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> reflectingGuard = ThreadLocal.withInitial(() -> false);
    private final Map<UUID, CounterState> counters = new ConcurrentHashMap<>();
    private final Map<UUID, Long> warcryUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Double> warcryBonus = new ConcurrentHashMap<>();
    private final Map<UUID, Long> ultEmpowerUntilMs = new ConcurrentHashMap<>();
    private final List<MagmaZone> magmaZones = new CopyOnWriteArrayList<>();

    WarriorSkillExecutor(SkillService skills) {
        this.skills = skills;
    }

    boolean execute(Player player, SkillDefinition definition, SkillItem item, CombatStats stats) {
        return switch (definition.id()) {
            case CombatSkills.WARRIOR_CLEAVE -> cleave(player, item, stats);
            case CombatSkills.WARRIOR_CHARGE -> charge(player, item, stats);
            case CombatSkills.WARRIOR_GUARD -> guard(player, item, stats);
            case CombatSkills.WARRIOR_SLAM -> slam(player, item, stats);
            case CombatSkills.WARRIOR_WHIRLWIND -> whirlwind(player, item, stats);
            case CombatSkills.WARRIOR_WARCRY -> warcry(player, item, stats);
            case CombatSkills.WARRIOR_COUNTER -> counter(player, item, stats);
            case CombatSkills.WARRIOR_ULT -> ult(player, item, stats);
            default -> false;
        };
    }

    void tick() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, GuardState> entry : guards.entrySet()) {
            GuardState state = entry.getValue();
            if (now >= state.untilMs()) {
                guards.remove(entry.getKey(), state);
                if (state.evolved()) {
                    Player player = skills.plugin().getServer().getPlayer(entry.getKey());
                    if (player != null && player.isOnline() && !player.isDead()) {
                        CombatStats stats = skills.statsService().stats(player);
                        double base = WeaponPowerMath.weaponBase(player);
                        double radius = 5.0 + skills.effectiveAoeBonus(player, stats);
                        for (LivingEntity target : skills.nearbyHostiles(player, player.getLocation(), radius)) {
                            target.setNoDamageTicks(0);
                            skills.dealSkillDamage(player, target, base, 1.1, state.item(), stats);
                        }
                        player.getWorld()
                                .spawnParticle(
                                        Particle.END_ROD,
                                        player.getLocation().add(0, 1.0, 0),
                                        24,
                                        1.6,
                                        0.5,
                                        1.6,
                                        0.08);
                        player.getWorld()
                                .playSound(player.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.0f, 1.4f);
                    }
                }
            }
        }
        for (Map.Entry<UUID, CounterState> entry : counters.entrySet()) {
            CounterState state = entry.getValue();
            if (now >= state.untilMs()) {
                if (counters.remove(entry.getKey(), state)) {
                    Player player = skills.plugin().getServer().getPlayer(entry.getKey());
                    if (player != null && player.isOnline() && !player.isDead()) {
                        fireForwardCounterExpiry(player, state.item());
                    }
                }
            }
        }
        warcryUntilMs.entrySet().removeIf(e -> now >= e.getValue());
        warcryBonus.keySet().removeIf(id -> !warcryUntilMs.containsKey(id));
        ultEmpowerUntilMs.entrySet().removeIf(e -> now >= e.getValue());
        guardThornsIcdUntilMs.entrySet().removeIf(e -> now >= e.getValue());
        guardSoulIcdUntilMs.entrySet().removeIf(e -> now >= e.getValue());

        for (MagmaZone zone : magmaZones) {
            if (now >= zone.expiryMs()) {
                magmaZones.remove(zone);
                continue;
            }
            if (now - zone.lastTickAtMs() < 1_000L) {
                continue;
            }
            zone.lastTickAtMs(now);
            Player owner = skills.plugin().getServer().getPlayer(zone.ownerId());
            if (owner == null
                    || !owner.isOnline()
                    || zone.center().getWorld() == null
                    || !owner.getWorld().equals(zone.center().getWorld())) {
                continue;
            }
            CombatStats stats = skills.statsService().stats(owner);
            double base = WeaponPowerMath.weaponBase(owner);
            for (LivingEntity target : skills.nearbyHostiles(owner, zone.center(), zone.radius())) {
                target.setNoDamageTicks(0);
                skills.dealSkillDamage(owner, target, base, 0.55, zone.item(), stats);
                if (!skills.isDummy(target)) {
                    target.setFireTicks(Math.max(target.getFireTicks(), 40));
                }
            }
            zone.center()
                    .getWorld()
                    .spawnParticle(
                            Particle.LAVA,
                            zone.center().clone().add(0, 0.2, 0),
                            12,
                            zone.radius() * 0.4,
                            0.15,
                            zone.radius() * 0.4,
                            0.02);
        }
    }

    void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        guards.remove(playerId);
        guardThornsIcdUntilMs.remove(playerId);
        guardSoulIcdUntilMs.remove(playerId);
        counters.remove(playerId);
        warcryUntilMs.remove(playerId);
        warcryBonus.remove(playerId);
        ultEmpowerUntilMs.remove(playerId);
    }

    void stop() {
        guards.clear();
        guardThornsIcdUntilMs.clear();
        guardSoulIcdUntilMs.clear();
        reflectingGuard.remove();
        counters.clear();
        warcryUntilMs.clear();
        warcryBonus.clear();
        ultEmpowerUntilMs.clear();
        magmaZones.clear();
    }

    double incomingDamageMultiplier(Player player) {
        if (player == null) {
            return 1.0;
        }
        GuardState state = guards.get(player.getUniqueId());
        if (state == null) {
            return 1.0;
        }
        if (System.currentTimeMillis() >= state.untilMs()) {
            return 1.0;
        }
        return 0.60;
    }

    /** Pure read (B-243a QoL bridge): an unexpired counter stance is active. No removal. */
    public boolean hasActiveCounter(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        CounterState state = counters.get(playerId);
        return state != null && System.currentTimeMillis() < state.untilMs();
    }

    /**
     * Pure read (B-243a QoL bridge): guard reflection (T3) would trigger on damage.
     * Mirrors {@code onGuardDamaged}: active guard whose item unique tier is at least 3.
     */
    public boolean hasActiveGuardReflect(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        GuardState state = guards.get(playerId);
        return state != null
                && System.currentTimeMillis() < state.untilMs()
                && state.item() != null
                && state.item().uniqueTier() >= 3;
    }

    double warcryDamageBonusPercent(Player player) {
        if (player == null) {
            return 0.0;
        }
        long now = System.currentTimeMillis();
        double bonus = 0.0;
        Long until = warcryUntilMs.get(player.getUniqueId());
        if (until != null && now < until) {
            bonus += warcryBonus.getOrDefault(player.getUniqueId(), 18.0);
        }
        Long ultUntil = ultEmpowerUntilMs.get(player.getUniqueId());
        if (ultUntil != null && now < ultUntil) {
            bonus += 20.0;
        }
        return bonus;
    }

    void onGuardDamaged(Player player, org.bukkit.entity.Entity attacker) {
        if (player == null || player.isDead() || Boolean.TRUE.equals(reflectingGuard.get())) {
            return;
        }
        if (!(attacker instanceof LivingEntity living)
                || attacker instanceof Player
                || living.isDead()
                || !living.isValid()
                || living.getScoreboardTags().contains(NecroMinionManager.TAG_MINION)
                || PetTargetGuard.isProtectedPet(living)) {
            return;
        }
        long now = System.currentTimeMillis();
        GuardState state = guards.get(player.getUniqueId());
        if (state == null || now >= state.untilMs()) {
            return;
        }
        if (skills.souls() != null
                && now >= guardSoulIcdUntilMs.getOrDefault(player.getUniqueId(), 0L)) {
            guardSoulIcdUntilMs.put(player.getUniqueId(), now + 500L);
            skills.souls().add(player, 6);
        }
        if (state.item().uniqueTier() < 3) {
            return;
        }
        if (now < guardThornsIcdUntilMs.getOrDefault(player.getUniqueId(), 0L)) {
            return;
        }
        guardThornsIcdUntilMs.put(player.getUniqueId(), now + 500L);
        reflectingGuard.set(true);
        try {
            CombatStats stats = skills.statsService().stats(player);
            double base = WeaponPowerMath.weaponBase(player);
            double radius = Math.max(1.0, 4.5 + skills.effectiveAoeBonus(player, stats));
            for (LivingEntity target : skills.nearbyHostiles(player, player.getLocation(), radius)) {
                target.setNoDamageTicks(0);
                skills.dealSkillDamage(player, target, base, 0.70, state.item(), stats);
            }
            player.getWorld()
                    .spawnParticle(
                            Particle.END_ROD,
                            player.getLocation().add(0, 1.0, 0),
                            16,
                            1.2,
                            0.4,
                            1.2,
                            0.06);
        } finally {
            reflectingGuard.remove();
        }
    }

    boolean tryTriggerCounter(Player player, EntityDamageEvent event) {
        if (player == null || event == null) {
            return false;
        }
        CounterState state = counters.get(player.getUniqueId());
        if (state == null || System.currentTimeMillis() >= state.untilMs()) {
            return false;
        }
        EntityDamageEvent.DamageCause cause = event.getCause();
        if (cause == EntityDamageEvent.DamageCause.VOID
                || cause == EntityDamageEvent.DamageCause.SUICIDE
                || cause == EntityDamageEvent.DamageCause.KILL
                || cause == EntityDamageEvent.DamageCause.STARVATION
                || cause == EntityDamageEvent.DamageCause.DROWNING) {
            return false;
        }
        boolean isAttack =
                event instanceof EntityDamageByEntityEvent
                        || cause == EntityDamageEvent.DamageCause.PROJECTILE
                        || cause == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                        || cause == EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK
                        || cause == EntityDamageEvent.DamageCause.MAGIC;
        if (!isAttack) {
            return false;
        }
        if (!counters.remove(player.getUniqueId(), state)) {
            return false;
        }
        // B-275 §3.3-5: カウンター成立を体勢蓄積側へ通知する（1 カウンターにつき 1 回）。
        BossStanceSignals.emitCounter(
                player.getUniqueId(), CombatBossElement.resolveDamageSource(event));
        if (skills.souls() != null) {
            skills.souls().add(player, 6);
        }
        int tier = state.item().uniqueTier();
        CombatStats stats = skills.statsService().stats(player);
        boolean evolved = state.item().evolved();
        double radius = Math.max(1.0, (evolved ? 6.0 : 4.5) + skills.effectiveAoeBonus(player, stats));
        double base = WeaponPowerMath.weaponBase(player);
        double mult = (evolved ? 2.5 : 2.0) * (tier >= 2 ? 1.20 : 1.0);
        double bonusCrit = evolved ? 100.0 : 25.0;
        for (LivingEntity target : skills.nearbyHostiles(player, player.getLocation(), radius)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, state.item(), stats, ElementType.FIRE, bonusCrit);
            if (!skills.isDummy(target)) {
                target.setFireTicks(Math.max(target.getFireTicks(), 60));
            }
        }
        if (tier >= 3) {
            skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.WARRIOR_COUNTER, 3_000L);
        }
        World world = player.getWorld();
        Location center = player.getLocation().add(0, 1.0, 0);
        world.spawnParticle(Particle.EXPLOSION, center, 4, 0.5, 0.3, 0.5, 0.0);
        world.spawnParticle(Particle.FLAME, center, 28, radius * 0.4, 0.4, radius * 0.4, 0.06);
        world.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 1.1f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "業火一閃・反撃！" : "破岩のカウンター！", NamedTextColor.GOLD));
        return true;
    }

    SkillService.HeavyAttackOutcome warriorHeavy(
            Player player, boolean comboEnhanced, double bonusDamagePercent) {
        CombatStats stats = skills.statsService().stats(player);
        double radius = Math.max(1.0, (comboEnhanced ? 5.5 : 4.5) + skills.effectiveAoeBonus(player, stats));
        Vector dir = flatForward(player);
        Location origin = player.getLocation();
        double base = WeaponPowerMath.weaponBase(player);
        double heavyScale = 1.0 + Math.max(-80.0, bonusDamagePercent) / 100.0;
        double mult = (comboEnhanced ? 2.15 : 1.45) * heavyScale;
        int hits = 0;
        boolean hitAny = false;
        for (LivingEntity target : skills.nearbyHostiles(player, origin, radius)) {
            Vector flat = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (flat.lengthSquared() >= 0.04 && !comboEnhanced && flat.normalize().dot(dir) < 0.05) {
                continue;
            }
            boolean dummy = skills.isDummy(target);
            target.setNoDamageTicks(0);
            boolean real = skills.dealDirectCombatDamage(player, target, base, mult, ElementType.FIRE, stats);
            if (real) {
                hits++;
            }
            if (real || dummy) {
                hitAny = true;
            }
        }
        if (comboEnhanced) {
            skills.grantAbsorptionShield(player, 4.0, 120);
        }
        Location arcPos = origin.clone().add(dir.clone().multiply(2.0)).add(0, 1.1, 0);
        player.getWorld().spawnParticle(Particle.SWEEP_ATTACK, arcPos, 3, 0.8, 0.2, 0.8, 0);
        player.getWorld().spawnParticle(Particle.FLAME, arcPos, 14, 1.0, 0.3, 1.0, 0.03);
        player.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.0f, comboEnhanced ? 0.75f : 0.9f);
        ActionBarOutbox.show("FuguCombat", player,
                Component.text(comboEnhanced ? "戦斧衝撃波（連携）！" : "豪剣重撃！", NamedTextColor.GOLD));
        return new SkillService.HeavyAttackOutcome(hits, hitAny);
    }

    private boolean cleave(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double radius = (evolved ? 6.0 : 4.5) + (tier >= 1 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double dotThreshold = evolved ? 0.05 : 0.25;
        Location origin = player.getLocation();
        Vector dir = flatForward(player);
        double base = WeaponPowerMath.weaponBase(player);
        double mult = (evolved ? 1.60 : 1.35) * (tier >= 3 ? 1.20 : 1.0);
        int fireTicks = Math.max(evolved ? 80 : 0, tier >= 3 ? 60 : (tier >= 2 ? 40 : 0));
        for (LivingEntity target : skills.nearbyHostiles(player, origin, radius)) {
            Vector flat = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (flat.lengthSquared() >= 0.04 && flat.normalize().dot(dir) < dotThreshold) {
                continue;
            }
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, item, stats);
            if (fireTicks > 0 && !skills.isDummy(target)) {
                target.setFireTicks(Math.max(target.getFireTicks(), fireTicks));
            }
        }
        Location fx = origin.clone().add(dir.clone().multiply(2.2)).add(0, 1.1, 0);
        player.getWorld().spawnParticle(Particle.SWEEP_ATTACK, fx, 4, 1.0, 0.2, 1.0, 0);
        player.getWorld().spawnParticle(Particle.FLAME, fx, 20, 1.2, 0.3, 1.2, 0.04);
        player.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 1.0f, 0.9f);
        player.playSound(origin, Sound.ITEM_FIRECHARGE_USE, 0.8f, 1.1f);
        if (evolved) {
            long delay = CooldownMath.scaleTicks(4L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline() || player.isDead()) {
                                    return;
                                }
                                Vector curDir = flatForward(player);
                                Location curLoc = player.getLocation();
                                for (LivingEntity target : skills.nearbyHostiles(player, curLoc, radius)) {
                                    Vector flat = target.getLocation().toVector().subtract(curLoc.toVector()).setY(0);
                                    if (flat.lengthSquared() >= 0.04 && flat.normalize().dot(curDir) < dotThreshold) {
                                        continue;
                                    }
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, 0.70 * (tier >= 3 ? 1.20 : 1.0), item, stats);
                                }
                                curLoc.getWorld()
                                        .spawnParticle(
                                                Particle.FLAME,
                                                curLoc.clone().add(curDir.multiply(2.2)).add(0, 1.1, 0),
                                                22,
                                                1.3,
                                                0.3,
                                                1.3,
                                                0.05);
                            },
                            delay);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "紅蓮大薙ぎ！" : "豪剣薙ぎ！", NamedTextColor.GOLD));
        return true;
    }

    private boolean charge(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Vector dir = flatForward(player);
        double velMult = (evolved ? 1.55 : 1.25) + (tier >= 1 ? 0.25 : 0.0);
        player.setVelocity(dir.clone().multiply(velMult).setY(0.25));
        double base = WeaponPowerMath.weaponBase(player);
        double radius = 2.8 + skills.effectiveAoeBonus(player, stats);
        Set<UUID> hitIds = new HashSet<>();
        long step = CooldownMath.scaleTicks(2L, skills.effectiveCastSpeed(player, stats));
        for (int i = 0; i < 3; i++) {
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline() || player.isDead()) {
                                    return;
                                }
                                Location at = player.getLocation();
                                for (LivingEntity target : skills.nearbyHostiles(player, at, radius)) {
                                    if (!hitIds.add(target.getUniqueId())) {
                                        continue;
                                    }
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, evolved ? 1.45 : 1.25, item, stats);
                                    if (!skills.isDummy(target)) {
                                        Vector kb = target.getLocation().toVector().subtract(at.toVector()).setY(0);
                                        if (kb.lengthSquared() < 1.0e-4) {
                                            kb = dir.clone();
                                        } else {
                                            kb.normalize();
                                        }
                                        target.setVelocity(kb.multiply(0.85).setY(0.3));
                                    }
                                }
                                at.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, at.clone().add(0, 1, 0), 14, 0.5, 0.4, 0.5, 0.06);
                            },
                            i * step);
        }
        if (evolved || tier >= 2) {
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline() || player.isDead()) {
                                    return;
                                }
                                if (evolved || tier >= 3) {
                                    Location end = player.getLocation();
                                    double shockRadius = 4.2 + (tier >= 3 ? 1.5 : 0.0) + skills.effectiveAoeBonus(player, stats);
                                    for (LivingEntity target : skills.nearbyHostiles(player, end, shockRadius)) {
                                        hitIds.add(target.getUniqueId());
                                        target.setNoDamageTicks(0);
                                        skills.dealSkillDamage(player, target, base, evolved ? 0.95 : 0.75, item, stats);
                                        target.addPotionEffect(
                                                new PotionEffect(PotionEffectType.SLOWNESS, 60, 1, false, true, true));
                                    }
                                    end.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, end.clone().add(0, 0.6, 0), 28, 1.5, 0.4, 1.5, 0.08);
                                    end.getWorld().playSound(end, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.7f, 1.4f);
                                }
                                if (tier >= 2 && !hitIds.isEmpty()) {
                                    skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.WARRIOR_CHARGE, 2_000L);
                                }
                            },
                            3 * step + 1L);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 0.7f, 1.3f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "迅雷破城！" : "突撃突破！", NamedTextColor.AQUA));
        return true;
    }

    private boolean guard(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        long durationMs = (evolved ? 6_500L : 5_000L) + (tier >= 2 ? 2_000L : 0L);
        int durationTicks = (int) Math.max(20L, durationMs / 50L);
        guards.put(player.getUniqueId(), new GuardState(System.currentTimeMillis() + durationMs, evolved, item));
        double absorb = (evolved ? 10.0 : 6.0) * (tier >= 1 ? 1.20 : 1.0);
        skills.grantAbsorptionShield(player, absorb, durationTicks);
        player.addPotionEffect(
                new PotionEffect(PotionEffectType.RESISTANCE, durationTicks, 0, false, true, true));
        double tauntRadius = (evolved ? 7.5 : 6.0) + skills.effectiveAoeBonus(player, stats);
        for (LivingEntity target : skills.nearbyHostiles(player, player.getLocation(), tauntRadius)) {
            if (target instanceof Mob mob) {
                mob.setTarget(player);
            }
            target.addPotionEffect(
                    new PotionEffect(PotionEffectType.WEAKNESS, 100, evolved ? 1 : 0, false, true, true));
        }
        if (evolved) {
            double allyAbsorb = 6.0 * (tier >= 1 ? 1.20 : 1.0);
            for (Player ally : skills.nearbyAllies(player, player.getLocation(), 6.0)) {
                if (!ally.equals(player)) {
                    skills.grantAbsorptionShield(player, ally, allyAbsorb, durationTicks);
                }
            }
        }
        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1.0, 0), 20, 0.8, 0.6, 0.8, 0.04);
        player.playSound(player.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.0f, 0.9f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "金剛不壊！" : "鉄壁の構え！", NamedTextColor.GOLD));
        return true;
    }

    private boolean slam(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Vector dir = flatForward(player);
        player.setVelocity(new Vector(dir.getX() * 0.35, 0.45, dir.getZ() * 0.35));
        long delay = CooldownMath.scaleTicks(6L, skills.effectiveCastSpeed(player, stats));
        double base = WeaponPowerMath.weaponBase(player);
        skills.plugin()
                .getServer()
                .getScheduler()
                .runTaskLater(
                        skills.plugin(),
                        () -> {
                            if (!player.isOnline() || player.isDead()) {
                                return;
                            }
                            Location impact = player.getLocation();
                            double radius = (evolved ? 5.5 : 4.5) + (tier >= 1 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
                            double mult = (evolved ? 2.10 : 1.80) * (tier >= 3 ? 1.25 : 1.0);
                            double launchY = tier >= 2 ? 0.65 : 0.55;
                            int slowTicks = 60 + (tier >= 2 ? 40 : 0);
                            for (LivingEntity target : skills.nearbyHostiles(player, impact, radius)) {
                                target.setNoDamageTicks(0);
                                skills.dealSkillDamage(player, target, base, mult, item, stats);
                                if (!skills.isDummy(target)) {
                                    target.setVelocity(target.getVelocity().setY(launchY));
                                    if (tier >= 3) {
                                        target.setFireTicks(Math.max(target.getFireTicks(), 60));
                                    }
                                }
                                target.addPotionEffect(
                                        new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, 1, false, true, true));
                            }
                            impact.getWorld().spawnParticle(Particle.EXPLOSION, impact, 4, 0.7, 0.2, 0.7, 0.0);
                            impact.getWorld().spawnParticle(Particle.FLAME, impact, 24, radius * 0.4, 0.25, radius * 0.4, 0.05);
                            impact.getWorld().playSound(impact, Sound.BLOCK_ANVIL_LAND, 0.9f, 0.75f);
                            if (evolved) {
                                magmaZones.add(
                                        new MagmaZone(
                                                player.getUniqueId(),
                                                impact.clone(),
                                                radius * 0.85,
                                                System.currentTimeMillis() + 2_500L,
                                                item));
                            }
                        },
                        delay);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "マグマ裂震！" : "大地粉砕！", NamedTextColor.GOLD));
        return true;
    }

    private boolean whirlwind(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        int spins = (evolved ? 6 : 4) + (tier >= 1 ? 1 : 0);
        long step = CooldownMath.scaleTicks(5L, skills.effectiveCastSpeed(player, stats));
        double radius = (evolved ? 5.0 : 4.0) + (tier >= 2 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        for (int i = 0; i < spins; i++) {
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline() || player.isDead()) {
                                    return;
                                }
                                Location center = player.getLocation();
                                for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, evolved ? 0.75 : 0.70, item, stats);
                                    if ((evolved || tier >= 3) && !skills.isDummy(target)) {
                                        Vector pull = center.toVector().subtract(target.getLocation().toVector()).setY(0);
                                        if (pull.lengthSquared() > 0.25) {
                                            target.setVelocity(pull.normalize().multiply(0.28).setY(0.08));
                                        }
                                    }
                                }
                                center.getWorld().spawnParticle(Particle.SWEEP_ATTACK, center.clone().add(0, 1.0, 0), 4, 1.5, 0.2, 1.5, 0);
                                center.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, center.clone().add(0, 1.0, 0), 14, radius * 0.4, 0.3, radius * 0.4, 0.05);
                                player.playSound(center, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.8f, 1.15f);
                            },
                            i * step);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "嵐刃暴風！" : "旋風乱舞！", NamedTextColor.AQUA));
        return true;
    }

    private boolean warcry(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        long now = System.currentTimeMillis();
        long durationMs = 8_000L + (tier >= 1 ? 2_000L : 0L);
        int speedTicks = (int) Math.max(20L, durationMs / 50L);
        double bonusPct = (evolved ? 25.0 : 18.0) + (tier >= 2 ? 5.0 : 0.0);
        for (Player ally : skills.nearbyAllies(player, player.getLocation(), 10.0)) {
            UUID allyId = ally.getUniqueId();
            warcryUntilMs.put(allyId, now + durationMs);
            warcryBonus.put(allyId, bonusPct);
            ally.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, speedTicks, 0, false, true, true));
            if (evolved && !ally.equals(player)) {
                skills.souls().add(ally, 10);
            }
        }
        double enemyRadius = 8.0 + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        for (LivingEntity target : skills.nearbyHostiles(player, player.getLocation(), enemyRadius)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 0.50, item, stats);
            skills.applyVulnerability(target, 15.0, durationMs);
        }
        if (evolved || tier >= 3) {
            var maxAttr = player.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
            double healPct = evolved ? (tier >= 3 ? 0.20 : 0.15) : 0.08;
            skills.healEntity(player, player, maxHp * healPct, stats);
        }
        player.getWorld().spawnParticle(Particle.END_ROD, player.getLocation().add(0, 1.2, 0), 22, 1.5, 0.5, 1.5, 0.06);
        player.playSound(player.getLocation(), Sound.ENTITY_RAVAGER_ROAR, 0.85f, 1.1f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "戦神の鼓舞！" : "覇者の咆哮！", NamedTextColor.GOLD));
        return true;
    }

    private boolean counter(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        long durationMs = (evolved ? 3_000L : 2_500L) + (item.uniqueTier() >= 1 ? 500L : 0L);
        counters.put(player.getUniqueId(), new CounterState(System.currentTimeMillis() + durationMs, item));
        player.getWorld().spawnParticle(Particle.FLAME, player.getLocation().add(0, 1.0, 0), 16, 0.5, 0.5, 0.5, 0.02);
        player.playSound(player.getLocation(), Sound.ITEM_SHIELD_BLOCK, 0.9f, 1.4f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "業火の構え…" : "破岩の構え…", NamedTextColor.YELLOW));
        return true;
    }

    private void fireForwardCounterExpiry(Player player, SkillItem item) {
        CombatStats stats = skills.statsService().stats(player);
        double radius = 4.5 + skills.effectiveAoeBonus(player, stats);
        Vector dir = flatForward(player);
        Location origin = player.getLocation();
        double base = WeaponPowerMath.weaponBase(player);
        for (LivingEntity target : skills.nearbyHostiles(player, origin, radius)) {
            Vector flat = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (flat.lengthSquared() >= 0.04 && flat.normalize().dot(dir) < 0.15) {
                continue;
            }
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 1.40, item, stats);
        }
        player.getWorld().spawnParticle(Particle.SWEEP_ATTACK, origin.clone().add(dir.multiply(2.0)).add(0, 1, 0), 2, 0.5, 0.2, 0.5, 0);
        player.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.8f, 1.0f);
    }

    private boolean ult(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Vector dir = flatForward(player);
        Vector right = new Vector(-dir.getZ(), 0, dir.getX()).normalize();
        Location origin = player.getLocation();
        double length = (evolved ? 11.0 : 9.0) + (tier >= 1 ? 2.0 : 0.0) + skills.effectiveSkillRange(player, stats);
        double halfWidth = (evolved ? 5.5 : 4.5) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        double tierScale = tier >= 2 ? 1.15 : 1.0;
        int fireTicks = tier >= 2 ? 120 : 80;

        skills.grantAbsorptionShield(player, evolved ? 14.0 : 10.0, 160);
        int[] kills = {
            hitCorridor(
                    player, origin, dir, right, length, halfWidth, base, (evolved ? 3.80 : 3.60) * tierScale, fireTicks, item, stats)
        };
        spawnSlashLine(origin, dir, length);
        player.getWorld().playSound(origin, Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 0.85f);

        if (evolved) {
            ultEmpowerUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + 6_000L);
            long delay = CooldownMath.scaleTicks(8L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline() || player.isDead()) {
                                    return;
                                }
                                Location nowOrigin = player.getLocation();
                                Vector nowDir = flatForward(player);
                                Vector nowRight = new Vector(-nowDir.getZ(), 0, nowDir.getX()).normalize();
                                kills[0] += hitCorridor(
                                        player, nowOrigin, nowDir, nowRight, length, halfWidth, base, 2.20 * tierScale, fireTicks, item, stats);
                                spawnSlashLine(nowOrigin, nowDir, length);
                                nowOrigin.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, nowOrigin.clone().add(nowDir.multiply(4.0)).add(0, 1, 0), 1);
                                nowOrigin.getWorld().playSound(nowOrigin, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.9f, 1.0f);
                                if (tier >= 3 && kills[0] > 0) {
                                    long red = dev.fugu.combat.core.HunterTiers.ultCooldownReductionMillis(tier, kills[0]);
                                    if (red > 0L) {
                                        skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.WARRIOR_ULT, red);
                                    }
                                }
                            },
                            delay);
        } else if (tier >= 3 && kills[0] > 0) {
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTask(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                long red = dev.fugu.combat.core.HunterTiers.ultCooldownReductionMillis(tier, kills[0]);
                                if (red > 0L) {
                                    skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.WARRIOR_ULT, red);
                                }
                            });
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "終焉・紅蓮覇王斬！" : "天裂・覇王断！", NamedTextColor.GOLD));
        return true;
    }

    private int hitCorridor(
            Player player,
            Location origin,
            Vector dir,
            Vector right,
            double length,
            double halfWidth,
            double base,
            double mult,
            int fireTicks,
            SkillItem item,
            CombatStats stats) {
        int kills = 0;
        for (LivingEntity target : skills.nearbyHostiles(player, origin, length + 2.0)) {
            Vector rel = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
            double forward = rel.dot(dir);
            double side = Math.abs(rel.dot(right));
            if (forward < -1.0 || forward > length || side > halfWidth) {
                continue;
            }
            boolean wasDead = target.isDead();
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, item, stats);
            if (!skills.isDummy(target)) {
                target.setFireTicks(Math.max(target.getFireTicks(), fireTicks));
                if (!wasDead && target.isDead()) {
                    kills++;
                }
            }
        }
        return kills;
    }

    private static void spawnSlashLine(Location origin, Vector dir, double length) {
        World world = origin.getWorld();
        if (world == null) {
            return;
        }
        for (double d = 1.0; d <= length; d += 1.0) {
            Location at = origin.clone().add(dir.clone().multiply(d)).add(0, 1.1, 0);
            world.spawnParticle(Particle.FLAME, at, 8, 0.6, 0.4, 0.6, 0.04);
            world.spawnParticle(Particle.END_ROD, at, 3, 0.4, 0.3, 0.4, 0.02);
        }
    }

    private static Vector flatForward(Player player) {
        Vector dir = player.getLocation().getDirection().setY(0);
        if (dir.lengthSquared() < 1.0e-6) {
            return new Vector(0, 0, 1);
        }
        return dir.normalize();
    }

    private record GuardState(long untilMs, boolean evolved, SkillItem item) {}

    private record CounterState(long untilMs, SkillItem item) {}

    private static final class MagmaZone {
        private final UUID ownerId;
        private final Location center;
        private final double radius;
        private final long expiryMs;
        private final SkillItem item;
        private long lastTickAtMs;

        private MagmaZone(UUID ownerId, Location center, double radius, long expiryMs, SkillItem item) {
            this.ownerId = ownerId;
            this.center = center;
            this.radius = radius;
            this.expiryMs = expiryMs;
            this.item = item;
        }

        UUID ownerId() {
            return ownerId;
        }

        Location center() {
            return center;
        }

        double radius() {
            return radius;
        }

        long expiryMs() {
            return expiryMs;
        }

        SkillItem item() {
            return item;
        }

        long lastTickAtMs() {
            return lastTickAtMs;
        }

        void lastTickAtMs(long lastTickAtMs) {
            this.lastTickAtMs = lastTickAtMs;
        }
    }
}
