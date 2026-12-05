package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.ElementSystem;
import dev.fugu.combat.core.ElementSystem.BiomeAffinity;
import dev.fugu.combat.core.ElementSystem.ReactionType;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.TrainingDummyMetrics;
import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.junit.jupiter.api.Test;

final class ElementSystemTest {
    @Test
    void mapsAllEightSkillsToSixElementsIncludingEvolutions() {
        assertEquals(6, ElementType.values().length);
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.RAPID, false));
        assertEquals(ElementType.NATURE, ElementType.forSkill(HunterSkills.TRAP, false));
        assertEquals(ElementType.DARK, ElementType.forSkill(HunterSkills.MARK, false));
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.BACKSTEP, false));
        assertEquals(ElementType.NATURE, ElementType.forSkill(HunterSkills.RAIN, false));
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.RAIN, true));
        assertEquals(ElementType.NATURE, ElementType.forSkill(HunterSkills.NET, false));
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.NET, true));
        assertEquals(ElementType.FIRE, ElementType.forSkill(HunterSkills.BLAST, false));
        assertEquals(ElementType.LIGHTNING, ElementType.forSkill(HunterSkills.ULT, true));
        assertNull(ElementType.forSkill("unknown", false));
    }

    @Test
    void resolvesFourReactionsOrderIndependentlyAndRejectsSameElement() {
        for (ElementType e : ElementType.values()) {
            assertNull(ElementSystem.resolveReaction(e, e));
        }

        assertEquals(ReactionType.OVERLOAD, ElementSystem.resolveReaction(ElementType.FIRE, ElementType.LIGHTNING));
        assertEquals(ReactionType.OVERLOAD, ElementSystem.resolveReaction(ElementType.LIGHTNING, ElementType.FIRE));
        assertEquals(ReactionType.OVERLOAD, ElementSystem.resolveReaction(ElementType.ICE, ElementType.FIRE));
        assertEquals(ReactionType.OVERLOAD, ElementSystem.resolveReaction(ElementType.ICE, ElementType.LIGHTNING));

        assertEquals(ReactionType.CATALYZE, ElementSystem.resolveReaction(ElementType.LIGHTNING, ElementType.NATURE));
        assertEquals(ReactionType.CATALYZE, ElementSystem.resolveReaction(ElementType.NATURE, ElementType.LIGHTNING));

        assertEquals(ReactionType.BURN_SPREAD, ElementSystem.resolveReaction(ElementType.FIRE, ElementType.NATURE));
        assertEquals(ReactionType.BURN_SPREAD, ElementSystem.resolveReaction(ElementType.NATURE, ElementType.FIRE));

        assertEquals(ReactionType.SHATTER, ElementSystem.resolveReaction(ElementType.DARK, ElementType.LIGHT));
        assertEquals(ReactionType.SHATTER, ElementSystem.resolveReaction(ElementType.LIGHTNING, ElementType.DARK));
        assertEquals(ReactionType.SHATTER, ElementSystem.resolveReaction(ElementType.FIRE, ElementType.DARK));
    }

    @Test
    void biomeBonusesAreStrictlyNonNegativeWithExpectedMatches() {
        for (ElementType element : ElementType.values()) {
            for (BiomeAffinity affinity : BiomeAffinity.values()) {
                for (boolean night : new boolean[] {false, true}) {
                    assertTrue(ElementSystem.biomeBonusPercent(element, affinity, night) >= 0.0);
                }
            }
        }
        assertEquals(8.0, ElementSystem.biomeBonusPercent(ElementType.FIRE, BiomeAffinity.HOT, false), 0.0001);
        assertEquals(8.0, ElementSystem.biomeBonusPercent(ElementType.ICE, BiomeAffinity.COLD, false), 0.0001);
        assertEquals(8.0, ElementSystem.biomeBonusPercent(ElementType.LIGHTNING, BiomeAffinity.WET_STORM, false), 0.0001);
        assertEquals(8.0, ElementSystem.biomeBonusPercent(ElementType.NATURE, BiomeAffinity.LUSH, false), 0.0001);
        assertEquals(5.0, ElementSystem.biomeBonusPercent(ElementType.LIGHT, BiomeAffinity.NEUTRAL, false), 0.0001);
        assertEquals(0.0, ElementSystem.biomeBonusPercent(ElementType.LIGHT, BiomeAffinity.NEUTRAL, true), 0.0001);
        assertEquals(6.0, ElementSystem.biomeBonusPercent(ElementType.DARK, BiomeAffinity.NEUTRAL, true), 0.0001);
        assertEquals(0.0, ElementSystem.biomeBonusPercent(ElementType.DARK, BiomeAffinity.NEUTRAL, false), 0.0001);
    }

    @Test
    void classifyBiomePlacesMangroveSwampInWetStormBeforeColdGrove() {
        assertEquals(BiomeAffinity.WET_STORM, ElementSystem.classifyBiome("mangrove_swamp", false));
        assertEquals(BiomeAffinity.WET_STORM, ElementSystem.classifyBiome("minecraft:mangrove_swamp", false));
        assertEquals(BiomeAffinity.COLD, ElementSystem.classifyBiome("grove", false));
        assertEquals(BiomeAffinity.COLD, ElementSystem.classifyBiome("frozen_ocean", false));
    }

    @Test
    void elementalReactionServiceTriggersShatterOnDarkPlusLightning() {
        World world =
                (World)
                        Proxy.newProxyInstance(
                                World.class.getClassLoader(),
                                new Class<?>[] {World.class},
                                (proxy, method, args) -> null);
        UUID targetId = UUID.randomUUID();
        Location loc = new Location(world, 0.0, 64.0, 0.0);
        LivingEntity target =
                (LivingEntity)
                        Proxy.newProxyInstance(
                                LivingEntity.class.getClassLoader(),
                                new Class<?>[] {LivingEntity.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getUniqueId" -> targetId;
                                            case "isDead" -> false;
                                            case "getWorld" -> world;
                                            case "getLocation" -> loc.clone();
                                            case "getScoreboardTags" -> Set.of();
                                            case "equals" -> proxy == args[0];
                                            case "hashCode" -> targetId.hashCode();
                                            default -> null;
                                        });

        ElementalReactionService service = new ElementalReactionService();
        assertNull(
                service.recordHit(
                        null,
                        target,
                        ElementType.forSkill(HunterSkills.MARK, false),
                        20.0,
                        0.0,
                        0.0,
                        null));
        var outcome =
                service.recordHit(
                        null,
                        target,
                        ElementType.forSkill(HunterSkills.RAPID, false),
                        20.0,
                        0.0,
                        0.0,
                        null);
        assertEquals(ReactionType.SHATTER, outcome.type());
        assertEquals(8, outcome.soulRefund());
        assertEquals(5.0, outcome.bonusDamage(), 0.0001);
    }

    @Test
    void dummyMetricsTracksAndResetsReactions() {
        TrainingDummyMetrics metrics = new TrainingDummyMetrics();
        metrics.recordHit(25.0, 1_000L);
        metrics.recordReaction();
        metrics.recordReaction(2_000L);
        assertEquals(2, metrics.reactions());

        metrics.refresh(12_500L);
        assertEquals(0, metrics.reactions());
        assertEquals(0, metrics.hits());
    }
}
