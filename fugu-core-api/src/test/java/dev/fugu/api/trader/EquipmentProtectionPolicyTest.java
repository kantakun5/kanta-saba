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
        // TV (B-234b-2): B-238 stamped items carry fugu:trader_equipment, while verify/pickup
        // items from TvItems.create carry only the fugu_tv:* PDC trio — both must be genuine.
        assertProtectedEquipment(Map.of(
                EquipmentProtectionPolicy.KEY_TRADER_EQUIPMENT, "EQ:fugu-tv:tv_small_1x1",
                EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, (byte) 1,
                EquipmentProtectionPolicy.KEY_TV_EQUIPMENT_TAG, "fugu_tv:tv_small_1x1",
                EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, "3f5c2d10-0000-4000-8000-000000000001"));
        assertProtectedEquipment(Map.of(EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, (byte) 1));
        for (String skuId :
                new String[] {"fugu_tv:tv_small_1x1", "fugu_tv:tv_wide_3x2", "fugu_tv:tv_theater_4x3"}) {
            assertProtectedEquipment(Map.of(EquipmentProtectionPolicy.KEY_TV_EQUIPMENT_TAG, skuId));
        }
        assertProtectedEquipment(Map.of(
                EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, "order:abc-123"));
        // Pickup/verify return item shape: no fugu:trader_equipment, still protected equipment.
        assertProtectedEquipment(Map.of(
                EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, (byte) 1,
                EquipmentProtectionPolicy.KEY_TV_EQUIPMENT_TAG, "fugu_tv:tv_wide_3x2",
                EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, "3f5c2d10-0000-4000-8000-000000000002"));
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
        // TV malformed: BYTE 0 / wrong type place_item, unknown equipment_tag, blank token.
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, (byte) 0));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, 1));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, "1"));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_EQUIPMENT_TAG, "fugu_tv:tv_55x1"));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_EQUIPMENT_TAG, (byte) 1));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, ""));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, " "));
        assertMalformed(Map.of(EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, 7));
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
                    EquipmentProtectionPolicy.KEY_RAID_KEY_TIER,
                    EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM
                }) {
            Map<String, Object> pdc = Map.of(key, "anything");
            assertTrue(EquipmentProtectionPolicy.isProtected(pdc), key);
            assertFalse(EquipmentProtectionPolicy.isMalformedEquipmentPdc(pdc), key);
            assertFalse(EquipmentProtectionPolicy.isEquipmentPdc(pdc), key);
        }
    }

    @Test
    void trialKitKeyIsTableBProtectedOnPresenceOnly() {
        // B-304: KEY_TRIAL_KIT_ITEM is the canonical AdventurePlazaConstants key.
        assertEquals("fugu:trial_kit_item", EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);
        assertEquals(
                dev.fugu.api.plaza.AdventurePlazaConstants.TRIAL_KIT_NAMESPACED_KEY,
                EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM);
        // Table B: mere presence protects regardless of value or type, never equipment/malformed.
        assertTrue(EquipmentProtectionPolicy.isProtected(
                Map.of(EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM, (byte) 1)));
        assertTrue(EquipmentProtectionPolicy.isProtected(
                Map.of(EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM, "anything")));
        Map<String, Object> nullValued = new java.util.HashMap<>();
        nullValued.put(EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM, null);
        assertTrue(EquipmentProtectionPolicy.isProtected(nullValued));
        assertFalse(EquipmentProtectionPolicy.isMalformedEquipmentPdc(nullValued));
        assertFalse(EquipmentProtectionPolicy.isEquipmentPdc(nullValued));
        assertTrue(EquipmentProtectionPolicy.isProtectedKey(
                EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM, (byte) 1));
        // Case-normalized spelling (Bukkit NamespacedKey canonical form) is protected too.
        String normalized = EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM.toUpperCase(java.util.Locale.ROOT)
                .toLowerCase(java.util.Locale.ROOT);
        assertTrue(EquipmentProtectionPolicy.isProtected(Map.of(normalized, (byte) 1)));
        assertTrue(EquipmentProtectionPolicy.isProtectedKey(
                EquipmentProtectionPolicy.KEY_TRIAL_KIT_ITEM.toUpperCase(java.util.Locale.ROOT), (byte) 1));
        // Ordinary items stay unprotected.
        assertFalse(EquipmentProtectionPolicy.isProtected(Map.of("fugu:trial_kit_items", (byte) 1)));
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
    void stableKeyCatalogIsExactlyThe24Skus() {
        assertEquals(24, EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.size());
        assertEquals(7, EquipmentProtectionPolicy.LOUNGE_PLACE_ITEMS.size());
        assertEquals(2, EquipmentProtectionPolicy.FISHING_KIT_KINDS.size());
        assertEquals(5, EquipmentProtectionPolicy.BOARD_SIZES.size());
        assertEquals(5, EquipmentProtectionPolicy.COOKING_UTENSIL_IDS.size());
        assertTrue(EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.contains("EQ:fugu-combat:training_dummy"));
        assertTrue(EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.contains("EQ:fugu-potions:alchemy_cauldron"));
        assertTrue(EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.contains("EQ:fugu-tv:tv_small_1x1"));
        assertTrue(EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.contains("EQ:fugu-tv:tv_wide_3x2"));
        assertTrue(EquipmentProtectionPolicy.EQUIPMENT_STABLE_KEYS.contains("EQ:fugu-tv:tv_theater_4x3"));
        assertEquals(3, EquipmentProtectionPolicy.TV_EQUIPMENT_TAGS.size());
        assertTrue(EquipmentProtectionPolicy.isValidEquipmentKeyValue(
                EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, (byte) 1));
        assertFalse(EquipmentProtectionPolicy.isValidEquipmentKeyValue(
                EquipmentProtectionPolicy.KEY_TV_PLACE_ITEM, (byte) 0));
        assertTrue(EquipmentProtectionPolicy.isValidEquipmentKeyValue(
                EquipmentProtectionPolicy.KEY_TV_EQUIPMENT_TAG, "fugu_tv:tv_theater_4x3"));
        assertTrue(EquipmentProtectionPolicy.isValidEquipmentKeyValue(
                EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, "token-1"));
        assertFalse(EquipmentProtectionPolicy.isValidEquipmentKeyValue(
                EquipmentProtectionPolicy.KEY_TV_PLACEMENT_TOKEN, ""));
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
