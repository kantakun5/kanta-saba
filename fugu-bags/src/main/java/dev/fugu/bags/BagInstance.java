package dev.fugu.bags;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.ToLongFunction;
import org.bukkit.inventory.ItemStack;

/** One backpack instance. Contents are the source of truth (not item NBT). */
public final class BagInstance {
    public enum Lock {
        NONE,
        OPEN,
        ESCROW
    }

    private final UUID id;
    private final BagRarity rarity;
    private int generation;
    private long revision;
    private Lock lock = Lock.NONE;
    private String lockReason = "";
    private UUID openBy;
    private Object openView;
    private final BagSlot[] slots;

    public BagInstance(UUID id, BagRarity rarity) {
        this(id, rarity, 0, 0L);
    }

    public BagInstance(UUID id, BagRarity rarity, int generation, long revision) {
        this.id = id;
        this.rarity = rarity;
        this.generation = generation;
        this.revision = revision;
        this.slots = new BagSlot[rarity.slots()];
        for (int i = 0; i < slots.length; i++) {
            slots[i] = new BagSlot();
        }
    }

    public UUID id() {
        return id;
    }

    public BagRarity rarity() {
        return rarity;
    }

    public int generation() {
        return generation;
    }

    public long revision() {
        return revision;
    }

    public Lock lock() {
        return lock;
    }

    public String lockReason() {
        return lockReason;
    }

    public UUID openBy() {
        return openBy;
    }

    public Object openView() {
        return openView;
    }

    public boolean isOpen() {
        return lock == Lock.OPEN;
    }

    public boolean isOwnedBy(UUID playerId, Object view) {
        if (lock != Lock.OPEN || playerId == null || !playerId.equals(openBy)) {
            return false;
        }
        return openView == null || openView.equals(view);
    }

