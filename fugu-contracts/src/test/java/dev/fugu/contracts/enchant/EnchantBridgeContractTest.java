package dev.fugu.contracts.enchant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EnchantBridgeContractTest {
    @Test
    void normalizeEnchantKeyHandlesPrefixWhitespaceCaseAndInvalidInputs() {
        assertEquals("lunge", EnchantBridgeContract.normalizeEnchantKey("minecraft:lunge"));
        assertEquals("lunge", EnchantBridgeContract.normalizeEnchantKey("  MINECRAFT:Lunge  "));
        assertEquals("sharpness", EnchantBridgeContract.normalizeEnchantKey("  SHARPNESS "));
        assertEquals("custom:enchant", EnchantBridgeContract.normalizeEnchantKey("custom:enchant"));
        assertNull(EnchantBridgeContract.normalizeEnchantKey(null));
        assertNull(EnchantBridgeContract.normalizeEnchantKey(""));
        assertNull(EnchantBridgeContract.normalizeEnchantKey("   "));
        assertNull(EnchantBridgeContract.normalizeEnchantKey("minecraft:"));
        assertNull(EnchantBridgeContract.normalizeEnchantKey("minecraft:   "));
    }

    @Test
    void trueEnchantPdcKeyAndExtractionRoundTripAndIgnoreLegacyKeys() {
        assertEquals("enchant_true_lunge", EnchantBridgeContract.trueEnchantPdcKey("minecraft:Lunge"));
        assertNull(EnchantBridgeContract.trueEnchantPdcKey(null));
        assertNull(EnchantBridgeContract.trueEnchantPdcKey("minecraft:"));

        assertEquals(
                "lunge", EnchantBridgeContract.extractEnchantKeyFromTruePdc("enchant_true_lunge"));
        assertEquals(
                "sharpness",
                EnchantBridgeContract.extractEnchantKeyFromTruePdc("ENCHANT_TRUE_minecraft:SHARPNESS"));
        assertNull(
                EnchantBridgeContract.extractEnchantKeyFromTruePdc(
                        EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY));
        assertNull(EnchantBridgeContract.extractEnchantKeyFromTruePdc("ENCHANT_TRUE_LEVEL"));
        assertNull(
                EnchantBridgeContract.extractEnchantKeyFromTruePdc(
                        EnchantBridgeContract.LEGACY_TRUE_KEY_KEY));
        assertNull(EnchantBridgeContract.extractEnchantKeyFromTruePdc("ENCHANT_TRUE_KEY"));
        assertNull(EnchantBridgeContract.extractEnchantKeyFromTruePdc("enchant_true_"));
        assertNull(EnchantBridgeContract.extractEnchantKeyFromTruePdc("enchant_true_   "));
        assertNull(EnchantBridgeContract.extractEnchantKeyFromTruePdc("other_key"));
        assertNull(EnchantBridgeContract.extractEnchantKeyFromTruePdc(null));
    }

    @Test
    void protectedPdcKeysCoverFuguProtectedEntriesBagsAndCrafting() {
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "gacha_prize"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("FUGU", "enchant_true_level"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "enchant_true_key"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "bag_instance"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "bag_rarity"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "bag_generation"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "bridge_drop_snapshot"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "enchant_true_sharpness"));

        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fuguenchantbridge", "binding_deaths_left"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fuguenchantbridge", "infinity_uses_used"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("FuguEnchantBridge", "unbreaking_base_max"));

        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugu", "trader_bought"));
        assertTrue(
                EnchantBridgeContract.isProtectedPdcKey(
                        "FUGU", EnchantBridgeContract.TRADER_BOUGHT_KEY));

        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugubags", "any_bag_key"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("FuguBags", "items"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugucrafting", "affix_roll"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("FuguCrafting", "tier"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("fugucombat", "skill_id"));
        assertTrue(EnchantBridgeContract.isProtectedPdcKey("FuguCombat", "dummy_state"));

        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugu", "binding_deaths_left"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugu", "infinity_uses_used"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugu", "unbreaking_base_max"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugu", "stat_lore_sig"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugu", "consumed_enchant_keys"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugu", "random_flag"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fuguenchantbridge", "stat_lore_sig"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fuguenchantbridge", "stat_lore"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("minecraft", "gacha_prize"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey(null, "gacha_prize"));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugu", null));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugubags", "  "));
        assertFalse(EnchantBridgeContract.isProtectedPdcKey("fugucombat", "  "));
    }

    @Test
    void resolveEffectiveEnchantsMergesWithoutDowngradeAndIgnoresInvalid() {
        Map<String, Integer> base = new LinkedHashMap<>();
        base.put("minecraft:sharpness", 512);
        base.put("unbreaking", 255);
        base.put("zero_ignored", 0);
        base.put("neg_ignored", -3);
        base.put("  ", 10);
        base.put("null_val", null);

        Map<String, Integer> perTrue = new LinkedHashMap<>();
        perTrue.put("sharpness", 255);
        perTrue.put("minecraft:unbreaking", 2048);
        perTrue.put("lunge", 1024);
        perTrue.put("bad_zero", 0);

        Map<String, Integer> resolved =
                EnchantBridgeContract.resolveEffectiveEnchants(
                        base, perTrue, "minecraft:efficiency", 1500);

        assertInstanceOf(LinkedHashMap.class, resolved);
        assertEquals(512, resolved.get("sharpness"));
        assertEquals(2048, resolved.get("unbreaking"));
        assertEquals(1024, resolved.get("lunge"));
        assertEquals(1500, resolved.get("efficiency"));
        assertEquals(4, resolved.size());

        Map<String, Integer> legacyNoDowngrade =
                EnchantBridgeContract.resolveEffectiveEnchants(
                        Map.of("lunge", 2048), null, "lunge", 300);
        assertEquals(2048, legacyNoDowngrade.get("lunge"));

        Map<String, Integer> empty =
                EnchantBridgeContract.resolveEffectiveEnchants(null, null, "minecraft:", 5);
        assertTrue(empty.isEmpty());
    }

    @Test
    void resolveLevelUsesMaxAcrossBasePerEnchantAndLegacy() {
        assertEquals(
                2048,
                EnchantBridgeContract.resolveLevel(
                        "minecraft:sharpness", 255, 2048, "sharpness", 500));
        assertEquals(
                900,
                EnchantBridgeContract.resolveLevel(
                        "sharpness", 900, 255, "minecraft:sharpness", 400));
        assertEquals(
                1200,
                EnchantBridgeContract.resolveLevel(
                        "SHARPNESS", 255, 100, "minecraft:sharpness", 1200));
        assertEquals(
                255,
                EnchantBridgeContract.resolveLevel(
                        "sharpness", 255, null, "unbreaking", 1200));
        assertEquals(0, EnchantBridgeContract.resolveLevel("sharpness", -5, 0, "sharpness", -1));
        assertEquals(0, EnchantBridgeContract.resolveLevel("minecraft:", 10, 20, "lunge", 30));
    }

    @Test
    void hasCurseChecksNormalizedCurseKeysAndPositiveLevels() {
        Map<String, Integer> enchants =
                Map.of(
                        EnchantBridgeContract.BINDING_CURSE_KEY, 1,
                        EnchantBridgeContract.VANISHING_CURSE_KEY, 0);
        assertTrue(
                EnchantBridgeContract.hasCurse(enchants, "minecraft:binding_curse"));
        assertTrue(EnchantBridgeContract.hasCurse(enchants, "BINDING_CURSE"));
        assertFalse(
                EnchantBridgeContract.hasCurse(enchants, EnchantBridgeContract.VANISHING_CURSE_KEY));
        assertFalse(EnchantBridgeContract.hasCurse(null, "binding_curse"));
        assertFalse(EnchantBridgeContract.hasCurse(enchants, null));
        assertFalse(EnchantBridgeContract.hasCurse(enchants, "minecraft:"));
    }

    @Test
    void isCurseKeyChecksNormalizedBindingAndVanishingCurses() {
        assertTrue(EnchantBridgeContract.isCurseKey(EnchantBridgeContract.BINDING_CURSE_KEY));
        assertTrue(EnchantBridgeContract.isCurseKey("minecraft:binding_curse"));
        assertTrue(EnchantBridgeContract.isCurseKey("  MINECRAFT:BINDING_CURSE  "));
        assertTrue(EnchantBridgeContract.isCurseKey(EnchantBridgeContract.VANISHING_CURSE_KEY));
        assertTrue(EnchantBridgeContract.isCurseKey("minecraft:vanishing_curse"));
        assertTrue(EnchantBridgeContract.isCurseKey("  VANISHING_CURSE "));

        assertFalse(EnchantBridgeContract.isCurseKey("sharpness"));
        assertFalse(EnchantBridgeContract.isCurseKey("minecraft:sharpness"));
        assertFalse(EnchantBridgeContract.isCurseKey("custom:binding_curse"));
        assertFalse(EnchantBridgeContract.isCurseKey(null));
        assertFalse(EnchantBridgeContract.isCurseKey(""));
        assertFalse(EnchantBridgeContract.isCurseKey("   "));
        assertFalse(EnchantBridgeContract.isCurseKey("minecraft:"));
    }

    @Test
    void nonCurseEnchantsFiltersCursesInvalidKeysAndNonPositiveValues() {
        Map<String, Integer> resolved = new LinkedHashMap<>();
        resolved.put("sharpness", 500);
        resolved.put("minecraft:binding_curse", 1);
        resolved.put("minecraft:unbreaking", 2048);
        resolved.put("  VANISHING_CURSE ", 1);
        resolved.put("vanishing_curse", 2);
        resolved.put("lunge", 0);
        resolved.put("efficiency", -2);
        resolved.put("  ", 5);
        resolved.put("minecraft:", 10);
        resolved.put("null_val", null);
        resolved.put("SHARPNESS", 1024);

        Map<String, Integer> filtered = EnchantBridgeContract.nonCurseEnchants(resolved);
        assertInstanceOf(LinkedHashMap.class, filtered);
        assertEquals(2, filtered.size());
        assertEquals(1024, filtered.get("sharpness"));
        assertEquals(2048, filtered.get("unbreaking"));
        assertEquals("[sharpness, unbreaking]", filtered.keySet().toString());
        assertFalse(filtered.containsKey(EnchantBridgeContract.BINDING_CURSE_KEY));
        assertFalse(filtered.containsKey(EnchantBridgeContract.VANISHING_CURSE_KEY));

        Map<String, Integer> emptyFromNull = EnchantBridgeContract.nonCurseEnchants(null);
        assertInstanceOf(LinkedHashMap.class, emptyFromNull);
        assertTrue(emptyFromNull.isEmpty());

        Map<String, Integer> onlyCurses =
                EnchantBridgeContract.nonCurseEnchants(
                        Map.of(
                                EnchantBridgeContract.BINDING_CURSE_KEY, 1,
                                "minecraft:vanishing_curse", 1));
        assertTrue(onlyCurses.isEmpty());
    }

    @Test
    void loreInsertionAndLegacyHeaderFooterHelpersMatchContract() {
        assertTrue(
                EnchantBridgeContract.isBridgeLoreInsertion(
                        EnchantBridgeContract.LORE_INSERTION_BRIDGE));
        assertFalse(
                EnchantBridgeContract.isBridgeLoreInsertion(
                        EnchantBridgeContract.LORE_INSERTION_AFFIX));

        assertTrue(
                EnchantBridgeContract.isAffixLoreInsertion(
                        EnchantBridgeContract.LORE_INSERTION_AFFIX));
        assertFalse(EnchantBridgeContract.isAffixLoreInsertion(null));

        assertTrue(
                EnchantBridgeContract.isBagLoreInsertion(
                        EnchantBridgeContract.LORE_INSERTION_BAG));
        assertFalse(EnchantBridgeContract.isBagLoreInsertion("other"));

        assertTrue(
                EnchantBridgeContract.isCombatLoreInsertion(
                        EnchantBridgeContract.LORE_INSERTION_COMBAT_SKILL));
        assertTrue(
                EnchantBridgeContract.isCombatLoreInsertion(
                        EnchantBridgeContract.LORE_INSERTION_COMBAT_DUMMY));
        assertFalse(
                EnchantBridgeContract.isCombatLoreInsertion(
                        EnchantBridgeContract.LORE_INSERTION_BRIDGE));
        assertFalse(EnchantBridgeContract.isCombatLoreInsertion("other"));
        assertFalse(EnchantBridgeContract.isCombatLoreInsertion(null));

        assertTrue(EnchantBridgeContract.isLegacyBridgeHeader("✦ 実効 ×3"));
        assertTrue(EnchantBridgeContract.isLegacyBridgeHeader("✦ エンチャント"));
        assertFalse(EnchantBridgeContract.isLegacyBridgeHeader("— 攻撃 —"));
        assertFalse(EnchantBridgeContract.isLegacyBridgeHeader(null));

        assertTrue(
                EnchantBridgeContract.isLegacyBridgeFooter(
                        "  ※ 攻撃・ツールはメイン+オフ合算 / 防御は防具+手合算  "));
        assertFalse(EnchantBridgeContract.isLegacyBridgeFooter("other footer"));
        assertFalse(EnchantBridgeContract.isLegacyBridgeFooter(null));
    }

    @Test
    void formatDisplayNameJaCoversAll43Paper262EnchantmentsAndFallback() {
        Map<String, String> expected =
                Map.ofEntries(
                        Map.entry("protection", "防護"),
                        Map.entry("fire_protection", "火炎耐性"),
                        Map.entry("blast_protection", "爆発耐性"),
                        Map.entry("projectile_protection", "飛び道具耐性"),
                        Map.entry("feather_falling", "落下耐性"),
                        Map.entry("thorns", "棘の鎧"),
                        Map.entry("sharpness", "ダメージ増加"),
                        Map.entry("smite", "アンデッド特効"),
                        Map.entry("bane_of_arthropods", "虫特効"),
                        Map.entry("impaling", "水生特効"),
                        Map.entry("fire_aspect", "火属性"),
                        Map.entry("knockback", "ノックバック"),
                        Map.entry("looting", "ドロップ増加"),
                        Map.entry("sweeping_edge", "範囲ダメージ"),
                        Map.entry("density", "密度"),
                        Map.entry("breach", "防具貫通"),
                        Map.entry("wind_burst", "ウィンドバースト"),
                        Map.entry("lunge", "突進"),
                        Map.entry("power", "パワー"),
                        Map.entry("punch", "パンチ"),
                        Map.entry("flame", "フレイム"),
                        Map.entry("luck_of_the_sea", "宝釣り"),
                        Map.entry("lure", "入れ食い"),
                        Map.entry("efficiency", "効率強化"),
                        Map.entry("fortune", "幸運"),
                        Map.entry("silk_touch", "シルクタッチ"),
                        Map.entry("aqua_affinity", "水中採掘"),
                        Map.entry("depth_strider", "水中歩行"),
                        Map.entry("respiration", "水中呼吸"),
                        Map.entry("frost_walker", "氷渡り"),
                        Map.entry("soul_speed", "ソウルスピード"),
                        Map.entry("swift_sneak", "スニーク速度"),
                        Map.entry("infinity", "無限"),
                        Map.entry("piercing", "貫通"),
                        Map.entry("multishot", "拡散"),
                        Map.entry("quick_charge", "高速装填"),
                        Map.entry("loyalty", "忠誠"),
                        Map.entry("channeling", "召雷"),
                        Map.entry("riptide", "激流"),
                        Map.entry("unbreaking", "耐久力"),
                        Map.entry("mending", "修繕"),
                        Map.entry("binding_curse", "束縛の呪い"),
                        Map.entry("vanishing_curse", "消滅の呪い"));

        assertEquals(43, expected.size());
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            assertEquals(
                    entry.getValue(),
                    EnchantBridgeContract.formatDisplayNameJa(entry.getKey()),
                    entry.getKey());
            assertEquals(
                    entry.getValue(),
                    EnchantBridgeContract.formatDisplayNameJa("minecraft:" + entry.getKey()),
                    "minecraft:" + entry.getKey());
        }

        assertEquals("custom slash", EnchantBridgeContract.formatDisplayNameJa("custom_slash"));
        assertEquals("", EnchantBridgeContract.formatDisplayNameJa(null));
        assertEquals("", EnchantBridgeContract.formatDisplayNameJa("minecraft:"));
    }
}
