package dev.fugu.rpg;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerExpChangeEvent;

public final class LifetimeXpListener implements Listener {
    private final LifetimeXpStore store;
    private final SkillPointService skillPoints;

    public LifetimeXpListener(LifetimeXpStore store, SkillPointService skillPoints) {
        this.store = store;
        this.skillPoints = skillPoints;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onExp(PlayerExpChangeEvent event) {
        if (store == null || !store.ensureHealthy()) {
            return;
        }
        int amount = event.getAmount();
        if (amount <= 0) {
            return;
        }
        long total = store.add(event.getPlayer().getUniqueId(), amount);
        // lightweight notify on milestone crossings only could be added later
        if (total == amount || total % 500 == 0) {
            event.getPlayer()
                    .sendMessage(
                            "生涯XP="
                                    + total
                                    + " SP="
                                    + skillPoints.totalSpEarned(event.getPlayer().getUniqueId()));
        }
    }
}
