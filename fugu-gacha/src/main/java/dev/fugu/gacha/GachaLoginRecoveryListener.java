package dev.fugu.gacha;

import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * B-279 D-5 login recovery (design §3.3): on {@link PlayerJoinEvent} the joining player's
 * reserved ticket consumptions are re-verified/re-fulfilled by the S1 entry point
 * ({@code GachaPullService.recoverTicketConsumptionOnJoin}). Registered after
 * {@link LoginEpochRegistry} at the same MONITOR priority so the login epoch exists when the
 * S1 side captures its operation token. Failures are logged and swallowed: a recovery failure
 * must never block login, and the ledger rows stay frozen for the next attempt/admin reconcile.
 */
public final class GachaLoginRecoveryListener implements Listener {

    private final Consumer<UUID> recoveryAction;
    private final Logger logger;

    public GachaLoginRecoveryListener(GachaPullService pullService, Logger logger) {
        this(
                pullService == null
                        ? null
                        : playerId -> pullService.recoverTicketConsumptionOnJoin(playerId),
                logger);
    }

    GachaLoginRecoveryListener(Consumer<UUID> recoveryAction, Logger logger) {
        this.recoveryAction = recoveryAction;
        this.logger = logger == null ? Logger.getLogger("dev.fugu.gacha.login-recovery") : logger;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        recoverFor(event.getPlayer().getUniqueId());
    }

    /** Package-private seam so unit tests can drive the recovery call without a Bukkit event. */
    void recoverFor(UUID playerId) {
        if (playerId == null || recoveryAction == null) {
            return;
        }
        try {
            recoveryAction.accept(playerId);
        } catch (RuntimeException ex) {
            logger.log(
                    Level.WARNING,
                    "gacha login recovery failed player=" + Objects.toString(playerId, "?"),
                    ex);
        }
    }
}
