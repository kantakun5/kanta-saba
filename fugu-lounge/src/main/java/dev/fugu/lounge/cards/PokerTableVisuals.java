package dev.fugu.lounge.cards;

import dev.fugu.lounge.billiards.BilliardTableVisuals;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.ArrayList;
import java.util.List;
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
 * Manages all non-persistent Display and Interaction entities for a 3x2 Dedicated Poker Table.
 * Shares exact 3x2 geometry with Billiards and follows MC 26.2 Y-180 deg convention.
 */
public final class PokerTableVisuals {
    public static final double LAMP_LOCAL_Y = BilliardTableVisuals.LAMP_LOCAL_Y;
    public static final double STATUS_LOCAL_Y = BilliardTableVisuals.STATUS_LOCAL_Y;
    public static final double STATUS_LOCAL_Z = BilliardTableVisuals.STATUS_LOCAL_Z;
    public static final float STATUS_SCALE = BilliardTableVisuals.STATUS_SCALE;

    private static final Color STATUS_BG_COLOR = Color.fromARGB(155, 28, 22, 16);
    private static final Vector3f ZERO_VEC = new Vector3f(0f, 0f, 0f);
    private static final Vector3f UNIT_SCALE = new Vector3f(1f, 1f, 1f);
    private static final Quaternionf IDENTITY_QUAT = new Quaternionf();

    private final String installId;
    private InstallationRecord record;

    private ItemDisplay tableWest;
    private ItemDisplay tableEast;
    private ItemDisplay lampDisplay;
    private TextDisplay statusDisplay;
    private ItemDisplay communityCardsDisplay;
    private ItemDisplay potChipsDisplay;
    private ItemDisplay dealerButtonDisplay;
    private final List<Interaction> hitboxes = new ArrayList<>(3);

