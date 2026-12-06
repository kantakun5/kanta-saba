package dev.fugu.discord.hub.link;

import dev.fugu.discord.hub.identity.IdentityAdoptJoinListener;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * Allows join so players can run {@code /discord link}, then kicks if still unlinked after grace.
 *
 * <p>B-134: player-facing text is Japanese only, a dedicated message is shown while DiscordSRV is
 * offline, and the pending kick task is cancelled on quit (no task leak / double scheduling).
 */
public final class LinkGraceKickListener implements Listener {
    /** Small indirection so the grace logic can be unit-tested without a running server. */
    public interface Session {
        boolean isOnline(UUID playerId);

        void send(UUID playerId, Component message);

        void kick(UUID playerId, Component message);

        /** @return scheduler task id, or 0 when scheduling was not possible */
        long schedule(long delayTicks, Runnable task);

        void cancel(long taskId);
    }

    private final Logger logger;
    private final DiscordLinkGate gate;
    private final int graceSeconds;
    private final IdentityAdoptJoinListener identityAdopt;
    private final BooleanSupplier discordServiceOffline;
    private final Session session;
    private final Map<UUID, Long> pendingKicks = new ConcurrentHashMap<>();

    /** B-132 compatible constructor (normal onboarding text). */
    public LinkGraceKickListener(
            Plugin plugin,
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt) {
        this(plugin, logger, gate, graceSeconds, identityAdopt, () -> false);
    }

    public LinkGraceKickListener(
            Plugin plugin,
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt,
            BooleanSupplier discordServiceOffline) {
        this(
                logger,
                gate,
                graceSeconds,
                identityAdopt,
                discordServiceOffline,
                new BukkitSession(Objects.requireNonNull(plugin)));
    }

    /** Test seam: no Bukkit server involved. */
    public LinkGraceKickListener(
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt,
            BooleanSupplier discordServiceOffline,
            Session session) {
        this.logger = Objects.requireNonNull(logger);
        this.gate = Objects.requireNonNull(gate);
        this.graceSeconds = Math.max(1, graceSeconds);
        this.identityAdopt = Objects.requireNonNull(identityAdopt);
        this.discordServiceOffline =
                discordServiceOffline == null ? () -> false : discordServiceOffline;
        this.session = Objects.requireNonNull(session);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        enforcePlayer(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        cancelPending(event.getPlayer().getUniqueId());
    }

    /** Enforces link requirement for an online player (used on join and on late DiscordSRV attach). */
    public void enforcePlayer(Player player) {
        if (player == null) {
            return;
        }
        enforce(player.getUniqueId());
    }

    /** Enforces the link requirement for one player id. */
    public void enforce(UUID id) {
        if (id == null || !session.isOnline(id)) {
            return;
        }
        cancelPending(id);
        if (gate.evaluate(id) == DiscordLinkGate.Decision.ALLOW) {
            return;
        }
        boolean offline = discordServiceOffline.getAsBoolean();
        session.send(
                id,
                Component.text(
                        offline ? LinkMessages.SERVICE_UNAVAILABLE : LinkMessages.onboarding(graceSeconds),
                        offline ? NamedTextColor.RED : NamedTextColor.YELLOW));
        long taskId = session.schedule(graceSeconds * 20L, () -> afterGrace(id));
        if (taskId != 0L) {
            pendingKicks.put(id, taskId);
        }
    }

    /** Cancels a pending grace kick for the player (quit / re-enforce). */
    public void cancelPending(UUID id) {
        if (id == null) {
            return;
        }
        Long taskId = pendingKicks.remove(id);
        if (taskId != null) {
            session.cancel(taskId);
        }
    }

    boolean hasPending(UUID id) {
        return id != null && pendingKicks.containsKey(id);
    }

    int pendingCount() {
        return pendingKicks.size();
    }

    private void afterGrace(UUID id) {
        pendingKicks.remove(id);
        if (!session.isOnline(id)) {
            return;
        }
        if (gate.evaluate(id) == DiscordLinkGate.Decision.ALLOW) {
            session.send(id, Component.text(LinkMessages.COMPLETED, NamedTextColor.GREEN));
            identityAdopt.adoptFor(id);
            return;
        }
        logger.warning("Kicking unlinked player after grace: " + id);
        session.kick(id, Component.text(LinkMessages.KICK_REQUIRED, NamedTextColor.RED));
    }

    private static final class BukkitSession implements Session {
        private final Plugin plugin;

        private BukkitSession(Plugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean isOnline(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public void send(UUID playerId, Component message) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                player.sendMessage(message);
            }
        }

        @Override
        public void kick(UUID playerId, Component message) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null) {
                player.kick(message);
            }
        }

        @Override
        public long schedule(long delayTicks, Runnable task) {
            return Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks).getTaskId();
        }

        @Override
        public void cancel(long taskId) {
            Bukkit.getScheduler().cancelTask((int) taskId);
        }
    }
}
