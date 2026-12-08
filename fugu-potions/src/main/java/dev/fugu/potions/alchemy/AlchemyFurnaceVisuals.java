package dev.fugu.potions.alchemy;

import dev.fugu.potions.alchemy.AlchemyCauldronStore.FurnaceRecord;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.BlockPos;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Facing;
import dev.fugu.potions.alchemy.AlchemyFurnaceGeometry.Vec3;
import java.util.Objects; 
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionType;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Manages all non-persistent Display and Interaction entities for a single 2x2 Forbidden Alchemy Furnace.
 * Follows the MC 26.2 ItemDisplayRenderer Y-180 deg convention ({@code facing.opposite().yawDegrees()}).
 */
public final class AlchemyFurnaceVisuals {
    public static final String NAMESPACE = "fugu_potions";
    public static final NamespacedKey KEY_CAULDRON_FX = new NamespacedKey(NAMESPACE, "cauldron_fx");
    public static final NamespacedKey KEY_FURNACE_ID = new NamespacedKey(NAMESPACE, "furnace_id");
    public static final NamespacedKey KEY_PART = new NamespacedKey(NAMESPACE, "furnace_part");

    public static final NamespacedKey MODEL_BODY = new NamespacedKey(NAMESPACE, "alchemy_furnace_body");
    public static final NamespacedKey MODEL_LIQUID = new NamespacedKey(NAMESPACE, "alchemy_furnace_liquid");
    public static final NamespacedKey MODEL_FLAME = new NamespacedKey(NAMESPACE, "alchemy_furnace_flame");
    public static final NamespacedKey MODEL_LADLE = new NamespacedKey(NAMESPACE, "alchemy_ladle");

    public static final int DEFAULT_LIQUID_RGB = 0x4A2E7A;
    public static final float LADLE_SCALE = 0.60f;
    public static final float HOLOGRAM_SCALE = 0.58f;
    public static final int HOLOGRAM_LINE_WIDTH = 240;

    private static final Color HOLOGRAM_BG_COLOR = Color.fromARGB(165, 20, 14, 28);
    private static final Vector3f ZERO_VEC = new Vector3f(0f, 0f, 0f);
    private static final Vector3f UNIT_SCALE = new Vector3f(1f, 1f, 1f);
    private static final Vector3f LADLE_SCALE_VEC = new Vector3f(LADLE_SCALE, LADLE_SCALE, LADLE_SCALE);
    private static final Vector3f HOLOGRAM_SCALE_VEC = new Vector3f(HOLOGRAM_SCALE, HOLOGRAM_SCALE, HOLOGRAM_SCALE);
    private static final Quaternionf IDENTITY_QUAT = new Quaternionf();
    private static final Quaternionf LADLE_TILT_QUAT =
            new Quaternionf().rotateZ((float) Math.toRadians(14.0d)).rotateX((float) Math.toRadians(-10.0d));

    private final FurnaceRecord record;
    private ItemDisplay bodyDisplay;
    private ItemDisplay liquidDisplay;
    private ItemDisplay flameDisplay;
    private ItemDisplay ladleDisplay;
    private Interaction hitbox;
    private TextDisplay hologram;
    private int currentLiquidRgb = DEFAULT_LIQUID_RGB;

    public AlchemyFurnaceVisuals(FurnaceRecord record) {
        this.record = Objects.requireNonNull(record, "record");
    }

    public String furnaceId() {
        return record.id();
    }

    public FurnaceRecord record() {
        return record;
    }

    public int currentLiquidRgb() {
        return currentLiquidRgb;
    }

    public boolean isValid() {
        return bodyDisplay != null && bodyDisplay.isValid()
                && liquidDisplay != null && liquidDisplay.isValid()
                && flameDisplay != null && flameDisplay.isValid()
                && hitbox != null && hitbox.isValid();
    }

    public boolean isTrackedEntityUuid(UUID uuid) {
        if (uuid == null) {
            return false;
        }
        return (bodyDisplay != null && uuid.equals(bodyDisplay.getUniqueId()))
                || (liquidDisplay != null && uuid.equals(liquidDisplay.getUniqueId()))
                || (flameDisplay != null && uuid.equals(flameDisplay.getUniqueId()))
                || (ladleDisplay != null && uuid.equals(ladleDisplay.getUniqueId()))
                || (hitbox != null && uuid.equals(hitbox.getUniqueId()))
                || (hologram != null && uuid.equals(hologram.getUniqueId()));
    }

