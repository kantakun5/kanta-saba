package dev.fugu.api.trader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pins design §7.1 tables A/B/C: valid equipment identities protect, malformed equipment PDC
 * protects fail-closed, pre-existing protected keys protect on presence, and the {@code
 * fugu_potions:kind} test-fallback spelling stays unprotected.
 */
class EquipmentProtectionPolicyTest {

    @Test
    void ordinaryItemsAreUnprotected() {
        assertFalse(EquipmentProtectionPolicy.isProtected(null));
        assertFalse(EquipmentProtectionPolicy.isProtected(Map.of()));
        assertFalse(EquipmentProtectionPolicy.isProtected(Map.of("fugu:unrelated", "x")));
        assertFalse(EquipmentProtectionPolicy.isMalformedEquipmentPdc(Map.of("fugu:unrelated", "x")));
        assertFalse(EquipmentProtectionPolicy.isEquipmentPdc(Map.of("fugu:unrelated", "x")));
    }

    @Test
    void tableAValidIdentitiesProtectAndAreEquipment() {
        assertProtectedEquipment(Map.of(EquipmentProtectionPolicy.KEY_TRADER_EQUIPMENT, "EQ:fugu-lounge:billiards"));
        assertProtectedEquipment(Map.of(EquipmentProtectionPolicy.KEY_LOUNGE_PLACE_ITEM, "life_game_table"));
        assertProtectedEquipment(Map.of(EquipmentProtectionPolicy.KEY_FISHING_KIT_KIND, "aquarium"));
        assertProtectedEquipment(Map.of(
                EquipmentProtectionPolicy.KEY_BOARD_ITEM_SIZE, "2x2",
                EquipmentProtectionPolicy.KEY_BOARD_ITEM_INSTRUMENT, "FUGU"));
        // Auto-cycle board: empty instrument string is well-formed.
        assertProtectedEquipment(Map.of(
                EquipmentProtectionPolicy.KEY_BOARD_ITEM_SIZE, "1x1",
                EquipmentProtectionPolicy.KEY_BOARD_ITEM_INSTRUMENT, ""));
        assertProtectedEquipment(Map.of(EquipmentProtectionPolicy.KEY_ALCHEMY_CAULDRON, (byte) 1));
        assertProtectedEquipment(Map.of(EquipmentProtectionPolicy.KEY_COOKING_UTENSIL_ID, "smoker_hearth"));
        assertProtectedEquipment(Map.of(
                EquipmentProtectionPolicy.KEY_TRAINING_DUMMY_ITEM, (byte) 1,
                EquipmentProtectionPolicy.KEY_DUMMY_ORIGIN_ID, "order:abc-123"));
    }

    @Test
    void tableAMalformedValuesProtectFailClosed() {
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_LOUNGE_PLACE_ITEM, "unknown_table"));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_LOUNGE_PLACE_ITEM, 7));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_FISHING_KIT_KIND, "rod"));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_BOARD_ITEM_SIZE, "3x3"));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_BOARD_ITEM_INSTRUMENT, 42));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_COOKING_UTENSIL_ID, "pot"));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TRADER_EQUIPMENT, "EQ:fugu-tv:tv_55"));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_DUMMY_ORIGIN_ID, " "));
        // BYTE keys stored as INTEGER/BYTE-0/null are type/value corruption, never a free pass.
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_ALCHEMY_CAULDRON, 1));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TRAINING_DUMMY_ITEM, (byte) 0));
        Map<String, Object> nullValued = new java.util.HashMap<>();
        nullValued.put(EquipmentProtectionPolicy.KEY_BOARD_ITEM_SIZE, null);
        assertMalformed(nullValued);
    }

    @Test
    void tableBPresenceProtectsWithoutEquipmentMalformedStatus() {
        for (String key :
                new String[] {
                    EquipmentProtectionPolicy.KEY_LOUNGE_CLAIM_OP_ID,
                    EquipmentProtectionPolicy.KEY_POTION_CONCENTRATED,
                    EquipmentProtectionPolicy.KEY_POTION_KIND,
                    EquipmentProtectionPolicy.KEY_COMBAT_SKILL_ID,
                    EquipmentProtectionPolicy.KEY_GACHA_TICKET_RARITY,
                    EquipmentProtectionPolicy.KEY_RAID_LOOT,
                    EquipmentProtectionPolicy.KEY_RAID_RUN_ID,
                    EquipmentProtectionPolicy.KEY_RAID_SEALED_SKILL_TIER,
                    EquipmentProtectionPolicy.KEY_RAID_KEY_TIER
                }) {
            Map<String, Object> pdc = Map.of(key, "anything");
            assertTrue(EquipmentProtectionPolicy.isProtected(pdc), key);
            assertFalse(EquipmentProtectionPolicy.isMalformedEquipmentPdc(pdc), key);
            assertFalse(EquipmentProtectionPolicy.isEquipmentPdc(pdc), key);
        }
    }

    @Test
    void potionKindTestFallbackSpellingIsNotProtected() {
        // Design §7.1 B: fugu_potions:kind exists only as a PotionItems null-plugin fallback.
        assertFalse(EquipmentProtectionPolicy.isProtected(Map.of("fugu_potions:kind", "magnet")));
        assertTrue(EquipmentProtectionPolicy.isProtected(Map.of("fugupotions:kind", "magnet")));
    }

    @Test
    void malformedEntryPoisonsOtherwiseValidEquipment() {
        Map<String, Object> pdc =
                Map.of(
                        EquipmentProtectionPolicy.KEY_BOARD_ITEM_SIZE, "4x4",
                        EquipmentProtectionPolicy.KEY_TRADER_EQUIPMENT, "EQ:unknown");
        assertTrue(EquipmentProtectionPolicy.isProtected(pdc));
        assertTrue(EquipmentProtectionPolicy.isMalformedEquipmentPdc(pdc));
        assertFalse(EquipmentProtectionPolicy.isEquipmentPdc(pdc));
    }

    @Test
    void stableKeyCatalogIsExactlyThe21Skus() {
        assertEquals(21, EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.size());
        assertEquals(7, EquipmentProtectionPolicy.LOUNGE_PLACE_ITEMS.size());
        assertEquals(2, EquipmentProtectionPolicy.FISHING_KIT_KINDS.size());
        assertEquals(5, EquipmentProtectionPolicy.BOARD_SIZES.size());
        assertEquals(5, EquipmentProtectionPolicy.COOKING_UTENSIL_IDS.size());
        assertTrue(EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.contains("EQ:fugu-combat:training_dummy"));
        assertTrue(EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.contains("EQ:fugu-potions:alchemy_cauldron"));
    }

    private static void assertProtectedEquipment(Map<String, ?> pdc) {
        assertTrue(EquipmentProtectionPolicy.isProtected(pdc), () -> "protected: " + pdc);
        assertTrue(EquipmentProtectionPolicy.isEquipmentPdc(pdc), () -> "equipment: " + pdc);
        assertFalse(EquipmentProtectionPolicy.isMalformedEquipmentPdc(pdc), () -> "malformed: " + pdc);
    }

    private static void assertMalformed(Map<String, ?> pdc) {
        assertTrue(EquipmentProtectionPolicy.isProtected(pdc), () -> "protected: " + pdc);
        assertTrue(EquipmentProtectionPolicy.isMalformedEquipmentPdc(pdc), () -> "malformed: " + pdc);
        assertFalse(EquipmentProtectionPolicy.isEquipmentPdc(pdc), () -> "equipment: " + pdc);
    }
}
