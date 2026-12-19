package dev.fugu.bags;

import dev.fugu.core.api.BagCurseSpi;
import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class BagService implements BagQueryService, BagCurseSpi {
    private final BagStore store;
    private final BagGui gui;

    public BagService(BagStore store, BagGui gui) {
        this.store = store;
        this.gui = gui;
    }

    public BagStore store() {
        return store;
    }

    public ItemStack createBag(BagRarity rarity) {
        BagInstance instance = store.create(rarity);
        return BagItems.create(rarity, instance.id(), instance.generation());
    }

    @Override
    public ItemStack createEmptyBag(String rarity) {
        return BagRarity.parse(rarity).map(this::createBag).orElse(null);
    }

    @Override
    public String rarityName(ItemStack stack) {
        return BagItems.rarity(stack).map(BagRarity::name).orElse(null);
    }

    @Override
    public boolean retireIfEmpty(ItemStack stack) {
        BagInstance instance = resolve(stack);
        if (instance == null || !instance.isEmpty()) {
            return false;
        }
        return deleteBagInstance(instance.id());
    }

    public boolean openHeld(Player player) {
        if (player == null) {
            return false;
        }
        if (BagBoundaryRules.shouldDenyNewOperation(player)) {
            player.sendMessage("§c" + BagBoundaryRules.RAID_DENIED);
            return false;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        if (!BagItems.isBag(held)) {
            held = findFirstBag(player);
        }
        if (!BagItems.isBag(held)) {
            player.sendMessage("§cバッグを手に持ってください");
            return false;
        }
        return open(player, held);
    }

    public boolean open(Player player, ItemStack bagItem) {
        if (player == null || !player.isOnline() || player.isDead()) {
            return false;
        }
        if (BagBoundaryRules.shouldDenyNewOperation(player)) {
            player.sendMessage("§c" + BagBoundaryRules.RAID_DENIED);
            return false;
        }
        BagInstance instance = resolve(bagItem);
        if (instance == null) {
            player.sendMessage("§cこれはバックパックではありません");
            return false;
        }
        if (BagItems.generation(bagItem) != instance.generation()) {
            player.sendMessage("§cこのバッグは無効なコピーです（quarantine）");
            return false;
        }
        if (instance.lock() == BagInstance.Lock.ESCROW) {
            player.sendMessage("§c死亡保管中のため開けません");
            return false;
        }
        if (instance.isOpen()) {
            if (isActiveViewer(instance)) {
                player.sendMessage(
                        player.getUniqueId().equals(instance.openBy())
                                ? "§cこのバッグはすでに開いています"
                                : "§c他の人が使用中です");
                return false;
            }
            instance.unlockOpen(instance.openBy(), instance.openView());
        }
        Inventory inv = gui.createInventory(instance, bagItem);
        if (!instance.tryLockOpen(player.getUniqueId(), inv)) {
            player.sendMessage("§c今は開けません");
            return false;
        }
        boolean opened = false;
        try {
            opened = gui.openInventory(player, inv);
            return opened;
        } finally {
            if (!opened) {
                instance.unlockOpen(player.getUniqueId(), inv);
            }
        }
    }

    private static boolean isActiveViewer(BagInstance instance) {
        UUID viewerId = instance.openBy();
        Object openView = instance.openView();
        if (viewerId == null || openView == null) {
            return false;
        }
        Player viewer = Bukkit.getPlayer(viewerId);
        if (viewer == null || !viewer.isOnline() || viewer.isDead()) {
            return false;
        }
        Inventory top = viewer.getOpenInventory().getTopInventory();
        return openView.equals(top)
                && top.getHolder() instanceof BagGui.Holder holder
                && instance.id().equals(holder.instanceId());
    }

    public BagInstance resolve(ItemStack bagItem) {
        UUID id = BagItems.instanceId(bagItem).orElse(null);
        if (id == null) {
            return null;
        }
        BagInstance existing = store.get(id);
        if (existing != null) {
            return existing;
        }
        return null;
    }

    public void guiRefresh(Player player, BagInstance instance, Inventory top, ItemStack shell) {
        gui.refresh(instance, top);
        refreshShell(player, instance, shell);
    }

    public void refreshShell(ItemStack bagItem, BagInstance instance) {
        refreshShell(null, instance, bagItem);
    }

    public void refreshShell(Player player, BagInstance instance, ItemStack shell) {
        if (instance == null) {
            return;
        }
        if (shell != null) {
            BagItems.refreshLore(shell, instance);
        }
        if (player != null) {
            for (ItemStack stack : player.getInventory().getContents()) {
                if (instance.id().equals(BagItems.instanceId(stack).orElse(null))) {
                    BagItems.refreshLore(stack, instance);
                }
            }
            ItemStack cursor = player.getItemOnCursor();
            if (instance.id().equals(BagItems.instanceId(cursor).orElse(null))) {
                BagItems.refreshLore(cursor, instance);
            }
        }
        store.saveAsync();
    }

    @Override
    public boolean isBag(ItemStack stack) {
        return BagItems.isBag(stack);
    }

    @Override
    public boolean isEmptyBag(ItemStack stack) {
        BagInstance instance = resolve(stack);
        return instance != null && instance.isEmpty();
    }

    @Override
    public boolean isFilledBag(ItemStack stack) {
        UUID id = BagItems.instanceId(stack).orElse(null);
        if (id == null) {
            return false;
        }
        BagInstance instance = store.get(id);
        if (instance == null) {
            return true;
        }
        return !instance.isEmpty();
    }

    @Override
    public UUID instanceId(ItemStack stack) {
        return BagItems.instanceId(stack).orElse(null);
    }

    @Override
    public void lockEscrow(ItemStack stack) {
        BagInstance instance = resolve(stack);
        if (instance == null) {
            return;
        }
        closeOpenView(instance.id());
        instance.lockEscrow();
        store.saveAsync();
    }

    @Override
    public void unlockEscrow(ItemStack stack) {
        BagInstance instance = resolve(stack);
        if (instance == null) {
            return;
        }
        instance.unlockEscrow();
        store.saveAsync();
    }

    @Override
    public void closeOpenView(UUID instanceId) {
        BagInstance instance = store.get(instanceId);
        if (instance == null) {
            return;
        }
        UUID viewer = instance.openBy();
        Object view = instance.openView();
        if (viewer != null && Bukkit.getServer() != null) {
            Player player = Bukkit.getPlayer(viewer);
            if (player != null) {
                Inventory top = player.getOpenInventory().getTopInventory();
                if (top.getHolder() instanceof BagGui.Holder holder
                        && instanceId.equals(holder.instanceId())
                        && (view == null || view.equals(top))) {
                    player.closeInventory();
                }
            }
        }
        instance.unlockOpen(viewer, view);
    }

    @Override
    public long contentsValueMinor(ItemStack bag, ToLongFunction<ItemStack> quoteUnit) {
        BagInstance instance = resolve(bag);
        if (instance == null) {
            return 0L;
        }
        return instance.contentsValueMinor(quoteUnit);
    }

    @Override
    public int usedSlots(ItemStack bag) {
        BagInstance instance = resolve(bag);
        return instance == null ? 0 : instance.usedSlots();
    }

    @Override
    public int slotCount(ItemStack bag) {
        BagInstance instance = resolve(bag);
        return instance == null ? 0 : instance.slotCount();
    }

    @Override
    public List<BagInstance.PreviewLine> contentsPreview(ItemStack bag, int maxLines) {
        BagInstance instance = resolve(bag);
        if (instance == null) {
            return List.of();
        }
        return instance.previewLines(maxLines);
    }

    /**
     * Pickup auto-collect: only types already stored in a carried bag. Does not open new slots.
     */
    @Override
    public int maxVanishingLevelInBag(UUID bagId) {
        if (bagId == null) {
            return 0;
        }
        BagInstance instance = store.get(bagId);
        if (instance == null) {
            return 0;
        }
        int max = 0;
        for (int i = 0; i < instance.slotCount(); i++) {
            BagSlot slot = instance.slot(i);
            if (slot == null || slot.isEmpty()) {
                continue;
            }
            max = Math.max(max, BagCurseRules.vanishingLevel(slot.prototype()));
        }
        return max;
    }

    @Override
    public boolean bagHasVanishingContents(UUID bagId) {
        return maxVanishingLevelInBag(bagId) > 0;
    }

    @Override
    public int stripVanishingItemsInBag(UUID bagId) {
        if (bagId == null) {
            return 0;
        }
        BagInstance instance = store.get(bagId);
        if (instance == null) {
            return 0;
        }
        closeOpenView(bagId);
        int cleared = instance.stripVanishingSlots();
        if (cleared > 0) {
            store.saveAsync();
        }
        return cleared;
    }

    @Override
    public boolean deleteBagInstance(UUID bagId) {
        if (bagId == null) {
            return false;
        }
        closeOpenView(bagId);
        return store.deleteInstance(bagId);
    }

    public long autoDeposit(Player player, ItemStack incoming) {
        if (player == null || incoming == null || BagCurseRules.isAir(incoming.getType())) {
            return 0L;
        }
        if (BagItems.cannotDeposit(incoming)) {
            return 0L;
        }
        if (BagBoundaryRules.shouldDenyNewOperation(player)) {
            return 0L;
        }
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof BagGui.Holder) {
            return 0L;
        }
        long remaining = incoming.getAmount();
        long taken = 0L;
        for (ItemStack invItem : player.getInventory().getContents()) {
            if (remaining <= 0L) {
                break;
            }
            BagInstance instance = resolve(invItem);
            if (instance == null || instance.lock() == BagInstance.Lock.ESCROW) {
                continue;
            }
            ItemStack slice = incoming.clone();
            slice.setAmount((int) Math.min(remaining, Integer.MAX_VALUE));
            long got = instance.depositMatchingOnly(slice);
            taken += got;
            remaining -= got;
        }
        if (taken > 0L) {
            store.saveAsync();
        }
        return taken;
    }

    public void refreshCarriedShells(Player player) {
        if (player == null) {
            return;
        }
        for (ItemStack stack : player.getInventory().getContents()) {
            BagInstance instance = resolve(stack);
            if (instance != null) {
                BagItems.refreshLore(stack, instance);
            }
        }
    }

    private static ItemStack findFirstBag(Player player) {
        for (ItemStack stack : player.getInventory().getContents()) {
            if (BagItems.isBag(stack)) {
                return stack;
            }
        }
        return null;
    }
}
