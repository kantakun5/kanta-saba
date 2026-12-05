package dev.fugu.combat;

import dev.fugu.rpg.hunt.HuntBossDefeatedEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/** Isolated listener for FuguRpg HuntBossDefeatedEvent so FuguCombat runs cleanly without FuguRpg. */
final class HuntBossBridgeListener implements Listener {
    private final CombatParticipationService participation;

    HuntBossBridgeListener(CombatParticipationService participation) {
        this.participation = participation;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHuntBossDefeated(HuntBossDefeatedEvent event) {
        if (event == null) {
            return;
        }
        participation.onHuntBossDefeated(
                event.bossId(), event.boss(), event.eligiblePlayers());
    }
}
