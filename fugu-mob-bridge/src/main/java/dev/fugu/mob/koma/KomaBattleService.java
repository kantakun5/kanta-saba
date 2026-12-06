package dev.fugu.mob.koma;

import java.util.UUID;
import org.bukkit.entity.Player;

/** Public SPI registered in Bukkit ServicesManager by FuguMobBridge. */
public interface KomaBattleService {
    String startBattle(KomaBattleRequest request);

    boolean openForPlayer(Player player);

    default boolean openClassicForPlayer(Player player) {
        return openForPlayer(player);
    }

    boolean hasActiveSession(UUID playerId);

    String statusSummary(UUID playerId);

    int activeSessionCount();
}
