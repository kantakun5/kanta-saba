package dev.fugu.mob;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * HP labels as TextDisplays shown only to players who can see the mob.
 *
 * <p>Vanilla {@code customNameVisible=true} nametags draw through walls. These
 * holograms use depth testing and per-player {@code showEntity}.
 */
final class HealthNametagService {
    static final String HOLOGRAM_TAG = "fugu_hp_hologram";

    private static final float SCALE = 0.4f;
    private static final long TICK_PERIOD = 4L;

    private final JavaPlugin plugin;
    private final double range;
    private final double fovHalfDeg;
    private final Map<UUID, TextDisplay> holograms = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> shownTo = new ConcurrentHashMap<>();
    private int taskId = -1;

    HealthNametagService(JavaPlugin plugin, MobBridgeConfig config) {
        this.plugin = plugin;
        this.range = config.healthNametagRange();
        this.fovHalfDeg = config.healthNametagFovDegrees();
    }

    void start() {
        if (!plugin.isEnabled()) {
            return;
        }
        for (var world : plugin.getServer().getWorlds()) {
            for (var entity : world.getLivingEntities()) {
                HealthNametag.refreshEntityName(entity);
            }
        }
        taskId =
                plugin.getServer()
                        .getScheduler()
                        .runTaskTimer(plugin, this::tick, TICK_PERIOD, TICK_PERIOD)
                        .getTaskId();
    }

    void shutdown() {
        if (taskId >= 0) {
            plugin.getServer().getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        for (UUID id : Set.copyOf(holograms.keySet())) {
            remove(id);
        }
        holograms.clear();
        shownTo.clear();
    }

    void apply(LivingEntity mob) {
        if (!HealthNametag.isEnemy(mob) || mob.isDead() || !mob.isValid()) {
            remove(mob.getUniqueId());
            return;
        }
        Component label = HealthNametag.labelFor(mob);
        HealthNametag.refreshEntityName(mob, label);
        if (mob.isInvisible()) {
            remove(mob.getUniqueId());
            return;
        }
        TextDisplay display = holograms.get(mob.getUniqueId());
        if (display == null || !display.isValid()) {
            return;
        }
        display.text(label);
        display.teleport(headLocation(mob));
        syncViewers(mob, display);
    }

    void remove(UUID mobId) {
        TextDisplay display = holograms.remove(mobId);
        shownTo.remove(mobId);
        if (display != null && display.isValid()) {
            display.remove();
        }
    }

    private void tick() {
        if (!plugin.isEnabled()) {
            return;
        }
        Map<UUID, LivingEntity> nearbyEnemies = new HashMap<>();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!player.isOnline()) {
                continue;
            }
            for (Entity entity : player.getNearbyEntities(range, range, range)) {
                if (entity instanceof LivingEntity mob
                        && HealthNametag.isEnemy(mob)
                        && mob.isValid()
                        && !mob.isDead()) {
                    nearbyEnemies.put(mob.getUniqueId(), mob);
                }
            }
        }
        for (UUID id : Set.copyOf(holograms.keySet())) {
            if (!nearbyEnemies.containsKey(id)) {
                remove(id);
            }
        }
        for (LivingEntity mob : nearbyEnemies.values()) {
            if (mob.isInvisible()) {
                HealthNametag.refreshEntityName(mob);
                remove(mob.getUniqueId());
                continue;
            }
            Component label = HealthNametag.labelFor(mob);
            HealthNametag.refreshEntityName(mob, label);
            TextDisplay display = upsert(mob, label);
            if (display != null) {
                syncViewers(mob, display);
            }
        }
    }

    private TextDisplay upsert(LivingEntity mob, Component label) {
        TextDisplay display = holograms.get(mob.getUniqueId());
        if (display != null && display.isValid()) {
            display.text(label);
            display.teleport(headLocation(mob));
            return display;
        }
        if (display != null) {
            holograms.remove(mob.getUniqueId());
        }
        Location at = headLocation(mob);
        if (at.getWorld() == null) {
            return null;
        }
        TextDisplay spawned =
                at.getWorld()
                        .spawn(
                                at,
                                TextDisplay.class,
                                d -> {
                                    d.addScoreboardTag(HOLOGRAM_TAG);
                                    d.text(label);
                                    d.setBillboard(Display.Billboard.CENTER);
                                    d.setAlignment(TextDisplay.TextAlignment.CENTER);
                                    d.setViewRange((float) range);
                                    d.setPersistent(false);
                                    d.setInvulnerable(true);
                                    d.setGravity(false);
                                    d.setShadowed(true);
                                    d.setSeeThrough(false);
                                    d.setDefaultBackground(false);
                                    d.setBackgroundColor(Color.fromARGB(96, 0, 0, 0));
                                    d.setLineWidth(160);
                                    d.setTeleportDuration(1);
                                    d.setTransformation(
                                            new Transformation(
                                                    new Vector3f(0f, 0f, 0f),
                                                    new AxisAngle4f(0f, 0f, 1f, 0f),
                                                    new Vector3f(SCALE, SCALE, SCALE),
                                                    new AxisAngle4f(0f, 0f, 1f, 0f)));
                                    try {
                                        d.setVisibleByDefault(false);
                                    } catch (RuntimeException ignored) {
                                        // older Paper
                                    }
                                });
        holograms.put(mob.getUniqueId(), spawned);
        return spawned;
    }

    private void syncViewers(LivingEntity mob, TextDisplay display) {
        Set<UUID> next = new HashSet<>();
        for (Player player : mob.getWorld().getPlayers()) {
            if (!HealthNametagVisibility.canPerceive(player, mob, range, fovHalfDeg)) {
                continue;
            }
            try {
                player.showEntity(plugin, display);
                next.add(player.getUniqueId());
            } catch (RuntimeException ignored) {
                // older Paper: hologram stays globally visible; seeThrough=false still hides through walls
            }
        }
        Set<UUID> prev = shownTo.getOrDefault(mob.getUniqueId(), Set.of());
        for (UUID id : prev) {
            if (next.contains(id)) {
                continue;
            }
            Player player = plugin.getServer().getPlayer(id);
            if (player != null && player.isOnline()) {
                try {
                    player.hideEntity(plugin, display);
                } catch (RuntimeException ignored) {
                    // ignore
                }
            }
        }
        shownTo.put(mob.getUniqueId(), next);
    }

    private static Location headLocation(LivingEntity mob) {
        return mob.getLocation().add(0.0, mob.getHeight() + 0.28, 0.0);
    }
}
