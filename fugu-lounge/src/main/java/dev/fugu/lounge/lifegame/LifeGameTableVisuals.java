package dev.fugu.lounge.lifegame;

import dev.fugu.lounge.billiards.BilliardTableVisuals;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.CarColor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.NumberConversions;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Manages non-persistent Display and Interaction entities for a 3x2 Fugu Life Table.
 *
 * <p>Entity count contract: IDLE displays &lt;= 6 (2 table halves + spinner rotor + spinner
 * pointer + optional lamp + overhead status text) plus 3 Interaction zones = 9 total;
 * active match adds at most 6 car displays + 1 turn arrow =&lt;= 13 displays (&lt;= 18 limit).</p>
 */
public final class LifeGameTableVisuals {
    public static final NamespacedKey KEY_LIFE_ZONE =
            new NamespacedKey(BilliardTableVisuals.NAMESPACE, "fugu_lounge_life_zone");
    public static final String ZONE_SPINNER = "spinner";
    public static final String ZONE_PLATE = "plate";
    public static final String ZONE_SETTINGS = "settings";

    public static final double LAMP_LOCAL_Y = BilliardTableVisuals.LAMP_LOCAL_Y;
    public static final double STATUS_LOCAL_Y = 1.56;
    public static final double STATUS_LOCAL_Z = BilliardTableVisuals.STATUS_LOCAL_Z;
    public static final float STATUS_SCALE = BilliardTableVisuals.STATUS_SCALE;

    public static final double TABLE_HALF_LOCAL_Y = 0.50 - LoungeGeometry.BILLIARD_SURFACE_HEIGHT;
    public static final double SPINNER_LOCAL_Y = 0.02;
    public static final double CAR_BASE_LOCAL_Y = 0.01;
    public static final double CAR_HOP_PEAK_METERS = 0.14;
    public static final double ACTIVE_CAR_HOVER_METERS = 0.025;
    public static final double TURN_ARROW_OFFSET_Y = 0.44;
    public static final int MAX_CARS = 6;

    private static final Color STATUS_BG_COLOR = Color.fromARGB(155, 28, 22, 16);
    private static final Vector3f ZERO_VEC = new Vector3f(0f, 0f, 0f);
    private static final Vector3f UNIT_SCALE = new Vector3f(1f, 1f, 1f);
    private static final Quaternionf IDENTITY_QUAT = new Quaternionf();

    public record CarVisualState(
            int seatIndex,
            CarColor color,
            int pinCount,
            double lx,
            double lz,
            float yawDeg,
            boolean finished,
            boolean forfeited) {}

    private final String installId;
    private InstallationRecord record;

    private ItemDisplay tableWest;
    private ItemDisplay tableEast;
    private ItemDisplay spinnerRotorDisplay;
    private ItemDisplay spinnerPointerDisplay;
    private ItemDisplay lampDisplay;
    private TextDisplay statusDisplay;
    private ItemDisplay turnArrowDisplay;
    private final Map<Integer, ItemDisplay> carDisplays = new HashMap<>(MAX_CARS);
    private final List<Interaction> hitboxes = new ArrayList<>(3);

    public LifeGameTableVisuals(InstallationRecord record) {
        this.record = Objects.requireNonNull(record, "record");
        this.installId = record.id();
    }

    public String installId() {
        return installId;
    }

    public InstallationRecord record() {
        return record;
    }

    public void spawnAll(Component initialStatus) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        purgeTaggedEntities(world, installId, tableCenterLocation());
        clearTrackedRefs();

        BlockPos origin = record.origin();
        Facing facing = record.facing();
        String themeKey = record.feltTheme().key();
        float modelYaw = facing.opposite().yawDegrees();

        tableWest = spawnTableHalf(
                world, origin, facing, -0.75, "lifegame_table_west", "lifegame_table_west_" + themeKey);
        tableEast = spawnTableHalf(
                world, origin, facing, 0.75, "lifegame_table_east", "lifegame_table_east_" + themeKey);