    public PokerTableVisuals(InstallationRecord record) {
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
        despawnWorldEntities(world,
                toLocation(world, LoungeGeometry.pokerTableCenter(record.origin(), record.facing()), 0f, 0f),
                installId);
        clearTrackedRefs();

        BlockPos origin = record.origin();
        Facing facing = record.facing();
        String themeKey = record.feltTheme().key();
        float modelYaw = facing.opposite().yawDegrees();

        tableWest = spawnTableHalf(world, origin, facing, -0.75, "poker_table_west", "poker_table_west_" + themeKey);
        tableEast = spawnTableHalf(world, origin, facing, 0.75, "poker_table_east", "poker_table_east_" + themeKey);

        if (record.lampEnabled() && isLampSpaceClear(world, origin, facing)) {
            Location lampLoc = toLocation(
                    world, LoungeGeometry.pokerLocalToWorld(origin, facing, 0.0, LAMP_LOCAL_Y, 0.0), modelYaw, 0f);
            lampDisplay = world.spawn(lampLoc, ItemDisplay.class, d -> {
                configureDisplayBase(d, "lamp");
                d.setItemStack(modelItem(Material.LANTERN, "billiard_lamp"));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
            });
        }

        Location statusLoc = toLocation(
                world, LoungeGeometry.pokerLocalToWorld(origin, facing, 0.0, STATUS_LOCAL_Y, STATUS_LOCAL_Z), 0f, 0f);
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
                    world, LoungeGeometry.pokerLocalToWorld(origin, facing, hitOffsets[i], -0.88, 0.0), 0f, 0f);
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
        removeIfValid(communityCardsDisplay);
        removeIfValid(potChipsDisplay);
        removeIfValid(dealerButtonDisplay);
        for (Interaction inter : hitboxes) {
            removeIfValid(inter);
        }
        clearTrackedRefs();

        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world != null) {
            despawnWorldEntities(world,
                toLocation(world, LoungeGeometry.pokerTableCenter(record.origin(), record.facing()), 0f, 0f),
                installId);
        }
    }

    public void setStatus(Component text) {
        if (statusDisplay != null && statusDisplay.isValid()) {
            statusDisplay.text(text == null ? Component.empty() : text);
        }
    }

    /**
     * Synchronizes dynamic 3D tabletop poker props at localY = 0.0 (felt surface):
     * community cards (shown once flop is dealt), pot chip stack, and rotating dealer button.
     */
    public void syncProps(
            boolean activeMatch,
            int communityCardCount,
            long potChips,
            long totalTableChips,
            int dealerSeat,
            int playerCount) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        float modelYaw = record.facing().opposite().yawDegrees();

        if (activeMatch && communityCardCount >= 3) {
            if (communityCardsDisplay == null || !communityCardsDisplay.isValid()) {
                Location loc = toLocation(
                        world, LoungeGeometry.pokerLocalToWorld(record.origin(), record.facing(), 0.0, 0.0, -0.04), modelYaw, 0f);
                communityCardsDisplay = world.spawn(loc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "poker_community");
                    d.setItemStack(modelItem(Material.PAPER, "poker_community_cards"));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                });
            }
        } else {
            removeIfValid(communityCardsDisplay);
            communityCardsDisplay = null;
        }

        if (activeMatch && potChips > 0L) {
            String potModel = potModelForSize(potChips, totalTableChips);
            float potScale = potScaleForSize(potChips, totalTableChips);
            Vector3f scaleVec = new Vector3f(potScale, potScale, potScale);
            if (potChipsDisplay == null || !potChipsDisplay.isValid()) {
                Location loc = toLocation(
                        world, LoungeGeometry.pokerLocalToWorld(record.origin(), record.facing(), 0.0, 0.0, 0.20), modelYaw, 0f);
                potChipsDisplay = world.spawn(loc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "poker_pot");
                    d.setItemStack(modelItem(Material.GOLD_NUGGET, potModel));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, scaleVec, IDENTITY_QUAT));
                });
            } else {
                potChipsDisplay.setItemStack(modelItem(Material.GOLD_NUGGET, potModel));
                potChipsDisplay.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, scaleVec, IDENTITY_QUAT));
            }
        } else {
            removeIfValid(potChipsDisplay);
            potChipsDisplay = null;
        }

        if (activeMatch && playerCount >= 2 && dealerSeat >= 0) {
            Vec3 btnLocal = dealerButtonLocalPos(dealerSeat, playerCount);
            Location btnLoc = toLocation(
                    world,
                    LoungeGeometry.pokerLocalToWorld(record.origin(), record.facing(), btnLocal.x(), 0.0, btnLocal.z()),
                    modelYaw,
                    0f);
            if (dealerButtonDisplay == null || !dealerButtonDisplay.isValid()) {
                dealerButtonDisplay = world.spawn(btnLoc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "poker_dealer");
                    d.setItemStack(modelItem(Material.QUARTZ, "poker_dealer_button"));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTeleportDuration(2);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                });
            } else {
                dealerButtonDisplay.teleport(btnLoc);
            }
        } else {
            removeIfValid(dealerButtonDisplay);
            dealerButtonDisplay = null;
        }
    }

    public static String potModelForSize(long potChips, long totalTableChips) {
        long denom = Math.max(1L, totalTableChips);
        double ratio = (double) potChips / denom;
        if (ratio >= 0.45) {
            return "poker_chip_pot_high";
        }
        if (ratio >= 0.16) {
            return "poker_chip_pot_mid";
        }
        return "poker_chip_pot_low";
    }

    public static float potScaleForSize(long potChips, long totalTableChips) {
        long denom = Math.max(1L, totalTableChips);
        double ratio = Math.max(0.0, Math.min(1.0, (double) potChips / denom));
        return (float) (0.90 + ratio * 0.35);
    }

    /** Computes a clean felt position near the dealer seat around the 3x2 oval. */
    public static Vec3 dealerButtonLocalPos(int dealerSeat, int playerCount) {
        int count = Math.max(2, Math.min(6, playerCount));
        int seat = Math.floorMod(dealerSeat, count);
        double angle = -Math.PI / 2.0 + (2.0 * Math.PI * seat) / count;
        double lx = 0.85 * Math.cos(angle);
        double lz = 0.42 * Math.sin(angle);
        return new Vec3(lx, 0.0, lz);
    }

    public Vec3 tableCenterWorld() {
        return LoungeGeometry.pokerTableCenter(record.origin(), record.facing());
    }

    public Location tableCenterLocation() {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return null;
        }
        Vec3 c = tableCenterWorld();
        return new Location(world, c.x(), c.y(), c.z());
    }

    public Location localToWorldLocation(double localX, double localY, double localZ) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return null;
        }
        Vec3 v = LoungeGeometry.pokerLocalToWorld(record.origin(), record.facing(), localX, localY, localZ);
        return new Location(world, v.x(), v.y(), v.z());
    }

    public static boolean isLampSpaceClear(World world, BlockPos origin, Facing facing) {
        if (world == null) {
            return false;
        }
        Vec3 center = LoungeGeometry.pokerTableCenter(origin, facing);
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
                LoungeGeometry.pokerLocalToWorld(origin, facing, localX, -0.38, 0.0),
                facing.opposite().yawDegrees(),
                0f);
        return world.spawn(loc, ItemDisplay.class, d -> {
            configureDisplayBase(d, partTag);
            d.setItemStack(modelItem(Material.DARK_OAK_SLAB, modelId));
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
        communityCardsDisplay = null;
        potChipsDisplay = null;
        dealerButtonDisplay = null;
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
