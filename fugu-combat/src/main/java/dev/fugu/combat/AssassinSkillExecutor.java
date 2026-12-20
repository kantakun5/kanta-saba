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
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Executes all 8 Assassin skills, evolutions, venom stacks, invulnerability, and heavy dash. */
final class AssassinSkillExecutor {
    private final SkillService skills;
    private final Map<UUID, VenomState> venoms = new ConcurrentHashMap<>();
    private final Map<UUID, Long> invulnUntilMs = new ConcurrentHashMap<>();
    private long lastVenomTickMs;

    AssassinSkillExecutor(SkillService skills) {
        this.skills = skills;
    }

    boolean execute(Player player, SkillDefinition definition, SkillItem item, CombatStats stats) {
        return switch (definition.id()) {
            case CombatSkills.ASSASSIN_SHADOW_STEP -> shadowStep(player, item, stats);
            case CombatSkills.ASSASSIN_VENOM -> venom(player, item, stats);
            case CombatSkills.ASSASSIN_FLURRY -> flurry(player, item, stats);
            case CombatSkills.ASSASSIN_SMOKE -> smoke(player, item, stats);
            case CombatSkills.ASSASSIN_SHURIKEN -> shuriken(player, item, stats);
            case CombatSkills.ASSASSIN_DETONATE -> detonate(player, item, stats);
            case CombatSkills.ASSASSIN_CULL -> cull(player, item, stats);
            case CombatSkills.ASSASSIN_ULT -> ult(player, item, stats);
            default -> false;
        };
    }

    void tick() {
        long now = System.currentTimeMillis();
        invulnUntilMs.entrySet().removeIf(e -> now >= e.getValue());
        if (now - lastVenomTickMs < 1_000L) {
            return;
        }
        lastVenomTickMs = now;
        for (Map.Entry<UUID, VenomState> entry : venoms.entrySet()) {
            VenomState state = entry.getValue();
            if (now >= state.expiryMs()) {
                venoms.remove(entry.getKey(), state);
                continue;
            }
            var entity = skills.plugin().getServer().getEntity(entry.getKey());
            if (!(entity instanceof LivingEntity target)
                    || !target.isValid()
                    || target.isDead()
                    || PetTargetGuard.isProtectedPet(target)) {
                venoms.remove(entry.getKey(), state);
                continue;
            }
            Player owner = skills.plugin().getServer().getPlayer(state.ownerId());
            if (owner == null || !owner.isOnline() || !owner.getWorld().equals(target.getWorld())) {
                continue;
            }
            CombatStats stats = skills.statsService().stats(owner);
            double base = WeaponPowerMath.weaponBase(owner);
            double mult = 0.16 * state.stacks();
            target.setNoDamageTicks(0);
            skills.dealDirectCombatDamage(owner, target, base, mult, ElementType.NATURE, stats, false);
            target.getWorld()
                    .spawnParticle(
                            Particle.WITCH,
                            target.getLocation().add(0, 1.0, 0),
                            4,
                            0.25,
                            0.3,
                            0.25,
                            0.02);
        }
    }

    void clear(UUID playerId) {
        if (playerId != null) {
            invulnUntilMs.remove(playerId);
        }
    }

    void stop() {
        venoms.clear();
        invulnUntilMs.clear();
    }

    boolean isInvulnerable(Player player) {
        if (player == null) {
            return false;
        }
        Long until = invulnUntilMs.get(player.getUniqueId());
        return until != null && System.currentTimeMillis() < until;
    }

