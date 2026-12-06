package dev.fugu.playerux;

import org.bukkit.NamespacedKey;
import org.bukkit.plugin.Plugin;

/** PDC keys for stored pet gear, UI chrome, contract ownership, Soul Sanctuary, and RPG modifiers. */
public final class PetGearKeys {
    public final NamespacedKey head;
    public final NamespacedKey chest;
    public final NamespacedKey legs;
    public final NamespacedKey weapon;
    public final NamespacedKey visual;
    public final NamespacedKey ui;
    public final NamespacedKey chrome;
    public final NamespacedKey petOwner;
    public final NamespacedKey petId;
    public final NamespacedKey reviveShard;
    public final NamespacedKey weaponDisplay;
    public final NamespacedKey backpackPet;
    public final NamespacedKey bondHealthMod;
    public final NamespacedKey bondSpeedMod;
    public final NamespacedKey affixHealthMod;
    public final NamespacedKey affixKbMod;

    public PetGearKeys(Plugin plugin) {
        this.head = new NamespacedKey(plugin, "pet_gear_head");
        this.chest = new NamespacedKey(plugin, "pet_gear_chest");
        this.legs = new NamespacedKey(plugin, "pet_gear_legs");
        this.weapon = new NamespacedKey(plugin, "pet_gear_weapon");
        this.visual = new NamespacedKey(plugin, "pet_gear_visual");
        this.ui = new NamespacedKey(plugin, "pet_gear_ui");
        this.chrome = new NamespacedKey(plugin, "pet_gear_chrome");
        this.petOwner = new NamespacedKey(plugin, "pet_owner");
        this.petId = new NamespacedKey(plugin, "pet_id");
        this.reviveShard = new NamespacedKey(plugin, "pet_revive_shard");
        this.weaponDisplay = new NamespacedKey(plugin, "pet_weapon_display");
        this.backpackPet = new NamespacedKey(plugin, "pet_backpack");
        this.bondHealthMod = new NamespacedKey(plugin, "pet_bond_health");
        this.bondSpeedMod = new NamespacedKey(plugin, "pet_bond_speed");
        this.affixHealthMod = new NamespacedKey(plugin, "pet_affix_health");
        this.affixKbMod = new NamespacedKey(plugin, "pet_affix_kb");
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
