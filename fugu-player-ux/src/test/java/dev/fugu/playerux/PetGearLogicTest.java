package dev.fugu.playerux;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

class PetGearLogicTest {
    private final PetGearSettings defaults = PetGearSettings.defaults();

    @Test
    void vanillaArmorUsesPointsToughnessAndProtection() {
        assertEquals(2, PetArmorMath.vanilla(Material.IRON_HELMET).points());
        assertEquals(6, PetArmorMath.vanilla(Material.IRON_CHESTPLATE).points());
        assertEquals(5, PetArmorMath.vanilla(Material.IRON_LEGGINGS).points());
        assertEquals(2, PetArmorMath.vanilla(Material.IRON_BOOTS).points());
        assertEquals(0, PetArmorMath.vanilla(Material.IRON_CHESTPLATE).toughness());
        assertEquals(15, armorPoints("IRON_HELMET", "IRON_CHESTPLATE", "IRON_LEGGINGS", "IRON_BOOTS"));
        assertEquals(0, toughness("IRON_HELMET", "IRON_CHESTPLATE", "IRON_LEGGINGS", "IRON_BOOTS"));
        assertEquals(4.48, PetArmorMath.afterArmor(8, 15, 0), 1.0e-9);

        assertEquals(13, armorPoints("IRON_HELMET", "IRON_CHESTPLATE", "IRON_LEGGINGS"));
        assertEquals(5.12, PetArmorMath.afterArmor(8, 13, 0), 1.0e-9);

        assertEquals(3, PetArmorMath.vanilla(Material.NETHERITE_HELMET).points());
        assertEquals(8, PetArmorMath.vanilla(Material.NETHERITE_CHESTPLATE).points());
        assertEquals(6, PetArmorMath.vanilla(Material.NETHERITE_LEGGINGS).points());
        assertEquals(3, PetArmorMath.vanilla(Material.NETHERITE_BOOTS).points());
        assertEquals(3, PetArmorMath.vanilla(Material.NETHERITE_CHESTPLATE).toughness());
        assertEquals(20, armorPoints("NETHERITE_HELMET", "NETHERITE_CHESTPLATE", "NETHERITE_LEGGINGS", "NETHERITE_BOOTS"));
        assertEquals(12, toughness("NETHERITE_HELMET", "NETHERITE_CHESTPLATE", "NETHERITE_LEGGINGS", "NETHERITE_BOOTS"));
        double netherite = PetArmorMath.afterArmor(8, 20, 12);
        assertEquals(2.112, netherite, 1.0e-9);
        assertEquals(16, PetGearCombat.epf(EntityDamageEvent.DamageCause.ENTITY_ATTACK, 16, 0, 0, 0, 0, false, false));
        assertEquals(0.76032, PetArmorMath.afterMagic(netherite, 16), 1.0e-9);

        assertEquals(17, armorPoints("NETHERITE_HELMET", "NETHERITE_CHESTPLATE", "NETHERITE_LEGGINGS"));
        assertEquals(9, toughness("NETHERITE_HELMET", "NETHERITE_CHESTPLATE", "NETHERITE_LEGGINGS"));
        double petNetherite = PetArmorMath.afterArmor(8, 17, 9);
        assertEquals(12, 4 + 4 + 4);
        assertTrue(PetArmorMath.afterMagic(petNetherite, 12) < 8 * 0.73);

        assertEquals(8, PetArmorMath.vanilla(Material.DIAMOND_CHESTPLATE).points());
        assertEquals(2, PetArmorMath.vanilla(Material.DIAMOND_CHESTPLATE).toughness());
        assertEquals(8.4, PetArmorMath.afterArmor(10, 8, 2), 1.0e-9);
        assertEquals(8.064, PetArmorMath.afterMagic(8.4, 1), 1.0e-9);
        assertTrue(Math.abs(8.4 - 9.0) > 0.2);

        assertEquals(2, PetArmorMath.vanilla(Material.COPPER_HELMET).points());
        assertEquals(4, PetArmorMath.vanilla(Material.COPPER_CHESTPLATE).points());
        assertEquals(3, PetArmorMath.vanilla(Material.COPPER_LEGGINGS).points());
        assertEquals(1, PetArmorMath.vanilla(Material.COPPER_BOOTS).points());
        assertEquals(0, PetArmorMath.vanilla(Material.COPPER_HELMET).toughness());
        assertEquals(10, armorPoints("COPPER_HELMET", "COPPER_CHESTPLATE", "COPPER_LEGGINGS", "COPPER_BOOTS"));
        assertEquals(7.872, PetArmorMath.afterArmor(8, 2, 0), 1.0e-9);
        assertTrue(PetArmorMath.afterArmor(8, 2, 0) < 8);

        assertEquals(2, PetArmorMath.vanilla(Material.TURTLE_HELMET).points());
        assertEquals(0, PetArmorMath.vanilla(Material.TURTLE_HELMET).toughness());
        assertEquals(7.872, PetArmorMath.afterArmor(8, 2, 0), 1.0e-9);
        assertEquals(0, PetArmorMath.vanilla(Material.IRON_SWORD).points());
        assertEquals(2, PetArmorMath.vanilla(Material.IRON_BOOTS).points());

        assertEquals(2.0, PetArmorMath.afterMagic(10, 100), 1.0e-9);
        assertEquals(20, PetGearCombat.epf(EntityDamageEvent.DamageCause.ENTITY_ATTACK, 30, 0, 0, 0, 0, false, false));
        assertFalse(PetGearCombat.armorPointsApply(EntityDamageEvent.DamageCause.FIRE, false));
        assertFalse(PetGearCombat.armorPointsApply(EntityDamageEvent.DamageCause.FALL, false));
        assertFalse(PetGearCombat.armorPointsApply(EntityDamageEvent.DamageCause.SUFFOCATION, false));
        assertTrue(PetGearCombat.armorPointsApply(EntityDamageEvent.DamageCause.FREEZE, true));
        assertFalse(PetGearCombat.armorPointsApply(EntityDamageEvent.DamageCause.FREEZE, false));
        assertEquals(8, PetGearCombat.epf(EntityDamageEvent.DamageCause.FIRE, 0, 4, 0, 0, 0, false, false));
        assertEquals(6.8, PetGearCombat.mitigate(10, EntityDamageEvent.DamageCause.FIRE, 20, 0, 8, false), 1.0e-9);
        assertEquals(2, PetGearCombat.epf(EntityDamageEvent.DamageCause.PROJECTILE, 0, 0, 0, 1, 0, false, false));
        assertEquals(8, PetGearCombat.epf(EntityDamageEvent.DamageCause.ENTITY_EXPLOSION, 0, 0, 4, 0, 0, false, false));
        assertEquals(12, PetGearCombat.epf(EntityDamageEvent.DamageCause.FALL, 0, 0, 0, 0, 4, false, false));
        assertEquals(5.2, PetGearCombat.mitigate(10, EntityDamageEvent.DamageCause.FALL, 10, 0, 12, false), 1.0e-9);
        assertEquals(1, PetGearCombat.epf(EntityDamageEvent.DamageCause.FALL, 1, 0, 0, 0, 0, false, false));
        assertEquals(0, PetGearCombat.epf(EntityDamageEvent.DamageCause.SONIC_BOOM, 20, 0, 0, 0, 0, false, false));
        assertEquals(0, PetGearCombat.epf(EntityDamageEvent.DamageCause.STARVATION, 20, 0, 0, 0, 0, false, false));
        assertEquals(3, PetGearCombat.epf(EntityDamageEvent.DamageCause.LAVA, 1, 1, 0, 0, 0, false, false));
        assertTrue(PetGearCombat.armorPointsApply(EntityDamageEvent.DamageCause.CONTACT, false));
        assertFalse(PetGearCombat.armorPointsApply(EntityDamageEvent.DamageCause.CONTACT, false, true));
        assertEquals(8, PetGearCombat.epf(EntityDamageEvent.DamageCause.CONTACT, 0, 4, 0, 0, 0, false, false, true));
        assertEquals(
                6.8,
                PetGearCombat.mitigate(10, EntityDamageEvent.DamageCause.CONTACT, 20, 0, 8, false, true),
                1.0e-9);

        assertEquals(0, PetAffixBody.defensePercent("fall=25,attack=8"));
        assertEquals(8, PetAffixBody.attackPercent("fall=25,attack=8"));
        assertEquals(8.4, PetArmorMath.afterArmor(10, 8, 2), 1.0e-9);
    }

