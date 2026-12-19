package dev.fugu.raid;

import dev.fugu.raid.actionbar.RaidActionBarCompat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.FaceAttachable;
import org.bukkit.block.data.type.Switch;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Manages deterministic Wave 3A exploration gimmicks ({@code LOCKED_VAULT}, {@code BREAKER},
 * {@code ALTAR_OF_GREED}, {@code AMBUSH}) and raid keys without altering the 39 static room
 * templates or world geometry invariants.
 */
public final class RaidGimmickService implements Listener {
    public static final NamespacedKey RAID_KEY_TIER_KEY =
            Objects.requireNonNull(NamespacedKey.fromString("fugu_raid:raid_key_tier"));
    public static final double ALTAR_LOOT_BONUS = 0.35;
    public static final double ALTAR_MOB_ATK_MULTIPLIER = 1.20;
    public static final int ALTAR_THREAT_BONUS = 30;
    public static final double AMBUSH_LOOT_BONUS = 0.15;
    public static final int AMBUSH_MOB_COUNT = 3;
    private static final long GIMMICK_SEED_SALT = 0x3C6EF372FE94F82AL;

    public record BlockPos(int x, int y, int z) {
        static BlockPos of(Block block) {
            return new BlockPos(block.getX(), block.getY(), block.getZ());
        }
    }

    private final JavaPlugin plugin;
    private final RaidConfig config;
    private final RaidWorldService worldService;
    private final RaidMobService mobService;

    private final Set<BlockPos> lockedVaultChests = ConcurrentHashMap.newKeySet();
    private final Set<Integer> breakerActivatedFloors = ConcurrentHashMap.newKeySet();
    private final Set<Integer> secondaryUnlockedFloors = ConcurrentHashMap.newKeySet();
    private final Set<UUID> ambushMobUuids = ConcurrentHashMap.newKeySet();

    private volatile RaidRunService runService;
    private volatile RaidDownedService downedService;
    private volatile RaidDecorDisplayService decorService;
    private volatile RaidEncounterService encounterService;
    private volatile World activeWorld;
    private volatile String activeRunId;
    private volatile RaidTier activeTier;
    private volatile int activePartySize = 1;
    private volatile RaidBuildPlan activePlan;

    private volatile RaidCell lockedVaultCell;
    private volatile boolean vaultUnlocked;
    private volatile RaidCell breakerCell;
    private volatile BlockPos breakerPos;
    private volatile RaidCell altarCell;
    private volatile BlockPos altarPos;
    private volatile int breakerTargetSecondaryFloor = -1;
    private volatile boolean greedCurseActive;
    private volatile RaidCell ambushCell;
    private volatile boolean ambushTriggered;
    private volatile boolean ambushCleared;
    private volatile double gimmickLootBonus;

    public RaidGimmickService(
            JavaPlugin plugin,
            RaidConfig config,
            RaidWorldService worldService,
            RaidMobService mobService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.worldService = Objects.requireNonNull(worldService, "worldService");
        this.mobService = mobService;
    }

    public void bindRunService(RaidRunService runService) {
        this.runService = runService;
    }

    public void bindDownedService(RaidDownedService downedService) {
        this.downedService = downedService;
    }

    public void bindDecorService(RaidDecorDisplayService decorService) {
        this.decorService = decorService;
    }

    public void bindEncounterService(RaidEncounterService encounterService) {
        this.encounterService = encounterService;
    }

    public RaidDecorPlan.GimmickVisualSnapshot visualSnapshot() {
        Set<Integer> unlocked = new HashSet<>(secondaryUnlockedFloors);
        unlocked.addAll(breakerActivatedFloors);
        int bFloor =
                breakerCell != null
                        ? breakerCell.floor()
                        : (breakerTargetSecondaryFloor >= 0 ? breakerTargetSecondaryFloor : -1);
        return new RaidDecorPlan.GimmickVisualSnapshot(
                breakerPos,
                bFloor,
                altarPos,
                Set.copyOf(lockedVaultChests),
                vaultUnlocked,
                Set.copyOf(unlocked));
    }

    // ------------------------------------------------------------------ Key Item Utilities

