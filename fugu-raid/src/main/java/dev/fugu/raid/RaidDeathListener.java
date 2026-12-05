package dev.fugu.raid;

import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

/**
 * Intercepts raid deaths at EventPriority.LOW (after BagInteractListener LOWEST, before
 * BindingCurseListener HIGH / DeathKeepListener MONITOR / VanishingCurseListener MONITOR) by
 * cancelling the death event, restoring full health, defensively clearing drops/itemsToKeep, and
 * synchronously invoking {@link RaidRunService#settleDeath(Player)}.
 */
public final class RaidDeathListener implements Listener {
    private final RaidWorldService worldService;
    private final RaidRunService runService;
    private volatile RaidDownedService downedService;

    public RaidDeathListener(RaidWorldService worldService, RaidRunService runService) {
        this(worldService, runService, null);
    }

    public RaidDeathListener(
            RaidWorldService worldService,
            RaidRunService runService,
            RaidDownedService downedService) {
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.runService = Objects.requireNonNull(runService, "runService");
        this.downedService = downedService;
    }

    public void bindDownedService(RaidDownedService downedService) {
        this.downedService = downedService;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (!worldService.isRaidWorld(player.getWorld())
                && !runService.isActiveParticipant(player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        event.setKeepInventory(true);
        event.getDrops().clear();
        event.getItemsToKeep().clear();
        event.setKeepLevel(true);
        event.setDroppedExp(0);
        RaidDownedService downed = this.downedService;
        if (downed != null
                && runService.isRunActive()
                && downed.tryEnterDownedOrHandleWipe(player)) {
            event.setReviveHealth(2.0);
            return;
        }
        event.setReviveHealth(resolveMaxHealth(player));
        runService.settleDeath(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (worldService.isPlacing()) {
            return;
        }
        Location override =
                runService.handlePlayerRespawn(event.getPlayer(), event.getRespawnLocation());
        if (override != null && override.getWorld() != null) {
            event.setRespawnLocation(override);
        }
    }

    private static double resolveMaxHealth(Player player) {
        AttributeInstance attr = player.getAttribute(Attribute.MAX_HEALTH);
        double maxHealth = attr != null ? attr.getValue() : 20.0;
        if (Double.isNaN(maxHealth) || Double.isInfinite(maxHealth) || maxHealth < 1.0) {
            return 20.0;
        }
        return Math.max(1.0, maxHealth);
    }
}
