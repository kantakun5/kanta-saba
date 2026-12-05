package dev.fugu.raid;

import io.papermc.paper.block.TileStateInventoryHolder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.BrewingStand;
import org.bukkit.block.BrushableBlock;
import org.bukkit.block.Campfire;
import org.bukkit.block.Chest;
import org.bukkit.block.ChiseledBookshelf;
import org.bukkit.block.Container;
import org.bukkit.block.DecoratedPot;
import org.bukkit.block.Furnace;
import org.bukkit.block.Jukebox;
import org.bukkit.block.Lectern;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.DecoratedPotInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTables;
import org.bukkit.loot.Lootable;

/**
 * Main-thread Paper World-backed block and loot-chest applier.
 *
 * <p>Implements fail-closed BlockData preflight parsing &amp; caching (P0-04 / P1-02), strict
 * {@link BlockData#equals(Object)} comparison for both explicit and default specs (P1-01),
 * exhaustive live tile-entity content clearing before block replacement (P0-03), and deterministic
 * P5 custom treasure chest placement while preserving legacy {@code SIMPLE_DUNGEON} chests.
 */
public final class PaperRaidBlockApplier implements RaidBlockApplier {
    static final int CHEST_SLOTS = 27;
    private static final long CHEST_SLOT_SEED_SALT = 0x517CC1B727220A95L;

    /** Immutable main-thread cache key pairing target {@link Material} and raw BlockData spec. */
    public record BlockDataKey(Material material, String spec) {
        public BlockDataKey {
            Objects.requireNonNull(material, "material");
        }
    }

    /** Deterministic chest slot placement computed purely from rolled treasure and seed. */
    record ChestSlotItem(int slot, Material material, int amount) {}

    private final World world;
    private final boolean defaultCustomTreasure;
    private final double defaultRollsMultiplier;
    private final Map<BlockDataKey, BlockData> blockDataCache = new HashMap<>();

    public PaperRaidBlockApplier(World world) {
        this(world, true, 1.0);
    }

    public PaperRaidBlockApplier(World world, RaidConfig config) {
        this(
                world,
                Objects.requireNonNull(config, "config").customTreasureEnabled(),
                config.lootRollsMultiplier());
    }

    public PaperRaidBlockApplier(World world, boolean customTreasure, double rollsMultiplier) {
        this.world = Objects.requireNonNull(world, "world");
        this.defaultCustomTreasure = customTreasure;
        this.defaultRollsMultiplier =
                RaidTreasureGenerator.clampRollsMultiplier(
                        Double.isFinite(rollsMultiplier) ? rollsMultiplier : 1.0);
    }

    @Override
    public void preflightBlockData(List<RaidBlockEdit> edits) {
        if (edits == null || edits.isEmpty()) {
            return;
        }
        for (RaidBlockEdit edit : edits) {
            if (edit == null) {
                throw new IllegalArgumentException("RaidBlockEdit must not be null");
            }
            resolveBlockData(edit.material(), edit.blockDataSpec());
        }
    }

    /** Returns the number of validated unique {@link BlockDataKey} entries currently cached. */
    public int cachedBlockDataCount() {
        return blockDataCache.size();
    }

    @Override
    public boolean applyBlock(int x, int y, int z, Material material) {
        Objects.requireNonNull(material, "material");
        if (Bukkit.getServer() != null) {
            return applyBlock(x, y, z, material, null);
        }
        // Server-less legacy unit test fallback (no Bukkit.server installed): preserves P2-P4
        // direct proxy contract for the 4-argument overload.
        Block block = world.getBlockAt(x, y, z);
        Material existing = block.getType();
        if (existing == material) {
            return false;
        }
        clearLiveContainerLegacy(block, existing);
        block.setType(material, false);
        return true;
    }

