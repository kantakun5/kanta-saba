package dev.fugu.lounge.blackjack;

import dev.fugu.lounge.billiards.BilliardTableVisuals;
import dev.fugu.lounge.core.LoungeGeometry.BlockPos;
import dev.fugu.lounge.core.LoungeGeometry.Facing;
import dev.fugu.lounge.core.LoungeGeometry.Vec2;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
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
 * Manages all non-persistent Display and Interaction entities for a 3x2 World-Interactive
 * Blackjack Table, including 3D playing cards with shoe-to-felt slide interpolation,
 * 3D hole-card flip animation, denomination-aware 3D chip stacks, per-seat status badges,
 * overhead lamp, and MC 26.2 Y-180 model orientation.
 */
public final class BlackjackTableVisuals {
    public static final double LAMP_LOCAL_Y = BilliardTableVisuals.LAMP_LOCAL_Y;
    public static final double STATUS_LOCAL_Y = BilliardTableVisuals.STATUS_LOCAL_Y;
    public static final double STATUS_LOCAL_Z = BilliardTableVisuals.STATUS_LOCAL_Z;
    public static final float STATUS_SCALE = BilliardTableVisuals.STATUS_SCALE;
    public static final float DEALER_BADGE_SCALE = 0.42f;
    public static final float SEAT_BADGE_SCALE = 0.36f;
    public static final double BADGE_LOCAL_Y = 0.24;
    public static final int SLIDE_INTERPOLATION_TICKS = 6;
    public static final int FLIP_HALF_TICKS = 5;

    private static final Color STATUS_BG_COLOR = Color.fromARGB(155, 28, 22, 16);
    private static final Color BADGE_BG_COLOR = Color.fromARGB(165, 18, 24, 20);
    private static final Vector3f ZERO_VEC = new Vector3f(0f, 0f, 0f);
    private static final Vector3f UNIT_SCALE = new Vector3f(1f, 1f, 1f);
    private static final Quaternionf IDENTITY_QUAT = new Quaternionf();
    private static final Transformation REST_TRANSFORMATION =
            new Transformation(ZERO_VEC, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT);

    private static final Particle.DustOptions AIM_GOLD_DUST =
            new Particle.DustOptions(Color.fromRGB(255, 215, 70), 0.75f);
    private static final Particle.DustOptions WIN_GOLD_DUST =
            new Particle.DustOptions(Color.fromRGB(244, 211, 94), 0.95f);

    private static final class PendingSlide {
        final ItemDisplay display;
        int ticksRemaining;

        PendingSlide(ItemDisplay display, int ticksRemaining) {
            this.display = display;
            this.ticksRemaining = ticksRemaining;
        }
    }

    private static final class PendingFlip {
        final ItemDisplay display;
        final String faceUpModelId;
        int ticksRemaining;

        PendingFlip(ItemDisplay display, String faceUpModelId, int ticksRemaining) {
            this.display = display;
            this.faceUpModelId = faceUpModelId;
            this.ticksRemaining = ticksRemaining;
        }
    }

    private final String installId;
    private InstallationRecord record;

    private ItemDisplay tableWest;
    private ItemDisplay tableEast;
    private ItemDisplay lampDisplay;
    private TextDisplay statusDisplay;
    private TextDisplay dealerBadge;
    private final List<Interaction> hitboxes = new ArrayList<>(3);
    private final Map<String, ItemDisplay> cardDisplays = new HashMap<>();
    private final Map<String, String> cardModelIds = new HashMap<>();
    private final Map<Integer, ItemDisplay> seatChipDisplays = new HashMap<>();
    private final Map<Integer, ItemDisplay> insuranceChipDisplays = new HashMap<>();
    private final Map<Integer, TextDisplay> seatBadges = new HashMap<>();
    private final Map<String, PendingSlide> pendingSlides = new HashMap<>();
    private PendingFlip pendingHoleFlip;

