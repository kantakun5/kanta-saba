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
    void armorPercentsAddAndCapAt27() {
        assertEquals(3, PetArmorMath.piece(defaults, Material.LEATHER_HELMET, PetGearSlot.HEAD));
        assertEquals(5, PetArmorMath.piece(defaults, Material.GOLDEN_CHESTPLATE, PetGearSlot.CHEST));
        assertEquals(4, PetArmorMath.piece(defaults, Material.CHAINMAIL_LEGGINGS, PetGearSlot.LEGS));
        assertEquals(4, PetArmorMath.piece(defaults, Material.IRON_HELMET, PetGearSlot.HEAD));
        assertEquals(8, PetArmorMath.piece(defaults, Material.IRON_CHESTPLATE, PetGearSlot.CHEST));
        assertEquals(6, PetArmorMath.piece(defaults, Material.IRON_LEGGINGS, PetGearSlot.LEGS));
        assertEquals(5, PetArmorMath.piece(defaults, Material.DIAMOND_HELMET, PetGearSlot.HEAD));
        assertEquals(10, PetArmorMath.piece(defaults, Material.DIAMOND_CHESTPLATE, PetGearSlot.CHEST));
        assertEquals(8, PetArmorMath.piece(defaults, Material.DIAMOND_LEGGINGS, PetGearSlot.LEGS));
        assertEquals(6, PetArmorMath.piece(defaults, Material.NETHERITE_HELMET, PetGearSlot.HEAD));
        assertEquals(12, PetArmorMath.piece(defaults, Material.NETHERITE_CHESTPLATE, PetGearSlot.CHEST));
        assertEquals(9, PetArmorMath.piece(defaults, Material.NETHERITE_LEGGINGS, PetGearSlot.LEGS));

        assertEquals(12, PetArmorMath.total(3, 5, 4, 27));
        assertEquals(18, PetArmorMath.total(4, 8, 6, 27));
        assertEquals(23, PetArmorMath.total(5, 10, 8, 27));
        assertEquals(27, PetArmorMath.total(6, 12, 9, 27));
        assertEquals(
                18,
                PetArmorMath.total(
                        PetArmorMath.piece(defaults, Material.NETHERITE_HELMET, PetGearSlot.HEAD),
                        PetArmorMath.piece(defaults, Material.IRON_CHESTPLATE, PetGearSlot.CHEST),
                        PetArmorMath.piece(defaults, Material.LEATHER_LEGGINGS, PetGearSlot.LEGS),
                        27));
        assertEquals(20, PetArmorMath.total(6, 12, 9, 20));
        assertEquals(0, PetArmorMath.piece(defaults, Material.TURTLE_HELMET, PetGearSlot.HEAD));
        assertEquals(0, PetArmorMath.piece(defaults, Material.COPPER_CHESTPLATE, PetGearSlot.CHEST));
        assertEquals(0, PetArmorMath.piece(defaults, Material.IRON_SWORD, PetGearSlot.WEAPON));
        assertEquals(0, PetArmorMath.pieceNamed(defaults, "IRON_BOOTS", PetGearSlot.LEGS));
        assertEquals(73, PetArmorMath.reducedDamage(100, 27));
        assertEquals(9.6, PetArmorMath.reducedDamage(10, 4), 1.0e-9);
        assertEquals(0, PetArmorMath.reducedDamage(0, 27));
        assertEquals(10, PetArmorMath.reducedDamage(10, 0));
    }

    @Test
    void weaponBonusIsHalfTheTooltipAttack() {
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
        assertEquals(3, PetWeaponMath.bonus(6, 0.5));
        assertEquals(3.5, PetWeaponMath.bonus(PetWeaponMath.vanillaTooltip(Material.DIAMOND_SWORD), 0.5));
        assertEquals(4.5, PetWeaponMath.bonus(PetWeaponMath.vanillaTooltip(Material.DIAMOND_AXE), 0.5));
        assertEquals(5, PetWeaponMath.bonus(10, 0.5));
        assertEquals(0, PetWeaponMath.bonus(0, 0.5));
        assertEquals(0, PetWeaponMath.bonus(6, 0));
        assertEquals(0, PetWeaponMath.appliedBonus(6, 0.5, false));
        assertEquals(3, PetWeaponMath.appliedBonus(6, 0.5, true));
        assertEquals(8, PetGearCombat.outgoing(5, 3));
        assertEquals(5, PetGearCombat.outgoing(5, 0));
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

        assertTrue(PetSpecies.weaponBonusApplies(EntityType.WOLF));
        assertTrue(PetSpecies.weaponBonusApplies(EntityType.FOX));
        assertTrue(PetSpecies.weaponBonusApplies(EntityType.CAT));
        assertFalse(PetSpecies.weaponBonusApplies(EntityType.PARROT));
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
        assertEquals(PetGearTexts.HELP_1, "ペット: 飼いならしたペットを Shift+右クリック（素手）で装備画面");
        assertEquals(PetGearTexts.HELP_2, "抱っこと下ろしは装備画面のボタンから。下ろしは Shift+F。馬系は非対応。");
        assertEquals("頭にはヘルメットだけ入ります", PetGearTexts.rejectedText(PetGearSlot.HEAD));
        assertEquals("武器には剣と斧だけ入ります", PetGearTexts.rejectedText(PetGearSlot.WEAPON));
        assertEquals("頭の枠", PetGearTexts.placeholderName(PetGearSlot.HEAD));
        assertEquals("入るもの: 剣・斧", PetGearTexts.placeholderLore(PetGearSlot.WEAPON).get(0));
        assertEquals("受けるダメージ \u22124%", PetGearTexts.armorPieceLine(4));
        assertEquals("ペットの与ダメ +3.5", PetGearTexts.weaponPieceLine(3.5));
        PetGearTexts texts = new PetGearTexts(defaults);
        assertEquals("防具: 受けるダメージ \u221218%\uFF08上限 27%\uFF09", texts.armorEffectLine(18));
        assertEquals("武器: ペットの与ダメ +3", PetGearTexts.weaponEffectLine(3));
        assertEquals(
                java.util.List.of("防具: なし", "武器: なし"), texts.effectLines(false, 0, false, 0));
        assertEquals(" が倒れた。装備 2 個を足元に落とした", PetGearTexts.deathSuffix(2));

        try (InputStream in = PetGearSettings.class.getClassLoader().getResourceAsStream("config.yml")) {
            assertTrue(in != null);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            var gear = yaml.getConfigurationSection("pet-gear");
            assertTrue(gear != null);
            assertEquals(27, gear.getDouble("max-reduction-percent"));
            assertEquals(0.5, gear.getDouble("weapon-damage-fraction"));
            assertEquals(8, gear.getDouble("armor-reduction-percent.iron.chest"));
            assertEquals(9, gear.getDouble("armor-reduction-percent.netherite.legs"));
            assertEquals(3, gear.getDouble("armor-reduction-percent.leather.head"));
            PetGearSettings parsed = PetGearSettings.from(gear);
            assertEquals(8, parsed.percent("iron", "chest"));
            assertEquals(4, parsed.percent("iron", "head"));
        }

        YamlConfiguration override = new YamlConfiguration();
        override.set("max-reduction-percent", 10);
        override.set("weapon-damage-fraction", 0.25);
        override.set("armor-reduction-percent.leather.head", 9);
        PetGearSettings custom = PetGearSettings.from(override);
        assertEquals(10, custom.maxReductionPercent());
        assertEquals(0.25, custom.weaponDamageFraction());
        assertEquals(9, custom.percent("leather", "head"));
        assertEquals(5, custom.percent("leather", "chest"));
    }
}