    @Override
    public boolean applyBlock(int x, int y, int z, Material material, String blockDataSpec) {
        BlockData targetData = resolveBlockData(material, blockDataSpec);
        Block block = world.getBlockAt(x, y, z);
        BlockData existingData = block.getBlockData();
        if (existingData != null && existingData.equals(targetData)) {
            return false;
        }
        clearTileContentsBeforeReplace(block, block.getType());
        block.setBlockData(targetData, false);
        return true;
    }

    @Override
    public boolean applyChest(RaidChestSpec chestSpec) {
        return applyChest(chestSpec, defaultCustomTreasure, defaultRollsMultiplier);
    }

    @Override
    public boolean applyChest(
            RaidChestSpec chestSpec, boolean customTreasure, double rollsMultiplier) {
        Objects.requireNonNull(chestSpec, "chestSpec");
        Block block = world.getBlockAt(chestSpec.x(), chestSpec.y(), chestSpec.z());
        Material existing = block.getType();
        if (existing != Material.CHEST) {
            clearTileContentsBeforeReplace(block, existing);
            block.setType(Material.CHEST, false);
        }
        if (customTreasure && chestSpec.lootTier() != RaidLootTier.NONE) {
            return populateCustomTreasureChest(block, chestSpec, rollsMultiplier);
        }
        return populateLegacyLootTableChest(block, chestSpec);
    }

    private boolean populateCustomTreasureChest(
            Block block, RaidChestSpec chestSpec, double rollsMultiplier) {
        // Use live non-snapshot state so chest.update(true, false) marks dirty without overwriting
        // populated inventory slots with an earlier empty snapshot.
        BlockState state = block.getState(false);
        if (!(state instanceof Chest chest)) {
            throw new IllegalStateException(
                    "Expected Chest state at "
                            + chestSpec.x()
                            + ","
                            + chestSpec.y()
                            + ","
                            + chestSpec.z()
                            + " but got "
                            + (state == null ? "null" : state.getClass().getName()));
        }
        Inventory inventory = chest.getBlockInventory();
        if (inventory == null) {
            inventory = chest.getInventory();
        }
        chest.setLootTable(null);
        inventory.clear();
        double effectiveMultiplier =
                RaidTreasureGenerator.clampRollsMultiplier(
                        Double.isFinite(rollsMultiplier) ? rollsMultiplier : 1.0);
        List<RaidTreasureGenerator.LootStack> rolled =
                RaidTreasureGenerator.rollChest(
                        chestSpec.lootTier(), chestSpec.lootSeed(), effectiveMultiplier);
        int slotCount = inventory.getSize() > 0 ? Math.min(inventory.getSize(), CHEST_SLOTS) : CHEST_SLOTS;
        List<ChestSlotItem> layout = planChestSlotLayout(rolled, chestSpec.lootSeed(), slotCount);
        for (ChestSlotItem entry : layout) {
            inventory.setItem(entry.slot(), new ItemStack(entry.material(), entry.amount()));
        }
        if (!chest.update(true, false)) {
            throw new IllegalStateException(
                    "Failed to update raid chest state at "
                            + chestSpec.x()
                            + ","
                            + chestSpec.y()
                            + ","
                            + chestSpec.z());
        }
        return true;
    }

    private static boolean populateLegacyLootTableChest(Block block, RaidChestSpec chestSpec) {
        BlockState state = block.getState();
        if (!(state instanceof Chest chest)) {
            throw new IllegalStateException(
                    "Expected Chest state at "
                            + chestSpec.x()
                            + ","
                            + chestSpec.y()
                            + ","
                            + chestSpec.z()
                            + " but got "
                            + (state == null ? "null" : state.getClass().getName()));
        }
        chest.getBlockInventory().clear();
        chest.setLootTable(LootTables.SIMPLE_DUNGEON.getLootTable(), chestSpec.lootSeed());
        if (!chest.update(true, false)) {
            throw new IllegalStateException(
                    "Failed to update raid chest state at "
                            + chestSpec.x()
                            + ","
                            + chestSpec.y()
                            + ","
                            + chestSpec.z());
        }
        return true;
    }

