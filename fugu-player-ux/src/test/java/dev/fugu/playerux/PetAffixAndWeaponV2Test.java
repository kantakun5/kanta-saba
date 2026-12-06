package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.EntityDamageEvent;
import org.junit.jupiter.api.Test;

class PetAffixAndWeaponV2Test {
    @Test
    void affixBodyParsesB160DefenseHealthKnockbackCritAndCapsDefenseAt20() {
        assertEquals(6, PetAffixBody.defensePercent("defense=6,health=8"));
        assertEquals(0, PetAffixBody.defensePercent("fall=25,attack=8"));
        assertEquals(8, PetAffixBody.healthPercent("defense=6,health=8"));
        assertEquals(16, PetAffixBody.knockbackPercent("knockback=16,crit=11"));
        assertEquals(11, PetAffixBody.critPercent("knockback=16,crit=11"));

        assertEquals(12, PetAffixBody.totalDefensePercent(20, "defense=4", "defense=6", "defense=2"));
        assertEquals(20, PetAffixBody.totalDefensePercent(20, "defense=8", "defense=8", "defense=8"));
        assertEquals(24, PetAffixBody.totalHealthPercent("health=8", "health=4", "health=12"));
        assertEquals(44, PetAffixBody.totalKnockbackPercent("knockback=12", "knockback=20", "knockback=12"));
        assertEquals(100, PetAffixBody.totalKnockbackPercent("knockback=60", "knockback=60"));
    }

