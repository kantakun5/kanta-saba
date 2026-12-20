package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * Q-18 PeriodicAnnouncements (B-243a §3.1): broadcasts the configured MiniMessage array in
 * order at the configured interval (default 15 minutes). Empty arrays and zero-online rounds
 * are skipped without registering anything; {@link #restart()} cancels the old task before
 * registering exactly one new task, so reloads never duplicate the timer. Unparsable messages
 * are skipped with a warning and never reach players.
 */
public final class PeriodicAnnouncementsFeature {

    public static final long TICKS_PER_MINUTE = 60L * 20L;

    /** Next index after delivering {@code current} (pure; empty list stays 0). */
    public static int nextIndex(int current, int size) {
        if (size <= 0) {
            return 0;
        }
        int normalized = Math.floorMod(current, size);
        return (normalized + 1) % size;
    }

    public static String messageAt(List<String> messages, int index) {
        if (messages == null || messages.isEmpty()) {
            return null;
        }
        return messages.get(Math.floorMod(index, messages.size()));
    }

    public static long intervalTicks(int intervalMinutes) {
        return Math.max(1, intervalMinutes) * TICKS_PER_MINUTE;
    }

    private final Plugin plugin;
    private final Supplier<QolConfig> configSupplier;
    private final BooleanSupplier intakeOpenSupplier;
    private BukkitTask task;
    private int index;

    public PeriodicAnnouncementsFeature(Plugin plugin, Supplier<QolConfig> configSupplier) {
        this(plugin, configSupplier, () -> true);
    }

    /** Intake-supplying variant: scheduling and broadcast both require an open intake. */
    public PeriodicAnnouncementsFeature(
            Plugin plugin, Supplier<QolConfig> configSupplier, BooleanSupplier intakeOpenSupplier) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    /** Cancels any previous task first, then registers exactly one periodic task (if configured). */
    public synchronized void restart() {
        stop();
        if (!LightFeatureSupport.isIntakeOpen(intakeOpenSupplier)) {
            return; // intake closed: no timer is (re)registered
        }
        QolConfig cfg = LightFeatureSupport.config(configSupplier);
        if (!cfg.featureEnabled(QolConfig.Feature.Q18_PERIODIC_ANNOUNCEMENTS)) {
            return;
        }
        if (cfg.announcementMessages().isEmpty()) {
            return;
        }
        long period = intervalTicks(cfg.announcementIntervalMinutes());
        try {
            task = Bukkit.getScheduler().runTaskTimer(plugin, () -> broadcastNext(), period, period);
        } catch (RuntimeException ex) {
            task = null;
            plugin.getLogger().warning("Q-18 定期連絡タスクの登録に失敗しました: " + ex.getMessage());
        }
    }

    public synchronized void stop() {
        if (task != null) {
            try {
                task.cancel();
            } catch (RuntimeException ignored) {
                // already gone
            }
            task = null;
        }
    }

    public synchronized boolean isScheduled() {
        return task != null && !task.isCancelled();
    }

    synchronized int currentIndex() {
        return index;
    }

    /** One broadcast round (also directly callable by tests through a fake scheduler-free path). */
    void broadcastNext() {
        broadcastNext(Bukkit.getOnlinePlayers());
    }

    void broadcastNext(java.util.Collection<? extends Player> onlinePlayers) {
        if (!LightFeatureSupport.isIntakeOpen(intakeOpenSupplier)) {
            return; // intake closed since scheduling: skip without consuming the message
        }
        QolConfig cfg = LightFeatureSupport.config(configSupplier);
        List<String> messages = cfg.announcementMessages();
        if (messages.isEmpty()) {
            return;
        }
        if (onlinePlayers == null || onlinePlayers.isEmpty()) {
            return; // 0 players: skip without consuming the message
        }
        String raw;
        synchronized (this) {
            raw = messageAt(messages, index);
            index = nextIndex(index, messages.size());
        }
        if (raw == null) {
            return;
        }
        var component = tryParse(raw);
        if (component == null) {
            return; // warned inside tryParse; message skipped
        }
        for (Player player : onlinePlayers) {
            try {
                player.sendMessage(component);
            } catch (RuntimeException ignored) {
                // One player's failure never blocks the rest.
            }
        }
    }

    private net.kyori.adventure.text.Component tryParse(String raw) {
        try {
            return MiniMessage.miniMessage().deserialize(raw);
        } catch (RuntimeException ex) {
            try {
                plugin.getLogger().warning("Q-18 定期連絡メッセージのパースに失敗したためスキップします: " + ex.getMessage());
            } catch (RuntimeException ignored) {
                // logger unavailable in tests
            }
            return null;
        }
    }
}
