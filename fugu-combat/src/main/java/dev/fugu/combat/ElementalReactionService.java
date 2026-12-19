package dev.fugu.combat;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.combat.core.ElementSystem;
import dev.fugu.combat.core.ElementSystem.ReactionType;
import dev.fugu.combat.core.ElementType;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Manages per-target elemental auras, ICDs, Catalyze debuffs, reactions, and biome bonuses. */
public final class ElementalReactionService {
    public static final long AURA_TTL_MS = 6_000L;
    public static final long REACTION_ICD_MS = 2_500L;
    public static final long CATALYZE_DURATION_MS = 5_000L;
    public static final double CATALYZE_VULNERABILITY_PERCENT = 10.0;

    public record ReactionOutcome(ReactionType type, double bonusDamage, int soulRefund) {}

    private record AuraState(ElementType element, long expiresAtMs) {}

    private final Map<UUID, AuraState> auras = new ConcurrentHashMap<>();
    private final Map<UUID, Long> icdUntilMs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> catalyzeUntilMs = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> reacting = ThreadLocal.withInitial(() -> false);

    public ReactionOutcome recordHit(
            Player attacker,
            LivingEntity target,
            ElementType element,
            double baseDamage,
            double elementDamagePct,
            double reactionBonusPct) {
        return recordHit(
                attacker, target, element, baseDamage, elementDamagePct, reactionBonusPct, null);
    }

    public ReactionOutcome recordHit(
            Player attacker,
            LivingEntity target,
            ElementType element,
            double baseDamage,
            double elementDamagePct,
            double reactionBonusPct,
            BiPredicate<LivingEntity, Double> splashHandler) {
        return recordHit(
                attacker,
                target,
                element,
                baseDamage,
                elementDamagePct,
                reactionBonusPct,
                0.0,
                0L,
                splashHandler);
    }

    public ReactionOutcome recordHit(
            Player attacker,
            LivingEntity target,
            ElementType element,
            double baseDamage,
            double elementDamagePct,
            double reactionBonusPct,
            double reactionRadiusBonus,
            long icdReductionMs,
            BiPredicate<LivingEntity, Double> splashHandler) {
        if (target == null
                || element == null
                || target.isDead()
                || PetTargetGuard.isProtectedPet(target)) {
            return null;
        }
        if (Boolean.TRUE.equals(reacting.get())) {
            return null;
        }
        long now = System.currentTimeMillis();
        UUID targetId = target.getUniqueId();
        AuraState existing = auras.get(targetId);
        if (existing != null && existing.expiresAtMs() <= now) {
            auras.remove(targetId, existing);
            existing = null;
        }
        if (existing == null || existing.element() == element) {
            auras.put(targetId, new AuraState(element, now + AURA_TTL_MS));
            return null;
        }
        long icdUntil = icdUntilMs.getOrDefault(targetId, 0L);
        if (icdUntil > now) {
            return null;
        }
        ReactionType reaction = ElementSystem.resolveReaction(existing.element(), element);
        if (reaction == null) {
            auras.put(targetId, new AuraState(element, now + AURA_TTL_MS));
            return null;
        }
        auras.remove(targetId);
        long effectiveIcdMs = Math.max(500L, REACTION_ICD_MS - Math.max(0L, icdReductionMs));
        icdUntilMs.put(targetId, now + effectiveIcdMs);

        double scale =
                Math.max(
                        0.20,
                        1.0
                                + Math.max(0.0, elementDamagePct) / 100.0
                                + reactionBonusPct / 100.0);
        double bonusDamage = Math.max(0.0, baseDamage) * reaction.damageMultiplier() * scale;

        if (reaction == ReactionType.CATALYZE) {
            catalyzeUntilMs.put(targetId, now + CATALYZE_DURATION_MS);
        } else if (reaction == ReactionType.BURN_SPREAD && !isDummy(target)) {
            target.setFireTicks(Math.max(target.getFireTicks(), 60));
        }

        playReactionEffects(attacker, target, reaction, bonusDamage);

        if (splashHandler != null && reaction.splashRadius() > 0.0) {
            double splashRadius = Math.max(0.5, reaction.splashRadius() + reactionRadiusBonus);
            applySplash(target, reaction, splashRadius, bonusDamage, splashHandler);
        }

        return new ReactionOutcome(reaction, bonusDamage, reaction.soulRefund());
    }

    public ElementType activeAura(LivingEntity target) {
        if (target == null) {
            return null;
        }
        UUID targetId = target.getUniqueId();
        AuraState existing = auras.get(targetId);
        if (existing == null) {
            return null;
        }
        if (existing.expiresAtMs() <= System.currentTimeMillis()) {
            auras.remove(targetId, existing);
            return null;
        }
        return existing.element();
    }

    public double catalyzeVulnerabilityPercent(LivingEntity target) {
        if (target == null) {
            return 0.0;
        }
        UUID targetId = target.getUniqueId();
        Long until = catalyzeUntilMs.get(targetId);
        if (until == null) {
            return 0.0;
        }
        if (until <= System.currentTimeMillis()) {
            catalyzeUntilMs.remove(targetId, until);
            return 0.0;
        }
        return CATALYZE_VULNERABILITY_PERCENT;
    }

