package dev.fugu.paper.notice;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Join-time mailbox count notice and the one-time "you can play vanilla" hint (B-134).
 *
 * <p>The mailbox count is read 60 ticks after join, the vanilla hint 100 ticks after join, and the
 * hint is shown at most once per session per player.
 */
public final class CoreJoinNoticeListener implements Listener {
    static final long MAILBOX_DELAY_TICKS = 60L;
    static final long HINT_DELAY_TICKS = 100L;

    private final JavaPlugin plugin;
    private final boolean vanillaHintEnabled;
    private final ToIntFunction<UUID> pendingMailbox;
    private final Consumer<UUID> afterMailboxRead;
    private final Set<UUID> hinted = ConcurrentHashMap.newKeySet();

    public CoreJoinNoticeListener(
            JavaPlugin plugin,
            boolean vanillaHintEnabled,
            ToIntFunction<UUID> pendingMailbox,
            Consumer<UUID> afterMailboxRead) {
        this.plugin = plugin;
        this.vanillaHintEnabled = vanillaHintEnabled;
        this.pendingMailbox = pendingMailbox;
        this.afterMailboxRead = afterMailboxRead;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            int pending;
                            try {
                                pending = pendingMailbox.applyAsInt(playerId);
                            } catch (RuntimeException ex) {
                                return;
                            }
                            if (afterMailboxRead != null) {
                                try {
                                    afterMailboxRead.accept(playerId);
                                } catch (RuntimeException ignored) {
                                    // A badge refresh must never break the join notice.
                                }
                            }
                            String notice = JoinNotices.mailboxNotice(pending);
                            if (notice != null && player.isOnline()) {
                                player.sendMessage(notice);
                            }
                        },
                        MAILBOX_DELAY_TICKS);
        if (!vanillaHintEnabled) {
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            if (JoinNotices.hasCompanionChannels(player.getListeningPluginChannels())) {
                                return;
                            }
                            if (!hinted.add(playerId)) {
                                return;
                            }
                            player.sendMessage(JoinNotices.VANILLA_HINT);
                        },
                        HINT_DELAY_TICKS);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        hinted.remove(event.getPlayer().getUniqueId());
    }
}
