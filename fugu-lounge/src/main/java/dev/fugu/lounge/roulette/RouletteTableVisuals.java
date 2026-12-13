package dev.fugu.lounge.roulette;

import dev.fugu.lounge.billiards.BilliardTableVisuals;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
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
 * Manages all non-persistent Display and Interaction entities for a 3x2 European Roulette Table.
 * Mirrors {@link dev.fugu.lounge.cards.PokerTableVisuals} conventions.
 */
public final class RouletteTableVisuals {
    public static final double LAMP_LOCAL_Y = BilliardTableVisuals.LAMP_LOCAL_Y;
    public static final double STATUS_LOCAL_Y = BilliardTableVisuals.STATUS_LOCAL_Y;
    public static final double STATUS_LOCAL_Z = BilliardTableVisuals.STATUS_LOCAL_Z;
    public static final float STATUS_SCALE = BilliardTableVisuals.STATUS_SCALE;

    public static final double WHEEL_LOCAL_X = -0.90;
    public static final double WHEEL_ROTOR_LOCAL_Y = 0.02;
    public static final double WHEEL_BALL_LOCAL_Y = 0.05;
    public static final double CHIPS_LOCAL_X = 0.55;
    public static final double CHIPS_LOCAL_Z = 0.49;
    public static final float CHIPS_SCALE = 0.75f;
    public static final int MAX_SPOT_CHIP_DISPLAYS = 24;
    public static final float SPOT_CHIP_SCALE = 0.34f;

    private static final Color STATUS_BG_COLOR = Color.fromARGB(155, 28, 22, 16);
    private static final Vector3f ZERO_VEC = new Vector3f(0f, 0f, 0f);
    private static final Vector3f UNIT_SCALE = new Vector3f(1f, 1f, 1f);
    private static final Vector3f CHIPS_SCALE_VEC = new Vector3f(CHIPS_SCALE, CHIPS_SCALE, CHIPS_SCALE);
    private static final Vector3f SPOT_CHIP_SCALE_VEC =
            new Vector3f(SPOT_CHIP_SCALE, SPOT_CHIP_SCALE, SPOT_CHIP_SCALE);
    private static final Quaternionf IDENTITY_QUAT = new Quaternionf();

    private final String installId;
    private InstallationRecord record;

    private ItemDisplay tableWest;
    private ItemDisplay tableEast;
    private ItemDisplay lampDisplay;
    private TextDisplay statusDisplay;
    private ItemDisplay wheelRotorDisplay;
    private ItemDisplay wheelBallDisplay;
    private ItemDisplay dollyDisplay;
    private ItemDisplay chipsDisplay;
    private final List<ItemDisplay> spotChipDisplays = new ArrayList<>(MAX_SPOT_CHIP_DISPLAYS);
    private final List<Interaction> hitboxes = new ArrayList<>(3);

