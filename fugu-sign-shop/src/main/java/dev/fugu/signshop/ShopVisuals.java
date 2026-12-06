package dev.fugu.signshop;

import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.Inventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/** Auto wall-sign + floating ItemDisplay + price TextDisplay above chest. */
public final class ShopVisuals {
    public record FloatingVisuals(ItemDisplay item, TextDisplay priceLabel) {}

    /** Minecraft display view_range is ×64 (× client entity distance scaling). 15 / 64 ≈ 15 blocks. */
    static final float VIEW_RANGE_15_BLOCKS = 15f / 64f;

    private static final Map<UUID, Integer> STOCK_CACHE = new ConcurrentHashMap<>();

    private ShopVisuals() {}

    static int chunkCoord(int blockCoord) {
        return blockCoord >> 4;
    }

    static boolean isChunkLoaded(Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return false;
        }
        return loc.getWorld()
                .isChunkLoaded(chunkCoord(loc.getBlockX()), chunkCoord(loc.getBlockZ()));
    }

    public static BlockFace preferredFace(Player player) {
        // Front of the chest from the player's view = opposite of look direction.
        BlockFace facing = player.getFacing().getOppositeFace();
        if (facing == BlockFace.UP || facing == BlockFace.DOWN) {
            return BlockFace.SOUTH;
        }
        return facing;
    }

    public record SignSpot(Block block, BlockFace face) {}

    public static SignSpot findWallSignSpot(Block chest, BlockFace preferred) {
        BlockFace[] order = {
            preferred,
            preferred.getOppositeFace(),
            rotateY(preferred),
            rotateY(preferred).getOppositeFace()
        };
        for (BlockFace face : order) {
            Block candidate = chest.getRelative(face);
            if (candidate.getType().isAir()) {
                return new SignSpot(candidate, face);
            }
        }
        return null;
    }

    public static Block placeWallSign(Block chest, BlockFace preferred) {
        SignSpot spot = findWallSignSpot(chest, preferred);
        if (spot == null) {
            return null;
        }
        return placeWallSignAt(spot);
    }

    public static Block placeWallSignAt(SignSpot spot) {
        if (spot == null || spot.block() == null) {
            return null;
        }
        Block candidate = spot.block();
        candidate.setType(Material.OAK_WALL_SIGN, false);
        if (candidate.getBlockData() instanceof WallSign wall) {
            wall.setFacing(spot.face());
            candidate.setBlockData(wall, false);
        }
        return candidate;
    }

    public static void paintSign(Block signBlock, ShopRecord shop, ShopPricing pricing) {
        if (signBlock == null || !isChunkLoaded(signBlock.getLocation())) {
            return;
        }
        if (!(signBlock.getState() instanceof Sign sign)) {
            return;
        }
        int qty = stockForSign(shop);
        String modeLine = qty + "個 " + shop.mode().label();
        ShopPricing.Quote quote = pricing.quoteFor(shop);
        var side = sign.getSide(Side.FRONT);
        side.line(0, Component.text(ItemNames.japanese(shop.template())));
        side.line(1, Component.text(pricing.format(quote)));
        side.line(2, Component.text(modeLine, shop.mode().color()));
        side.line(3, Component.text(shop.ownerName()));
        sign.update(true);
    }

    /**
     * Live stock when the chest chunk is loaded (updating the cache); empty when the chunk is
     * unloaded so browse/search/timers never force synchronous chunk loads.
     */
    static OptionalInt stockIfLoaded(ShopRecord shop) {
        if (shop == null) {
            return OptionalInt.empty();
        }
        Location loc = shop.chestLocation();
        if (!isChunkLoaded(loc)) {
            return OptionalInt.empty();
        }
        Inventory inv = ChestStock.inventoryOf(loc.getBlock());
        int qty =
                shop.mode() == ShopMode.BUY
                        ? ChestStock.freeSpaceFor(inv, shop.template())
                        : ChestStock.countSimilar(inv, shop.template());
        STOCK_CACHE.put(shop.shopId(), qty);
        return OptionalInt.of(qty);
    }

    static void evictStockCache(UUID shopId) {
        if (shopId != null) {
            STOCK_CACHE.remove(shopId);
        }
    }

    static void recordStock(UUID shopId, int stock) {
        if (shopId != null) {
            STOCK_CACHE.put(shopId, Math.max(0, stock));
        }
    }

    /** 販売=チェスト在庫 / 買取=あと何個受け取れるか (unloaded chunks return cached or persisted count). */
    public static int stockForSign(ShopRecord shop) {
        OptionalInt live = stockIfLoaded(shop);
        if (live.isPresent()) {
            return live.getAsInt();
        }
        if (shop == null) {
            return 0;
        }
        return STOCK_CACHE.getOrDefault(shop.shopId(), shop.cachedStock());
    }

    public static FloatingVisuals spawnFloating(ShopRecord shop, ShopPricing pricing) {
        Location chest = shop.chestLocation();
        if (!isChunkLoaded(chest)) {
            return null;
        }
        World world = chest.getWorld();
        removeFloating(shop);

        Location itemAt = chest.clone().add(0.5, 0.95, 0.5);
        ItemDisplay item =
                world.spawn(
                        itemAt,
                        ItemDisplay.class,
                        display -> {
                            display.setItemStack(shop.template());
                            display.setBillboard(Display.Billboard.CENTER);
                            display.setViewRange(VIEW_RANGE_15_BLOCKS);
                            display.setPersistent(true);
                            display.setInvulnerable(true);
                            display.setGravity(false);
                            display.setShadowRadius(0f);
                            display.setShadowStrength(0f);
                            display.setTransformation(
                                    new Transformation(
                                            new Vector3f(0f, 0f, 0f),
                                            new AxisAngle4f(0f, 0f, 1f, 0f),
                                            new Vector3f(1.1f, 1.1f, 1.1f),
                                            new AxisAngle4f(0f, 0f, 1f, 0f)));
                            display.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.GROUND);
                            tag(display, shop);
                        });

        Location priceAt = chest.clone().add(0.5, 1.55, 0.5);
        String priceText = pricing.format(pricing.quoteFor(shop));
        TextDisplay price =
                world.spawn(
                        priceAt,
                        TextDisplay.class,
                        display -> {
                            display.text(
                                    Component.text(priceText)
                                            .color(shop.mode().color())
                                            .decorate(TextDecoration.BOLD));
                            display.setBillboard(Display.Billboard.CENTER);
                            display.setAlignment(TextDisplay.TextAlignment.CENTER);
                            display.setViewRange(VIEW_RANGE_15_BLOCKS);
                            display.setPersistent(true);
                            display.setInvulnerable(true);
                            display.setGravity(false);
                            display.setShadowed(true);
                            display.setSeeThrough(true);
                            display.setDefaultBackground(false);
                            display.setBackgroundColor(Color.fromARGB(90, 0, 0, 0));
                            display.setLineWidth(120);
                            display.setTransformation(
                                    new Transformation(
                                            new Vector3f(0f, 0f, 0f),
                                            new AxisAngle4f(0f, 0f, 1f, 0f),
                                            new Vector3f(0.85f, 0.85f, 0.85f),
                                            new AxisAngle4f(0f, 0f, 1f, 0f)));
                            tag(display, shop);
                        });

        return new FloatingVisuals(item, price);
    }

    public static void removeFloating(ShopRecord shop) {
        removeEntity(shop.displayEntityId().orElse(null));
        removeEntity(shop.priceLabelEntityId().orElse(null));
        Location chest = shop.chestLocation();
        if (!isChunkLoaded(chest)) {
            return;
        }
        for (Entity entity :
                chest.getWorld()
                        .getNearbyEntities(chest.clone().add(0.5, 1.35, 0.5), 0.9, 1.0, 0.9)) {
            if (entity instanceof ItemDisplay || entity instanceof TextDisplay) {
                String tagged =
                        entity.getPersistentDataContainer()
                                .get(ShopKeys.SHOP_ID, PersistentDataType.STRING);
                if (shop.shopId().toString().equals(tagged)) {
                    entity.remove();
                }
            }
        }
    }

    public static void removeSignBlock(ShopRecord shop) {
        if (!shop.hasDistinctSign()) {
            return;
        }
        Location loc = shop.signLocation();
        if (!isChunkLoaded(loc)) {
            return;
        }
        Block block = loc.getBlock();
        if (block.getType().name().contains("SIGN")) {
            block.setType(Material.AIR, false);
        }
    }

    public static void teardown(ShopRecord shop) {
        removeFloating(shop);
        removeSignBlock(shop);
    }

    public static boolean isSignMaterial(Material type) {
        return type != null && type.name().contains("SIGN");
    }

    private static void tag(Entity entity, ShopRecord shop) {
        entity.getPersistentDataContainer()
                .set(ShopKeys.SHOP_ID, PersistentDataType.STRING, shop.shopId().toString());
    }

    private static void removeEntity(java.util.UUID id) {
        if (id == null) {
            return;
        }
        for (World world : org.bukkit.Bukkit.getWorlds()) {
            Entity entity = world.getEntity(id);
            if (entity != null) {
                entity.remove();
                return;
            }
        }
    }

    private static BlockFace rotateY(BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            case WEST -> BlockFace.NORTH;
            default -> BlockFace.EAST;
        };
    }
}
