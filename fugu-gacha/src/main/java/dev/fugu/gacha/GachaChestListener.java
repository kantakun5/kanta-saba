package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.TileState;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Chest ticket injector (D-030).
 *
 * <p>Player-placed chests are PDC-tagged and skipped. All other chests roll once per player.
 */
public final class GachaChestListener implements Listener {
    static final String PLACED_KEY_NAME = "player_placed_chest";

    private final GachaPullService pullService;
    private final GachaChestClaimStore claims;
    private final NamespacedKey placedKey;

    public GachaChestListener(
            JavaPlugin plugin, GachaPullService pullService, GachaChestClaimStore claims) {
        this.pullService = pullService;
        this.claims = claims;
        this.placedKey = new NamespacedKey(plugin, PLACED_KEY_NAME);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (!isChestMaterial(block)) {
            return;
        }
        if (!(block.getState() instanceof TileState tile)) {
            return;
        }
        tile.getPersistentDataContainer().set(placedKey, PersistentDataType.BYTE, (byte) 1);
        tile.update();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        List<Block> blocks = resolveChestBlocks(event);
        if (blocks.isEmpty()) {
            return;
        }
        if (isPlayerPlaced(blocks)) {
            return;
        }
        if (!claims.tryClaim(player.getUniqueId(), blocks.toArray(Block[]::new))) {
            return;
        }
        boolean endChest =
                blocks.get(0).getWorld().getEnvironment() == org.bukkit.World.Environment.THE_END
                        || blocks.get(0).getWorld().getEnvironment()
                                == org.bukkit.World.Environment.NETHER;
        // Visible so misses are not mistaken for "not rolling"
        player.sendMessage(
                "§7[ガチャ] 宝箱抽選 "
                        + (endChest ? "エンド／ネザー" : "オーバーワールド")
                        + " @"
                        + blocks.get(0).getX()
                        + ","
                        + blocks.get(0).getY()
                        + ","
                        + blocks.get(0).getZ());
        rollTickets(player, endChest);
    }

    /**
     * Same ticket rolls as opening a normal (overworld) dungeon chest — no claim store. Used by
     * Silk Touch Bridge procs.
     */
    public void rollOverworldChestTickets(Player player, Location at) {
        if (player == null || !player.isOnline()) {
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        String where =
                at == null
                        ? "?"
                        : at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ();
        player.sendMessage("§7[ガチャ] 宝箱抽選 シルクタッチ @" + where);
        rollTickets(player, false);
    }

    private void rollTickets(Player player, boolean endChest) {
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            double chancePct = chance(rarity, endChest);
            if (ThreadLocalRandom.current().nextDouble() * 100.0 >= chancePct) {
                continue;
            }
            pullService.deliverTicket(player, rarity, 1);
            player.sendMessage(
                    "§e宝箱チケット§r "
                            + GachaJaNames.ticketRarity(rarity)
                            + "（"
                            + String.format(Locale.ROOT, "%.3f", chancePct)
                            + "%）");
        }
    }

    boolean isPlayerPlaced(List<Block> blocks) {
        for (Block block : blocks) {
            if (block.getState() instanceof TileState tile
                    && tile.getPersistentDataContainer().has(placedKey, PersistentDataType.BYTE)) {
                return true;
            }
        }
        return false;
    }

    static List<Block> resolveChestBlocks(InventoryOpenEvent event) {
        List<Block> out = new ArrayList<>(2);
        InventoryHolder holder = event.getInventory().getHolder();
        if (holder instanceof Chest chest) {
            addUnique(out, chest.getBlock());
            return out;
        }
        if (holder instanceof DoubleChest doubleChest) {
            InventoryHolder left = doubleChest.getLeftSide();
            if (left instanceof Chest leftChest) {
                addUnique(out, leftChest.getBlock());
            }
            InventoryHolder right = doubleChest.getRightSide();
            if (right instanceof Chest rightChest) {
                addUnique(out, rightChest.getBlock());
            }
            if (!out.isEmpty()) {
                return out;
            }
        }
        Location loc = event.getInventory().getLocation();
        if (loc == null) {
            return List.of();
        }
        Block block = loc.getBlock();
        if (isChestMaterial(block)
                || (event.getInventory().getType() == InventoryType.CHEST
                        && isChestMaterial(block))) {
            addUnique(out, block);
        }
        return out;
    }

    static double chance(GachaTicketItems.Rarity rarity, boolean endChest) {
        // Independent rolls per rarity (D-030).
        // Anchors (user specified):
        // Normal: Common=3%, Poteto=7%, Dirt=15%, Legendary=0.008%
        // END:    Common=5%, Poteto=10%, Dirt=25%, Legendary=0.01%
        //
        // Other tiers are chosen to keep the curve smooth + monotonic by rarity.
        return switch (rarity) {
            case DIRT -> endChest ? 25.0 : 15.0;
            case POTETO -> endChest ? 10.0 : 7.0;
            case COMMON -> endChest ? 5.0 : 3.0;
            case UNCOMMON -> endChest ? 2.0 : 1.2;
            case RARE -> endChest ? 0.60 : 0.30;
            case EPIC -> endChest ? 0.18 : 0.09;
            case ULTIMATE -> endChest ? 0.06 : 0.03;
            case LEGENDARY -> endChest ? 0.01 : 0.008;
            case GODLIKE -> endChest ? 0.0030 : 0.0025;
            case MORIMORI -> endChest ? 0.0010 : 0.0009;
            case GOKUJO -> 0.0;
        };
    }

    static boolean isChestMaterial(Block block) {
        if (block == null) {
            return false;
        }
        Material type = block.getType();
        return type == Material.CHEST || type == Material.TRAPPED_CHEST;
    }

    private static void addUnique(List<Block> out, Block block) {
        if (block == null) {
            return;
        }
        for (Block existing : out) {
            if (existing.equals(block)) {
                return;
            }
        }
        out.add(block);
    }
}
