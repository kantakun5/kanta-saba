package dev.fugu.gacha;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * B-279 Lane S1 pure-contract tests: canonical enchant keys (D-4), ticket lore (A-8/D-2), and
 * session material resolution without silent re-roll (D-3). No Bukkit server bootstrap needed.
 */
final class B279S1ContractTest {

    @Test
    void normalizeEnchantKeyCanonicalizesBareAndNamespaced() {
        assertEquals("minecraft:sharpness", GachaPrizePool.normalizeEnchantKey("sharpness"));
        assertEquals("minecraft:sharpness", GachaPrizePool.normalizeEnchantKey("minecraft:sharpness"));
        assertEquals("minecraft:sharpness", GachaPrizePool.normalizeEnchantKey("  Minecraft:SHARPNESS "));
        assertEquals("custom:sharpness", GachaPrizePool.normalizeEnchantKey("custom:sharpness"));
        assertEquals(
                "minecraft:luck_of_the_sea",
                GachaPrizePool.normalizeEnchantKey("minecraft:luck_of_the_sea"));
    }

    @Test
    void normalizeEnchantKeyRejectsBlankAndInvalid() {
        assertNull(GachaPrizePool.normalizeEnchantKey(null));
        assertNull(GachaPrizePool.normalizeEnchantKey(""));
        assertNull(GachaPrizePool.normalizeEnchantKey("   "));
        assertNull(GachaPrizePool.normalizeEnchantKey(":sharpness"));
        assertNull(GachaPrizePool.normalizeEnchantKey("minecraft:"));
        assertNull(GachaPrizePool.normalizeEnchantKey("mine craft:sharpness"));
        assertNull(GachaPrizePool.normalizeEnchantKey("sharp ness"));
    }

    @Test
    void fishingMatchesKeyIsExactAfterNormalization() {
        assertTrue(GachaFishingOdds.matchesKey("minecraft:luck_of_the_sea", "minecraft:luck_of_the_sea"));
        // Legacy bare stored keys match the minecraft enchant only.
        assertTrue(GachaFishingOdds.matchesKey("minecraft:luck_of_the_sea", "luck_of_the_sea"));
        // Cross-namespace tail matches are gone (D-4).
        assertFalse(GachaFishingOdds.matchesKey("minecraft:luck_of_the_sea", "custom:luck_of_the_sea"));
        assertFalse(GachaFishingOdds.matchesKey("minecraft:luck_of_the_sea", "minecraft:sharpness"));
        assertFalse(GachaFishingOdds.matchesKey("minecraft:luck_of_the_sea", null));
        assertFalse(GachaFishingOdds.matchesKey(null, "minecraft:luck_of_the_sea"));
    }

    @Test
    void resolveSessionMaterialNeverFallsBack() {
        // B-279 D-3 (EC90): unresolvable kept reels resolve to null (caller fails safely),
        // never to a silently re-rolled material.
        assertNull(GachaPullService.resolveSessionMaterial(sessionWithMaterial("NOT_A_MATERIAL")));
        assertNull(GachaPullService.resolveSessionMaterial(sessionWithMaterial("AIR")));
        assertNull(GachaPullService.resolveSessionMaterial(sessionWithMaterial(null)));
        assertNull(GachaPullService.resolveSessionMaterial(null));
        assertEquals(
                org.bukkit.Material.COAL,
                GachaPullService.resolveSessionMaterial(sessionWithMaterial("COAL")));
    }

    @Test
    void ticketLoreMatchesRealCraftProcessing() {
        // B-279 A-8 (EC83): 1 ticket -> 9 tickets one rank down (not "9 ranks down").
        List<String> common = GachaTicketItems.loreLines(GachaTicketItems.Rarity.COMMON);
        assertTrue(common.stream().anyMatch(line -> line.contains("1枚→1ランク下×9枚")), common.toString());
        assertTrue(common.stream().noneMatch(line -> line.contains("1枚→9ランク下")), common.toString());
        assertTrue(common.stream().anyMatch(line -> line.contains("同レア9枚→1ランク上")), common.toString());

        // B-279 D-2 (EC85): gokujo lore carries no fixed win percentage.
        List<String> gokujo = GachaTicketItems.loreLines(GachaTicketItems.Rarity.GOKUJO);
        assertTrue(gokujo.stream().noneMatch(line -> line.contains("0.0001")), gokujo.toString());
        assertTrue(
                gokujo.stream().anyMatch(line -> line.contains("サーバー設定に準拠")), gokujo.toString());
        assertTrue(
                gokujo.stream().anyMatch(line -> line.contains("極上1枚→かんたもりもり9枚")),
                gokujo.toString());
    }

    private static GachaSessionStore.Session sessionWithMaterial(String materialName) {
        return new GachaSessionStore.Session(
                UUID.randomUUID(),
                "COMMON",
                3,
                false,
                false,
                materialName,
                "unbreaking",
                "minecraft:unbreaking",
                null,
                1L,
                false,
                false,
                false);
    }
}
