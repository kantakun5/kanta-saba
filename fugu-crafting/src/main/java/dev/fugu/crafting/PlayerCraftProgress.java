package dev.fugu.crafting;

import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

final class PlayerCraftProgress {
    private final CraftKeys keys;

    PlayerCraftProgress(CraftKeys keys) {
        this.keys = keys;
    }

    int count(Player player) {
        Integer value = player.getPersistentDataContainer().get(keys.craftCount, PersistentDataType.INTEGER);
        return value == null ? 0 : Math.max(0, value);
    }

    /** Missing means the player has not been told about a level-up. Level 1 is never announced. */
    int told(Player player) {
        Integer value = player.getPersistentDataContainer().get(keys.craftLevelTold, PersistentDataType.INTEGER);
        return value == null ? 1 : Math.max(1, value);
    }

    void save(Player player, int count, int told) {
        var data = player.getPersistentDataContainer();
        data.set(keys.craftCount, PersistentDataType.INTEGER, Math.max(0, count));
        data.set(keys.craftLevelTold, PersistentDataType.INTEGER, Math.max(1, told));
    }
}
