package dev.fugu.enchant;

import dev.fugu.api.item.BossResidueCatalog;
import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.core.api.BagCurseSpi;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.persistence.PersistentDataContainerView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Curse of Vanishing for any item that carries the enchant (including gacha blocks, stored books,
 * and nested containers). Removes from drops, keep-list, and inventory on death. Wins over Binding
 * keep. Soft-cap → wipe chance for the rest of the inventory ({@code soft/softCap}, 2048 → 100%).
 * Boss residue ({@code fugu_bosslife} PDC namespace, B-251) is exempt from wipe/strip removal:
 * residue never vanishes on death, even when the residue stack itself carries the curse. The
 * curse scan, wipe chance, and all non-residue removal behaviour are unchanged.
 */
public final class VanishingCurseListener implements Listener {
    static final int MAX_CONTAINER_DEPTH = 4;
    private static final NamespacedKey BAG_INSTANCE_PDC_KEY =
            new NamespacedKey(
                    EnchantBridgeContract.PDC_NAMESPACE, EnchantBridgeContract.BAG_INSTANCE_KEY);
    private final EnchantBridgeConfig config;

    public VanishingCurseListener(EnchantBridgeConfig config) {
        this.config = config;
    }

    static int vanishingLevel(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return 0;
        }
        return EnchantLevels.storedOrAppliedLevel(stack, Enchantment.VANISHING_CURSE);
    }

    static boolean hasVanishing(ItemStack stack) {
        return vanishingLevel(stack) > 0;
    }

    /** True when the stack carries any PDC key in the {@code fugu_bosslife} namespace. */
    static boolean isBossResidue(ItemStack stack) {
        if (stack == null || isAirMaterial(stack.getType()) || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        return hasBossResidueNamespace(meta.getPersistentDataContainer());
    }

    /** Namespace-wide residue check over {@code getKeys()} (no per-key enumeration, B-251). */
    static boolean hasBossResidueNamespace(PersistentDataContainerView pdc) {
        if (pdc == null) {
            return false;
        }
        try {
            for (NamespacedKey key : pdc.getKeys()) {
                if (key != null && BossResidueCatalog.PDC_NAMESPACE.equals(key.getNamespace())) {
                    return true;
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
        return false;
    }

    /**
     * Air check by enum compare (equivalent to {@link Material#isAir()} for the three air
     * materials, plus null). Avoids {@code Material#isAir()}, whose registry-backed
     * initialisation is unavailable in offline unit tests.
     */
    private static boolean isAirMaterial(Material material) {
        return material == null
                || material == Material.AIR
                || material == Material.CAVE_AIR
                || material == Material.VOID_AIR;
    }

    /**
     * Strip/wipe target: cursed stacks vanish, except boss residue — residue never vanishes on
     * death (B-251), even when the residue stack itself carries the curse. The cursed judgement
     * ({@link #hasVanishing}) itself is unchanged.
     */
    static boolean shouldVanish(ItemStack stack) {
        return shouldVanish(
                stack,
                VanishingCurseListener::hasVanishing,
                VanishingCurseListener::isBossResidue);
    }

    static <T> boolean shouldVanish(
            T stack, Predicate<T> hasVanishingFn, Predicate<T> isBossResidueFn) {
        return stack != null
                && hasVanishingFn != null
                && isBossResidueFn != null
                && hasVanishingFn.test(stack)
                && !isBossResidueFn.test(stack);
    }

    /**
     * Wipe-all list handling: every entry is removed by the surrounding clear, but boss residue
     * entries are evacuated first and restored (same list, original order) afterwards — so
     * residue in drops stays in drops for downstream death handling (B-251).
     */
    static <T> void wipePreservingResidue(List<T> items, Predicate<T> isBossResidueFn) {
        if (items == null) {
            return;
        }
        List<T> kept = new ArrayList<>();
        for (T item : items) {
            if (item != null && isBossResidueFn != null && isBossResidueFn.test(item)) {
                kept.add(item);
            }
        }
        items.clear();
        items.addAll(kept);
    }

    /** Generic strip-from-list core: stripped entries are removed, survivors are reported. */
    static <T> void stripVanishingFromList(
            List<T> items,
            Predicate<T> shouldStripFn,
            Consumer<T> onStripped,
            Consumer<T> onSurvivor) {
        if (items == null) {
            return;
        }
        Iterator<T> it = items.iterator();
        while (it.hasNext()) {
            T item = it.next();
            if (shouldStripFn != null && shouldStripFn.test(item)) {
                if (onStripped != null) {
                    onStripped.accept(item);
                }
                it.remove();
            } else if (onSurvivor != null) {
                onSurvivor.accept(item);
            }
        }
    }

    static BagCurseSpi loadBagCurseSpi() {
        try {
            return Bukkit.getServicesManager().load(BagCurseSpi.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static UUID extractBagId(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        return extractBagId(stack.getItemMeta());
    }

    static UUID extractBagId(ItemMeta meta) {
        if (meta == null) {
            return null;
        }
        String raw =
                meta.getPersistentDataContainer()
                        .get(BAG_INSTANCE_PDC_KEY, PersistentDataType.STRING);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static int maxVanishingSoftRecursive(ItemStack stack, int softCap, int depth) {
        return maxVanishingSoftRecursive(stack, softCap, depth, null);
    }

    static int maxVanishingSoftRecursive(
            ItemStack stack, int softCap, int depth, BagCurseSpi spi) {
        if (stack == null || stack.getType().isAir() || depth > MAX_CONTAINER_DEPTH) {
            return 0;
        }
        int max = EnchantHands.soft(vanishingLevel(stack), softCap);
        if (spi != null) {
            UUID bagId = extractBagId(stack);
            if (bagId != null) {
                max = Math.max(max, EnchantHands.soft(spi.maxVanishingLevelInBag(bagId), softCap));
            }
        }
        ItemContainerContents containerData = safeContainerContents(stack);
        if (containerData != null) {
            for (ItemStack child : containerData.contents()) {
                max = Math.max(max, maxVanishingSoftRecursive(child, softCap, depth + 1, spi));
            }
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BlockStateMeta bsm
                    && bsm.hasBlockState()
                    && bsm.getBlockState() instanceof Container c) {
                for (ItemStack child : c.getInventory().getContents()) {
                    max = Math.max(max, maxVanishingSoftRecursive(child, softCap, depth + 1, spi));
                }
            }
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                for (ItemStack child : bundle.getItems()) {
                    max = Math.max(max, maxVanishingSoftRecursive(child, softCap, depth + 1, spi));
                }
            }
        }
        return max;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (!config.enabled()) {
            return;
        }
        Player player = event.getEntity();
        processDeath(
                player.getInventory(),
                event.getDrops(),
                event.getItemsToKeep(),
                loadBagCurseSpi(),
                ThreadLocalRandom.current().nextDouble());
    }

    void processDeath(
            PlayerInventory inv,
            List<ItemStack> drops,
            List<ItemStack> itemsToKeep,
            BagCurseSpi spi,
            double roll) {
        if (!config.enabled() || inv == null) {
            return;
        }
        int softCap = config.softCap(Enchantment.VANISHING_CURSE);
        int maxSoft = maxVanishingSoft(inv, drops, itemsToKeep, softCap, spi);
        boolean wipeAll =
                maxSoft > 0 && roll < config.vanishingInventoryWipeChance(maxSoft);

        if (wipeAll) {
            if (spi != null) {
                Set<UUID> bagIds = new LinkedHashSet<>();
                collectBagIds(inv, drops, itemsToKeep, bagIds);
                deleteWipedBags(bagIds, spi);
            }
            wipeInventory(inv);
            // Boss residue survives wipe-all (B-251): evacuate it from each death list and
            // restore it into the same list, so drops residue remains available downstream.
            // Non-residue entries are cleared exactly as before.
            wipePreservingResidue(drops, VanishingCurseListener::isBossResidue);
            wipePreservingResidue(itemsToKeep, VanishingCurseListener::isBossResidue);
            return;
        }

        Set<UUID> vanishedBagIds = new LinkedHashSet<>();
        Set<UUID> survivingBagIds = new LinkedHashSet<>();
        stripInventory(inv, vanishedBagIds, survivingBagIds);
        stripItemList(drops, vanishedBagIds, survivingBagIds);
        stripItemList(itemsToKeep, vanishedBagIds, survivingBagIds);
        reconcileBagsNoWipe(vanishedBagIds, survivingBagIds, spi);
    }

    static int maxBagVanishingSoft(Iterable<UUID> bagIds, int softCap, BagCurseSpi spi) {
        if (spi == null || bagIds == null) {
            return 0;
        }
        int max = 0;
        for (UUID bagId : bagIds) {
            if (bagId != null) {
                max = Math.max(max, EnchantHands.soft(spi.maxVanishingLevelInBag(bagId), softCap));
            }
        }
        return max;
    }

    static void deleteWipedBags(Iterable<UUID> bagIds, BagCurseSpi spi) {
        if (spi == null || bagIds == null) {
            return;
        }
        Set<UUID> seen = new HashSet<>();
        for (UUID bagId : bagIds) {
            if (bagId != null && seen.add(bagId)) {
                spi.deleteBagInstance(bagId);
            }
        }
    }

    static void reconcileBagsNoWipe(
            Iterable<UUID> vanishedBagIds, Iterable<UUID> survivingBagIds, BagCurseSpi spi) {
        if (spi == null) {
            return;
        }
        Set<UUID> handled = new HashSet<>();
        if (vanishedBagIds != null) {
            for (UUID bagId : vanishedBagIds) {
                if (bagId != null && handled.add(bagId)) {
                    spi.deleteBagInstance(bagId);
                }
            }
        }
        if (survivingBagIds != null) {
            for (UUID bagId : survivingBagIds) {
                if (bagId != null && handled.add(bagId)) {
                    spi.stripVanishingItemsInBag(bagId);
                }
            }
        }
    }

    static int maxVanishingSoft(
            PlayerInventory inv, List<ItemStack> drops, EnchantBridgeConfig cfg) {
        if (inv == null || cfg == null) {
            return 0;
        }
        return maxVanishingSoft(
                inv, drops, cfg.softCap(Enchantment.VANISHING_CURSE), loadBagCurseSpi());
    }

    static int maxVanishingSoft(
            PlayerInventory inv, List<ItemStack> drops, int softCap, BagCurseSpi spi) {
        return maxVanishingSoft(inv, drops, null, softCap, spi);
    }

    static int maxVanishingSoft(
            PlayerInventory inv,
            List<ItemStack> drops,
            List<ItemStack> itemsToKeep,
            int softCap,
            BagCurseSpi spi) {
        int max = 0;
        ItemStack[] contents = null;
        if (inv != null) {
            max = Math.max(max, maxVanishingSoftRecursive(inv.getItemInMainHand(), softCap, 0, spi));
            max = Math.max(max, maxVanishingSoftRecursive(inv.getItemInOffHand(), softCap, 0, spi));
            max = Math.max(max, maxVanishingSoftRecursive(inv.getHelmet(), softCap, 0, spi));
            max = Math.max(max, maxVanishingSoftRecursive(inv.getChestplate(), softCap, 0, spi));
            max = Math.max(max, maxVanishingSoftRecursive(inv.getLeggings(), softCap, 0, spi));
            max = Math.max(max, maxVanishingSoftRecursive(inv.getBoots(), softCap, 0, spi));
            contents = inv.getContents();
        }
        return Math.max(max, maxVanishingSoft(contents, drops, itemsToKeep, softCap, spi));
    }

    static int maxVanishingSoft(
            ItemStack[] inv,
            List<ItemStack> drops,
            List<ItemStack> itemsToKeep,
            int softCap,
            BagCurseSpi spi) {
        return maxVanishingSoftEntries(
                inv == null ? null : Arrays.asList(inv),
                drops,
                itemsToKeep,
                stack -> maxVanishingSoftRecursive(stack, softCap, 0, spi));
    }

    static <T> int maxVanishingSoftEntries(
            Iterable<T> inv,
            Iterable<T> drops,
            Iterable<T> itemsToKeep,
            ToIntFunction<T> levelResolver) {
        if (levelResolver == null) {
            return 0;
        }
        int max = 0;
        if (inv != null) {
            for (T stack : inv) {
                if (stack != null) {
                    max = Math.max(max, levelResolver.applyAsInt(stack));
                }
            }
        }
        if (drops != null) {
            for (T drop : drops) {
                if (drop != null) {
                    max = Math.max(max, levelResolver.applyAsInt(drop));
                }
            }
        }
        if (itemsToKeep != null) {
            for (T kept : itemsToKeep) {
                if (kept != null) {
                    max = Math.max(max, levelResolver.applyAsInt(kept));
                }
            }
        }
        return max;
    }

    private static void collectBagIds(
            PlayerInventory inv,
            List<ItemStack> drops,
            List<ItemStack> itemsToKeep,
            Set<UUID> out) {
        if (inv != null) {
            collectBagIdsFromStack(inv.getItemInMainHand(), 0, out);
            collectBagIdsFromStack(inv.getItemInOffHand(), 0, out);
            collectBagIdsFromStack(inv.getHelmet(), 0, out);
            collectBagIdsFromStack(inv.getChestplate(), 0, out);
            collectBagIdsFromStack(inv.getLeggings(), 0, out);
            collectBagIdsFromStack(inv.getBoots(), 0, out);
            ItemStack[] contents = inv.getContents();
            if (contents != null) {
                for (ItemStack stack : contents) {
                    collectBagIdsFromStack(stack, 0, out);
                }
            }
        }
        if (drops != null) {
            for (ItemStack drop : drops) {
                collectBagIdsFromStack(drop, 0, out);
            }
        }
        if (itemsToKeep != null) {
            for (ItemStack kept : itemsToKeep) {
                collectBagIdsFromStack(kept, 0, out);
            }
        }
    }

    private static void collectBagIdsFromStack(ItemStack stack, int depth, Set<UUID> out) {
        if (stack == null || stack.getType().isAir() || depth > MAX_CONTAINER_DEPTH) {
            return;
        }
        UUID bagId = extractBagId(stack);
        if (bagId != null) {
            out.add(bagId);
        }
        ItemContainerContents containerData = safeContainerContents(stack);
        if (containerData != null) {
            for (ItemStack child : containerData.contents()) {
                collectBagIdsFromStack(child, depth + 1, out);
            }
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BlockStateMeta bsm
                    && bsm.hasBlockState()
                    && bsm.getBlockState() instanceof Container c) {
                for (ItemStack child : c.getInventory().getContents()) {
                    collectBagIdsFromStack(child, depth + 1, out);
                }
            }
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                for (ItemStack child : bundle.getItems()) {
                    collectBagIdsFromStack(child, depth + 1, out);
                }
            }
        }
    }

    private static void recordSurvivingBag(ItemStack stack, Set<UUID> survivingBagIds) {
        UUID bagId = extractBagId(stack);
        if (bagId != null) {
            survivingBagIds.add(bagId);
        }
    }

    private static void wipeInventory(PlayerInventory inv) {
        inv.clear();
        inv.setItemInMainHand(null);
        inv.setItemInOffHand(null);
        inv.setHelmet(null);
        inv.setChestplate(null);
        inv.setLeggings(null);
        inv.setBoots(null);
    }

    private static void stripInventory(
            PlayerInventory inv, Set<UUID> vanishedBagIds, Set<UUID> survivingBagIds) {
        clearOrStripIfVanishing(
                inv.getItemInMainHand(), inv::setItemInMainHand, vanishedBagIds, survivingBagIds);
        clearOrStripIfVanishing(
                inv.getItemInOffHand(), inv::setItemInOffHand, vanishedBagIds, survivingBagIds);
        clearOrStripIfVanishing(
                inv.getHelmet(), inv::setHelmet, vanishedBagIds, survivingBagIds);
        clearOrStripIfVanishing(
                inv.getChestplate(), inv::setChestplate, vanishedBagIds, survivingBagIds);
        clearOrStripIfVanishing(
                inv.getLeggings(), inv::setLeggings, vanishedBagIds, survivingBagIds);
        clearOrStripIfVanishing(
                inv.getBoots(), inv::setBoots, vanishedBagIds, survivingBagIds);
        ItemStack[] contents = inv.getContents();
        if (contents == null) {
            return;
        }
        boolean changed = false;
        for (int i = 0; i < contents.length; i++) {
            ItemStack item = contents[i];
            if (item == null || item.getType().isAir()) {
                continue;
            }
            if (shouldVanish(item)) {
                collectBagIdsFromStack(item, 0, vanishedBagIds);
                contents[i] = null;
                changed = true;
            } else {
                recordSurvivingBag(item, survivingBagIds);
                if (stripNestedContainers(item, 0, vanishedBagIds, survivingBagIds)) {
                    changed = true;
                }
            }
        }
        if (changed) {
            inv.setContents(contents);
        }
    }

    private static void clearOrStripIfVanishing(
            ItemStack stack,
            java.util.function.Consumer<ItemStack> setter,
            Set<UUID> vanishedBagIds,
            Set<UUID> survivingBagIds) {
        if (stack == null || stack.getType().isAir()) {
            return;
        }
        if (shouldVanish(stack)) {
            collectBagIdsFromStack(stack, 0, vanishedBagIds);
            setter.accept(null);
        } else {
            recordSurvivingBag(stack, survivingBagIds);
            if (stripNestedContainers(stack, 0, vanishedBagIds, survivingBagIds)) {
                setter.accept(stack);
            }
        }
    }

    static void stripItemList(
            List<ItemStack> items, Set<UUID> vanishedBagIds, Set<UUID> survivingBagIds) {
        // Cursed boss residue is kept (B-251); every other cursed stack is removed exactly
        // as before, and null/air entries are left untouched.
        stripVanishingFromList(
                items,
                item -> shouldVanish(item),
                item -> collectBagIdsFromStack(item, 0, vanishedBagIds),
                item -> {
                    if (item != null && !item.getType().isAir()) {
                        recordSurvivingBag(item, survivingBagIds);
                        stripNestedContainers(item, 0, vanishedBagIds, survivingBagIds);
                    }
                });
    }

    static boolean stripNestedContainers(ItemStack stack, int depth) {
        return stripNestedContainers(stack, depth, new HashSet<>(), new HashSet<>());
    }

    static boolean stripNestedContainers(
            ItemStack stack,
            int depth,
            Set<UUID> vanishedBagIds,
            Set<UUID> survivingBagIds) {
        if (stack == null || stack.getType().isAir() || depth > MAX_CONTAINER_DEPTH) {
            return false;
        }
        boolean changed = false;
        ItemContainerContents containerData = safeContainerContents(stack);
        if (containerData != null) {
            List<ItemStack> updated = new ArrayList<>(containerData.contents().size());
            boolean dataChanged = false;
            for (ItemStack child : containerData.contents()) {
                if (shouldVanish(child)) {
                    collectBagIdsFromStack(child, 0, vanishedBagIds);
                    updated.add(ItemStack.empty());
                    dataChanged = true;
                } else {
                    if (child != null && !child.getType().isAir()) {
                        recordSurvivingBag(child, survivingBagIds);
                        dataChanged |=
                                stripNestedContainers(
                                        child, depth + 1, vanishedBagIds, survivingBagIds);
                    }
                    updated.add(child == null ? ItemStack.empty() : child);
                }
            }
            if (dataChanged) {
                stack.setData(
                        DataComponentTypes.CONTAINER,
                        ItemContainerContents.containerContents(updated));
                changed = true;
            }
        }
        if (stack.hasItemMeta()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof BlockStateMeta bsm
                    && bsm.hasBlockState()
                    && bsm.getBlockState() instanceof Container c) {
                Inventory cInv = c.getInventory();
                ItemStack[] cContents = cInv.getContents();
                boolean cChanged = false;
                for (int i = 0; i < cContents.length; i++) {
                    ItemStack child = cContents[i];
                    if (shouldVanish(child)) {
                        collectBagIdsFromStack(child, 0, vanishedBagIds);
                        cContents[i] = null;
                        cChanged = true;
                    } else if (child != null && !child.getType().isAir()) {
                        recordSurvivingBag(child, survivingBagIds);
                        cChanged |=
                                stripNestedContainers(
                                        child, depth + 1, vanishedBagIds, survivingBagIds);
                    }
                }
                if (cChanged) {
                    cInv.setContents(cContents);
                    bsm.setBlockState((BlockState) c);
                    stack.setItemMeta(bsm);
                    changed = true;
                }
            }
            if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
                List<ItemStack> kept = new ArrayList<>();
                boolean bChanged = false;
                for (ItemStack child : bundle.getItems()) {
                    if (shouldVanish(child)) {
                        collectBagIdsFromStack(child, 0, vanishedBagIds);
                        bChanged = true;
                    } else {
                        if (child != null && !child.getType().isAir()) {
                            recordSurvivingBag(child, survivingBagIds);
                            bChanged |=
                                    stripNestedContainers(
                                            child, depth + 1, vanishedBagIds, survivingBagIds);
                        }
                        kept.add(child);
                    }
                }
                if (bChanged) {
                    bundle.setItems(kept);
                    stack.setItemMeta(bundle);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private static ItemContainerContents safeContainerContents(ItemStack stack) {
        try {
            return stack.getData(DataComponentTypes.CONTAINER);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
