package dev.fugu.crafting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import org.junit.jupiter.api.Test;

class CraftKeysTest {
    @Test
    void itemKeysMatchTheLockedTable() {
        assertEquals("fugucrafting", CraftKeys.NAMESPACE);
        assertEquals(1, CraftKeys.VERSION);
        assertEquals("fugucrafting/affix", CraftKeys.MARKER);
        assertEquals(
                List.of(
                        "affix_v",
                        "affix_rarity",
                        "affix_body",
                        "affix_lore_tail",
                        "affix_lore_stamp",
                        "affix_lore_mark"),
                CraftKeys.ITEM_NAMES);
        for (String name : CraftKeys.ITEM_NAMES) {
            assertEquals("fugucrafting:" + name, CraftKeys.qualified(name));
        }
        assertEquals("fugucrafting:affix_body", CraftKeys.qualified(CraftKeys.BODY_NAME));
        assertEquals("affix_rerolls", CraftKeys.REROLLS_NAME);
        assertEquals("arrow_crit", CraftKeys.ARROW_CRIT_NAME);
        assertEquals("fugucrafting:affix_rerolls", CraftKeys.qualified(CraftKeys.REROLLS_NAME));
        assertEquals("fugucrafting:arrow_crit", CraftKeys.qualified(CraftKeys.ARROW_CRIT_NAME));
    }

    @Test
    void modifierKeysIncludeV2AttributesWithoutDefenseOrArmor() {
        assertEquals(
                List.of(
                        "affix_attack",
                        "affix_mining",
                        "affix_move_legs",
                        "affix_move_feet",
                        "affix_health_head",
                        "affix_health_chest",
                        "affix_health_legs",
                        "affix_kb_head",
                        "affix_kb_chest",
                        "affix_kb_legs",
                        "affix_haste",
                        "affix_reach"),
                CraftKeys.MODIFIER_NAMES);
        for (String name : CraftKeys.MODIFIER_NAMES) {
            assertEquals("fugucrafting:" + name, CraftKeys.qualified(name));
            assertFalse(name.contains("defense") || name.contains("armor"));
        }
        assertFalse(CraftKeys.ITEM_NAMES.contains("affix_defense"));
        assertFalse(CraftKeys.MODIFIER_NAMES.contains("affix_defense"));
    }
}
