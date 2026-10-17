package dev.fugu.crafting;

import dev.fugu.api.summary.LifeKind;
import dev.fugu.api.summary.PlayerLifeLog;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Reports an epic or legendary craft. Swallows failures so the item still crafts. */
final class CraftLife {
    private CraftLife() {}

    static void note(Player player, Rarity rarity) {
        try {
            if (player == null || (rarity != Rarity.EPIC && rarity != Rarity.LEGENDARY)) {
                return;
            }
            PlayerLifeLog log = Bukkit.getServicesManager().load(PlayerLifeLog.class);
            if (log == null) {
                return;
            }
            UUID playerId = player.getUniqueId();
            String name = player.getName() == null || player.getName().isBlank() ? "誰か" : player.getName();
            String rarityName = CraftTexts.rarityName(rarity);
            log.record(
                    playerId,
                    LifeKind.CRAFT_EPIC,
                    name + "が" + rarityName + "の装備を作った",
                    System.currentTimeMillis());
        } catch (Throwable ex) {
            // summary must not stop the craft
        }
    }
}
