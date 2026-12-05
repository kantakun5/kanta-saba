package dev.fugu.combat;

import dev.fugu.combat.core.Rarity;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Identifies skill-forge GUIs and maps GUI slots to virtual storage uid, inventory slot, or reroll index. */
public final class SkillForgeHolder implements InventoryHolder {
    public enum Type {
        LIST,
        DETAIL,
        CONFIRM,
        BULK_CONFIRM,
        CRAFT_ULT_CONFIRM
    }

    public record Target(String uid, int inventorySlot) {
        public boolean isVirtual() {
            return uid != null && !uid.isBlank();
        }
    }

    private final Type type;
    private final Target target;
    private final Rarity bulkMaxRarity;
    private final Map<Integer, Target> guiTargets = new LinkedHashMap<>();
    private final Map<Integer, Integer> rerollIndices = new LinkedHashMap<>();
    private Inventory inventory;

    public SkillForgeHolder(Type type) {
        this(type, new Target(null, -1), null);
    }

    public SkillForgeHolder(Type type, int inventorySlot) {
        this(type, new Target(null, inventorySlot), null);
    }

    public SkillForgeHolder(Type type, Target target) {
        this(type, target, null);
    }

    public SkillForgeHolder(Type type, Rarity bulkMaxRarity) {
        this(type, new Target(null, -1), bulkMaxRarity);
    }

    private SkillForgeHolder(Type type, Target target, Rarity bulkMaxRarity) {
        this.type = type;
        this.target = target == null ? new Target(null, -1) : target;
        this.bulkMaxRarity = bulkMaxRarity;
    }

    public Type type() {
        return type;
    }

    public Target target() {
        return target;
    }

    public Rarity bulkMaxRarity() {
        return bulkMaxRarity;
    }

    public int inventorySlot() {
        return target.inventorySlot();
    }

    public void map(int guiSlot, int inventorySlot) {
        guiTargets.put(guiSlot, new Target(null, inventorySlot));
    }

    public void mapVirtual(int guiSlot, String uid) {
        guiTargets.put(guiSlot, new Target(uid, -1));
    }

    public Target targetFor(int guiSlot) {
        return guiTargets.get(guiSlot);
    }

    public void mapRerollIndex(int guiSlot, int statIndex) {
        rerollIndices.put(guiSlot, statIndex);
    }

    public int rerollIndexFor(int guiSlot) {
        return rerollIndices.getOrDefault(guiSlot, -1);
    }

    public int inventorySlotFor(int guiSlot) {
        Target t = guiTargets.get(guiSlot);
        return t == null ? -1 : t.inventorySlot();
    }

    public void inventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
