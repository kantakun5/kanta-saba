package dev.fugu.lounge.billiards;

import dev.fugu.lounge.core.BilliardPhysics;
import dev.fugu.lounge.core.BilliardPhysics.BallState;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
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
 * Manages all non-persistent Display and Interaction entities for a single 3D billiard table.
 */
public final class BilliardTableVisuals {
    public static final String NAMESPACE = "fugu_lounge";
    public static final NamespacedKey KEY_ENTITY_MARKER = new NamespacedKey(NAMESPACE, "entity_marker");
    public static final NamespacedKey KEY_INSTALL_ID = new NamespacedKey(NAMESPACE, "install_id");
    public static final NamespacedKey KEY_PART = new NamespacedKey(NAMESPACE, "part");

    public static final float BALL_SCALE = 0.224f;
    public static final float TRAY_BALL_SCALE = 0.17f;
    public static final float CUE_PITCH_DEGREES = 6.0f;
    public static final double CUE_BASE_OFFSET_METERS = 0.08;
    public static final double LAMP_LOCAL_Y = 1.12;
    public static final double STATUS_LOCAL_Y = 0.43;
    public static final double STATUS_LOCAL_Z = 0.0;
    public static final float STATUS_SCALE = 0.54f;

    private static final Color STATUS_BG_COLOR = Color.fromARGB(155, 28, 22, 16);
    private static final Vector3f ZERO_VEC = new Vector3f(0f, 0f, 0f);
    private static final Vector3f UNIT_SCALE = new Vector3f(1f, 1f, 1f);
    private static final Vector3f BALL_SCALE_VEC = new Vector3f(BALL_SCALE, BALL_SCALE, BALL_SCALE);
    private static final Vector3f TRAY_BALL_SCALE_VEC = new Vector3f(TRAY_BALL_SCALE, TRAY_BALL_SCALE, TRAY_BALL_SCALE);
    private static final Quaternionf IDENTITY_QUAT = new Quaternionf();

    private final String installId;
    private InstallationRecord record;

    private ItemDisplay tableWest;
    private ItemDisplay tableEast;
    private ItemDisplay lamp;
    private TextDisplay statusDisplay;
    private ItemDisplay cueDisplay;
    private final List<Interaction> hitboxes = new ArrayList<>(3);
    private final Map<Integer, ItemDisplay> ballDisplays = new HashMap<>(16);
    private final Set<Integer> ballsCurrentlyInTray = new HashSet<>(16);

    public BilliardTableVisuals(InstallationRecord record) {
        this.record = Objects.requireNonNull(record, "record");
        this.installId = record.id();
    }

    public String installId() {
        return installId;
    }

    public InstallationRecord record() {
        return record;
    }

