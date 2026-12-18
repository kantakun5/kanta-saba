package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabFieldValue;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.paper.companion.CoordinateShareBridge;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Builds the TAB snapshot on the Bukkit main thread once per interval and publishes it through an
 * {@link AtomicReference}. Everything a placeholder reads is already in memory, so an async
 * PlaceholderAPI call never touches {@code Bukkit.getPlayer}, a world, or an inventory.
 *
 * <p>Coordinate rules live in {@link TabCoordinatePolicy}. This class only gathers the Bukkit
 * facts (spectator, invisibility / vanish metadata, environment, configured world allow-list,
 * player preferences) and formats them.
 */
public final class TabSnapshotService implements TabSnapshotView {
    private final JavaPlugin plugin;
    private final CoordinateShareBridge coordinates;
    private final Set<String> visibleWorlds;
    private final Set<String> configuredWorlds;
    private final long ttlMs;
    private final long intervalTicks;
    private final AtomicReference<TabSnapshot> current = new AtomicReference<>(TabSnapshot.EMPTY);
    private final AtomicLong generation = new AtomicLong();
    private int taskId = -1;
    private volatile boolean running;

    public TabSnapshotService(
            JavaPlugin plugin,
            CoordinateShareBridge coordinates,
            List<String> coordsVisibleWorlds,
            long intervalTicks,
            long ttlMs) {
        this.plugin = plugin;
        this.coordinates = coordinates;
        this.configuredWorlds = normalizeConfiguredWorlds(coordsVisibleWorlds);
        this.visibleWorlds = new LinkedHashSet<>();
        this.ttlMs = Math.max(0L, ttlMs);
        this.intervalTicks = Math.max(1L, intervalTicks);
    }

    /**
     * Resolves the configured allow-list once, warning about unknown or non-NORMAL worlds. Only a
     * NORMAL world that an admin listed by name is visible; custom dimensions stay hidden.
     */
    public void validateWorlds() {
        Set<String> allowed = new LinkedHashSet<>();
        for (String name : configuredWorlds) {
            World world = Bukkit.getWorld(name);
            if (world == null) {
                plugin.getLogger().warning("coords-visible-worlds: unknown world '" + name + "' (hidden)");
                continue;
            }
            if (world.getEnvironment() != World.Environment.NORMAL) {
                plugin.getLogger()
                        .warning(
                                "coords-visible-worlds: '"
                                        + name
                                        + "' is "
                                        + world.getEnvironment()
                                        + ", not NORMAL (hidden)");
                continue;
            }
            allowed.add(world.getName().toLowerCase(Locale.ROOT));
        }
        visibleWorlds.clear();
        visibleWorlds.addAll(allowed);
        plugin.getLogger()
                .info(
                        "TAB coordinates visible worlds="
                                + (allowed.isEmpty() ? "[] (all hidden)" : allowed));
    }

    /**
     * Starts the 1 s main-thread snapshot. {@code afterBuild} runs on the same thread and is used to
     * refresh the Bukkit Services provider list without ever reading it from an async placeholder.
     */
    public void start(Runnable afterBuild) {
        if (running) {
            return;
        }
        running = true;
        taskId =
                Bukkit.getScheduler()
                        .runTaskTimer(
                                plugin,
                                () -> {
                                    try {
                                        publishNow();
                                    } catch (RuntimeException ex) {
                                        plugin.getLogger()
                                                .log(Level.WARNING, "TAB snapshot build failed", ex);
                                    }
                                    if (afterBuild != null) {
                                        try {
                                            afterBuild.run();
                                        } catch (RuntimeException ex) {
                                            plugin.getLogger()
                                                    .log(
                                                            Level.FINE,
                                                            "TAB provider refresh failed",
                                                            ex);
                                        }
                                    }
                                },
                                1L,
                                intervalTicks)
                        .getTaskId();
        plugin.getLogger()
                .info(
                        "TAB snapshot started intervalTicks="
                                + intervalTicks
                                + " ttlMs="
                                + ttlMs);
    }

    public void stop() {
        running = false;
        if (taskId >= 0) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        current.set(TabSnapshot.EMPTY);
        visibleWorlds.clear();
    }

    @Override
    public TabSnapshot snapshot() {
        return current.get();
    }    public long ttlMillis() {
        return ttlMs;
    }

    public Set<String> visibleWorlds() {
        return Set.copyOf(visibleWorlds);
    }

