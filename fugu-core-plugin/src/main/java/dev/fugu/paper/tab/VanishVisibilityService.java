package dev.fugu.paper.tab;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Hides vanished / spectator players' <strong>entity</strong> (and, as a side effect of Bukkit's
 * implementation, their player-list entry) from normal viewers (B-134 F-3).
 *
 * <p>Responsibility split:
 *
 * <ul>
 *   <li>{@link TabSnapshotService} still decides what a TAB <em>row</em> may contain.
 *   <li>This service only calls {@code hidePlayer}/{@code showPlayer}. It never edits the snapshot,
 *       cash privacy, detail, or the directory's last-seen.
 * </ul>
 *
 * <p>Only {@link TabVanishState#isVanished(Player)} is hidden. A plain invisibility potion is not a
 * vanish state, and a world whose coordinates are hidden is not a reason to remove the entity.
 *
 * <p>Bukkit hide state is per (viewer, target, owning plugin). It survives a plugin disable, so
 * {@link #stop()} explicitly shows every pair this plugin hid before the plugin goes away. It does
 * not survive a reconnect, so quit clears the ledger and the next tick re-hides a rejoining
 * vanished player.
 */
public final class VanishVisibilityService implements Listener {
    /** Admins keep seeing vanished players; the TAB row stays empty for everyone (see docs). */
    public static final String SEE_VANISHED_PERMISSION = "fugu.tab.see-vanished";

    private final JavaPlugin plugin;
    private final boolean enabled;
    private final long intervalTicks;
    private final VanishHideLedger ledger = new VanishHideLedger();
    private int taskId = -1;
    private volatile boolean running;
    private volatile long lastRunEpochMs;
    private long hideCalls;
    private long showCalls;
    private long restoreCalls;

    public VanishVisibilityService(JavaPlugin plugin, boolean enabled, long intervalTicks) {
        this.plugin = plugin;
        this.enabled = enabled;
        this.intervalTicks = Math.max(1L, intervalTicks);
    }

    /** Main thread, during enable. */
    public void start() {
        if (!enabled || running) {
            return;
        }
        running = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        taskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::applyNow, 1L, intervalTicks)
                        .getTaskId();
        plugin.getLogger()
                .info(
                        "TAB vanish entity hiding started intervalTicks="
                                + intervalTicks
                                + " seePermission="
                                + SEE_VANISHED_PERMISSION);
    }

    /**
     * Main thread, during disable. Shows every pair this plugin hid, because Bukkit does not clear
     * per-plugin hides when the owning plugin is disabled (measured with a disposable plugin).
     */
    public void stop() {
        running = false;
        if (taskId >= 0) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        restoreAll();
        HandlerList.unregisterAll(this);
    }

    /** Reconciles every online viewer/target pair. Main thread only; called once per interval. */
    public void applyNow() {
        if (!running) {
            return;
        }
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        Set<UUID> vanished = new HashSet<>();
        for (Player player : online) {
            try {
                if (TabVanishState.isVanished(player)) {
                    vanished.add(player.getUniqueId());
                }
            } catch (RuntimeException ex) {
                // A player that cannot be read is treated as visible; no hide is invented.
                plugin.getLogger().log(Level.FINE, "TAB vanish state read failed", ex);
            }
        }
        for (Player viewer : online) {
            if (!viewer.isOnline()) {
                continue;
            }
            boolean seesVanished;
            try {
                seesVanished = viewer.hasPermission(SEE_VANISHED_PERMISSION);
            } catch (RuntimeException ex) {
                seesVanished = false;
            }
            for (Player target : online) {
                if (target == null || target.equals(viewer) || !target.isOnline()) {
                    continue;
                }
                boolean shouldHide = !seesVanished && vanished.contains(target.getUniqueId());
                apply(viewer, target, shouldHide);
            }
        }
        lastRunEpochMs = System.currentTimeMillis();
    }

    private void apply(Player viewer, Player target, boolean shouldHide) {
        VanishHideLedger.Action action =
                ledger.reconcile(viewer.getUniqueId(), target.getUniqueId(), shouldHide);
        if (action == VanishHideLedger.Action.NONE) {
            return;
        }
        try {
            if (action == VanishHideLedger.Action.HIDE) {
                viewer.hidePlayer(plugin, target);
                hideCalls++;
            } else {
                viewer.showPlayer(plugin, target);
                showCalls++;
            }
        } catch (RuntimeException ex) {
            ledger.revert(action, viewer.getUniqueId(), target.getUniqueId());
            plugin.getLogger()
                    .log(
                            Level.FINE,
                            "TAB vanish "
                                    + action
                                    + " failed viewer="
                                    + viewer.getName()
                                    + " target="
                                    + target.getName(),
                            ex);
        }
    }

    private void restoreAll() {
        List<VanishHideLedger.Edge> edges = ledger.drain();
        if (edges.isEmpty()) {
            return;
        }
        int restored = 0;
        for (VanishHideLedger.Edge edge : edges) {
            Player viewer = Bukkit.getPlayer(edge.viewerId());
            Player target = Bukkit.getPlayer(edge.targetId());
            if (viewer == null || target == null || !viewer.isOnline() || !target.isOnline()) {
                continue;
            }
            try {
                viewer.showPlayer(plugin, target);
                restored++;
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(Level.FINE, "TAB vanish restore failed for " + edge, ex);
            }
        }
        restoreCalls += restored;
    }

    /** A reconnect starts with a fresh connection and no Bukkit hide state. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        ledger.forgetViewer(id);
        ledger.forgetTarget(id);
    }

    /** Re-apply one tick after join so the join packets cannot overwrite our hide. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!running) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, this::applyNow);
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean running() {
        return running;
    }

    public long intervalTicks() {
        return intervalTicks;
    }

    public int hiddenPairs() {
        return ledger.pairCount();
    }

    public boolean isHidden(UUID viewerId, UUID targetId) {
        return ledger.isHidden(viewerId, targetId);
    }

    public long hideCalls() {
        return hideCalls;
    }

    public long showCalls() {
        return showCalls;
    }

    public long restoreCalls() {
        return restoreCalls;
    }

    public long lastRunEpochMs() {
        return lastRunEpochMs;
    }
}
