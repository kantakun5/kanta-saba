package dev.fugu.playerux;

import java.util.Map;
import java.util.UUID;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Item;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Pure safety predicates and zero-loss stack arithmetic for pet auto-pickup. */
public final class PetPickupRules {
    public static final double MAX_OWNER_DISTANCE = 48.0d;
    public static final String RAID_WORLD_NAME = "fugu_raid";
    public static final NamespacedKey RAID_LOOT_KEY = NamespacedKey.fromString("fugu_raid:raid_loot");

    public record AddOutcome(int remainingAmount, boolean shouldRemove, boolean anyCollected) {}

    private PetPickupRules() {}

    public static boolean isWorldEligible(String worldName) {
        return worldName != null && !worldName.isBlank() && !RAID_WORLD_NAME.equals(worldName);
    }

    public static boolean isEligibleGameMode(GameMode mode) {
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    public static boolean isWithinOwnerRange(double distanceSquared) {
        return isWithinOwnerRange(distanceSquared, MAX_OWNER_DISTANCE);
    }

    public static boolean isWithinOwnerRange(double distanceSquared, double maxDistance) {
        return Double.isFinite(distanceSquared)
                && distanceSquared >= 0.0d
                && Double.isFinite(maxDistance)
                && maxDistance > 0.0d
                && distanceSquared <= maxDistance * maxDistance;
    }

    public static boolean isWithinPickupRadius(double distanceSquared, double radius) {
        return Double.isFinite(distanceSquared)
                && distanceSquared >= 0.0d
                && Double.isFinite(radius)
                && radius > 0.0d
                && distanceSquared <= radius * radius;
    }

    public static boolean isOwnerAllowed(UUID petOwnerId, UUID itemOwnerId) {
        return petOwnerId != null && (itemOwnerId == null || petOwnerId.equals(itemOwnerId));
    }

    public static boolean canPlayerPickup(Item item) {
        if (item == null) {
            return false;
        }
        try {
            return item.canPlayerPickup();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    public static boolean isItemEntityCollectible(
            boolean dead,
            boolean valid,
            int pickupDelay,
            boolean hasEscrowToken,
            boolean hasRaidLoot) {
        return isItemEntityCollectible(dead, valid, pickupDelay, true, hasEscrowToken, hasRaidLoot);
    }

    public static boolean isItemEntityCollectible(
            boolean dead,
            boolean valid,
            int pickupDelay,
            boolean canPlayerPickup,
            boolean hasEscrowToken,
            boolean hasRaidLoot) {
        return !dead
                && valid
                && pickupDelay <= 0
                && canPlayerPickup
                && !hasEscrowToken
                && !hasRaidLoot;
    }

    private enum TagState {
        PRESENT,
        ABSENT,
        ERROR;

        boolean isProtected() {
            return this == PRESENT || this == ERROR;
        }
    }

    public static boolean hasEscrowToken(Item item, ItemStack stack) {
        return hasStringKey(item, DeathKeepService.ESCROW_DROP_TOKEN_KEY).isProtected()
                || hasAnyKey(stack, DeathKeepService.ESCROW_DROP_TOKEN_KEY).isProtected();
    }

    public static boolean hasRaidLootTag(Item item, ItemStack stack) {
        return hasByteFlag(item, RAID_LOOT_KEY).isProtected()
                || hasByteFlag(stack, RAID_LOOT_KEY).isProtected();
    }

    private static TagState hasStringKey(Item item, NamespacedKey key) {
        if (item == null || key == null) {
            return TagState.ABSENT;
        }
        try {
            PersistentDataContainer pdc = item.getPersistentDataContainer();
            if (pdc == null) {
                return TagState.ABSENT;
            }
            return pdc.has(key, PersistentDataType.STRING) ? TagState.PRESENT : TagState.ABSENT;
        } catch (RuntimeException ex) {
            return TagState.ERROR;
        }
    }

    private static TagState hasByteFlag(Item item, NamespacedKey key) {
        if (item == null || key == null) {
            return TagState.ABSENT;
        }
        try {
            PersistentDataContainer pdc = item.getPersistentDataContainer();
            if (pdc == null) {
                return TagState.ABSENT;
            }
            Byte flag = pdc.get(key, PersistentDataType.BYTE);
            return (flag != null && flag != (byte) 0) ? TagState.PRESENT : TagState.ABSENT;
        } catch (RuntimeException ex) {
            return TagState.ERROR;
        }
    }

    private static TagState hasAnyKey(ItemStack stack, NamespacedKey key) {
        if (stack == null || key == null) {
            return TagState.ABSENT;
        }
        try {
            if (!stack.hasItemMeta()) {
                return TagState.ABSENT;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return TagState.ABSENT;
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc == null) {
                return TagState.ABSENT;
            }
            return (pdc.has(key, PersistentDataType.STRING) || pdc.has(key, PersistentDataType.BYTE))
                    ? TagState.PRESENT
                    : TagState.ABSENT;
        } catch (RuntimeException ex) {
            return TagState.ERROR;
        }
    }

    private static TagState hasByteFlag(ItemStack stack, NamespacedKey key) {
        if (stack == null || key == null) {
            return TagState.ABSENT;
        }
        try {
            if (!stack.hasItemMeta()) {
                return TagState.ABSENT;
            }
            ItemMeta meta = stack.getItemMeta();
            if (meta == null) {
                return TagState.ABSENT;
            }
            PersistentDataContainer pdc = meta.getPersistentDataContainer();
            if (pdc == null) {
                return TagState.ABSENT;
            }
            Byte flag = pdc.get(key, PersistentDataType.BYTE);
            return (flag != null && flag != (byte) 0) ? TagState.PRESENT : TagState.ABSENT;
        } catch (RuntimeException ex) {
            return TagState.ERROR;
        }
    }

    public static int estimateLeftover(ItemStack[] storageContents, ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return 0;
        }
        int remaining = stack.getAmount();
        if (storageContents == null || storageContents.length == 0) {
            return remaining;
        }
        int maxStack = Math.max(1, stack.getMaxStackSize());
        for (ItemStack slot : storageContents) {
            if (slot == null || slot.getType().isAir() || slot.getAmount() <= 0) {
                continue;
            }
            boolean similar;
            try {
                similar = slot.isSimilar(stack);
            } catch (RuntimeException ex) {
                similar = false;
            }
            if (similar && slot.getAmount() < maxStack) {
                int addable = Math.min(remaining, maxStack - slot.getAmount());
                remaining -= addable;
                if (remaining <= 0) {
                    return 0;
                }
            }
        }
        for (ItemStack slot : storageContents) {
            if (slot == null || slot.getType().isAir() || slot.getAmount() <= 0) {
                remaining -= Math.min(remaining, maxStack);
                if (remaining <= 0) {
                    return 0;
                }
            }
        }
        return Math.max(0, remaining);
    }

    public static AddOutcome computeRemainingAfterAdd(
            int originalAmount, Map<Integer, ItemStack> leftover) {
        if (originalAmount <= 0) {
            return new AddOutcome(0, false, false);
        }
        if (leftover == null || leftover.isEmpty()) {
            return new AddOutcome(0, true, true);
        }
        int remaining = 0;
        for (ItemStack extra : leftover.values()) {
            if (extra != null && extra.getAmount() > 0) {
                remaining += extra.getAmount();
            }
        }
        if (remaining <= 0) {
            return new AddOutcome(0, true, true);
        }
        int clampedRemaining = Math.min(originalAmount, remaining);
        boolean collectedAny = clampedRemaining < originalAmount;
        return new AddOutcome(clampedRemaining, false, collectedAny);
    }
}