    private BlockData resolveBlockData(Material material, String blockDataSpec) {
        Objects.requireNonNull(material, "material");
        if (blockDataSpec != null && blockDataSpec.isBlank()) {
            throw new IllegalArgumentException(
                    "Blank blockDataSpec is not allowed for material " + material);
        }
        BlockDataKey key = new BlockDataKey(material, blockDataSpec);
        BlockData cached = blockDataCache.get(key);
        if (cached != null) {
            return cached;
        }
        BlockData parsed = parseBlockDataStrict(material, blockDataSpec);
        blockDataCache.put(key, parsed);
        return parsed;
    }

    private static BlockData parseBlockDataStrict(Material material, String blockDataSpec) {
        if (!material.isBlock()) {
            throw new IllegalArgumentException("Material is not a placeable block: " + material);
        }
        BlockData parsed =
                blockDataSpec != null
                        ? Bukkit.createBlockData(blockDataSpec)
                        : Bukkit.createBlockData(material);
        if (parsed == null) {
            throw new IllegalStateException(
                    "Bukkit.createBlockData returned null for material="
                            + material
                            + " spec="
                            + blockDataSpec);
        }
        if (parsed.getMaterial() != material) {
            throw new IllegalArgumentException(
                    "BlockData material mismatch: expected "
                            + material
                            + " but spec '"
                            + blockDataSpec
                            + "' parsed to "
                            + parsed.getMaterial());
        }
        return parsed;
    }

    private static void clearTileContentsBeforeReplace(Block block, Material existing) {
        if (!isStatefulContentMaterial(existing)) {
            return;
        }
        BlockState state = block.getState(false);
        if (state == null) {
            return;
        }
        boolean mutated = false;
        if (state instanceof Lootable lootable) {
            lootable.setLootTable(null);
            mutated = true;
        }
        if (state instanceof Chest chest) {
            Inventory inv = chest.getBlockInventory();
            if (inv == null) {
                inv = chest.getInventory();
            }
            if (inv != null) {
                inv.clear();
            }
            mutated = true;
        } else if (state instanceof DecoratedPot pot) {
            DecoratedPotInventory inv = pot.getInventory();
            if (inv != null) {
                inv.setItem(null);
                inv.clear();
            }
            mutated = true;
        } else if (state instanceof ChiseledBookshelf bookshelf) {
            Inventory inv = bookshelf.getInventory();
            if (inv != null) {
                inv.clear();
            }
            mutated = true;
        } else if (state instanceof Lectern lectern) {
            Inventory inv = lectern.getInventory();
            if (inv != null) {
                inv.clear();
            }
            mutated = true;
        } else if (state instanceof Jukebox jukebox) {
            jukebox.stopPlaying();
            jukebox.setRecord(null);
            Inventory inv = jukebox.getInventory();
            if (inv != null) {
                inv.clear();
            }
            mutated = true;
        } else if (state instanceof Container container) {
            Inventory inv = container.getInventory();
            if (inv != null) {
                inv.clear();
            }
            if (state instanceof Furnace furnace) {
                furnace.setBurnTime((short) 0);
                furnace.setCookTime((short) 0);
            } else if (state instanceof BrewingStand brewingStand) {
                brewingStand.setBrewingTime(0);
                brewingStand.setFuelLevel(0);
            }
            mutated = true;
        } else if (state instanceof TileStateInventoryHolder holder) {
            Inventory inv = holder.getInventory();
            if (inv != null) {
                inv.clear();
            }
            mutated = true;
        }
        if (state instanceof Campfire campfire) {
            int slots = campfire.getSize() > 0 ? campfire.getSize() : 4;
            for (int i = 0; i < slots; i++) {
                campfire.setItem(i, null);
                campfire.setCookTime(i, 0);
            }
            mutated = true;
        }
        if (state instanceof BrushableBlock brushable) {
            brushable.setItem(null);
            mutated = true;
        }
        if (mutated && !state.update(true, false)) {
            throw new IllegalStateException(
                    "Failed to clear live tile state before replace at "
                            + block.getX()
                            + ","
                            + block.getY()
                            + ","
                            + block.getZ()
                            + " ("
                            + existing
                            + ")");
        }
    }

