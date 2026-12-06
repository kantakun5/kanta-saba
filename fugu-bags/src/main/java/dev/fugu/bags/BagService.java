package dev.fugu.bags;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public final class BagService implements BagQueryService {
    private final BagStore store;
    private final BagGui gui;
    private final BagPickerGui pickerGui;

    public BagService(BagStore store, BagGui gui) {
        this(store, gui, new BagPickerGui());
    }

    public BagService(BagStore store, BagGui gui, BagPickerGui pickerGui) {
        this.store = store;
        this.gui = gui;
        this.pickerGui = pickerGui;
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
        closeOpenView(instance.id());
        store.remove(instance.id());
        store.saveAsync();
        return true;
    }

    public boolean openHeld(Player player) {
        ItemStack held = player.getInventory().getItemInMainHand();
        if (BagItems.isBag(held)) {
            return open(player, held);
        }
        List<BagPickerGui.CarriedBag> carried = findCarriedBags(player);
        if (carried.isEmpty()) {
            player.sendMessage("§eバックパックを持っていません。§7手に持つか、インベントリに入れた状態で /bag を実行してください");
            return false;
        }
        if (carried.size() == 1) {
            return open(player, carried.get(0).stack());
        }
        pickerGui.open(player, this, carried);
        return true;
    }

    public List<BagPickerGui.CarriedBag> findCarriedBags(Player player) {
        if (player == null) {
            return List.of();
        }
        ItemStack[] contents = player.getInventory().getContents();
        List<BagPickerGui.CarriedBag> out = new ArrayList<>();
        for (int slot : BagPickerGui.findBagSlots(contents)) {
            out.add(new BagPickerGui.CarriedBag(slot, contents[slot]));
        }
        return out;
    }

    public boolean open(Player player, ItemStack bagItem) {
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
        if (!instance.canOpen(player.getUniqueId())) {
            player.sendMessage("§c他の人が使用中です");
            return false;
        }
        if (!instance.tryLockOpen(player.getUniqueId())) {
            player.sendMessage("§c今は開けません");
            return false;
        }
        gui.open(player, instance, bagItem);
        return true;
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
        instance.unlockOpen(viewer);
        if (viewer != null) {
            Player player = Bukkit.getPlayer(viewer);
            if (player != null && player.getOpenInventory().getTopInventory().getHolder() instanceof BagGui.Holder) {
                player.closeInventory();
            }
        }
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
    public long autoDeposit(Player player, ItemStack incoming) {
        if (player == null || incoming == null || incoming.getType().isAir()) {
            return 0L;
        }
        if (BagItems.cannotDeposit(incoming)) {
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


}
