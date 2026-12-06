package dev.fugu.paper.pay;

import java.util.Optional;
import java.util.UUID;

/**
 * Minimal, Bukkit-free view of "who is online right now". Pay never decides offline status from
 * {@code last_seen} and never needs the online flag to accept a payment; presence is only used to
 * re-check a name against the directory and to choose the notification channel.
 */
public interface PayPresence {
    /** UUID of the online player with this exact current name, if any. Never guesses. */
    Optional<UUID> onlineIdByName(String name);

    boolean isOnline(UUID playerId);

    PayPresence NONE =
            new PayPresence() {
                @Override
                public Optional<UUID> onlineIdByName(String name) {
                    return Optional.empty();
                }

                @Override
                public boolean isOnline(UUID playerId) {
                    return false;
                }
            };
}