    public boolean isEmpty() {
        for (BagSlot slot : slots) {
            if (!slot.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    public int usedSlots() {
        int n = 0;
        for (BagSlot slot : slots) {
            if (!slot.isEmpty()) {
                n++;
            }
        }
        return n;
    }

    public BagSlot slot(int index) {
        if (index < 0 || index >= slots.length) {
            return null;
        }
        return slots[index];
    }

    public int slotCount() {
        return slots.length;
    }

    public boolean canOpen(UUID playerId) {
        if (lock == Lock.ESCROW) {
            return false;
        }
        if (lock == Lock.OPEN) {
            return playerId != null && playerId.equals(openBy);
        }
        return true;
    }

    public boolean tryLockOpen(UUID playerId) {
        return tryLockOpen(playerId, null);
    }

    public boolean tryLockOpen(UUID playerId, Object view) {
        if (playerId == null || lock == Lock.ESCROW) {
            return false;
        }
        if (lock == Lock.OPEN) {
            // Reject opening a second window while an active GUI view still owns the lock.
            if (openView != null || !playerId.equals(openBy)) {
                return false;
            }
            if (view != null) {
                openView = view;
            }
            return true;
        }
        lock = Lock.OPEN;
        lockReason = "open";
        openBy = playerId;
        openView = view;
        return true;
    }

    public void unlockOpen(UUID playerId) {
        unlockOpen(playerId, openView);
    }

    public boolean unlockOpen(UUID playerId, Object view) {
        if (lock != Lock.OPEN) {
            return false;
        }
        if (playerId != null && !playerId.equals(openBy)) {
            return false;
        }
        if (openView != null && !openView.equals(view)) {
            return false;
        }
        lock = Lock.NONE;
        lockReason = "";
        openBy = null;
        openView = null;
        return true;
    }

    public void lockEscrow() {
        lock = Lock.ESCROW;
        lockReason = "escrow";
        openBy = null;
        openView = null;
        revision++;
    }

    public void unlockEscrow() {
        if (lock == Lock.ESCROW) {
            lock = Lock.NONE;
            lockReason = "";
            revision++;
        }
    }

    public boolean alreadyStores(ItemStack incoming) {
        if (incoming == null || BagCurseRules.isAir(incoming.getType())) {
            return false;
        }
        for (BagSlot slot : slots) {
            if (!slot.isEmpty() && slot.matches(incoming)) {
                return true;
            }
        }
        return false;
    }

    /** Auto-pickup: only add onto types already in the bag. Never occupies a new slot. */
    public long depositMatchingOnly(ItemStack incoming) {
        if (lock == Lock.ESCROW || incoming == null || BagCurseRules.isAir(incoming.getType())) {
            return 0L;
        }
        if (BagItems.cannotDeposit(incoming)) {
            return 0L;
        }
        if (!alreadyStores(incoming)) {
            return 0L;
        }
        long taken = fillSimilar(incoming, incoming.getAmount());
        if (taken > 0L) {
            revision++;
        }
        return taken;
    }

    public List<PreviewLine> previewLines(int maxLines) {
        List<PreviewLine> out = new ArrayList<>();
        int shown = 0;
        int extra = 0;
        for (BagSlot slot : slots) {
            if (slot.isEmpty()) {
                continue;
            }
            if (shown < maxLines) {
                ItemStack proto = slot.prototype();
                out.add(new PreviewLine(proto.getType().translationKey(), slot.count()));
                shown++;
            } else {
                extra++;
            }
        }
        if (extra > 0) {
            out.add(new PreviewLine("", extra));
        }
        return out;
    }

    public record PreviewLine(String translationKey, long count) {}

    public long deposit(ItemStack incoming) {
        if (lock == Lock.ESCROW || incoming == null || BagCurseRules.isAir(incoming.getType())) {
            return 0L;
        }
        if (BagItems.cannotDeposit(incoming)) {
            return 0L;
        }
        long remaining = incoming.getAmount();
        if (remaining <= 0L) {
            return 0L;
        }
        long taken = 0L;
        taken += fillSimilar(incoming, remaining);
        remaining -= taken;
        if (remaining > 0L) {
            taken += fillEmpty(incoming, remaining);
        }
        if (taken > 0L) {
            revision++;
        }
        return taken;
    }

    /**
     * Withdraw up to {@code requested} items as vanilla-sized stacks. Never emits a stack
     * larger than {@link BagMath#VANILLA_STACK_CAP}.
     */
    public List<ItemStack> takeVanilla(int slotIndex, long requested) {
        List<ItemStack> out = new ArrayList<>();
        if (lock == Lock.ESCROW || requested <= 0L) {
            return out;
        }
        BagSlot slot = slot(slotIndex);
        if (slot == null || slot.isEmpty()) {
            return out;
        }
        ItemStack template = slot.prototype();
        int vanilla = BagMath.vanillaStackSize(template.getMaxStackSize());
        long taken = slot.take(requested);
        long left = taken;
        while (left > 0L) {
            int n = (int) Math.min(vanilla, left);
            ItemStack stack = template.clone();
            stack.setAmount(n);
            out.add(stack);
            left -= n;
        }
        if (taken > 0L) {
            revision++;
        }
        return out;
    }

    public long contentsValueMinor(ToLongFunction<ItemStack> quoteUnit) {
        long total = 0L;
        for (BagSlot slot : slots) {
            if (slot.isEmpty()) {
                continue;
            }
            long unit = Math.max(0L, quoteUnit.applyAsLong(slot.prototype()));
            total = saturatingAdd(total, BagMath.mul(unit, slot.count()));
        }
        return total;
    }

    public void setSlot(int index, ItemStack prototype, long count) {
        if (index < 0 || index >= slots.length) {
            return;
        }
        slots[index].set(prototype, count);
    }

    /** Clears every slot whose prototype carries VANISHING_CURSE (vanilla, stored, or PDC). */
    public int stripVanishingSlots() {
        int cleared = 0;
        for (BagSlot slot : slots) {
            if (slot.isEmpty()) {
                continue;
            }
            if (BagCurseRules.vanishingLevel(slot.prototype()) > 0) {
                slot.clear();
                cleared++;
            }
        }
        if (cleared > 0) {
            revision++;
        }
        return cleared;
    }

    private long fillSimilar(ItemStack incoming, long remaining) {
        long taken = 0L;
        for (BagSlot slot : slots) {
            if (remaining <= 0L) {
                break;
            }
            if (slot.isEmpty() || !slot.matches(incoming)) {
                continue;
            }
            long got = slot.add(remaining, rarity.maxStack());
            taken += got;
            remaining -= got;
        }
        return taken;
    }

    private long fillEmpty(ItemStack incoming, long remaining) {
        long taken = 0L;
        for (BagSlot slot : slots) {
            if (remaining <= 0L) {
                break;
            }
            if (!slot.isEmpty()) {
                continue;
            }
            long got = BagMath.accept(0L, remaining, rarity.maxStack());
            if (got <= 0L) {
                continue;
            }
            slot.set(incoming, got);
            taken += got;
            remaining -= got;
        }
        return taken;
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }
}