    @Test
    void affixDefenseMitigatesNonExcludedCausesAndCritScales135() {
        assertTrue(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.FALL));
        assertTrue(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.VOID));
        assertTrue(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.SUICIDE));
        assertTrue(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.KILL));
        assertTrue(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.STARVATION));
        assertTrue(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.CUSTOM));
        assertTrue(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.WORLD_BORDER));
        assertFalse(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.ENTITY_ATTACK));
        assertFalse(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.PROJECTILE));
        assertFalse(PetGearCombat.affixDefenseExcluded(EntityDamageEvent.DamageCause.FIRE));

        assertEquals(8.0, PetGearCombat.applyAffixDefense(10.0, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 20), 1.0e-9);
        assertEquals(8.0, PetGearCombat.applyAffixDefense(10.0, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 50), 1.0e-9);
        assertEquals(10.0, PetGearCombat.applyAffixDefense(10.0, EntityDamageEvent.DamageCause.FALL, 20), 1.0e-9);
        assertEquals(10.0, PetGearCombat.applyAffixDefense(10.0, EntityDamageEvent.DamageCause.VOID, 20), 1.0e-9);

        double vanillaAfter = PetGearCombat.mitigate(10.0, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 0, 0, 0, false, false, 20);
        assertEquals(8.0, vanillaAfter, 1.0e-9);

        assertTrue(PetGearCombat.affixCritProcs(15, 0.0));
        assertTrue(PetGearCombat.affixCritProcs(15, 0.149));
        assertFalse(PetGearCombat.affixCritProcs(15, 0.15));
        assertFalse(PetGearCombat.affixCritProcs(0, 0.0));
        assertEquals(13.5, PetGearCombat.applyAffixCrit(10.0), 1.0e-9);
    }

    @Test
    void maceAndSpearsAreAcceptedWeaponsWithExpectedVanillaTooltip() {
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.MACE));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.WOODEN_SPEAR));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.GOLDEN_SPEAR));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.STONE_SPEAR));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.COPPER_SPEAR));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.IRON_SPEAR));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.DIAMOND_SPEAR));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.NETHERITE_SPEAR));
        assertFalse(PetGearRules.accepts(PetGearSlot.WEAPON, Material.IRON_PICKAXE));
        assertFalse(PetGearRules.accepts(PetGearSlot.WEAPON, Material.BOW));
        assertFalse(PetGearRules.accepts(PetGearSlot.WEAPON, Material.AIR));

        assertEquals(6.0, PetWeaponMath.vanillaTooltip(Material.MACE), 1.0e-9);
        assertEquals(2.0, PetWeaponMath.vanillaTooltip(Material.WOODEN_SPEAR), 1.0e-9);
        assertEquals(2.0, PetWeaponMath.vanillaTooltip(Material.GOLDEN_SPEAR), 1.0e-9);
        assertEquals(3.0, PetWeaponMath.vanillaTooltip(Material.STONE_SPEAR), 1.0e-9);
        assertEquals(3.0, PetWeaponMath.vanillaTooltip(Material.COPPER_SPEAR), 1.0e-9);
        assertEquals(4.0, PetWeaponMath.vanillaTooltip(Material.IRON_SPEAR), 1.0e-9);
        assertEquals(5.0, PetWeaponMath.vanillaTooltip(Material.DIAMOND_SPEAR), 1.0e-9);
        assertEquals(6.0, PetWeaponMath.vanillaTooltip(Material.NETHERITE_SPEAR), 1.0e-9);
    }

    @Test
    void allSevenSpeciesContractBackpackAndTreatRulesMatchSpec() {
        assertTrue(PetSpecies.canHaveGear(EntityType.ALLAY, false));
        assertTrue(PetSpecies.canHaveGear(EntityType.AXOLOTL, false));
        assertTrue(PetSpecies.canHaveGear(EntityType.TROPICAL_FISH, false));
        assertTrue(PetSpecies.isContractPet(EntityType.ALLAY));
        assertTrue(PetSpecies.isContractPet(EntityType.AXOLOTL));
        assertTrue(PetSpecies.isContractPet(EntityType.TROPICAL_FISH));
        assertFalse(PetSpecies.isContractPet(EntityType.WOLF));

        assertTrue(PetSpecies.isSupportedPet(EntityType.TROPICAL_FISH));
        assertTrue(PetSpecies.canHoldWeapon(EntityType.WOLF));
        assertTrue(PetSpecies.canHoldWeapon(EntityType.FOX));
        assertTrue(PetSpecies.canHoldWeapon(EntityType.CAT));
        assertTrue(PetSpecies.canHoldWeapon(EntityType.AXOLOTL));
        assertFalse(PetSpecies.canHoldWeapon(EntityType.PARROT));
        assertFalse(PetSpecies.canHoldWeapon(EntityType.ALLAY));
        assertFalse(PetSpecies.canHoldWeapon(EntityType.TROPICAL_FISH));

        for (EntityType supported : java.util.List.of(
                EntityType.WOLF,
                EntityType.CAT,
                EntityType.PARROT,
                EntityType.FOX,
                EntityType.ALLAY,
                EntityType.AXOLOTL,
                EntityType.TROPICAL_FISH)) {
            assertTrue(PetSpecies.isSupportedPet(supported));
            assertTrue(PetSpecies.isBackpackEligible(supported));
        }
        assertFalse(PetSpecies.isBackpackEligible(EntityType.ZOMBIE));
        assertFalse(PetSpecies.isBackpackEligible(null));

        assertEquals("アレイ", PetSpecies.speciesDisplayName(EntityType.ALLAY));
        assertEquals("ウーパールーパー", PetSpecies.speciesDisplayName(EntityType.AXOLOTL));
        assertEquals("熱帯魚", PetSpecies.speciesDisplayName(EntityType.TROPICAL_FISH));
        assertEquals(Material.WOLF_SPAWN_EGG, PetSpecies.speciesIconMaterial(EntityType.WOLF));
        assertEquals(Material.ALLAY_SPAWN_EGG, PetSpecies.speciesIconMaterial(EntityType.ALLAY));
        assertEquals(Material.TROPICAL_FISH_BUCKET, PetSpecies.speciesIconMaterial(EntityType.TROPICAL_FISH));
        assertEquals("コンブ / シーピクルス", PetSpecies.treatHint(EntityType.TROPICAL_FISH));
        assertTrue(PetSpecies.isTreatMaterial(EntityType.ALLAY, Material.AMETHYST_SHARD));
        assertTrue(PetSpecies.isTreatMaterial(EntityType.AXOLOTL, Material.TROPICAL_FISH));
        assertTrue(PetSpecies.isTreatMaterial(EntityType.AXOLOTL, Material.TROPICAL_FISH_BUCKET));
        assertTrue(PetSpecies.isTreatMaterial(EntityType.TROPICAL_FISH, Material.KELP));
        assertTrue(PetSpecies.isTreatMaterial(EntityType.TROPICAL_FISH, Material.DRIED_KELP));
        assertTrue(PetSpecies.isTreatMaterial(EntityType.TROPICAL_FISH, Material.SEA_PICKLE));
        assertTrue(PetSpecies.isTreatMaterial(EntityType.TROPICAL_FISH, Material.SEAGRASS));
        assertFalse(PetSpecies.isTreatMaterial(EntityType.TROPICAL_FISH, Material.NAME_TAG));
        assertTrue(PetSpecies.isContractTameMaterial(EntityType.TROPICAL_FISH, Material.SEA_PICKLE));
        assertTrue(PetSpecies.isContractTameMaterial(EntityType.TROPICAL_FISH, Material.KELP));
        assertTrue(PetSpecies.isContractTameMaterial(EntityType.TROPICAL_FISH, Material.DRIED_KELP));
        assertTrue(PetSpecies.isContractTameMaterial(EntityType.TROPICAL_FISH, Material.SEAGRASS));
        assertTrue(PetSpecies.isContractTameMaterial(EntityType.TROPICAL_FISH, Material.NAME_TAG));
        assertFalse(PetSpecies.isTreatMaterial(EntityType.ALLAY, Material.BONE));
        assertFalse(PetSpecies.treatHint(EntityType.FOX).isBlank());

        UUID owner = UUID.randomUUID();
        UUID stranger = UUID.randomUUID();
        assertTrue(PetOwnership.isContractOwner(owner, owner));
        assertFalse(PetOwnership.isContractOwner(owner, stranger));
        assertFalse(PetOwnership.isContractOwner(null, owner));
    }
}