    public static ItemStack createRaidKey(String runId, int keyTier) {
        if (runId == null || runId.isBlank()) {
            return null;
        }
        int tierVal = Math.max(1, keyTier);
        ItemStack key = new ItemStack(Material.TRIPWIRE_HOOK, 1);
        ItemMeta meta = key.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text("レイド鍵 (Tier " + tierVal + ")", NamedTextColor.GOLD));
            meta.lore(
                    List.of(
                            Component.text("施錠金庫または予備脱出を解錠する", NamedTextColor.GRAY),
                            Component.text("持参して対象を右クリックで 1 本消費", NamedTextColor.YELLOW)));
            RaidItemModels.apply(meta, RaidItemModels.RAID_KEY);
            meta.getPersistentDataContainer().set(RAID_KEY_TIER_KEY, PersistentDataType.INTEGER, tierVal);
            key.setItemMeta(meta);
        }
        RaidLootTag.markActiveRun(key, runId);
        return key;
    }

    public static boolean isRaidKey(ItemStack stack) {
        if (stack == null
                || stack.getType().isAir()
                || RaidTacticalItems.isTacticalItem(stack)
                || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta != null
                && meta.getPersistentDataContainer().has(RAID_KEY_TIER_KEY, PersistentDataType.INTEGER);
    }

    public static boolean isCurrentRunKey(ItemStack stack, String activeRunId) {
        if (!isRaidKey(stack)) {
            return false;
        }
        if (activeRunId == null || activeRunId.isBlank()) {
            return true;
        }
        return RaidLootTag.isCurrentRunLoot(stack, activeRunId);
    }

    public static int countKeys(Player player, String activeRunId) {
        if (player == null || player.getInventory() == null) {
            return 0;
        }
        PlayerInventory inv = player.getInventory();
        int count = 0;
        ItemStack[] storage = inv.getStorageContents();
        if (storage != null) {
            for (ItemStack s : storage) {
                if (isCurrentRunKey(s, activeRunId)) {
                    count += Math.max(0, s.getAmount());
                }
            }
        }
        ItemStack off = inv.getItemInOffHand();
        if (isCurrentRunKey(off, activeRunId)) {
            count += Math.max(0, off.getAmount());
        }
        return count;
    }

    public static boolean consumeOneKey(Player player, String activeRunId) {
        if (player == null || player.getInventory() == null) {
            return false;
        }
        PlayerInventory inv = player.getInventory();
        ItemStack[] storage = inv.getStorageContents();
        if (storage != null) {
            for (int i = 0; i < storage.length; i++) {
                ItemStack stack = storage[i];
                if (isCurrentRunKey(stack, activeRunId)) {
                    int amt = stack.getAmount();
                    if (amt <= 1) {
                        inv.setItem(i, null);
                    } else {
                        stack.setAmount(amt - 1);
                        inv.setItem(i, stack);
                    }
                    return true;
                }
            }
        }
        ItemStack off = inv.getItemInOffHand();
        if (isCurrentRunKey(off, activeRunId)) {
            int amt = off.getAmount();
            if (amt <= 1) {
                inv.setItemInOffHand(null);
            } else {
                off.setAmount(amt - 1);
                inv.setItemInOffHand(off);
            }
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ Run Initialization & Cleanup

    public void startRun(
            World world,
            RaidBuildPlan plan,
            String runId,
            RaidTier tier,
            int partySize,
            long seed) {
        resetAndClearWorldBlocks();
        if (world == null || plan == null || runId == null || runId.isBlank()) {
            return;
        }
        this.activeWorld = world;
        this.activePlan = plan;
        this.activeRunId = runId;
        this.activeTier = tier != null ? tier : RaidTier.TIER_1;
        this.activePartySize = Math.max(1, partySize);

        RaidLayout layout = plan.layout();
        SplittableRandom rng = new SplittableRandom(RaidTreasureGenerator.mix64(seed ^ GIMMICK_SEED_SALT));
        planGimmicks(layout, plan, rng);
        placeGimmickProps(world, layout);
        seedGuaranteedKeyInChest(world, plan, runId, this.activeTier);
    }

    public void resetAndClearWorldBlocks() {
        World world = this.activeWorld;
        BlockPos bPos = this.breakerPos;
        BlockPos aPos = this.altarPos;
        if (world != null && Bukkit.getServer() != null) {
            clearPlacedBlock(world, bPos, Material.LEVER);
            clearPlacedBlock(world, aPos, Material.CRYING_OBSIDIAN);
        }
        this.activeWorld = null;
        this.activePlan = null;
        this.activeRunId = null;
        this.activeTier = null;
        this.activePartySize = 1;
        this.lockedVaultCell = null;
        this.lockedVaultChests.clear();
        this.vaultUnlocked = false;
        this.breakerCell = null;
        this.breakerPos = null;
        this.breakerTargetSecondaryFloor = -1;
        this.breakerActivatedFloors.clear();
        this.secondaryUnlockedFloors.clear();
        this.altarCell = null;
        this.altarPos = null;
        this.greedCurseActive = false;
        this.ambushCell = null;
        this.ambushTriggered = false;
        this.ambushCleared = false;
        this.ambushMobUuids.clear();
        this.gimmickLootBonus = 0.0;
    }

    private void planGimmicks(RaidLayout layout, RaidBuildPlan plan, SplittableRandom rng) {
        int topFloor = Math.max(0, layout.floorCount() - 1);
        List<RaidCell> topLootCells = new ArrayList<>();
        List<RaidCell> otherLootCells = new ArrayList<>();
        List<RaidCell> secondaryExitFloors = new ArrayList<>();
        List<RaidCell> junctionCells = new ArrayList<>();
        List<RaidCell> fallbackNonSafe = new ArrayList<>();

        for (RaidCell cell : layout.cells()) {
            RaidModuleType type = layout.type(cell);
            if (type == RaidModuleType.LOOT) {
                if (cell.floor() == topFloor) {
                    topLootCells.add(cell);
                } else {
                    otherLootCells.add(cell);
                }
            } else if (type == RaidModuleType.SECONDARY_EXIT) {
                secondaryExitFloors.add(cell);
            } else if (type == RaidModuleType.JUNCTION) {
                junctionCells.add(cell);
            } else if (!RaidMobService.isSafeRoomType(type) && type != RaidModuleType.BOSS_ARENA) {
                fallbackNonSafe.add(cell);
            }
        }

        // 1. LOCKED_VAULT: prefer top-floor LOOT room containing chests
        List<RaidCell> vaultCandidates = new ArrayList<>(topLootCells);
        vaultCandidates.addAll(otherLootCells);
        for (RaidCell candidate : vaultCandidates) {
            List<BlockPos> cellChests = chestsInCell(plan, layout, candidate);
            if (!cellChests.isEmpty()) {
                this.lockedVaultCell = candidate;
                this.lockedVaultChests.addAll(cellChests);
                break;
            }
        }
        if (this.lockedVaultCell == null && !vaultCandidates.isEmpty()) {
            this.lockedVaultCell = vaultCandidates.get(0);
        }

        // 2. BREAKER: JUNCTION on floor with SECONDARY_EXIT (or fallback non-safe room)
        int secFloor = secondaryExitFloors.isEmpty() ? 0 : secondaryExitFloors.get(0).floor();
        this.breakerTargetSecondaryFloor = secFloor;
        List<RaidCell> sameFloorJunctions =
                junctionCells.stream().filter(c -> c.floor() == secFloor).toList();
        if (!sameFloorJunctions.isEmpty()) {
            this.breakerCell = sameFloorJunctions.get(rng.nextInt(sameFloorJunctions.size()));
        } else if (!junctionCells.isEmpty()) {
            this.breakerCell = junctionCells.get(rng.nextInt(junctionCells.size()));
        } else if (!fallbackNonSafe.isEmpty()) {
            this.breakerCell = fallbackNonSafe.get(0);
        }

        // 3. ALTAR_OF_GREED: non-safe JUNCTION distinct from BREAKER
        List<RaidCell> altarCandidates =
                junctionCells.stream().filter(c -> !c.equals(this.breakerCell)).toList();
        if (!altarCandidates.isEmpty()) {
            this.altarCell = altarCandidates.get(rng.nextInt(altarCandidates.size()));
        } else {
            for (RaidCell c : fallbackNonSafe) {
                if (!c.equals(this.breakerCell)) {
                    this.altarCell = c;
                    break;
                }
            }
        }

        // 4. AMBUSH: unlocked LOOT cell (or fallback non-safe distinct cell)
        List<RaidCell> ambushCandidates = new ArrayList<>();
        for (RaidCell c : otherLootCells) {
            if (!c.equals(this.lockedVaultCell)) {
                ambushCandidates.add(c);
            }
        }
        for (RaidCell c : topLootCells) {
            if (!c.equals(this.lockedVaultCell)) {
                ambushCandidates.add(c);
            }
        }
        if (!ambushCandidates.isEmpty()) {
            this.ambushCell = ambushCandidates.get(rng.nextInt(ambushCandidates.size()));
        } else {
            for (RaidCell c : fallbackNonSafe) {
                if (!c.equals(this.breakerCell) && !c.equals(this.altarCell)) {
                    this.ambushCell = c;
                    break;
                }
            }
        }
    }

    private void placeGimmickProps(World world, RaidLayout layout) {
        int stride = Math.max(1, layout.cellStride());
        int sepX = layout.floorSeparationX();
        int floorY = config.bottomFloorY();
        if (this.breakerCell != null) {
            BlockPos pos = choosePropSpot(world, layout, this.breakerCell, stride, sepX, floorY, 2, 0);
            this.breakerPos = pos;
            placeLeverSafe(world, pos);
        }
        if (this.altarCell != null) {
            BlockPos pos = choosePropSpot(world, layout, this.altarCell, stride, sepX, floorY, -2, 0);
            this.altarPos = pos;
            placeBlockSafe(world, pos, Material.CRYING_OBSIDIAN);
        }
    }

    private static BlockPos choosePropSpot(
            World world, RaidLayout layout, RaidCell cell, int stride, int sepX, int floorY, int dx, int dz) {
        int cx = RaidCoordinates.detectorX(cell, stride, sepX);
        int cz = RaidCoordinates.detectorZ(cell, stride);
        int ox = RaidCoordinates.slotOriginX(cell.floor(), cell.x(), stride, sepX);
        int oz = RaidCoordinates.slotOriginZ(cell.z(), stride);
        int tx = Math.max(ox + 2, Math.min(ox + stride - 3, cx + dx));
        int tz = Math.max(oz + 2, Math.min(oz + stride - 3, cz + dz));
        // B-230: prop BLOCKS sit on the floor block (floorY) at floorY+1, matching the
        // chest/detector contract in RaidCoordinates (playerFeetY=floorY+1 is where a
        // standing player's feet are; the block occupying that space is the prop itself).
        // The old floorY+2 floated one block above the floor surface.
        int py = floorY + 1;
        if (world != null && Bukkit.getServer() != null) {
            int[][] offsets = {{tx - cx, tz - cz}, {1, 1}, {-1, 1}, {1, -1}, {-1, -1}, {0, 0}};
            for (int[] off : offsets) {
                int x = Math.max(ox + 2, Math.min(ox + stride - 3, cx + off[0]));
                int z = Math.max(oz + 2, Math.min(oz + stride - 3, cz + off[1]));
                Block b = world.getBlockAt(x, py, z);
                if (b != null && b.getType().isAir()) {
                    return new BlockPos(x, py, z);
                }
            }
        }
        return new BlockPos(tx, py, tz);
    }

    public void ensureGuaranteedKeyPresent(
            World world, RaidBuildPlan plan, String runId, RaidTier tier) {
        if (world == null || plan == null || Bukkit.getServer() == null) {
            return;
        }
        for (RaidChestSpec chestSpec : plan.chests()) {
            BlockPos pos = new BlockPos(chestSpec.x(), chestSpec.y(), chestSpec.z());
            if (lockedVaultChests.contains(pos)) {
                continue;
            }
            Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            if (block == null || block.getType() != Material.CHEST) {
                continue;
            }
            BlockState state = block.getState(false);
            if (!(state instanceof Chest chest)) {
                continue;
            }
            Inventory inv = chest.getBlockInventory();
            if (inv == null) {
                continue;
            }
            for (int slot = 0; slot < inv.getSize(); slot++) {
                if (isCurrentRunKey(inv.getItem(slot), runId)) {
                    return;
                }
            }
        }
        seedGuaranteedKeyInChest(world, plan, runId, tier != null ? tier : RaidTier.TIER_1);
    }

    private void seedGuaranteedKeyInChest(
            World world, RaidBuildPlan plan, String runId, RaidTier tier) {
        if (world == null || plan == null || Bukkit.getServer() == null) {
            return;
        }
        int tierNum =
                switch (tier) {
                    case TIER_1 -> 1;
                    case TIER_2 -> 2;
                    case TIER_3 -> 3;
                    case TIER_4 -> 4;
                };
        for (RaidChestSpec chestSpec : plan.chests()) {
            BlockPos pos = new BlockPos(chestSpec.x(), chestSpec.y(), chestSpec.z());
            if (lockedVaultChests.contains(pos)) {
                continue;
            }
            Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            if (block == null || block.getType() != Material.CHEST) {
                continue;
            }
            BlockState state = block.getState(false);
            if (!(state instanceof Chest chest)) {
                continue;
            }
            Inventory inv = chest.getBlockInventory();
            if (inv == null) {
                continue;
            }
            ItemStack key = createRaidKey(runId, tierNum);
            if (key == null) {
                return;
            }
            for (int slot = inv.getSize() - 1; slot >= 0; slot--) {
                ItemStack existing = inv.getItem(slot);
                if (existing == null || existing.getType().isAir()) {
                    inv.setItem(slot, key);
                    chest.update(true, false);
                    return;
                }
            }
            inv.setItem(0, key);
            chest.update(true, false);
            return;
        }
    }

    // ------------------------------------------------------------------ Player & Mob Hooks

    public boolean isLockedVaultChest(Block block) {
        return block != null && !vaultUnlocked && lockedVaultChests.contains(BlockPos.of(block));
    }

    public boolean isLockedVaultCell(RaidCell cell) {
        return cell != null && !vaultUnlocked && cell.equals(lockedVaultCell);
    }

    public boolean isBreakerBlock(Block block) {
        return block != null && breakerPos != null && breakerPos.equals(BlockPos.of(block));
    }

    public boolean isAltarBlock(Block block) {
        return block != null && altarPos != null && altarPos.equals(BlockPos.of(block));
    }

    public boolean isGimmickInteractiveBlock(Block block) {
        return isBreakerBlock(block) || isAltarBlock(block) || isLockedVaultChest(block);
    }

    public boolean isBreakerActivated(int floor) {
        return breakerActivatedFloors.contains(floor);
    }

    public boolean isSecondaryUnlocked(int floor) {
        return secondaryUnlockedFloors.contains(floor) || breakerActivatedFloors.contains(floor);
    }

    /**
     * Pure zone-pass check (B-230 G7-M40-08): merely entering a secondary-extract zone never
     * consumes a raid key. Key consumption happens only in
     * {@link #unlockSecondaryExtractWithPlayerKey(int, Player)} (right-click confirmation).
     */
    public boolean canAccessSecondaryExtract(int floor, Player player) {
        return isSecondaryUnlocked(floor);
    }

    /**
     * Right-click confirmation API (B-230 G7-M40-08): consumes exactly one raid key to unlock
     * the secondary extract on {@code floor}. Already-unlocked floors consume nothing. This
     * keeps keys available for the locked vault on the top floor.
     */
    public boolean unlockSecondaryExtractWithPlayerKey(int floor, Player player) {
        if (isSecondaryUnlocked(floor)) {
            return true;
        }
        if (player == null) {
            return false;
        }
        if (consumeOneKey(player, activeRunId)) {
            secondaryUnlockedFloors.add(floor);
            RaidDecorDisplayService decor = this.decorService;
            if (decor != null) {
                decor.onSecondaryExitUnlocked(player.getWorld(), floor);
            }
            player.sendMessage("§aレイド鍵を 1 本消費して予備脱出を起動しました！");
            notifyWorldPlayers(
                    player.getWorld(),
                    player.getName() + " がレイド鍵で " + (floor + 1) + "F 予備脱出を解放！",
                    NamedTextColor.AQUA);
            return true;
        }
        player.sendMessage("§c予備脱出は未解放です（同階のブレーカー起動 または レイド鍵が必要）。");
        return false;
    }

    /** Secondary extract point whose detector block matches {@code block}, or {@code null}. */
    public RaidExtractPoint secondaryExtractPointAt(Block block) {
        if (block == null || activePlan == null) {
            return null;
        }
        for (RaidExtractPoint point : activePlan.extractPoints()) {
            if (point != null
                    && point.isSecondary()
                    && point.x() == block.getX()
                    && point.y() == block.getY()
                    && point.z() == block.getZ()) {
                return point;
            }
        }
        return null;
    }

    public boolean tryUnlockVaultWithPlayerKey(Player player, Block chestBlock) {
        if (!isLockedVaultChest(chestBlock)) {
            return true;
        }
        if (player != null && consumeOneKey(player, activeRunId)) {
            vaultUnlocked = true;
            RaidDecorDisplayService decor = this.decorService;
            if (decor != null) {
                decor.onVaultUnlocked(chestBlock.getWorld());
            }
            Location loc = chestBlock.getLocation();
            if (loc != null && loc.getWorld() != null) {
                safePlaySound(loc.getWorld(), loc, Sound.BLOCK_CHEST_LOCKED, 1.0f, 1.3f);
                loc.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, loc.clone().add(0.5, 1.0, 0.5), 16, 0.4, 0.4, 0.4, 0.05);
            }
            notifyWorldPlayers(
                    chestBlock.getWorld(),
                    (player.getName() + " がレイド鍵で施錠金庫を開放しました！"),
                    NamedTextColor.GOLD);
            return true;
        }
        if (player != null) {
            player.sendMessage("§cこの金庫は施錠されています（レイド鍵が必要です）。");
            RaidActionBarCompat.show("FuguRaid", player, Component.text("施錠金庫: レイド鍵が必要", NamedTextColor.RED));
        }
        return false;
    }

    public boolean handleInteractBlock(Player player, Block clicked) {
        if (player == null || clicked == null || activeRunId == null) {
            return false;
        }
        if (isBreakerBlock(clicked)) {
            activateBreaker(player, clicked);
            return true;
        }
        if (isAltarBlock(clicked)) {
            activateGreedAltar(player, clicked);
            return true;
        }
        if (isLockedVaultChest(clicked)) {
            return !tryUnlockVaultWithPlayerKey(player, clicked);
        }
        RaidExtractPoint secondary = secondaryExtractPointAt(clicked);
        if (secondary != null && !isSecondaryUnlocked(secondary.floor())) {
            return !unlockSecondaryExtractWithPlayerKey(secondary.floor(), player);
        }
        return false;
    }

    void activateBreaker(Player player, Block block) {
        int floor = breakerCell != null ? breakerCell.floor() : Math.max(0, worldService.floorAtX(block.getX()));
        int targetFloor = breakerTargetSecondaryFloor >= 0 ? breakerTargetSecondaryFloor : floor;
        boolean newlyActivated = breakerActivatedFloors.add(floor);
        if (targetFloor != floor) {
            breakerActivatedFloors.add(targetFloor);
        }
        if (!newlyActivated) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text("このブレーカーは既に起動済みです", NamedTextColor.YELLOW));
            return;
        }
        secondaryUnlockedFloors.add(floor);
        secondaryUnlockedFloors.add(targetFloor);
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.onBreakerActivated(block.getWorld(), targetFloor);
            if (floor != targetFloor) {
                decor.onSecondaryExitUnlocked(block.getWorld(), floor);
            }
        }
        Location loc = block.getLocation();
        if (loc != null && loc.getWorld() != null) {
            safePlaySound(loc.getWorld(), loc, Sound.BLOCK_RESPAWN_ANCHOR_CHARGE, 1.0f, 1.2f);
            loc.getWorld().spawnParticle(Particle.ELECTRIC_SPARK, loc.clone().add(0.5, 0.5, 0.5), 18, 0.35, 0.35, 0.35, 0.04);
        }
        notifyWorldPlayers(
                block.getWorld(),
                "ブレーカー起動！" + (targetFloor + 1) + "F 予備脱出が解放されました！",
                NamedTextColor.GREEN);
    }

    public boolean hasLockedSecondaryExtract() {
        if (activeRunId == null || activePlan == null) {
            return false;
        }
        for (RaidExtractPoint pt : activePlan.extractPoints()) {
            if (pt != null && pt.isSecondary() && !isSecondaryUnlocked(pt.floor())) {
                return true;
            }
        }
        int floors = Math.max(1, activePlan.layout().floorCount());
        for (int f = 0; f < floors; f++) {
            if (!isSecondaryUnlocked(f)) {
                return true;
            }
        }
        return false;
    }

    public boolean unlockAllSecondaryExtractsByFlare(Player caller) {
        if (activeRunId == null || activePlan == null) {
            return false;
        }
        int floors = Math.max(1, activePlan.layout().floorCount());
        boolean anyLocked = false;
        for (RaidExtractPoint pt : activePlan.extractPoints()) {
            if (pt != null && pt.isSecondary() && !isSecondaryUnlocked(pt.floor())) {
                anyLocked = true;
            }
        }
        for (int f = 0; f < floors; f++) {
            if (!isSecondaryUnlocked(f)) {
                anyLocked = true;
            }
            secondaryUnlockedFloors.add(f);
        }
        if (!anyLocked) {
            return false;
        }
        World w = caller != null ? caller.getWorld() : activeWorld;
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            for (int f = 0; f < floors; f++) {
                decor.onSecondaryExitUnlocked(w, f);
            }
        }
        if (w != null && caller != null && caller.getLocation() != null) {
            safePlaySound(w, caller.getLocation(), Sound.ENTITY_FIREWORK_ROCKET_LAUNCH, 0.9f, 1.2f);
            notifyWorldPlayers(
                    w,
                    caller.getName() + " が脱出フレアを使用！全階層の予備脱出が解放されました！",
                    NamedTextColor.AQUA);
        }
        return true;
    }

    void activateGreedAltar(Player player, Block block) {
        if (greedCurseActive) {
            RaidActionBarCompat.show("FuguRaid", player, Component.text("呪いの祭壇は既に起動済みです", NamedTextColor.YELLOW));
            return;
        }
        greedCurseActive = true;
        gimmickLootBonus = roundTwo(gimmickLootBonus + ALTAR_LOOT_BONUS);
        RaidDecorDisplayService decor = this.decorService;
        if (decor != null) {
            decor.onGreedAltarActivated(block.getWorld());
        }
        if (mobService != null) {
            mobService.applyBonusAttackMultiplier(ALTAR_MOB_ATK_MULTIPLIER);
        }
        Location loc = block.getLocation();
        if (loc != null && loc.getWorld() != null) {
            safePlaySound(loc.getWorld(), loc, Sound.ENTITY_WITHER_SPAWN, 0.7f, 1.4f);
            loc.getWorld().spawnParticle(Particle.SOUL_FIRE_FLAME, loc.clone().add(0.5, 1.2, 0.5), 24, 0.4, 0.5, 0.4, 0.03);
        }
        notifyWorldPlayers(
                block.getWorld(),
                "強欲の呪い発動！敵攻撃+20% / 脅威+30% / 戦利品倍率+35%！",
                NamedTextColor.DARK_PURPLE);
    }

    public void onPlayerAtCell(World world, RaidCell cell, Player player) {
        if (world == null || cell == null || player == null || activeRunId == null) {
            return;
        }
        if (!ambushTriggered && cell.equals(ambushCell)) {
            triggerAmbush(world, cell, player);
        }
    }

    void triggerAmbush(World world, RaidCell cell, Player triggerPlayer) {
        if (ambushTriggered || activeRunId == null) {
            return;
        }
        ambushTriggered = true;
        if (mobService != null) {
            mobService.triggerExternalAlarm(10_000_000_000L);
        }
        RaidLayout layout = activePlan != null ? activePlan.layout() : null;
        int stride = layout != null ? layout.cellStride() : config.maxRoomSize();
        int sepX = layout != null ? layout.floorSeparationX() : config.floorSeparationX();
        double cx = RaidCoordinates.cellCenterX(cell, stride, sepX);
        double cy = RaidCoordinates.playerFeetY(config.bottomFloorY());
        double cz = RaidCoordinates.cellCenterZ(cell, stride);
        RaidMobArchetype[] pool = ambushPoolFor(activeTier);
        double[][] offsets = {{1.5, 0.0}, {-1.5, 0.0}, {0.0, 1.5}};
        for (int i = 0; i < AMBUSH_MOB_COUNT; i++) {
            Location spawnLoc = new Location(world, cx + offsets[i][0], cy, cz + offsets[i][1]);
            if (mobService != null) {
                LivingEntity spawned =
                        mobService.spawnDynamicMob(
                                world,
                                spawnLoc,
                                pool[i % pool.length],
                                activeRunId,
                                activeTier,
                                activePartySize);
                if (spawned != null) {
                    ambushMobUuids.add(spawned.getUniqueId());
                }
            }
        }
        notifyWorldPlayers(
                world,
                "アンブッシュ発生！" + triggerPlayer.getName() + " の周辺で敵が奇襲！",
                NamedTextColor.RED);
    }

    // ------------------------------------------------------------------ Bukkit Events

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player) || activeRunId == null) {
            return;
        }
        if (downedService != null && downedService.isDowned(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        Location loc = event.getInventory().getLocation();
        if (loc == null || loc.getWorld() == null || !worldService.isRaidWorld(loc.getWorld())) {
            return;
        }
        Block block = loc.getBlock();
        if (isLockedVaultChest(block) && !tryUnlockVaultWithPlayerKey(player, block)) {
            event.setCancelled(true);
            return;
        }
        if (block.getState(false) instanceof Chest chest) {
            BlockPos pos = BlockPos.of(block);
            RaidEncounterService enc = this.encounterService;
            if (enc != null && enc.handleGoldenChestOpen(player, chest, pos)) {
                if (runService != null) {
                    runService.markChestOpenedWithoutBonus(chest.getWorld(), pos);
                }
                event.setCancelled(true);
                return;
            }
            if (runService != null) {
                runService.onFirstChestOpened(chest, pos);
            }
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (activeRunId == null || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();
        boolean preCancelledOrBag =
                event.useInteractedBlock() == Event.Result.DENY
                        || event.isCancelled()
                        || RaidBagSoftDep.isBag(event.getItem());
        if (preCancelledOrBag
                || (downedService != null && downedService.isDowned(player.getUniqueId()))) {
            return;
        }
        Block clicked = event.getClickedBlock();
        if (clicked == null || clicked.getWorld() == null || !worldService.isRaidWorld(clicked.getWorld())) {
            return;
        }
        // B-230 G7-M40-08: right-clicking the secondary lodestone is the key-confirmation
        // interaction; merely standing in the zone (handled in RaidRunService) never consumes.
        RaidExtractPoint secondaryPoint = secondaryExtractPointAt(clicked);
        if (secondaryPoint != null && !isSecondaryUnlocked(secondaryPoint.floor())) {
            event.setUseInteractedBlock(Event.Result.DENY);
            event.setUseItemInHand(Event.Result.DENY);
            event.setCancelled(true);
            if (event.getHand() == EquipmentSlot.HAND) {
                unlockSecondaryExtractWithPlayerKey(secondaryPoint.floor(), player);
            }
            return;
        }
        if (!isGimmickInteractiveBlock(clicked)) {
            return;
        }
        if (isBreakerBlock(clicked) || isAltarBlock(clicked)) {
            event.setUseInteractedBlock(Event.Result.DENY);
            event.setUseItemInHand(Event.Result.DENY);
            event.setCancelled(true);
            if (event.getHand() != EquipmentSlot.HAND) {
                return;
            }
            handleInteractBlock(player, clicked);
            return;
        }
        if (isLockedVaultChest(clicked)) {
            if (event.getHand() != EquipmentSlot.HAND) {
                event.setUseInteractedBlock(Event.Result.DENY);
                event.setUseItemInHand(Event.Result.DENY);
                event.setCancelled(true);
                return;
            }
            if (!tryUnlockVaultWithPlayerKey(player, clicked)) {
                event.setUseInteractedBlock(Event.Result.DENY);
                event.setUseItemInHand(Event.Result.DENY);
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (activeRunId != null && isGimmickInteractiveBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityDeath(EntityDeathEvent event) {
        if (!ambushTriggered || ambushCleared) {
            return;
        }
        Entity entity = event.getEntity();
        if (ambushMobUuids.remove(entity.getUniqueId()) && ambushMobUuids.isEmpty()) {
            ambushCleared = true;
            gimmickLootBonus = roundTwo(gimmickLootBonus + AMBUSH_LOOT_BONUS);
            notifyWorldPlayers(
                    entity.getWorld(),
                    "アンブッシュ制圧完了！戦利品倍率 +15% 獲得！",
                    NamedTextColor.GREEN);
        }
    }

    // ------------------------------------------------------------------ Accessors for HUD & Wave 4A

    public RaidCell lockedVaultCell() {
        return lockedVaultCell;
    }

    public boolean isVaultUnlocked() {
        return vaultUnlocked;
    }

    public RaidCell breakerCell() {
        return breakerCell;
    }

    public BlockPos breakerPos() {
        return breakerPos;
    }

    public RaidCell altarCell() {
        return altarCell;
    }

    public BlockPos altarPos() {
        return altarPos;
    }

    public boolean isGreedCurseActive() {
        return greedCurseActive;
    }

    public RaidCell ambushCell() {
        return ambushCell;
    }

    public boolean isAmbushTriggered() {
        return ambushTriggered;
    }

    public boolean isAmbushCleared() {
        return ambushCleared;
    }

    public int activeAmbushMobCount() {
        return ambushMobUuids.size();
    }

    public int threatBonus() {
        return greedCurseActive ? ALTAR_THREAT_BONUS : 0;
    }

    public double lootBonusMultiplier() {
        return gimmickLootBonus;
    }

    public int minimapCellType(RaidCell cell, RaidModuleType defaultType) {
        if (isLockedVaultCell(cell)) {
            return RaidHudWireCodec.CELL_VAULT_LOCKED;
        }
        if (cell != null && cell.equals(altarCell)) {
            return RaidHudWireCodec.CELL_ALTAR;
        }
        return RaidHudWireCodec.cellTypeForModule(defaultType);
    }

    // ------------------------------------------------------------------ Helpers

    private static List<BlockPos> chestsInCell(
            RaidBuildPlan plan, RaidLayout layout, RaidCell targetCell) {
        List<BlockPos> list = new ArrayList<>();
        if (plan == null || targetCell == null) {
            return list;
        }
        for (RaidChestSpec spec : plan.chests()) {
            if (targetCell.equals(spec.cell())) {
                list.add(new BlockPos(spec.x(), spec.y(), spec.z()));
            }
        }
        return list;
    }

    private static RaidMobArchetype[] ambushPoolFor(RaidTier tier) {
        if (tier == RaidTier.TIER_4) {
            return new RaidMobArchetype[] {
                RaidMobArchetype.ABYSS_VOID_STALKER,
                RaidMobArchetype.ABYSS_SHARD_ARCHER,
                RaidMobArchetype.ABYSS_RIFT_ZEALOT
            };
        }
        if (tier == RaidTier.TIER_3) {
            return new RaidMobArchetype[] {
                RaidMobArchetype.VAULT_VINDICATOR,
                RaidMobArchetype.VAULT_WITHER_SKELETON,
                RaidMobArchetype.VAULT_PIGLIN_BRUTE
            };
        }
        if (tier == RaidTier.TIER_2) {
            return new RaidMobArchetype[] {
                RaidMobArchetype.ARCHIVE_HUSK,
                RaidMobArchetype.ARCHIVE_STRAY,
                RaidMobArchetype.ARCHIVE_PILLAGER
            };
        }
        return new RaidMobArchetype[] {
            RaidMobArchetype.FACILITY_GUARD_ZOMBIE,
            RaidMobArchetype.FACILITY_MINER_SKELETON,
            RaidMobArchetype.FACILITY_CAVE_SPIDER
        };
    }

    private static void placeLeverSafe(World world, BlockPos pos) {
        if (world == null || pos == null || Bukkit.getServer() == null) {
            return;
        }
        try {
            Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            if (block != null) {
                Block below = world.getBlockAt(pos.x(), pos.y() - 1, pos.z());
                if (below != null && below.getType().isAir()) {
                    below.setType(Material.POLISHED_BLACKSTONE, false);
                }
                BlockData bd = Bukkit.createBlockData(Material.LEVER);
                if (bd instanceof Switch sw) {
                    sw.setAttachedFace(FaceAttachable.AttachedFace.FLOOR);
                    sw.setPowered(false);
                }
                block.setBlockData(bd, false);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Mock/test world safety
        }
    }

    private static void placeBlockSafe(World world, BlockPos pos, Material mat) {
        if (world == null || pos == null || Bukkit.getServer() == null) {
            return;
        }
        try {
            Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            if (block != null) {
                block.setType(mat, false);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Mock/test world safety
        }
    }

    private static void clearPlacedBlock(World world, BlockPos pos, Material expected) {
        if (world == null || pos == null) {
            return;
        }
        try {
            Block block = world.getBlockAt(pos.x(), pos.y(), pos.z());
            if (block != null && block.getType() == expected) {
                block.setType(Material.AIR, false);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Mock/test world safety
        }
    }

    private static void safePlaySound(
            World world, Location loc, Sound sound, float volume, float pitch) {
        if (world == null || loc == null || Bukkit.getServer() == null || Bukkit.getVersion() == null) {
            return;
        }
        try {
            world.playSound(loc, sound, volume, pitch);
        } catch (RuntimeException | LinkageError ignored) {
            // Test double safety
        }
    }

    private static void notifyWorldPlayers(World world, String message, NamedTextColor color) {
        if (world == null) {
            return;
        }
        for (Player p : world.getPlayers()) {
            if (p != null && p.isOnline()) {
                RaidActionBarCompat.show("FuguRaid", p, Component.text(message, color));
            }
        }
    }

    private static double roundTwo(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
