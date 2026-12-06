package dev.fugu.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.WeaponPowerMath;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class B158Lane3B3CombatEnchantSafetyTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @Test
    void weaponPowerMathSupportsSpearsGuardsEnchantedBookAndResolvesTrueSharpness2048() {
        for (String spear : List.of(
                "NETHERITE_SPEAR",
                "DIAMOND_SPEAR",
                "IRON_SPEAR",
                "COPPER_SPEAR",
                "GOLDEN_SPEAR",
                "STONE_SPEAR",
                "WOODEN_SPEAR")) {
            assertTrue(WeaponPowerMath.isWeaponMaterial(spear), "expected spear weapon: " + spear);
        }
        assertEquals(10.5, WeaponPowerMath.baseMaterialPower("NETHERITE_SPEAR"), 0.0001);
        assertEquals(9.5, WeaponPowerMath.baseMaterialPower("DIAMOND_SPEAR"), 0.0001);
        assertEquals(8.0, WeaponPowerMath.baseMaterialPower("IRON_SPEAR"), 0.0001);
        assertEquals(7.5, WeaponPowerMath.baseMaterialPower("COPPER_SPEAR"), 0.0001);
        assertEquals(7.0, WeaponPowerMath.baseMaterialPower("GOLDEN_SPEAR"), 0.0001);
        assertEquals(7.0, WeaponPowerMath.baseMaterialPower("STONE_SPEAR"), 0.0001);
        assertEquals(6.0, WeaponPowerMath.baseMaterialPower("WOODEN_SPEAR"), 0.0001);

        FakeItemStack diamondSpear = new FakeItemStack(Material.DIAMOND_SPEAR, 1, false, Map.of());
        FakeItemStack netheriteSpear = new FakeItemStack(Material.NETHERITE_SPEAR, 1, false, Map.of());
        assertTrue(WeaponPowerMath.isWeapon(diamondSpear));
        assertTrue(WeaponPowerMath.isWeapon(netheriteSpear));
        assertTrue(CombatDamageListener.isMeleeWeapon(diamondSpear));
        assertTrue(CombatDamageListener.isMeleeWeapon(netheriteSpear));
        assertFalse(CombatDamageListener.isMeleeWeapon(new FakeItemStack(Material.CROSSBOW, 1, false, Map.of())));
        assertFalse(CombatDamageListener.isMeleeWeapon(new FakeItemStack(Material.BOW, 1, false, Map.of())));
        assertEquals(9.5, WeaponPowerMath.fromItemStack(diamondSpear), 0.0001);
        assertEquals(10.5, WeaponPowerMath.fromItemStack(netheriteSpear), 0.0001);

        // Applied weapon with fugu:enchant_true_sharpness=2048 resolves cleanly.
        Map<NamespacedKey, Object> sharp2048Pdc = new LinkedHashMap<>();
        sharp2048Pdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        FakeItemStack sharpSpear = new FakeItemStack(Material.DIAMOND_SPEAR, 1, false, sharp2048Pdc);
        double sharpPower = WeaponPowerMath.fromItemStack(sharpSpear);
        assertEquals(WeaponPowerMath.compute("DIAMOND_SPEAR", 2048, 0, 0, 0, 0), sharpPower, 0.0001);
        assertTrue(sharpPower > 27.0 && sharpPower <= WeaponPowerMath.MAX_POWER);

        // Legacy single-pair true enchant also resolves cleanly.
        Map<NamespacedKey, Object> legacyPdc = new LinkedHashMap<>();
        legacyPdc.put(NamespacedKey.fromString("fugu:enchant_true_key"), "minecraft:impaling");
        legacyPdc.put(NamespacedKey.fromString("fugu:enchant_true_level"), 20);
        FakeItemStack impalingSpear = new FakeItemStack(Material.IRON_SPEAR, 1, false, legacyPdc);
        assertEquals(
                WeaponPowerMath.compute("IRON_SPEAR", 0, 0, 0, 20, 0),
                WeaponPowerMath.fromItemStack(impalingSpear),
                0.0001);

        // CRITICAL: ENCHANTED_BOOK (and EnchantmentStorageMeta) MUST grant 0 enchant bonus even at Lv2048.
        FakeItemStack book2048 = new FakeItemStack(Material.ENCHANTED_BOOK, 1, true, sharp2048Pdc);
        assertEquals(7.5, WeaponPowerMath.fromItemStack(book2048), 0.0001);

        Map<NamespacedKey, Object> paperBookPdc = new LinkedHashMap<>(sharp2048Pdc);
        FakeItemStack storageMetaItem = new FakeItemStack(Material.BOOK, 1, true, paperBookPdc);
        assertEquals(7.5, WeaponPowerMath.fromItemStack(storageMetaItem), 0.0001);
    }

    @Test
    void combatEnchantGuardDetectsCursesAndProtectedStateAndPreservesForeignState() {
        // Pure applied/stored curse resolution via EnchantBridgeContract.
        Map<String, Integer> appliedCurse =
                CombatEnchantGuard.resolveEffectiveEnchantsFromParts(
                        Map.of("minecraft:binding_curse", 1), Map.of(), null);
        assertTrue(EnchantBridgeContract.hasCurse(appliedCurse, EnchantBridgeContract.BINDING_CURSE_KEY));

        Map<String, Integer> storedCurse =
                CombatEnchantGuard.resolveEffectiveEnchantsFromParts(
                        Map.of(), Map.of("minecraft:vanishing_curse", 2048), null);
        assertTrue(EnchantBridgeContract.hasCurse(storedCurse, EnchantBridgeContract.VANISHING_CURSE_KEY));

        // PDC curses.
        FakeItemStack pdcBound =
                new FakeItemStack(
                        Material.PAPER,
                        1,
                        false,
                        Map.of(NamespacedKey.fromString("fugu:enchant_true_binding_curse"), 1));
        assertTrue(CombatEnchantGuard.hasBindingOrVanishingCurse(pdcBound));
        assertTrue(CombatEnchantGuard.hasProtectedExternalState(pdcBound));

        Map<NamespacedKey, Object> legacyVanish = new LinkedHashMap<>();
        legacyVanish.put(NamespacedKey.fromString("fugu:enchant_true_key"), "vanishing_curse");
        legacyVanish.put(NamespacedKey.fromString("fugu:enchant_true_level"), 5);
        FakeItemStack legacyVanishItem = new FakeItemStack(Material.PAPER, 1, false, legacyVanish);
        assertTrue(CombatEnchantGuard.hasBindingOrVanishingCurse(legacyVanishItem));
        assertTrue(CombatEnchantGuard.hasProtectedExternalState(legacyVanishItem));

        // Protected PDC keys vs non-protected combat/transient keys.
        assertTrue(
                CombatEnchantGuard.hasProtectedExternalState(
                        new FakeItemStack(
                                Material.PAPER,
                                1,
                                false,
                                Map.of(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1))));
        assertTrue(
                CombatEnchantGuard.hasProtectedExternalState(
                        new FakeItemStack(
                                Material.PAPER,
                                1,
                                false,
                                Map.of(NamespacedKey.fromString("fugu:trader_bought"), (byte) 1))));
        assertTrue(
                CombatEnchantGuard.hasProtectedExternalState(
                        new FakeItemStack(
                                Material.PAPER,
                                1,
                                false,
                                Map.of(NamespacedKey.fromString("fugucrafting:affix_body"), "attack=10"))));
        assertTrue(
                CombatEnchantGuard.hasProtectedExternalState(
                        new FakeItemStack(
                                Material.PAPER,
                                1,
                                false,
                                Map.of(NamespacedKey.fromString("fuguenchantbridge:binding_deaths_left"), 3))));
        assertTrue(
                CombatEnchantGuard.hasProtectedExternalState(
                        new FakeItemStack(
                                Material.PAPER,
                                1,
                                false,
                                Map.of(NamespacedKey.fromString("fugu:enchant_true_level"), 2048))));

        Map<NamespacedKey, Object> combatAndTransientOnly = new LinkedHashMap<>();
        combatAndTransientOnly.put(NamespacedKey.fromString("fugucombat:skill_id"), HunterSkills.RAPID);
        combatAndTransientOnly.put(NamespacedKey.fromString("fugucombat:skill_level"), 3);
        combatAndTransientOnly.put(NamespacedKey.fromString("fugu:stat_lore_sig"), "abc123");
        combatAndTransientOnly.put(NamespacedKey.fromString("fuguenchantbridge:stat_lore_sig"), "def456");
        FakeItemStack cleanSkill =
                new FakeItemStack(Material.PAPER, 1, false, combatAndTransientOnly);
        assertFalse(CombatEnchantGuard.hasBindingOrVanishingCurse(cleanSkill));
        assertFalse(CombatEnchantGuard.hasProtectedExternalState(cleanSkill));

        // preserveExternalState copies non-combat PDC, ItemFlags, and foreign lore with bridge before affix at tail.
        Map<NamespacedKey, Object> srcPdc = new LinkedHashMap<>();
        srcPdc.put(NamespacedKey.fromString("fugucombat:skill_level"), 1);
        srcPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        srcPdc.put(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1);
        srcPdc.put(NamespacedKey.fromString("fugucrafting:affix_body"), "attack=15");
        srcPdc.put(NamespacedKey.fromString("fuguenchantbridge:unbreaking_base_max"), 1561);
        srcPdc.put(NamespacedKey.fromString("fugubags:tag"), "kept");
        FakeItemMeta srcMeta = new FakeItemMeta(false, srcPdc);
        srcMeta.flags.add(ItemFlag.HIDE_ENCHANTS);
        srcMeta.flags.add(ItemFlag.HIDE_STORED_ENCHANTS);
        srcMeta.lore =
                List.of(
                        Component.text("旧スキル説明", NamedTextColor.GRAY)
                                .insertion(EnchantBridgeContract.LORE_INSERTION_COMBAT_SKILL),
                        Component.text("固有アフィックス", NamedTextColor.GOLD)
                                .insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX),
                        Component.text("✦ 実効 ×1", NamedTextColor.LIGHT_PURPLE)
                                .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE),
                        Component.text("記念テキスト", NamedTextColor.AQUA));
        FakeItemStack source = new FakeItemStack(Material.PAPER, 1, srcMeta);

        Map<NamespacedKey, Object> dstPdc = new LinkedHashMap<>();
        dstPdc.put(NamespacedKey.fromString("fugucombat:skill_level"), 2);
        FakeItemMeta dstMeta = new FakeItemMeta(false, dstPdc);
        dstMeta.lore =
                List.of(
                        Component.text("新スキル説明 Lv.2", NamedTextColor.WHITE)
                                .insertion(EnchantBridgeContract.LORE_INSERTION_COMBAT_SKILL));
        FakeItemStack target = new FakeItemStack(Material.PAPER, 1, dstMeta);

        CombatEnchantGuard.preserveExternalState(source, target);

        ItemMeta outMeta = target.getItemMeta();
        PersistentDataContainer outPdc = outMeta.getPersistentDataContainer();
        assertEquals(
                2,
                outPdc.get(NamespacedKey.fromString("fugucombat:skill_level"), PersistentDataType.INTEGER));
        assertEquals(
                2048,
                outPdc.get(
                        NamespacedKey.fromString("fugu:enchant_true_sharpness"),
                        PersistentDataType.INTEGER));
        assertEquals(
                (byte) 1,
                outPdc.get(NamespacedKey.fromString("fugu:gacha_prize"), PersistentDataType.BYTE));
        assertEquals(
                "attack=15",
                outPdc.get(NamespacedKey.fromString("fugucrafting:affix_body"), PersistentDataType.STRING));
        assertEquals(
                1561,
                outPdc.get(
                        NamespacedKey.fromString("fuguenchantbridge:unbreaking_base_max"),
                        PersistentDataType.INTEGER));
        assertEquals(
                "kept",
                outPdc.get(NamespacedKey.fromString("fugubags:tag"), PersistentDataType.STRING));
        assertTrue(outMeta.hasItemFlag(ItemFlag.HIDE_ENCHANTS));
        assertTrue(outMeta.hasItemFlag(ItemFlag.HIDE_STORED_ENCHANTS));

        List<String> outLore = outMeta.lore().stream().map(PLAIN::serialize).toList();
        assertFalse(outLore.contains("旧スキル説明"));
        assertEquals(
                List.of("新スキル説明 Lv.2", "記念テキスト", "✦ 実効 ×1", "固有アフィックス"),
                outLore);
    }

    @Test
    void skillItemAndTrainingDummyLoreLinesCarryCombatInsertionMarkers() {
        SkillDefinition def = CombatSkills.byId(HunterSkills.RAPID).orElseThrow();
        SkillItem item =
                new SkillItem(
                        HunterSkills.RAPID,
                        5,
                        Rarity.LEGENDARY,
                        3,
                        Map.of(StatKey.DAMAGE, 9),
                        true);
        List<Component> skillLore = SkillItemFactory.buildSkillLore(item, def);
        assertFalse(skillLore.isEmpty());
        for (Component line : skillLore) {
            assertEquals(EnchantBridgeContract.LORE_INSERTION_COMBAT_SKILL, line.insertion());
            assertTrue(EnchantBridgeContract.isCombatLoreInsertion(line.insertion()));
        }

        List<Component> dummyLore = TrainingDummyService.dummyItemLore();
        assertEquals(3, dummyLore.size());
        for (Component line : dummyLore) {
            assertEquals(EnchantBridgeContract.LORE_INSERTION_COMBAT_DUMMY, line.insertion());
            assertTrue(EnchantBridgeContract.isCombatLoreInsertion(line.insertion()));
        }

        // Plain tagged dummy does not need snapshot; protected PDC or custom lore does.
        FakeItemMeta plainDummyMeta = new FakeItemMeta(false, Map.of());
        plainDummyMeta.lore = dummyLore;
        assertFalse(
                TrainingDummyService.shouldSnapshotDummyItem(
                        new FakeItemStack(Material.ARMOR_STAND, 1, plainDummyMeta)));

        FakeItemMeta customLoreMeta = new FakeItemMeta(false, Map.of());
        List<Component> withCustom = new ArrayList<>(dummyLore);
        withCustom.add(Component.text("✦ 実効 ×1").insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE));
        customLoreMeta.lore = withCustom;
        assertTrue(
                TrainingDummyService.shouldSnapshotDummyItem(
                        new FakeItemStack(Material.ARMOR_STAND, 1, customLoreMeta)));

        FakeItemStack prizedDummy =
                new FakeItemStack(
                        Material.ARMOR_STAND,
                        1,
                        false,
                        Map.of(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1));
        assertTrue(TrainingDummyService.shouldSnapshotDummyItem(prizedDummy));
    }

    @Test
    void lifeRuneSilkTouchRespectsOffhandAndPdcIgnoresBookAndSplitsStacks() {
        Map<NamespacedKey, Object> silkPdc = Map.of(NamespacedKey.fromString("fugu:enchant_true_silk_touch"), 1);
        FakeItemStack mainPick = new FakeItemStack(Material.DIAMOND_PICKAXE, 1, false, silkPdc);
        FakeItemStack offPick = new FakeItemStack(Material.IRON_PICKAXE, 1, false, silkPdc);
        FakeItemStack plainPick = new FakeItemStack(Material.DIAMOND_PICKAXE, 1, false, Map.of());
        FakeItemStack silkBook = new FakeItemStack(Material.ENCHANTED_BOOK, 1, true, silkPdc);

        assertTrue(LifeRuneListener.hasSilkTouch(mainPick, null));
        assertTrue(LifeRuneListener.hasSilkTouch(plainPick, offPick));
        assertFalse(LifeRuneListener.hasSilkTouch(plainPick, silkBook));
        assertFalse(LifeRuneListener.hasSilkTouch(silkBook, plainPick));

        assertEquals(List.of(1, 1, 1), LifeRuneListener.splitStackAmounts(3, 1));
        assertEquals(List.of(64, 64, 2), LifeRuneListener.splitStackAmounts(130, 64));
        assertEquals(List.of(), LifeRuneListener.splitStackAmounts(0, 1));
    }

    @Test
    void skillForgeDismantleAndMigrateSkipCursedAndProtectedPhysicalSkillItems(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        SkillForgeService forge = new SkillForgeService(null, store, factory, statsService, null);

        Map<NamespacedKey, Object> cursedPdc = new LinkedHashMap<>();
        cursedPdc.put(NamespacedKey.fromString("fugucombat:skill_id"), HunterSkills.RAPID);
        cursedPdc.put(NamespacedKey.fromString("fugucombat:skill_level"), 2);
        cursedPdc.put(NamespacedKey.fromString("fugucombat:rarity"), "rare");
        cursedPdc.put(NamespacedKey.fromString("fugu:enchant_true_vanishing_curse"), 1);
        ItemStack cursedSkill = new FakeItemStack(Material.PAPER, 1, false, cursedPdc);

        Map<NamespacedKey, Object> protectedPdc = new LinkedHashMap<>();
        protectedPdc.put(NamespacedKey.fromString("fugucombat:skill_id"), HunterSkills.TRAP);
        protectedPdc.put(NamespacedKey.fromString("fugucombat:skill_level"), 1);
        protectedPdc.put(NamespacedKey.fromString("fugucombat:rarity"), "common");
        protectedPdc.put(NamespacedKey.fromString("fugu:gacha_prize"), (byte) 1);
        ItemStack prizedSkill = new FakeItemStack(Material.PAPER, 1, false, protectedPdc);

        Map<NamespacedKey, Object> plainPdc = new LinkedHashMap<>();
        plainPdc.put(NamespacedKey.fromString("fugucombat:skill_id"), HunterSkills.NET);
        plainPdc.put(NamespacedKey.fromString("fugucombat:skill_level"), 1);
        plainPdc.put(NamespacedKey.fromString("fugucombat:rarity"), "common");
        plainPdc.put(NamespacedKey.fromString("fugu:stat_lore_sig"), "sig1");
        ItemStack plainSkill = new FakeItemStack(Material.PAPER, 1, false, plainPdc);

        ItemStack[] slots = new ItemStack[36];
        slots[0] = cursedSkill;
        slots[1] = prizedSkill;
        slots[2] = plainSkill;
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);

        SkillForgeService.Result cursedDismantle = forge.dismantle(player, 0);
        assertFalse(cursedDismantle.ok());
        assertEquals("エンチャント・呪い・保護効果付きアイテムは分解できません", cursedDismantle.message());
        assertTrue(slots[0] == cursedSkill);

        SkillForgeService.Result prizedDismantle = forge.dismantle(player, 1);
        assertFalse(prizedDismantle.ok());
        assertEquals("エンチャント・呪い・保護効果付きアイテムは分解できません", prizedDismantle.message());
        assertTrue(slots[1] == prizedSkill);

        int migrated = statsService.migratePaperSkills(player);
        assertEquals(1, migrated);
        assertTrue(slots[0] == cursedSkill);
        assertTrue(slots[1] == prizedSkill);
        assertNull(slots[2]);
        assertEquals(1, store.getOrCreate(player).storage().size());
        assertEquals(HunterSkills.NET, store.getOrCreate(player).storage().get(0).item().skillId());
    }

    @Test
    void mailboxRewardsPayloadPreservesCountAboveOne() {
        assertEquals(
                "{\"id\":\"fugu:skill_item\",\"count\":3,\"item_b64\":\"AQID\"}",
                MailboxRewards.buildItemRewardPayload(3, "AQID"));
        assertEquals(
                "{\"id\":\"fugu:skill_item\",\"count\":1,\"item_b64\":\"AQID\"}",
                MailboxRewards.buildItemRewardPayload(0, "AQID"));
    }

    @Test
    void preserveExternalStateStripsLegacyUnmarkedSkillLoreWithoutDuplication() {
        SkillDefinition def = CombatSkills.byId(HunterSkills.RAPID).orElseThrow();
        SkillItem sourceSkill =
                new SkillItem(
                        HunterSkills.RAPID,
                        1,
                        Rarity.RARE,
                        2,
                        Map.of(StatKey.DAMAGE, 5),
                        false);
        SkillItem upgradedSkill =
                new SkillItem(
                        HunterSkills.RAPID,
                        2,
                        Rarity.RARE,
                        2,
                        Map.of(StatKey.DAMAGE, 5),
                        false);

        List<Component> legacyUnmarkedLore = new ArrayList<>();
        for (Component line : SkillItemFactory.buildSkillLore(sourceSkill, def)) {
            legacyUnmarkedLore.add(Component.text(PLAIN.serialize(line), NamedTextColor.GRAY));
        }
        legacyUnmarkedLore.add(Component.text("記念テキスト", NamedTextColor.AQUA));
        legacyUnmarkedLore.add(
                Component.text("固有アフィックス", NamedTextColor.GOLD)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_AFFIX));
        legacyUnmarkedLore.add(
                Component.text("✦ 実効 ×1", NamedTextColor.LIGHT_PURPLE)
                        .insertion(EnchantBridgeContract.LORE_INSERTION_BRIDGE));

        FakeItemMeta srcMeta = new FakeItemMeta(false, Map.of());
        srcMeta.lore = legacyUnmarkedLore;
        FakeItemStack source = new FakeItemStack(Material.PAPER, 1, srcMeta);

        List<Component> upgradedLore = SkillItemFactory.buildSkillLore(upgradedSkill, def);
        FakeItemMeta dstMeta = new FakeItemMeta(false, Map.of());
        dstMeta.lore = new ArrayList<>(upgradedLore);
        FakeItemStack target = new FakeItemStack(Material.PAPER, 1, dstMeta);

        CombatEnchantGuard.preserveExternalState(
                source, target, SkillItemFactory.legacySkillLorePlainLines(sourceSkill));

        List<String> expectedLore = new ArrayList<>();
        for (Component line : upgradedLore) {
            expectedLore.add(PLAIN.serialize(line));
        }
        expectedLore.add("記念テキスト");
        expectedLore.add("✦ 実効 ×1");
        expectedLore.add("固有アフィックス");

        List<String> actualLore = target.getItemMeta().lore().stream().map(PLAIN::serialize).toList();
        assertEquals(expectedLore, actualLore);
        long hintCount =
                actualLore.stream()
                        .filter("右クリックで発動（/combat で仮想ストレージ取込可）"::equals)
                        .count();
        assertEquals(1L, hintCount);
    }

    @Test
    void weaponPowerMathDoesNotOverflowAtIntegerMaxValue() {
        double bowMax = WeaponPowerMath.compute("BOW", 0, Integer.MAX_VALUE, 0, 0, 0);
        assertTrue(Double.isFinite(bowMax));
        assertFalse(Double.isNaN(bowMax));
        assertTrue(bowMax >= WeaponPowerMath.MIN_POWER && bowMax <= WeaponPowerMath.MAX_POWER);
        assertEquals(WeaponPowerMath.MAX_POWER, bowMax, 0.0001);

        double allMax =
                WeaponPowerMath.compute(
                        "NETHERITE_SPEAR",
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE,
                        Integer.MAX_VALUE);
        assertTrue(Double.isFinite(allMax));
        assertFalse(Double.isNaN(allMax));
        assertEquals(WeaponPowerMath.MAX_POWER, allMax, 0.0001);
    }

    @Test
    void skillForgeDismantleHandlesNullPassivesSafely(@TempDir Path tempDir) {
        PlayerCombatStore store = new PlayerCombatStore(tempDir.toFile(), Logger.getAnonymousLogger());
        SkillItemFactory factory = new SkillItemFactory(null);
        CombatStatsService statsService = new CombatStatsService(store, factory);
        SkillForgeService forge = new SkillForgeService(null, store, factory, statsService, null);

        Map<NamespacedKey, Object> plainPdc = new LinkedHashMap<>();
        plainPdc.put(NamespacedKey.fromString("fugucombat:skill_id"), HunterSkills.NET);
        plainPdc.put(NamespacedKey.fromString("fugucombat:skill_level"), 1);
        plainPdc.put(NamespacedKey.fromString("fugucombat:rarity"), "common");
        ItemStack plainSkill = new FakeItemStack(Material.PAPER, 1, false, plainPdc);

        ItemStack[] slots = new ItemStack[36];
        slots[0] = plainSkill;
        Player player = fakePlayerWithInventory(UUID.randomUUID(), slots);

        SkillForgeService.Result dismantle = forge.dismantle(player, 0);
        assertTrue(dismantle.ok());
        assertNull(slots[0]);
        assertTrue(store.getOrCreate(player).proofs() > 0);
    }

    @Test
    void trainingDummyOnPlaceFailsClosedWhenSnapshotSerializationFails() {
        TrainingDummyService service = new TrainingDummyService(null);
        Map<NamespacedKey, Object> dummyPdc = new LinkedHashMap<>();
        dummyPdc.put(NamespacedKey.fromString("fugucombat:training_dummy_item"), (byte) 1);
        dummyPdc.put(NamespacedKey.fromString("fugu:enchant_true_sharpness"), 2048);
        FakeItemStack dummyStack = new FakeItemStack(Material.ARMOR_STAND, 2, false, dummyPdc);

        List<String> messages = new ArrayList<>();
        UUID playerId = UUID.randomUUID();
        Player player =
                (Player)
                        Proxy.newProxyInstance(
                                Player.class.getClassLoader(),
                                new Class<?>[] {Player.class},
                                (proxy, method, args) -> {
                                    if ("getUniqueId".equals(method.getName())) {
                                        return playerId;
                                    }
                                    if ("sendMessage".equals(method.getName())
                                            && args != null
                                            && args.length == 1
                                            && args[0] instanceof String msg) {
                                        messages.add(msg);
                                        return null;
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        Block clickedBlock =
                (Block)
                        Proxy.newProxyInstance(
                                Block.class.getClassLoader(),
                                new Class<?>[] {Block.class},
                                (proxy, method, args) -> {
                                    if ("getRelative".equals(method.getName())) {
                                        throw new AssertionError("must not spawn dummy when snapshot fails");
                                    }
                                    return defaultReturn(method.getReturnType());
                                });
        PlayerInteractEvent event =
                new PlayerInteractEvent(
                        player,
                        Action.RIGHT_CLICK_BLOCK,
                        dummyStack,
                        clickedBlock,
                        BlockFace.UP,
                        EquipmentSlot.HAND);

        service.onPlace(event);

        assertTrue(event.isCancelled());
        assertEquals(2, dummyStack.getAmount());
        assertEquals(
                List.of("§cエンチャント付き訓練かかしの保存に失敗したため設置を中止しました"),
                messages);
    }

    private static Player fakePlayerWithInventory(UUID id, ItemStack[] slots) {
        PlayerInventory inv =
                (PlayerInventory)
                        Proxy.newProxyInstance(
                                PlayerInventory.class.getClassLoader(),
                                new Class<?>[] {PlayerInventory.class},
                                (proxy, method, args) ->
                                        switch (method.getName()) {
                                            case "getSize" -> slots.length;
                                            case "getItem" -> {
                                                int idx = (int) args[0];
                                                yield (idx >= 0 && idx < slots.length) ? slots[idx] : null;
                                            }
                                            case "setItem" -> {
                                                int idx = (int) args[0];
                                                if (idx >= 0 && idx < slots.length) {
                                                    slots[idx] = (ItemStack) args[1];
                                                }
                                                yield null;
                                            }
                                            case "getContents" -> slots;
                                            default -> defaultReturn(method.getReturnType());
                                        });
        return (Player)
                Proxy.newProxyInstance(
                        Player.class.getClassLoader(),
                        new Class<?>[] {Player.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "getUniqueId" -> id;
                                    case "getInventory" -> inv;
                                    case "isOnline" -> false;
                                    case "equals" -> proxy == args[0];
                                    case "hashCode" -> id.hashCode();
                                    default -> defaultReturn(method.getReturnType());
                                });
    }

    private static final class FakeItemStack extends ItemStack {
        private final Material type;
        private int amount;
        private final FakeItemMeta state;
        private ItemMeta proxyMeta;

        FakeItemStack(Material type, int amount, boolean storageMeta, Map<NamespacedKey, Object> pdc) {
            this(type, amount, new FakeItemMeta(storageMeta, pdc));
        }

        FakeItemStack(Material type, int amount, FakeItemMeta state) {
            this.type = type;
            this.amount = amount;
            this.state = state;
            this.proxyMeta = state == null ? null : state.proxy();
        }

        @Override
        public Material getType() {
            return type;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public boolean hasItemMeta() {
            return proxyMeta != null;
        }

        @Override
        public ItemMeta getItemMeta() {
            return proxyMeta;
        }

        @Override
        public boolean setItemMeta(ItemMeta itemMeta) {
            this.proxyMeta = itemMeta;
            return true;
        }

        @Override
        public ItemStack clone() {
            return new FakeItemStack(type, amount, state == null ? null : state.copy());
        }
    }

    private static final class FakeItemMeta {
        private final boolean storageMeta;
        private final Map<NamespacedKey, Object> pdc;
        final Set<ItemFlag> flags = EnumSet.noneOf(ItemFlag.class);
        List<Component> lore = new ArrayList<>();

        FakeItemMeta(boolean storageMeta, Map<NamespacedKey, Object> pdc) {
            this.storageMeta = storageMeta;
            this.pdc = pdc == null ? new LinkedHashMap<>() : new LinkedHashMap<>(pdc);
        }

        FakeItemMeta copy() {
            FakeItemMeta copy = new FakeItemMeta(storageMeta, pdc);
            copy.flags.addAll(flags);
            copy.lore = new ArrayList<>(lore);
            return copy;
        }

        ItemMeta proxy() {
            PersistentDataContainer pdcProxy = fakePdc(pdc);
            Class<?>[] interfaces =
                    storageMeta
                            ? new Class<?>[] {EnchantmentStorageMeta.class}
                            : new Class<?>[] {ItemMeta.class};
            return (ItemMeta)
                    Proxy.newProxyInstance(
                            ItemMeta.class.getClassLoader(),
                            interfaces,
                            (proxy, method, args) ->
                                    switch (method.getName()) {
                                        case "lore" -> {
                                            if (args != null && args.length == 1) {
                                                @SuppressWarnings("unchecked")
                                                List<? extends Component> next =
                                                        (List<? extends Component>) args[0];
                                                lore =
                                                        next == null
                                                                ? new ArrayList<>()
                                                                : new ArrayList<>(next);
                                                yield null;
                                            }
                                            yield List.copyOf(lore);
                                        }
                                        case "hasLore" -> !lore.isEmpty();
                                        case "addItemFlags" -> {
                                            if (args != null && args.length == 1 && args[0] instanceof ItemFlag[] arr) {
                                                for (ItemFlag f : arr) {
                                                    if (f != null) {
                                                        flags.add(f);
                                                    }
                                                }
                                            }
                                            yield null;
                                        }
                                        case "hasItemFlag" ->
                                                args != null
                                                        && args.length == 1
                                                        && args[0] instanceof ItemFlag f
                                                        && flags.contains(f);
                                        case "getItemFlags" -> EnumSet.copyOf(flags);
                                        case "getEnchants", "getStoredEnchants" -> Map.of();
                                        case "hasEnchants", "hasStoredEnchants" -> false;
                                        case "getPersistentDataContainer" -> pdcProxy;
                                        default -> defaultReturn(method.getReturnType());
                                    });
        }
    }

    private static PersistentDataContainer fakePdc(Map<NamespacedKey, Object> store) {
        return (PersistentDataContainer)
                Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[] {PersistentDataContainer.class},
                        (proxy, method, args) -> {
                            String name = method.getName();
                            if ("set".equals(name) && args != null && args.length == 3) {
                                store.put((NamespacedKey) args[0], args[2]);
                                return null;
                            }
                            if ("remove".equals(name) && args != null && args.length == 1) {
                                store.remove((NamespacedKey) args[0]);
                                return null;
                            }
                            if ("has".equals(name) && args != null && args.length >= 1) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return false;
                                }
                                if (args.length >= 2
                                        && args[1] instanceof PersistentDataType<?, ?> type) {
                                    return type.getComplexType().isInstance(val);
                                }
                                return true;
                            }
                            if ("get".equals(name) && args != null && args.length >= 2) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return null;
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getOrDefault".equals(name) && args != null && args.length >= 3) {
                                Object val = store.get((NamespacedKey) args[0]);
                                if (val == null) {
                                    return args[2];
                                }
                                if (args[1] instanceof PersistentDataType<?, ?> type
                                        && !type.getComplexType().isInstance(val)) {
                                    throw new IllegalArgumentException("type mismatch");
                                }
                                return val;
                            }
                            if ("getKeys".equals(name)) {
                                return Set.copyOf(store.keySet());
                            }
                            if ("isEmpty".equals(name)) {
                                return store.isEmpty();
                            }
                            return defaultReturn(method.getReturnType());
                        });
    }

    private static Object defaultReturn(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0;
        }
        if (type == float.class) {
            return 0.0f;
        }
        return null;
    }
}
