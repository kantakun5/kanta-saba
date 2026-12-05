package dev.fugu.crafting;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

/**
 * Item affix keys. The namespace is the plugin name {@code FuguCrafting} lowercased
 * ({@code fugucrafting}). There is no defensive affix and no key for one: {@code fall} is fall
 * damage only, and {@code attack} is outgoing damage.
 */
final class CraftKeys {
    static final String NAMESPACE = "fugucrafting";
    static final String MARKER = EnchantBridgeContract.LORE_INSERTION_AFFIX;
    static final int VERSION = 1;
    static final String VERSION_NAME = "affix_v";
    static final String RARITY_NAME = "affix_rarity";
    static final String BODY_NAME = "affix_body";
    static final String LORE_TAIL_NAME = "affix_lore_tail";
    static final String LORE_STAMP_NAME = "affix_lore_stamp";
    static final String LORE_MARK_NAME = "affix_lore_mark";
    static final String ATTACK_NAME = "affix_attack";
    static final String MINING_NAME = "affix_mining";
    static final String MOVE_LEGS_NAME = "affix_move_legs";
    static final String MOVE_FEET_NAME = "affix_move_feet";
    static final List<String> ITEM_NAMES =
            List.of(VERSION_NAME, RARITY_NAME, BODY_NAME, LORE_TAIL_NAME, LORE_STAMP_NAME, LORE_MARK_NAME);
    static final List<String> MODIFIER_NAMES = List.of(ATTACK_NAME, MINING_NAME, MOVE_LEGS_NAME, MOVE_FEET_NAME);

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
        version = key(plugin, VERSION_NAME);
        rarity = key(plugin, RARITY_NAME);
        body = key(plugin, BODY_NAME);
        loreTail = key(plugin, LORE_TAIL_NAME);
        loreStamp = key(plugin, LORE_STAMP_NAME);
        loreMark = key(plugin, LORE_MARK_NAME);
        craftCount = key(plugin, "craft_count");
        craftLevelTold = key(plugin, "craft_level_told");
        attack = key(plugin, ATTACK_NAME);
        mining = key(plugin, MINING_NAME);
        moveLegs = key(plugin, MOVE_LEGS_NAME);
        moveFeet = key(plugin, MOVE_FEET_NAME);
    }

    static String qualified(String name) {
        return NAMESPACE + ":" + name;
    }

    NamespacedKey modifier(String name) {
        return switch (name) {
            case ATTACK_NAME -> attack;
            case MINING_NAME -> mining;
            case MOVE_LEGS_NAME -> moveLegs;
            case MOVE_FEET_NAME -> moveFeet;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static NamespacedKey key(Plugin plugin, String name) {
        return new NamespacedKey(plugin, name);
    }
}
