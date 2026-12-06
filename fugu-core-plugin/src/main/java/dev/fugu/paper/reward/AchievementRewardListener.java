package dev.fugu.paper.reward;

import java.util.Objects;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;

/** Pays configured coin rewards when vanilla advancements complete. */
public final class AchievementRewardListener implements Listener {
    private final AchievementRewardService service;

    public AchievementRewardListener(AchievementRewardService service) {
        this.service = Objects.requireNonNull(service, "service");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        // B-133: creative / spectator joins must not trigger the backfill payout.
        if (!AchievementRewardService.isEligibleGameMode(event.getPlayer().getGameMode())) {
            return;
        }
        service.syncCompletedRewards(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAdvancementDone(PlayerAdvancementDoneEvent event) {
        Player player = event.getPlayer();
        if (!AchievementRewardService.isEligibleGameMode(player.getGameMode())) {
            return;
        }
        String key = event.getAdvancement().getKey().toString();
        service.onAdvancementDone(player, key);
    }
}
