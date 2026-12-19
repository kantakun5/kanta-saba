package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Executes all 8 Priest skills, evolutions, ally buffs/shields, and purifying heavy wave. */
final class PriestSkillExecutor {
    private static final Set<EntityType> UNDEAD_TYPES =
            Set.of(
                    EntityType.ZOMBIE,
                    EntityType.ZOMBIE_VILLAGER,
                    EntityType.HUSK,
                    EntityType.DROWNED,
                    EntityType.SKELETON,
                    EntityType.STRAY,
                    EntityType.WITHER_SKELETON,
                    EntityType.PHANTOM,
                    EntityType.WITHER,
                    EntityType.ZOGLIN,
                    EntityType.SKELETON_HORSE,
                    EntityType.ZOMBIE_HORSE,
                    EntityType.BOGGED);

    private final SkillService skills;
    private final Map<UUID, Long> aegisUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> aegisEvolved = new ConcurrentHashMap<>();
    private final Map<UUID, Long> blessingUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Double> blessingBonus = new ConcurrentHashMap<>();
    private final Map<UUID, Long> blessingSoulUntilMs = new ConcurrentHashMap<>();
    private final List<BloomZone> bloomZones = new CopyOnWriteArrayList<>();

    PriestSkillExecutor(SkillService skills) {
        this.skills = skills;
    }

    boolean execute(Player player, SkillDefinition definition, SkillItem item, CombatStats stats) {
        return switch (definition.id()) {
            case CombatSkills.PRIEST_HEAL -> heal(player, item, stats);
            case CombatSkills.PRIEST_SMITE -> smite(player, item, stats);
            case CombatSkills.PRIEST_AEGIS -> aegis(player, item, stats);
            case CombatSkills.PRIEST_BLOOM -> bloom(player, item, stats);
            case CombatSkills.PRIEST_PURIFY -> purify(player, item, stats);
            case CombatSkills.PRIEST_BLESSING -> blessing(player, item, stats);
            case CombatSkills.PRIEST_LANCE -> lance(player, item, stats);
            case CombatSkills.PRIEST_ULT -> ult(player, item, stats);
            default -> false;
        };
    }

    void tick() {
        long now = System.currentTimeMillis();
        aegisUntilMs.entrySet().removeIf(e -> now >= e.getValue());
        aegisEvolved.keySet().removeIf(id -> !aegisUntilMs.containsKey(id));
        blessingUntilMs.entrySet().removeIf(e -> now >= e.getValue());
        blessingBonus.keySet().removeIf(id -> !blessingUntilMs.containsKey(id));
        blessingSoulUntilMs.entrySet().removeIf(e -> now >= e.getValue());

        for (BloomZone zone : bloomZones) {
            if (now >= zone.expiryMs()) {
                bloomZones.remove(zone);
                continue;
            }
            if (now - zone.lastTickAtMs() < 1_000L) {
                continue;
            }
            zone.lastTickAtMs(now);
            Player caster = skills.plugin().getServer().getPlayer(zone.ownerId());
            if (caster == null
                    || !caster.isOnline()
                    || zone.center().getWorld() == null
                    || !caster.getWorld().equals(zone.center().getWorld())) {
                continue;
            }
            CombatStats stats = skills.statsService().stats(caster);
            boolean evolved = zone.item().evolved();
            double healAmt = evolved ? 3.5 : 2.5;
            for (Player ally : skills.nearbyAllies(caster, zone.center(), zone.radius())) {
                skills.healEntity(caster, ally, healAmt, stats);
            }
            double base = WeaponPowerMath.weaponBase(caster);
            double dotMult = (evolved ? 1.00 : 0.80) * (zone.item().uniqueTier() >= 3 ? 1.25 : 1.0);
            for (LivingEntity target : skills.nearbyHostiles(caster, zone.center(), zone.radius())) {
                target.setNoDamageTicks(0);
                skills.dealSkillDamage(caster, target, base, dotMult, zone.item(), stats);
            }
            zone.center()
                    .getWorld()
                    .spawnParticle(
                            Particle.HAPPY_VILLAGER,
                            zone.center().clone().add(0, 0.5, 0),
                            14,
                            zone.radius() * 0.45,
                            0.4,
                            zone.radius() * 0.45,
                            0.02);
        }
    }

