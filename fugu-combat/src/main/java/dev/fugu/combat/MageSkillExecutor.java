package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.RuneEffectAggregator.RuneModifiers;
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
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Executes all 8 Mage skills, evolutions, ranged basic bolts, and arcane heavy beam. */
final class MageSkillExecutor {
    private final SkillService skills;
    private final List<SanctuaryZone> sanctuaries = new CopyOnWriteArrayList<>();
    private final Map<UUID, Long> invulnUntilMs = new ConcurrentHashMap<>();

    MageSkillExecutor(SkillService skills) {
        this.skills = skills;
    }

    boolean execute(Player player, SkillDefinition definition, SkillItem item, CombatStats stats) {
        return switch (definition.id()) {
            case CombatSkills.MAGE_FIREBALL -> fireball(player, item, stats);
            case CombatSkills.MAGE_FROST_NOVA -> frostNova(player, item, stats);
            case CombatSkills.MAGE_SANCTUARY -> sanctuary(player, item, stats);
            case CombatSkills.MAGE_CHAIN_LIGHTNING -> chainLightning(player, item, stats);
            case CombatSkills.MAGE_BLINK -> blink(player, item, stats);
            case CombatSkills.MAGE_ARCANE_ORB -> arcaneOrb(player, item, stats);
            case CombatSkills.MAGE_GRAVITY -> gravity(player, item, stats);
            case CombatSkills.MAGE_ULT -> ult(player, item, stats);
            default -> false;
        };
    }

