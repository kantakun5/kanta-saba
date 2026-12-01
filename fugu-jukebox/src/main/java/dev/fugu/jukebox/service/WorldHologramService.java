package dev.fugu.jukebox.service;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Manages +1.35m spinning ItemDisplay + TextDisplay holograms for active jukeboxes (Req 7 & JB-02).
 * Every display entity is non-persistent (setPersistent(false)) and PDC-tagged with
 * fugu_jb_display=<instanceId> so orphans are cleanly swept on chunk load/unload, startup, shutdown,
 * and /jb admin cleanup.
 */
public final class WorldHologramService {
    public static final String PDC_DISPLAY_KEY = "fugu_jb_display";
    private static final double ITEM_Y_OFFSET = 1.35;
    private static final double TEXT_Y_OFFSET = 1.85;
    private static final float SPIN_STEP_RADIANS = 0.22f;

    private static final class HologramPair {
        ItemDisplay itemDisplay;
        TextDisplay textDisplay;
        float angleRad;
        String lastLabel = "";
    }

    private final Plugin plugin;
    private final NamespacedKey displayKey;
    private final Map<UUID, HologramPair> active = new HashMap<>();
    private volatile boolean enabled;

    public WorldHologramService(Plugin plugin, boolean enabled) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.displayKey = new NamespacedKey(plugin, PDC_DISPLAY_KEY);
        this.enabled = enabled;
    }

    public NamespacedKey displayKey() {
        return displayKey;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
        if (!enabled) {
            removeAll();
        }
    }

    public void updateForSession(PlaybackSession session) {
        if (!enabled || session == null) {
            return;
        }
        World world = Bukkit.getWorld(session.worldUuid());
        if (world == null) {
            remove(session.instanceId());
            return;
        }
        int chunkX = ((int) Math.floor(session.x())) >> 4;
        int chunkZ = ((int) Math.floor(session.z())) >> 4;
        if (!world.isChunkLoaded(chunkX, chunkZ)) {
            remove(session.instanceId());
            return;
        }

        double baseX = session.mode() == PlaybackSession.Mode.PLACED ? Math.floor(session.x()) + 0.5 : session.x();
        double baseY = session.mode() == PlaybackSession.Mode.PLACED ? Math.floor(session.y()) : session.y();
        double baseZ = session.mode() == PlaybackSession.Mode.PLACED ? Math.floor(session.z()) + 0.5 : session.z();
        Location itemLoc = new Location(world, baseX, baseY + ITEM_Y_OFFSET, baseZ);
        Location textLoc = new Location(world, baseX, baseY + TEXT_Y_OFFSET, baseZ);

        HologramPair pair = active.computeIfAbsent(session.instanceId(), k -> new HologramPair());
        if (pair.itemDisplay == null || !pair.itemDisplay.isValid()
                || !pair.itemDisplay.getWorld().equals(world)) {
            despawnEntity(pair.itemDisplay);
            pair.itemDisplay = spawnDiscItemDisplay(world, itemLoc, session.instanceId());
        } else {
            pair.itemDisplay.teleport(itemLoc);
        }

        if (pair.textDisplay == null || !pair.textDisplay.isValid()
                || !pair.textDisplay.getWorld().equals(world)) {
            despawnEntity(pair.textDisplay);
            pair.textDisplay = spawnLabelDisplay(world, textLoc, session.instanceId());
            pair.lastLabel = "";
        } else {
            pair.textDisplay.teleport(textLoc);
        }

        if (!session.paused()) {
            pair.angleRad = (pair.angleRad + SPIN_STEP_RADIANS) % (float) (Math.PI * 2.0);
        }
        Quaternionf rot = new Quaternionf().rotateY(pair.angleRad);
        pair.itemDisplay.setTransformation(new Transformation(
                new Vector3f(0f, 0f, 0f),
                rot,
                new Vector3f(0.55f, 0.55f, 0.55f),
                new Quaternionf()
        ));

        String title = session.displayTitle();
        String artist = session.displayArtist();
        String labelKey = title + "|" + artist + "|" + session.paused();
        if (!labelKey.equals(pair.lastLabel)) {
            pair.lastLabel = labelKey;
            String icon = session.paused() ? "⏸ " : "♪ ";
            Component comp = Component.text(icon + truncate(title, 36), NamedTextColor.WHITE);
            if (!artist.isEmpty()) {
                comp = comp.append(Component.newline())
                        .append(Component.text(truncate(artist, 32), NamedTextColor.GRAY));
            }
            pair.textDisplay.text(comp);
        }
    }

    public void remove(UUID instanceId) {
        HologramPair pair = active.remove(instanceId);
        if (pair != null) {
            despawnEntity(pair.itemDisplay);
            despawnEntity(pair.textDisplay);
        }
    }

    public void removeAll() {
        for (HologramPair pair : active.values()) {
            despawnEntity(pair.itemDisplay);
            despawnEntity(pair.textDisplay);
        }
        active.clear();
    }

    public int sweepOrphans(Set<UUID> validInstanceIds) {
        Set<UUID> keep = validInstanceIds == null ? Set.of() : validInstanceIds;
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class)) {
                removed += sweepIfOrphan(entity, keep) ? 1 : 0;
            }
        }
        return removed;
    }

    public int sweepChunkOrphans(Chunk chunk, Set<UUID> validInstanceIds) {
        if (chunk == null) return 0;
        Set<UUID> keep = validInstanceIds == null ? Set.of() : validInstanceIds;
        int removed = 0;
        for (Entity entity : chunk.getEntities()) {
            if (entity instanceof ItemDisplay || entity instanceof TextDisplay) {
                if (sweepIfOrphan(entity, keep)) {
                    removed++;
                }
            }
        }
        return removed;
    }

    private boolean sweepIfOrphan(Entity entity, Set<UUID> validInstanceIds) {
        String raw = entity.getPersistentDataContainer().get(displayKey, PersistentDataType.STRING);
        if (raw == null) {
            return false;
        }
        UUID instId;
        try {
            instId = UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            entity.remove();
            return true;
        }
        if (!validInstanceIds.contains(instId)) {
            entity.remove();
            return true;
        }
        // Also check if it's not one of our tracked entities (e.g. duplicate from prior run)
        HologramPair pair = active.get(instId);
        if (pair != null && (entity.equals(pair.itemDisplay) || entity.equals(pair.textDisplay))) {
            return false;
        }
        // Keep backpack back displays only if BackpackService tracks them (handled by validInstanceIds + suffix)
        return false;
    }

    public int forceCleanupAllTaggedDisplays() {
        removeAll();
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class)) {
                if (entity.getPersistentDataContainer().has(displayKey, PersistentDataType.STRING)) {
                    entity.remove();
                    removed++;
                }
            }
        }
        return removed;
    }

    public Set<UUID> activeHologramInstanceIds() {
        return new HashSet<>(active.keySet());
    }

    private ItemDisplay spawnDiscItemDisplay(World world, Location loc, UUID instanceId) {
        return world.spawn(loc, ItemDisplay.class, e -> {
            e.setItemStack(new ItemStack(Material.MUSIC_DISC_OTHERSIDE));
            e.setBillboard(Display.Billboard.FIXED);
            e.setPersistent(false);
            e.setInvulnerable(true);
            e.setInterpolationDuration(2);
            e.setTeleportDuration(2);
            e.getPersistentDataContainer().set(displayKey, PersistentDataType.STRING, instanceId.toString());
        });
    }

    private TextDisplay spawnLabelDisplay(World world, Location loc, UUID instanceId) {
        return world.spawn(loc, TextDisplay.class, e -> {
            e.setBillboard(Display.Billboard.CENTER);
            e.setPersistent(false);
            e.setInvulnerable(true);
            e.setSeeThrough(false);
            e.setShadowed(true);
            e.setBackgroundColor(Color.fromARGB(160, 20, 20, 24));
            e.setTeleportDuration(2);
            e.getPersistentDataContainer().set(displayKey, PersistentDataType.STRING, instanceId.toString());
        });
    }

    private static void despawnEntity(Entity e) {
        if (e != null && e.isValid()) {
            e.remove();
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