    void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        aegisUntilMs.remove(playerId);
        aegisEvolved.remove(playerId);
        blessingUntilMs.remove(playerId);
        blessingBonus.remove(playerId);
        blessingSoulUntilMs.remove(playerId);
    }

    void stop() {
        aegisUntilMs.clear();
        aegisEvolved.clear();
        blessingUntilMs.clear();
        blessingBonus.clear();
        blessingSoulUntilMs.clear();
        bloomZones.clear();
    }

    double incomingDamageMultiplier(Player player) {
        if (player == null) {
            return 1.0;
        }
        Long until = aegisUntilMs.get(player.getUniqueId());
        if (until == null || System.currentTimeMillis() >= until) {
            return 1.0;
        }
        return Boolean.TRUE.equals(aegisEvolved.get(player.getUniqueId())) ? 0.70 : 0.75;
    }

    double allyDamageBonusPercent(Player player) {
        if (player == null) {
            return 0.0;
        }
        Long until = blessingUntilMs.get(player.getUniqueId());
        if (until == null || System.currentTimeMillis() >= until) {
            return 0.0;
        }
        return blessingBonus.getOrDefault(player.getUniqueId(), 20.0);
    }

    int allySoulBonus(Player player) {
        return hasSoulBlessing(player) ? 2 : 0;
    }

    boolean hasSoulBlessing(Player player) {
        if (player == null) {
            return false;
        }
        Long until = blessingSoulUntilMs.get(player.getUniqueId());
        return until != null && System.currentTimeMillis() < until;
    }

    SkillService.HeavyAttackOutcome priestHeavy(
            Player player, boolean comboEnhanced, double bonusDamagePercent) {
        CombatStats stats = skills.statsService().stats(player);
        double range = 10.0 + skills.effectiveSkillRange(player, stats) * 0.5;
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        double base = WeaponPowerMath.weaponBase(player);
        double heavyScale = 1.0 + Math.max(-80.0, bonusDamagePercent) / 100.0;
        double mult = (comboEnhanced ? 1.90 : 1.35) * heavyScale;
        drawBeam(eye, dir, range, Particle.END_ROD, 0.7);
        drawBeam(eye, dir, range, Particle.HAPPY_VILLAGER, 1.2);
        player.playSound(eye, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.0f, 1.2f);

        int hits = 0;
        boolean hitAny = false;
        for (LivingEntity target : skills.nearbyHostiles(player, eye, range + 1.0)) {
            Vector to = target.getLocation().add(0, 1.0, 0).toVector().subtract(eye.toVector());
            double proj = to.dot(dir);
            if (proj < 0.0 || proj > range) {
                continue;
            }
            Vector closest = eye.toVector().add(dir.clone().multiply(proj));
            if (target.getLocation().add(0, 1.0, 0).toVector().distanceSquared(closest) > 3.2) {
                continue;
            }
            boolean dummy = skills.isDummy(target);
            target.setNoDamageTicks(0);
            boolean real = skills.dealDirectCombatDamage(player, target, base, mult, ElementType.LIGHT, stats);
            if (real) {
                hits++;
            }
            if (real || dummy) {
                hitAny = true;
            }
        }
        double healBase = comboEnhanced ? 5.0 : 3.0;
        for (Player ally : skills.nearbyAllies(player, eye, range)) {
            if (ally.equals(player)) {
                skills.healEntity(player, ally, healBase, stats);
                continue;
            }
            Vector to = ally.getLocation().add(0, 1.0, 0).toVector().subtract(eye.toVector());
            double proj = to.dot(dir);
            if (proj >= 0.0 && proj <= range) {
                Vector closest = eye.toVector().add(dir.clone().multiply(proj));
                if (ally.getLocation().add(0, 1.0, 0).toVector().distanceSquared(closest) <= 4.0) {
                    skills.healEntity(player, ally, healBase, stats);
                }
            }
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(comboEnhanced ? "聖光浄化波（連携）！" : "聖光波！", NamedTextColor.GOLD));
        return new SkillService.HeavyAttackOutcome(hits, hitAny);
    }

    private boolean heal(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double radius = (evolved ? 13.0 : 10.0) + (tier >= 2 ? 2.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double healBase = (evolved ? 10.15 : 7.0) * (tier >= 1 ? 1.15 : 1.0);
        for (Player ally : skills.nearbyAllies(player, player.getLocation(), radius)) {
            double intended = skills.scaledHealAmount(player, healBase, stats);
            double healed = skills.healEntity(player, ally, healBase, stats);
            double overheal = Math.max(0.0, intended - healed);
            ally.removePotionEffect(PotionEffectType.POISON);
            ally.removePotionEffect(PotionEffectType.WITHER);
            ally.removePotionEffect(PotionEffectType.WEAKNESS);
            if (evolved) {
                ally.addPotionEffect(
                        new PotionEffect(PotionEffectType.REGENERATION, 100, 1, false, true, true));
            }
            if ((evolved || tier >= 3) && overheal > 0.01) {
                skills.grantAbsorptionShield(player, ally, Math.max(4.0, Math.min(10.0, overheal)), 120);
            }
        }
        skills.souls().add(player, 10);
        player.getWorld()
                .spawnParticle(
                        Particle.HAPPY_VILLAGER,
                        player.getLocation().add(0, 1.2, 0),
                        22,
                        2.0,
                        0.6,
                        2.0,
                        0.03);
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7f, 1.5f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "大聖癒！ ソウル+10" : "癒やしの光！ ソウル+10", NamedTextColor.GREEN));
        return true;
    }

    private boolean smite(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double range = 18.0 + skills.effectiveSkillRange(player, stats);
        LivingEntity target = skills.raycastEntity(player, range);
        Location impact;
        if (target != null) {
            impact = target.getLocation().clone();
        } else {
            Location eye = player.getEyeLocation();
            Vector dir = eye.getDirection().normalize();
            RayTraceResult blockHit =
                    player.getWorld().rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
            impact = blockHit != null ? blockHit.getHitPosition().toLocation(player.getWorld()) : eye.clone().add(dir.multiply(10.0));
        }
        double base = WeaponPowerMath.weaponBase(player);
        double baseMult = (evolved ? 1.75 : 1.45) * (tier >= 1 ? 1.15 : 1.0);
        double undeadMult = tier >= 2 ? 1.55 : 1.35;
        double splashUndeadMult = tier >= 2 ? 1.30 : 1.15;
        if (target != null) {
            double mult = UNDEAD_TYPES.contains(target.getType()) ? baseMult * undeadMult : baseMult;
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, item, stats);
            if (evolved) {
                target.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 60, 0, false, true, true));
            }
        }
        if (evolved || tier >= 3 || target == null) {
            double splashRadius = (evolved ? 3.5 : 2.5) + skills.effectiveAoeBonus(player, stats);
            for (LivingEntity extra : skills.nearbyHostiles(player, impact, splashRadius)) {
                if (extra.equals(target)) {
                    continue;
                }
                double mult = UNDEAD_TYPES.contains(extra.getType()) ? baseMult * splashUndeadMult : baseMult * 0.75;
                extra.setNoDamageTicks(0);
                skills.dealSkillDamage(player, extra, base, mult, item, stats);
                if (evolved) {
                    extra.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 60, 0, false, true, true));
                }
            }
        }
        World world = impact.getWorld();
        if (world != null) {
            for (double y = 0.2; y <= 5.0; y += 0.6) {
                world.spawnParticle(Particle.END_ROD, impact.clone().add(0, y, 0), 3, 0.25, 0.1, 0.25, 0.01);
            }
            world.playSound(impact, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.6f, 1.7f);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "裁きの天柱！" : "天罰の閃光！", NamedTextColor.YELLOW));
        return true;
    }

    private boolean aegis(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        long now = System.currentTimeMillis();
        long durationMs = (evolved ? 10_000L : 8_000L) + (tier >= 2 ? 2_000L : 0L);
        int durationTicks = (int) Math.max(20L, durationMs / 50L);
        double absorb = (evolved ? 12.0 : 8.0) * (tier >= 1 ? 1.20 : 1.0);
        double radius = 10.0 + skills.effectiveAoeBonus(player, stats);
        for (Player ally : skills.nearbyAllies(player, player.getLocation(), radius)) {
            UUID allyId = ally.getUniqueId();
            aegisUntilMs.put(allyId, now + durationMs);
            aegisEvolved.put(allyId, evolved);
            skills.grantAbsorptionShield(player, ally, absorb, durationTicks);
            if (evolved || tier >= 3) {
                ally.addPotionEffect(new PotionEffect(PotionEffectType.RESISTANCE, durationTicks, 0, false, true, true));
            }
            ally.getWorld().spawnParticle(Particle.END_ROD, ally.getLocation().add(0, 1.1, 0), 12, 0.4, 0.5, 0.4, 0.03);
        }
        skills.souls().add(player, 8);
        player.playSound(player.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1.0f, 1.3f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "不滅の聖壁！ ソウル+8" : "聖盾イージス！ ソウル+8", NamedTextColor.GOLD));
        return true;
    }

    private boolean bloom(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Location center = player.getLocation().clone();
        double radius = (evolved ? 8.5 : 6.5) + (tier >= 1 ? 1.5 : 0.0) + skills.effectiveAoeBonus(player, stats);
        long durationMs = (evolved ? 8_000L : 6_000L) + (tier >= 2 ? 2_000L : 0L);
        bloomZones.add(new BloomZone(player.getUniqueId(), center, radius, System.currentTimeMillis() + durationMs, item));
        skills.healEntity(player, player, evolved ? 3.5 : 2.5, stats);
        center.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, center.clone().add(0, 0.5, 0), 20, radius * 0.4, 0.4, radius * 0.4, 0.02);
        player.playSound(center, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1.0f, 1.4f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "世界樹の祝福！" : "生命の祈り！", NamedTextColor.GREEN));
        return true;
    }

    private boolean purify(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Location center = player.getLocation();
        double radius = (evolved ? 8.0 : 6.0) + (tier >= 1 ? 2.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 1.35, item, stats);
            if (!skills.isDummy(target)) {
                Vector kb = target.getLocation().toVector().subtract(center.toVector()).setY(0);
                if (kb.lengthSquared() < 1.0e-4) {
                    kb = new Vector(0, 0, 1);
                } else {
                    kb.normalize();
                }
                target.setVelocity(kb.multiply(evolved ? 1.15 : 0.85).setY(0.3));
            }
            if (evolved) {
                skills.applyVulnerability(target, 15.0, 6_000L);
            }
        }
        for (Player ally : skills.nearbyAllies(player, center, radius)) {
            cleanseDebuffs(ally);
            ally.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 100, 0, false, true, true));
            if (evolved || tier >= 3) {
                skills.healEntity(player, ally, evolved ? 4.0 : 2.5, stats);
            }
        }
        center.getWorld().spawnParticle(Particle.END_ROD, center.clone().add(0, 1, 0), 26, radius * 0.4, 0.4, radius * 0.4, 0.08);
        player.playSound(center, Sound.BLOCK_BEACON_ACTIVATE, 0.9f, 1.6f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "聖域の大浄化！" : "浄化の波動！", NamedTextColor.AQUA));
        return true;
    }

    private boolean blessing(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        long now = System.currentTimeMillis();
        long durationMs = (evolved ? 12_000L : 10_000L) + (tier >= 1 ? 2_000L : 0L);
        int potTicks = (int) Math.max(20L, durationMs / 50L);
        double bonusPct = (evolved ? 25.0 : 20.0) + (tier >= 2 ? 5.0 : 0.0);
        double radius = 12.0 + skills.effectiveAoeBonus(player, stats);
        for (Player ally : skills.nearbyAllies(player, player.getLocation(), radius)) {
            UUID allyId = ally.getUniqueId();
            blessingUntilMs.put(allyId, now + durationMs);
            blessingBonus.put(allyId, bonusPct);
            ally.addPotionEffect(new PotionEffect(PotionEffectType.HASTE, potTicks, 0, false, true, true));
            ally.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, potTicks, 0, false, true, true));
            if (evolved) {
                skills.cooldowns().reduceAll(allyId, 2_000L);
            }
            if (tier >= 3) {
                blessingSoulUntilMs.put(allyId, now + durationMs);
                skills.souls().add(ally, 6);
            }
            ally.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, ally.getLocation().add(0, 1.3, 0), 12, 0.4, 0.4, 0.4, 0.03);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.7f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "天啓の賛歌！" : "戦女神の祝福！", NamedTextColor.GOLD));
        return true;
    }

    private boolean lance(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        boolean shatter = evolved || tier >= 3;
        fireLanceRay(player, item, stats, 1.85, shatter);
        if (evolved) {
            long delay = CooldownMath.scaleTicks(6L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (player.isOnline() && !player.isDead()) {
                                    fireLanceRay(player, item, stats, 1.45, true);
                                }
                            },
                            delay);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "天穿の双聖槍！" : "聖槍ジャッジメント！", NamedTextColor.YELLOW));
        return true;
    }

    private void fireLanceRay(Player player, SkillItem item, CombatStats stats, double mult, boolean shatter) {
        int tier = item.uniqueTier();
        double range = 18.0 + (tier >= 1 ? 3.0 : 0.0) + skills.effectiveSkillRange(player, stats);
        boolean noDecay = tier >= 2;
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        double base = WeaponPowerMath.weaponBase(player);
        drawBeam(eye, dir, range, Particle.END_ROD, 0.6);
        player.playSound(eye, Sound.ITEM_TRIDENT_THROW, 1.0f, 1.3f);

        int hitIdx = 0;
        for (LivingEntity target : skills.nearbyHostiles(player, eye, range + 1.0)) {
            Vector to = target.getLocation().add(0, 1.0, 0).toVector().subtract(eye.toVector());
            double proj = to.dot(dir);
            if (proj < 0.0 || proj > range) {
                continue;
            }
            Vector closest = eye.toVector().add(dir.clone().multiply(proj));
            if (target.getLocation().add(0, 1.0, 0).toVector().distanceSquared(closest) > 2.6) {
                continue;
            }
            double decay = noDecay ? 1.0 : Math.max(0.65, 1.0 - hitIdx * 0.15);
            hitIdx++;
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult * decay, item, stats);
            if (shatter) {
                for (LivingEntity splash : skills.nearbyHostiles(player, target.getLocation(), 2.5)) {
                    if (!splash.equals(target)) {
                        splash.setNoDamageTicks(0);
                        skills.dealSkillDamage(player, splash, base, 0.70, item, stats);
                    }
                }
                target.getWorld().spawnParticle(Particle.EXPLOSION, target.getLocation().add(0, 1, 0), 2, 0.3, 0.3, 0.3, 0);
            }
        }
        if (shatter && hitIdx == 0) {
            Location end = eye.clone().add(dir.clone().multiply(range));
            for (LivingEntity splash : skills.nearbyHostiles(player, end, 3.0)) {
                splash.setNoDamageTicks(0);
                skills.dealSkillDamage(player, splash, base, 0.85, item, stats);
            }
            if (end.getWorld() != null) {
                end.getWorld().spawnParticle(Particle.EXPLOSION, end, 3, 0.4, 0.4, 0.4, 0);
            }
        }
    }

    private boolean ult(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Location center = player.getLocation().clone();
        double radius = (evolved ? 15.0 : 12.0) + (tier >= 1 ? 2.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double healAmt = (evolved ? 18.0 : 14.0) * (tier >= 2 ? 1.25 : 1.0);
        for (Player ally : skills.nearbyAllies(player, center, radius)) {
            skills.healEntity(player, ally, healAmt, stats);
            skills.grantAbsorptionShield(player, ally, evolved ? 16.0 : 12.0, 200);
            cleanseDebuffs(ally);
            ally.getWorld().spawnParticle(Particle.TOTEM_OF_UNDYING, ally.getLocation().add(0, 1.2, 0), 16, 0.4, 0.6, 0.4, 0.08);
        }
        double base = WeaponPowerMath.weaponBase(player);
        int[] kills = {0};
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            boolean wasDead = target.isDead();
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, evolved ? 3.80 : 3.20, item, stats);
            if (!wasDead && target.isDead() && !skills.isDummy(target)) {
                kills[0]++;
            }
        }
        center.getWorld().spawnParticle(Particle.END_ROD, center.clone().add(0, 1.5, 0), 40, radius * 0.4, 1.5, radius * 0.4, 0.08);
        center.getWorld().playSound(center, Sound.BLOCK_BEACON_ACTIVATE, 1.0f, 1.1f);
        center.getWorld().playSound(center, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.7f, 1.4f);

        if (evolved) {
            bloomZones.add(new BloomZone(player.getUniqueId(), center, radius * 0.75, System.currentTimeMillis() + 10_000L, item));
            long delay = CooldownMath.scaleTicks(12L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline()
                                        || player.isDead()
                                        || center.getWorld() == null
                                        || !player.getWorld().equals(center.getWorld())) {
                                    return;
                                }
                                for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
                                    boolean wasDead = target.isDead();
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, 1.80, item, stats);
                                    if (!wasDead && target.isDead() && !skills.isDummy(target)) {
                                        kills[0]++;
                                    }
                                }
                                center.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, center.clone().add(0, 1.5, 0), 1);
                                center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 1.2f);
                                if (tier >= 3 && kills[0] > 0) {
                                    long red = dev.fugu.combat.core.HunterTiers.ultCooldownReductionMillis(tier, kills[0]);
                                    if (red > 0L) {
                                        skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.PRIEST_ULT, red);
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
                                    skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.PRIEST_ULT, red);
                                }
                            });
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "神域・ミカエル聖審判！" : "天光・セラフィム降臨！", NamedTextColor.GOLD));
        return true;
    }

    private static void cleanseDebuffs(Player ally) {
        ally.removePotionEffect(PotionEffectType.SLOWNESS);
        ally.removePotionEffect(PotionEffectType.WEAKNESS);
        ally.removePotionEffect(PotionEffectType.POISON);
        ally.removePotionEffect(PotionEffectType.WITHER);
        ally.removePotionEffect(PotionEffectType.BLINDNESS);
        ally.removePotionEffect(PotionEffectType.DARKNESS);
        ally.removePotionEffect(PotionEffectType.MINING_FATIGUE);
    }

    private static void drawBeam(Location start, Vector dir, double length, Particle particle, double step) {
        World world = start.getWorld();
        if (world == null || length <= 0.0) {
            return;
        }
        for (double d = 0.6; d <= length; d += step) {
            world.spawnParticle(particle, start.clone().add(dir.clone().multiply(d)), 1, 0.05, 0.05, 0.05, 0.0);
        }
    }

    private static final class BloomZone {
        private final UUID ownerId;
        private final Location center;
        private final double radius;
        private final long expiryMs;
        private final SkillItem item;
        private long lastTickAtMs;

        private BloomZone(UUID ownerId, Location center, double radius, long expiryMs, SkillItem item) {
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
