package dev.fugu.map.death;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.api.map.DeathLifecycleSpi;
import dev.fugu.map.death.DeathItemSummaryExtractor.ItemView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DeathItemSummaryExtractorTest {

    private static ItemView plain(String material) {
        return new ItemView(material, 1, "", Map.of(), Map.of(), false, false, false);
    }

    private static ItemView view(String material, Map<String, Integer> trueEnchants,
            boolean shulker, boolean bag, boolean gacha) {
        return new ItemView(material, 1, "", trueEnchants, Map.of(), shulker, bag, gacha);
    }

    @Test
    void sanitizeRemovesDecorCodesAndControlChars() {
        assertEquals("abc", DeathItemSummaryExtractor.sanitizeCustomName("§a§labc"));
        assertEquals("abc", DeathItemSummaryExtractor.sanitizeCustomName("&a&labc"));
        assertEquals("ab", DeathItemSummaryExtractor.sanitizeCustomName("a§lb"));
        assertEquals("ab", DeathItemSummaryExtractor.sanitizeCustomName("a&lb"));
        assertEquals("ab", DeathItemSummaryExtractor.sanitizeCustomName("a\u0001\nb"));
        assertEquals("ab", DeathItemSummaryExtractor.sanitizeCustomName("ab§"));
        assertEquals("", DeathItemSummaryExtractor.sanitizeCustomName("§c§l"));
        assertEquals("", DeathItemSummaryExtractor.sanitizeCustomName(null));
        assertEquals("剣", DeathItemSummaryExtractor.sanitizeCustomName("  §e剣  "));
    }

    @Test
    void sanitizeKeepsPlainAmpersandAndStripsAnsiAndFormat() {
        assertEquals("A & B", DeathItemSummaryExtractor.sanitizeCustomName("A & B"));
        assertEquals("Tom & Jerry", DeathItemSummaryExtractor.sanitizeCustomName("Tom & Jerry"));
        assertEquals("Sword", DeathItemSummaryExtractor.sanitizeCustomName(
                "§a&l\u001B[31mSword\u202E\u200B"));
    }

    @Test
    void sanitizeLimitsTo32CodePoints() {
        String long32 = "あ".repeat(40);
        String sanitized = DeathItemSummaryExtractor.sanitizeCustomName(long32);
        assertEquals(32, sanitized.codePointCount(0, sanitized.length()));
        assertEquals("あ".repeat(32), sanitized);
        // サロゲートペア（絵文字）を途中で切断しない。
        String emoji = "😀".repeat(40);
        String cut = DeathItemSummaryExtractor.sanitizeCustomName(emoji);
        assertEquals(32, cut.codePointCount(0, cut.length()));
    }

    @Test
    void priorityExtractsShulkerBagGachaAndHighEnchantsFirstMaxFive() {
        List<ItemView> views = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            views.add(plain("minecraft:stone_" + i));
        }
        views.add(view("minecraft:diamond_sword", Map.of("sharpness", 2048), false, false, false));
        views.add(view("minecraft:shulker_box", Map.of(), true, false, false));
        views.add(view("minecraft:bundle", Map.of(), false, true, false));
        views.add(view("minecraft:netherite_chestplate", Map.of("gacha_prize_fake", 1), false, false, true));
        views.add(view("minecraft:iron_helmet", Map.of("protection", 3), false, false, false));

        List<DeathLifecycleSpi.DeathItemSummary> out = DeathItemSummaryExtractor.extract(views);
        assertEquals(5, out.size());
        assertEquals("minecraft:shulker_box", out.get(0).materialKey());
        assertEquals("minecraft:bundle", out.get(1).materialKey());
        assertEquals("minecraft:netherite_chestplate", out.get(2).materialKey());
        assertEquals("minecraft:diamond_sword", out.get(3).materialKey());
        assertTrue(out.get(0).highValue());
        assertTrue(out.get(1).highValue());
        assertTrue(out.get(2).highValue());
        assertTrue(out.get(3).highValue());
        // プレーンな石は上位5件から漏れる。
        assertFalse(out.stream().anyMatch(s -> s.materialKey().startsWith("minecraft:stone")));
    }

    @Test
    void enchantHighlightsUseJapaneseNamesAndTrueLevelsDescending() {
        ItemView v = view("minecraft:diamond_sword",
                Map.of("mending", 5, "sharpness", 2048, "unknown_enchant_xyz", 7),
                false, false, false);
        List<String> highlights = DeathItemSummaryExtractor.enchantHighlightsOf(v);
        assertEquals(List.of("ダメージ増加 2048", "unknown enchant xyz 7", "修繕 5"), highlights);
        assertTrue(DeathItemSummaryExtractor.isHighValue(v));
    }

    @Test
    void enchantHighlightsMergeVanillaAndTrueTakingMaxLevel() {
        ItemView v = new ItemView("minecraft:diamond_sword", 1, "",
                Map.of("sharpness", 2048, "mending", 5),
                Map.of("sharpness", 5, "unbreaking", 3),
                false, false, false);
        assertEquals(List.of("ダメージ増加 2048", "修繕 5", "耐久力 3"),
                DeathItemSummaryExtractor.enchantHighlightsOf(v));
    }

    @Test
    void highValueThresholds() {
        assertFalse(DeathItemSummaryExtractor.isHighValue(
                view("minecraft:stick", Map.of("sharpness", 49), false, false, false)));
        assertTrue(DeathItemSummaryExtractor.isHighValue(
                view("minecraft:stick", Map.of("sharpness", 50), false, false, false)));
        assertTrue(DeathItemSummaryExtractor.isHighValue(view(
                "minecraft:bow", Map.of("power", 40, "flame", 40, "infinity", 25), false, false, false)));
        assertFalse(DeathItemSummaryExtractor.isHighValue(plain("minecraft:stone")));
    }

    @Test
    void displayNameFallsBackToMaterialKeyAndSanitizesCustomName() {
        ItemView custom = new ItemView("minecraft:diamond_sword", 1, "§c§l伝説の剣§r",
                Map.of(), Map.of(), false, false, false);
        assertEquals("伝説の剣", DeathItemSummaryExtractor.toSummary(custom).displayName());
        assertEquals("minecraft:stone", DeathItemSummaryExtractor.toSummary(plain("minecraft:stone")).displayName());
    }

    @Test
    void jsonRoundTripEscapesQuotesBackslashesAndControls() {
        List<DeathLifecycleSpi.DeathItemSummary> items = List.of(
                new DeathLifecycleSpi.DeathItemSummary("minecraft:diamond_sword",
                        "剣 \"引用\" \\ 改行\nタブ\t", 2, List.of("ダメージ増加 2048"), true),
                new DeathLifecycleSpi.DeathItemSummary("minecraft:stone", "石", 1, List.of(), false));
        String json = DeathItemSummaryExtractor.toJson(items);
        assertEquals(items, DeathItemSummaryExtractor.fromJson(json));
    }

    @Test
    void jsonMalformedDegradesToEmpty() {
        assertEquals(List.of(), DeathItemSummaryExtractor.fromJson(null));
        assertEquals(List.of(), DeathItemSummaryExtractor.fromJson(""));
        assertEquals(List.of(), DeathItemSummaryExtractor.fromJson("[]"));
        assertEquals(List.of(), DeathItemSummaryExtractor.fromJson("{not json"));
        assertEquals(List.of(), DeathItemSummaryExtractor.fromJson("[{\"materialKey\":1}]"));
        assertEquals(List.of(), DeathItemSummaryExtractor.fromJson("[{\"materialKey\":\"minecraft:stone\"}]"));
        assertEquals(List.of(), DeathItemSummaryExtractor.fromJson("[{\"materialKey\":\"minecraft:stone\",\"displayName\":\"石\",\"amount\":1}] garbage"));
        // 未知フィールドは読み飛ばす。
        List<DeathLifecycleSpi.DeathItemSummary> ok = DeathItemSummaryExtractor.fromJson(
                "[{\"materialKey\":\"minecraft:stone\",\"displayName\":\"石\",\"amount\":3,"
                        + "\"enchantHighlights\":[],\"highValue\":false,\"future\":{\"x\":[1,2]}}]");
        assertEquals(1, ok.size());
        assertEquals(3, ok.get(0).amount());
    }
}
