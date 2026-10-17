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
    }

    @Test
    void modifierKeysAreAttackMiningAndMoveOnly() {
        assertEquals(
                List.of("affix_attack", "affix_mining", "affix_move_legs", "affix_move_feet"),
                CraftKeys.MODIFIER_NAMES);
        for (String name : CraftKeys.MODIFIER_NAMES) {
            assertEquals("fugucrafting:" + name, CraftKeys.qualified(name));
            assertFalse(name.contains("defense") || name.contains("armor"));
        }
        assertFalse(CraftKeys.ITEM_NAMES.contains("affix_defense"));
        assertFalse(CraftKeys.MODIFIER_NAMES.contains("affix_defense"));
    }
}
