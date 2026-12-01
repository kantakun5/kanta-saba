package dev.fugu.jukebox.service;

import dev.fugu.jukebox.net.JukeboxPacketSender;
import dev.fugu.jukebox.store.JukeboxRegistry;
import dev.fugu.jukebox.store.JukeboxRegistry.BlockKey;
import dev.fugu.jukebox.store.JukeboxRegistry.JukeboxInstance;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.Jukebox;
import org.bukkit.entity.Display;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Manages backpack jukebox items, following back ItemDisplays, hotbar slot checks,
 * creative clone deduplication, and crash/death/logout recovery inbox (Req 4, 10 & JB-02 [P0]).
 */
public final class BackpackService {
    public static final String PDC_INSTANCE = "fugu_jb_instance";
    public static final String PDC_VERSION = "fugu_jb_version";
    public static final String PDC_NONCE = "fugu_jb_nonce";

    public record BackpackItemTag(UUID instanceId, long version, String nonce) {
    }

    private final Plugin plugin;
    private final JukeboxRegistry registry;
    private final PlaybackManager playbackManager;
    private final VanillaDiscCoordinator discCoordinator;
    private final WorldHologramService hologramService;
    private final Logger logger;
    private volatile JukeboxPacketSender packetSender;

    private final NamespacedKey keyInstance;
    private final NamespacedKey keyVersion;
    private final NamespacedKey keyNonce;
    private final NamespacedKey keyDisplay;

    private final Map<UUID, ItemDisplay> backDisplaysByOwner = new HashMap<>();

    public BackpackService(
            Plugin plugin,
            JukeboxRegistry registry,
            PlaybackManager playbackManager,
            VanillaDiscCoordinator discCoordinator,
            WorldHologramService hologramService,
            Logger logger
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.registry = Objects.requireNonNull(registry, "registry");
        this.playbackManager = Objects.requireNonNull(playbackManager, "playbackManager");
        this.discCoordinator = Objects.requireNonNull(discCoordinator, "discCoordinator");
        this.hologramService = Objects.requireNonNull(hologramService, "hologramService");
        this.logger = logger;
        this.keyInstance = new NamespacedKey(plugin, PDC_INSTANCE);
        this.keyVersion = new NamespacedKey(plugin, PDC_VERSION);
        this.keyNonce = new NamespacedKey(plugin, PDC_NONCE);
        this.keyDisplay = hologramService.displayKey();
    }

    public void setPacketSender(JukeboxPacketSender sender) {
        this.packetSender = sender;
    }

