package dev.fugu.playerux;

import java.io.File;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Durable death escrow store (YAML). */
public final class DeathEscrowStore {
    private final JavaPlugin plugin;
    private final File storeFile;
    private final long ttlMs;
    private final ConcurrentHashMap<UUID, DeathEscrow> openByPlayer = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, DeathEscrow> byId = new ConcurrentHashMap<>();

    public DeathEscrowStore(JavaPlugin plugin) {
        this.plugin = plugin;
        this.storeFile = new File(plugin.getDataFolder(), "death-escrow.yml");
        this.ttlMs = Math.max(60_000L, plugin.getConfig().getLong("deathkeep-ttl-ms", 48L * 60L * 60L * 1000L));
        load();
    }

    public Optional<DeathEscrow> openFor(UUID playerId) {
        DeathEscrow escrow = openByPlayer.get(playerId);
        if (escrow == null || !escrow.isOpen()) {
            return Optional.empty();
        }
        return Optional.of(escrow);
    }

    public DeathEscrow create(Player player, Location location, List<ItemStack> items) {
        UUID playerId = player.getUniqueId();
        openFor(playerId).ifPresent(this::dropAllAndClose);
        long now = System.currentTimeMillis();
        UUID id = UUID.randomUUID();
        String worldName = location.getWorld() == null ? "world" : location.getWorld().getName();
        DeathEscrow escrow =
                new DeathEscrow(
                        id,
                        playerId,
                        worldName,
                        location.getX(),
                        location.getY(),
                        location.getZ(),
                        now,
                        now + ttlMs,
                        items,
                        DeathEscrow.Status.OPEN);
        byId.put(id, escrow);
        openByPlayer.put(playerId, escrow);
        saveAsync();
        return escrow;
    }

    /** Pay success: selected already given. Drop the rest. Caller must have trySettle()'d. */
    public void closeAfterPaid(DeathEscrow escrow) {
        escrow.markClosed();
        BagSoftDep.unlockEscrow(escrow.items());
        dropItems(escrow, escrow.unselectedItems());
        if (openByPlayer.get(escrow.playerId()) == escrow) {
            openByPlayer.remove(escrow.playerId());
        }
        saveAsync();
    }

    /** Close / expire / replaced: drop every unpaid item. */
    public void dropAllAndClose(DeathEscrow escrow) {
        if (!escrow.trySettle()) {
            return;
        }
        escrow.markClosed();
        BagSoftDep.unlockEscrow(escrow.items());
        dropItems(escrow, escrow.allItems());
        if (openByPlayer.get(escrow.playerId()) == escrow) {
            openByPlayer.remove(escrow.playerId());
        }
        saveAsync();
    }

    public void finalizeEscrow(DeathEscrow escrow, boolean ignored) {
        dropAllAndClose(escrow);
    }

    public void dropItems(DeathEscrow escrow, List<ItemStack> stacks) {
        World world = resolveWorld(escrow.worldName());
        if (world == null) {
            plugin.getLogger().warning("deathkeep drop skipped — unknown world " + escrow.worldName());
            return;
        }
        Location loc = escrow.toLocation(world);
        PluginTasks.runSync(
                plugin,
                () -> {
                    for (ItemStack stack : stacks) {
                        if (DeathKeepPricing.isEmpty(stack)) {
                            continue;
                        }
                        world.dropItemNaturally(loc, stack.clone());
                    }
                });
    }

