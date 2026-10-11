package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Gear lives in the pet entity's persistent data container, one byte array per slot. */
public final class PetGearStore {
    private final JavaPlugin plugin;
    private final PetGearKeys keys;

    public PetGearStore(JavaPlugin plugin, PetGearKeys keys) {
        this.plugin = plugin;
        this.keys = keys;
    }

    public void write(Entity entity, ItemStack[] gear) {
        PersistentDataContainer container = entity.getPersistentDataContainer();
        for (PetGearSlot slot : PetGearSlot.values()) {
            ItemStack stack = gear == null ? null : gear[slot.ordinal()];
            put(container, keys.forSlot(slot), stack);
        }
    }

    public ItemStack[] read(Entity entity) {
        ItemStack[] gear = new ItemStack[PetGearSlot.values().length];
        PersistentDataContainer container = entity.getPersistentDataContainer();
        for (PetGearSlot slot : PetGearSlot.values()) {
            gear[slot.ordinal()] = readRequired(container, keys.forSlot(slot));
        }
        return gear;
    }

    public ItemStack readWeapon(Entity entity) {
        try {
            return readRequired(entity.getPersistentDataContainer(), keys.weapon);
        } catch (IllegalStateException ex) {
            plugin.getLogger().warning("Pet weapon unreadable on " + entity.getUniqueId() + ": " + ex.getMessage());
            return null;
        }
    }

    public boolean hasAny(Entity entity) {
        PersistentDataContainer container = entity.getPersistentDataContainer();
        for (PetGearSlot slot : PetGearSlot.values()) {
            if (container.has(keys.forSlot(slot), PersistentDataType.BYTE_ARRAY)) {
                return true;
            }
        }
        return false;
    }

    public void clear(Entity entity) {
        PersistentDataContainer container = entity.getPersistentDataContainer();
        for (PetGearSlot slot : PetGearSlot.values()) {
            container.remove(keys.forSlot(slot));
        }
    }

    public List<ItemStack> takeAll(Entity entity) {
        List<ItemStack> out = new ArrayList<>();
        PersistentDataContainer container = entity.getPersistentDataContainer();
        for (PetGearSlot slot : PetGearSlot.values()) {
            NamespacedKey key = keys.forSlot(slot);
            try {
                ItemStack stack = readRequired(container, key);
                if (stack != null) {
                    out.add(stack);
                }
            } catch (IllegalStateException ex) {
                plugin.getLogger().warning("Pet gear " + key.getKey() + " unreadable on " + entity.getUniqueId());
            }
            container.remove(key);
        }
        return out;
    }

    private void put(PersistentDataContainer container, NamespacedKey key, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            container.remove(key);
            return;
        }
        container.set(key, PersistentDataType.BYTE_ARRAY, stack.clone().serializeAsBytes());
    }

    private ItemStack readRequired(PersistentDataContainer container, NamespacedKey key) {
        byte[] data = container.get(key, PersistentDataType.BYTE_ARRAY);
        if (data == null || data.length == 0) {
            return null;
        }
        try {
            ItemStack stack = ItemStack.deserializeBytes(data);
            if (stack == null || stack.isEmpty()) {
                return null;
            }
            return stack.clone();
        } catch (RuntimeException ex) {
            throw new IllegalStateException(key.getKey(), ex);
        }
    }
}