    public void ensureSpawned(World world, int liquidRgb, Component initialHologram) {
        if (isValid()) {
            setLiquidRgb(liquidRgb);
            setHologram(world, initialHologram);
            return;
        }
        spawnAll(world, liquidRgb, initialHologram);
    }

    public void spawnAll(World world, int liquidRgb, Component initialHologram) {
        if (world == null) {
            return;
        }
        despawnWorldEntities(world, record.id());
        clearTrackedRefs();

        BlockPos origin = record.origin().toBlockPos();
        Facing facing = record.facing();
        float modelYaw = facing.opposite().yawDegrees();
        this.currentLiquidRgb = liquidRgb & 0xFFFFFF;

        Location bodyLoc = toLocation(world, AlchemyFurnaceGeometry.displayBodyPos(origin, facing), modelYaw, 0f);
        bodyDisplay = world.spawn(bodyLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "body");
            d.setItemStack(modelItem(Material.CAULDRON, MODEL_BODY));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });

        liquidDisplay = world.spawn(bodyLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "liquid");
            d.setItemStack(liquidItem(this.currentLiquidRgb));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(2);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });

        flameDisplay = world.spawn(bodyLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "flame");
            d.setItemStack(modelItem(Material.AMETHYST_SHARD, MODEL_FLAME));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setBrightness(new Display.Brightness(15, 15));
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(2);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });

        Location hitLoc = toLocation(world, AlchemyFurnaceGeometry.hitboxPos(origin, facing), 0f, 0f);
        hitbox = world.spawn(hitLoc, Interaction.class, inter -> {
            tagEntity(inter, "hitbox");
            inter.setPersistent(false);
            inter.setInvulnerable(true);
            inter.setInteractionWidth(AlchemyFurnaceGeometry.HITBOX_WIDTH);
            inter.setInteractionHeight(AlchemyFurnaceGeometry.HITBOX_HEIGHT);
            inter.setResponsive(true);
        });

        if (initialHologram != null) {
            setHologram(world, initialHologram);
        }
    }

    public void setLiquidRgb(int rgb) {
        int masked = rgb & 0xFFFFFF;
        if (masked == currentLiquidRgb && liquidDisplay != null && liquidDisplay.isValid()) {
            return;
        }
        currentLiquidRgb = masked;
        if (liquidDisplay != null && liquidDisplay.isValid()) {
            liquidDisplay.setItemStack(liquidItem(masked));
        }
    }

    public void setHologram(World world, Component text) {
        if (text == null) {
            removeIfValid(hologram);
            hologram = null;
            return;
        }
        if (hologram == null || !hologram.isValid()) {
            if (world == null) {
                return;
            }
            Location loc = toLocation(
                    world,
                    AlchemyFurnaceGeometry.hologramPos(record.origin().toBlockPos(), record.facing()),
                    0f,
                    0f);
            hologram = world.spawn(loc, TextDisplay.class, d -> {
                configureDisplayBase(d, "hologram");
                d.setBillboard(Display.Billboard.CENTER);
                d.setAlignment(TextDisplay.TextAlignment.CENTER);
                d.setShadowed(true);
                d.setSeeThrough(false);
                d.setLineWidth(HOLOGRAM_LINE_WIDTH);
                d.setBackgroundColor(HOLOGRAM_BG_COLOR);
                d.setDefaultBackground(false);
                d.setViewRange(0.75f);
                d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, HOLOGRAM_SCALE_VEC, IDENTITY_QUAT));
            });
        }
        hologram.text(text);
    }

    public void tickAnimation(World world, long tick, boolean active, boolean stirring) {
        if (world == null) {
            return;
        }
        if (liquidDisplay != null && liquidDisplay.isValid()) {
            float amp = stirring ? 0.045f : (active ? 0.028f : 0.012f);
            float wave = (float) Math.sin(tick * 0.28d);
            float sy = 1.0f + wave * amp;
            float ty = wave * (amp * 0.45f);
            liquidDisplay.setTransformation(new Transformation(
                    new Vector3f(0f, ty, 0f),
                    IDENTITY_QUAT,
                    new Vector3f(1f, sy, 1f),
                    IDENTITY_QUAT));
        }
        if (flameDisplay != null && flameDisplay.isValid()) {
            float fx = 1.0f + (float) Math.sin(tick * 0.42d) * (stirring ? 0.06f : 0.035f);
            float fy = 1.0f + (float) Math.cos(tick * 0.37d) * (stirring ? 0.10f : 0.06f);
            flameDisplay.setTransformation(new Transformation(
                    ZERO_VEC,
                    IDENTITY_QUAT,
                    new Vector3f(fx, fy, fx),
                    IDENTITY_QUAT));
        }
        if (stirring) {
            animateLadle(world, tick);
        } else {
            despawnLadle();
        }
    }

    public void despawnLadle() {
        removeIfValid(ladleDisplay);
        ladleDisplay = null;
    }

    public void despawn() {
        removeIfValid(bodyDisplay);
        removeIfValid(liquidDisplay);
        removeIfValid(flameDisplay);
        removeIfValid(ladleDisplay);
        removeIfValid(hitbox);
        removeIfValid(hologram);
        clearTrackedRefs();

        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.origin().world());
        if (world != null) {
            despawnWorldEntities(world, record.id());
        }
    }

    private void animateLadle(World world, long tick) {
        double angle = tick * 0.38d;
        double radius = 0.12d;
        double dip = Math.sin(tick * 0.50d) * 0.05d;
        Vec3 pos = AlchemyFurnaceGeometry.ladlePos(
                record.origin().toBlockPos(),
                record.facing(),
                Math.cos(angle) * radius,
                dip,
                Math.sin(angle) * radius);
        float yaw = (float) Math.toDegrees(angle);
        Location loc = toLocation(world, pos, yaw, 0f);
        if (ladleDisplay == null || !ladleDisplay.isValid()) {
            ladleDisplay = world.spawn(loc, ItemDisplay.class, d -> {
                configureDisplayBase(d, "ladle");
                d.setItemStack(modelItem(Material.STICK, MODEL_LADLE));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setTeleportDuration(2);
                d.setViewRange(0.75f);
                d.setTransformation(new Transformation(
                        ZERO_VEC, LADLE_TILT_QUAT, LADLE_SCALE_VEC, IDENTITY_QUAT));
            });
        } else {
            ladleDisplay.teleport(loc);
        }
    }

    public static boolean isFurnaceEntity(Entity entity) {
        if (entity == null || !(entity instanceof Display || entity instanceof Interaction)) {
            return false;
        }
        Byte marker = entity.getPersistentDataContainer().get(KEY_CAULDRON_FX, PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    public static String furnaceIdOf(Entity entity) {
        if (!isFurnaceEntity(entity)) {
            return null;
        }
        String id = entity.getPersistentDataContainer().get(KEY_FURNACE_ID, PersistentDataType.STRING);
        return (id == null || id.isBlank()) ? null : id;
    }

    public static void despawnWorldEntities(World world, String furnaceId) {
        if (world == null || furnaceId == null || furnaceId.isBlank()) {
            return;
        }
        for (Entity entity : world.getEntitiesByClasses(ItemDisplay.class, TextDisplay.class, Interaction.class)) {
            if (furnaceId.equals(furnaceIdOf(entity))) {
                entity.remove();
            }
        }
    }

    private void configureDisplayBase(Display display, String partTag) {
        tagEntity(display, partTag);
        display.setPersistent(false);
        display.setInvulnerable(true);
        display.setGravity(false);
        display.setShadowRadius(0f);
        display.setShadowStrength(0f);
    }

    private void tagEntity(Entity entity, String partTag) {
        PersistentDataContainer pdc = entity.getPersistentDataContainer();
        pdc.set(KEY_CAULDRON_FX, PersistentDataType.BYTE, (byte) 1);
        pdc.set(KEY_FURNACE_ID, PersistentDataType.STRING, record.id());
        pdc.set(KEY_PART, PersistentDataType.STRING, partTag);
    }

    private void clearTrackedRefs() {
        bodyDisplay = null;
        liquidDisplay = null;
        flameDisplay = null;
        ladleDisplay = null;
        hitbox = null;
        hologram = null;
    }

    private static ItemStack modelItem(Material fallback, NamespacedKey modelKey) {
        ItemStack stack = new ItemStack(fallback);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(modelKey);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack liquidItem(int rgb) {
        ItemStack stack = new ItemStack(Material.POTION);
        if (stack.getItemMeta() instanceof PotionMeta meta) {
            meta.setBasePotionType(PotionType.WATER);
            meta.clearCustomEffects();
            meta.setColor(Color.fromRGB(rgb & 0xFFFFFF));
            meta.setItemModel(MODEL_LIQUID);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Location toLocation(World world, Vec3 pos, float yaw, float pitch) {
        return new Location(world, pos.x(), pos.y(), pos.z(), yaw, pitch);
    }

    private static void removeIfValid(Entity entity) {
        if (entity != null && entity.isValid()) {
            entity.remove();
        }
    }
}
