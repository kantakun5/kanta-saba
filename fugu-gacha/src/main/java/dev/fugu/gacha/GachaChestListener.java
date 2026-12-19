package dev.fugu.gacha;

import dev.fugu.api.protect.RegionProbeContext;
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
 * Chest ticket injector (D-030) + B-248 CHEST pity (design 5.1).
 *
 * <p>Player-placed chests are PDC-tagged and skipped. All other chests roll once per player for
 * the existing natural probabilities. The pity path (default OFF) additionally requires an
 * independently proven natural-generation stamp ({@code ChunkPopulateEvent} candidate stamp on a
 * non-placed chest) plus the ledger canonical claim insert; unstamped legacy chests are counted
 * as {@code PROVENANCE_UNVERIFIED_SKIPPED} and never advance the pity streak.
 */
public final class GachaChestListener implements Listener {
    static final String PLACED_KEY_NAME = "player_placed_chest";
    static final String PROVENANCE_KEY_NAME = "natural_chest_provenance";

    private final GachaPullService pullService;
    private final GachaChestClaimStore claims;
    private final NamespacedKey placedKey;
    private final NamespacedKey legacyPlacedKey = NamespacedKey.fromString("fugu:player_placed_chest");
    private final NamespacedKey provenanceKey;
    private volatile GachaLedgerDb ledger;
    private volatile GachaDropPityService dropPityService;
    private volatile GachaDropPityPolicy policy;

    public GachaChestListener(
            JavaPlugin plugin, GachaPullService pullService, GachaChestClaimStore claims) {
        this.pullService = pullService;
        this.claims = claims;
        this.placedKey = new NamespacedKey(plugin, PLACED_KEY_NAME);
        this.provenanceKey = new NamespacedKey(plugin, PROVENANCE_KEY_NAME);
    }

    /** B-248 wiring: ledger + policy + pity service (null-safe; natural rolls always preserved). */
    public void bindLedger(
            GachaLedgerDb ledgerDb, GachaDropPityService pityService, GachaDropPityPolicy policy) {
        this.ledger = ledgerDb;
        this.dropPityService = pityService;
        this.policy = policy;
    }

    @org.bukkit.event.EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChunkPopulate(org.bukkit.event.world.ChunkPopulateEvent event) {
        if (event.getChunk() == null) {
            return;
        }
        for (org.bukkit.block.BlockState state : event.getChunk().getTileEntities()) {
            if (state instanceof org.bukkit.block.Chest chest
                    && isNaturalLootChest(chest)
                    && !isPlacedMarked(chest)) {
                // Candidate stamp only: coordinate-bound string (worldUuid:x,y,z:uuid).
                chest.getPersistentDataContainer()
                        .set(
                                provenanceKey,
                                org.bukkit.persistence.PersistentDataType.STRING,
                                provenanceStamp(chest.getBlock()));
                chest.update();
            }
        }
    }

    static boolean isNaturalLootChest(org.bukkit.block.Chest chest) {
        if (chest == null || chest.getLootTable() == null) {
            return false;
        }
        org.bukkit.NamespacedKey key = chest.getLootTable().getKey();
        return key != null && key.toString().startsWith("minecraft:chests/");
    }

    static String provenanceStamp(Block block) {
        return block.getWorld().getUID()
                + ":"
                + block.getX()
                + ":"
                + block.getY()
                + ":"
                + block.getZ()
                + ":"
                + java.util.UUID.randomUUID();
    }

