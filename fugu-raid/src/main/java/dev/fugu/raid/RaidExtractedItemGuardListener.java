package dev.fugu.raid;

import dev.fugu.raid.actionbar.RaidActionBarCompat;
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
import org.bukkit.entity.Item;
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
import org.bukkit.event.inventory.ClickType;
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
import org.bukkit.event.player.PlayerDropItemEvent;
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
 * sealed skill tomes must not be accidentally placed, thrown, dropped, eaten, crafted, brewed,
 * smelted or otherwise consumed by vanilla mechanics. Identification deliberately reuses the permanent PDC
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

    /**
     * Unique per-item exchange-return marker stamped at placement time (B-230 patrol R3):
     * while an item still carries it, the return is unresolved (ATTEMPTED/PLACED/PARTIAL), so
     * the item must not leave the player's own inventory (chest/container moves, drops) — that
     * would make the login marker scan miss it and re-place a duplicate. The marker is removed
     * by the exchange service once DONE is persisted (and swept at login), after which normal
     * movement is allowed again.
     */
    static final org.bukkit.NamespacedKey RETURN_MARKER_KEY =
            Objects.requireNonNull(
                    org.bukkit.NamespacedKey.fromString("fugu_raid:exchange_return_marker"),
                    "return marker key");

    static boolean isHeldReturnMarker(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return false;
            }
            String marker =
                    meta.getPersistentDataContainer()
                            .get(RETURN_MARKER_KEY, PersistentDataType.STRING);
            return marker != null && !marker.isBlank();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    private static boolean isHotbarHeldReturnMarker(InventoryClickEvent event, Player player) {
        try {
            int button = event.getHotbarButton();
            PlayerInventory inventory = player == null ? null : player.getInventory();
            if (button < 0 || inventory == null) {
                return true;
            }
            return isHeldReturnMarker(inventory.getItem(button));
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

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
     * Returns {@code true} for the top inventory of the player's own inventory screen (the 2x2
     * crafting grid whose holder is the viewing player, type {@code CRAFTING}). Shift-clicking
     * inside that screen only rearranges items between the hotbar and main inventory sections,
     * so such moves stay within safe storage; only placing a protected item into the 2x2 grid
     * itself is denied. A {@code CRAFTING}-typed top held by anyone else (or by nobody) is
     * treated as a real workstation-style processing inventory. Unknown holder/type errors fail
     * closed towards "not the player's own screen".
     */
    static boolean isPlayerSelfTop(Inventory top) {
        if (top == null) {
            return false;
        }
        InventoryType type;
        try {
            type = top.getType();
        } catch (RuntimeException ex) {
            return false;
        }
        if (type != InventoryType.CRAFTING && type != InventoryType.PLAYER) {
            return false;
        }
        try {
            return top.getHolder() instanceof Player;
        } catch (RuntimeException ex) {
            return false;
        }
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
        if (isHandItemProtected(player, event.getHand())) {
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
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        Player player = event.getPlayer();
        if (isRaidPlayer(player)) {
            // In-raid drops are owned by RaidSessionGuardListener (raid_loot denial and
            // self-drop marking); never interfere there.
            return;
        }
        Item dropped = event.getItemDrop();
        if (dropped == null
                || isProtectedItem(dropped.getItemStack())
                || isHeldReturnMarker(dropped.getItemStack())) {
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
        boolean denied;
        try {
            denied = isProtectedItem(event.getResult());
        } catch (RuntimeException ex) {
            // Unknown result (e.g. a null result clone in a test double) fails closed.
            denied = true;
        }
        if (!denied) {
            denied = crafterContainsProtectedItem(block);
        }
        if (denied) {
            event.setCancelled(true);
        }
    }

    /**
     * Returns {@code true} when the crafter inputs cannot be proven clean. Any failure to read
     * the crafter state/inventory (missing block, non-crafter state, null inventory or contents,
     * or a throwing test double) fails closed and denies the craft, matching the class-level
     * fail-closed contract; a readable inventory is judged by its actual contents.
     */
    private static boolean crafterContainsProtectedItem(Block block) {
        if (block == null) {
            return true;
        }
        try {
            BlockState state = block.getState(false);
            if (!(state instanceof Crafter crafter)) {
                return true;
            }
            Inventory inventory = crafter.getInventory();
            if (inventory == null) {
                return true;
            }
            ItemStack[] contents = inventory.getContents();
            return contents == null || containsProtectedItem(contents);
        } catch (RuntimeException ex) {
            return true;
        }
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
        InventoryAction action = event.getAction();
        // Q / ctrl-drop and click-outside drops are the same asset-loss path as
        // PlayerDropItemEvent, in any GUI (including the player's own screen).
        if (isDropAttempt(event, action)
                && (isProtectedItem(event.getCurrentItem())
                        || isProtectedItem(event.getCursor())
                        || isHeldReturnMarker(event.getCurrentItem())
                        || isHeldReturnMarker(event.getCursor()))) {
            event.setCancelled(true);
            notifyDenied(player);
            return;
        }
        Inventory top = event.getView() == null ? null : event.getView().getTopInventory();
        // B-230 patrol R3: a held (unresolved) exchange-return marker must not leave the
        // player's own inventory — shift-clicking it into a chest/container or placing /
        // hotbar-swapping it into a non-self top inventory would hide it from the login
        // marker scan and cause a duplicate re-placement.
        if (top != null && action != null && !isPlayerSelfTop(top) && !isRaidInventory(top)) {
            boolean heldMove = false;
            if (action == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
                heldMove =
                        !isTopSlotClick(event, top) && isHeldReturnMarker(event.getCurrentItem());
            } else if (isTopSlotClick(event, top)) {
                if (action == InventoryAction.PLACE_ALL
                        || action == InventoryAction.PLACE_SOME
                        || action == InventoryAction.PLACE_ONE
                        || action == InventoryAction.SWAP_WITH_CURSOR) {
                    heldMove = isHeldReturnMarker(event.getCursor());
                } else if (action == InventoryAction.HOTBAR_SWAP) {
                    heldMove = isHotbarHeldReturnMarker(event, player);
                }
            }
            if (heldMove) {
                event.setCancelled(true);
                notifyDenied(player);
                return;
            }
        }
        if (top == null || !isProcessingInventory(top) || isRaidInventory(top)) {
            return;
        }
        if (action == null) {
            return;
        }
        boolean denied = false;
        if (isTopSlotClick(event, top)) {
            // Placing (or hotbar-swapping) a protected item INTO a processing slot is denied.
            // Picking a protected item back OUT of such a slot stays allowed as a rescue path.
            // This includes the 2x2 grid of the player's own inventory screen.
            if (action == InventoryAction.PLACE_ALL
                    || action == InventoryAction.PLACE_SOME
                    || action == InventoryAction.PLACE_ONE
                    || action == InventoryAction.SWAP_WITH_CURSOR) {
                denied = isProtectedItem(event.getCursor());
            } else if (action == InventoryAction.HOTBAR_SWAP) {
                denied = isHotbarItemProtected(event, player);
            }
        } else if (action == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            // Shift-click from a bottom (player) slot towards the top inventory. For a real
            // workstation top that would land in a processing/crafting slot and is denied.
            // On the player's own inventory screen (CRAFTING top held by the player) a bottom
            // shift-click only rearranges between hotbar and main inventory sections, so it
            // stays allowed as safe storage; only 2x2 placement above is denied there.
            denied = !isPlayerSelfTop(top) && isProtectedItem(event.getCurrentItem());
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
        if (top == null || isRaidInventory(top)) {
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
        // B-230 patrol R3: dragging a held-marker stack into a non-self top inventory (chest
        // etc.) is denied even though plain storage tops are not processing inventories.
        if (!isPlayerSelfTop(top)) {
            boolean heldDrag = isHeldReturnMarker(event.getOldCursor());
            if (!heldDrag && event.getNewItems() != null) {
                for (ItemStack created : event.getNewItems().values()) {
                    if (isHeldReturnMarker(created)) {
                        heldDrag = true;
                        break;
                    }
                }
            }
            if (heldDrag) {
                event.setCancelled(true);
                notifyDenied(player);
                return;
            }
        }
        if (!isProcessingInventory(top)) {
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
        if (isHeldReturnMarker(event.getItem())) {
            boolean destinationIsPlayer = false;
            try {
                destinationIsPlayer =
                        event.getDestination() != null
                                && event.getDestination().getHolder() instanceof Player;
            } catch (RuntimeException ex) {
                destinationIsPlayer = false;
            }
            if (!destinationIsPlayer) {
                event.setCancelled(true);
                return;
            }
        }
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

    private static boolean isDropAttempt(InventoryClickEvent event, InventoryAction action) {
        if (event.getRawSlot() == -999) {
            // Clicking outside the window drops the cursor stack.
            return true;
        }
        if (action == InventoryAction.DROP_ALL_CURSOR
                || action == InventoryAction.DROP_ONE_CURSOR
                || action == InventoryAction.DROP_ALL_SLOT
                || action == InventoryAction.DROP_ONE_SLOT) {
            return true;
        }
        ClickType click = event.getClick();
        return click == ClickType.DROP || click == ClickType.CONTROL_DROP;
    }

    /**
     * Fail-closed sneak probe: an unreadable sneak state is treated as sneaking, so a
     * right-click that might place/use the held item instead of opening a safe block is denied.
     */
    private static boolean isSneaking(Player player) {
        try {
            return player == null || player.isSneaking();
        } catch (RuntimeException ex) {
            return true;
        }
    }

    /**
     * Fail-closed hotbar probe for {@code HOTBAR_SWAP} into a top slot: if the swapped-in hotbar
     * item cannot be read (no button/inventory, or a throwing accessor) the swap is denied.
     */
    private static boolean isHotbarItemProtected(InventoryClickEvent event, Player player) {
        try {
            int button = event.getHotbarButton();
            PlayerInventory inventory = player == null ? null : player.getInventory();
            if (button < 0 || inventory == null) {
                return true;
            }
            return isProtectedItem(inventory.getItem(button));
        } catch (RuntimeException ex) {
            return true;
        }
    }

    /**
     * Fail-closed hand-item probe for entity interacts (which carry no item accessor): if the
     * live hand item cannot be read, the interact is denied as if it held a protected item.
     */
    private static boolean isHandItemProtected(Player player, EquipmentSlot hand) {
        try {
            if (player == null || hand == null) {
                return true;
            }
            PlayerInventory inventory = player.getInventory();
            if (inventory == null) {
                return true;
            }
            if (hand == EquipmentSlot.OFF_HAND) {
                return isProtectedItem(inventory.getItemInOffHand());
            }
            if (hand == EquipmentSlot.HAND) {
                return isProtectedItem(inventory.getItemInMainHand());
            }
            return true;
        } catch (RuntimeException ex) {
            return true;
        }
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
        RaidActionBarCompat.show("FuguRaid", player,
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
