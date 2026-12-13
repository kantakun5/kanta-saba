package dev.fugu.mob.koma;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.entity.Player;

/** Public SPI registered in Bukkit ServicesManager by FuguMobBridge. */
public interface KomaBattleService {
    record ActiveBattleSummary(
            String encounterId,
            String sourceTitle,
            long startedAtMs,
            long expiresAtMs,
            List<UUID> participantIds) {
        public ActiveBattleSummary {
            Objects.requireNonNull(encounterId, "encounterId");
            sourceTitle = sourceTitle == null ? "" : sourceTitle;
            startedAtMs = Math.max(0L, startedAtMs);
            expiresAtMs = Math.max(0L, expiresAtMs);
            participantIds = participantIds == null ? List.of() : List.copyOf(participantIds);
        }
    }

    String startBattle(KomaBattleRequest request);

    boolean openForPlayer(Player player);

    default boolean openClassicForPlayer(Player player) {
        return openForPlayer(player);
    }

    boolean hasActiveSession(UUID playerId);

    String statusSummary(UUID playerId);

    int activeSessionCount();

    default List<ActiveBattleSummary> activeBattleSummaries() {
        return List.of();
    }
}