    public RouletteTableVisuals(InstallationRecord record) {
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
        despawnWorldEntities(world, installId, tableCenterLocation());
        clearTrackedRefs();

        BlockPos origin = record.origin();
        Facing facing = record.facing();
        String themeKey = record.feltTheme().key();
        float modelYaw = facing.opposite().yawDegrees();

        tableWest = spawnTableHalf(
                world, origin, facing, -0.75, "roulette_table_west", "roulette_table_west_" + themeKey);
        tableEast = spawnTableHalf(
                world, origin, facing, 0.75, "roulette_table_east", "roulette_table_east_" + themeKey);

        Location rotorLoc = toLocation(
                world,
                LoungeGeometry.rouletteLocalToWorld(origin, facing, WHEEL_LOCAL_X, WHEEL_ROTOR_LOCAL_Y, 0.0),
                modelYaw,
                0f);
        wheelRotorDisplay = world.spawn(rotorLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "roulette_rotor");
            d.setItemStack(modelItem(Material.MANGROVE_SLAB, "roulette_wheel_rotor"));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setInterpolationDuration(1);
            d.setInterpolationDelay(0);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });

        if (record.lampEnabled() && isLampSpaceClear(world, origin, facing)) {
            Location lampLoc = toLocation(
                    world,
                    LoungeGeometry.rouletteLocalToWorld(origin, facing, 0.0, LAMP_LOCAL_Y, 0.0),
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
                LoungeGeometry.rouletteLocalToWorld(origin, facing, 0.0, STATUS_LOCAL_Y, STATUS_LOCAL_Z),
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

        double[] hitOffsets = {-0.95, 0.0, 0.95};
        for (int i = 0; i < hitOffsets.length; i++) {
            final int idx = i;
            Location hitLoc = toLocation(
                    world,
                    LoungeGeometry.rouletteLocalToWorld(origin, facing, hitOffsets[i], -0.88, 0.0),
                    0f,
                    0f);
            Interaction interaction = world.spawn(hitLoc, Interaction.class, inter -> {
                tagEntity(inter, "hit_" + idx);
                inter.setPersistent(false);
                inter.setInvulnerable(true);
                inter.setInteractionWidth(1.55f);
                inter.setInteractionHeight(0.98f);
                inter.setResponsive(true);
            });
            hitboxes.add(interaction);
        }
    }

    public void refresh(InstallationRecord updated, Component statusText) {
        this.record = Objects.requireNonNull(updated, "updated");
        despawn();
        spawnAll(statusText);
    }

    public void despawn() {
        removeIfValid(tableWest);
        removeIfValid(tableEast);
        removeIfValid(lampDisplay);
        removeIfValid(statusDisplay);
        removeIfValid(wheelRotorDisplay);
        removeIfValid(wheelBallDisplay);
        removeIfValid(dollyDisplay);
        removeIfValid(chipsDisplay);
        for (ItemDisplay spotChip : spotChipDisplays) {
            removeIfValid(spotChip);
        }
        for (Interaction inter : hitboxes) {
            removeIfValid(inter);
        }
        clearTrackedRefs();

        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world != null) {
            despawnWorldEntities(world, installId, tableCenterLocation());
        }
    }

    public void setStatus(Component text) {
        if (statusDisplay != null && statusDisplay.isValid()) {
            statusDisplay.text(text == null ? Component.empty() : text);
        }
    }

    public void syncProps(long activeTotalBetUnits, int winningNumber) {
        syncProps(null, activeTotalBetUnits, winningNumber);
    }

    public void syncProps(Map<String, Long> spotTotals, long activeTotalBetUnits, int winningNumber) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        float modelYaw = record.facing().opposite().yawDegrees();

        List<Map.Entry<String, Long>> activeSpots = collectTopBetSpots(spotTotals);
        if (!activeSpots.isEmpty()) {
            removeIfValid(chipsDisplay);
            chipsDisplay = null;
            syncSpotChipDisplays(world, modelYaw, activeSpots);
        } else {
            clearSpotChipDisplays();
            if (spotTotals == null && activeTotalBetUnits > 0L) {
                String chipModel = chipModelForAmount(activeTotalBetUnits);
                if (chipsDisplay == null || !chipsDisplay.isValid()) {
                    Location loc = toLocation(
                            world,
                            LoungeGeometry.rouletteLocalToWorld(
                                    record.origin(), record.facing(), CHIPS_LOCAL_X, 0.0, CHIPS_LOCAL_Z),
                            modelYaw,
                            0f);
                    chipsDisplay = world.spawn(loc, ItemDisplay.class, d -> {
                        configureDisplayBase(d, "roulette_chips");
                        d.setItemStack(modelItem(Material.GOLD_NUGGET, chipModel));
                        d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                        d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, CHIPS_SCALE_VEC, IDENTITY_QUAT));
                    });
                } else {
                    chipsDisplay.setItemStack(modelItem(Material.GOLD_NUGGET, chipModel));
                    chipsDisplay.setTransformation(
                            new Transformation(ZERO_VEC, IDENTITY_QUAT, CHIPS_SCALE_VEC, IDENTITY_QUAT));
                }
            } else {
                removeIfValid(chipsDisplay);
                chipsDisplay = null;
            }
        }

        if (RouletteWheel.isValidPocket(winningNumber)) {
            Vec3 dollyLocal = feltLocalPosForNumber(winningNumber);
            Location dollyLoc = toLocation(
                    world,
                    LoungeGeometry.rouletteLocalToWorld(
                            record.origin(), record.facing(), dollyLocal.x(), dollyLocal.y(), dollyLocal.z()),
                    modelYaw,
                    0f);
            if (dollyDisplay == null || !dollyDisplay.isValid()) {
                dollyDisplay = world.spawn(dollyLoc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "roulette_dolly");
                    d.setItemStack(modelItem(Material.GOLD_INGOT, "roulette_dolly_marker"));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTeleportDuration(2);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                });
            } else {
                dollyDisplay.teleport(dollyLoc);
            }
        } else {
            removeIfValid(dollyDisplay);
            dollyDisplay = null;
        }
    }

    private static List<Map.Entry<String, Long>> collectTopBetSpots(Map<String, Long> spotTotals) {
        if (spotTotals == null || spotTotals.isEmpty()) {
            return List.of();
        }
        List<Map.Entry<String, Long>> filtered = new ArrayList<>(spotTotals.size());
        for (Map.Entry<String, Long> entry : spotTotals.entrySet()) {
            if (entry.getKey() != null
                    && !entry.getKey().isBlank()
                    && entry.getValue() != null
                    && entry.getValue() > 0L) {
                filtered.add(entry);
            }
        }
        if (filtered.isEmpty()) {
            return List.of();
        }
        filtered.sort(Comparator.comparingLong((Map.Entry<String, Long> e) -> e.getValue())
                .reversed()
                .thenComparing(Map.Entry::getKey));
        if (filtered.size() > MAX_SPOT_CHIP_DISPLAYS) {
            return filtered.subList(0, MAX_SPOT_CHIP_DISPLAYS);
        }
        return filtered;
    }

    private void syncSpotChipDisplays(World world, float modelYaw, List<Map.Entry<String, Long>> activeSpots) {
        int count = activeSpots.size();
        for (int i = 0; i < count; i++) {
            final int idx = i;
            Map.Entry<String, Long> entry = activeSpots.get(i);
            Vec3 localPos = RouletteWorldGeometry.spotLocalPos(entry.getKey());
            Location loc = toLocation(
                    world,
                    LoungeGeometry.rouletteLocalToWorld(
                            record.origin(), record.facing(), localPos.x(), localPos.y(), localPos.z()),
                    modelYaw,
                    0f);
            String chipModel = chipModelForAmount(entry.getValue());
            String partTag = "roulette_spot_chip_" + idx;

            ItemDisplay existing = i < spotChipDisplays.size() ? spotChipDisplays.get(i) : null;
            if (existing == null || !existing.isValid()) {
                ItemDisplay spawned = world.spawn(loc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, partTag);
                    d.setItemStack(modelItem(Material.GOLD_NUGGET, chipModel));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTeleportDuration(1);
                    d.setTransformation(
                            new Transformation(ZERO_VEC, IDENTITY_QUAT, SPOT_CHIP_SCALE_VEC, IDENTITY_QUAT));
                });
                if (i < spotChipDisplays.size()) {
                    spotChipDisplays.set(i, spawned);
                } else {
                    spotChipDisplays.add(spawned);
                }
            } else {
                tagEntity(existing, partTag);
                existing.teleport(loc);
                existing.setItemStack(modelItem(Material.GOLD_NUGGET, chipModel));
                existing.setTransformation(
                        new Transformation(ZERO_VEC, IDENTITY_QUAT, SPOT_CHIP_SCALE_VEC, IDENTITY_QUAT));
            }
        }

        for (int i = spotChipDisplays.size() - 1; i >= count; i--) {
            removeIfValid(spotChipDisplays.remove(i));
        }
    }

    private void clearSpotChipDisplays() {
        for (ItemDisplay spotChip : spotChipDisplays) {
            removeIfValid(spotChip);
        }
        spotChipDisplays.clear();
    }

    /**
     * Updates the spinning 3D wheel rotor and orbiting ball every tick during SPINNING.
     */
    public void updateSpinAnimation(
            double wheelAngleDeg, double ballAngleDeg, double ballRadiusMeters, boolean showBall) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        float modelYaw = record.facing().opposite().yawDegrees();
        if (wheelRotorDisplay != null && wheelRotorDisplay.isValid()) {
            Quaternionf rot = new Quaternionf().rotateY((float) Math.toRadians(-wheelAngleDeg));
            wheelRotorDisplay.setInterpolationDuration(1);
            wheelRotorDisplay.setInterpolationDelay(0);
            wheelRotorDisplay.setTransformation(new Transformation(ZERO_VEC, rot, UNIT_SCALE, IDENTITY_QUAT));
        }

        if (showBall) {
            double rad = Math.toRadians(ballAngleDeg);
            double lx = WHEEL_LOCAL_X + ballRadiusMeters * Math.sin(rad);
            double lz = -ballRadiusMeters * Math.cos(rad);
            Location ballLoc = toLocation(
                    world,
                    LoungeGeometry.rouletteLocalToWorld(
                            record.origin(), record.facing(), lx, WHEEL_BALL_LOCAL_Y, lz),
                    modelYaw,
                    0f);
            if (wheelBallDisplay == null || !wheelBallDisplay.isValid()) {
                wheelBallDisplay = world.spawn(ballLoc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "roulette_ball");
                    d.setItemStack(modelItem(Material.QUARTZ, "roulette_wheel_ball"));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTeleportDuration(1);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                });
            } else {
                wheelBallDisplay.teleport(ballLoc);
            }
        } else {
            removeIfValid(wheelBallDisplay);
            wheelBallDisplay = null;
        }
    }

    public static Vec3 feltLocalPosForNumber(int pocket) {
        if (pocket <= 0) {
            return new Vec3((22.0 / 416.0) * 1.2125, 0.0, -0.375 + (87.0 / 256.0) * 0.750);
        }
        int col = (pocket - 1) / 3;
        int texRow = 2 - ((pocket - 1) % 3);
        double lx = ((36.0 + 14.0 + col * 28.0) / 416.0) * 1.2125;
        double lz = -0.375 + ((24.0 + 21.0 + texRow * 42.0) / 256.0) * 0.750;
        return new Vec3(lx, 0.0, lz);
    }

    public static String chipModelForAmount(long totalBetUnits) {
        if (totalBetUnits >= 10_000L) {
            return "poker_chip_pot_high";
        }
        if (totalBetUnits >= 1_000L) {
            return "poker_chip_pot_mid";
        }
        return "poker_chip_pot_low";
    }

    public Vec3 tableCenterWorld() {
        return LoungeGeometry.rouletteTableCenter(record.origin(), record.facing());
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
        Vec3 center = LoungeGeometry.rouletteTableCenter(origin, facing);
        int bx = NumberConversions.floor(center.x());
        int by = origin.y() + 2;
        int bz = NumberConversions.floor(center.z());
        Block block = world.getBlockAt(bx, by, bz);
        return block.getType().isAir() || block.isPassable();
    }

    public static void despawnWorldEntities(World world, String installId, Location center) {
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
                LoungeGeometry.rouletteLocalToWorld(origin, facing, localX, -0.38, 0.0),
                facing.opposite().yawDegrees(),
                0f);
        return world.spawn(loc, ItemDisplay.class, d -> {
            configureDisplayBase(d, partTag);
            d.setItemStack(modelItem(Material.MANGROVE_SLAB, modelId));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });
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
        lampDisplay = null;
        statusDisplay = null;
        wheelRotorDisplay = null;
        wheelBallDisplay = null;
        dollyDisplay = null;
        chipsDisplay = null;
        spotChipDisplays.clear();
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
