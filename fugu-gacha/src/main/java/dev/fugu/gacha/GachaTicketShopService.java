package dev.fugu.gacha;

import java.util.UUID;
import org.bukkit.entity.Player;

/** Common ticket shop (D-026). Used by `/gacha buy` and `/shop`. */
public interface GachaTicketShopService {
    void buyCommonTickets(Player player, int amount);

    default void buyCommonTickets(Player player, int amount, Runnable after) {
        buyCommonTickets(player, amount);
        if (after != null) {
            after.run();
        }
    }

    int boughtToday(UUID playerId);

    int dailyCap();

    long unitCostMinor();

    /** Major-unit label without the currency word, using the configured scale. */
    String formatMinor(long minor);
}
