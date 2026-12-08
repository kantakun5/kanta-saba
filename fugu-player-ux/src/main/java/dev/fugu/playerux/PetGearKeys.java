package dev.fugu.playerux;

import java.util.function.Function;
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
    public final NamespacedKey backpackBaseScale;
    public final NamespacedKey backpackDisplay;
    public final NamespacedKey bondHealthMod;
    public final NamespacedKey bondSpeedMod;
    public final NamespacedKey affixHealthMod;
    public final NamespacedKey affixKbMod;
    public final NamespacedKey buildHealthMod;
    public final NamespacedKey buildSpeedMod;
    public final NamespacedKey buildKbMod;

    public PetGearKeys(Plugin plugin) {
        this(name -> new NamespacedKey(plugin, name));
    }

    PetGearKeys(String namespace) {
        this(name -> new NamespacedKey(namespace, name));
    }

    private PetGearKeys(Function<String, NamespacedKey> keyFactory) {
        this.head = keyFactory.apply("pet_gear_head");
        this.chest = keyFactory.apply("pet_gear_chest");
        this.legs = keyFactory.apply("pet_gear_legs");
        this.weapon = keyFactory.apply("pet_gear_weapon");
        this.visual = keyFactory.apply("pet_gear_visual");
        this.ui = keyFactory.apply("pet_gear_ui");
        this.chrome = keyFactory.apply("pet_gear_chrome");
        this.petOwner = keyFactory.apply("pet_owner");
        this.petId = keyFactory.apply("pet_id");
        this.reviveShard = keyFactory.apply("pet_revive_shard");
        this.weaponDisplay = keyFactory.apply("pet_weapon_display");
        this.backpackPet = keyFactory.apply("pet_backpack");
        this.backpackBaseScale = keyFactory.apply("pet_backpack_base_scale");
        this.backpackDisplay = keyFactory.apply("pet_backpack_display");
        this.bondHealthMod = keyFactory.apply("pet_bond_health");
        this.bondSpeedMod = keyFactory.apply("pet_bond_speed");
        this.affixHealthMod = keyFactory.apply("pet_affix_health");
        this.affixKbMod = keyFactory.apply("pet_affix_kb");
        this.buildHealthMod = keyFactory.apply("pet_build_health");
        this.buildSpeedMod = keyFactory.apply("pet_build_speed");
        this.buildKbMod = keyFactory.apply("pet_build_kb");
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