    private static void clearLiveContainerLegacy(Block block, Material existing) {
        if (!isStatefulContentMaterial(existing)) {
            return;
        }
        BlockState state = block.getState(false);
        if (state instanceof Chest chest) {
            chest.getBlockInventory().clear();
        } else if (state instanceof Container container) {
            container.getInventory().clear();
        }
    }

    static boolean isStatefulContentMaterial(Material material) {
        if (material == null || material == Material.ENDER_CHEST) {
            return false;
        }
        String name = material.name();
        if (name.endsWith("SHULKER_BOX")
                || name.endsWith("_SHELF")
                || name.endsWith("_CHEST")) {
            return true;
        }
        return switch (material) {
            case CHEST,
                    TRAPPED_CHEST,
                    BARREL,
                    HOPPER,
                    DISPENSER,
                    DROPPER,
                    CRAFTER,
                    FURNACE,
                    BLAST_FURNACE,
                    SMOKER,
                    BREWING_STAND,
                    CHISELED_BOOKSHELF,
                    DECORATED_POT,
                    LECTERN,
                    JUKEBOX,
                    CAMPFIRE,
                    SOUL_CAMPFIRE,
                    SUSPICIOUS_SAND,
                    SUSPICIOUS_GRAVEL -> true;
            default -> false;
        };
    }

    static List<ChestSlotItem> planChestSlotLayout(
            List<RaidTreasureGenerator.LootStack> rolled, long lootSeed, int slotCount) {
        if (rolled == null || rolled.isEmpty()) {
            return List.of();
        }
        int effectiveSlots = Math.max(1, Math.min(slotCount, CHEST_SLOTS));
        int[] shuffledSlots = new int[effectiveSlots];
        for (int i = 0; i < effectiveSlots; i++) {
            shuffledSlots[i] = i;
        }
        SplittableRandom rng =
                new SplittableRandom(RaidTreasureGenerator.mix64(lootSeed ^ CHEST_SLOT_SEED_SALT));
        for (int i = effectiveSlots - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int tmp = shuffledSlots[i];
            shuffledSlots[i] = shuffledSlots[j];
            shuffledSlots[j] = tmp;
        }

        Material[] slotMaterials = new Material[effectiveSlots];
        int[] slotAmounts = new int[effectiveSlots];
        int nextFreeCursor = 0;

        for (RaidTreasureGenerator.LootStack stack : rolled) {
            if (stack == null || stack.amount() <= 0) {
                continue;
            }
            Material material = stack.material();
            int maxStack = Math.max(1, material.getMaxStackSize());
            int remaining = stack.amount();
            while (remaining > 0) {
                if (nextFreeCursor < effectiveSlots) {
                    int targetSlot = shuffledSlots[nextFreeCursor++];
                    int placed = Math.min(remaining, maxStack);
                    slotMaterials[targetSlot] = material;
                    slotAmounts[targetSlot] = placed;
                    remaining -= placed;
                } else {
                    boolean mergedAny = false;
                    for (int k = 0; k < effectiveSlots && remaining > 0; k++) {
                        int targetSlot = shuffledSlots[k];
                        if (slotMaterials[targetSlot] == material
                                && slotAmounts[targetSlot] < maxStack) {
                            int add = Math.min(remaining, maxStack - slotAmounts[targetSlot]);
                            slotAmounts[targetSlot] += add;
                            remaining -= add;
                            mergedAny = true;
                        }
                    }
                    if (!mergedAny) {
                        break;
                    }
                }
            }
        }

        List<ChestSlotItem> result = new ArrayList<>(effectiveSlots);
        for (int slot = 0; slot < effectiveSlots; slot++) {
            if (slotMaterials[slot] != null && slotAmounts[slot] > 0) {
                result.add(new ChestSlotItem(slot, slotMaterials[slot], slotAmounts[slot]));
            }
        }
        return List.copyOf(result);
    }
}
