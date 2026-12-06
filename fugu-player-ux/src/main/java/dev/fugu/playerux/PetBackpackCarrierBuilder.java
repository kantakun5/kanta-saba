package dev.fugu.playerux;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Spawns and syncs compact non-persistent {@link BlockDisplay}/{@link ItemDisplay} carrier props
 * (5-6 entities max per backpack) as the vanilla client fallback for Pet Backpack mode.
 */
public final class PetBackpackCarrierBuilder {
    public static final String BACKPACK_DISPLAY_TAG = "fugu_pet_backpack_display";

    public static final String STYLE_BONESY_CRATE = "BONESY_CRATE";
    public static final String STYLE_AQUARIUM_TANK = "AQUARIUM_TANK";
    public static final String STYLE_WOVEN_BASKET = "WOVEN_BASKET";
    public static final String STYLE_PERCH_CAGE = "PERCH_CAGE";
    public static final String STYLE_FAIRY_LANTERN = "FAIRY_LANTERN";

    private PetBackpackCarrierBuilder() {}

    /** Maps each supported pet species to its 5-style carrier identifier. */
    public static String carrierStyleFor(EntityType species) {
        if (species == null) {
            return STYLE_BONESY_CRATE;
        }
        return switch (species) {
            case WOLF -> STYLE_BONESY_CRATE;
            case AXOLOTL, TROPICAL_FISH -> STYLE_AQUARIUM_TANK;
            case CAT, FOX -> STYLE_WOVEN_BASKET;
            case PARROT -> STYLE_PERCH_CAGE;
            case ALLAY -> STYLE_FAIRY_LANTERN;
            default -> STYLE_BONESY_CRATE;
        };
    }

    public static boolean isAquariumStyle(EntityType species) {
        return species == EntityType.AXOLOTL || species == EntityType.TROPICAL_FISH;
    }

    public static boolean isBackpackDisplay(Entity entity, PetGearKeys keys) {
        if (!(entity instanceof Display display)) {
            return false;
        }
        if (display.getScoreboardTags().contains(BACKPACK_DISPLAY_TAG)) {
            return true;
        }
        if (keys == null) {
            return false;
        }
        Byte flag = display.getPersistentDataContainer().get(keys.backpackDisplay, PersistentDataType.BYTE);
        return flag != null && flag == (byte) 1;
    }

    public static List<Display> spawnCarrier(
            World world, Location anchor, UUID petId, EntityType species, PetGearKeys keys) {
        return spawnCarrier(world, anchor, petId, species, keys, null);
    }

