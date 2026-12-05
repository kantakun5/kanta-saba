package dev.fugu.bags;

import org.bukkit.inventory.ItemStack;

/** One backpack slot: prototype (amount 1) + virtual count. */
public final class BagSlot {
    private ItemStack prototype;
    private long count;

    public BagSlot() {}

    public BagSlot(ItemStack prototype, long count) {
        set(prototype, count);
    }

    public boolean isEmpty() {
        return prototype == null || count <= 0L;
    }

    public ItemStack prototype() {
        return prototype == null ? null : prototype.clone();
    }

    public long count() {
        return isEmpty() ? 0L : count;
    }

    public void set(ItemStack prototype, long count) {
        if (prototype == null || BagCurseRules.isAir(prototype.getType()) || count <= 0L) {
            clear();
            return;
        }
        ItemStack copy = prototype.clone();
        copy.setAmount(1);
        this.prototype = copy;
        this.count = count;
    }

    public long add(long amount, long max) {
        long accepted = BagMath.accept(count, amount, max);
        count += accepted;
        return accepted;
    }

    public long take(long amount) {
        if (isEmpty() || amount <= 0L) {
            return 0L;
        }
        long taken = Math.min(count, amount);
        count -= taken;
        if (count <= 0L) {
            clear();
        }
        return taken;
    }

    public boolean matches(ItemStack other) {
        if (isEmpty() || other == null || BagCurseRules.isAir(other.getType())) {
            return false;
        }
        ItemStack probe = other.clone();
        probe.setAmount(1);
        return prototype.isSimilar(probe);
    }

    public void clear() {
        prototype = null;
        count = 0L;
    }
}
