package dev.fugu.crafting;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

/**
 * Item affix keys. The namespace is the plugin name {@code FuguCrafting} lowercased
 * ({@code fugucrafting}). Defense is event-driven (no armor attribute modifier key).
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
    static final String REROLLS_NAME = "affix_rerolls";
    static final String ARROW_CRIT_NAME = "arrow_crit";
    static final String ATTACK_NAME = "affix_attack";
    static final String MINING_NAME = "affix_mining";
    static final String MOVE_LEGS_NAME = "affix_move_legs";
    static final String MOVE_FEET_NAME = "affix_move_feet";
    static final String HEALTH_HEAD_NAME = "affix_health_head";
    static final String HEALTH_CHEST_NAME = "affix_health_chest";
    static final String HEALTH_LEGS_NAME = "affix_health_legs";
    static final String KB_HEAD_NAME = "affix_kb_head";
    static final String KB_CHEST_NAME = "affix_kb_chest";
    static final String KB_LEGS_NAME = "affix_kb_legs";
    static final String HASTE_NAME = "affix_haste";
    static final String REACH_NAME = "affix_reach";
    static final List<String> ITEM_NAMES =
            List.of(VERSION_NAME, RARITY_NAME, BODY_NAME, LORE_TAIL_NAME, LORE_STAMP_NAME, LORE_MARK_NAME);
    static final List<String> MODIFIER_NAMES =
            List.of(
                    ATTACK_NAME,
                    MINING_NAME,
                    MOVE_LEGS_NAME,
                    MOVE_FEET_NAME,
                    HEALTH_HEAD_NAME,
                    HEALTH_CHEST_NAME,
                    HEALTH_LEGS_NAME,
                    KB_HEAD_NAME,
                    KB_CHEST_NAME,
                    KB_LEGS_NAME,
                    HASTE_NAME,
                    REACH_NAME);

    final NamespacedKey version;
    final NamespacedKey rarity;
    final NamespacedKey body;
    final NamespacedKey loreTail;
    final NamespacedKey loreStamp;
    final NamespacedKey loreMark;
    final NamespacedKey rerolls;
    final NamespacedKey arrowCrit;
    final NamespacedKey craftCount;
    final NamespacedKey craftLevelTold;
    final NamespacedKey attack;
    final NamespacedKey mining;
    final NamespacedKey moveLegs;
    final NamespacedKey moveFeet;
    final NamespacedKey healthHead;
    final NamespacedKey healthChest;
    final NamespacedKey healthLegs;
    final NamespacedKey kbHead;
    final NamespacedKey kbChest;
    final NamespacedKey kbLegs;
    final NamespacedKey haste;
    final NamespacedKey reach;

    CraftKeys(Plugin plugin) {
        version = key(plugin, VERSION_NAME);
        rarity = key(plugin, RARITY_NAME);
        body = key(plugin, BODY_NAME);
        loreTail = key(plugin, LORE_TAIL_NAME);
        loreStamp = key(plugin, LORE_STAMP_NAME);
        loreMark = key(plugin, LORE_MARK_NAME);
        rerolls = key(plugin, REROLLS_NAME);
        arrowCrit = key(plugin, ARROW_CRIT_NAME);
        craftCount = key(plugin, "craft_count");
        craftLevelTold = key(plugin, "craft_level_told");
        attack = key(plugin, ATTACK_NAME);
        mining = key(plugin, MINING_NAME);
        moveLegs = key(plugin, MOVE_LEGS_NAME);
        moveFeet = key(plugin, MOVE_FEET_NAME);
        healthHead = key(plugin, HEALTH_HEAD_NAME);
        healthChest = key(plugin, HEALTH_CHEST_NAME);
        healthLegs = key(plugin, HEALTH_LEGS_NAME);
        kbHead = key(plugin, KB_HEAD_NAME);
        kbChest = key(plugin, KB_CHEST_NAME);
        kbLegs = key(plugin, KB_LEGS_NAME);
        haste = key(plugin, HASTE_NAME);
        reach = key(plugin, REACH_NAME);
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
            case HEALTH_HEAD_NAME -> healthHead;
            case HEALTH_CHEST_NAME -> healthChest;
            case HEALTH_LEGS_NAME -> healthLegs;
            case KB_HEAD_NAME -> kbHead;
            case KB_CHEST_NAME -> kbChest;
            case KB_LEGS_NAME -> kbLegs;
            case HASTE_NAME -> haste;
            case REACH_NAME -> reach;
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static NamespacedKey key(Plugin plugin, String name) {
        return new NamespacedKey(plugin, name);
    }
}