    @Test
    void weaponBonusIsTheFullTooltipPlusEnchantAndAffix() {
        assertEquals(4, PetWeaponMath.vanillaTooltip(Material.WOODEN_SWORD));
        assertEquals(6, PetWeaponMath.vanillaTooltip(Material.IRON_SWORD));
        assertEquals(7, PetWeaponMath.vanillaTooltip(Material.DIAMOND_SWORD));
        assertEquals(8, PetWeaponMath.vanillaTooltip(Material.NETHERITE_SWORD));
        assertEquals(5, PetWeaponMath.vanillaTooltip(Material.COPPER_SWORD));
        assertEquals(9, PetWeaponMath.vanillaTooltip(Material.IRON_AXE));
        assertEquals(9, PetWeaponMath.vanillaTooltip(Material.DIAMOND_AXE));
        assertEquals(10, PetWeaponMath.vanillaTooltip(Material.NETHERITE_AXE));
        assertEquals(0, PetWeaponMath.vanillaTooltip(Material.IRON_PICKAXE));

        assertEquals(7, PetWeaponMath.tooltipFromModifiers(6, 0, 1));
        assertEquals(0, PetWeaponMath.tooltipFromModifiers(0, 0, 1));
        assertEquals(6, PetWeaponMath.outgoing(6, 0, 0, 0, false, false, 0, 1));
        assertEquals(3, PetWeaponMath.outgoing(6, 0, 0, 0, false, false, 0, 0.5));
        assertEquals(5, PetWeaponMath.outgoing(PetWeaponMath.vanillaTooltip(Material.COPPER_SWORD), 0, 0, 0, false, false, 0, 1));
        assertEquals(1, PetWeaponMath.enchantBonus(1, 0, 0, false, false));
        assertEquals(1.5, PetWeaponMath.enchantBonus(2, 0, 0, false, false));
        assertEquals(7, PetWeaponMath.outgoing(6, 1, 0, 0, false, false, 0, 1));
        assertEquals(7.56, PetWeaponMath.outgoing(6, 1, 0, 0, false, false, 8, 1), 1.0e-9);
        assertEquals(8.5, PetWeaponMath.outgoing(6, 0, 1, 0, true, false, 0, 1));
        assertEquals(6, PetWeaponMath.outgoing(6, 0, 1, 0, false, false, 0, 1));
        assertEquals(9.5, PetWeaponMath.outgoing(6, 1, 1, 0, true, false, 0, 1));
        assertEquals(8.5, PetWeaponMath.outgoing(6, 0, 0, 1, false, true, 0, 1));
        assertEquals(6, PetWeaponMath.outgoing(6, 0, 0, 1, false, false, 0, 1));
        assertEquals(0, PetWeaponMath.outgoing(0, 1, 0, 0, false, false, 8, 1));
        assertEquals(0, PetWeaponMath.bonus(6, 0));
        assertEquals(0, PetWeaponMath.appliedBonus(6, 1, false));
        assertEquals(6, PetWeaponMath.appliedBonus(6, 1, true));
        assertEquals(11, PetGearCombat.outgoing(5, 6));
        assertEquals(5, PetGearCombat.outgoing(5, 0));

        assertEquals(8, PetAffixBody.attackPercent("attack=8"));
        assertEquals(6, PetAffixBody.attackPercent("attack=6,luck=2"));
        assertEquals(8, PetAffixBody.attackPercent("luck=2,attack=8"));
        assertEquals(0, PetAffixBody.attackPercent("fall=10"));
        assertEquals(0, PetAffixBody.attackPercent(null));
        assertEquals(0, PetAffixBody.attackPercent("attack=nope"));
        assertEquals(2, PetAffixBody.attackPercent("attack=2,attack=9"));
        assertEquals(0, PetAffixBody.defensePercent("fall=25"));
        assertEquals("fugucrafting:affix_body", PetAffixBody.KEY.toString());
        assertEquals("fugucrafting:affix_attack", PetAffixBody.ATTACK_MODIFIER.toString());

        assertTrue(PetGearCombat.undead(EntityType.ZOMBIE));
        assertTrue(PetGearCombat.undead(EntityType.CAMEL_HUSK));
        assertTrue(PetGearCombat.undead(EntityType.ZOMBIE_NAUTILUS));
        assertTrue(PetGearCombat.undead(EntityType.PARCHED));
        assertFalse(PetGearCombat.undead(EntityType.SPIDER));
        assertTrue(PetGearCombat.arthropod(EntityType.SPIDER));
        assertTrue(PetGearCombat.arthropod(EntityType.BEE));
        assertFalse(PetGearCombat.arthropod(EntityType.ZOMBIE));
    }

