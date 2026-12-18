package dev.fugu.raid;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Crafter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Overworld fail-closed guard for extracted raid items (G7-M40-01 / B222-D026).
 *
 * <p>Inside {@code fugu_raid} this listener never interferes: {@link RaidSessionGuardListener},
 * {@link RaidProtectionListener}, {@link RaidGimmickService} and {@link RaidTacticalListener} own
 * in-raid behaviour. Outside the raid world, appraised artifacts, raid keys, tactical items and
 * sealed skill tomes must not be accidentally placed, thrown, eaten, crafted, brewed, smelted or
 * otherwise consumed by vanilla mechanics. Identification deliberately reuses the permanent PDC
 * identity keys ({@code artifact_id}/{@code artifact_tier}/{@code artifact_value_minor},
 * {@code raid_key_tier}, {@code tactical_kind}/{@code tactical_uses},
 * {@code sealed_skill_tier}) so items are still recognised after extraction strips {@code
 * raid_loot}/{@code raid_run_id}.
 *
 * <p>The one legitimate overworld use is preserved: right-clicking a sealed skill tome is left
 * untouched for {@link RaidTomeListener} to open. Holding a protected item while right-clicking
 * plain storage (chest / trapped chest / ender chest / barrel / shulker box) or a normal toggle
 * (door / trapdoor / fence gate / button / lever ...) is also left untouched, because opening
 * those blocks never consumes the held item; every other right-click (air throws, placement
 * targets, processing/insertion blocks, unknown blocks) stays fail-closed denied.
 */
public final class RaidExtractedItemGuardListener implements Listener {

    static final String DENIED_MESSAGE = "レイドアイテムは地上ワールドでは使用・消費できません。";

    private static final Set<InventoryType> PROCESSING_INVENTORY_TYPES =
            EnumSet.of(
                    InventoryType.FURNACE,
                    InventoryType.BLAST_FURNACE,
                    InventoryType.SMOKER,
                    InventoryType.BREWING,
                    InventoryType.WORKBENCH,
                    InventoryType.CRAFTING,
                    InventoryType.CRAFTER,
                    InventoryType.ANVIL,
                    InventoryType.GRINDSTONE,
                    InventoryType.SMITHING,
                    InventoryType.ENCHANTING,
                    InventoryType.LOOM,
                    InventoryType.STONECUTTER,
                    InventoryType.CARTOGRAPHY,
                    InventoryType.BEACON,
                    InventoryType.MERCHANT,
                    InventoryType.DISPENSER,
                    InventoryType.DROPPER);

    private final String raidWorldName;

    public RaidExtractedItemGuardListener() {
        this("fugu_raid");
    }

    public RaidExtractedItemGuardListener(String raidWorldName) {
        this.raidWorldName =
                raidWorldName == null || raidWorldName.isBlank() ? "fugu_raid" : raidWorldName;
    }

    // ------------------------------------------------------------------ identification