    void tick() {
        long now = System.currentTimeMillis();
        invulnUntilMs.entrySet().removeIf(e -> now >= e.getValue());
        for (SanctuaryZone zone : sanctuaries) {
            if (now >= zone.expiryMs()) {
                sanctuaries.remove(zone);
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
            double healAmount = evolved ? 4.2 : 3.0;
            for (Player ally : skills.nearbyAllies(caster, zone.center(), zone.radius())) {
                skills.healEntity(caster, ally, healAmount, stats);
                ally.removePotionEffect(PotionEffectType.WEAKNESS);
                ally.removePotionEffect(PotionEffectType.POISON);
                ally.removePotionEffect(PotionEffectType.WITHER);
                ally.removePotionEffect(PotionEffectType.SLOWNESS);
                if (evolved || zone.item().uniqueTier() >= 3) {
                    ally.addPotionEffect(
                            new PotionEffect(PotionEffectType.RESISTANCE, 40, 0, false, true, true));
                }
                if (evolved) {
                    skills.grantAbsorptionShield(caster, ally, 4.0, 60);
                }
            }
            double base = WeaponPowerMath.weaponBase(caster);
            double pulseMult = evolved ? 0.75 : 0.45;
            for (LivingEntity target : skills.nearbyHostiles(caster, zone.center(), zone.radius())) {
                target.setNoDamageTicks(0);
                skills.dealSkillDamage(caster, target, base, pulseMult, zone.item(), stats);
            }
            spawnRing(zone.center(), zone.radius(), Particle.END_ROD, 18);
            zone.center()
                    .getWorld()
                    .spawnParticle(
                            Particle.HAPPY_VILLAGER,
                            zone.center().clone().add(0, 0.4, 0),
                            10,
                            zone.radius() * 0.45,
                            0.3,
                            zone.radius() * 0.45,
                            0.02);
        }
    }

    void clear(UUID playerId) {
        if (playerId != null) {
            invulnUntilMs.remove(playerId);
        }
    }

    void stop() {
        sanctuaries.clear();
        invulnUntilMs.clear();
    }

    boolean isInvulnerable(Player player) {
        if (player == null) {
            return false;
        }
        Long until = invulnUntilMs.get(player.getUniqueId());
        return until != null && System.currentTimeMillis() < until;
    }

    void mageBasicBolt(Player player, int comboIndex) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return;
        }
        CombatStats stats = skills.statsService().stats(player);
        double range = 12.0 + Math.min(4.0, skills.effectiveSkillRange(player, stats) * 0.5);
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        LivingEntity target = skills.raycastEntity(player, range);
        ElementType element =
                switch (comboIndex) {
                    case 1 -> ElementType.ICE;
                    case 2 -> ElementType.LIGHTNING;
                    default -> ElementType.FIRE;
                };
        Particle trail =
                switch (element) {
                    case ICE -> Particle.SNOWFLAKE;
                    case LIGHTNING -> Particle.ELECTRIC_SPARK;
                    default -> Particle.FLAME;
                };
        double beamLen = target != null ? Math.min(range, eye.distance(target.getLocation().add(0, 1, 0))) : range;
        drawBeam(eye, dir, beamLen, trail, 0.8);
        player.playSound(eye, Sound.ENTITY_BLAZE_SHOOT, 0.55f, 1.35f + comboIndex * 0.15f);
        if (target != null) {
            double base = WeaponPowerMath.weaponBase(player);
            RuneModifiers mods = skills.activeModifiers(player);
            double basicScale = mods == null ? 1.0 : Math.max(0.20, 1.0 + mods.basicAttackPct() / 100.0);
            double mult = (comboIndex >= 2 ? 1.25 : (comboIndex == 1 ? 1.05 : 0.95)) * basicScale;
            target.setNoDamageTicks(0);
            skills.dealDirectCombatDamage(player, target, base, mult, element, stats);
        }
    }

    SkillService.HeavyAttackOutcome mageHeavy(
            Player player, boolean comboEnhanced, double bonusDamagePercent) {
        CombatStats stats = skills.statsService().stats(player);
        double range = 20.0 + skills.effectiveSkillRange(player, stats);
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        double base = WeaponPowerMath.weaponBase(player);
        double heavyScale = 1.0 + Math.max(-80.0, bonusDamagePercent) / 100.0;
        double mult = (comboEnhanced ? 2.0 : 1.4) * heavyScale;
        drawBeam(eye, dir, range, Particle.END_ROD, 0.7);
        drawBeam(eye, dir, range, Particle.WITCH, 1.4);
        player.playSound(eye, Sound.ENTITY_WARDEN_SONIC_BOOM, 0.65f, 1.4f);

        int hits = 0;
        boolean hitAny = false;
        LivingEntity firstHit = null;
        for (LivingEntity target : rayHostiles(player, eye, dir, range, 1.1)) {
            if (firstHit == null) {
                firstHit = target;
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
        if (comboEnhanced && firstHit != null) {
            double splashRadius = 2.5 + skills.effectiveAoeBonus(player, stats);
            Location splashCenter = firstHit.getLocation();
            for (LivingEntity extra : skills.nearbyHostiles(player, splashCenter, splashRadius)) {
                if (extra.equals(firstHit)) {
                    continue;
                }
                boolean dummy = skills.isDummy(extra);
                extra.setNoDamageTicks(0);
                boolean real =
                        skills.dealDirectCombatDamage(
                                player, extra, base, 1.2 * heavyScale, ElementType.FIRE, stats);
                if (real) {
                    hits++;
                }
                if (real || dummy) {
                    hitAny = true;
                }
            }
            Location burstLoc = splashCenter.add(0, 1, 0);
            burstLoc.getWorld().spawnParticle(Particle.SMALL_FLAME, burstLoc, 10, 0.45, 0.35, 0.45, 0.05);
            burstLoc.getWorld().spawnParticle(Particle.LAVA, burstLoc, 5, 0.35, 0.3, 0.35, 0.06);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(comboEnhanced ? "魔導貫通閃（連携）！" : "魔導貫通弾！", NamedTextColor.AQUA));
        return new SkillService.HeavyAttackOutcome(hits, hitAny);
    }

    private boolean fireball(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double maxRange = 22.0 + skills.effectiveSkillRange(player, stats);
        Location impact = raycastImpact(player, maxRange);
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        double dist = Math.min(maxRange, eye.distance(impact));
        drawBeam(eye, dir, dist, Particle.FLAME, 0.6);
        double radius = (evolved ? 5.0 : 3.5) + (tier >= 1 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        double mult = evolved ? 1.65 : 1.45;
        int fireTicks = (evolved ? 100 : 60) + (tier >= 2 ? 40 : 0);

        for (LivingEntity target : skills.nearbyHostiles(player, impact, radius)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, item, stats);
            if (!skills.isDummy(target)) {
                target.setFireTicks(Math.max(target.getFireTicks(), fireTicks));
            }
        }
        impact.getWorld().spawnParticle(Particle.LAVA, impact, 8, 0.45, 0.35, 0.45, 0.08);
        impact.getWorld().spawnParticle(Particle.SMALL_FLAME, impact, 14, 0.55, 0.35, 0.55, 0.05);
        impact.getWorld().spawnParticle(Particle.FLAME, impact, 14, radius * 0.4, 0.4, radius * 0.4, 0.05);
        impact.getWorld().playSound(impact, Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 1.05f);

        if (evolved || tier >= 3) {
            World world = impact.getWorld();
            double splitMult = evolved ? (tier >= 3 ? 0.85 : 0.70) : 0.50;
            long delay = CooldownMath.scaleTicks(6L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline()
                                        || player.isDead()
                                        || world == null
                                        || !player.getWorld().equals(world)) {
                                    return;
                                }
                                for (LivingEntity target : skills.nearbyHostiles(player, impact, radius + 0.8)) {
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, splitMult, item, stats);
                                }
                                world.spawnParticle(Particle.LAVA, impact, 16, radius * 0.5, 0.4, radius * 0.5, 0.04);
                                world.playSound(impact, Sound.ITEM_FIRECHARGE_USE, 0.9f, 0.9f);
                            },
                            delay);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "爆炎流星球！" : "紅蓮火球！", NamedTextColor.GOLD));
        return true;
    }

    private boolean frostNova(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Location center = player.getLocation();
        double radius = (evolved ? 7.0 : 5.5) + (tier >= 1 ? 1.5 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        double mult = evolved ? 1.50 : 1.30;
        int slowTicks = (evolved ? 100 : 60) + (tier >= 2 ? 30 : 0);
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, item, stats);
            target.addPotionEffect(
                    new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, 2, false, true, true));
            if (evolved || tier >= 3) {
                target.addPotionEffect(
                        new PotionEffect(PotionEffectType.WEAKNESS, 100, evolved ? 1 : 0, false, true, true));
            }
        }
        spawnRing(center, radius, Particle.SNOWFLAKE, 28);
        center.getWorld().spawnParticle(Particle.END_ROD, center.clone().add(0, 0.8, 0), 18, radius * 0.35, 0.3, radius * 0.35, 0.04);
        center.getWorld().playSound(center, Sound.BLOCK_GLASS_BREAK, 1.0f, 0.75f);

        if (evolved) {
            long delay = CooldownMath.scaleTicks(10L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline()
                                        || player.isDead()
                                        || !player.getWorld().equals(center.getWorld())) {
                                    return;
                                }
                                for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, 0.85, item, stats);
                                }
                                center.getWorld().spawnParticle(Particle.SNOWFLAKE, center.clone().add(0, 1, 0), 28, radius * 0.45, 0.5, radius * 0.45, 0.06);
                                center.getWorld().playSound(center, Sound.BLOCK_GLASS_BREAK, 0.9f, 1.3f);
                            },
                            delay);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "絶対零度界！" : "氷結ノヴァ！", NamedTextColor.AQUA));
        return true;
    }

    private boolean sanctuary(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Location center = player.getLocation().clone();
        double radius = (evolved ? 7.0 : 5.5) + (tier >= 1 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        long durationMs = (evolved ? 8_000L : 6_000L) + (tier >= 2 ? 2_000L : 0L);
        SanctuaryZone zone =
                new SanctuaryZone(player.getUniqueId(), center, radius, System.currentTimeMillis() + durationMs, item);
        sanctuaries.add(zone);
        // Immediate first heal & pulse on cast so the circle responds instantaneously.
        skills.healEntity(player, player, evolved ? 4.2 : 3.0, stats);
        if (evolved || tier >= 3) {
            player.addPotionEffect(
                    new PotionEffect(PotionEffectType.RESISTANCE, 40, 0, false, true, true));
        }
        spawnRing(center, radius, Particle.END_ROD, 22);
        center.getWorld().playSound(center, Sound.BLOCK_BEACON_ACTIVATE, 0.8f, 1.4f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "星穹の大聖域！" : "聖域の結界！", NamedTextColor.GREEN));
        return true;
    }

    private boolean chainLightning(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double range = 22.0 + skills.effectiveSkillRange(player, stats);
        LivingEntity current = skills.raycastEntity(player, range);
        if (current == null) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        int maxBounces = (evolved ? 6 : 4) + (tier >= 1 ? 1 : 0);
        double jumpRange = 6.0 + (tier >= 2 ? 2.0 : 0.0);
        double base = WeaponPowerMath.weaponBase(player);
        Set<UUID> hit = new HashSet<>();
        Location prevLoc = player.getEyeLocation();
        LivingEntity lastTarget = null;
        for (int bounce = 0; bounce < maxBounces && current != null; bounce++) {
            hit.add(current.getUniqueId());
            Location targetLoc = current.getLocation().add(0, 1.0, 0);
            Vector segment = targetLoc.toVector().subtract(prevLoc.toVector());
            double segLen = segment.length();
            if (segLen > 0.1) {
                drawBeam(prevLoc, segment.normalize(), segLen, Particle.ELECTRIC_SPARK, 0.5);
            }
            double mult = 1.25 * (evolved ? (1.0 + 0.10 * bounce) : 1.0);
            current.setNoDamageTicks(0);
            skills.dealSkillDamage(player, current, base, mult, item, stats);
            lastTarget = current;
            prevLoc = targetLoc;

            LivingEntity next = null;
            double bestDistSq = jumpRange * jumpRange;
            for (LivingEntity candidate : skills.nearbyHostiles(player, current.getLocation(), jumpRange)) {
                if (hit.contains(candidate.getUniqueId())) {
                    continue;
                }
                double dSq = candidate.getLocation().distanceSquared(current.getLocation());
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    next = candidate;
                }
            }
            current = next;
        }
        if ((evolved || tier >= 3) && lastTarget != null && lastTarget.isValid() && !lastTarget.isDead()) {
            lastTarget.setNoDamageTicks(0);
            skills.dealSkillDamage(player, lastTarget, base, evolved ? 0.90 : 0.65, item, stats);
            lastTarget.getWorld()
                    .spawnParticle(
                            Particle.ELECTRIC_SPARK,
                            lastTarget.getLocation().add(0, 1.5, 0),
                            24,
                            0.5,
                            1.2,
                            0.5,
                            0.08);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.65f, 1.5f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "天雷六連鎖！" : "連鎖雷撃！", NamedTextColor.YELLOW));
        return true;
    }

    private boolean blink(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        Location origin = player.getLocation().clone();
        Vector dir = player.getEyeLocation().getDirection().normalize();
        if (player.isOnGround() && dir.getY() < 0.0 && dir.getY() > -0.35) {
            Vector flat = dir.clone().setY(0.0);
            if (flat.lengthSquared() > 1.0e-4) {
                dir = flat.normalize();
            }
        }
        double maxDist =
                (evolved ? 11.0 : 8.0)
                        + (tier >= 1 ? 3.0 : 0.0)
                        + Math.min(3.0, skills.effectiveSkillRange(player, stats) * 0.4);
        Location dest = findSafeBlinkLocation(origin, dir, maxDist);
        dest.setYaw(origin.getYaw());
        dest.setPitch(origin.getPitch());

        double base = WeaponPowerMath.weaponBase(player);
        for (LivingEntity target : skills.nearbyHostiles(player, origin, 3.5)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 0.80, item, stats);
        }
        origin.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, origin.clone().add(0, 1, 0), 18, 0.6, 0.5, 0.6, 0.06);
        player.teleport(dest);
        dest.getWorld().spawnParticle(Particle.PORTAL, dest.clone().add(0, 1, 0), 22, 0.4, 0.6, 0.4, 0.1);
        player.playSound(dest, Sound.ENTITY_ENDERMAN_TELEPORT, 0.9f, 1.3f);
        skills.grantNextHitBuff(player, 20.0, 5_000L);

        if (evolved) {
            invulnUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + 500L);
        }
        if (evolved || tier >= 3) {
            for (LivingEntity target : skills.nearbyHostiles(player, dest, 4.0)) {
                target.setNoDamageTicks(0);
                skills.dealSkillDamage(player, target, base, evolved ? 0.95 : 0.70, item, stats);
            }
            dest.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, dest.clone().add(0, 1, 0), 22, 0.9, 0.5, 0.9, 0.06);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "次元跳躍！" : "空間転移！", NamedTextColor.AQUA));
        return true;
    }

    private boolean arcaneOrb(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        int count = (evolved ? 5 : 3) + (tier >= 1 ? 1 : 0);
        long step = CooldownMath.scaleTicks(4L, skills.effectiveCastSpeed(player, stats));
        double range = 18.0 + (tier >= 2 ? 3.0 : 0.0) + skills.effectiveSkillRange(player, stats);
        double seekRadius = 16.0 + (tier >= 2 ? 3.0 : 0.0);
        LivingEntity initial = skills.raycastEntity(player, range);
        double base = WeaponPowerMath.weaponBase(player);
        boolean[] soulAwarded = {false};

        for (int i = 0; i < count; i++) {
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline() || player.isDead()) {
                                    return;
                                }
                                LivingEntity target =
                                        (initial != null && skills.isHostileTarget(player, initial) && player.getWorld().equals(initial.getWorld()))
                                                ? initial
                                                : nearestHostile(player, player.getLocation(), seekRadius);
                                if (target == null) {
                                    return;
                                }
                                Location from = player.getEyeLocation();
                                Location to = target.getLocation().add(0, 1.0, 0);
                                Vector vec = to.toVector().subtract(from.toVector());
                                if (vec.lengthSquared() > 0.04) {
                                    drawBeam(from, vec.normalize(), Math.min(20.0, vec.length()), Particle.END_ROD, 0.7);
                                }
                                target.setNoDamageTicks(0);
                                boolean hit = skills.dealSkillDamage(player, target, base, 0.65, item, stats);
                                if (evolved || tier >= 3) {
                                    skills.applyVulnerability(target, 10.0, 5_000L);
                                }
                                if (evolved && !soulAwarded[0] && (hit || skills.isDummy(target))) {
                                    soulAwarded[0] = true;
                                    skills.souls().add(player, 8);
                                }
                                player.playSound(from, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.6f, 1.6f);
                            },
                            i * step);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "星屑五連弾！" : "魔力追尾弾！", NamedTextColor.LIGHT_PURPLE));
        return true;
    }

    private boolean gravity(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double range = 18.0 + skills.effectiveSkillRange(player, stats);
        Location center = raycastImpact(player, range);
        double radius = (evolved ? 7.0 : 5.5) + (tier >= 1 ? 1.5 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        int slowTicks = 40 + (tier >= 2 ? 30 : 0);

        pullAndBlast(player, center, radius, base, evolved ? 1.65 : 1.50, slowTicks, item, stats);
        if (evolved || tier >= 2) {
            long delayTicks = (evolved ? 12L : 20L) + (tier >= 2 ? 30L : 0L);
            long delay = CooldownMath.scaleTicks(delayTicks, skills.effectiveCastSpeed(player, stats));
            boolean darkBurst = evolved || tier >= 3;
            double followMult = evolved ? 1.30 : (tier >= 3 ? 0.95 : 0.55);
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
                                pullAndBlast(player, center, radius + (darkBurst ? 0.8 : 0.0), base, followMult, slowTicks, item, stats);
                                if (darkBurst) {
                                    Location burstLoc = center.clone().add(0, 1, 0);
                                    center.getWorld().spawnParticle(Particle.REVERSE_PORTAL, burstLoc, 16, 0.6, 0.5, 0.6, 0.08);
                                    center.getWorld().spawnParticle(Particle.WITCH, burstLoc, 12, 0.55, 0.45, 0.55, 0.05);
                                    center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 0.7f);
                                }
                            },
                            delay);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "深淵ブラックホール！" : "重力崩壊！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private void pullAndBlast(
            Player player,
            Location center,
            double radius,
            double base,
            double mult,
            int slowTicks,
            SkillItem item,
            CombatStats stats) {
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            if (!skills.isDummy(target)) {
                Vector pull = center.toVector().subtract(target.getLocation().toVector());
                if (pull.lengthSquared() > 0.25) {
                    target.setVelocity(pull.normalize().multiply(0.75).setY(0.2));
                }
            }
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, item, stats);
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, 1, false, true, true));
        }
        center.getWorld().spawnParticle(Particle.PORTAL, center.clone().add(0, 1, 0), 28, radius * 0.4, 0.5, radius * 0.4, 0.2);
        center.getWorld().spawnParticle(Particle.WITCH, center.clone().add(0, 1, 0), 20, radius * 0.4, 0.4, radius * 0.4, 0.05);
        center.getWorld().playSound(center, Sound.ENTITY_WITHER_SHOOT, 0.8f, 0.65f);
    }

    private boolean ult(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double range = 24.0 + skills.effectiveSkillRange(player, stats);
        Location center = raycastImpact(player, range);
        double radius = (evolved ? 8.0 : 6.5) + (tier >= 2 ? 2.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        int waves = (evolved ? 5 : 3) + (tier >= 1 ? 2 : 0);
        long step = CooldownMath.scaleTicks(10L, skills.effectiveCastSpeed(player, stats));
        ElementType[] cycle = {ElementType.FIRE, ElementType.ICE, ElementType.LIGHTNING};
        int[] kills = {0};

        for (int i = 0; i < waves; i++) {
            int waveIndex = i;
            ElementType elem = cycle[waveIndex % cycle.length];
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                World world = center.getWorld();
                                if (!player.isOnline()
                                        || player.isDead()
                                        || world == null
                                        || !player.getWorld().equals(world)) {
                                    return;
                                }
                                double mult = (evolved && waveIndex == waves - 1) ? 2.20 : 1.65;
                                for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
                                    boolean wasDead = target.isDead();
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, mult, item, stats, elem);
                                    if (!wasDead && target.isDead() && !skills.isDummy(target)) {
                                        kills[0]++;
                                    }
                                }
                                Particle elemParticle =
                                        switch (elem) {
                                            case ICE -> Particle.SNOWFLAKE;
                                            case LIGHTNING -> Particle.ELECTRIC_SPARK;
                                            default -> Particle.FLAME;
                                        };
                                Location burstLoc = center.clone().add(0, 1, 0);
                                world.spawnParticle(Particle.LAVA, burstLoc, 12, 0.8, 0.6, 0.8, 0.1);
                                world.spawnParticle(Particle.SMALL_FLAME, burstLoc, 18, 1.0, 0.6, 1.0, 0.06);
                                world.spawnParticle(elemParticle, center.clone().add(0, 1.5, 0), 36, radius * 0.45, 1.2, radius * 0.45, 0.08);
                                world.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 1.0f, 0.85f + waveIndex * 0.1f);
                                if (tier >= 3 && waveIndex == waves - 1 && kills[0] > 0) {
                                    long red = dev.fugu.combat.core.HunterTiers.ultCooldownReductionMillis(tier, kills[0]);
                                    if (red > 0L) {
                                        skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.MAGE_ULT, red);
                                    }
                                }
                            },
                            i * step);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "創世・星辰大崩壊！" : "星墜・メテオストーム！", NamedTextColor.GOLD));
        return true;
    }

    private Location raycastImpact(Player player, double maxRange) {
        LivingEntity hitEntity = skills.raycastEntity(player, maxRange);
        if (hitEntity != null) {
            return hitEntity.getLocation().clone();
        }
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        RayTraceResult blockHit =
                player.getWorld().rayTraceBlocks(eye, dir, maxRange, FluidCollisionMode.NEVER, true);
        if (blockHit != null) {
            return blockHit.getHitPosition().toLocation(player.getWorld()).add(0, 0.5, 0);
        }
        return eye.clone().add(dir.multiply(Math.min(14.0, maxRange)));
    }

    private Location findSafeBlinkLocation(Location origin, Vector dir, double maxDist) {
        Location best = origin.clone();
        for (double d = 0.5; d <= maxDist + 1.0e-6; d += 0.5) {
            Location candidate = origin.clone().add(dir.clone().multiply(d));
            if (!skills.isSafeStandLocation(candidate)) {
                break;
            }
            best = candidate;
        }
        return best;
    }

    private List<LivingEntity> rayHostiles(
            Player player, Location eye, Vector dir, double range, double hitRadius) {
        List<LivingEntity> out = new java.util.ArrayList<>();
        double radiusSq = hitRadius * hitRadius;
        for (LivingEntity target : skills.nearbyHostiles(player, eye, range + 1.5)) {
            Vector to = target.getLocation().add(0, 1.0, 0).toVector().subtract(eye.toVector());
            double proj = to.dot(dir);
            if (proj < 0.0 || proj > range) {
                continue;
            }
            Vector closest = eye.toVector().add(dir.clone().multiply(proj));
            if (target.getLocation().add(0, 1.0, 0).toVector().distanceSquared(closest) <= radiusSq + 0.8) {
                out.add(target);
            }
        }
        return out;
    }

    private LivingEntity nearestHostile(Player player, Location center, double radius) {
        LivingEntity best = null;
        double bestSq = radius * radius;
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            double dSq = target.getLocation().distanceSquared(center);
            if (dSq < bestSq) {
                bestSq = dSq;
                best = target;
            }
        }
        return best;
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

    private static void spawnRing(Location center, double radius, Particle particle, int points) {
        World world = center.getWorld();
        if (world == null) {
            return;
        }
        for (int i = 0; i < points; i++) {
            double angle = (2.0 * Math.PI * i) / points;
            double x = Math.cos(angle) * radius;
            double z = Math.sin(angle) * radius;
            world.spawnParticle(particle, center.clone().add(x, 0.35, z), 1, 0.05, 0.05, 0.05, 0.0);
        }
    }

    private static final class SanctuaryZone {
        private final UUID ownerId;
        private final Location center;
        private final double radius;
        private final long expiryMs;
        private final SkillItem item;
        private long lastTickAtMs;

        private SanctuaryZone(UUID ownerId, Location center, double radius, long expiryMs, SkillItem item) {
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
