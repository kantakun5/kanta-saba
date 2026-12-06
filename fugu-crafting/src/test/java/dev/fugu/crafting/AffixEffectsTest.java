package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class AffixEffectsTest {
    @Test
    void attributeKeysSlotsAndOperations() {
        AffixEffects.AttributeBinding attack = AffixEffects.binding(AffixKind.ATTACK, GearKind.SWORD);
        assertEquals("attack_damage", attack.attribute());
        assertEquals("affix_attack", attack.key());
        assertEquals("multiply_scalar_1", attack.operation());
        assertEquals("mainhand", attack.slotGroup());
        assertEquals(attack, AffixEffects.binding(AffixKind.ATTACK, GearKind.BOW));
        assertEquals(attack, AffixEffects.binding(AffixKind.ATTACK, GearKind.CROSSBOW));
        assertEquals(0.02, AffixEffects.scalar(2), 1.0e-9);
        assertEquals(0.08, AffixEffects.scalar(8), 1.0e-9);
        assertEquals(2.16, AffixEffects.scaledProjectileDamage(2.0, 8), 1.0e-9);
        assertEquals(2.06, AffixEffects.scaledProjectileDamage(2.0, 3), 1.0e-9);
        assertEquals(2.0, AffixEffects.scaledProjectileDamage(2.0, 0), 1.0e-9);
        assertEquals(0.0, AffixEffects.scaledProjectileDamage(0.0, 8), 1.0e-9);

        AffixEffects.AttributeBinding mining = AffixEffects.binding(AffixKind.MINING, GearKind.PICKAXE);
        assertEquals("block_break_speed", mining.attribute());
        assertEquals("affix_mining", mining.key());
        assertEquals("add_scalar", mining.operation());
        assertEquals("mainhand", mining.slotGroup());
        assertEquals(0.12, AffixEffects.scalar(12), 1.0e-9);

        AffixEffects.AttributeBinding legs = AffixEffects.binding(AffixKind.MOVE, GearKind.LEGGINGS);
        assertEquals("movement_speed", legs.attribute());
        assertEquals("affix_move_legs", legs.key());
        assertEquals("add_scalar", legs.operation());
        assertEquals("legs", legs.slotGroup());

        AffixEffects.AttributeBinding feet = AffixEffects.binding(AffixKind.MOVE, GearKind.BOOTS);
        assertEquals("affix_move_feet", feet.key());
        assertEquals("feet", feet.slotGroup());
        assertEquals(0.02, AffixEffects.scalar(2), 1.0e-9);
        assertEquals(0.10, AffixEffects.scalar(10), 1.0e-9);

        AffixEffects.AttributeBinding healthHead = AffixEffects.binding(AffixKind.HEALTH, GearKind.HELMET);
        assertEquals("max_health", healthHead.attribute());
        assertEquals("affix_health_head", healthHead.key());
        assertEquals("add_scalar", healthHead.operation());
        assertEquals("head", healthHead.slotGroup());
        assertEquals("affix_health_chest", AffixEffects.binding(AffixKind.HEALTH, GearKind.CHESTPLATE).key());
        assertEquals("chest", AffixEffects.binding(AffixKind.HEALTH, GearKind.CHESTPLATE).slotGroup());
        assertEquals("affix_health_legs", AffixEffects.binding(AffixKind.HEALTH, GearKind.LEGGINGS).key());
        assertEquals("legs", AffixEffects.binding(AffixKind.HEALTH, GearKind.LEGGINGS).slotGroup());
        assertNull(AffixEffects.binding(AffixKind.HEALTH, GearKind.BOOTS));

        AffixEffects.AttributeBinding kbHead = AffixEffects.binding(AffixKind.KNOCKBACK, GearKind.HELMET);
        assertEquals("knockback_resistance", kbHead.attribute());
        assertEquals("affix_kb_head", kbHead.key());
        assertEquals("add_number", kbHead.operation());
        assertEquals("head", kbHead.slotGroup());
        assertEquals("affix_kb_chest", AffixEffects.binding(AffixKind.KNOCKBACK, GearKind.CHESTPLATE).key());
        assertEquals("affix_kb_legs", AffixEffects.binding(AffixKind.KNOCKBACK, GearKind.LEGGINGS).key());
        assertNull(AffixEffects.binding(AffixKind.KNOCKBACK, GearKind.BOOTS));

        AffixEffects.AttributeBinding haste = AffixEffects.binding(AffixKind.HASTE, GearKind.SWORD);
        assertEquals("attack_speed", haste.attribute());
        assertEquals("affix_haste", haste.key());
        assertEquals("add_scalar", haste.operation());
        assertEquals("mainhand", haste.slotGroup());
        assertEquals(haste, AffixEffects.binding(AffixKind.HASTE, GearKind.SPEAR));
        assertNull(AffixEffects.binding(AffixKind.HASTE, GearKind.BOW));

        AffixEffects.AttributeBinding reach = AffixEffects.binding(AffixKind.REACH, GearKind.PICKAXE);
        assertEquals("block_interaction_range", reach.attribute());
        assertEquals("affix_reach", reach.key());
        assertEquals("add_scalar", reach.operation());
        assertEquals("mainhand", reach.slotGroup());
        assertEquals(reach, AffixEffects.binding(AffixKind.REACH, GearKind.AXE));
        assertNull(AffixEffects.binding(AffixKind.REACH, GearKind.SWORD));

        assertNull(AffixEffects.binding(AffixKind.DURABILITY, GearKind.SWORD));
        assertNull(AffixEffects.binding(AffixKind.FALL, GearKind.BOOTS));
        assertNull(AffixEffects.binding(AffixKind.MOVE, GearKind.SWORD));
        assertNull(AffixEffects.binding(AffixKind.LUCK, GearKind.HOE));
        assertNull(AffixEffects.binding(AffixKind.FALL, GearKind.LEGGINGS));
        assertNull(AffixEffects.binding(AffixKind.DEFENSE, GearKind.CHESTPLATE));
        assertNull(AffixEffects.binding(AffixKind.CRIT, GearKind.SWORD));
    }

    @Test
    void defenseSumsArmorPiecesCapsAtMaxAndSkipsExcludedCauses() {
        AffixRecord head = new AffixRecord(Rarity.LEGENDARY, List.of(new RolledAffix(AffixKind.DEFENSE, 6)));
        AffixRecord chest = new AffixRecord(Rarity.LEGENDARY, List.of(new RolledAffix(AffixKind.DEFENSE, 6)));
        AffixRecord legs = new AffixRecord(Rarity.LEGENDARY, List.of(new RolledAffix(AffixKind.DEFENSE, 6)));
        AffixRecord boots = new AffixRecord(Rarity.LEGENDARY, List.of(new RolledAffix(AffixKind.DEFENSE, 6)));

        assertEquals(12, AffixEffects.totalDefensePercent(Arrays.asList(head, null, chest), 20));
        assertEquals(20, AffixEffects.totalDefensePercent(List.of(head, chest, legs, boots), 20));
        assertEquals(0, AffixEffects.totalDefensePercent(List.of(), 20));
        assertEquals(0, AffixEffects.totalDefensePercent(null, 20));

        assertEquals(16.0, AffixEffects.reducedDefenseDamage(20.0, 20), 1.0e-9);
        assertEquals(20.0, AffixEffects.reducedDefenseDamage(20.0, 0), 1.0e-9);
        assertEquals(0.0, AffixEffects.reducedDefenseDamage(0.0, 20), 1.0e-9);

        for (String excluded : List.of("FALL", "VOID", "SUICIDE", "KILL", "STARVATION", "CUSTOM", "WORLD_BORDER")) {
            assertTrue(AffixEffects.isDefenseExcludedCause(excluded), excluded);
        }
        assertFalse(AffixEffects.isDefenseExcludedCause("ENTITY_ATTACK"));
        assertFalse(AffixEffects.isDefenseExcludedCause("PROJECTILE"));
        assertFalse(AffixEffects.isDefenseExcludedCause("FIRE"));
        assertFalse(AffixEffects.isDefenseExcludedCause(null));
    }

    @Test
    void critProcsAndScalesDamage() {
        assertTrue(AffixEffects.critProcs(15, 0.0));
        assertTrue(AffixEffects.critProcs(15, 0.149));
        assertFalse(AffixEffects.critProcs(15, 0.15));
        assertFalse(AffixEffects.critProcs(0, 0.0));

        assertEquals(13.5, AffixEffects.scaledCritDamage(10.0, 1.35), 1.0e-9);
        assertEquals(10.0, AffixEffects.scaledCritDamage(10.0, 1.0), 1.0e-9);
        assertEquals(10.0, AffixEffects.scaledCritDamage(10.0, 0.5), 1.0e-9);
        assertEquals(0.0, AffixEffects.scaledCritDamage(0.0, 1.35), 1.0e-9);
    }

    @Test
    void meleeCritFiltersToMeleeCausesAndMeleeWeaponsOnly() {
        assertTrue(AffixEffects.isMeleeCritCause("ENTITY_ATTACK"));
        assertTrue(AffixEffects.isMeleeCritCause("entity_sweep_attack"));
        assertFalse(AffixEffects.isMeleeCritCause("THORNS"));
        assertFalse(AffixEffects.isMeleeCritCause("PROJECTILE"));
        assertFalse(AffixEffects.isMeleeCritCause("ENTITY_EXPLOSION"));
        assertFalse(AffixEffects.isMeleeCritCause("MAGIC"));
        assertFalse(AffixEffects.isMeleeCritCause(null));
        assertFalse(AffixEffects.isMeleeCritCause("  "));

        assertTrue(AffixEffects.isMeleeCritGear(GearKind.SWORD));
        assertTrue(AffixEffects.isMeleeCritGear(GearKind.AXE));
        assertTrue(AffixEffects.isMeleeCritGear(GearKind.MACE));
        assertTrue(AffixEffects.isMeleeCritGear(GearKind.SPEAR));
        assertFalse(AffixEffects.isMeleeCritGear(GearKind.BOW));
        assertFalse(AffixEffects.isMeleeCritGear(GearKind.CROSSBOW));
        assertFalse(AffixEffects.isMeleeCritGear(GearKind.PICKAXE));
        assertFalse(AffixEffects.isMeleeCritGear(GearKind.HELMET));
        assertFalse(AffixEffects.isMeleeCritGear(GearKind.OTHER));
        assertFalse(AffixEffects.isMeleeCritGear(null));
    }

    @Test
    void durabilityCancelsWithTheStoredChance() {
        assertTrue(AffixEffects.cancelDurabilityLoss(5, 0.0));
        assertTrue(AffixEffects.cancelDurabilityLoss(5, 0.049));
        assertFalse(AffixEffects.cancelDurabilityLoss(5, 0.05));
        assertTrue(AffixEffects.cancelDurabilityLoss(25, 0.249));
        assertFalse(AffixEffects.cancelDurabilityLoss(25, 0.25));
        assertFalse(AffixEffects.cancelDurabilityLoss(0, 0.0));
    }

    @Test
    void fallDamageIsReducedByTheStoredPercent() {
        assertEquals(19.0, AffixEffects.reducedFallDamage(20.0, 5), 1.0e-9);
        assertEquals(15.0, AffixEffects.reducedFallDamage(20.0, 25), 1.0e-9);
        assertEquals(20.0, AffixEffects.reducedFallDamage(20.0, 0), 1.0e-9);
        assertEquals(0.0, AffixEffects.reducedFallDamage(0.0, 25), 1.0e-9);
    }

    @Test
    void luckSkipsSilkTouchOreBlocksAndProcsOnTheChance() {
        assertTrue(AffixEffects.luckProcs(10, 0.099));
        assertFalse(AffixEffects.luckProcs(10, 0.10));
        assertFalse(AffixEffects.luckProcs(2, 0.02));
        assertEquals(List.of(), AffixEffects.luckCandidates("DIAMOND_ORE", List.of("DIAMOND_ORE")));
        assertEquals(List.of(0), AffixEffects.luckCandidates("DIAMOND_ORE", List.of("DIAMOND")));
        assertEquals(List.of(1), AffixEffects.luckCandidates("minecraft:diamond_ore", List.of("DIAMOND_ORE", "diamond")));
        assertEquals(List.of(), AffixEffects.luckCandidates("STONE", List.of("COBBLESTONE")));
        assertEquals(List.of(0), AffixEffects.luckCandidates("WHEAT", List.of("WHEAT")));
        assertEquals(List.of(0), AffixEffects.luckCandidates("CARROTS", List.of("CARROT")));
        assertTrue(OreCrops.isOre("DEEPSLATE_IRON_ORE"));
        assertTrue(OreCrops.isCrop("SWEET_BERRY_BUSH"));
        assertFalse(OreCrops.luckTarget("ANCIENT_DEBRIS"));
        assertFalse(OreCrops.luckTarget("MELON_STEM"));
    }

    @Test
    void luckBlocksPumpkinMelonAndImmatureCrops() {
        assertFalse(OreCrops.isCrop("PUMPKIN"));
        assertFalse(OreCrops.isCrop("MELON"));
        assertFalse(OreCrops.luckTarget("PUMPKIN"));
        assertFalse(OreCrops.luckTarget("MELON"));
        assertEquals(List.of(), AffixEffects.luckCandidates("PUMPKIN", List.of("PUMPKIN")));
        assertEquals(List.of(), AffixEffects.luckCandidates("MELON", List.of("MELON")));
        assertEquals(List.of(), AffixEffects.luckCandidates("MELON", List.of("MELON_SLICE")));
        assertFalse(OreCrops.isMatureAge(0, 7));
        assertFalse(OreCrops.isMatureAge(6, 7));
        assertFalse(OreCrops.isMatureAge(0, 0));
        assertTrue(OreCrops.isMatureAge(7, 7));
        assertTrue(OreCrops.isMatureAge(3, 3));
    }
}
