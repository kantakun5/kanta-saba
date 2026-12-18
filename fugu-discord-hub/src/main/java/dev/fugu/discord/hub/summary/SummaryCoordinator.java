package dev.fugu.discord.hub.summary;

import dev.fugu.api.onboarding.JoinDigestGate;
import dev.fugu.discord.hub.HubTexts;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;

/** Join delay, quit stamp, and {@code /matome}. Model work stays off the main thread. */
public final class SummaryCoordinator implements Listener {
    private final JavaPlugin plugin;
    private final AbsenceTracker absence;
    private final ChatSummaryService service;
    private final SummaryLimits limits;

    public SummaryCoordinator(
            JavaPlugin plugin,
            AbsenceTracker absence,
            ChatSummaryService service,
            SummaryLimits limits) {
        this.plugin = plugin;
        this.absence = absence;
        this.service = service;
        this.limits = limits;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        absence.markQuit(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID playerId = player.getUniqueId();
        if (isSuppressedByDigest(playerId)) {
            // B-239: the 6h+ return digest owns this join notification; manual /matome is unaffected.
            return;
        }
        Long lastQuit = absence.lastQuit(playerId);
        long delayTicks = Math.max(1L, limits.delaySeconds() * 20L);
        runLater(
                () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    deliver(player, service.auto(playerId, lastQuit));
                },
                delayTicks);
    }

    public void matome(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(HubTexts.PLAYERS_ONLY);
            return;
        }
        ChatSummaryService.Manual manual =
                service.manual(player.getUniqueId(), absence.lastQuit(player.getUniqueId()));
        if (manual.announceWorking()) {
            player.sendMessage(HubTexts.SUMMARY_WORKING);
        }
        deliver(player, manual.future());
    }

    /** Gate verdict for a player: missing/failing gate means legacy delivery proceeds. */
    static boolean shouldSuppress(JoinDigestGate gate, UUID playerId) {
        if (gate == null || playerId == null) {
            return false;
        }
        try {
            return gate.suppressesLegacyJoinDelivery(playerId);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private boolean isSuppressedByDigest(UUID playerId) {
        JoinDigestGate gate;
        try {
            gate = Bukkit.getServicesManager().load(JoinDigestGate.class);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
        return shouldSuppress(gate, playerId);
    }

    private void deliver(Player player, CompletableFuture<ChatSummaryService.Answer> future) {
        future.whenComplete(
                (answer, error) -> {
                    Runnable send =
                            () -> {
                                if (!player.isOnline()) {
                                    return;
                                }
                                if (error != null || answer == null) {
                                    player.sendMessage(HubTexts.SUMMARY_FAIL);
                                    return;
                                }
                                switch (answer) {
                                    case ChatSummaryService.Lines lines -> {
                                        for (String line : lines.lines()) {
                                            player.sendMessage(line);
                                        }
                                    }
                                    case ChatSummaryService.Note note -> player.sendMessage(note.text());
                                    case ChatSummaryService.Silent ignored -> {}
                                }
                            };
                    if (Bukkit.isPrimaryThread()) {
                        send.run();
                    } else {
                        runSync(send);
                    }
                });
    }

    private void runSync(Runnable task) {
        if (plugin == null || !plugin.isEnabled() || task == null) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (IllegalPluginAccessException ignored) {
        }
    }

    private void runLater(Runnable task, long delayTicks) {
        if (plugin == null || !plugin.isEnabled() || task == null) {
            return;
        }
        try {
            Bukkit.getScheduler().runTaskLater(plugin, task, delayTicks);
        } catch (IllegalPluginAccessException ignored) {
        }
    }
}