    /**
     * Returns {@code true} for any fugu-raid owned item that must survive overworld use, even
     * after {@code raid_loot}/{@code raid_run_id} have been stripped on extraction.
     */
    static boolean isProtectedItem(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        if (RaidSealedTomeItems.isSealedTome(stack)
                || RaidTacticalItems.isTacticalItem(stack)
                || RaidGimmickService.isRaidKey(stack)
                || RaidArtifactItems.readAnyArtifactValueMinor(stack) > 0L) {
            return true;
        }
        // Fail-closed fallback: presence of any permanent raid identity key is enough. A plain
        // vanilla / other-module item never carries these fugu_raid:* keys.
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc == null) {
            return false;
        }
        return pdc.has(RaidArtifactItems.ARTIFACT_ID_KEY, PersistentDataType.STRING)
                || pdc.has(RaidArtifactItems.ARTIFACT_TIER_KEY, PersistentDataType.INTEGER)
                || pdc.has(RaidArtifactItems.ARTIFACT_VALUE_MINOR_KEY, PersistentDataType.LONG)
                || pdc.has(RaidGimmickService.RAID_KEY_TIER_KEY, PersistentDataType.INTEGER)
                || pdc.has(RaidTacticalItems.TACTICAL_KIND_KEY, PersistentDataType.STRING)
                || pdc.has(RaidTacticalItems.TACTICAL_USES_KEY, PersistentDataType.INTEGER)
                || pdc.has(RaidSealedTomeItems.SEALED_SKILL_TIER_KEY, PersistentDataType.INTEGER);
    }

    static boolean containsProtectedItem(ItemStack... stacks) {
        if (stacks == null) {
            return false;
        }
        for (ItemStack stack : stacks) {
            if (isProtectedItem(stack)) {
                return true;
            }
        }
        return false;
    }

    static boolean isProcessingInventoryType(InventoryType type) {
        return type != null && PROCESSING_INVENTORY_TYPES.contains(type);
    }

    static boolean isProcessingInventory(Inventory inventory) {
        return inventory != null && isProcessingInventoryType(inventory.getType());
    }

    /**
     * Returns {@code true} only for blocks whose right-click is a plain storage open or a normal
     * toggle that never consumes the held item: chests (incl. trapped/ender/copper variants),
     * barrels and shulker boxes, plus doors, trapdoors, fence gates, buttons and levers (and the
     * likewise non-consuming bed / note block / repeater / comparator / daylight detector / cake).
     *
     * <p>Everything else is not safe here and stays fail-closed denied by the interact handler:
     * processing and insertion blocks (brewing stand, furnace family, campfire, crafting table,
     * crafter, anvil/grindstone/smithing/enchanting, jukebox, lectern, flower pot, decorated pot,
     * composter, beacon, dispenser/dropper ...), ordinary solid blocks (placement or
     * ender-eye-throw targets) and any unknown/future block type.
     */
    static boolean isSafeInteractBlock(Material type) {
        if (type == null || type.isAir()) {
            return false;
        }
        switch (type) {
            case CHEST, TRAPPED_CHEST, ENDER_CHEST, BARREL, SHULKER_BOX, LEVER, NOTE_BLOCK, CAKE,
                    REPEATER, COMPARATOR, DAYLIGHT_DETECTOR -> {
                return true;
            }
            default -> {
                // Fall through to the family checks below.
            }
        }
        String name = type.name();
        return name.endsWith("_SHULKER_BOX")
                || name.endsWith("_CHEST")
                || name.endsWith("_DOOR")
                || name.endsWith("_TRAPDOOR")
                || name.endsWith("_FENCE_GATE")
                || name.endsWith("_BUTTON")
                || name.endsWith("_BED");
    }

    /** Returns {@code true} when {@code worldName} is outside the raid world (guard applies). */
    static boolean shouldGuardWorld(String worldName, String raidWorldName) {
        String raid = raidWorldName == null || raidWorldName.isBlank() ? "fugu_raid" : raidWorldName;
        return worldName == null || !worldName.equals(raid);
    }

    // ------------------------------------------------------------------ placement / use / consume

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Player player = event.getPlayer();
        if (player != null && isRaidPlayer(player)) {
            return;
        }
        Block placed = event.getBlockPlaced();
        if (placed != null && isRaidWorld(placed.getWorld())) {
            return;
        }
        if (isProtectedItem(event.getItemInHand())) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (isRaidPlayer(player)) {
            return;
        }
        if (event.useItemInHand() == Event.Result.DENY) {
            // Already denied by RaidTomeListener / RaidTacticalListener (NORMAL); do not double-notify.
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        if (!isProtectedItem(item)) {
            return;
        }
        if (RaidSealedTomeItems.isSealedTome(item)) {
            // Legitimate path: RaidTomeListener opens extracted tomes on right-click.
            return;
        }
        if (action == Action.RIGHT_CLICK_BLOCK
                && isSafeInteractBlock(clickedBlockType(event))
                && !isSneaking(player)) {
            // Safe storage / normal toggle: opening it never consumes the held item, so a
            // protected item in hand must not block it (G7-M40-01 guards consumption, not
            // storage). Sneaking bypasses the block interaction and would place/use the held
            // item instead, so sneak right-clicks stay denied below.
            return;
        }
        event.setUseInteractedBlock(Event.Result.DENY);
        event.setUseItemInHand(Event.Result.DENY);
        event.setCancelled(true);
        notifyDenied(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerInteractEntity(PlayerInteractEntityEvent event) {
        // Item frames are entities, so putting an artifact into a frame arrives here rather
        // than in PlayerInteractEvent. Villager/NPC interacts stay untouched so legitimate
        // trader GUIs (including artifact buyback) can still be opened with any hand.
        if (!(event.getRightClicked() instanceof ItemFrame)) {
            return;
        }
        Player player = event.getPlayer();
        if (isRaidPlayer(player)) {
            return;
        }
        if (isProtectedItem(handItem(player, event.getHand()))) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
        Player player = event.getPlayer();
        if (isRaidPlayer(player)) {
            return;
        }
        if (isProtectedItem(event.getPlayerItem())) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerItemConsume(PlayerItemConsumeEvent event) {
        Player player = event.getPlayer();
        if (isRaidPlayer(player)) {
            return;
        }
        if (isProtectedItem(event.getItem())) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    // ------------------------------------------------------------------ crafting stations

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareItemCraft(PrepareItemCraftEvent event) {
        Player player = playerOf(event.getView() == null ? null : event.getView().getPlayer());
        if (isRaidPlayer(player)) {
            return;
        }
        CraftingInventory inventory = event.getInventory();
        if (inventory != null && containsProtectedItem(inventory.getMatrix())) {
            inventory.setResult(null);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraftItem(CraftItemEvent event) {
        Player player = playerOf(event.getWhoClicked());
        if (isRaidPlayer(player)) {
            return;
        }
        CraftingInventory inventory = event.getInventory();
        boolean denied =
                (inventory != null
                                && (containsProtectedItem(inventory.getMatrix())
                                        || isProtectedItem(inventory.getResult())))
                        || isProtectedItem(event.getCurrentItem());
        if (denied) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        Block block = event.getBlock();
        if (block != null && isRaidWorld(block.getWorld())) {
            return;
        }
        if (isProtectedItem(event.getResult()) || crafterContainsProtectedItem(block)) {
            event.setCancelled(true);
        }
    }

    private static boolean crafterContainsProtectedItem(Block block) {
        if (block == null) {
            return false;
        }
        try {
            BlockState state = block.getState(false);
            if (state instanceof Crafter crafter) {
                Inventory inventory = crafter.getInventory();
                return inventory != null && containsProtectedItem(inventory.getContents());
            }
        } catch (RuntimeException ex) {
            // Test doubles / non-tile blocks may not expose a usable state; the result check
            // and the InventoryClick/Move guards still fail closed for crafter inputs.
            return false;
        }
        return false;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        Player player = playerOf(event.getView() == null ? null : event.getView().getPlayer());
        if (isRaidPlayer(player)) {
            return;
        }
        if (event.getInventory() != null
                && containsProtectedItem(event.getInventory().getContents())) {
            event.setResult(null);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareGrindstone(PrepareGrindstoneEvent event) {
        Player player = playerOf(event.getView() == null ? null : event.getView().getPlayer());
        if (isRaidPlayer(player)) {
            return;
        }
        if (event.getInventory() != null
                && containsProtectedItem(event.getInventory().getContents())) {
            event.setResult(null);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareSmithing(PrepareSmithingEvent event) {
        Player player = playerOf(event.getView() == null ? null : event.getView().getPlayer());
        if (isRaidPlayer(player)) {
            return;
        }
        if (event.getInventory() != null
                && containsProtectedItem(event.getInventory().getContents())) {
            event.setResult(null);
            notifyDenied(player);
        }
    }

    // ------------------------------------------------------------------ inventory movement

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event instanceof CraftItemEvent) {
            // Handled by onCraftItem with its own notify; avoid double-handling one click.
            return;
        }
        Player player = playerOf(event.getWhoClicked());
        if (player == null || isRaidPlayer(player)) {
            return;
        }
        Inventory top = event.getView() == null ? null : event.getView().getTopInventory();
        if (top == null || !isProcessingInventory(top) || isRaidInventory(top)) {
            return;
        }
        InventoryAction action = event.getAction();
        if (action == null) {
            return;
        }
        boolean denied = false;
        if (isTopSlotClick(event, top)) {
            // Placing (or hotbar-swapping) a protected item INTO a processing slot is denied.
            // Picking a protected item back OUT of such a slot stays allowed as a rescue path.
            if (action == InventoryAction.PLACE_ALL
                    || action == InventoryAction.PLACE_SOME
                    || action == InventoryAction.PLACE_ONE
                    || action == InventoryAction.SWAP_WITH_CURSOR) {
                denied = isProtectedItem(event.getCursor());
            } else if (action == InventoryAction.HOTBAR_SWAP) {
                denied = isProtectedItem(hotbarItem(event, player));
            }
        } else if (action == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            // Shift-click from the player inventory into a processing top inventory.
            denied = isProtectedItem(event.getCurrentItem());
        }
        if (denied) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        Player player = playerOf(event.getWhoClicked());
        if (player == null || isRaidPlayer(player)) {
            return;
        }
        Inventory top = event.getView() == null ? null : event.getView().getTopInventory();
        if (top == null || !isProcessingInventory(top) || isRaidInventory(top)) {
            return;
        }
        int topSize;
        try {
            topSize = top.getSize();
        } catch (RuntimeException ex) {
            topSize = 0;
        }
        boolean touchesTop = false;
        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot >= 0 && (topSize <= 0 || rawSlot < topSize)) {
                touchesTop = true;
                break;
            }
        }
        if (!touchesTop) {
            return;
        }
        boolean denied = isProtectedItem(event.getOldCursor());
        if (!denied && event.getNewItems() != null) {
            for (ItemStack created : event.getNewItems().values()) {
                if (isProtectedItem(created)) {
                    denied = true;
                    break;
                }
            }
        }
        if (denied) {
            event.setCancelled(true);
            notifyDenied(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryMoveItem(InventoryMoveItemEvent event) {
        if (!isProtectedItem(event.getItem())) {
            return;
        }
        if (isRaidInventory(event.getSource()) || isRaidInventory(event.getDestination())) {
            return;
        }
        // Hopper/automation into a furnace, brewing stand, crafter, workstation, merchant
        // input etc. would consume the item. Moving OUT of a processing inventory into
        // plain storage is a rescue path and stays allowed.
        if (isProcessingInventory(event.getDestination())) {
            event.setCancelled(true);
        }
    }

    // ------------------------------------------------------------------ helpers

    private boolean isTopSlotClick(InventoryClickEvent event, Inventory top) {
        Inventory clicked = null;
        try {
            clicked = event.getClickedInventory();
        } catch (RuntimeException ex) {
            clicked = null;
        }
        if (clicked != null && clicked == top) {
            return true;
        }
        int rawSlot = event.getRawSlot();
        int topSize;
        try {
            topSize = top.getSize();
        } catch (RuntimeException ex) {
            topSize = 0;
        }
        return rawSlot >= 0 && topSize > 0 && rawSlot < topSize;
    }

    private static Material clickedBlockType(PlayerInteractEvent event) {
        try {
            Block clicked = event.getClickedBlock();
            return clicked == null ? null : clicked.getType();
        } catch (RuntimeException ex) {
            // Test doubles may not stub the clicked block; an unknown target is treated as
            // unsafe (see isSafeInteractBlock) and stays fail-closed denied above.
            return null;
        }
    }

    private static boolean isSneaking(Player player) {
        try {
            return player != null && player.isSneaking();
        } catch (RuntimeException ex) {
            // Test doubles may not stub sneaking; the live server always answers here.
            return false;
        }
    }

    private static ItemStack hotbarItem(InventoryClickEvent event, Player player) {
        try {
            int button = event.getHotbarButton();
            PlayerInventory inventory = player == null ? null : player.getInventory();
            if (button < 0 || inventory == null) {
                return null;
            }
            return inventory.getItem(button);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static ItemStack handItem(Player player, EquipmentSlot hand) {
        if (player == null || hand == null) {
            return null;
        }
        try {
            PlayerInventory inventory = player.getInventory();
            if (inventory == null) {
                return null;
            }
            if (hand == EquipmentSlot.OFF_HAND) {
                return inventory.getItemInOffHand();
            }
            if (hand == EquipmentSlot.HAND) {
                return inventory.getItemInMainHand();
            }
        } catch (RuntimeException ex) {
            return null;
        }
        return null;
    }

    private boolean isRaidPlayer(Player player) {
        return player != null && isRaidWorld(player.getWorld());
    }

    private boolean isRaidWorld(World world) {
        return world != null && raidWorldName.equals(world.getName());
    }

    private boolean isRaidInventory(Inventory inventory) {
        if (inventory == null) {
            return false;
        }
        String worldName = inventoryWorldName(inventory);
        return worldName != null && raidWorldName.equals(worldName);
    }

    private static String inventoryWorldName(Inventory inventory) {
        try {
            Location location = inventory.getLocation();
            if (location != null && location.getWorld() != null) {
                return location.getWorld().getName();
            }
        } catch (RuntimeException ex) {
            // Fall through to holder-based resolution.
        }
        try {
            InventoryHolder holder = inventory.getHolder();
            if (holder instanceof BlockState blockState && blockState.getWorld() != null) {
                return blockState.getWorld().getName();
            }
            if (holder instanceof Entity entity && entity.getWorld() != null) {
                return entity.getWorld().getName();
            }
            if (holder instanceof org.bukkit.block.DoubleChest doubleChest
                    && doubleChest.getLocation() != null
                    && doubleChest.getLocation().getWorld() != null) {
                return doubleChest.getLocation().getWorld().getName();
            }
        } catch (RuntimeException ex) {
            return null;
        }
        return null;
    }

    private static Player playerOf(Object who) {
        return who instanceof Player player ? player : null;
    }

    private void notifyDenied(Player player) {
        if (player == null) {
            return;
        }
        player.sendActionBar(
                Component.text(DENIED_MESSAGE, NamedTextColor.RED)
                        .decoration(
                                net.kyori.adventure.text.format.TextDecoration.ITALIC, false));
    }

    @Override
    public String toString() {
        return "RaidExtractedItemGuardListener[raidWorld="
                + raidWorldName.toLowerCase(Locale.ROOT)
                + "]";
    }
}
