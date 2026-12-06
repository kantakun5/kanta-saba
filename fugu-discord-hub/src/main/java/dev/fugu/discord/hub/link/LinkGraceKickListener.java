package dev.fugu.discord.hub.link;

import dev.fugu.discord.hub.HubTexts;
import dev.fugu.discord.hub.identity.IdentityAdoptJoinListener;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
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
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Allows join so players can run {@code /discord link}, then kicks if still unlinked after grace.
 */
public final class LinkGraceKickListener implements Listener {
    @FunctionalInterface
    interface DelayedTaskScheduler {
        Runnable scheduleLater(Runnable task, long delayTicks);
    }

    private final Plugin plugin;
    private final Logger logger;
    private final DiscordLinkGate gate;
    private final int graceSeconds;
    private final IdentityAdoptJoinListener identityAdopt;
    private final Function<UUID, Player> playerLookup;
    private final DelayedTaskScheduler customScheduler;
    private final ConcurrentHashMap<UUID, Runnable> scheduled = new ConcurrentHashMap<>();

    public LinkGraceKickListener(
            Plugin plugin,
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt) {
        this(
                Objects.requireNonNull(plugin),
                logger,
                gate,
                graceSeconds,
                identityAdopt,
                Bukkit::getPlayer,
                null,
                true);
    }

    LinkGraceKickListener(
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt) {
        this(null, logger, gate, graceSeconds, identityAdopt, id -> null, null, false);
    }

    LinkGraceKickListener(
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt,
            Function<UUID, Player> playerLookup,
            DelayedTaskScheduler customScheduler) {
        this(
                null,
                logger,
                gate,
                graceSeconds,
                identityAdopt,
                Objects.requireNonNull(playerLookup),
                Objects.requireNonNull(customScheduler),
                false);
    }

    private LinkGraceKickListener(
            Plugin plugin,
            Logger logger,
            DiscordLinkGate gate,
            int graceSeconds,
            IdentityAdoptJoinListener identityAdopt,
            Function<UUID, Player> playerLookup,
            DelayedTaskScheduler customScheduler,
            boolean requirePlugin) {
        this.plugin = requirePlugin ? Objects.requireNonNull(plugin) : null;
        this.logger = Objects.requireNonNull(logger);
        this.gate = Objects.requireNonNull(gate);
        this.graceSeconds = Math.max(15, graceSeconds);
        this.identityAdopt = Objects.requireNonNull(identityAdopt);
        this.playerLookup = Objects.requireNonNull(playerLookup);
        this.customScheduler = customScheduler;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onJoin(PlayerJoinEvent event) {
        evaluateOnline(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (event == null || event.getPlayer() == null) {
            return;
        }
        UUID id = event.getPlayer().getUniqueId();
        Runnable cancelHandle = scheduled.remove(id);
        if (cancelHandle != null) {
            cancelHandle.run();
        }
    }

    public void evaluateOnline(Player player) {
        if (player == null || !player.isOnline()) {
            return;
        }
        UUID id = player.getUniqueId();
        scheduleGrace(
                id,
                () ->
                        player.sendMessage(
                                Component.text(
                                        HubTexts.linkGraceNotice(graceSeconds),
                                        NamedTextColor.YELLOW)),
                () -> runGraceTimeout(id),
                this::scheduleLater);
    }

    void evaluateOnline(
            UUID id,
            BooleanSupplier onlineCheck,
            Runnable sendNotice,
            Runnable onLinked,
            Runnable onKick,
            BiConsumer<Runnable, Long> scheduler) {
        evaluateOnlineWithCancel(
                id,
                onlineCheck,
                sendNotice,
                onLinked,
                onKick,
                (task, delayTicks) -> {
                    scheduler.accept(task, delayTicks);
                    return () -> {};
                });
    }

    void evaluateOnlineWithCancel(
            UUID id,
            BooleanSupplier onlineCheck,
            Runnable sendNotice,
            Runnable onLinked,
            Runnable onKick,
            BiFunction<Runnable, Long, Runnable> scheduler) {
        if (id == null || !onlineCheck.getAsBoolean()) {
            return;
        }
        scheduleGrace(
                id,
                sendNotice,
                () -> {
                    if (!onlineCheck.getAsBoolean()) {
                        return;
                    }
                    if (gate.evaluate(id) == DiscordLinkGate.Decision.ALLOW) {
                        onLinked.run();
                        return;
                    }
                    logger.warning("Kicking unlinked player after grace: " + id);
                    onKick.run();
                },
                scheduler);
    }

    private void scheduleGrace(
            UUID id,
            Runnable sendNotice,
            Runnable timeoutAction,
            BiFunction<Runnable, Long, Runnable> scheduler) {
        if (id == null || gate.evaluate(id) == DiscordLinkGate.Decision.ALLOW) {
            return;
        }
        ScheduledGrace slot = new ScheduledGrace();
        if (scheduled.putIfAbsent(id, slot) != null) {
            return;
        }
        try {
            sendNotice.run();
            Runnable cancelHandle =
                    scheduler.apply(
                            () -> {
                                try {
                                    timeoutAction.run();
                                } finally {
                                    scheduled.remove(id, slot);
                                }
                            },
                            graceSeconds * 20L);
            if (cancelHandle == null) {
                scheduled.remove(id, slot);
                return;
            }
            slot.attach(cancelHandle);
        } catch (RuntimeException ex) {
            scheduled.remove(id, slot);
            throw ex;
        }
    }

    private void runGraceTimeout(UUID id) {
        Player current = playerLookup.apply(id);
        if (current == null || !current.isOnline()) {
            return;
        }
        if (gate.evaluate(id) == DiscordLinkGate.Decision.ALLOW) {
            current.sendMessage(Component.text(HubTexts.LINK_OK, NamedTextColor.GREEN));
            identityAdopt.adoptFor(current);
            return;
        }
        logger.warning("Kicking unlinked player after grace: " + id);
        current.kick(Component.text(HubTexts.LINK_KICK, NamedTextColor.RED));
    }

    private Runnable scheduleLater(Runnable task, long delayTicks) {
        if (customScheduler != null) {
            return customScheduler.scheduleLater(task, delayTicks);
        }
        if (plugin == null || !plugin.isEnabled()) {
            return null;
        }
        try {
            BukkitTask bukkitTask = Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
            return bukkitTask::cancel;
        } catch (IllegalPluginAccessException ignored) {
            return null;
        }
    }

    boolean isScheduled(UUID id) {
        return id != null && scheduled.containsKey(id);
    }

    private static final class ScheduledGrace implements Runnable {
        private Runnable cancelHandle;
        private boolean cancelled;

        void attach(Runnable handle) {
            if (handle == null) {
                return;
            }
            boolean cancelNow;
            synchronized (this) {
                this.cancelHandle = handle;
                cancelNow = this.cancelled;
            }
            if (cancelNow) {
                handle.run();
            }
        }

        @Override
        public void run() {
            Runnable handle;
            synchronized (this) {
                if (cancelled) {
                    return;
                }
                cancelled = true;
                handle = this.cancelHandle;
            }
            if (handle != null) {
                handle.run();
            }
        }
    }
}
