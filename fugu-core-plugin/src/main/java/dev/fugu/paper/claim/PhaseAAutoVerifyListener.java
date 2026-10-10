package dev.fugu.paper.claim;

import java.util.Objects;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * One-shot Phase A auto verification after join: reward → claim (and optional nosave on second
 * entitlement).
 */
public final class PhaseAAutoVerifyListener implements Listener {
    private final JavaPlugin plugin;
    private final Logger logger;
    private final boolean enabled;
    private final Runnable rewardAndClaim;
    private final Runnable claimNosave;
    private boolean ran;

    public PhaseAAutoVerifyListener(
            JavaPlugin plugin,
            boolean enabled,
            Runnable rewardAndClaim,
            Runnable claimNosave) {
        this.plugin = Objects.requireNonNull(plugin);
        this.logger = plugin.getLogger();
        this.enabled = enabled;
        this.rewardAndClaim = Objects.requireNonNull(rewardAndClaim);
        this.claimNosave = Objects.requireNonNull(claimNosave);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        if (!enabled || ran) {
            return;
        }
        ran = true;
        Player player = event.getPlayer();
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            logger.info("Phase A auto-verify starting for " + player.getName());
                            try {
                                rewardAndClaim.run();
                            } catch (RuntimeException ex) {
                                logger.warning("Phase A reward/claim failed: " + ex.getMessage());
                            }
                            try {
                                claimNosave.run();
                            } catch (RuntimeException ex) {
                                logger.warning("Phase A nosave failed: " + ex.getMessage());
                            }
                            logger.info("Phase A auto-verify finished for " + player.getName());
                        },
                        40L);
    }
}
