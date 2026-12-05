package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

        assertNull(AffixEffects.binding(AffixKind.DURABILITY, GearKind.SWORD));
        assertNull(AffixEffects.binding(AffixKind.FALL, GearKind.BOOTS));
        assertNull(AffixEffects.binding(AffixKind.MOVE, GearKind.SWORD));
        assertNull(AffixEffects.binding(AffixKind.LUCK, GearKind.HOE));
        assertNull(AffixEffects.binding(AffixKind.FALL, GearKind.LEGGINGS));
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