    public static List<Display> spawnCarrier(
            World world,
            Location anchor,
            UUID petId,
            EntityType species,
            PetGearKeys keys,
            Consumer<Display> preRegister) {
        if (world == null || anchor == null || petId == null || keys == null) {
            return List.of();
        }
        String style = carrierStyleFor(species);
        List<Display> spawned = new ArrayList<>(6);
        switch (style) {
            case STYLE_BONESY_CRATE -> {
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.OAK_PLANKS, 0.0f, -0.06f, 0.0f, 0.56f, 0.08f, 0.48f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.DARK_OAK_PLANKS, 0.0f, 0.02f, -0.21f, 0.56f, 0.28f, 0.06f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.OAK_PLANKS, 0.25f, 0.02f, 0.03f, 0.06f, 0.24f, 0.42f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.OAK_PLANKS, -0.25f, 0.02f, 0.03f, 0.06f, 0.24f, 0.42f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.RED_CARPET, 0.0f, 0.02f, 0.02f, 0.44f, 0.05f, 0.38f));
                spawned.add(spawnItem(world, anchor, petId, keys, preRegister, Material.BONE, 0.30f, 0.14f, 0.0f, 0.28f, 35.0f));
            }
            case STYLE_AQUARIUM_TANK -> {
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.SAND, 0.0f, -0.06f, 0.0f, 0.52f, 0.08f, 0.44f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.BLUE_STAINED_GLASS, 0.0f, 0.02f, 0.0f, 0.46f, 0.38f, 0.38f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.LIGHT_BLUE_STAINED_GLASS, 0.0f, 0.00f, 0.0f, 0.54f, 0.44f, 0.46f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.COPPER_BLOCK, 0.0f, 0.44f, 0.0f, 0.56f, 0.05f, 0.48f));
                spawned.add(spawnItem(world, anchor, petId, keys, preRegister, Material.TUBE_CORAL_FAN, 0.14f, 0.07f, -0.08f, 0.26f, 0.0f));
            }
            case STYLE_WOVEN_BASKET -> {
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.BAMBOO_PLANKS, 0.0f, -0.06f, 0.0f, 0.52f, 0.08f, 0.44f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.SPRUCE_PLANKS, 0.0f, 0.02f, -0.19f, 0.52f, 0.24f, 0.06f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.BAMBOO_PLANKS, 0.23f, 0.02f, 0.03f, 0.06f, 0.20f, 0.38f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.BAMBOO_PLANKS, -0.23f, 0.02f, 0.03f, 0.06f, 0.20f, 0.38f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.WHITE_WOOL, 0.0f, 0.02f, 0.02f, 0.40f, 0.06f, 0.34f));
                Material charm = species == EntityType.FOX ? Material.SWEET_BERRIES : Material.STRING;
                spawned.add(spawnItem(world, anchor, petId, keys, preRegister, charm, -0.28f, 0.13f, 0.0f, 0.24f, 15.0f));
            }
            case STYLE_PERCH_CAGE -> {
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.OAK_PLANKS, 0.0f, -0.05f, 0.0f, 0.46f, 0.07f, 0.42f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.COPPER_BLOCK, 0.19f, 0.02f, 0.0f, 0.06f, 0.44f, 0.06f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.COPPER_BLOCK, -0.19f, 0.02f, 0.0f, 0.06f, 0.44f, 0.06f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.OAK_SLAB, 0.0f, 0.44f, 0.0f, 0.44f, 0.06f, 0.14f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.STRIPPED_OAK_LOG, 0.0f, 0.04f, 0.0f, 0.36f, 0.05f, 0.05f));
            }
            case STYLE_FAIRY_LANTERN -> {
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.IRON_BLOCK, 0.0f, -0.06f, 0.0f, 0.44f, 0.07f, 0.44f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.GOLD_BLOCK, 0.18f, 0.01f, -0.16f, 0.05f, 0.44f, 0.05f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.GOLD_BLOCK, -0.18f, 0.01f, -0.16f, 0.05f, 0.44f, 0.05f));
                spawned.add(spawnBlock(world, anchor, petId, keys, preRegister, Material.IRON_BLOCK, 0.0f, 0.44f, 0.0f, 0.46f, 0.07f, 0.46f));
                spawned.add(spawnItem(world, anchor, petId, keys, preRegister, Material.AMETHYST_CLUSTER, 0.0f, 0.08f, -0.14f, 0.26f, 0.0f));
            }
            default -> {}
        }
        return spawned;
    }

    public static void teleportDisplays(List<Display> displays, Location anchor) {
        if (displays == null || displays.isEmpty() || anchor == null || anchor.getWorld() == null) {
            return;
        }
        for (Display display : displays) {
            if (display != null && display.isValid()) {
                display.teleport(anchor);
            }
        }
    }

    public static void removeDisplays(List<Display> displays) {
        if (displays == null || displays.isEmpty()) {
            return;
        }
        for (Display display : displays) {
            if (display != null && display.isValid()) {
                display.remove();
            }
        }
    }

    public static List<String> displayUuidStrings(List<Display> displays) {
        if (displays == null || displays.isEmpty()) {
            return List.of();
        }
        List<String> uuids = new ArrayList<>(displays.size());
        for (Display display : displays) {
            if (display != null && display.isValid()) {
                uuids.add(display.getUniqueId().toString());
                if (uuids.size() >= PetWireCodec.MAX_BACK_FALLBACK_UUIDS) {
                    break;
                }
            }
        }
        return List.copyOf(uuids);
    }

    public static void spawnAquariumBubbles(Location anchor) {
        if (anchor == null || anchor.getWorld() == null) {
            return;
        }
        anchor.getWorld().spawnParticle(
                Particle.BUBBLE_POP,
                anchor.clone().add(0.0d, 0.24d, 0.0d),
                2,
                0.12d,
                0.14d,
                0.12d,
                0.01d);
    }

    private static BlockDisplay spawnBlock(
            World world,
            Location anchor,
            UUID petId,
            PetGearKeys keys,
            Consumer<Display> preRegister,
            Material blockMaterial,
            float ox,
            float oy,
            float oz,
            float sx,
            float sy,
            float sz) {
        return world.spawn(anchor, BlockDisplay.class, display -> {
            configureCommon(display, petId, keys);
            display.setBlock(Bukkit.createBlockData(blockMaterial));
            display.setTransformation(new Transformation(
                    new Vector3f(ox - sx * 0.5f, oy, oz - sz * 0.5f),
                    new AxisAngle4f(0.0f, 0.0f, 1.0f, 0.0f),
                    new Vector3f(sx, sy, sz),
                    new AxisAngle4f(0.0f, 0.0f, 1.0f, 0.0f)));
            if (preRegister != null) {
                preRegister.accept(display);
            }
        });
    }

    private static ItemDisplay spawnItem(
            World world,
            Location anchor,
            UUID petId,
            PetGearKeys keys,
            Consumer<Display> preRegister,
            Material itemMaterial,
            float ox,
            float oy,
            float oz,
            float scale,
            float tiltDeg) {
        return world.spawn(anchor, ItemDisplay.class, display -> {
            configureCommon(display, petId, keys);
            display.setItemStack(new ItemStack(itemMaterial));
            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.FIXED);
            display.setTransformation(new Transformation(
                    new Vector3f(ox, oy, oz),
                    new AxisAngle4f((float) Math.toRadians(tiltDeg), 0.0f, 0.0f, 1.0f),
                    new Vector3f(scale, scale, scale),
                    new AxisAngle4f(0.0f, 0.0f, 1.0f, 0.0f)));
            if (preRegister != null) {
                preRegister.accept(display);
            }
        });
    }

    private static void configureCommon(Display display, UUID petId, PetGearKeys keys) {
        display.setPersistent(false);
        display.setTeleportDuration(2);
        display.setViewRange(0.75f);
        display.addScoreboardTag(BACKPACK_DISPLAY_TAG);
        PersistentDataContainer pdc = display.getPersistentDataContainer();
        pdc.set(keys.backpackDisplay, PersistentDataType.BYTE, (byte) 1);
        pdc.set(keys.petId, PersistentDataType.STRING, petId.toString());
    }
}