    SkillService.HeavyAttackOutcome assassinHeavy(
            Player player, boolean comboEnhanced, double bonusDamagePercent) {
        CombatStats stats = skills.statsService().stats(player);
        Vector dir = flatForward(player);
        player.setVelocity(dir.clone().multiply(0.95).setY(0.16));
        Location origin = player.getLocation();
        double base = WeaponPowerMath.weaponBase(player);
        double heavyScale = 1.0 + Math.max(-80.0, bonusDamagePercent) / 100.0;
        double mult = (comboEnhanced ? 2.05 : 1.45) * heavyScale;
        double range = 5.0 + skills.effectiveSkillRange(player, stats) * 0.4;
        int hits = 0;
        boolean hitAny = false;
        LivingEntity primary = null;
        for (LivingEntity target : skills.nearbyHostiles(player, origin.clone().add(dir.clone().multiply(2.5)), 3.2)) {
            Vector rel = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (rel.length() > range) {
                continue;
            }
            if (primary == null) {
                primary = target;
            }
            boolean dummy = skills.isDummy(target);
            target.setNoDamageTicks(0);
            boolean real = skills.dealDirectCombatDamage(player, target, base, mult, ElementType.DARK, stats);
            if (real) {
                hits++;
            }
            if (real || dummy) {
                hitAny = true;
            }
        }
        if (comboEnhanced && primary != null && primary.isValid() && !primary.isDead()) {
            Location behind = computeSafeBehind(player, primary);
            player.teleport(behind);
            behind.getWorld().spawnParticle(Particle.LARGE_SMOKE, behind.clone().add(0, 1, 0), 10, 0.3, 0.4, 0.3, 0.02);
        }
        player.getWorld().spawnParticle(Particle.SWEEP_ATTACK, origin.clone().add(dir.multiply(2.0)).add(0, 1, 0), 3, 0.5, 0.2, 0.5, 0);
        player.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.9f, 1.45f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(comboEnhanced ? "影閃貫通（連携）！" : "影突重撃！", NamedTextColor.DARK_PURPLE));
        return new SkillService.HeavyAttackOutcome(hits, hitAny);
    }

    private boolean shadowStep(Player player, SkillItem item, CombatStats stats) {
        int tier = item.uniqueTier();
        double range = 12.0 + (tier >= 1 ? 2.0 : 0.0) + skills.effectiveSkillRange(player, stats);
        LivingEntity target = skills.raycastEntity(player, range);
        if (target == null) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        boolean evolved = item.evolved();
        Location behind = computeSafeBehind(player, target);
        player.getWorld().spawnParticle(Particle.LARGE_SMOKE, player.getLocation().add(0, 1, 0), 12, 0.3, 0.4, 0.3, 0.03);
        player.teleport(behind);
        double base = WeaponPowerMath.weaponBase(player);
        var mods = skills.activeModifiers(player);
        double backstabScale = mods == null ? 1.0 : 1.0 + Math.max(0, mods.backstabBonusPct()) / 100.0;
        double behindMult = 1.40 * (tier >= 2 ? 1.15 : 1.0) * backstabScale;
        target.setNoDamageTicks(0);
        skills.dealSkillDamage(player, target, base, behindMult, item, stats, ElementType.DARK, 25.0);
        behind.getWorld().spawnParticle(Particle.CRIT, target.getLocation().add(0, 1, 0), 16, 0.35, 0.4, 0.35, 0.08);
        player.playSound(behind, Sound.ENTITY_ENDERMAN_TELEPORT, 0.85f, 1.5f);

        if (evolved || tier >= 3) {
            player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, evolved && tier >= 3 ? 45 : 30, 0, false, false, true));
        }
        if (evolved) {
            player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, 1, false, true, true));
            skills.grantNextHitBuff(player, 20.0, 4_000L);
            double followMult = 0.80 * (tier >= 2 ? 1.15 : 1.0);
            long delay = CooldownMath.scaleTicks(4L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline()
                                        || player.isDead()
                                        || !player.getWorld().equals(target.getWorld())
                                        || !skills.isHostileTarget(player, target)) {
                                    return;
                                }
                                target.setNoDamageTicks(0);
                                skills.dealSkillDamage(player, target, base, followMult, item, stats, ElementType.DARK, 25.0);
                                target.getWorld().spawnParticle(Particle.SWEEP_ATTACK, target.getLocation().add(0, 1, 0), 2, 0.3, 0.2, 0.3, 0);
                            },
                            delay);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "幽影連閃！" : "影歩・背後襲撃！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private boolean venom(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double radius = (evolved ? 5.5 : 4.5) + skills.effectiveAoeBonus(player, stats);
        Location origin = player.getLocation();
        Vector dir = flatForward(player);
        double base = WeaponPowerMath.weaponBase(player);
        int stacksToAdd = (evolved ? 2 : 1) + (tier >= 2 ? 1 : 0);
        long durationMs = (evolved ? 7_500L : 6_000L) + (tier >= 1 ? 2_000L : 0L);
        for (LivingEntity target : skills.nearbyHostiles(player, origin, radius)) {
            Vector flat = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (flat.lengthSquared() >= 0.04 && flat.normalize().dot(dir) < 0.15) {
                continue;
            }
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 1.10, item, stats);
            addVenomStacks(player.getUniqueId(), target, stacksToAdd, durationMs);
            if (evolved || tier >= 3) {
                for (LivingEntity nearby : skills.nearbyHostiles(player, target.getLocation(), 3.0)) {
                    if (!nearby.equals(target)) {
                        addVenomStacks(player.getUniqueId(), nearby, 1, durationMs);
                    }
                }
                target.getWorld().spawnParticle(Particle.WITCH, target.getLocation().add(0, 1, 0), 14, 1.1, 0.4, 1.1, 0.03);
            }
        }
        Location fx = origin.clone().add(dir.multiply(2.0)).add(0, 1.0, 0);
        player.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, fx, 16, 1.0, 0.3, 1.0, 0.02);
        player.playSound(origin, Sound.ENTITY_SPIDER_AMBIENT, 0.9f, 1.4f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "劇毒紫煙！" : "猛毒の刃！", NamedTextColor.GREEN));
        return true;
    }

    private boolean flurry(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        int extraSlashes = tier >= 3 ? 2 : (tier >= 1 ? 1 : 0);
        int slashes = (evolved ? 7 : 5) + extraSlashes;
        long step = CooldownMath.scaleTicks(2L, skills.effectiveCastSpeed(player, stats));
        double radius = 4.0 + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        if (evolved || tier >= 3) {
            player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 60, evolved ? 1 : 0, false, true, true));
        }
        for (int i = 0; i < slashes; i++) {
            int idx = i;
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (!player.isOnline() || player.isDead()) {
                                    return;
                                }
                                Location origin = player.getLocation();
                                Vector dir = flatForward(player);
                                double mult = (evolved && idx == slashes - 1) ? 1.00 : 0.55;
                                double bonusCrit = (evolved ? 15.0 : 0.0) + (tier >= 2 ? 10.0 : 0.0);
                                for (LivingEntity target : skills.nearbyHostiles(player, origin, radius)) {
                                    Vector flat = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
                                    if (flat.lengthSquared() >= 0.04 && flat.normalize().dot(dir) < 0.15) {
                                        continue;
                                    }
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, mult, item, stats, ElementType.LIGHTNING, bonusCrit);
                                }
                                origin.getWorld()
                                        .spawnParticle(
                                                Particle.ELECTRIC_SPARK,
                                                origin.clone().add(dir.multiply(1.8)).add(0, 1.1, 0),
                                                10,
                                                0.8,
                                                0.3,
                                                0.8,
                                                0.06);
                                player.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.7f, 1.3f + idx * 0.08f);
                            },
                            i * step);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "雷光七連刃！" : "千刃乱舞！", NamedTextColor.YELLOW));
        return true;
    }

    private boolean smoke(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        int invisTicks = 80 + (tier >= 1 ? 30 : 0);
        player.addPotionEffect(new PotionEffect(PotionEffectType.INVISIBILITY, invisTicks, 0, false, false, true));
        player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, invisTicks, 1, false, true, true));
        double radius = (evolved ? 6.5 : 5.0) + skills.effectiveAoeBonus(player, stats);
        for (LivingEntity target : skills.nearbyHostiles(player, player.getLocation(), radius)) {
            target.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, invisTicks, 0, false, true, true));
            if (target instanceof Mob mob) {
                mob.setTarget(null);
            }
        }
        double nextHitBonus = (evolved ? 50.0 : 35.0) + (tier >= 3 ? 25.0 : 0.0);
        skills.grantNextHitBuff(player, nextHitBonus, 5_000L);
        if (evolved) {
            invulnUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + 800L);
            AttributeInstance maxAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
            skills.healEntity(player, player, maxHp * 0.12, stats);
        }
        player.getWorld()
                .spawnParticle(Particle.LARGE_SMOKE, player.getLocation().add(0, 1, 0), 32, 1.8, 0.6, 1.8, 0.03);
        player.playSound(player.getLocation(), Sound.ENTITY_GENERIC_EXTINGUISH_FIRE, 0.8f, 1.2f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "霧隠の極意！" : "煙幕隠身！", NamedTextColor.GRAY));
        return true;
    }

    private boolean shuriken(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        int count = (evolved ? 5 : 3) + (tier >= 1 ? 1 : 0);
        double spread = evolved ? 36.0 : 28.0;
        double[] angles = new double[count];
        for (int i = 0; i < count; i++) {
            angles[i] = count <= 1 ? 0.0 : (-spread * 0.5 + spread * i / (count - 1));
        }
        double range = 16.0 + (tier >= 2 ? 4.0 : 0.0) + skills.effectiveSkillRange(player, stats);
        Location eye = player.getEyeLocation();
        Vector baseDir = eye.getDirection().normalize();
        double base = WeaponPowerMath.weaponBase(player);
        ElementType element = evolved ? ElementType.LIGHTNING : ElementType.DARK;
        Particle trail = evolved ? Particle.ELECTRIC_SPARK : Particle.CRIT;
        boolean pierce = evolved || tier >= 3;

        for (double deg : angles) {
            Vector dir = rotateY(baseDir, Math.toRadians(deg));
            RayTraceResult blockHit =
                    player.getWorld().rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
            double maxDist = blockHit != null ? blockHit.getHitPosition().distance(eye.toVector()) : range;
            double len = maxDist;
            if (pierce) {
                for (double d = 1.0; d <= len; d += 1.0) {
                    player.getWorld().spawnParticle(trail, eye.clone().add(dir.clone().multiply(d)), 1, 0, 0, 0, 0);
                }
                for (LivingEntity candidate : skills.nearbyHostiles(player, eye, maxDist + 1.0)) {
                    Vector to = candidate.getLocation().add(0, 1.0, 0).toVector().subtract(eye.toVector());
                    double proj = to.dot(dir);
                    if (proj < 0.0 || proj > maxDist) {
                        continue;
                    }
                    Vector closest = eye.toVector().add(dir.clone().multiply(proj));
                    if (candidate.getLocation().add(0, 1.0, 0).toVector().distanceSquared(closest) <= 1.21) {
                        candidate.setNoDamageTicks(0);
                        skills.dealSkillDamage(player, candidate, base, 0.70, item, stats, element);
                        addVenomStacks(player.getUniqueId(), candidate, 1, 6_000L);
                    }
                }
            } else {
                RayTraceResult result =
                        player.getWorld()
                                .rayTraceEntities(
                                        eye,
                                        dir,
                                        maxDist,
                                        0.7,
                                        e -> skills.isHostileTarget(player, e));
                len = result != null ? eye.distance(result.getHitPosition().toLocation(player.getWorld())) : maxDist;
                for (double d = 1.0; d <= len; d += 1.0) {
                    player.getWorld().spawnParticle(trail, eye.clone().add(dir.clone().multiply(d)), 1, 0, 0, 0, 0);
                }
                if (result != null && result.getHitEntity() instanceof LivingEntity hit) {
                    hit.setNoDamageTicks(0);
                    skills.dealSkillDamage(player, hit, base, 0.70, item, stats, element);
                    addVenomStacks(player.getUniqueId(), hit, 1, 6_000L);
                }
            }
        }
        player.playSound(eye, Sound.ENTITY_ARROW_SHOOT, 0.9f, 1.6f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "五連雷手裏剣！" : "影手裏剣！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private boolean detonate(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double radius = (evolved ? 10.0 : 7.0) + (tier >= 1 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        List<LivingEntity> hostiles = skills.nearbyHostiles(player, player.getLocation(), radius);
        if (hostiles.isEmpty()) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("範囲内に敵がいません", NamedTextColor.RED));
            return false;
        }
        double base = WeaponPowerMath.weaponBase(player);
        double tierScale = tier >= 2 ? 1.20 : 1.0;
        boolean detonatedPoison = false;
        for (LivingEntity target : hostiles) {
            VenomState state = venoms.remove(target.getUniqueId());
            int stacks = (state != null && System.currentTimeMillis() < state.expiryMs()) ? state.stacks() : 0;
            if (stacks > 0) {
                detonatedPoison = true;
            }
            boolean marked = skills.markBonus(target) > 0.0;
            double mult = ((stacks > 0 || marked) ? 1.60 * 1.80 + Math.max(0, stacks - 1) * 0.25 : 1.0) * tierScale;
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, mult, item, stats);
            target.getWorld().spawnParticle(Particle.EXPLOSION, target.getLocation().add(0, 1, 0), 2, 0.3, 0.3, 0.3, 0);
            if (evolved && (stacks > 0 || marked)) {
                for (LivingEntity chain : skills.nearbyHostiles(player, target.getLocation(), 4.0)) {
                    if (!chain.equals(target)) {
                        chain.setNoDamageTicks(0);
                        skills.dealSkillDamage(player, chain, base, 0.85 * tierScale, item, stats);
                        addVenomStacks(player.getUniqueId(), chain, 2, 6_000L);
                    }
                }
            } else if (tier >= 3 && (stacks > 0 || marked)) {
                for (LivingEntity nearby : skills.nearbyHostiles(player, target.getLocation(), 4.0)) {
                    addVenomStacks(player.getUniqueId(), nearby, 1, 6_000L);
                }
            }
        }
        if (detonatedPoison && skills.souls() != null) {
            skills.souls().add(player, 5);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 1.3f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "厄災連鎖爆破！" : "毒刃起爆！", NamedTextColor.GREEN));
        return true;
    }

    private boolean cull(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        LivingEntity target = skills.raycastEntity(player, 6.0 + skills.effectiveSkillRange(player, stats) * 0.3);
        if (target == null) {
            Vector dir = flatForward(player);
            Location origin = player.getLocation();
            double bestSq = 25.0;
            for (LivingEntity candidate : skills.nearbyHostiles(player, origin, 4.5)) {
                Vector flat = candidate.getLocation().toVector().subtract(origin.toVector()).setY(0);
                if (flat.lengthSquared() >= 0.04 && flat.normalize().dot(dir) < 0.2) {
                    continue;
                }
                double dSq = candidate.getLocation().distanceSquared(origin);
                if (dSq < bestSq) {
                    bestSq = dSq;
                    target = candidate;
                }
            }
        }
        if (target == null) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        AttributeInstance maxAttr = target.getAttribute(Attribute.MAX_HEALTH);
        double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
        double hpRatio = target.getHealth() / maxHp;
        double threshold = (evolved ? 0.50 : 0.40) + (tier >= 1 ? 0.10 : 0.0);
        double execBonus = (evolved ? 2.0 : 1.6) * (tier >= 2 ? 1.25 : 1.0);
        double mult = hpRatio <= threshold ? 1.90 * execBonus : 1.90;
        double base = WeaponPowerMath.weaponBase(player);
        boolean wasDead = target.isDead();
        target.setNoDamageTicks(0);
        skills.dealSkillDamage(player, target, base, mult, item, stats);
        target.getWorld().spawnParticle(Particle.SWEEP_ATTACK, target.getLocation().add(0, 1, 0), 3, 0.4, 0.2, 0.4, 0);
        player.playSound(target.getLocation(), Sound.ENTITY_PHANTOM_BITE, 1.0f, 0.8f);
        if (!wasDead && target.isDead() && !skills.isDummy(target)) {
            skills.souls().add(player, 15);
            if (evolved || tier >= 3) {
                long cdMillis = Math.round(13_000L * ((evolved && tier >= 3) ? 1.0 : 0.5));
                // Run next tick so reduction applies after SkillService.cast marks cooldown.
                skills.plugin()
                        .getServer()
                        .getScheduler()
                        .runTask(
                                skills.plugin(),
                                () -> skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.ASSASSIN_CULL, cdMillis));
            }
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "断罪の死神！" : "処刑の一閃！", NamedTextColor.DARK_RED));
        return true;
    }

    private boolean ult(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        invulnUntilMs.put(player.getUniqueId(), System.currentTimeMillis() + (evolved ? 1_800L : 1_200L));
        int slashes = (evolved ? 7 : 5) + (tier >= 1 ? 2 : 0);
        long step = CooldownMath.scaleTicks(3L, skills.effectiveCastSpeed(player, stats));
        double radius = (evolved ? 9.5 : 7.5) + (tier >= 2 ? 2.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        int[] kills = {0};

        for (int i = 0; i < slashes; i++) {
            int idx = i;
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
                                    boolean wasDead = target.isDead();
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, 1.15, item, stats);
                                    if (!wasDead && target.isDead() && !skills.isDummy(target)) {
                                        kills[0]++;
                                    }
                                    target.getWorld().spawnParticle(Particle.SWEEP_ATTACK, target.getLocation().add(0, 1, 0), 2, 0.3, 0.2, 0.3, 0);
                                }
                                center.getWorld().spawnParticle(Particle.LARGE_SMOKE, center.clone().add(0, 1, 0), 14, radius * 0.35, 0.5, radius * 0.35, 0.04);
                                player.playSound(center, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.8f, 1.4f + idx * 0.08f);
                                if (idx == slashes - 1) {
                                    for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
                                        boolean wasDead = target.isDead();
                                        target.setNoDamageTicks(0);
                                        skills.dealSkillDamage(player, target, base, 2.00, item, stats);
                                        if (!wasDead && target.isDead() && !skills.isDummy(target)) {
                                            kills[0]++;
                                        }
                                    }
                                    center.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, center.clone().add(0, 1, 0), 1);
                                    player.playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 1.2f);
                                    if (tier >= 3 && kills[0] > 0) {
                                        long red = dev.fugu.combat.core.HunterTiers.ultCooldownReductionMillis(tier, kills[0]);
                                        if (red > 0L) {
                                            skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.ASSASSIN_ULT, red);
                                        }
                                    }
                                }
                            },
                            i * step);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "絶影・百花繚乱斬！" : "無影・幻影斬！", NamedTextColor.GOLD));
        return true;
    }

    private void addVenomStacks(UUID ownerId, LivingEntity target, int add, long durationMs) {
        if (target == null || PetTargetGuard.isProtectedPet(target)) {
            return;
        }
        long now = System.currentTimeMillis();
        venoms.compute(
                target.getUniqueId(),
                (ignored, existing) -> {
                    int prev = (existing != null && now < existing.expiryMs()) ? existing.stacks() : 0;
                    int next = Math.min(5, prev + Math.max(1, add));
                    return new VenomState(ownerId, next, now + durationMs);
                });
    }

    private Location computeSafeBehind(Player caster, LivingEntity target) {
        Location targetLoc = target.getLocation();
        World world = targetLoc.getWorld();
        if (world == null) {
            return caster.getLocation();
        }
        Vector forward = targetLoc.getDirection().setY(0);
        if (forward.lengthSquared() < 1.0e-4) {
            forward = new Vector(0, 0, 1);
        } else {
            forward.normalize();
        }
        Vector right = new Vector(-forward.getZ(), 0, forward.getX()).normalize();
        Vector left = right.clone().multiply(-1.0);
        Location[] candidates = {
            targetLoc.clone().subtract(forward.clone().multiply(1.5)),
            targetLoc.clone().subtract(forward.clone().multiply(1.0)),
            targetLoc.clone().add(left.multiply(1.3)),
            targetLoc.clone().add(right.multiply(1.3)),
            targetLoc.clone().add(forward.clone().multiply(1.2))
        };
        for (Location candidate : candidates) {
            if (skills.isSafeStandLocation(candidate)) {
                Vector face = targetLoc.toVector().subtract(candidate.toVector());
                if (face.lengthSquared() > 1.0e-4) {
                    candidate.setDirection(face);
                }
                return candidate;
            }
        }
        return caster.getLocation();
    }

    private static Vector rotateY(Vector v, double radians) {
        double cos = Math.cos(radians);
        double sin = Math.sin(radians);
        return new Vector(v.getX() * cos - v.getZ() * sin, v.getY(), v.getX() * sin + v.getZ() * cos).normalize();
    }

    private static Vector flatForward(Player player) {
        Vector dir = player.getLocation().getDirection().setY(0);
        if (dir.lengthSquared() < 1.0e-6) {
            return new Vector(0, 0, 1);
        }
        return dir.normalize();
    }

    private record VenomState(UUID ownerId, int stacks, long expiryMs) {}
}
