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
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Manages +1.35m spinning ItemDisplay + TextDisplay holograms for active jukeboxes (Req 7 & JB-02).
 * Every display entity is non-persistent (setPersistent(false)), hidden by default, and shown only
 * to non-MOD (vanilla) players via Paper per-player entity visibility APIs.
 * Entities are PDC-tagged with fugu_jb_display=<instanceId> so orphans are cleanly swept on
 * chunk load/unload, startup, shutdown, and /jb admin cleanup.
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
        final Set<UUID> visibleToPlayers = new HashSet<>();
    }

    private final Plugin plugin;
    private final NamespacedKey displayKey;
    private final Map<UUID, HologramPair> active = new HashMap<>();
    private volatile boolean enabled;
    private volatile Predicate<UUID> companionModCheck;
    private Function<UUID, World> worldLookup =
            uuid -> (uuid == null || Bukkit.getServer() == null) ? null : Bukkit.getWorld(uuid);

    public WorldHologramService(Plugin plugin, boolean enabled) {
        this(plugin, enabled, uuid -> false);
    }

    public WorldHologramService(Plugin plugin, boolean enabled, Predicate<UUID> companionModCheck) {
        this.plugin = plugin;
        this.displayKey = plugin != null
                ? new NamespacedKey(plugin, PDC_DISPLAY_KEY)
                : new NamespacedKey("fugujukebox", PDC_DISPLAY_KEY);
        this.enabled = enabled;
        this.companionModCheck = companionModCheck != null ? companionModCheck : uuid -> false;
    }

    public void setCompanionModCheck(Predicate<UUID> companionModCheck) {
        this.companionModCheck = companionModCheck != null ? companionModCheck : uuid -> false;
    }

    void setWorldLookupForTesting(Function<UUID, World> worldLookup) {
        this.worldLookup = worldLookup != null
                ? worldLookup
                : (uuid -> (uuid == null || Bukkit.getServer() == null) ? null : Bukkit.getWorld(uuid));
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
        if (!enabled || session == null || plugin == null) {
            return;
        }
        World world = worldLookup.apply(session.worldUuid());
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
        boolean respawned = false;
        if (pair.itemDisplay == null || !pair.itemDisplay.isValid()
                || !world.equals(pair.itemDisplay.getWorld())) {
            despawnEntity(pair.itemDisplay);
            pair.itemDisplay = spawnDiscItemDisplay(world, itemLoc, session.instanceId());
            respawned = true;
        } else {
            pair.itemDisplay.teleport(itemLoc);
        }

        if (pair.textDisplay == null || !pair.textDisplay.isValid()
                || !world.equals(pair.textDisplay.getWorld())) {
            despawnEntity(pair.textDisplay);
            pair.textDisplay = spawnLabelDisplay(world, textLoc, session.instanceId());
            pair.lastLabel = "";
            respawned = true;
        } else {
            pair.textDisplay.teleport(textLoc);
        }
        if (respawned) {
            pair.visibleToPlayers.clear();
        }

        if (!session.paused()) {
            pair.angleRad = (pair.angleRad + SPIN_STEP_RADIANS) % (float) (Math.PI * 2.0);
        }
        Quaternionf rot = new Quaternionf().rotateY(pair.angleRad);
        if (pair.itemDisplay != null) {
            pair.itemDisplay.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    rot,
                    new Vector3f(0.55f, 0.55f, 0.55f),
                    new Quaternionf()
            ));
        }

        String title = session.displayTitle();
        String artist = session.displayArtist();
        String labelKey = title + "|" + artist + "|" + session.paused();
        if (pair.textDisplay != null && !labelKey.equals(pair.lastLabel)) {
            pair.lastLabel = labelKey;
            String icon = session.paused() ? "⏸ " : "♪ ";
            Component comp = Component.text(icon + truncate(title, 36), NamedTextColor.WHITE);
            if (!artist.isEmpty()) {
                comp = comp.append(Component.newline())
                        .append(Component.text(truncate(artist, 32), NamedTextColor.GRAY));
            }
            pair.textDisplay.text(comp);
        }

        syncVisibilityForPairInWorld(pair, world);
    }

    /**
     * Synchronizes visibility of all active world-space fallback holograms in player's world
     * immediately when a player joins or completes Companion HELLO.
     */
    public void syncVisibilityForPlayer(Player player, boolean hasCompanionMod) {
        if (player == null || plugin == null || active.isEmpty()) {
            return;
        }
        if (Bukkit.getServer() != null && !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        World playerWorld = player.getWorld();
        if (playerId == null || playerWorld == null) {
            return;
        }
        for (HologramPair pair : active.values()) {
            boolean itemMatch = isEntityInWorld(pair.itemDisplay, playerWorld);
            boolean textMatch = isEntityInWorld(pair.textDisplay, playerWorld);
            if (!itemMatch && !textMatch) {
                pair.visibleToPlayers.remove(playerId);
                continue;
            }
            if (hasCompanionMod) {
                if (pair.visibleToPlayers.remove(playerId)) {
                    if (itemMatch) {
                        player.hideEntity(plugin, pair.itemDisplay);
                    }
                    if (textMatch) {
                        player.hideEntity(plugin, pair.textDisplay);
                    }
                }
            } else if (enabled) {
                if (pair.visibleToPlayers.add(playerId)) {
                    if (itemMatch) {
                        player.showEntity(plugin, pair.itemDisplay);
                    }
                    if (textMatch) {
                        player.showEntity(plugin, pair.textDisplay);
                    }
                }
            }
        }
    }

    public void syncVisibilityForPlayers(Collection<? extends Player> players, Predicate<UUID> hasModFn) {
        if (players == null || players.isEmpty() || plugin == null || active.isEmpty()) {
            return;
        }
        for (Player player : players) {
            if (player == null) {
                continue;
            }
            if (Bukkit.getServer() != null && !player.isOnline()) {
                continue;
            }
            boolean hasMod = hasModFn != null && hasModFn.test(player.getUniqueId());
            syncVisibilityForPlayer(player, hasMod);
        }
    }

    /**
     * Cleans up per-player hologram visibility tracking when a player disconnects.
     */
    public void onPlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        for (HologramPair pair : active.values()) {
            pair.visibleToPlayers.remove(playerId);
        }
    }

    private void syncVisibilityForPairInWorld(HologramPair pair, World world) {
        List<Player> players = world.getPlayers();
        if (players == null) {
            return;
        }
        Predicate<UUID> modCheck = this.companionModCheck;
        Set<UUID> presentInWorld = new HashSet<>(players.size());
        for (Player p : players) {
            if (p == null || p.getUniqueId() == null) {
                continue;
            }
            UUID playerId = p.getUniqueId();
            presentInWorld.add(playerId);
            if (modCheck.test(playerId)) {
                if (pair.visibleToPlayers.remove(playerId)) {
                    if (isEntityInWorld(pair.itemDisplay, world)) {
                        p.hideEntity(plugin, pair.itemDisplay);
                    }
                    if (isEntityInWorld(pair.textDisplay, world)) {
                        p.hideEntity(plugin, pair.textDisplay);
                    }
                }
            } else if (pair.visibleToPlayers.add(playerId)) {
                if (isEntityInWorld(pair.itemDisplay, world)) {
                    p.showEntity(plugin, pair.itemDisplay);
                }
                if (isEntityInWorld(pair.textDisplay, world)) {
                    p.showEntity(plugin, pair.textDisplay);
                }
            }
        }
        pair.visibleToPlayers.retainAll(presentInWorld);
    }

    private static boolean isEntityInWorld(Entity entity, World world) {
        return entity != null && entity.isValid() && entity.getWorld() != null && entity.getWorld().equals(world);
    }

    public void remove(UUID instanceId) {
        HologramPair pair = active.remove(instanceId);
        if (pair != null) {
            pair.visibleToPlayers.clear();
            despawnEntity(pair.itemDisplay);
            despawnEntity(pair.textDisplay);
        }
    }

    public void removeAll() {
        for (HologramPair pair : active.values()) {
            pair.visibleToPlayers.clear();
            despawnEntity(pair.itemDisplay);
            despawnEntity(pair.textDisplay);
        }
        active.clear();
    }

    public int sweepOrphans(Set<UUID> validInstanceIds) {
        if (Bukkit.getServer() == null) return 0;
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
        if (Bukkit.getServer() == null) return 0;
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
            e.setVisibleByDefault(false);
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
            e.setVisibleByDefault(false);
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
