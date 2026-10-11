package dev.fugu.playerux;

import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

/** PDC keys for stored gear and for items that must never be saved as gear. */
public final class PetGearKeys {
    public final NamespacedKey head;
    public final NamespacedKey chest;
    public final NamespacedKey legs;
    public final NamespacedKey weapon;
    public final NamespacedKey visual;
    public final NamespacedKey ui;
    public final NamespacedKey chrome;

    public PetGearKeys(Plugin plugin) {
        this.head = new NamespacedKey(plugin, "pet_gear_head");
        this.chest = new NamespacedKey(plugin, "pet_gear_chest");
        this.legs = new NamespacedKey(plugin, "pet_gear_legs");
        this.weapon = new NamespacedKey(plugin, "pet_gear_weapon");
        this.visual = new NamespacedKey(plugin, "pet_gear_visual");
        this.ui = new NamespacedKey(plugin, "pet_gear_ui");
        this.chrome = new NamespacedKey(plugin, "pet_gear_chrome");
    }

    public NamespacedKey forSlot(PetGearSlot slot) {
        return switch (slot) {
            case HEAD -> head;
            case CHEST -> chest;
            case LEGS -> legs;
            case WEAPON -> weapon;
        };
    }
}
