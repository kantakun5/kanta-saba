package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CooldownMath;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.ArrayList;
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
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

/** Executes all 8 Necromancer skills, evolutions, minion coordination, wraith armor, and soul drain heavy. */
final class NecromancerSkillExecutor {
    private final SkillService skills;
    private final Map<UUID, CurseState> cursedTargets = new ConcurrentHashMap<>();
    private final Map<UUID, WraithState> wraithArmor = new ConcurrentHashMap<>();
    private final Map<UUID, Long> wraithThornsIcdUntilMs = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> reflectingWraith = ThreadLocal.withInitial(() -> false);
    private long lastPeriodicTickMs;

    NecromancerSkillExecutor(SkillService skills) {
        this.skills = skills;
    }

    boolean execute(Player player, SkillDefinition definition, SkillItem item, CombatStats stats) {
        return switch (definition.id()) {
            case CombatSkills.NECROMANCER_SUMMON -> summon(player, item, stats);
            case CombatSkills.NECROMANCER_CURSE -> curse(player, item, stats);
            case CombatSkills.NECROMANCER_DRAIN -> drain(player, item, stats);
            case CombatSkills.NECROMANCER_FROST_SCYTHE -> frostScythe(player, item, stats);
            case CombatSkills.NECROMANCER_BONE_PRISON -> bonePrison(player, item, stats);
            case CombatSkills.NECROMANCER_CORPSE_BURST -> corpseBurst(player, item, stats);
            case CombatSkills.NECROMANCER_WRAITH_ARMOR -> wraithArmor(player, item, stats);
            case CombatSkills.NECROMANCER_ULT -> ult(player, item, stats);
            default -> false;
        };
    }

