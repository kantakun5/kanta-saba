package dev.fugu.lounge.cards;

import dev.fugu.lounge.billiards.BilliardTableVisuals;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.UnoColor;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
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
 * Manages all non-persistent Display and Interaction entities for a 2x2 Card Table.
 * Follows the MC 26.2 ItemDisplayRenderer Y-180 deg convention ({@code facing.opposite().yawDegrees()}).
 */
public final class CardTableVisuals {
    public static final double LAMP_LOCAL_Y = BilliardTableVisuals.LAMP_LOCAL_Y;
    public static final float LAMP_SCALE = 0.68f;
    public static final double STATUS_LOCAL_Y = BilliardTableVisuals.STATUS_LOCAL_Y;
    public static final double STATUS_LOCAL_Z = BilliardTableVisuals.STATUS_LOCAL_Z;
    public static final float STATUS_SCALE = BilliardTableVisuals.STATUS_SCALE;
    public static final double DECK_LOCAL_X = -0.22;
    public static final double DISCARD_LOCAL_X = 0.22;
    public static final float HITBOX_WIDTH = 1.95f;
    public static final float HITBOX_HEIGHT = 0.98f;

    private static final Color STATUS_BG_COLOR = Color.fromARGB(155, 28, 22, 16);
    private static final Vector3f ZERO_VEC = new Vector3f(0f, 0f, 0f);
    private static final Vector3f UNIT_SCALE = new Vector3f(1f, 1f, 1f);
    private static final Vector3f LAMP_SCALE_VEC = new Vector3f(LAMP_SCALE, LAMP_SCALE, LAMP_SCALE);
    private static final Quaternionf IDENTITY_QUAT = new Quaternionf();

    private final String installId;
    private InstallationRecord record;

    private ItemDisplay tableDisplay;
    private ItemDisplay lampDisplay;
    private TextDisplay statusDisplay;
    private ItemDisplay deckDisplay;
    private ItemDisplay discardDisplay;
    private Interaction hitbox;

    public CardTableVisuals(InstallationRecord record) {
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
                toLocation(world, LoungeGeometry.cardTableCenter(record.origin(), record.facing()), 0f, 0f),
                installId);
        clearTrackedRefs();

        BlockPos origin = record.origin();
        Facing facing = record.facing();
        String themeKey = record.feltTheme().key();
        float modelYaw = facing.opposite().yawDegrees();

