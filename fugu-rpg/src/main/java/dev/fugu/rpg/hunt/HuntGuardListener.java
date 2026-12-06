package dev.fugu.rpg.hunt;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;

/** Keep the hunt inside the pit: fire, flight, blocks, pearls. */
public final class HuntGuardListener implements Listener {
    /** Same tag FuguMobBridge stamps on pack/crazy mobs. */
    static final String CRAZY_MOB_TAG = "fugu_crazy_mob";

    private final HuntService hunt;

    public HuntGuardListener(HuntService hunt) {
        this.hunt = hunt;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCombust(EntityCombustEvent event) {
        if (hunt.isHuntEntity(event.getEntity())) {
            event.setCancelled(true);
            event.getEntity().setFireTicks(0);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onGlide(EntityToggleGlideEvent event) {
        if (!(event.getEntity() instanceof Player player) || !event.isGliding()) {
            return;
        }
        if (hunt.active() && hunt.isParticipant(player.getUniqueId()) && HuntService.guarded(player)) {
            event.setCancelled(true);
            player.setGliding(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFly(PlayerToggleFlightEvent event) {
        if (event.isFlying() && hunt.active() && hunt.isParticipant(event.getPlayer().getUniqueId()) && HuntService.guarded(event.getPlayer())) {
            event.setCancelled(true);
            event.getPlayer().setAllowFlight(false);
            event.getPlayer().setFlying(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (blockedTerrain(event.getPlayer(), event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (blockedTerrain(event.getPlayer(), event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (blockedTerrain(event.getPlayer(), event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (blockedTerrain(event.getPlayer(), event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        if (!(event.getRemover() instanceof Player player)) {
            return;
        }
        if (blockedTerrain(player, event.getEntity().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (!hunt.active() || !hunt.isParticipant(player.getUniqueId()) || !HuntService.guarded(player)) {
            return;
        }
        PlayerTeleportEvent.TeleportCause cause = event.getCause();
        if (cause == PlayerTeleportEvent.TeleportCause.ENDER_PEARL
                || "CHORUS_FRUIT".equals(cause.name())) {
            event.setCancelled(true);
            return;
        }
        Location to = event.getTo();
        if (to != null && !hunt.inArena(to, 2.0)) {
            // BUG-087: Block command/portal escapes out of the arena; remove from encounter if plugin TP moves them out.
            if (shouldCancelEscapeTeleport(cause)) {
                event.setCancelled(true);
                player.sendMessage(HuntService.PREFIX + "§c戦闘中はアリーナ外へテレポートできません");
            } else {
                hunt.leaveEncounter(player.getUniqueId());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        if (!hunt.active() || !hunt.isParticipant(player.getUniqueId())) {
            return;
        }
        if (!hunt.inArena(player.getLocation(), 2.0)) {
            hunt.leaveEncounter(player.getUniqueId());
        }
    }

    public static boolean shouldCancelEscapeTeleport(PlayerTeleportEvent.TeleportCause cause) {
        if (cause == null) {
            return false;
        }
        return switch (cause) {
            case ENDER_PEARL, COMMAND, NETHER_PORTAL, END_PORTAL, END_GATEWAY, SPECTATE -> true;
            default -> "CHORUS_FRUIT".equals(cause.name());
        };
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        if (!hunt.active() || !hunt.isParticipant(event.getPlayer().getUniqueId()) || !HuntService.guarded(event.getPlayer())) {
            return;
        }
        if (hunt.inArena(event.getPlayer().getLocation(), 2.0)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onMount(EntityMountEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (hunt.active() && hunt.isParticipant(player.getUniqueId()) && HuntService.guarded(player) && hunt.inArena(player.getLocation(), 2.0)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSpawn(CreatureSpawnEvent event) {
        boolean huntActive = hunt.active();
        if (!huntActive) {
            return;
        }
        boolean inArena = hunt.inArena(event.getLocation(), 2.0);
        if (!inArena) {
            return;
        }
        boolean crazyMob = event.getEntity().getScoreboardTags().contains(CRAZY_MOB_TAG);
        CreatureSpawnEvent.SpawnReason reason = event.getSpawnReason();
        if (!shouldCancelSpawn(
                huntActive, inArena, hunt.isHuntEntity(event.getEntity()), crazyMob, reason.name())) {
            return;
        }
        event.setCancelled(true);
    }

    /**
     * B-133: a crazy mob (pack spawn / CUSTOM) must never leak into a live arena, so the CUSTOM and
     * COMMAND exemptions only apply to non-crazy entities.
     */
    static boolean shouldCancelSpawn(
            boolean huntActive,
            boolean inArena,
            boolean huntEntity,
            boolean crazyMob,
            String reasonName) {
        if (!huntActive || !inArena || huntEntity) {
            return false;
        }
        boolean custom = "CUSTOM".equals(reasonName) || "COMMAND".equals(reasonName);
        return crazyMob || !custom;
    }

    // BUG-039: Protect active arena terrain regardless of whether the player is a participant.
    public static boolean shouldBlockTerrain(boolean huntActive, boolean guarded, boolean inArena) {
        return huntActive && guarded && inArena;
    }

    private boolean blockedTerrain(Player player, Location at) {
        if (!hunt.active() || !HuntService.guarded(player)) {
            return false;
        }
        Block block = at == null ? null : at.getBlock();
        Location loc = block == null ? at : block.getLocation();
        return shouldBlockTerrain(true, true, hunt.inArena(loc, 2.0));
    }
}