    public double biomeBonusPercent(Player player, ElementType element) {
        if (player == null || element == null) {
            return 0.0;
        }
        World world = player.getWorld();
        long time = world.getTime() % 24_000L;
        boolean night = time >= 13_000L && time < 23_000L;
        boolean storming = world.hasStorm() || world.isThundering();
        Biome biome = player.getLocation().getBlock().getBiome();
        ElementSystem.BiomeAffinity affinity =
                ElementSystem.classifyBiome(biome.getKey().getKey(), storming);
        return ElementSystem.biomeBonusPercent(element, affinity, night);
    }

    public void cleanup() {
        long now = System.currentTimeMillis();
        auras.entrySet().removeIf(entry -> entry.getValue().expiresAtMs() <= now);
        icdUntilMs.entrySet().removeIf(entry -> entry.getValue() <= now);
        catalyzeUntilMs.entrySet().removeIf(entry -> entry.getValue() <= now);
    }

    public void clear() {
        auras.clear();
        icdUntilMs.clear();
        catalyzeUntilMs.clear();
        reacting.remove();
    }

    private void applySplash(
            LivingEntity originTarget,
            ReactionType reaction,
            double radius,
            double bonusDamage,
            BiPredicate<LivingEntity, Double> splashHandler) {
        World world = originTarget.getWorld();
        Location center = originTarget.getLocation();
        double radiusSq = radius * radius;
        double splashDamage = bonusDamage;
        boolean originIsDummy = isDummy(originTarget);
        reacting.set(true);
        try {
            for (Entity entity : world.getNearbyEntities(center, radius, radius, radius)) {
                if (!(entity instanceof LivingEntity living)
                        || entity instanceof Player
                        || living.isDead()
                        || living.getUniqueId().equals(originTarget.getUniqueId())
                        || living.getScoreboardTags().contains(NecroMinionManager.TAG_MINION)
                        || PetTargetGuard.isProtectedPet(living)) {
                    continue;
                }
                boolean targetIsDummy = isDummy(living);
                if (living instanceof ArmorStand && !targetIsDummy) {
                    continue;
                }
                if (originIsDummy && !targetIsDummy) {
                    continue;
                }
                if (living.getLocation().distanceSquared(center) > radiusSq) {
                    continue;
                }
                boolean hitLanded = splashHandler.test(living, splashDamage);
                if (hitLanded && !targetIsDummy && reaction == ReactionType.BURN_SPREAD) {
                    living.setFireTicks(Math.max(living.getFireTicks(), 60));
                }
            }
        } finally {
            reacting.remove();
        }
    }

    private static boolean isDummy(Entity entity) {
        return entity != null && entity.getScoreboardTags().contains(TrainingDummyService.TAG_DUMMY);
    }

    private static void playReactionEffects(
            Player attacker, LivingEntity target, ReactionType reaction, double bonusDamage) {
        if (Bukkit.getServer() == null) {
            return;
        }
        World world = target.getWorld();
        Location at = target.getLocation().add(0, 1.0, 0);
        switch (reaction) {
            case OVERLOAD -> {
                world.spawnParticle(Particle.EXPLOSION, at, 1, 0.2, 0.2, 0.2, 0.0);
                world.spawnParticle(Particle.ELECTRIC_SPARK, at, 16, 0.5, 0.5, 0.5, 0.08);
                world.playSound(at, Sound.ENTITY_GENERIC_EXPLODE, 0.7f, 1.3f);
            }
            case CATALYZE -> {
                world.spawnParticle(Particle.ELECTRIC_SPARK, at, 14, 0.4, 0.5, 0.4, 0.06);
                world.spawnParticle(Particle.HAPPY_VILLAGER, at, 10, 0.4, 0.4, 0.4, 0.02);
                world.playSound(at, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.4f, 1.8f);
            }
            case BURN_SPREAD -> {
                world.spawnParticle(Particle.FLAME, at, 18, 0.5, 0.4, 0.5, 0.05);
                world.playSound(at, Sound.ITEM_FIRECHARGE_USE, 0.8f, 1.1f);
            }
            case SHATTER -> {
                world.spawnParticle(Particle.END_ROD, at, 14, 0.35, 0.5, 0.35, 0.06);
                world.spawnParticle(Particle.WITCH, at, 10, 0.3, 0.4, 0.3, 0.04);
                world.playSound(at, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.8f, 1.5f);
            }
        }
        CombatSkillVfxEffects.playReactionChime(attacker, at);
        if (attacker != null && attacker.isOnline()) {
            String extra =
                    reaction.soulRefund() > 0
                            ? " ソウル+" + reaction.soulRefund()
                            : (reaction == ReactionType.CATALYZE ? " 被ダメ+10%" : "");
            ActionBarOutbox.show("FuguCombat", attacker,
                    Component.text(
                            reaction.display()
                                    + "！ +"
                                    + Math.round(bonusDamage)
                                    + extra,
                            NamedTextColor.GOLD));
        }
    }
}