    public void expireSweep() {
        long now = System.currentTimeMillis();
        List<DeathEscrow> expired = new ArrayList<>();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() == DeathEscrow.Status.OPEN && now >= escrow.expiresAtMs()) {
                expired.add(escrow);
            }
        }
        for (DeathEscrow escrow : expired) {
            dropAllAndClose(escrow);
        }
    }

    public void saveAsync() {
        PluginTasks.runAsync(plugin, this::saveSync);
    }

    public synchronized void saveSync() {
        YamlConfiguration yaml = new YamlConfiguration();
        for (DeathEscrow escrow : byId.values()) {
            if (escrow.status() != DeathEscrow.Status.OPEN) {
                continue;
            }
            String base = "escrows." + escrow.escrowId();
            yaml.set(base + ".player", escrow.playerId().toString());
            yaml.set(base + ".world", escrow.worldName());
            yaml.set(base + ".x", escrow.x());
            yaml.set(base + ".y", escrow.y());
            yaml.set(base + ".z", escrow.z());
            yaml.set(base + ".created", escrow.createdAtMs());
            yaml.set(base + ".expires", escrow.expiresAtMs());
            yaml.set(base + ".status", escrow.status().name());
            yaml.set(base + ".items-bytes", encodeItems(escrow.items()));
        }
        try {
            if (!plugin.getDataFolder().exists()) {
                plugin.getDataFolder().mkdirs();
            }
            yaml.save(storeFile);
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to save death escrow", ex);
        }
    }

    private void load() {
        if (!storeFile.exists()) {
            return;
        }
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(storeFile);
        ConfigurationSection root = yaml.getConfigurationSection("escrows");
        if (root == null) {
            return;
        }
        for (String idStr : root.getKeys(false)) {
            try {
                UUID id = UUID.fromString(idStr);
                ConfigurationSection sec = root.getConfigurationSection(idStr);
                if (sec == null) {
                    continue;
                }
                UUID playerId = UUID.fromString(sec.getString("player"));
                String world = sec.getString("world", "Overworld");
                double x = sec.getDouble("x");
                double y = sec.getDouble("y");
                double z = sec.getDouble("z");
                long created = sec.getLong("created");
                long expires = sec.getLong("expires");
                DeathEscrow.Status status =
                        DeathEscrow.Status.valueOf(sec.getString("status", "OPEN"));
                List<ItemStack> items = decodeItems(sec);
                DeathEscrow escrow =
                        new DeathEscrow(id, playerId, world, x, y, z, created, expires, items, status);
                byId.put(id, escrow);
                if (escrow.isOpen()) {
                    openByPlayer.put(playerId, escrow);
                }
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "Skipping corrupt escrow " + idStr, ex);
            }
        }
    }

    static List<String> encodeItems(List<ItemStack> items) {
        List<String> encoded = new ArrayList<>();
        for (ItemStack stack : items) {
            if (DeathKeepPricing.isEmpty(stack)) {
                encoded.add("");
                continue;
            }
            encoded.add(Base64.getEncoder().encodeToString(stack.serializeAsBytes()));
        }
        return encoded;
    }

    static List<ItemStack> decodeItems(ConfigurationSection sec) {
        List<ItemStack> items = new ArrayList<>();
        if (sec.contains("items-bytes")) {
            for (String row : sec.getStringList("items-bytes")) {
                if (row == null || row.isBlank()) {
                    items.add(null);
                    continue;
                }
                try {
                    items.add(ItemStack.deserializeBytes(Base64.getDecoder().decode(row)));
                } catch (RuntimeException ex) {
                    items.add(null);
                }
            }
            return items;
        }
        List<?> rawItems = sec.getList("items");
        if (rawItems == null) {
            return items;
        }
        for (Object o : rawItems) {
            if (o == null) {
                items.add(null);
            } else if (o instanceof Map<?, ?> map) {
                @SuppressWarnings("unchecked")
                ItemStack stack = ItemStack.deserialize((Map<String, Object>) map);
                items.add(stack);
            }
        }
        return items;
    }

    private World resolveWorld(String worldName) {
        World named = Bukkit.getWorld(worldName);
        if (named != null) {
            return named;
        }
        for (World world : Bukkit.getWorlds()) {
            if (DeathCoordMessages.worldDisplayName(world).equals(worldName)) {
                return world;
            }
        }
        return null;
    }
}