    private boolean isPlacedMarked(org.bukkit.block.Chest chest) {
        var pdc = chest.getPersistentDataContainer();
        return pdc.has(placedKey, PersistentDataType.BYTE)
                || (legacyPlacedKey != null && pdc.has(legacyPlacedKey, PersistentDataType.BYTE));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        // B-279 A-4 (CB131): synthetic probe placements are not real player placements —
        // never stamp the placed-chest mark for them.
        if (RegionProbeContext.isProbing()) {
            return;
        }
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
            if (ledger != null && ledger.isOpen()) {
                ledger.incrementMetric(GachaDropPitySource.CHEST, "INELIGIBLE_REJECTED");
            }
            return;
        }
        boolean endChest =
                blocks.get(0).getWorld().getEnvironment() == org.bukkit.World.Environment.THE_END
                        || blocks.get(0).getWorld().getEnvironment()
                                == org.bukkit.World.Environment.NETHER;
        boolean ledgerPath =
                ledger != null && ledger.isOpen() && !ledger.isFailClosed();
        String attemptId = java.util.UUID.randomUUID().toString();
        boolean worldAllowed =
                policy == null || policy.chestWorldAllowed(blocks.get(0).getWorld().getName());
        if (ledgerPath) {
            boolean pityEnabled =
                    policy != null && policy.chestEnabled() && dropPityService != null;
            if (pityEnabled && !worldAllowed) {
                ledger.incrementMetric(GachaDropPitySource.CHEST, "INELIGIBLE_REJECTED");
            }
            if (pityEnabled && worldAllowed && isProvenanceVerified(blocks)) {
                // Claim insert + pity evaluation in ONE ledger transaction.
                List<String> natural = rollChestNaturals(endChest);
                GachaLedgerDb.DropPityEvaluation eval;
                try {
                    eval =
                            ledger.inTransaction(
                                    conn -> {
                                        ledger.tryInsertChestClaimsTx(
                                                conn, chestClaimRows(player, blocks, attemptId));
                                        return dropPityService.evaluateChestTx(
                                                conn, player.getUniqueId(), "chest:" + attemptId, endChest,
                                                natural);
                                    });
                } catch (RuntimeException ex) {
                    pluginLogger().log(java.util.logging.Level.WARNING, "chest pity TX failed", ex);
                    return;
                }
                player.sendMessage(chestRollMessage(blocks, endChest));
                for (String raw : eval.grantedRarities()) {
                    GachaTicketItems.Rarity rarity = GachaTicketItems.Rarity.parse(raw).orElse(null);
                    if (rarity != null) {
                        pullService.deliverTicket(player, rarity, 1);
                        player.sendMessage(
                                "§e宝箱チケット§r " + GachaJaNames.ticketRarity(rarity)
                                        + (eval.pityTriggered() ? "（天井確定）" : ""));
                    }
                }
                if (eval.pityTriggered()) {
                    player.sendMessage("§e宝箱天井§r 10個目で確定チケット！");
                }
                return;
            }
            // Ledger claim is the once-per-player gate in ledger mode (both halves atomically).
            if (!tryInsertLedgerClaims(player, blocks, attemptId)) {
                return;
            }
            player.sendMessage(chestRollMessage(blocks, endChest));
            if (pityEnabled && worldAllowed) {
                // Old/unverifiable chest: natural roll only, pity does not advance.
                ledger.incrementMetric(GachaDropPitySource.CHEST, "PROVENANCE_UNVERIFIED_SKIPPED");
            }
            rollTickets(player, endChest);
            return;
        }
        if (ledger != null) {
            // Ledger bound but unavailable: fail closed (no YAML claim fallback rolls).
            return;
        }
        if (!claims.tryClaim(player.getUniqueId(), blocks.toArray(Block[]::new))) {
            return;
        }
        // Visible so misses are not mistaken for "not rolling"
        player.sendMessage(chestRollMessage(blocks, endChest));
        rollTickets(player, endChest);
    }

    private static String chestRollMessage(List<Block> blocks, boolean endChest) {
        return "§7[ガチャ] 宝箱抽選 "
                + (endChest ? "エンド／ネザー" : "オーバーワールド")
                + " @"
                + blocks.get(0).getX()
                + ","
                + blocks.get(0).getY()
                + ","
                + blocks.get(0).getZ();
    }

    boolean isProvenanceVerified(List<Block> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return false;
        }
        for (Block block : blocks) {
            if (!(block.getState() instanceof TileState tile)
                    || tile.getPersistentDataContainer().has(placedKey, PersistentDataType.BYTE)
                    || (legacyPlacedKey != null
                            && tile.getPersistentDataContainer()
                                    .has(legacyPlacedKey, PersistentDataType.BYTE))) {
                return false;
            }
            String stamp =
                    tile.getPersistentDataContainer()
                            .get(provenanceKey, PersistentDataType.STRING);
            if (stamp == null || !stampMatchesCoordinate(stamp, block)) {
                return false;
            }
        }
        return true;
    }

    static boolean stampMatchesCoordinate(String stamp, Block block) {
        if (stamp == null || block == null || block.getWorld() == null) {
            return false;
        }
        String[] parts = stamp.split(":", -1);
        if (parts.length != 5) {
            return false;
        }
        try {
            return parts[0].equalsIgnoreCase(block.getWorld().getUID().toString())
                    && Integer.parseInt(parts[1]) == block.getX()
                    && Integer.parseInt(parts[2]) == block.getY()
                    && Integer.parseInt(parts[3]) == block.getZ()
                    && java.util.UUID.fromString(parts[4]) != null;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private List<GachaLedgerDb.ChestClaimRow> chestClaimRows(
            Player player, List<Block> blocks, String attemptId) {
        Block min =
                blocks.stream()
                        .min(
                                java.util.Comparator.comparingInt(Block::getX)
                                        .thenComparingInt(Block::getY)
                                        .thenComparingInt(Block::getZ))
                        .orElse(blocks.get(0));
        String canonical =
                min.getWorld().getUID() + ":" + min.getX() + "," + min.getY() + "," + min.getZ();
        List<GachaLedgerDb.ChestClaimRow> rows = new ArrayList<>();
        for (Block block : blocks) {
            rows.add(
                    new GachaLedgerDb.ChestClaimRow(
                            player.getUniqueId(), block.getWorld().getUID(), block.getX(),
                            block.getY(), block.getZ(), canonical, attemptId,
                            "chunk-populate-candidate", 0L));
        }
        return rows;
    }

    private List<String> rollChestNaturals(boolean endChest) {
        List<String> natural = new ArrayList<>();
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            double chancePct = chance(rarity, endChest);
            if (ThreadLocalRandom.current().nextDouble() * 100.0 < chancePct) {
                natural.add(rarity.name());
            }
        }
        return natural;
    }

    private java.util.logging.Logger pluginLogger() {
        return pullService == null
                ? java.util.logging.Logger.getLogger("FuguGacha")
                : org.bukkit.Bukkit.getLogger();
    }

    private boolean tryInsertLedgerClaims(Player player, List<Block> blocks, String attemptId) {
        Block min = blocks.stream()
                .min(java.util.Comparator.comparingInt(Block::getX)
                        .thenComparingInt(Block::getY)
                        .thenComparingInt(Block::getZ))
                .orElse(blocks.get(0));
        String canonical =
                min.getWorld().getUID() + ":" + min.getX() + "," + min.getY() + "," + min.getZ();
        List<GachaLedgerDb.ChestClaimRow> rows = new ArrayList<>();
        for (Block block : blocks) {
            rows.add(
                    new GachaLedgerDb.ChestClaimRow(
                            player.getUniqueId(), block.getWorld().getUID(),
                            block.getX(), block.getY(), block.getZ(),
                            canonical, attemptId, "chunk-populate-candidate", 0L));
        }
        return ledger.tryInsertChestClaims(rows);
    }

    private void rollTicketsWithPity(Player player, boolean endChest, String attemptId) {
        List<String> natural = new ArrayList<>();
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            double chancePct = chance(rarity, endChest);
            if (ThreadLocalRandom.current().nextDouble() * 100.0 < chancePct) {
                natural.add(rarity.name());
            }
        }
        GachaLedgerDb.DropPityEvaluation eval =
                dropPityService.evaluateChest(player, "chest:" + attemptId, endChest, natural);
        for (String raw : eval.grantedRarities()) {
            GachaTicketItems.Rarity rarity = GachaTicketItems.Rarity.parse(raw).orElse(null);
            if (rarity != null) {
                player.sendMessage(
                        "§e宝箱チケット§r " + GachaJaNames.ticketRarity(rarity)
                                + (eval.pityTriggered() ? "（天井確定）" : ""));
            }
        }
        if (eval.pityTriggered()) {
            player.sendMessage("§e宝箱天井§r 10個目で確定チケット！");
        }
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
                    && (tile.getPersistentDataContainer().has(placedKey, PersistentDataType.BYTE)
                            || (legacyPlacedKey != null
                                    && tile.getPersistentDataContainer()
                                            .has(legacyPlacedKey, PersistentDataType.BYTE)))) {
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