    void tick() {
        long now = System.currentTimeMillis();
        if (now - lastPeriodicTickMs < 1_000L) {
            return;
        }
        lastPeriodicTickMs = now;

        for (Map.Entry<UUID, CurseState> entry : cursedTargets.entrySet()) {
            CurseState state = entry.getValue();
            if (now >= state.expiryMs()) {
                cursedTargets.remove(entry.getKey(), state);
                continue;
            }
            Entity entity = skills.plugin().getServer().getEntity(entry.getKey());
            Player owner = skills.plugin().getServer().getPlayer(state.ownerId());
            if (!(entity instanceof LivingEntity target)
                    || !target.isValid()
                    || target.isDead()
                    || PetTargetGuard.isProtectedPet(target)) {
                cursedTargets.remove(entry.getKey(), state);
                if (state.evolved() && entity != null && owner != null && owner.isOnline()) {
                    for (LivingEntity spread : skills.nearbyHostiles(owner, entity.getLocation(), 5.0)) {
                        applyCurse(owner, spread, true, 4_000L, state.vulnBonus());
                    }
                }
                continue;
            }
            if (owner == null || !owner.isOnline() || !owner.getWorld().equals(target.getWorld())) {
                continue;
            }
            CombatStats stats = skills.statsService().stats(owner);
            double base = WeaponPowerMath.weaponBase(owner);
            target.setNoDamageTicks(0);
            skills.dealDirectCombatDamage(owner, target, base, state.evolved() ? 0.35 : 0.25, ElementType.DARK, stats, false);
            target.getWorld().spawnParticle(Particle.SOUL, target.getLocation().add(0, 1.0, 0), 4, 0.25, 0.3, 0.25, 0.01);
        }

        for (Map.Entry<UUID, WraithState> entry : wraithArmor.entrySet()) {
            WraithState state = entry.getValue();
            if (now >= state.expiryMs()) {
                wraithArmor.remove(entry.getKey(), state);
                continue;
            }
            Player owner = skills.plugin().getServer().getPlayer(entry.getKey());
            if (owner == null || !owner.isOnline() || owner.isDead()) {
                wraithArmor.remove(entry.getKey(), state);
                continue;
            }
            CombatStats stats = skills.statsService().stats(owner);
            double radius = Math.max(1.0, 4.5 + skills.effectiveAoeBonus(owner, stats));
            double base = WeaponPowerMath.weaponBase(owner);
            int hits = 0;
            for (LivingEntity target : skills.nearbyHostiles(owner, owner.getLocation(), radius)) {
                target.setNoDamageTicks(0);
                boolean hit = skills.dealSkillDamage(owner, target, base, state.evolved() ? 0.65 : 0.55, state.item(), stats);
                target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 1, false, true, true));
                if (hit || skills.isDummy(target)) {
                    hits++;
                }
            }
            if (state.evolved() && hits > 0) {
                skills.healEntity(owner, owner, Math.min(4.0, hits * 1.2), stats);
            }
            owner.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, owner.getLocation().add(0, 1.0, 0), 14, radius * 0.4, 0.3, radius * 0.4, 0.02);
        }
    }

    void clear(UUID playerId) {
        if (playerId != null) {
            wraithArmor.remove(playerId);
            wraithThornsIcdUntilMs.remove(playerId);
        }
    }

    void stop() {
        cursedTargets.clear();
        wraithArmor.clear();
        wraithThornsIcdUntilMs.clear();
        reflectingWraith.remove();
    }

    double incomingDamageMultiplier(Player player) {
        if (player == null) {
            return 1.0;
        }
        WraithState state = wraithArmor.get(player.getUniqueId());
        if (state == null || System.currentTimeMillis() >= state.expiryMs()) {
            return 1.0;
        }
        return state.evolved() ? 0.80 : 0.90;
    }

    /**
     * Pure read (B-243a QoL bridge): wraith reflection would trigger on damage.
     * Mirrors {@code onOwnerDamaged}: active wraith armor that is evolved or T3.
     */
    public boolean hasActiveWraithReflect(UUID playerId) {
        if (playerId == null) {
            return false;
        }
        WraithState state = wraithArmor.get(playerId);
        if (state == null || System.currentTimeMillis() >= state.expiryMs()) {
            return false;
        }
        return state.evolved() || (state.item() != null && state.item().uniqueTier() >= 3);
    }

    /**
     * Pure read (B-243a QoL bridge): an evolved curse is active on the given entity/player id.
     * Uses {@code cursedTargets.get(id)} directly so non-player LivingEntity ids are accepted.
     */
    public boolean hasActiveEvolvedCurse(UUID entityOrPlayerId) {
        if (entityOrPlayerId == null) {
            return false;
        }
        CurseState state = cursedTargets.get(entityOrPlayerId);
        return state != null
                && state.evolved()
                && System.currentTimeMillis() < state.expiryMs();
    }

    void onOwnerDamaged(Player player, Entity attacker) {
        if (player == null || player.isDead() || Boolean.TRUE.equals(reflectingWraith.get())) {
            return;
        }
        if (!(attacker instanceof LivingEntity living)
                || attacker instanceof Player
                || living.isDead()
                || !living.isValid()
                || living.getScoreboardTags().contains(NecroMinionManager.TAG_MINION)) {
            return;
        }
        long now = System.currentTimeMillis();
        WraithState state = wraithArmor.get(player.getUniqueId());
        if (state == null || now >= state.expiryMs()) {
            return;
        }
        boolean canReflect = state.evolved() || (state.item() != null && state.item().uniqueTier() >= 3);
        if (!canReflect || !skills.isHostileTarget(player, living)) {
            return;
        }
        long icdUntil = wraithThornsIcdUntilMs.getOrDefault(player.getUniqueId(), 0L);
        if (now < icdUntil) {
            return;
        }
        wraithThornsIcdUntilMs.put(player.getUniqueId(), now + 500L);
        reflectingWraith.set(true);
        try {
            CombatStats stats = skills.statsService().stats(player);
            double base = WeaponPowerMath.weaponBase(player);
            living.setNoDamageTicks(0);
            skills.dealDirectCombatDamage(player, living, base, 0.65, ElementType.ICE, stats, false);
            living.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 40, 1, false, true, true));
        } finally {
            reflectingWraith.remove();
        }
    }

    SkillService.HeavyAttackOutcome necromancerHeavy(
            Player player, boolean comboEnhanced, double bonusDamagePercent) {
        CombatStats stats = skills.statsService().stats(player);
        double range = 12.0 + skills.effectiveSkillRange(player, stats) * 0.5;
        Location eye = player.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        double base = WeaponPowerMath.weaponBase(player);
        double heavyScale = 1.0 + Math.max(-80.0, bonusDamagePercent) / 100.0;
        double mult = (comboEnhanced ? 1.95 : 1.35) * heavyScale;

        for (double d = 0.8; d <= range; d += 0.7) {
            player.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, eye.clone().add(dir.clone().multiply(d)), 1, 0.08, 0.08, 0.08, 0.01);
        }
        player.playSound(eye, Sound.ENTITY_WITHER_SHOOT, 0.7f, 1.3f);

        int hits = 0;
        boolean hitAny = false;
        for (LivingEntity target : skills.nearbyHostiles(player, eye, range + 1.0)) {
            Vector to = target.getLocation().add(0, 1.0, 0).toVector().subtract(eye.toVector());
            double proj = to.dot(dir);
            if (proj < 0.0 || proj > range) {
                continue;
            }
            Vector closest = eye.toVector().add(dir.clone().multiply(proj));
            if (target.getLocation().add(0, 1.0, 0).toVector().distanceSquared(closest) > 3.0) {
                continue;
            }
            boolean dummy = skills.isDummy(target);
            double before = Math.max(0.0, target.getHealth());
            target.setNoDamageTicks(0);
            boolean real = skills.dealDirectCombatDamage(player, target, base, mult, ElementType.DARK, stats);
            double dealt = Math.max(2.0, before - target.getHealth());
            if (real) {
                hits++;
                skills.healEntity(player, player, dealt * 0.25, stats);
            } else if (dummy) {
                skills.healEntity(player, player, 2.5, stats);
            }
            if (real || dummy) {
                hitAny = true;
            }
        }
        if (comboEnhanced && skills.minionManager() != null) {
            skills.minionManager().healAndEmpowerMinions(player.getUniqueId(), 12.0, 6_000L);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(comboEnhanced ? "魂魄吸収波（連携・従者強化）！" : "魂魄波動！", NamedTextColor.DARK_PURPLE));
        return new SkillService.HeavyAttackOutcome(hits, hitAny);
    }

    private boolean summon(Player player, SkillItem item, CombatStats stats) {
        NecroMinionManager manager = skills.minionManager();
        if (manager == null) {
            return false;
        }
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double base = WeaponPowerMath.weaponBase(player);
        double hpMult = tier >= 1 ? 1.25 : 1.0;
        double atkMult = tier >= 2 ? 1.20 : 1.0;
        Location origin = player.getLocation();
        CombatPlayer cp = skills.store().getOrCreate(player);
        if (cp.isJobRuneEquipped(CombatJob.NECROMANCER, "necromancer_ks_frost_reaper")) {
            Location spawnLoc = origin.clone().add(1.4, 0.0, 1.4);
            long guardianTtl = NecroMinionManager.GUARDIAN_LIFETIME_MS + (tier >= 3 ? 5_000L : 0L);
            manager.spawnFrostGuardian(player, spawnLoc, evolved, guardianTtl, base, hpMult, atkMult);
            for (LivingEntity target : skills.nearbyHostiles(player, origin, 3.5 + skills.effectiveAoeBonus(player, stats))) {
                target.setNoDamageTicks(0);
                skills.dealSkillDamage(player, target, base, 0.80, item, stats);
            }
            ActionBarOutbox.show("FuguCombat", player, Component.text("氷霜の死霊守護者 召喚！", NamedTextColor.AQUA));
            return true;
        }
        int count = evolved ? 3 : 2;
        long lifetimeMs = NecroMinionManager.DEFAULT_LIFETIME_MS + (tier >= 3 ? 5_000L : 0L);
        for (int i = 0; i < count; i++) {
            double angle = (2.0 * Math.PI * i) / count;
            Location spawnLoc = origin.clone().add(Math.cos(angle) * 1.6, 0.0, Math.sin(angle) * 1.6);
            manager.spawnMinion(player, spawnLoc, false, evolved, lifetimeMs, base, hpMult, atkMult);
        }
        for (LivingEntity target : skills.nearbyHostiles(player, origin, 3.5 + skills.effectiveAoeBonus(player, stats))) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 0.80, item, stats);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "冥府騎士団 召喚！" : "死霊召喚！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private boolean curse(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double range = 18.0 + skills.effectiveSkillRange(player, stats);
        Location center = raycastImpact(player, range);
        double radius = (evolved ? 6.0 : 4.5) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        long durationMs = 7_000L + (tier >= 1 ? 2_000L : 0L);
        double vulnBonus = (evolved ? 22.0 : 15.0) + (tier >= 2 ? 5.0 : 0.0);
        boolean spreadable = evolved || tier >= 3;
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 1.15, item, stats);
            applyCurse(player, target, spreadable, durationMs, vulnBonus);
        }
        if (tier >= 3) {
            for (LivingEntity extra : skills.nearbyHostiles(player, center, radius + 3.0)) {
                if (!cursedTargets.containsKey(extra.getUniqueId())) {
                    applyCurse(player, extra, true, durationMs, vulnBonus);
                }
            }
        }
        center.getWorld().spawnParticle(Particle.WITCH, center.clone().add(0, 1, 0), 22, radius * 0.4, 0.4, radius * 0.4, 0.04);
        center.getWorld().playSound(center, Sound.ENTITY_WITHER_AMBIENT, 0.6f, 1.3f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "深淵の疫病！" : "衰弱の呪印！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private boolean drain(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double range = 14.0 + (tier >= 1 ? 1.5 : 0.0) + skills.effectiveSkillRange(player, stats);
        LivingEntity primary = skills.raycastEntity(player, range);
        if (primary == null) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("対象がいません", NamedTextColor.RED));
            return false;
        }
        double base = WeaponPowerMath.weaponBase(player);
        List<LivingEntity> targets = new ArrayList<>();
        targets.add(primary);
        if (evolved) {
            double chainRadius = 6.0 + (tier >= 1 ? 1.5 : 0.0);
            for (LivingEntity extra : skills.nearbyHostiles(player, primary.getLocation(), chainRadius)) {
                if (!extra.equals(primary)) {
                    targets.add(extra);
                    if (targets.size() >= 3) {
                        break;
                    }
                }
            }
        }
        double healScale = tier >= 2 ? 1.10 : 1.0;
        double totalOverheal = 0.0;
        for (int i = 0; i < targets.size(); i++) {
            LivingEntity t = targets.get(i);
            t.setNoDamageTicks(0);
            skills.dealSkillDamage(player, t, base, i == 0 ? 1.35 : 0.95, item, stats);
            double healAmt = (i == 0 ? 5.0 : 3.0) * healScale;
            double intended = skills.scaledHealAmount(player, healAmt, stats);
            double healed = skills.healEntity(player, player, healAmt, stats);
            totalOverheal += Math.max(0.0, intended - healed);
            skills.souls().add(player, i == 0 ? 10 : 4);
            t.getWorld().spawnParticle(Particle.SOUL, t.getLocation().add(0, 1, 0), 12, 0.3, 0.4, 0.3, 0.04);
        }
        if (tier >= 3 && totalOverheal > 0.01) {
            skills.grantAbsorptionShield(player, Math.max(4.0, Math.min(10.0, totalOverheal)), 120);
        }
        player.playSound(player.getLocation(), Sound.ENTITY_PHANTOM_BITE, 0.8f, 1.4f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "大冥界吸収！" : "魂魄吸収！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private boolean frostScythe(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double radius = (evolved ? 7.0 : 5.5) + (tier >= 1 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        int slowTicks = 80 + (tier >= 2 ? 30 : 0);
        double base = WeaponPowerMath.weaponBase(player);
        scytheArc(player, item, stats, radius, slowTicks, base, 1.65, false);
        if (evolved) {
            long delay = CooldownMath.scaleTicks(6L, skills.effectiveCastSpeed(player, stats));
            skills.plugin()
                    .getServer()
                    .getScheduler()
                    .runTaskLater(
                            skills.plugin(),
                            () -> {
                                if (player.isOnline() && !player.isDead()) {
                                    scytheArc(player, item, stats, radius, slowTicks, base, 1.10, true);
                                }
                            },
                            delay);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "絶凍刈り取り！" : "氷獄の大鎌！", NamedTextColor.AQUA));
        return true;
    }

    private void scytheArc(
            Player player,
            SkillItem item,
            CombatStats stats,
            double radius,
            int slowTicks,
            double base,
            double mult,
            boolean executeBonus) {
        int tier = item.uniqueTier();
        Location origin = player.getLocation();
        Vector dir = flatForward(player);
        for (LivingEntity target : skills.nearbyHostiles(player, origin, radius)) {
            Vector flat = target.getLocation().toVector().subtract(origin.toVector()).setY(0);
            if (flat.lengthSquared() >= 0.04 && flat.normalize().dot(dir) < 0.05) {
                continue;
            }
            double effectiveMult = mult;
            if (tier >= 3 && target.hasPotionEffect(PotionEffectType.SLOWNESS)) {
                effectiveMult *= 1.25;
            }
            if (executeBonus) {
                AttributeInstance maxAttr = target.getAttribute(Attribute.MAX_HEALTH);
                double maxHp = maxAttr == null ? 20.0 : Math.max(1.0, maxAttr.getValue());
                if (target.getHealth() / maxHp < 0.40) {
                    effectiveMult *= 1.35;
                }
            }
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, effectiveMult, item, stats);
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, slowTicks, 2, false, true, true));
        }
        Location fx = origin.clone().add(dir.multiply(2.4)).add(0, 1.1, 0);
        origin.getWorld().spawnParticle(Particle.SWEEP_ATTACK, fx, 4, 1.1, 0.2, 1.1, 0);
        origin.getWorld().spawnParticle(Particle.SNOWFLAKE, fx, 22, 1.2, 0.4, 1.2, 0.04);
        player.playSound(origin, Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.95f, 0.8f);
    }

    private boolean bonePrison(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double range = 16.0 + skills.effectiveSkillRange(player, stats);
        LivingEntity primary = skills.raycastEntity(player, range);
        Location center = primary != null ? primary.getLocation().clone() : raycastImpact(player, range);
        double radius = (evolved ? 5.5 : 4.5) + (tier >= 1 ? 1.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        double base = WeaponPowerMath.weaponBase(player);
        int snareTicks = (evolved ? 80 : 60) + (tier >= 2 ? 30 : 0);
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 1.10, item, stats);
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, snareTicks, 4, false, true, true));
            if (primary == null) {
                primary = target;
            }
        }
        if (primary != null && skills.minionManager() != null) {
            skills.minionManager().directMinionsTo(player, primary);
        }
        center.getWorld().spawnParticle(Particle.SNOWFLAKE, center.clone().add(0, 1, 0), 26, radius * 0.4, 0.8, radius * 0.4, 0.03);
        center.getWorld().spawnParticle(Particle.END_ROD, center.clone().add(0, 1, 0), 16, radius * 0.35, 0.6, radius * 0.35, 0.02);
        center.getWorld().playSound(center, Sound.BLOCK_BONE_BLOCK_BREAK, 1.0f, 0.75f);

        if (tier >= 3) {
            for (long pulseTick : new long[] {20L, 40L}) {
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
                                        target.setNoDamageTicks(0);
                                        skills.dealSkillDamage(player, target, base, 0.45, item, stats, ElementType.DARK);
                                    }
                                    center.getWorld().spawnParticle(Particle.WITCH, center.clone().add(0, 1, 0), 12, radius * 0.35, 0.4, radius * 0.35, 0.02);
                                },
                                pulseTick);
            }
        }
        if (evolved) {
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
                                    target.setNoDamageTicks(0);
                                    skills.dealSkillDamage(player, target, base, 1.35, item, stats);
                                }
                                center.getWorld().spawnParticle(Particle.EXPLOSION, center.clone().add(0, 1, 0), 4, 0.5, 0.5, 0.5, 0);
                                center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.85f, 1.15f);
                            },
                            snareTicks);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "氷骨の監獄！" : "骨の檻！", NamedTextColor.AQUA));
        return true;
    }

    private boolean corpseBurst(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        NecroMinionManager manager = skills.minionManager();
        final int maxBursts = manager == null ? 4 : Math.max(4, manager.capForOwner(player.getUniqueId()));
        var mods = skills.activeModifiers(player);
        boolean keepMinions = mods != null && mods.corpseBurstKeepsMinions();
        List<Location> blastCenters = new ArrayList<>();
        List<Double> blastScales = new ArrayList<>();
        if (manager != null) {
            for (LivingEntity minion : manager.activeMinions(player.getUniqueId())) {
                if (blastCenters.size() >= maxBursts) {
                    break;
                }
                if (!minion.getWorld().equals(player.getWorld())) {
                    continue;
                }
                blastCenters.add(minion.getLocation().clone());
                if (keepMinions) {
                    blastScales.add(0.50);
                } else {
                    blastScales.add(1.0);
                    manager.despawnMinion(minion.getUniqueId());
                }
            }
        }
        long now = System.currentTimeMillis();
        for (LivingEntity hostile : skills.nearbyHostiles(player, player.getLocation(), 16.0)) {
            if (blastCenters.size() >= maxBursts) {
                break;
            }
            CurseState curse = cursedTargets.get(hostile.getUniqueId());
            if (curse != null && now < curse.expiryMs() && curse.ownerId().equals(player.getUniqueId())) {
                cursedTargets.remove(hostile.getUniqueId(), curse);
                blastCenters.add(hostile.getLocation().clone());
                blastScales.add(1.0);
            }
        }
        if (blastCenters.isEmpty()) {
            ActionBarOutbox.show("FuguCombat", player, Component.text("起爆できる死霊・呪印がありません", NamedTextColor.RED));
            return false;
        }
        double radius = Math.max(1.0, (evolved ? 6.0 : 4.5) + (tier >= 1 ? 1.5 : 0.0) + skills.effectiveAoeBonus(player, stats));
        double base = WeaponPowerMath.weaponBase(player);
        double mult = (evolved ? 2.40 : 2.10) * (tier >= 2 ? 1.20 : 1.0);
        for (int i = 0; i < blastCenters.size(); i++) {
            Location center = blastCenters.get(i);
            double centerMult = mult * blastScales.get(i);
            for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
                target.setNoDamageTicks(0);
                skills.dealSkillDamage(player, target, base, centerMult, item, stats);
                if (evolved) {
                    skills.applyVulnerability(target, 15.0, 5_000L);
                }
                if (tier >= 3) {
                    applyCurse(player, target, evolved, 6_000L, evolved ? 22.0 : 15.0);
                }
            }
            center.getWorld().spawnParticle(Particle.EXPLOSION, center.clone().add(0, 1, 0), 5, 0.6, 0.4, 0.6, 0);
            center.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, center.clone().add(0, 1, 0), 22, radius * 0.4, 0.4, radius * 0.4, 0.04);
            center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.95f, 0.9f);
        }
        if (evolved && manager != null) {
            manager.spawnMinion(
                    player,
                    player.getLocation().add(1.0, 0, 1.0),
                    false,
                    true,
                    NecroMinionManager.DEFAULT_LIFETIME_MS,
                    base);
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "連鎖冥爆！" : "死霊起爆！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private boolean wraithArmor(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        long durationMs = (evolved ? 8_000L : 6_000L) + (tier >= 2 ? 2_000L : 0L);
        int durationTicks = (int) Math.max(20L, durationMs / 50L);
        wraithArmor.put(
                player.getUniqueId(),
                new WraithState(System.currentTimeMillis() + durationMs, evolved, item));
        double absorb = (evolved ? 10.0 : 6.0) * (tier >= 1 ? 1.20 : 1.0);
        skills.grantAbsorptionShield(player, absorb, durationTicks);
        player.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, player.getLocation().add(0, 1, 0), 24, 0.8, 0.6, 0.8, 0.03);
        player.playSound(player.getLocation(), Sound.ENTITY_WITHER_AMBIENT, 0.7f, 1.1f);
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "不死王の外套！" : "冥府の霊衣！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    private boolean ult(Player player, SkillItem item, CombatStats stats) {
        boolean evolved = item.evolved();
        int tier = item.uniqueTier();
        double base = WeaponPowerMath.weaponBase(player);
        Location center = player.getLocation().clone();
        NecroMinionManager manager = skills.minionManager();
        if (manager != null) {
            manager.spawnMinion(player, center.clone().add(1.5, 0, 0.0), false, true, NecroMinionManager.DEFAULT_LIFETIME_MS, base);
            manager.spawnMinion(player, center.clone().add(-1.5, 0, 0.0), false, true, NecroMinionManager.DEFAULT_LIFETIME_MS, base);
            manager.spawnMinion(player, center.clone().add(0.0, 0, 1.5), true, evolved, NecroMinionManager.GUARDIAN_LIFETIME_MS, base);
            if (tier >= 2) {
                manager.spawnMinion(player, center.clone().add(0.0, 0, -1.5), false, true, NecroMinionManager.DEFAULT_LIFETIME_MS, base);
            }
            if (evolved) {
                manager.healAndEmpowerMinions(player.getUniqueId(), 20.0, 10_000L);
            }
        }
        double radius = (evolved ? 10.0 : 8.0) + (tier >= 1 ? 2.0 : 0.0) + skills.effectiveAoeBonus(player, stats);
        int[] kills = {0};
        for (LivingEntity target : skills.nearbyHostiles(player, center, radius)) {
            boolean wasDead = target.isDead();
            target.setNoDamageTicks(0);
            skills.dealSkillDamage(player, target, base, 3.30, item, stats, ElementType.DARK);
            target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 80, 2, false, true, true));
            if (!wasDead && target.isDead() && !skills.isDummy(target)) {
                kills[0]++;
            }
        }
        center.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, center.clone().add(0, 1.2, 0), 40, radius * 0.45, 0.8, radius * 0.45, 0.05);
        center.getWorld().spawnParticle(Particle.SNOWFLAKE, center.clone().add(0, 1.2, 0), 28, radius * 0.45, 0.8, radius * 0.45, 0.04);
        center.getWorld().playSound(center, Sound.ENTITY_WITHER_SPAWN, 0.7f, 1.2f);

        if (evolved) {
            long step = CooldownMath.scaleTicks(10L, skills.effectiveCastSpeed(player, stats));
            for (int wave = 1; wave <= 2; wave++) {
                int waveIdx = wave;
                ElementType elem = (wave == 1) ? ElementType.ICE : ElementType.DARK;
                double mult = (wave == 1) ? 1.80 : 2.10;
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
                                        skills.dealSkillDamage(player, target, base, mult, item, stats, elem);
                                        if (!wasDead && target.isDead() && !skills.isDummy(target)) {
                                            kills[0]++;
                                        }
                                    }
                                    center.getWorld().spawnParticle(Particle.EXPLOSION_EMITTER, center.clone().add(0, 1, 0), 1);
                                    center.getWorld().playSound(center, Sound.ENTITY_GENERIC_EXPLODE, 0.9f, 0.8f);
                                    if (tier >= 3 && waveIdx == 2 && kills[0] > 0) {
                                        long red = dev.fugu.combat.core.HunterTiers.ultCooldownReductionMillis(tier, kills[0]);
                                        if (red > 0L) {
                                            skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.NECROMANCER_ULT, red);
                                        }
                                    }
                                },
                                wave * step);
            }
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
                                    skills.cooldowns().reduce(player.getUniqueId(), CombatSkills.NECROMANCER_ULT, red);
                                }
                            });
        }
        ActionBarOutbox.show("FuguCombat", player, Component.text(evolved ? "終焉・アビスロード！" : "冥界・死霊王降臨！", NamedTextColor.DARK_PURPLE));
        return true;
    }

    boolean hasCurse(LivingEntity target) {
        if (target == null) {
            return false;
        }
        UUID targetId = target.getUniqueId();
        CurseState curse = cursedTargets.get(targetId);
        if (curse == null) {
            return false;
        }
        if (System.currentTimeMillis() >= curse.expiryMs()) {
            cursedTargets.remove(targetId, curse);
            return false;
        }
        return true;
    }

    private void applyCurse(
            Player owner, LivingEntity target, boolean evolved, long durationMs, double vulnBonus) {
        if (target == null || PetTargetGuard.isProtectedPet(target)) {
            return;
        }
        long now = System.currentTimeMillis();
        cursedTargets.put(
                target.getUniqueId(),
                new CurseState(owner.getUniqueId(), now + durationMs, evolved, vulnBonus));
        target.addPotionEffect(
                new PotionEffect(PotionEffectType.WEAKNESS, (int) (durationMs / 50L), 1, false, true, true));
        skills.applyVulnerability(target, vulnBonus, durationMs);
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
        return eye.clone().add(dir.multiply(Math.min(12.0, maxRange)));
    }

    private static Vector flatForward(Player player) {
        Vector dir = player.getLocation().getDirection().setY(0);
        if (dir.lengthSquared() < 1.0e-6) {
            return new Vector(0, 0, 1);
        }
        return dir.normalize();
    }

    private record CurseState(UUID ownerId, long expiryMs, boolean evolved, double vulnBonus) {}

    private record WraithState(long expiryMs, boolean evolved, SkillItem item) {}
}
