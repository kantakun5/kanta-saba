package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class AffixItemsTest {
    private static final AffixItems.ModifierSpec DIAMOND_DAMAGE =
            new AffixItems.ModifierSpec(
                    "minecraft:attack_damage",
                    "minecraft:base_attack_damage",
                    5.0,
                    "ADD_VALUE",
                    "mainhand");
    private static final AffixItems.ModifierSpec DIAMOND_SPEED =
            new AffixItems.ModifierSpec(
                    "minecraft:attack_speed",
                    "minecraft:base_attack_speed",
                    -2.4,
                    "ADD_VALUE",
                    "mainhand");
    private static final AffixItems.ModifierSpec NETHERITE_DAMAGE =
            new AffixItems.ModifierSpec(
                    "minecraft:attack_damage",
                    "minecraft:base_attack_damage",
                    6.0,
                    "ADD_VALUE",
                    "mainhand");
    private static final AffixItems.ModifierSpec CUSTOM_BONUS =
            new AffixItems.ModifierSpec(
                    "minecraft:attack_damage",
                    "otherplugin:custom_bonus",
                    2.0,
                    "ADD_VALUE",
                    "mainhand");

    @Test
    void remainingAfterRemovingDefaultsStripsPreviousMaterialDefaultsOnly() {
        List<AffixItems.ModifierSpec> prevDefaults = List.of(DIAMOND_DAMAGE, DIAMOND_SPEED);

        assertEquals(
                List.of(),
                AffixItems.remainingAfterRemovingDefaults(
                        List.of(DIAMOND_SPEED, DIAMOND_DAMAGE), prevDefaults));

        assertEquals(
                List.of(CUSTOM_BONUS),
                AffixItems.remainingAfterRemovingDefaults(
                        List.of(DIAMOND_DAMAGE, CUSTOM_BONUS, DIAMOND_SPEED), prevDefaults));

        assertEquals(
                List.of(NETHERITE_DAMAGE),
                AffixItems.remainingAfterRemovingDefaults(List.of(NETHERITE_DAMAGE), prevDefaults));
    }

    @Test
    void shouldClearAttributeModifiersDetectsEmptyAndVanillaDefaultMatches() {
        List<AffixItems.ModifierSpec> netheriteDefaults = List.of(NETHERITE_DAMAGE, DIAMOND_SPEED);
        List<AffixItems.ModifierSpec> diamondDefaults = List.of(DIAMOND_DAMAGE, DIAMOND_SPEED);

        // Bow/crossbow (empty defaults, empty remaining) -> clear empty [] component
        assertTrue(AffixItems.shouldClearAttributeModifiers(List.of(), List.of()));
        // Stripped sword with only its own vanilla defaults -> clear explicit component
        assertTrue(
                AffixItems.shouldClearAttributeModifiers(
                        List.of(DIAMOND_SPEED, DIAMOND_DAMAGE), diamondDefaults));
        // Old diamond defaults on a netherite item do NOT match netherite defaults
        assertFalse(AffixItems.shouldClearAttributeModifiers(diamondDefaults, netheriteDefaults));
        // After removing old defaults, remaining is empty -> cleared
        List<AffixItems.ModifierSpec> afterPrevRemoval =
                AffixItems.remainingAfterRemovingDefaults(diamondDefaults, diamondDefaults);
        assertTrue(AffixItems.shouldClearAttributeModifiers(afterPrevRemoval, netheriteDefaults));
        // Third-party custom modifiers are preserved
        assertFalse(
                AffixItems.shouldClearAttributeModifiers(
                        List.of(NETHERITE_DAMAGE, DIAMOND_SPEED, CUSTOM_BONUS), netheriteDefaults));
    }

    @Test
    void sameModifierSpecHandlesFloatingZeroAndNulls() {
        AffixItems.ModifierSpec posZero =
                new AffixItems.ModifierSpec("a", "k", 0.0, "ADD_VALUE", "mainhand");
        AffixItems.ModifierSpec negZero =
                new AffixItems.ModifierSpec("a", "k", -0.0, "ADD_VALUE", "mainhand");
        assertTrue(AffixItems.sameModifierSpec(posZero, negZero));
        assertFalse(AffixItems.sameModifierSpec(posZero, null));
        assertFalse(AffixItems.sameModifierSpec(null, posZero));
    }
}