    public void spawnAll(List<BallState> balls, Component initialStatus) {
        World world = Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        despawnWorldEntities(world,
                toLocation(world, LoungeGeometry.billiardTableCenter(record.origin(), record.facing()), 0f, 0f),
                installId);
        clearTrackedRefs();

        BlockPos origin = record.origin();
        Facing facing = record.facing();
        String themeKey = record.feltTheme().key();

        tableWest = spawnTableHalf(world, origin, facing, -0.75, "table_west", "billiard_table_west_" + themeKey);
        tableEast = spawnTableHalf(world, origin, facing, 0.75, "table_east", "billiard_table_east_" + themeKey);

        if (record.lampEnabled() && isLampSpaceClear(world, origin, facing)) {
            Location lampLoc = toLocation(world, LoungeGeometry.billiardLocalToWorld(origin, facing, 0.0, LAMP_LOCAL_Y, 0.0),
                    facing.opposite().yawDegrees(), 0f);
            lamp = world.spawn(lampLoc, ItemDisplay.class, d -> {
                configureDisplayBase(d, "lamp");
                d.setItemStack(modelItem(Material.LANTERN, "billiard_lamp"));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
            });
        }

        Location statusLoc = toLocation(world,
                LoungeGeometry.billiardLocalToWorld(origin, facing, 0.0, STATUS_LOCAL_Y, STATUS_LOCAL_Z),
                0f, 0f);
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
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT,
                    new Vector3f(STATUS_SCALE, STATUS_SCALE, STATUS_SCALE), IDENTITY_QUAT));
        });

        double[] hitOffsets = {-0.95, 0.0, 0.95};
        for (int i = 0; i < hitOffsets.length; i++) {
            final int idx = i;
            Location hitLoc = toLocation(world,
                    LoungeGeometry.billiardLocalToWorld(origin, facing, hitOffsets[i], -0.88, 0.0), 0f, 0f);
            Interaction interaction = world.spawn(hitLoc, Interaction.class, inter -> {
                tagEntity(inter, "hit_" + idx);
                inter.setPersistent(false);
                inter.setInvulnerable(true);
                inter.setInteractionWidth(1.15f);
                inter.setInteractionHeight(0.98f);
                inter.setResponsive(true);
            });
            hitboxes.add(interaction);
        }

        syncBalls(balls, List.of(), Map.of());
    }

    public void refresh(InstallationRecord updated, List<BallState> balls, Component statusText) {
        this.record = Objects.requireNonNull(updated, "updated");
        despawn();
        spawnAll(balls, statusText);
    }

    public void despawn() {
        removeIfValid(tableWest);
        removeIfValid(tableEast);
        removeIfValid(lamp);
        removeIfValid(statusDisplay);
        removeIfValid(cueDisplay);
        for (Interaction inter : hitboxes) {
            removeIfValid(inter);
        }
        for (ItemDisplay bd : ballDisplays.values()) {
            removeIfValid(bd);
        }
        clearTrackedRefs();

        World world = Bukkit.getWorld(record.world());
        if (world != null) {
            despawnWorldEntities(world,
                toLocation(world, LoungeGeometry.billiardTableCenter(record.origin(), record.facing()), 0f, 0f),
                installId);
        }
    }

    public void setStatus(Component text) {
        if (statusDisplay != null && statusDisplay.isValid()) {
            statusDisplay.text(text == null ? Component.empty() : text);
        }
    }

    public void syncBalls(List<BallState> balls, List<Integer> pocketOrder, Map<Integer, Integer> pocketDropTicks) {
        World world = Bukkit.getWorld(record.world());
        if (world == null || balls == null) {
            return;
        }
        BlockPos origin = record.origin();
        Facing facing = record.facing();
        Set<Integer> presentIds = new HashSet<>(balls.size());

        for (BallState ball : balls) {
            presentIds.add(ball.id());
            ItemDisplay display = ballDisplays.get(ball.id());
            if (display == null || !display.isValid()) {
                Location loc = toLocation(world,
                        LoungeGeometry.billiardLocalToWorld(origin, facing, ball.x(), BilliardPhysics.BALL_RADIUS, ball.z()),
                        facing.yawDegrees(), 0f);
                display = spawnBallDisplay(world, loc, ball);
                ballDisplays.put(ball.id(), display);
            }

            if (ball.pocketed()) {
                if (ball.id() == 0) {
                    // Hide scratched cue ball cleanly until ball-in-hand placement
                    display.setGlowing(false);
                    display.setInterpolationDelay(0);
                    display.setInterpolationDuration(1);
                    display.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, ZERO_VEC, IDENTITY_QUAT));
                    ballsCurrentlyInTray.remove(0);
                    continue;
                }

                int dropTicks = pocketDropTicks == null ? 0 : pocketDropTicks.getOrDefault(ball.id(), 0);
                if (dropTicks > 0) {
                    Location dropLoc = toLocation(world,
                            LoungeGeometry.billiardLocalToWorld(origin, facing, ball.x(), -0.09, ball.z()),
                            facing.yawDegrees(), 0f);
                    display.setTeleportDuration(1);
                    display.teleport(dropLoc);
                    display.setInterpolationDelay(0);
                    display.setInterpolationDuration(1);
                    display.setTransformation(new Transformation(
                            ZERO_VEC, toQuat(ball), new Vector3f(0.19f, 0.19f, 0.19f), IDENTITY_QUAT));
                } else {
                    int slot = pocketOrder == null ? -1 : pocketOrder.indexOf(ball.id());
                    if (slot < 0) {
                        slot = Math.max(0, ball.id() - 1);
                    }
                    Vec3 trayLocal = pocketTrayLocalPos(slot);
                    Location trayLoc = toLocation(world,
                            LoungeGeometry.billiardLocalToWorld(origin, facing, trayLocal.x(), trayLocal.y(), trayLocal.z()),
                            facing.yawDegrees(), 0f);
                    boolean firstMoveToTray = ballsCurrentlyInTray.add(ball.id());
                    display.setTeleportDuration(firstMoveToTray ? 0 : 1);
                    display.teleport(trayLoc);
                    display.setInterpolationDelay(0);
                    display.setInterpolationDuration(1);
                    display.setTransformation(new Transformation(ZERO_VEC, toQuat(ball), TRAY_BALL_SCALE_VEC, IDENTITY_QUAT));
                }
                continue;
            }

            boolean cameFromTray = ballsCurrentlyInTray.remove(ball.id());
            Location ballLoc = toLocation(world,
                    LoungeGeometry.billiardLocalToWorld(origin, facing, ball.x(), BilliardPhysics.BALL_RADIUS, ball.z()),
                    facing.yawDegrees(), 0f);
            display.setGlowing(false);
            display.setTeleportDuration(cameFromTray ? 0 : 1);
            display.teleport(ballLoc);
            display.setInterpolationDelay(0);
            display.setInterpolationDuration(1);
            display.setTransformation(new Transformation(ZERO_VEC, toQuat(ball), BALL_SCALE_VEC, IDENTITY_QUAT));
        }

        // Remove balls not in current game mode (e.g., 10..15 when switching 8-ball -> 9-ball)
        ballDisplays.entrySet().removeIf(entry -> {
            if (!presentIds.contains(entry.getKey())) {
                removeIfValid(entry.getValue());
                ballsCurrentlyInTray.remove(entry.getKey());
                return true;
            }
            return false;
        });
    }

    public void showCueBallPreview(double localX, double localZ, boolean valid) {
        World world = Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        ItemDisplay cueBall = ballDisplays.get(0);
        BallState previewState = new BallState(0, localX, localZ, 0, 0, false, 0, 0, 0, 1);
        if (cueBall == null || !cueBall.isValid()) {
            Location loc = toLocation(world,
                    LoungeGeometry.billiardLocalToWorld(record.origin(), record.facing(), localX, BilliardPhysics.BALL_RADIUS, localZ),
                    record.facing().yawDegrees(), 0f);
            cueBall = spawnBallDisplay(world, loc, previewState);
            ballDisplays.put(0, cueBall);
        }
        Location loc = toLocation(world,
                LoungeGeometry.billiardLocalToWorld(record.origin(), record.facing(), localX, BilliardPhysics.BALL_RADIUS, localZ),
                record.facing().yawDegrees(), 0f);
        cueBall.setTeleportDuration(1);
        cueBall.teleport(loc);
        cueBall.setInterpolationDelay(0);
        cueBall.setInterpolationDuration(1);
        cueBall.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, BALL_SCALE_VEC, IDENTITY_QUAT));
        cueBall.setGlowing(true);
        cueBall.setGlowColorOverride(valid ? Color.fromRGB(74, 222, 128) : Color.fromRGB(248, 113, 113));
    }

    public void clearCueBallPreviewGlow() {
        ItemDisplay cueBall = ballDisplays.get(0);
        if (cueBall != null && cueBall.isValid()) {
            cueBall.setGlowing(false);
        }
    }

    public void updateCue(double cueX, double cueZ, double aimAngleRad, double pullbackMeters) {
        World world = Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        Vec3 localPos = computeCueLocalPos(cueX, cueZ, aimAngleRad, pullbackMeters);
        float cueYaw = BilliardSession.cueYawDegrees(record.facing(), aimAngleRad);
        Location cueLoc = toLocation(world,
                LoungeGeometry.billiardLocalToWorld(record.origin(), record.facing(), localPos.x(), localPos.y(), localPos.z()),
                cueYaw, CUE_PITCH_DEGREES);

        if (cueDisplay == null || !cueDisplay.isValid()) {
            cueDisplay = world.spawn(cueLoc, ItemDisplay.class, d -> {
                configureDisplayBase(d, "cue");
                d.setItemStack(modelItem(Material.STICK, "billiard_cue"));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setTeleportDuration(1);
                d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
            });
        } else {
            cueDisplay.setTeleportDuration(1);
            cueDisplay.teleport(cueLoc);
        }
    }

    public void hideCue() {
        removeIfValid(cueDisplay);
        cueDisplay = null;
    }

    public Vec3 tableCenterWorld() {
        return LoungeGeometry.billiardTableCenter(record.origin(), record.facing());
    }

    public Location tableCenterLocation() {
        World world = Bukkit.getWorld(record.world());
        if (world == null) {
            return null;
        }
        Vec3 c = tableCenterWorld();
        return new Location(world, c.x(), c.y(), c.z());
    }

    public Location localToWorldLocation(double localX, double localY, double localZ) {
        World world = Bukkit.getWorld(record.world());
        if (world == null) {
            return null;
        }
        Vec3 v = LoungeGeometry.billiardLocalToWorld(record.origin(), record.facing(), localX, localY, localZ);
        return new Location(world, v.x(), v.y(), v.z());
    }

    public static Vec3 computeCueLocalPos(double cueX, double cueZ, double aimAngleRad, double pullbackMeters) {
        double offset = CUE_BASE_OFFSET_METERS + Math.max(0.0, pullbackMeters);
        double aimDirX = Math.cos(aimAngleRad);
        double aimDirZ = Math.sin(aimAngleRad);
        double lx = cueX - aimDirX * offset;
        double lz = cueZ - aimDirZ * offset;
        double ly = BilliardPhysics.BALL_RADIUS + 0.02 + offset * Math.sin(Math.toRadians(Math.abs(CUE_PITCH_DEGREES)));
        return new Vec3(lx, ly, lz);
    }

    public static Vec3 pocketTrayLocalPos(int slotIndex) {
        int clamped = Math.max(0, Math.min(14, slotIndex));
        return new Vec3(1.34, -0.22, -0.35 + clamped * 0.05);
    }

    public static Material ballFallbackMaterial(int id) {
        if (id == 0) {
            return Material.SNOWBALL;
        }
        if (id == 8) {
            return Material.COAL;
        }
        if (id >= 1 && id <= 7) {
            return Material.MAGMA_CREAM;
        }
        return id % 2 == 0 ? Material.SLIME_BALL : Material.CLAY_BALL;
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

    public static void despawnWorldEntities(World world, Location center, String installId) {
        if (world == null || center == null || installId == null) {
            return;
        }
        for (Entity entity : world.getNearbyEntities(center, 6.0, 5.0, 6.0,
                e -> e instanceof ItemDisplay || e instanceof TextDisplay || e instanceof Interaction)) {
            PersistentDataContainer pdc = entity.getPersistentDataContainer();
            Byte marker = pdc.get(KEY_ENTITY_MARKER, PersistentDataType.BYTE);
            String ownerInstall = pdc.get(KEY_INSTALL_ID, PersistentDataType.STRING);
            if (marker != null && marker == (byte) 1 && installId.equals(ownerInstall)) {
                entity.remove();
            }
        }
    }

    private ItemDisplay spawnTableHalf(
            World world, BlockPos origin, Facing facing, double localX, String partTag, String modelId) {
        Location loc = toLocation(world,
                LoungeGeometry.billiardLocalToWorld(origin, facing, localX, -0.38, 0.0), facing.opposite().yawDegrees(), 0f);
        return world.spawn(loc, ItemDisplay.class, d -> {
            configureDisplayBase(d, partTag);
            d.setItemStack(modelItem(Material.DARK_OAK_SLAB, modelId));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });
    }

    private ItemDisplay spawnBallDisplay(World world, Location loc, BallState ball) {
        return world.spawn(loc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "ball_" + ball.id());
            d.setItemStack(modelItem(ballFallbackMaterial(ball.id()), "billiard_ball_" + ball.id()));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTeleportDuration(1);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(1);
            d.setTransformation(new Transformation(ZERO_VEC, toQuat(ball), BALL_SCALE_VEC, IDENTITY_QUAT));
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
        pdc.set(KEY_ENTITY_MARKER, PersistentDataType.BYTE, (byte) 1);
        pdc.set(KEY_INSTALL_ID, PersistentDataType.STRING, installId);
        pdc.set(KEY_PART, PersistentDataType.STRING, partTag);
    }

    private void clearTrackedRefs() {
        tableWest = null;
        tableEast = null;
        lamp = null;
        statusDisplay = null;
        cueDisplay = null;
        hitboxes.clear();
        ballDisplays.clear();
        ballsCurrentlyInTray.clear();
    }

    private static ItemStack modelItem(Material fallback, String modelId) {
        ItemStack stack = new ItemStack(fallback);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setItemModel(new NamespacedKey(NAMESPACE, modelId));
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static Quaternionf toQuat(BallState ball) {
        return new Quaternionf((float) ball.qx(), (float) ball.qy(), (float) ball.qz(), (float) ball.qw());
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