    public BlackjackTableVisuals(InstallationRecord record) {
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
        despawnWorldEntities(world, installId, tableCenterLocation(world));
        clearTrackedRefs();

        BlockPos origin = record.origin();
        Facing facing = record.facing();
        String themeKey = record.feltTheme().key();
        float modelYaw = facing.opposite().yawDegrees();

        tableWest = spawnTableHalf(
                world, origin, facing, -0.75, "blackjack_table_west", "blackjack_table_west_" + themeKey);
        tableEast = spawnTableHalf(
                world, origin, facing, 0.75, "blackjack_table_east", "blackjack_table_east_" + themeKey);

        if (record.lampEnabled() && isLampSpaceClear(world, origin, facing)) {
            Location lampLoc = toLocation(
                    world,
                    BlackjackWorldGeometry.localToWorld(origin, facing, 0.0, LAMP_LOCAL_Y, 0.0),
                    modelYaw,
                    0f);
            lampDisplay = world.spawn(lampLoc, ItemDisplay.class, d -> {
                configureDisplayBase(d, "lamp");
                d.setItemStack(modelItem(Material.LANTERN, "billiard_lamp"));
                d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
                d.setBrightness(new Display.Brightness(15, 15));
                d.setTransformation(REST_TRANSFORMATION);
            });
        }

        Location statusLoc = toLocation(
                world,
                BlackjackWorldGeometry.localToWorld(origin, facing, 0.0, STATUS_LOCAL_Y, STATUS_LOCAL_Z),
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
            d.setLineWidth(240);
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
                    BlackjackWorldGeometry.localToWorld(
                            origin, facing, hitOffsets[i], -BlackjackWorldGeometry.TABLE_SURFACE_Y, 0.0),
                    0f,
                    0f);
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
        removeIfValid(dealerBadge);
        for (Interaction inter : hitboxes) {
            removeIfValid(inter);
        }
        for (ItemDisplay d : cardDisplays.values()) {
            removeIfValid(d);
        }
        for (ItemDisplay d : seatChipDisplays.values()) {
            removeIfValid(d);
        }
        for (ItemDisplay d : insuranceChipDisplays.values()) {
            removeIfValid(d);
        }
        for (TextDisplay d : seatBadges.values()) {
            removeIfValid(d);
        }
        clearTrackedRefs();

        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world != null) {
            despawnWorldEntities(world, installId, tableCenterLocation(world));
        }
    }

    private Location tableCenterLocation(World world) {
        Vec3 center = BlackjackWorldGeometry.tableCenter(record.origin(), record.facing());
        return new Location(world, center.x(), center.y(), center.z());
    }

    public void setStatus(Component text) {
        if (statusDisplay != null && statusDisplay.isValid()) {
            statusDisplay.text(text == null ? Component.empty() : text);
        }
    }

    /** Advances queued 1-tick slide transitions and 2-stage 3D hole-card flip animation. */
    public void tickAnimations() {
        if (!pendingSlides.isEmpty()) {
            Iterator<Map.Entry<String, PendingSlide>> it = pendingSlides.entrySet().iterator();
            while (it.hasNext()) {
                PendingSlide slide = it.next().getValue();
                slide.ticksRemaining--;
                if (slide.ticksRemaining <= 0) {
                    if (slide.display != null && slide.display.isValid()) {
                        slide.display.setInterpolationDelay(0);
                        slide.display.setInterpolationDuration(SLIDE_INTERPOLATION_TICKS);
                        slide.display.setTransformation(REST_TRANSFORMATION);
                    }
                    it.remove();
                }
            }
        }
        if (pendingHoleFlip != null) {
            pendingHoleFlip.ticksRemaining--;
            if (pendingHoleFlip.ticksRemaining <= 0) {
                PendingFlip flip = pendingHoleFlip;
                pendingHoleFlip = null;
                if (flip.display != null && flip.display.isValid()) {
                    flip.display.setItemStack(modelItem(Material.PAPER, flip.faceUpModelId));
                    cardModelIds.put(dealerCardKey(1), flip.faceUpModelId);
                    flip.display.setInterpolationDelay(0);
                    flip.display.setInterpolationDuration(FLIP_HALF_TICKS);
                    flip.display.setTransformation(REST_TRANSFORMATION);
                }
            }
        }
    }

    // ---- 3D Cards ----

    public static String dealerCardKey(int cardIndex) {
        return "dealer_" + cardIndex;
    }

    public static String playerCardKey(int seatIndex, int handIndex, int cardIndex) {
        return "seat_" + seatIndex + "_h" + handIndex + "_c" + cardIndex;
    }

    /**
     * Spawns (or updates) a 3D card on the felt. When newly spawned with {@code slideFromShoe=true},
     * starts at the card shoe launch offset and smoothly glides to its target position over
     * {@value #SLIDE_INTERPOLATION_TICKS} ticks.
     */
    public void showCard(String cardKey, Vec3 targetLocalPos, String modelId, boolean slideFromShoe) {
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null || cardKey == null || targetLocalPos == null || modelId == null) {
            return;
        }
        BlockPos origin = record.origin();
        Facing facing = record.facing();
        float modelYaw = facing.opposite().yawDegrees();
        Vec3 targetWorld = BlackjackWorldGeometry.localToWorld(
                origin, facing, targetLocalPos.x(), targetLocalPos.y(), targetLocalPos.z());
        Location targetLoc = toLocation(world, targetWorld, modelYaw, 0f);

        ItemDisplay existing = cardDisplays.get(cardKey);
        if (existing != null && existing.isValid()) {
            if (!modelId.equals(cardModelIds.get(cardKey))) {
                existing.setItemStack(modelItem(Material.PAPER, modelId));
                cardModelIds.put(cardKey, modelId);
            }
            existing.setTeleportDuration(4);
            existing.teleport(targetLoc);
            return;
        }

        Transformation initialTrans;
        if (slideFromShoe) {
            Vec3 shoeWorld = BlackjackWorldGeometry.shoeLaunchWorldPos(origin, facing);
            Vector3f startOffset = worldDeltaToDisplayLocal(
                    shoeWorld.x() - targetWorld.x(),
                    shoeWorld.y() - targetWorld.y(),
                    shoeWorld.z() - targetWorld.z(),
                    modelYaw);
            initialTrans = new Transformation(startOffset, IDENTITY_QUAT, UNIT_SCALE, IDENTITY_QUAT);
        } else {
            initialTrans = REST_TRANSFORMATION;
        }

        ItemDisplay spawned = world.spawn(targetLoc, ItemDisplay.class, d -> {
            configureDisplayBase(d, "card_" + cardKey);
            d.setItemStack(modelItem(Material.PAPER, modelId));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setInterpolationDelay(0);
            d.setInterpolationDuration(0);
            d.setTransformation(initialTrans);
        });
        cardDisplays.put(cardKey, spawned);
        cardModelIds.put(cardKey, modelId);

        if (slideFromShoe) {
            pendingSlides.put(cardKey, new PendingSlide(spawned, 1));
        }
    }

    /**
     * Triggers the 2-stage 3D lift-and-rotate flip animation on the dealer's hole card
     * ({@code dealer_1}) to reveal {@code revealedCard}.
     */
    public void startHoleCardFlip(BlackjackCard revealedCard) {
        if (revealedCard == null) {
            return;
        }
        String key = dealerCardKey(1);
        ItemDisplay hole = cardDisplays.get(key);
        if (hole == null || !hole.isValid()) {
            showCard(key, BlackjackWorldGeometry.dealerCardLocalPos(1, 2), revealedCard.modelId(), false);
            return;
        }
        pendingSlides.remove(key);
        Quaternionf halfFlip = new Quaternionf().rotateZ((float) (Math.PI / 2.0));
        Transformation liftTrans = new Transformation(
                new Vector3f(0f, 0.14f, 0f), halfFlip, UNIT_SCALE, IDENTITY_QUAT);
        hole.setInterpolationDelay(0);
        hole.setInterpolationDuration(FLIP_HALF_TICKS);
        hole.setTransformation(liftTrans);
        pendingHoleFlip = new PendingFlip(hole, revealedCard.modelId(), FLIP_HALF_TICKS);
    }

    public void removeCardsWithPrefix(String prefix) {
        Iterator<Map.Entry<String, ItemDisplay>> it = cardDisplays.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, ItemDisplay> e = it.next();
            if (e.getKey().startsWith(prefix)) {
                removeIfValid(e.getValue());
                cardModelIds.remove(e.getKey());
                pendingSlides.remove(e.getKey());
                it.remove();
            }
        }
    }

    public void clearAllCards() {
        for (ItemDisplay d : cardDisplays.values()) {
            removeIfValid(d);
        }
        cardDisplays.clear();
        cardModelIds.clear();
        pendingSlides.clear();
        pendingHoleFlip = null;
    }

    // ---- 3D Chip Stacks ----

    public void syncSeatChip(int seatIndex, long betCoins) {
        syncChipMap(
                seatChipDisplays,
                seatIndex,
                betCoins,
                BlackjackWorldGeometry.seatChipLocalPos(seatIndex),
                "seat_chip_" + seatIndex);
    }

    public void syncInsuranceChip(int seatIndex, long insuranceCoins) {
        syncChipMap(
                insuranceChipDisplays,
                seatIndex,
                insuranceCoins,
                BlackjackWorldGeometry.seatInsuranceChipLocalPos(seatIndex),
                "ins_chip_" + seatIndex);
    }

    private void syncChipMap(
            Map<Integer, ItemDisplay> map,
            int seatIndex,
            long amountCoins,
            Vec3 localPos,
            String partTag) {
        if (amountCoins <= 0L) {
            ItemDisplay old = map.remove(seatIndex);
            removeIfValid(old);
            return;
        }
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        String chipModel = chipModelForAmount(amountCoins);
        ItemDisplay existing = map.get(seatIndex);
        if (existing != null && existing.isValid()) {
            existing.setItemStack(modelItem(Material.GOLD_NUGGET, chipModel));
            return;
        }
        Location loc = toLocation(
                world,
                BlackjackWorldGeometry.localToWorld(
                        record.origin(), record.facing(), localPos.x(), localPos.y(), localPos.z()),
                record.facing().opposite().yawDegrees(),
                0f);
        ItemDisplay spawned = world.spawn(loc, ItemDisplay.class, d -> {
            configureDisplayBase(d, partTag);
            d.setItemStack(modelItem(Material.GOLD_NUGGET, chipModel));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(REST_TRANSFORMATION);
        });
        map.put(seatIndex, spawned);
    }

    public static String chipModelForAmount(long amountCoins) {
        if (amountCoins >= 10_000L) {
            return "bj_chip_10000";
        }
        if (amountCoins >= 5_000L) {
            return "bj_chip_5000";
        }
        if (amountCoins >= 1_000L) {
            return "bj_chip_1000";
        }
        if (amountCoins >= 500L) {
            return "bj_chip_500";
        }
        return "bj_chip_100";
    }

    // ---- Per-Seat & Dealer Compact TextDisplays ----

    public void setDealerBadge(Component text) {
        if (text == null || text.equals(Component.empty())) {
            removeIfValid(dealerBadge);
            dealerBadge = null;
            return;
        }
        if (dealerBadge != null && dealerBadge.isValid()) {
            dealerBadge.text(text);
            return;
        }
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        Location loc = toLocation(
                world,
                BlackjackWorldGeometry.localToWorld(
                        record.origin(),
                        record.facing(),
                        0.0,
                        BADGE_LOCAL_Y,
                        BlackjackWorldGeometry.DEALER_CARDS_LOCAL_Z),
                0f,
                0f);
        dealerBadge = spawnBadge(world, loc, "dealer_badge", DEALER_BADGE_SCALE, text);
    }

    public void setSeatBadge(int seatIndex, Component text) {
        if (text == null || text.equals(Component.empty())) {
            TextDisplay old = seatBadges.remove(seatIndex);
            removeIfValid(old);
            return;
        }
        TextDisplay existing = seatBadges.get(seatIndex);
        if (existing != null && existing.isValid()) {
            existing.text(text);
            return;
        }
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null) {
            return;
        }
        Vec2 seat = BlackjackWorldGeometry.seatLocalXZ(seatIndex);
        Location loc = toLocation(
                world,
                BlackjackWorldGeometry.localToWorld(
                        record.origin(),
                        record.facing(),
                        seat.u(),
                        BADGE_LOCAL_Y,
                        seat.v() + BlackjackWorldGeometry.SEAT_CARD_DELTA_Z * 0.5),
                0f,
                0f);
        seatBadges.put(seatIndex, spawnBadge(world, loc, "seat_badge_" + seatIndex, SEAT_BADGE_SCALE, text));
    }

    private TextDisplay spawnBadge(World world, Location loc, String partTag, float scale, Component text) {
        return world.spawn(loc, TextDisplay.class, d -> {
            configureDisplayBase(d, partTag);
            d.setBillboard(Display.Billboard.CENTER);
            d.setAlignment(TextDisplay.TextAlignment.CENTER);
            d.setShadowed(true);
            d.setViewRange(0.45f);
            d.setDefaultBackground(false);
            d.setBackgroundColor(BADGE_BG_COLOR);
            d.setLineWidth(160);
            d.setSeeThrough(false);
            d.text(text);
            d.setTransformation(new Transformation(
                    ZERO_VEC, IDENTITY_QUAT, new Vector3f(scale, scale, scale), IDENTITY_QUAT));
        });
    }

    // ---- Particles & Geometry Helpers ----

    public void spawnPrivateAimParticle(Player viewer, double localX, double localZ) {
        if (viewer == null || !viewer.isOnline()) {
            return;
        }
        World world = Bukkit.getServer() == null ? null : Bukkit.getWorld(record.world());
        if (world == null || !world.equals(viewer.getWorld())) {
            return;
        }
        Vec3 pos = BlackjackWorldGeometry.localToWorld(record.origin(), record.facing(), localX, 0.05, localZ);
        viewer.spawnParticle(
                Particle.DUST,
                pos.x(),
                pos.y(),
                pos.z(),
                4,
                0.06,
                0.02,
                0.06,
                0.0,
                AIM_GOLD_DUST);
    }

    public void spawnWinParticles(boolean blackjack) {
        Location center = tableCenterLocation();
        if (center == null || center.getWorld() == null) {
            return;
        }
        World world = center.getWorld();
        world.spawnParticle(
                Particle.DUST,
                center.clone().add(0.0, 0.28, 0.0),
                blackjack ? 34 : 18,
                0.85,
                0.22,
                0.45,
                0.0,
                WIN_GOLD_DUST);
        if (blackjack) {
            world.spawnParticle(
                    Particle.END_ROD,
                    center.clone().add(0.0, 0.32, 0.0),
                    14,
                    0.70,
                    0.25,
                    0.35,
                    0.02);
        }
    }

    public Vec3 tableCenterWorld() {
        return BlackjackWorldGeometry.tableCenter(record.origin(), record.facing());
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
        Vec3 center = BlackjackWorldGeometry.tableCenter(origin, facing);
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

    static Vector3f worldDeltaToDisplayLocal(double wx, double wy, double wz, float entityYawDeg) {
        Vector3f v = new Vector3f((float) wx, (float) wy, (float) wz);
        v.rotateY((float) Math.toRadians(entityYawDeg));
        return v;
    }

    private ItemDisplay spawnTableHalf(
            World world, BlockPos origin, Facing facing, double localX, String partTag, String modelId) {
        Location loc = toLocation(
                world,
                BlackjackWorldGeometry.localToWorld(origin, facing, localX, -0.38, 0.0),
                facing.opposite().yawDegrees(),
                0f);
        return world.spawn(loc, ItemDisplay.class, d -> {
            configureDisplayBase(d, partTag);
            d.setItemStack(modelItem(Material.WARPED_SLAB, modelId));
            d.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            d.setTransformation(REST_TRANSFORMATION);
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
        dealerBadge = null;
        hitboxes.clear();
        cardDisplays.clear();
        cardModelIds.clear();
        seatChipDisplays.clear();
        insuranceChipDisplays.clear();
        seatBadges.clear();
        pendingSlides.clear();
        pendingHoleFlip = null;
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
