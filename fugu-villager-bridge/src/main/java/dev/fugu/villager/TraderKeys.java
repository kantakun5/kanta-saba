package dev.fugu.villager;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Persistent tags on fixed-trader villagers. */
public final class TraderKeys {
    private final NamespacedKey traderId;
    private final NamespacedKey restockDay;

    public TraderKeys(JavaPlugin plugin) {
        this(new NamespacedKey(plugin, "trader_id"), new NamespacedKey(plugin, "trader_restock_day"));
    }

    TraderKeys(NamespacedKey traderId, NamespacedKey restockDay) {
        this.traderId = traderId;
        this.restockDay = restockDay;
    }

    public String traderId(Entity entity) {
        return read(entity, traderId);
    }

    public void traderId(Entity entity, String value) {
        write(entity, traderId, value);
    }

    public String restockDay(Entity entity) {
        return read(entity, restockDay);
    }

    public void restockDay(Entity entity, String value) {
        write(entity, restockDay, value);
    }

    private String read(Entity entity, NamespacedKey key) {
        if (entity == null) {
            return null;
        }
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        return pdc.get(key, PersistentDataType.STRING);
    }

    private void write(Entity entity, NamespacedKey key, String value) {
        if (entity == null || value == null) {
            return;
        }
        entity.getPersistentDataContainer().set(key, PersistentDataType.STRING, value);
    }
}
