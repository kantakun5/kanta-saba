package dev.fugu.auction;

import dev.fugu.api.summary.LifeKind;
import dev.fugu.api.summary.PlayerLifeLog;
import java.util.UUID;
import org.bukkit.Bukkit;

/** Reports an auction win. Swallows failures so settlement still finishes. */
final class LifeNotes {
    private LifeNotes() {}

    static void won(UUID playerId, String playerName) {
        try {
            if (playerId == null) {
                return;
            }
            PlayerLifeLog log = Bukkit.getServicesManager().load(PlayerLifeLog.class);
            if (log == null) {
                return;
            }
            String name = playerName == null || playerName.isBlank() ? "誰か" : playerName.strip();
            log.record(playerId, LifeKind.AUCTION_WON, name + "がオークションを落札した", System.currentTimeMillis());
        } catch (Throwable ex) {
            // summary must not stop settlement
        }
    }
}