    /** Main thread only. Used by the scheduler, admin commands and tests through the data form. */
    public TabSnapshot publishNow() {
        TabSnapshot next = build(Bukkit.getOnlinePlayers());
        current.set(next);
        return next;
    }

    /** Builds a snapshot from already captured players. Callers must be on the main thread. */
    public TabSnapshot build(Iterable<? extends Player> online) {
        long now = System.currentTimeMillis();
        Map<UUID, TabSnapshot.Row> rows = new HashMap<>();
        for (Player player : online) {
            try {
                TabSnapshot.Row row = row(player, now);
                rows.put(row.playerId(), row);
            } catch (RuntimeException ex) {
                // A single bad player must not drop the whole list; the row is simply absent.
                plugin.getLogger()
                        .log(Level.FINE, "TAB snapshot skipped a player", ex);
            }
        }
        return new TabSnapshot(rows, now, generation.incrementAndGet());
    }

    private TabSnapshot.Row row(Player player, long now) {
        boolean spectator = player.getGameMode() == GameMode.SPECTATOR;
        // TAB vanish state is spectator or an explicit vanish metadata flag. Player#isInvisible is
        // intentionally not read: it is also true for a plain invisibility potion.
        boolean vanished =
                TabVanishState.isVanished(spectator, TabVanishState.hasVanishMetadata(player));
        boolean concealed = TabCoordinatePolicy.concealed(spectator, vanished);
        World world = player.getWorld();
        boolean worldAllowed =
                world.getEnvironment() == World.Environment.NORMAL
                        && visibleWorlds.contains(world.getName().toLowerCase(Locale.ROOT));
        CoordinateShareService.Visibility visibility =
                coordinates == null
                        ? CoordinateShareService.Visibility.HIDDEN
                        : coordinates.service().visibilityOf(player.getUniqueId().toString());
        TabCoordinatePolicy.Mode mode = modeOf(visibility);
        TabFieldValue value =
                TabCoordinatePolicy.evaluate(
                        new TabCoordinatePolicy.Input(
                                spectator,
                                vanished,
                                worldAllowed,
                                mode,
                                world.getName(),
                                player.getLocation().getX(),
                                player.getLocation().getY(),
                                player.getLocation().getZ()),
                        now);
        String publicWorldName =
                publicWorldName(concealed, worldAllowed, mode, world.getName());
        return new TabSnapshot.Row(
                player.getUniqueId(),
                player.getName(),
                concealed,
                value,
                publicWorldName);
    }

    /**
     * The world name fed to the co-op provider. Only a non-concealed player in an allow-listed
     * NORMAL world whose own coordinate visibility is PUBLIC/APPROXIMATE publishes one; HIDDEN and
     * PARTY opt-outs publish no world, so co-op cannot reveal their world.
     */
    static String publicWorldName(
            boolean concealed, boolean worldAllowed, TabCoordinatePolicy.Mode mode, String worldName) {
        return (!concealed && worldAllowed && mode != TabCoordinatePolicy.Mode.HIDDEN)
                ? worldName
                : null;
    }

    static TabCoordinatePolicy.Mode modeOf(CoordinateShareService.Visibility visibility) {
        if (visibility == null) {
            return TabCoordinatePolicy.Mode.HIDDEN;
        }
        return switch (visibility) {
            case PUBLIC -> TabCoordinatePolicy.Mode.PUBLIC;
            case APPROXIMATE -> TabCoordinatePolicy.Mode.APPROXIMATE;
            case HIDDEN, PARTY -> TabCoordinatePolicy.Mode.HIDDEN;
        };
    }

    private static Set<String> normalizeConfiguredWorlds(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null) {
            return out;
        }
        for (String entry : raw) {
            if (entry == null) {
                continue;
            }
            String trimmed = entry.strip();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out;
    }

    /** Snapshot age in ms, or -1 when nothing has been built yet. For /fugu tab status. */
    public long ageMillis(long nowEpochMs) {
        TabSnapshot snap = current.get();
        if (snap.builtAtEpochMs() <= 0) {
            return -1L;
        }
        return Math.max(0L, nowEpochMs - snap.builtAtEpochMs());
    }

    /** Convenience for admin output: ids of visible players in the current snapshot. */
    public List<UUID> onlineIds() {
        return new ArrayList<>(current.get().onlineIds());
    }
}
