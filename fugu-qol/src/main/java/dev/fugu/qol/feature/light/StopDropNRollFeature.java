package dev.fugu.qol.feature.light;

import dev.fugu.qol.QolConfig;
import dev.fugu.qol.store.PlayerPrefsStore;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;

/**
 * Q-20 StopDropNRoll (B-243a §3.1): while burning, either 3 sneak-starts within 3 seconds or
 * at least 270 degrees of accumulated view rotation while sneaking extinguishes the player
 * ({@code setFireTicks(0)} + smoke + sound). Yaw deltas wrap at ±180 degrees. Sneak release,
 * fire end, 3s without input, teleport/death/logout all reset the tracker. No fire immunity:
 * lava or fire blocks re-ignite naturally.
 */
public final class StopDropNRollFeature implements Listener {

    public static final long WINDOW_MS = 3_000L;
    public static final int REQUIRED_SNEAK_STARTS = 3;
    public static final double REQUIRED_ROTATION_DEGREES = 270.0;

    /** Smallest signed yaw delta in {@code (-180, 180]}-style wraparound (pure). */
    public static double wrapDeltaDegrees(double delta) {
        double wrapped = delta % 360.0;
        if (wrapped > 180.0) {
            wrapped -= 360.0;
        } else if (wrapped < -180.0) {
            wrapped += 360.0;
        }
        return wrapped;
    }

    /** Per-player rolling tracker (pure logic, unit-testable without a server). */
    public static final class Tracker {
        private final Deque<Long> sneakStarts = new ArrayDeque<>();
        private double accumulatedDegrees;
        private Float lastYaw;
        private long lastActivityMs = -1L;

        /** Records one sneak-start while burning; {@code true} when the 3-in-3s rule completes. */
        public synchronized boolean onSneakStart(long nowMs, boolean burning) {
            if (!burning) {
                reset();
                return false;
            }
            prune(nowMs);
            sneakStarts.addLast(nowMs);
            lastActivityMs = nowMs;
            return sneakStarts.size() >= REQUIRED_SNEAK_STARTS;
        }

        /**
         * Feeds one view sample. Rotation accumulates only while sneaking and burning; any
         * condition release (not sneaking / not burning / stale) resets the accumulation.
         */
        public synchronized boolean onViewSample(long nowMs, float yawDegrees, boolean sneaking, boolean burning) {
            if (!sneaking || !burning) {
                reset();
                return false;
            }
            if (lastActivityMs >= 0L && nowMs - lastActivityMs > WINDOW_MS) {
                reset();
            }
            prune(nowMs);
            lastActivityMs = nowMs;
            if (lastYaw == null) {
                lastYaw = yawDegrees;
                return false;
            }
            double delta = wrapDeltaDegrees((double) yawDegrees - lastYaw.doubleValue());
            lastYaw = yawDegrees;
            accumulatedDegrees += Math.abs(delta);
            return accumulatedDegrees >= REQUIRED_ROTATION_DEGREES;
        }

        public synchronized void reset() {
            sneakStarts.clear();
            accumulatedDegrees = 0.0;
            lastYaw = null;
            lastActivityMs = -1L;
        }

        private void prune(long nowMs) {
            while (!sneakStarts.isEmpty() && nowMs - sneakStarts.peekFirst() > WINDOW_MS) {
                sneakStarts.pollFirst();
            }
        }

        public synchronized double accumulatedDegrees() {
            return accumulatedDegrees;
        }

        public synchronized int sneakStartCount() {
            return sneakStarts.size();
        }
    }

    private final Supplier<QolConfig> configSupplier;
    private final PlayerPrefsStore prefs;
    private final BooleanSupplier intakeOpenSupplier;
    private final ConcurrentHashMap<UUID, Tracker> trackers = new ConcurrentHashMap<>();

    public StopDropNRollFeature(Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs) {
        this(configSupplier, prefs, () -> true);
    }

    /** Intake-supplying variant: tracking requires an open intake. */
    public StopDropNRollFeature(
            Supplier<QolConfig> configSupplier, PlayerPrefsStore prefs, BooleanSupplier intakeOpenSupplier) {
        this.configSupplier = LightFeatureSupport.requireSupplier(configSupplier);
        this.prefs = prefs;
        this.intakeOpenSupplier = LightFeatureSupport.intakeOrFailClosed(intakeOpenSupplier);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleSneak(PlayerToggleSneakEvent event) {
        Player player = event.getPlayer();
        Tracker tracker = trackers.computeIfAbsent(player.getUniqueId(), ignored -> new Tracker());
        if (!event.isSneaking()) {
            tracker.reset();
            return;
        }
        if (!isActive(player)) {
            tracker.reset();
            return;
        }
        if (tracker.onSneakStart(System.currentTimeMillis(), player.getFireTicks() > 0)) {
            extinguish(player, tracker);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (event.getTo() == null) {
            return;
        }
        float fromYaw = event.getFrom().getYaw();
        float toYaw = event.getTo().getYaw();
        if (Float.compare(fromYaw, toYaw) == 0 && event.getFrom().getPitch() == event.getTo().getPitch()) {
            // Still feed the sample: accumulated rotation only grows on real yaw change, and the
            // burning/sneaking release checks must run even for stationary players.
        }
        Player player = event.getPlayer();
        Tracker tracker = trackers.computeIfAbsent(player.getUniqueId(), ignored -> new Tracker());
        if (!isActive(player)) {
            tracker.reset();
            return;
        }
        boolean triggered =
                tracker.onViewSample(
                        System.currentTimeMillis(), toYaw, player.isSneaking(), player.getFireTicks() > 0);
        if (triggered) {
            extinguish(player, tracker);
        }
    }

    /** Teleports void any in-progress roll progress (yaw continuity is broken by definition). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        resetTracker(event.getPlayer().getUniqueId());
    }

    /** Death voids any in-progress roll progress. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        resetTracker(event.getEntity().getUniqueId());
    }

    /** Logout cleans the tracker up entirely. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        trackers.remove(event.getPlayer().getUniqueId());
    }

    private void resetTracker(UUID playerId) {
        Tracker tracker = trackers.get(playerId);
        if (tracker != null) {
            tracker.reset();
        }
    }

    private boolean isActive(Player player) {
        return LightFeatureSupport.isActive(
                configSupplier,
                prefs,
                QolConfig.Feature.Q20_STOP_DROP_N_ROLL,
                player.getUniqueId(),
                player.getWorld().getName(),
                intakeOpenSupplier);
    }

    private void extinguish(Player player, Tracker tracker) {
        tracker.reset();
        try {
            player.setFireTicks(0);
            player.getWorld().spawnParticle(
                    Particle.SMOKE, player.getLocation().add(0, 1, 0), 24, 0.4, 0.6, 0.4, 0.02);
            player.getWorld().playSound(player.getLocation(), Sound.BLOCK_FIRE_EXTINGUISH, 0.7f, 1.0f);
        } catch (RuntimeException ignored) {
            // Extinguish is best-effort; tracker already reset so it cannot machine-gun retrigger.
        }
    }

    public void forget(UUID playerId) {
        if (playerId != null) {
            trackers.remove(playerId);
        }
    }
}