    public Optional<BackpackItemTag> readTag(ItemStack item) {
        if (item == null || item.getType() != Material.JUKEBOX || !item.hasItemMeta()) {
            return Optional.empty();
        }
        PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
        String rawId = pdc.get(keyInstance, PersistentDataType.STRING);
        Long ver = pdc.get(keyVersion, PersistentDataType.LONG);
        String nonce = pdc.get(keyNonce, PersistentDataType.STRING);
        if (rawId == null || ver == null || nonce == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new BackpackItemTag(UUID.fromString(rawId), ver, nonce));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static final int MAX_CONTAINER_NESTING_DEPTH = 8;

    public boolean isBackpackItem(ItemStack item) {
        return readTag(item).isPresent();
    }

    public static boolean isBundleItem(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        Material type = item.getType();
        if (type == Material.BUNDLE || type.name().endsWith("_BUNDLE")) {
            return true;
        }
        return item.hasItemMeta() && item.getItemMeta() instanceof BundleMeta;
    }

    public static boolean isShulkerOrContainerItem(ItemStack item) {
        if (item == null || item.getType().isAir()) {
            return false;
        }
        Material type = item.getType();
        if (type.name().endsWith("SHULKER_BOX")) {
            return true;
        }
        if (item.hasItemMeta() && item.getItemMeta() instanceof BlockStateMeta bsm && bsm.hasBlockState()) {
            return bsm.getBlockState() instanceof Container;
        }
        return false;
    }

    public static boolean isNestedStorageItem(ItemStack item) {
        return isBundleItem(item) || isShulkerOrContainerItem(item);
    }

    /**
     * Recursively checks whether an item is a backpack jukebox OR a bundle/shulker/container
     * containing a backpack jukebox (JB-18).
     */
    public boolean containsBackpackItem(ItemStack item) {
        return containsBackpackItem(item, 0);
    }

    private boolean containsBackpackItem(ItemStack item, int depth) {
        if (item == null || item.getType().isAir() || depth > MAX_CONTAINER_NESTING_DEPTH) {
            return false;
        }
        if (readTag(item).isPresent()) {
            return true;
        }
        if (!item.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta) {
            for (ItemStack nested : bundleMeta.getItems()) {
                if (containsBackpackItem(nested, depth + 1)) {
                    return true;
                }
            }
        } else if (meta instanceof BlockStateMeta bsm && bsm.hasBlockState()) {
            BlockState state = bsm.getBlockState();
            if (state instanceof Container container) {
                for (ItemStack nested : container.getInventory().getContents()) {
                    if (containsBackpackItem(nested, depth + 1)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * Recursively collects all BackpackItemTags on an item or nested inside bundles/shulkers/containers (JB-18).
     */
    public List<BackpackItemTag> collectAllBackpackTags(ItemStack item) {
        List<BackpackItemTag> out = new ArrayList<>();
        collectAllBackpackTags(item, 0, out);
        return out;
    }

    private void collectAllBackpackTags(ItemStack item, int depth, List<BackpackItemTag> out) {
        if (item == null || item.getType().isAir() || depth > MAX_CONTAINER_NESTING_DEPTH) {
            return;
        }
        readTag(item).ifPresent(out::add);
        if (!item.hasItemMeta()) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta) {
            for (ItemStack nested : bundleMeta.getItems()) {
                collectAllBackpackTags(nested, depth + 1, out);
            }
        } else if (meta instanceof BlockStateMeta bsm && bsm.hasBlockState()) {
            BlockState state = bsm.getBlockState();
            if (state instanceof Container container) {
                for (ItemStack nested : container.getInventory().getContents()) {
                    collectAllBackpackTags(nested, depth + 1, out);
                }
            }
        }
    }

    public int countBackpackItems(ItemStack[] contents, ItemStack offhand, ItemStack cursor) {
        int count = 0;
        if (contents != null) {
            for (ItemStack item : contents) {
                count += collectAllBackpackTags(item).size();
            }
        }
        if (offhand != null && !containsReference(contents, offhand)) {
            count += collectAllBackpackTags(offhand).size();
        }
        if (cursor != null) {
            count += collectAllBackpackTags(cursor).size();
        }
        return count;
    }

    private static boolean containsReference(ItemStack[] contents, ItemStack target) {
        if (contents == null || target == null) return false;
        for (ItemStack item : contents) {
            if (item == target) {
                return true;
            }
        }
        return false;
    }

    public ItemStack createBackpackItem(JukeboxInstance inst) {
        ItemStack item = new ItemStack(Material.JUKEBOX, 1);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("背負いジュークボックス", NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                Component.text("設置すると元の位置から再生を継続します", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("/jb ui で設定・選曲", NamedTextColor.DARK_GRAY)
                        .decoration(TextDecoration.ITALIC, false)
        ));
        meta.setMaxStackSize(1);
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        pdc.set(keyInstance, PersistentDataType.STRING, inst.instanceId().toString());
        pdc.set(keyVersion, PersistentDataType.LONG, inst.version());
        pdc.set(keyNonce, PersistentDataType.STRING, inst.nonce());
        item.setItemMeta(meta);
        return item;
    }

    public boolean[] scanHotbarOccupied(Player player) {
        boolean[] occupied = new boolean[BackpackHotbarPolicy.HOTBAR_SIZE];
        PlayerInventory inv = player.getInventory();
        for (int i = 0; i < BackpackHotbarPolicy.HOTBAR_SIZE; i++) {
            ItemStack stack = inv.getItem(i);
            occupied[i] = stack != null && !stack.getType().isAir();
        }
        return occupied;
    }

    /**
     * Handles Ctrl+Shift+LMB (TOGGLE_BACKPACK) on a placed jukebox block.
     */
    public boolean pickupPlacedJukebox(Player player, Block block) {
        if (player == null || block == null || block.getType() != Material.JUKEBOX) {
            return false;
        }
        if (!player.getWorld().equals(block.getWorld())
                || player.getLocation().distanceSquared(block.getLocation().add(0.5, 0.5, 0.5)) > 42.25) {
            notifyPlayer(player, "warning", "ジュークボックスに近づいてください");
            return false;
        }
        BlockKey key = new BlockKey(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        boolean isAdmin = player.hasPermission("fugujukebox.admin");
        Optional<JukeboxInstance> existing = registry.findByBlock(key);
        JukeboxInstance inst;
        if (existing.isEmpty()) {
            try {
                inst = registry.registerPlaced(player.getUniqueId(), key);
            } catch (IOException e) {
                notifyPlayer(player, "error", "ジュークボックスの登録に失敗しました");
                return false;
            }
        } else {
            inst = existing.get();
        }

        BackpackHotbarPolicy.PickupDecision decision = BackpackHotbarPolicy.attemptPickupFromPlaced(
                registry, inst.instanceId(), player.getUniqueId(), isAdmin, scanHotbarOccupied(player)
        );
        if (!decision.ok()) {
            if (decision.status() == BackpackHotbarPolicy.Status.HOTBAR_FULL) {
                // Exact required Japanese message in both chat and TOAST
                player.sendMessage(Component.text(BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE, NamedTextColor.RED));
                JukeboxPacketSender sender = packetSender;
                if (sender != null) {
                    sender.sendToast(player, "warning", BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE);
                }
            } else {
                notifyPlayer(player, "warning", decision.message());
            }
            return false;
        }

        // Registry is ALREADY atomically persisted as CARRIED -> now safely mutate world & inventory
        if (block.getState() instanceof Jukebox jb) {
            jb.stopPlaying();
            jb.setRecord(null);
            jb.update(true, false);
        }
        discCoordinator.onBlockBreakOrInvalidated(key);
        hologramService.remove(inst.instanceId());
        block.setType(Material.AIR, false);

        player.getInventory().setItem(decision.hotbarSlot(), createBackpackItem(decision.instance()));
        spawnOrUpdateBackDisplay(player, decision.instance().instanceId());
        playbackManager.moveSessionToBackpack(decision.instance().instanceId(), player);
        notifyPlayer(player, "success", decision.message());
        return true;
    }

    /**
     * Handles wire CONTROL TOGGLE_BACKPACK action with optional preferred placed instanceId.
     */
    public boolean toggleBackpack(Player player) {
        return toggleBackpack(player, null);
    }

    public boolean toggleBackpack(Player player, UUID preferredInstanceId) {
        if (player == null) return false;
        if (preferredInstanceId != null && registry.findCarriedByOwner(player.getUniqueId()).isEmpty()) {
            Optional<JukeboxInstance> opt = registry.findById(preferredInstanceId);
            if (opt.isPresent()) {
                JukeboxInstance inst = opt.get();
                boolean isAdmin = player.hasPermission("fugujukebox.admin");
                if (inst.state() == JukeboxRegistry.State.PLACED
                        && registry.canModify(inst, player.getUniqueId(), isAdmin)
                        && inst.worldUuid() != null
                        && inst.worldUuid().equals(player.getWorld().getUID())) {
                    Block b = player.getWorld().getBlockAt(inst.blockX(), inst.blockY(), inst.blockZ());
                    if (b.getType() == Material.JUKEBOX) {
                        return pickupPlacedJukebox(player, b);
                    }
                }
            }
        }
        return toggleBackpackCommand(player);
    }

    /**
     * Handles /jb backpack command: picks up targeted jukebox, or equips a new carried jukebox,
     * or recovers from recovery inbox, or stores currently carried jukebox.
     */
    public boolean toggleBackpackCommand(Player player) {
        if (player == null) return false;
        Optional<JukeboxInstance> carried = registry.findCarriedByOwner(player.getUniqueId());
        if (carried.isPresent()) {
            // Already carrying: verify item exists (re-sync if needed) or inform player to place it
            sanitizePlayerInventory(player);
            if (!playerHasValidCarriedItem(player, carried.get())) {
                int slot = BackpackHotbarPolicy.findFirstEmptyHotbarSlot(scanHotbarOccupied(player));
                if (slot < 0) {
                    player.sendMessage(Component.text(BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE, NamedTextColor.RED));
                    if (packetSender != null) {
                        packetSender.sendToast(player, "warning", BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE);
                    }
                    return false;
                }
                player.getInventory().setItem(slot, createBackpackItem(carried.get()));
            }
            spawnOrUpdateBackDisplay(player, carried.get().instanceId());
            notifyPlayer(player, "info", "すでに背負いジュークボックスを装備中です（設置すると下ろせます）");
            return true;
        }

        // Check if looking at a placed jukebox within 6 blocks
        Block target = player.getTargetBlockExact(6);
        if (target != null && target.getType() == Material.JUKEBOX) {
            return pickupPlacedJukebox(player, target);
        }

        // Check recovery inbox first
        List<JukeboxInstance> recovery = registry.findRecoveryByOwner(player.getUniqueId());
        if (!recovery.isEmpty()) {
            return recoverOneForPlayer(player, recovery.get(0).instanceId(), false);
        }

        // Otherwise equip a new carried backpack jukebox
        BackpackHotbarPolicy.PickupDecision decision = BackpackHotbarPolicy.attemptCreateNewBackpack(
                registry, player.getUniqueId(), scanHotbarOccupied(player)
        );
        if (!decision.ok()) {
            if (decision.status() == BackpackHotbarPolicy.Status.HOTBAR_FULL) {
                player.sendMessage(Component.text(BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE, NamedTextColor.RED));
                if (packetSender != null) {
                    packetSender.sendToast(player, "warning", BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE);
                }
            } else {
                notifyPlayer(player, "warning", decision.message());
            }
            return false;
        }
        player.getInventory().setItem(decision.hotbarSlot(), createBackpackItem(decision.instance()));
        spawnOrUpdateBackDisplay(player, decision.instance().instanceId());
        notifyPlayer(player, "success", decision.message());
        return true;
    }

    /**
     * Pure pre-commit authorization check for BlockPlaceEvent at HIGH priority (JB-17).
     * Does NOT mutate registry CARRIED -> PLACED so later protection-plugin cancellations stay clean.
     */
    public boolean canPlaceCarriedItem(Player player, ItemStack itemInHand, Block placedBlock) {
        if (player == null || placedBlock == null) {
            return false;
        }
        Optional<BackpackItemTag> tagOpt = readTag(itemInHand);
        if (tagOpt.isEmpty()) {
            return false;
        }
        BackpackItemTag tag = tagOpt.get();
        if (!registry.isAuthoritativeCarriedCopy(tag.instanceId(), tag.version(), tag.nonce(), player.getUniqueId())) {
            // Stale or cloned item -> strip immediately and cancel
            sanitizePlayerInventory(player);
            return false;
        }
        BlockKey targetPos = new BlockKey(
                placedBlock.getWorld().getUID(), placedBlock.getX(), placedBlock.getY(), placedBlock.getZ()
        );
        Optional<JukeboxInstance> occupant = registry.findByBlock(targetPos);
        if (occupant.isPresent() && !occupant.get().instanceId().equals(tag.instanceId())) {
            notifyPlayer(player, "warning", "この位置には既にジュークボックスが登録されています");
            return false;
        }
        return true;
    }

    /**
     * Commits CARRIED -> PLACED ONLY after BlockPlaceEvent is final at MONITOR (JB-17 / JB-19).
     * Returns false on validation failure or IOException so caller fails closed and reverts the block.
     */
    public boolean commitPlaceCarriedItem(Player player, ItemStack itemInHand, Block placedBlock) {
        if (player == null || placedBlock == null) {
            return false;
        }
        Optional<BackpackItemTag> tagOpt = readTag(itemInHand);
        if (tagOpt.isEmpty()) {
            return false;
        }
        BackpackItemTag tag = tagOpt.get();
        if (!registry.isAuthoritativeCarriedCopy(tag.instanceId(), tag.version(), tag.nonce(), player.getUniqueId())) {
            sanitizePlayerInventory(player);
            return false;
        }
        BlockKey targetPos = new BlockKey(
                placedBlock.getWorld().getUID(), placedBlock.getX(), placedBlock.getY(), placedBlock.getZ()
        );
        try {
            JukeboxRegistry.TransitionResult tr = registry.transitionCarriedToPlaced(
                    tag.instanceId(), player.getUniqueId(), player.hasPermission("fugujukebox.admin"), targetPos
            );
            if (!tr.ok()) {
                notifyPlayer(player, "warning", "ジュークボックスを設置できませんでした: " + tr.error());
                return false;
            }
            despawnBackDisplay(player.getUniqueId());
            playbackManager.moveSessionToPlaced(tag.instanceId(), targetPos);
            return true;
        } catch (IOException e) {
            if (logger != null) {
                logger.warning("Failed to persist CARRIED->PLACED for instance " + tag.instanceId() + ": " + e.getMessage());
            }
            notifyPlayer(player, "error", "設置状態の保存に失敗しました");
            return false;
        }
    }

    /**
     * Places a carried backpack jukebox back into the world, preserving playback state.
     */
    public boolean handlePlaceCarriedItem(Player player, ItemStack itemInHand, Block placedBlock) {
        return canPlaceCarriedItem(player, itemInHand, placedBlock)
                && commitPlaceCarriedItem(player, itemInHand, placedBlock);
    }

    /**
     * Recovers a single RECOVERY inbox instance for a player (respawn / join / /jb admin recover).
     */
    public boolean recoverOneForPlayer(Player player, UUID instanceId, boolean adminOverride) {
        if (player == null) return false;
        int slot = BackpackHotbarPolicy.findFirstEmptyHotbarSlot(scanHotbarOccupied(player));
        if (slot < 0) {
            player.sendMessage(Component.text(BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE, NamedTextColor.RED));
            if (packetSender != null) {
                packetSender.sendToast(player, "warning", BackpackHotbarPolicy.HOTBAR_FULL_MESSAGE);
            }
            return false;
        }
        try {
            JukeboxRegistry.TransitionResult tr = registry.claimRecoveryToCarried(
                    instanceId, player.getUniqueId(), adminOverride
            );
            if (!tr.ok()) {
                return false;
            }
            sanitizePlayerInventory(player);
            player.getInventory().setItem(slot, createBackpackItem(tr.instance()));
            spawnOrUpdateBackDisplay(player, tr.instance().instanceId());
            notifyPlayer(player, "success", "回収ボックスからジュークボックスを復元しました");
            return true;
        } catch (IOException e) {
            if (logger != null) {
                logger.warning("Failed to persist recovery claim for instance " + instanceId + ": " + e.getMessage());
            }
            notifyPlayer(player, "error", "回収状態の保存に失敗しました");
            return false;
        }
    }

    public int recoverAllPendingForPlayer(Player player, boolean adminOverride) {
        if (player == null) return 0;
        List<JukeboxInstance> pending = registry.findRecoveryByOwner(player.getUniqueId());
        int count = 0;
        for (JukeboxInstance inst : pending) {
            if (recoverOneForPlayer(player, inst.instanceId(), adminOverride)) {
                count++;
                break; // Only 1 active carried jukebox at a time
            }
        }
        return count;
    }

    /**
     * Moves any carried jukebox owned by player into RECOVERY inbox idempotently.
     * Fail-closed persistence order (JB-19): persists RECOVERY to disk BEFORE removing items
     * from drops/inventory/offhand/cursor (or nested bundles/containers). If persistence throws
     * IOException, the physical item stays intact rather than vanishing.
     *
     * @return true if all instances persisted cleanly, false if any persistence failed
     */
    public boolean moveCarriedToRecovery(Player player, List<ItemStack> extraDropList) {
        if (player == null) return true;
        Set<UUID> instanceIds = new HashSet<>();
        registry.findCarriedByOwner(player.getUniqueId()).ifPresent(i -> instanceIds.add(i.instanceId()));

        // Phase 1: Collect all backpack instanceIds WITHOUT mutating drops or inventory yet
        if (extraDropList != null) {
            for (ItemStack item : extraDropList) {
                for (BackpackItemTag tag : collectAllBackpackTags(item)) {
                    instanceIds.add(tag.instanceId());
                }
            }
        }
        collectPlayerBackpackInstanceIds(player, instanceIds);

        // Phase 2: Persist RECOVERY FIRST before removing any physical item (JB-19)
        Set<UUID> failedPersistIds = new HashSet<>();
        for (UUID id : instanceIds) {
            try {
                JukeboxRegistry.TransitionResult tr = registry.transitionToRecovery(id);
                if (tr.ok()) {
                    playbackManager.stopSession(id);
                }
            } catch (IOException e) {
                failedPersistIds.add(id);
                if (logger != null) {
                    logger.warning("Failed to persist recovery for instance " + id + ": " + e.getMessage());
                }
            }
        }

        // Phase 3: Remove ONLY items whose RECOVERY persistence did NOT fail
        if (extraDropList != null) {
            stripBackpackItemsFromDropList(extraDropList, failedPersistIds);
        }
        stripBackpackItemsFromPlayer(player, failedPersistIds);

        if (failedPersistIds.isEmpty()) {
            despawnBackDisplay(player.getUniqueId());
            return true;
        }
        return false;
    }

    /**
     * Enforces exactly-once carried item copy invariant across a player's inventory, offhand,
     * cursor, AND nested bundles/shulkers/containers (JB-02 / JB-18).
     * Deletes any creative clones, wrong-version copies, wrong-owner copies, or duplicate copies.
     */
    public void sanitizePlayerInventory(Player player) {
        if (player == null) return;
        PlayerInventory inv = player.getInventory();
        Set<UUID> keptAuthoritative = new HashSet<>();

        ItemStack[] contents = inv.getContents();
        boolean modified = false;
        if (contents != null) {
            for (int i = 0; i < contents.length; i++) {
                ItemStack item = contents[i];
                if (item == null || item.getType().isAir()) continue;
                Optional<BackpackItemTag> tagOpt = readTag(item);
                if (tagOpt.isPresent()) {
                    BackpackItemTag tag = tagOpt.get();
                    boolean valid = registry.isAuthoritativeCarriedCopy(
                            tag.instanceId(), tag.version(), tag.nonce(), player.getUniqueId()
                    );
                    if (!valid || !keptAuthoritative.add(tag.instanceId())) {
                        inv.setItem(i, null);
                        modified = true;
                    } else if (item.getAmount() > 1) {
                        item.setAmount(1);
                        modified = true;
                    }
                } else if (sanitizeNestedContainer(item, player.getUniqueId(), keptAuthoritative, 0)) {
                    inv.setItem(i, item);
                    modified = true;
                }
            }
        }
        // Check offhand (never allow direct backpack item in offhand; sanitize nested containers too)
        ItemStack offhand = inv.getItemInOffHand();
        if (offhand != null && !offhand.getType().isAir()) {
            if (isBackpackItem(offhand)) {
                inv.setItemInOffHand(null);
                modified = true;
            } else if (!containsReference(contents, offhand)
                    && sanitizeNestedContainer(offhand, player.getUniqueId(), keptAuthoritative, 0)) {
                inv.setItemInOffHand(offhand);
                modified = true;
            }
        }
        // Check cursor (direct + nested containers)
        ItemStack cursor = player.getItemOnCursor();
        if (cursor != null && !cursor.getType().isAir()) {
            Optional<BackpackItemTag> cursorTag = readTag(cursor);
            if (cursorTag.isPresent()) {
                BackpackItemTag tag = cursorTag.get();
                boolean valid = registry.isAuthoritativeCarriedCopy(
                        tag.instanceId(), tag.version(), tag.nonce(), player.getUniqueId()
                );
                if (!valid || !keptAuthoritative.add(tag.instanceId())) {
                    player.setItemOnCursor(null);
                    modified = true;
                } else if (cursor.getAmount() > 1) {
                    cursor.setAmount(1);
                    modified = true;
                }
            } else if (sanitizeNestedContainer(cursor, player.getUniqueId(), keptAuthoritative, 0)) {
                player.setItemOnCursor(cursor);
                modified = true;
            }
        }
        if (modified) {
            player.updateInventory();
        }
    }

    private boolean sanitizeNestedContainer(ItemStack containerItem, UUID ownerUuid, Set<UUID> keptAuthoritative, int depth) {
        if (containerItem == null || containerItem.getType().isAir() || !containerItem.hasItemMeta()
                || depth > MAX_CONTAINER_NESTING_DEPTH) {
            return false;
        }
        ItemMeta meta = containerItem.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta) {
            List<ItemStack> items = bundleMeta.getItems();
            if (items.isEmpty()) return false;
            List<ItemStack> next = new ArrayList<>(items.size());
            boolean changed = false;
            for (ItemStack nested : items) {
                if (nested == null || nested.getType().isAir()) continue;
                Optional<BackpackItemTag> tagOpt = readTag(nested);
                if (tagOpt.isPresent()) {
                    BackpackItemTag tag = tagOpt.get();
                    boolean valid = registry.isAuthoritativeCarriedCopy(
                            tag.instanceId(), tag.version(), tag.nonce(), ownerUuid
                    );
                    if (!valid || !keptAuthoritative.add(tag.instanceId())) {
                        changed = true;
                        continue;
                    }
                    if (nested.getAmount() > 1) {
                        nested.setAmount(1);
                        changed = true;
                    }
                    next.add(nested);
                } else {
                    if (sanitizeNestedContainer(nested, ownerUuid, keptAuthoritative, depth + 1)) {
                        changed = true;
                    }
                    next.add(nested);
                }
            }
            if (changed) {
                bundleMeta.setItems(next);
                containerItem.setItemMeta(bundleMeta);
            }
            return changed;
        }
        if (meta instanceof BlockStateMeta bsm && bsm.hasBlockState()) {
            BlockState state = bsm.getBlockState();
            if (state instanceof Container container) {
                Inventory cinv = container.getInventory();
                ItemStack[] ccontents = cinv.getContents();
                boolean changed = false;
                for (int i = 0; i < ccontents.length; i++) {
                    ItemStack nested = ccontents[i];
                    if (nested == null || nested.getType().isAir()) continue;
                    Optional<BackpackItemTag> tagOpt = readTag(nested);
                    if (tagOpt.isPresent()) {
                        BackpackItemTag tag = tagOpt.get();
                        boolean valid = registry.isAuthoritativeCarriedCopy(
                                tag.instanceId(), tag.version(), tag.nonce(), ownerUuid
                        );
                        if (!valid || !keptAuthoritative.add(tag.instanceId())) {
                            cinv.setItem(i, null);
                            changed = true;
                        } else if (nested.getAmount() > 1) {
                            nested.setAmount(1);
                            changed = true;
                        }
                    } else if (sanitizeNestedContainer(nested, ownerUuid, keptAuthoritative, depth + 1)) {
                        cinv.setItem(i, nested);
                        changed = true;
                    }
                }
                if (changed) {
                    bsm.setBlockState(state);
                    containerItem.setItemMeta(bsm);
                }
                return changed;
            }
        }
        return false;
    }

    /**
     * Recursively checks inventory, offhand, cursor, and nested bundles/shulkers/containers
     * so a backpack item stored in a bundle or shulker NEVER triggers duplicate re-issue (JB-18).
     */
    boolean playerHasValidCarriedItem(Player player, JukeboxInstance inst) {
        if (player == null || inst == null) {
            return false;
        }
        PlayerInventory inv = player.getInventory();
        ItemStack[] contents = inv.getContents();
        if (contents != null) {
            for (ItemStack item : contents) {
                if (containsMatchingCarriedItem(item, inst)) {
                    return true;
                }
            }
        }
        if (containsMatchingCarriedItem(inv.getItemInOffHand(), inst)) {
            return true;
        }
        return containsMatchingCarriedItem(player.getItemOnCursor(), inst);
    }

    public boolean containsMatchingCarriedItem(ItemStack item, JukeboxInstance inst) {
        if (item == null || inst == null) return false;
        for (BackpackItemTag tag : collectAllBackpackTags(item)) {
            if (tag.instanceId().equals(inst.instanceId())
                    && tag.version() == inst.version()
                    && tag.nonce().equals(inst.nonce())) {
                return true;
            }
        }
        return false;
    }

    private void collectPlayerBackpackInstanceIds(Player player, Set<UUID> collectedIds) {
        PlayerInventory inv = player.getInventory();
        ItemStack[] contents = inv.getContents();
        if (contents != null) {
            for (ItemStack item : contents) {
                for (BackpackItemTag tag : collectAllBackpackTags(item)) {
                    collectedIds.add(tag.instanceId());
                }
            }
        }
        for (BackpackItemTag tag : collectAllBackpackTags(inv.getItemInOffHand())) {
            collectedIds.add(tag.instanceId());
        }
        for (BackpackItemTag tag : collectAllBackpackTags(player.getItemOnCursor())) {
            collectedIds.add(tag.instanceId());
        }
    }

    private void stripBackpackItemsFromDropList(List<ItemStack> drops, Set<UUID> failedPersistIds) {
        drops.removeIf(item -> {
            Optional<BackpackItemTag> tag = readTag(item);
            if (tag.isPresent()) {
                return !failedPersistIds.contains(tag.get().instanceId());
            }
            stripNestedBackpackItems(item, failedPersistIds, 0);
            return false;
        });
    }

    private void stripBackpackItemsFromPlayer(Player player, Set<UUID> failedPersistIds) {
        PlayerInventory inv = player.getInventory();
        ItemStack[] contents = inv.getContents();
        boolean modified = false;
        if (contents != null) {
            for (int i = 0; i < contents.length; i++) {
                ItemStack item = contents[i];
                if (item == null || item.getType().isAir()) continue;
                Optional<BackpackItemTag> tag = readTag(item);
                if (tag.isPresent()) {
                    if (!failedPersistIds.contains(tag.get().instanceId())) {
                        inv.setItem(i, null);
                        modified = true;
                    }
                } else if (stripNestedBackpackItems(item, failedPersistIds, 0)) {
                    inv.setItem(i, item);
                    modified = true;
                }
            }
        }
        ItemStack offhand = inv.getItemInOffHand();
        if (offhand != null && !offhand.getType().isAir()) {
            Optional<BackpackItemTag> off = readTag(offhand);
            if (off.isPresent()) {
                if (!failedPersistIds.contains(off.get().instanceId())) {
                    inv.setItemInOffHand(null);
                    modified = true;
                }
            } else if (!containsReference(contents, offhand) && stripNestedBackpackItems(offhand, failedPersistIds, 0)) {
                inv.setItemInOffHand(offhand);
                modified = true;
            }
        }
        ItemStack cursor = player.getItemOnCursor();
        if (cursor != null && !cursor.getType().isAir()) {
            Optional<BackpackItemTag> cur = readTag(cursor);
            if (cur.isPresent()) {
                if (!failedPersistIds.contains(cur.get().instanceId())) {
                    player.setItemOnCursor(null);
                    modified = true;
                }
            } else if (stripNestedBackpackItems(cursor, failedPersistIds, 0)) {
                player.setItemOnCursor(cursor);
                modified = true;
            }
        }
        if (modified) {
            player.updateInventory();
        }
    }

    private boolean stripNestedBackpackItems(ItemStack containerItem, Set<UUID> failedPersistIds, int depth) {
        if (containerItem == null || containerItem.getType().isAir() || !containerItem.hasItemMeta()
                || depth > MAX_CONTAINER_NESTING_DEPTH) {
            return false;
        }
        ItemMeta meta = containerItem.getItemMeta();
        if (meta instanceof BundleMeta bundleMeta) {
            List<ItemStack> items = bundleMeta.getItems();
            if (items.isEmpty()) return false;
            List<ItemStack> next = new ArrayList<>(items.size());
            boolean changed = false;
            for (ItemStack nested : items) {
                if (nested == null || nested.getType().isAir()) continue;
                Optional<BackpackItemTag> tag = readTag(nested);
                if (tag.isPresent()) {
                    if (!failedPersistIds.contains(tag.get().instanceId())) {
                        changed = true;
                        continue;
                    }
                    next.add(nested);
                } else {
                    if (stripNestedBackpackItems(nested, failedPersistIds, depth + 1)) {
                        changed = true;
                    }
                    next.add(nested);
                }
            }
            if (changed) {
                bundleMeta.setItems(next);
                containerItem.setItemMeta(bundleMeta);
            }
            return changed;
        }
        if (meta instanceof BlockStateMeta bsm && bsm.hasBlockState()) {
            BlockState state = bsm.getBlockState();
            if (state instanceof Container container) {
                Inventory cinv = container.getInventory();
                ItemStack[] ccontents = cinv.getContents();
                boolean changed = false;
                for (int i = 0; i < ccontents.length; i++) {
                    ItemStack nested = ccontents[i];
                    if (nested == null || nested.getType().isAir()) continue;
                    Optional<BackpackItemTag> tag = readTag(nested);
                    if (tag.isPresent()) {
                        if (!failedPersistIds.contains(tag.get().instanceId())) {
                            cinv.setItem(i, null);
                            changed = true;
                        }
                    } else if (stripNestedBackpackItems(nested, failedPersistIds, depth + 1)) {
                        cinv.setItem(i, nested);
                        changed = true;
                    }
                }
                if (changed) {
                    bsm.setBlockState(state);
                    containerItem.setItemMeta(bsm);
                }
                return changed;
            }
        }
        return false;
    }

    public void tickBackDisplays() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            Optional<JukeboxInstance> carried = registry.findCarriedByOwner(player.getUniqueId());
            if (carried.isEmpty()) {
                despawnBackDisplay(player.getUniqueId());
                continue;
            }
            spawnOrUpdateBackDisplay(player, carried.get().instanceId());
        }
    }

    public void spawnOrUpdateBackDisplay(Player player, UUID instanceId) {
        if (player == null || !player.isOnline()) return;
        Location backLoc = computeBackLocation(player);
        ItemDisplay existing = backDisplaysByOwner.get(player.getUniqueId());
        if (existing == null || !existing.isValid() || !existing.getWorld().equals(backLoc.getWorld())) {
            despawnBackDisplay(player.getUniqueId());
            ItemDisplay spawned = backLoc.getWorld().spawn(backLoc, ItemDisplay.class, e -> {
                e.setItemStack(new ItemStack(Material.JUKEBOX));
                e.setBillboard(Display.Billboard.FIXED);
                e.setPersistent(false);
                e.setInvulnerable(true);
                e.setTeleportDuration(2);
                e.setInterpolationDuration(2);
                e.getPersistentDataContainer().set(keyDisplay, PersistentDataType.STRING, instanceId.toString());
            });
            backDisplaysByOwner.put(player.getUniqueId(), spawned);
            existing = spawned;
        } else {
            existing.teleport(backLoc);
        }
        float yawRad = (float) Math.toRadians(-player.getLocation().getYaw());
        existing.setTransformation(new Transformation(
                new Vector3f(0f, 0f, 0f),
                new Quaternionf().rotateY(yawRad),
                new Vector3f(0.58f, 0.58f, 0.58f),
                new Quaternionf()
        ));
    }

    public void despawnBackDisplay(UUID ownerUuid) {
        ItemDisplay d = backDisplaysByOwner.remove(ownerUuid);
        if (d != null && d.isValid()) {
            d.remove();
        }
    }

    public void despawnAllBackDisplays() {
        for (ItemDisplay d : backDisplaysByOwner.values()) {
            if (d != null && d.isValid()) {
                d.remove();
            }
        }
        backDisplaysByOwner.clear();
    }

    public void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            moveCarriedToRecovery(p, null);
        }
        despawnAllBackDisplays();
    }

    public Set<UUID> activeCarriedInstanceIds() {
        Set<UUID> ids = new HashSet<>();
        for (JukeboxInstance inst : registry.findAllActive()) {
            if (inst.state() == JukeboxRegistry.State.CARRIED) {
                ids.add(inst.instanceId());
            }
        }
        return ids;
    }

    private static Location computeBackLocation(Player player) {
        Location loc = player.getLocation();
        double yawRad = Math.toRadians(loc.getYaw());
        double backX = Math.sin(yawRad) * 0.42;
        double backZ = -Math.cos(yawRad) * 0.42;
        double yOffset = player.isSneaking() ? 0.92 : 1.15;
        return new Location(loc.getWorld(), loc.getX() + backX, loc.getY() + yOffset, loc.getZ() + backZ);
    }

    private void notifyPlayer(Player player, String level, String message) {
        NamedTextColor color = switch (level) {
            case "error" -> NamedTextColor.RED;
            case "warning" -> NamedTextColor.GOLD;
            case "success" -> NamedTextColor.GREEN;
            default -> NamedTextColor.AQUA;
        };
        player.sendMessage(Component.text("[Jukebox] " + message, color));
        JukeboxPacketSender sender = packetSender;
        if (sender != null) {
            sender.sendToast(player, level, message);
        }
    }
}
