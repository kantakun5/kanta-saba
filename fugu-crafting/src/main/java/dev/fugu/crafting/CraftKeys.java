package dev.fugu.crafting;

import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

final class CraftKeys {
    static final String MARKER = "fugucrafting/affix";
    static final int VERSION = 1;

    final NamespacedKey version;
    final NamespacedKey rarity;
    final NamespacedKey body;
    final NamespacedKey loreTail;
    final NamespacedKey loreStamp;
    final NamespacedKey loreMark;
    final NamespacedKey craftCount;
    final NamespacedKey craftLevelTold;
    final NamespacedKey attack;
    final NamespacedKey mining;
    final NamespacedKey moveLegs;
    final NamespacedKey moveFeet;

    CraftKeys(Plugin plugin) {
        version = key(plugin, "affix_v");
        rarity = key(plugin, "affix_rarity");
        body = key(plugin, "affix_body");
        loreTail = key(plugin, "affix_lore_tail");
        loreStamp = key(plugin, "affix_lore_stamp");
        loreMark = key(plugin, "affix_lore_mark");
        craftCount = key(plugin, "craft_count");
        craftLevelTold = key(plugin, "craft_level_told");
        attack = key(plugin, "affix_attack");
        mining = key(plugin, "affix_mining");
        moveLegs = key(plugin, "affix_move_legs");
        moveFeet = key(plugin, "affix_move_feet");
    }

    NamespacedKey modifier(String name) {
        return switch (name) {
            case "affix_attack" -> attack;
            case "affix_mining" -> mining;
            case "affix_move_legs" -> moveLegs;
            case "affix_move_feet" -> moveFeet;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static NamespacedKey key(Plugin plugin, String name) {
        return new NamespacedKey(plugin, name);
    }
}