        Location tableLoc = toLocation(
                world, LoungeGeometry.cardTableLocalToWorld(origin, facing, 0.0, -0.38, 0.0), modelYaw, 0f);
        tableDisplay = world.spawn(tableLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "card_table");
            d.setItemStack(modelItem(Material.DARK_OAK_SLAB, "card_table_" + themeKey));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
        });

        if (record.lampEnabled() && isLampSpaceClear(world, origin, facing)) {
            Location lampLoc = toLocation(
                    world, LoungeGeometry.cardTableLocalToWorld(origin, facing, 0.0, LAMP_LOCAL_Y, 0.0), modelYaw, 0f);
            lampDisplay = world.spawn(lampLoc, ItemDisplay.class, d -> {
                configureDisplayBase(d, "lamp");
                d.setItemStack(modelItem(Material.LANTERN, "billiard_lamp"));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, LAMP_SCALE_VEC, IDENTITY_QUAT));
            });
        }

        Location statusLoc = toLocation(
                world,
                LoungeGeometry.cardTableLocalToWorld(origin, facing, 0.0, STATUS_LOCAL_Y, STATUS_LOCAL_Z),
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

        Location hitLoc = toLocation(
                world, LoungeGeometry.cardTableLocalToWorld(origin, facing, 0.0, -0.88, 0.0), 0f, 0f);
        hitbox = world.spawn(hitLoc, Interaction.class, inter -> {
            tagEntity(inter, "hit_0");
            inter.setPersistent(false);
            inter.setInvulnerable(true);
            inter.setInteractionWidth(HITBOX_WIDTH);
            inter.setInteractionHeight(HITBOX_HEIGHT);
            inter.setResponsive(true);
        });
    }

    public void refresh(InstallationRecord updated, Component statusText) {
        this.record = Objects.requireNonNull(updated, "updated");
        despawn();
        spawnAll(statusText);
    }

    public void despawn() {
        removeIfValid(tableDisplay);
        removeIfValid(lampDisplay);
        removeIfValid(statusDisplay);
        removeIfValid(deckDisplay);
        removeIfValid(discardDisplay);
        removeIfValid(hitbox);
        clearTrackedRefs();

        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world != null) {
            despawnWorldEntities(world,
                toLocation(world, LoungeGeometry.cardTableCenter(record.origin(), record.facing()), 0f, 0f),
                installId);
        }
    }

    public void setStatus(Component text) {
        if (statusDisplay != null && statusDisplay.isValid()) {
            statusDisplay.text(text == null ? Component.empty() : text);
        }
    }

    /** Updates tabletop deck and discard pile 3D models at felt height (localY = 0.0). */
    public void syncProps(CardGameType gameType, boolean showDeck, String discardModelId) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        float modelYaw = record.facing().opposite().yawDegrees();
        if (showDeck && gameType != null && !gameType.isPokerTable()) {
            String deckModel = gameType == CardGameType.UNO ? "card_deck_uno" : "card_deck_trump";
            if (deckDisplay == null || !deckDisplay.isValid()) {
                Location loc = toLocation(
                        world,
                        LoungeGeometry.cardTableLocalToWorld(record.origin(), record.facing(), DECK_LOCAL_X, 0.0, 0.0),
                        modelYaw,
                        0f);
                deckDisplay = world.spawn(loc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "card_deck");
                    d.setItemStack(modelItem(Material.PAPER, deckModel));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                });
            } else {
                deckDisplay.setItemStack(modelItem(Material.PAPER, deckModel));
            }
        } else {
            removeIfValid(deckDisplay);
            deckDisplay = null;
        }

        if (discardModelId != null && !discardModelId.isBlank()) {
            if (discardDisplay == null || !discardDisplay.isValid()) {
                Location loc = toLocation(
                        world,
                        LoungeGeometry.cardTableLocalToWorld(record.origin(), record.facing(), DISCARD_LOCAL_X, 0.0, 0.0),
                        modelYaw,
                        0f);
                discardDisplay = world.spawn(loc, ItemDisplay.class, d -> {
                    configureDisplayBase(d, "card_discard");
                    d.setItemStack(modelItem(Material.PAPER, discardModelId));
                    d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                    d.setTransformation(new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT));
                });
            } else {
                discardDisplay.setItemStack(modelItem(Material.PAPER, discardModelId));
            }
        } else {
            removeIfValid(discardDisplay);
            discardDisplay = null;
        }
    }

    public static String unoDiscardModelId(UnoColor activeColor) {
        if (activeColor == null) {
            return "card_discard_uno_wild";
        }
        return switch (activeColor) {
            case RED -> "card_discard_uno_red";
            case YELLOW -> "card_discard_uno_yellow";
            case GREEN -> "card_discard_uno_green";
            case BLUE -> "card_discard_uno_blue";
            case WILD -> "card_discard_uno_wild";
        };
    }

    public Vec3 tableCenterWorld() {
        return LoungeGeometry.cardTableCenter(record.origin(), record.facing());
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
        Vec3 v = LoungeGeometry.cardTableLocalToWorld(record.origin(), record.facing(), localX, localY, localZ);
        return new Location(world, v.x(), v.y(), v.z());
    }

    public static boolean isLampSpaceClear(World world, BlockPos origin, Facing facing) {
        if (world == null) {
            return false;
        }
        Vec3 center = LoungeGeometry.cardTableCenter(origin, facing);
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
        tableDisplay = null;
        lampDisplay = null;
        statusDisplay = null;
        deckDisplay = null;
        discardDisplay = null;
        hitbox = null;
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
