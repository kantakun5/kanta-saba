package dev.fugu.gacha;

import java.util.UUID;
import org.bukkit.entity.Player;

/** Common ticket shop (D-026). Used by `/gacha buy` and `/shop`. */
public interface GachaTicketShopService {
    void buyCommonTickets(Player player, int amount);

    int boughtToday(UUID playerId);

    int dailyCap();

    long unitCostMinor();
}