        Location rotorLoc = toLocation(
                world,
                LoungeGeometry.billiardLocalToWorld(origin, facing, 0.0, SPINNER_LOCAL_Y, 0.0),
                modelYaw,
                0f);
        spinnerRotorDisplay = world.spawn(rotorLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "lifegame_spinner_rotor");
            d.setItemStack(modelItem(Material.POLISHED_BLACKSTONE_SLAB, "lifegame_spinner_rotor"));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setInterpolationDuration(1);
            d.setInterpolationDelay(0);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });

        Location pointerLoc = toLocation(
                world,
                LoungeGeometry.billiardLocalToWorld(origin, facing, 0.0, SPINNER_LOCAL_Y + 0.01, 0.0),
                modelYaw,
                0f);
        spinnerPointerDisplay = world.spawn(pointerLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "lifegame_spinner_pointer");
            d.setItemStack(modelItem(Material.POLISHED_BLACKSTONE_SLAB, "lifegame_spinner_pointer"));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });

        if (record.lampEnabled() && isLampSpaceClear(world, origin, facing)) {
            Location lampLoc = toLocation(
                    world,
                    LoungeGeometry.billiardLocalToWorld(origin, facing, 0.0, LAMP_LOCAL_Y, 0.0),
                    modelYaw,
                    0f);
            lampDisplay = world.spawn(lampLoc, ItemDisplay.class, d -> {
                configureDisplayBase(d, "lamp");
                d.setItemStack(modelItem(Material.LANTERN, "billiard_lamp"));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
            });
        }

        Location statusLoc = toLocation(
                world,
                LoungeGeometry.billiardLocalToWorld(origin, facing, 0.0, STATUS_LOCAL_Y, STATUS_LOCAL_Z),
                0f,
                0f);
        statusDisplay = world.spawn(statusLoc, TextDisplay.class, d -> {
            configureDisplayBase(d, "status");
            d.setBillboard(Display.Billboard.CENTER);
            d.setAlignment(TextDisplay.TextAlignment.CENTER);
            d.setShadowed(true);
            d.setViewRange(0.6f);
            d.setDefaultBackground(false);
            d.setBackgroundColor(STATUS_BG_COLOR);
            d.setLineWidth(220);
            d.setSeeThrough(false);
            d.text(initialStatus == null ? Component.empty() : initialStatus);
            d.setTransformation(new Transformation(
                    ZERO_VEC, IDENTITY_QUAT, new Vector3f(STATUS_SCALE, STATUS_SCALE, STATUS_SCALE), IDENTITY_QUAT));
        });

        spawnZoneHitbox(world, origin, facing, 0.0, -0.10, 1.10f, 1.05f, ZONE_SPINNER);
        spawnZoneHitbox(world, origin, facing, -0.35, 0.58, 1.45f, 0.96f, ZONE_PLATE);
        spawnZoneHitbox(world, origin, facing, 1.05, 0.0, 0.95f, 0.98f, ZONE_SETTINGS);
    }

    public void refresh(InstallationRecord updated, Component statusText) {
        this.record = Objects.requireNonNull(updated, "updated");
        despawn();
        spawnAll(statusText);
    }

    public void despawn() {
        removeIfValid(tableWest);
        removeIfValid(tableEast);
        removeIfValid(spinnerRotorDisplay);
        removeIfValid(spinnerPointerDisplay);
        removeIfValid(lampDisplay);
        removeIfValid(statusDisplay);
        removeIfValid(turnArrowDisplay);
        for (ItemDisplay car : carDisplays.values()) {
            removeIfValid(car);
        }
        for (Interaction inter : hitboxes) {
            removeIfValid(inter);
        }
        clearTrackedRefs();

        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world != null) {
            purgeTaggedEntities(world, installId, tableCenterLocation());
        }
    }

    public void updateStatusBoard(Component text) {
        if (statusDisplay != null && statusDisplay.isValid()) {
            statusDisplay.text(text == null ? Component.empty() : text);
        }
    }

    public void setStatus(Component text) {
        updateStatusBoard(text);
    }

    public void updateSpinnerAngle(float yawDeg) {
        if (Bukkit.getServer() == null) {
            return;
        }
        if (spinnerRotorDisplay != null && spinnerRotorDisplay.isValid()) {
            Quaternionf rot = new Quaternionf().rotateY((float) Math.toRadians(-yawDeg));
            spinnerRotorDisplay.setInterpolationDuration(1);
            spinnerRotorDisplay.setInterpolationDelay(0);
            spinnerRotorDisplay.setTransformation(new Transformation(ZERO_VEC, rot, UNIT_SCALE, IDENTITY_QUAT));
        }
    }

    public void updateCars(List<CarVisualState> cars, int activeSeatIndex, float hopPhase01) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        float tableYaw = record.facing().opposite().yawDegrees();
        float clampedHop = Math.max(0f, Math.min(1f, hopPhase01));
        double hopArc = 4.0 * clampedHop * (1.0 - clampedHop) * CAR_HOP_PEAK_METERS;
        Set<Integer> keepSeats = new HashSet<>();
        CarVisualState activeCar = null;
        double activeY = CAR_BASE_LOCAL_Y;

        if (cars != null) {
            for (CarVisualState car : cars) {
                if (car == null || car.seatIndex() < 0 || car.seatIndex() >= MAX_CARS) {
                    continue;
                }
                keepSeats.add(car.seatIndex());
                boolean isActive = car.seatIndex() == activeSeatIndex && !car.forfeited();
                double localY = CAR_BASE_LOCAL_Y + (isActive ? (hopArc > 0.001 ? hopArc : ACTIVE_CAR_HOVER_METERS) : 0.0);
                if (isActive) {
                    activeCar = car;
                    activeY = localY;
                }
                String modelId = carModelId(car.color(), car.pinCount());
                Location loc = toLocation(
                        world,
                        LoungeGeometry.billiardLocalToWorld(
                                record.origin(), record.facing(), car.lx(), localY, car.lz()),
                        tableYaw + car.yawDeg(),
                        0f);
                ItemDisplay existing = carDisplays.get(car.seatIndex());
                if (existing == null || !existing.isValid()) {
                    ItemDisplay spawned = world.spawn(loc, ItemDisplay.class, d -> {
                        configureDisplayBase(d, "lifegame_car_" + car.seatIndex());
                        d.setItemStack(modelItem(Material.POLISHED_BLACKSTONE_SLAB, modelId));
                        d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                        d.setTeleportDuration(1);
                        d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                    });
                    carDisplays.put(car.seatIndex(), spawned);
                } else {
                    existing.teleport(loc);
                    existing.setItemStack(modelItem(Material.POLISHED_BLACKSTONE_SLAB, modelId));
                }
            }
        }

        carDisplays.entrySet().removeIf(entry -> {
            if (!keepSeats.contains(entry.getKey())) {
                removeIfValid(entry.getValue());
                return true;
            }
            return false;
        });

        if (activeCar != null) {
            double arrowY = activeY + TURN_ARROW_OFFSET_Y;
            Location arrowLoc = toLocation(
                    world,
                    LoungeGeometry.billiardLocalToWorld(
                            record.origin(), record.facing(), activeCar.lx(), arrowY, activeCar.lz()),
                    tableYaw,
                    0f);
            if (turnArrowDisplay == null || !turnArrowDisplay.isValid()) {
                turnArrowDisplay = world.spawn(arrowLoc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "lifegame_turn_arrow");
                    d.setItemStack(modelItem(Material.POLISHED_BLACKSTONE_SLAB, "lifegame_turn_arrow"));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTeleportDuration(1);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                });
            } else {
                turnArrowDisplay.teleport(arrowLoc);
            }
        } else {
            removeIfValid(turnArrowDisplay);
            turnArrowDisplay = null;
        }
    }

    public void playEventEffect(String eventKind, double lx, double lz) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        Vec3 pos = LoungeGeometry.billiardLocalToWorld(record.origin(), record.facing(), lx, 0.16, lz);
        Location loc = new Location(world, pos.x(), pos.y(), pos.z());
        String kind = eventKind == null ? "" : eventKind;
        switch (kind) {
            case "SPIN_PEG" -> world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_HAT, SoundCategory.BLOCKS, 0.35f, 1.55f);
            case "MOVE_HOP" -> world.playSound(loc, Sound.BLOCK_WOODEN_BUTTON_CLICK_ON, SoundCategory.BLOCKS, 0.3f, 1.4f);
            case "INCOME", "PAYDAY" -> {
                world.spawnParticle(Particle.HAPPY_VILLAGER, loc, 6, 0.08, 0.08, 0.08, 0.02);
                world.playSound(loc, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, SoundCategory.BLOCKS, 0.5f, 1.35f);
            }
            case "EXPENSE", "RAID_FAIL" -> {
                world.spawnParticle(Particle.SMOKE, loc, 6, 0.08, 0.06, 0.08, 0.01);
                world.playSound(loc, Sound.BLOCK_NOTE_BLOCK_BASS, SoundCategory.BLOCKS, 0.5f, 0.75f);
            }
            case "GOAL", "SETTLEMENT" -> {
                world.spawnParticle(Particle.TOTEM_OF_UNDYING, loc, 14, 0.14, 0.16, 0.14, 0.04);
                world.playSound(loc, Sound.UI_TOAST_CHALLENGE_COMPLETE, SoundCategory.BLOCKS, 0.65f, 1.1f);
            }
            case "MARRIAGE", "FAMILY" -> {
                world.spawnParticle(Particle.HEART, loc, 5, 0.10, 0.10, 0.10, 0.02);
                world.playSound(loc, Sound.ENTITY_PLAYER_LEVELUP, SoundCategory.BLOCKS, 0.45f, 1.4f);
            }
            default -> {
                world.spawnParticle(Particle.CRIT, loc, 4, 0.06, 0.06, 0.06, 0.01);
                world.playSound(loc, Sound.UI_BUTTON_CLICK, SoundCategory.BLOCKS, 0.35f, 1.15f);
            }
        }
    }

    public static String carModelId(CarColor color, int pinCount) {
        String colorKey = colorKeyOf(color);
        String pinStage = pinCount <= 1 ? "p1" : (pinCount <= 3 ? "p2" : "p3");
        return "lifegame_car_" + colorKey + "_" + pinStage;
    }

    public static String colorKeyOf(CarColor color) {
        if (color == null) {
            return "red";
        }
        return switch (color) {
            case RED -> "red";
            case BLUE -> "blue";
            case YELLOW -> "yellow";
            case GREEN -> "green";
            case PURPLE -> "purple";
            case WHITE -> "white";
        };
    }

    public static String readZone(Entity entity) {
        if (entity == null) {
            return null;
        }
        return entity.getPersistentDataContainer().get(KEY_LIFE_ZONE, PersistentDataType.STRING);
    }

    public Vec3 tableCenterWorld() {
        return LoungeGeometry.billiardTableCenter(record.origin(), record.facing());
    }

    public Location tableCenterLocation() {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return null;
        }
        Vec3 c = tableCenterWorld();
        return new Location(world, c.x(), c.y(), c.z());
    }

    public static boolean isLampSpaceClear(World world, BlockPos origin, Facing facing) {
        if (world == null) {
            return false;
        }
        Vec3 center = LoungeGeometry.billiardTableCenter(origin, facing);
        int bx = NumberConversions.floor(center.x());
        int by = origin.y() + 2;
        int bz = NumberConversions.floor(center.z());
        Block block = world.getBlockAt(bx, by, bz);
        return block.getType().isAir() || block.isPassable();
    }

    /**
     * Removes tagged Display/Interaction entities for this installation within a local 6x5x6 box
     * around the table center (never scans the whole world, per [G8-M43-14]).
     */
    public static void purgeTaggedEntities(World world, String installId, Location center) {
        if (world == null || installId == null || center == null) {
            return;
        }
        for (Entity entity : world.getNearbyEntities(center, 6.0, 5.0, 6.0)) {
            if (!(entity instanceof ItemDisplay || entity instanceof TextDisplay || entity instanceof Interaction)) {
                continue;
            }
            PersistentDataContainer pdc = entity.getPersistentDataContainer();
            Byte marker = pdc.get(BilliardTableVisuals.KEY_ENTITY_MARKER, PersistentDataType.BYTE);
            String ownerInstall = pdc.get(BilliardTableVisuals.KEY_INSTALL_ID, PersistentDataType.STRING);
            if (marker != null && marker == (byte) 1 && installId.equals(ownerInstall)) {
                entity.remove();
            }
        }
    }

    private ItemDisplay spawnTableHalf(
            World world, BlockPos origin, Facing facing, double localX, String partTag, String modelId) {
        Location loc = toLocation(
                world,
                LoungeGeometry.billiardLocalToWorld(origin, facing, localX, TABLE_HALF_LOCAL_Y, 0.0),
                facing.opposite().yawDegrees(),
                0f);
        return world.spawn(loc, ItemDisplay.class, d -> {
            configureDisplayBase(d, partTag);
            d.setItemStack(modelItem(Material.POLISHED_BLACKSTONE_SLAB, modelId));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });
    }

    private void spawnZoneHitbox(
            World world, BlockPos origin, Facing facing,
            double localX, double localZ, float width, float height, String zone) {
        Location hitLoc = toLocation(
                world,
                LoungeGeometry.billiardLocalToWorld(origin, facing, localX, -LoungeGeometry.BILLIARD_SURFACE_HEIGHT, localZ),
                0f,
                0f);
        Interaction interaction = world.spawn(hitLoc, Interaction.class, inter -> {
            tagEntity(inter, "hit_" + zone);
            inter.getPersistentDataContainer().set(KEY_LIFE_ZONE, PersistentDataType.STRING, zone);
            inter.setPersistent(false);
            inter.setInvulnerable(true);
            inter.setInteractionWidth(width);
            inter.setInteractionHeight(height);
            inter.setResponsive(true);
        });
        hitboxes.add(interaction);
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
        pdc.set(BilliardTableVisuals.KEY_ENTITY_MARKER, PersistentDataType.BYTE, (byte) 1);
        pdc.set(BilliardTableVisuals.KEY_INSTALL_ID, PersistentDataType.STRING, installId);
        pdc.set(BilliardTableVisuals.KEY_PART, PersistentDataType.STRING, partTag);
    }

    private void clearTrackedRefs() {
        tableWest = null;
        tableEast = null;
        spinnerRotorDisplay = null;
        spinnerPointerDisplay = null;
        lampDisplay = null;
        statusDisplay = null;
        turnArrowDisplay = null;
        carDisplays.clear();
        hitboxes.clear();
    }

    private static ItemStack modelItem(Material fallback, String modelId) {
        ItemStack stack = new ItemStack(fallback);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(new NamespacedKey(BilliardTableVisuals.NAMESPACE, modelId));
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