    @Test
    void slotsAcceptOnlyMatchingArmorAndWeapons() {
        assertTrue(PetGearRules.accepts(PetGearSlot.HEAD, Material.IRON_HELMET));
        assertTrue(PetGearRules.accepts(PetGearSlot.HEAD, Material.TURTLE_HELMET));
        assertTrue(PetGearRules.accepts(PetGearSlot.HEAD, Material.COPPER_HELMET));
        assertFalse(PetGearRules.accepts(PetGearSlot.HEAD, Material.IRON_CHESTPLATE));
        assertFalse(PetGearRules.accepts(PetGearSlot.HEAD, Material.IRON_BOOTS));
        assertFalse(PetGearRules.acceptsName(PetGearSlot.HEAD, "CARVED_PUMPKIN"));
        assertTrue(PetGearRules.accepts(PetGearSlot.CHEST, Material.DIAMOND_CHESTPLATE));
        assertFalse(PetGearRules.accepts(PetGearSlot.CHEST, Material.ELYTRA));
        assertTrue(PetGearRules.accepts(PetGearSlot.LEGS, Material.LEATHER_LEGGINGS));
        assertFalse(PetGearRules.accepts(PetGearSlot.LEGS, Material.IRON_BOOTS));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.IRON_SWORD));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.STONE_AXE));
        assertTrue(PetGearRules.accepts(PetGearSlot.WEAPON, Material.COPPER_AXE));
        assertFalse(PetGearRules.accepts(PetGearSlot.WEAPON, Material.IRON_PICKAXE));
        assertFalse(PetGearRules.accepts(PetGearSlot.WEAPON, Material.BOW));
        assertFalse(PetGearRules.accepts(PetGearSlot.WEAPON, Material.IRON_HELMET));
        assertEquals(PetGearSlot.HEAD, PetGearRules.slotFor(Material.IRON_HELMET));
        assertEquals(PetGearSlot.WEAPON, PetGearRules.slotFor(Material.NETHERITE_SWORD));
        assertNull(PetGearRules.slotFor(Material.IRON_BOOTS));
        assertNull(PetGearRules.slotFor(Material.AIR));
    }

    @Test
    void horseFamilyExcludedAndOnlyWolfFoxCatGainWeaponBonus() {
        assertTrue(PetSpecies.isHorseFamily(EntityType.HORSE));
        assertTrue(PetSpecies.isHorseFamily(EntityType.DONKEY));
        assertTrue(PetSpecies.isHorseFamily(EntityType.MULE));
        assertTrue(PetSpecies.isHorseFamily(EntityType.LLAMA));
        assertTrue(PetSpecies.isHorseFamily(EntityType.TRADER_LLAMA));
        assertTrue(PetSpecies.isHorseFamily(EntityType.CAMEL));
        assertTrue(PetSpecies.isHorseFamily(EntityType.CAMEL_HUSK));
        assertTrue(PetSpecies.isHorseFamily(EntityType.SKELETON_HORSE));
        assertTrue(PetSpecies.isHorseFamily(EntityType.ZOMBIE_HORSE));
        assertFalse(PetSpecies.isHorseFamily(EntityType.WOLF));
        assertFalse(PetSpecies.isHorseFamily(EntityType.CAT));
        assertFalse(PetSpecies.isHorseFamily(EntityType.FOX));
        assertFalse(PetSpecies.isHorseFamily(EntityType.PARROT));
        assertTrue(PetSpecies.isHorseFamily(EntityType.NAUTILUS));
        assertTrue(PetSpecies.isHorseFamily(EntityType.ZOMBIE_NAUTILUS));

        assertFalse(PetSpecies.canHaveGear(EntityType.HORSE, true));
        assertTrue(PetSpecies.canHaveGear(EntityType.WOLF, true));
        assertTrue(PetSpecies.canHaveGear(EntityType.FOX, false));
        assertTrue(PetSpecies.canHaveGear(EntityType.PARROT, true));
        assertFalse(PetSpecies.canHaveGear(EntityType.NAUTILUS, true));
        assertFalse(PetSpecies.canHaveGear(EntityType.HAPPY_GHAST, false));

        assertTrue(PetSpecies.canHoldWeapon(EntityType.WOLF));
        assertTrue(PetSpecies.canHoldWeapon(EntityType.FOX));
        assertTrue(PetSpecies.canHoldWeapon(EntityType.CAT));
        assertTrue(PetSpecies.canHoldWeapon(EntityType.AXOLOTL));
        assertFalse(PetSpecies.canHoldWeapon(EntityType.PARROT));
        assertFalse(PetSpecies.canHoldWeapon(EntityType.ALLAY));
        assertTrue(PetSpecies.weaponBonusApplies(EntityType.WOLF));
        assertTrue(PetSpecies.weaponBonusApplies(EntityType.FOX));
        assertTrue(PetSpecies.weaponBonusApplies(EntityType.CAT));
        assertTrue(PetSpecies.weaponBonusApplies(EntityType.AXOLOTL));
        assertFalse(PetSpecies.weaponBonusApplies(EntityType.PARROT));
        assertFalse(PetSpecies.weaponBonusApplies(EntityType.ALLAY));
        assertTrue(PetSpecies.showsWeaponInMouth(EntityType.FOX));
        assertFalse(PetSpecies.showsWeaponInMouth(EntityType.WOLF));
        assertFalse(PetSpecies.showsWeaponInMouth(EntityType.CAT));
    }

    @Test
    void ownerMustMatchAndFoxTrustCounts() {
        UUID owner = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertTrue(PetOwnership.isTamedOwner(true, owner, owner));
        assertFalse(PetOwnership.isTamedOwner(true, owner, other));
        assertFalse(PetOwnership.isTamedOwner(false, owner, owner));
        assertFalse(PetOwnership.isTamedOwner(true, null, owner));
        assertFalse(PetOwnership.isTamedOwner(true, owner, null));
        assertTrue(PetOwnership.isFoxOwner(owner, null, owner));
        assertTrue(PetOwnership.isFoxOwner(null, owner, owner));
        assertFalse(PetOwnership.isFoxOwner(other, null, owner));
        assertFalse(PetOwnership.isFoxOwner(null, null, owner));
        assertFalse(PetOwnership.isFoxOwner(owner, other, null));
    }

    @Test
    void damageCausesSkipVoidAndWeaponsAreMeleeOnly() {
        assertTrue(PetGearCombat.armorApplies(EntityDamageEvent.DamageCause.ENTITY_ATTACK));
        assertTrue(PetGearCombat.armorApplies(EntityDamageEvent.DamageCause.SUFFOCATION));
        assertFalse(PetGearCombat.armorApplies(EntityDamageEvent.DamageCause.VOID));
        assertFalse(PetGearCombat.armorApplies(EntityDamageEvent.DamageCause.KILL));
        assertFalse(PetGearCombat.armorApplies(EntityDamageEvent.DamageCause.SUICIDE));
        assertTrue(PetGearCombat.weaponApplies(EntityDamageEvent.DamageCause.ENTITY_ATTACK));
        assertFalse(PetGearCombat.weaponApplies(EntityDamageEvent.DamageCause.THORNS));
        assertFalse(PetGearCombat.weaponApplies(EntityDamageEvent.DamageCause.PROJECTILE));
    }

    @Test
    void topInventoryClicksAreNeverLeftToVanilla() {
        assertEquals(27, PetGearMenu.SIZE);
        for (ClickType click : ClickType.values()) {
            for (int slot = 0; slot < PetGearMenu.SIZE; slot++) {
                assertNotEquals(
                        PetGearClicks.Decision.VANILLA,
                        PetGearClicks.decide(click, slot, PetGearMenu.SIZE),
                        click + " slot " + slot);
            }
        }
        assertEquals(
                PetGearClicks.Decision.GEAR_CURSOR,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.HEAD, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.GEAR_CURSOR,
                PetGearClicks.decide(ClickType.RIGHT, PetGearMenu.WEAPON, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.SHIFT_OUT,
                PetGearClicks.decide(ClickType.SHIFT_LEFT, PetGearMenu.CHEST, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.SHIFT_INTO,
                PetGearClicks.decide(ClickType.SHIFT_RIGHT, PetGearMenu.SIZE, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.HOTBAR,
                PetGearClicks.decide(ClickType.NUMBER_KEY, PetGearMenu.LEGS, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.VANILLA,
                PetGearClicks.decide(ClickType.NUMBER_KEY, PetGearMenu.SIZE + 1, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.DROP_SLOT,
                PetGearClicks.decide(ClickType.DROP, PetGearMenu.HEAD, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CANCEL,
                PetGearClicks.decide(ClickType.DROP, PetGearMenu.CARRY, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CARRY,
                PetGearClicks.decide(ClickType.RIGHT, PetGearMenu.CARRY, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.BACK_HUB,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.BACK_HUB, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.BEHAVIOR,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.BEHAVIOR, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.SIT,
                PetGearClicks.decide(ClickType.RIGHT, PetGearMenu.SIT, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.BACKPACK,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.BACKPACK, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.TREAT,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.TREAT, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CLOSE,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.CLOSE, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CANCEL,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.SUMMARY, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CANCEL,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.SKILL_INFO, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CANCEL,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.PET_INFO, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CANCEL,
                PetGearClicks.decide(ClickType.DOUBLE_CLICK, PetGearMenu.SIZE + 4, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CANCEL,
                PetGearClicks.decide(ClickType.MIDDLE, PetGearMenu.HEAD, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.CANCEL,
                PetGearClicks.decide(ClickType.SWAP_OFFHAND, PetGearMenu.WEAPON, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.VANILLA,
                PetGearClicks.decide(ClickType.LEFT, PetGearMenu.SIZE + 2, PetGearMenu.SIZE));
        assertEquals(
                PetGearClicks.Decision.VANILLA,
                PetGearClicks.decide(ClickType.WINDOW_BORDER_LEFT, -1, PetGearMenu.SIZE));
        assertTrue(PetGearClicks.dragHitsTop(Set.of(PetGearMenu.HEAD, 40), PetGearMenu.SIZE));
        assertFalse(PetGearClicks.dragHitsTop(Set.of(PetGearMenu.SIZE, PetGearMenu.SIZE + 1), PetGearMenu.SIZE));
        assertTrue(PetGearMoves.fits(1, 1, new int[] {0, 1}, new boolean[] {false, false}));
        assertFalse(PetGearMoves.fits(1, 1, new int[] {1, 1}, new boolean[] {false, false}));
        assertTrue(PetGearMoves.fits(1, 64, new int[] {63}, new boolean[] {true}));
        assertFalse(PetGearMoves.fits(2, 64, new int[] {63}, new boolean[] {true}));
    }

    @Test
    void configAndCopyStringsMatchThePlan() throws Exception {
        assertEquals("3", PetNumbers.format(3));
        assertEquals("3.5", PetNumbers.format(3.5));
        assertEquals("4.25", PetNumbers.format(4.25));
        assertEquals("27", PetNumbers.format(27));
        assertEquals(PetGearTexts.HELP_1, "ペット: /pet で管理ハブ、飼いペットを Shift+右クリック（素手）で装備画面");
        assertEquals(PetGearTexts.HELP_2, "アレイ(アメジストの欠片)/ウーパー(熱帯魚)は Shift+右クリ契約。下ろしは Shift+F。馬系は非対応。");
        assertEquals("頭にはヘルメットだけ入ります", PetGearTexts.rejectedText(PetGearSlot.HEAD));
        assertEquals("武器には剣・斧・メイス・槍だけ入ります", PetGearTexts.rejectedText(PetGearSlot.WEAPON));
        assertEquals("頭の枠", PetGearTexts.placeholderName(PetGearSlot.HEAD));
        assertEquals("入るもの: 剣・斧・メイス・槍", PetGearTexts.placeholderLore(PetGearSlot.WEAPON).get(0));
        assertEquals("持てるのは狼・狐・猫・ウーパーだけ", PetGearTexts.placeholderLore(PetGearSlot.WEAPON).get(1));
        assertEquals("武器を持てるのは狼・狐・猫・ウーパールーパーだけです", PetGearTexts.WEAPON_SPECIES);
        assertEquals("防具点 6、強靭 0", PetGearTexts.armorPieceLine(6, 0));
        assertEquals("防具点 8、強靭 2", PetGearTexts.armorPieceLine(8, 2));
        assertEquals("ペットの与ダメ +6", PetGearTexts.weaponPieceLine(6));
        assertEquals("ペットの与ダメ +6（相手で増える）", PetGearTexts.weaponPieceLine(6, true));
        PetGearTexts texts = new PetGearTexts(defaults);
        assertEquals("防具: 防具点 13、強靭 0", texts.armorEffectLine(13, 0));
        assertEquals("武器: ペットの与ダメ +6", PetGearTexts.weaponEffectLine(6));
        assertEquals(
                java.util.List.of("防具: なし", "武器: なし"), texts.effectLines(false, 0, 0, false, false, 0));
        assertEquals(
                java.util.List.of("防具: 防具点 13、強靭 0", "武器: このペットは使えない"),
                texts.effectLines(true, 13, 0, true, false, 6));
        assertEquals(" が倒れた。装備 2 個を足元に落とした", PetGearTexts.deathSuffix(2));
        PetGearTexts off = new PetGearTexts(new PetGearSettings(false, 1));
        assertEquals(
                java.util.List.of("防具: オフ", "武器: オフ"), off.effectLines(true, 13, 0, true, true, 6));

        try (InputStream in = PetGearSettings.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            var gear = yaml.getConfigurationSection("pet-gear");
            assertTrue(gear != null);
            assertTrue(gear.getBoolean("enabled"));
            assertEquals(1.0, gear.getDouble("weapon-damage-fraction"));
            assertFalse(gear.contains("max-reduction-percent"));
            assertFalse(gear.contains("armor-reduction-percent"));
            PetGearSettings parsed = PetGearSettings.from(gear);
            assertTrue(parsed.enabled());
            assertEquals(1.0, parsed.weaponDamageFraction());
        }

        YamlConfiguration override = new YamlConfiguration();
        override.set("enabled", false);
        override.set("weapon-damage-fraction", 0.25);
        override.set("max-reduction-percent", 10);
        override.set("armor-reduction-percent.leather.head", 9);
        PetGearSettings custom = PetGearSettings.from(override);
        assertFalse(custom.enabled());
        assertEquals(0.25, custom.weaponDamageFraction());
        assertTrue(PetGearSettings.defaults().enabled());
        assertEquals(1.0, PetGearSettings.defaults().weaponDamageFraction());
        assertTrue(PetGearSettings.from(null).enabled());
    }

    private static double armorPoints(String... names) {
        double sum = 0;
        for (String name : names) {
            sum += PetArmorMath.vanillaNamed(name).points();
        }
        return sum;
    }

    private static double toughness(String... names) {
        double sum = 0;
        for (String name : names) {
            sum += PetArmorMath.vanillaNamed(name).toughness();
        }
        return sum;
    }
}
