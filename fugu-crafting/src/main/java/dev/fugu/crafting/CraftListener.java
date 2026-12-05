package dev.fugu.crafting;

import dev.fugu.crafting.CraftSnapshotGuard.SlotSnap;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shift-click is cancelled and finished on the next tick. If the grid is still intact, each result
 * is rolled and given on its own. If vanilla already inserted clones, each new unstamped stack is
 * rolled instead. A normal click stamps the single result in the event.
 */
final class CraftListener implements Listener {
    private final JavaPlugin plugin;
    private final CraftTables tables;
    private final AffixItems items;
    private final PlayerCraftProgress progress;
    private final AffixRoller roller = new AffixRoller();

    CraftListener(JavaPlugin plugin, CraftTables tables, AffixItems items, PlayerCraftProgress progress) {
        this.plugin = plugin;
        this.tables = tables;
        this.items = items;
        this.progress = progress;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (!CraftSource.grantsAffix(event.getInventory().getType().name())) {
            return;
        }
        CraftingInventory crafting = event.getInventory();
        ItemStack result = crafting.getResult();
        if (result == null || result.getType().isAir()) {
            return;
        }
        CraftRules.SpecialDecision decision =
                CraftRules.classifyRecipe(result.getType().name(), readMatrix(crafting.getMatrix()));
        if (decision.kind() == CraftRules.SpecialRecipe.NONE) {
            return;
        }
        ItemStack updated = applyPreserved(result, decision.preservedAffix());
        if (updated != null) {
            crafting.setResult(updated);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        if (event.isCancelled()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!CraftSource.grantsAffix(event.getInventory().getType().name())) {
            return;
        }
        if (!(event.getInventory() instanceof CraftingInventory crafting)) {
            return;
        }
        if (event.getRecipe() == null || event.getRecipe().getResult() == null) {
            return;
        }
        ItemStack shown = event.getCurrentItem();
        Material type =
                shown != null && !shown.getType().isAir()
                        ? shown.getType()
                        : event.getRecipe().getResult().getType();
        GearKind gear = GearKind.fromMaterialName(type.name());
        if (!gear.craftTarget()) {
            return;
        }
        CraftRules.SpecialDecision decision =
                CraftRules.classifyRecipe(type.name(), readMatrix(crafting.getMatrix()));
        if (decision.kind() != CraftRules.SpecialRecipe.NONE) {
            ItemStack base =
                    shown != null && !shown.getType().isAir()
                            ? shown
                            : event.getRecipe().getResult();
            ItemStack updated = applyPreserved(base, decision.preservedAffix());
            if (updated != null) {
                event.setCurrentItem(updated);
            }
            return;
        }
        int resultAmount =
                shown != null && shown.getType() == type && shown.getAmount() > 0
                        ? shown.getAmount()
                        : Math.max(1, event.getRecipe().getResult().getAmount());
        int possible = ShiftCraft.craftsPossible(ingredientAmounts(crafting.getMatrix()));
        int craftedCount =
                CraftRules.craftedCount(
                        event.isCancelled(),
                        event.getClick().name(),
                        event.getAction().name(),
                        type.name(),
                        resultAmount,
                        type.getMaxStackSize(),
                        slotState(player.getItemOnCursor()),
                        targetSlotState(player, event),
                        emptyStorage(player),
                        possible);
        if (craftedCount <= 0) {
            if (event.isShiftClick()) {
                event.setCancelled(true);
            }
            return;
        }
        boolean shift = event.isShiftClick();
        if (shift) {
            shift(event, player, crafting, type, gear, shown);
            return;
        }
        single(event, player, type, gear, shown);
    }

    private List<CraftRules.MatrixInput> readMatrix(ItemStack[] matrix) {
        ArrayList<CraftRules.MatrixInput> inputs = new ArrayList<>();
        if (matrix == null) {
            return inputs;
        }
        for (ItemStack stack : matrix) {
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                continue;
            }
            inputs.add(new CraftRules.MatrixInput(stack.getType().name(), items.read(stack)));
        }
        return inputs;
    }

    private ItemStack applyPreserved(ItemStack result, AffixRecord kept) {
        if (result == null || result.getType().isAir()) {
            return null;
        }
        if (kept == null) {
            if (!items.has(result)) {
                return null;
            }
            ItemStack stripped = result.clone();
            items.strip(stripped);
            return stripped;
        }
        if (items.matches(result, kept)) {
            return null;
        }
        ItemStack out = result.clone();
        items.apply(out, kept);
        return out;
    }

    private static CraftRules.SlotState targetSlotState(Player player, CraftItemEvent event) {
        if (event.getClick() == ClickType.NUMBER_KEY) {
            int hotbar = event.getHotbarButton();
            if (hotbar >= 0 && hotbar < 9) {
                return slotState(player.getInventory().getItem(hotbar));
            }
            return new CraftRules.SlotState("BARRIER", 1);
        }
        if (event.getClick() == ClickType.SWAP_OFFHAND) {
            return slotState(player.getInventory().getItemInOffHand());
        }
        return null;
    }

    private static CraftRules.SlotState slotState(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return new CraftRules.SlotState("", 0);
        }
        return new CraftRules.SlotState(stack.getType().name(), stack.getAmount());
    }

    private void single(CraftItemEvent event, Player player, Material type, GearKind gear, ItemStack shown) {
        if (!CraftSnapshotGuard.isUsableTemplate(shown, s -> s.getType() == type, ItemStack::getAmount)) {
            event.setCancelled(true);
            return;
        }
        int amount = shown.getAmount();
        int count = progress.count(player);
        ItemStack stamped = shown.clone();
        stamped.setAmount(amount);
        items.apply(stamped, roll(player, gear, count));
        event.setCurrentItem(stamped);
        commit(player, count + amount, type, 0);
        List<SlotSnap<ItemStack>> storage = snap(player.getInventory().getStorageContents());
        SlotSnap<ItemStack> cursor = snapOne(player.getItemOnCursor());
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!player.isOnline()) {
                                return;
                            }
                            restoreUnstamped(player, storage, cursor, type, gear, count);
                        });
    }

    private void shift(
            CraftItemEvent event,
            Player player,
            CraftingInventory crafting,
            Material type,
            GearKind gear,
            ItemStack template) {
        event.setCancelled(true);
        if (!CraftSnapshotGuard.isUsableTemplate(template, s -> s.getType() == type, ItemStack::getAmount)) {
            return;
        }
        List<SlotSnap<ItemStack>> matrix = snap(crafting.getMatrix());
        List<SlotSnap<ItemStack>> storage = snap(player.getInventory().getStorageContents());
        int yield = Math.max(1, event.getRecipe().getResult().getAmount());
        ItemStack copy = template.clone();
        plugin.getServer()
                .getScheduler()
                .runTask(
                        plugin,
                        () -> finishShift(player, matrix, storage, type, gear, yield, copy));
    }

    private void finishShift(
            Player player,
            List<SlotSnap<ItemStack>> matrix,
            List<SlotSnap<ItemStack>> storage,
            Material type,
            GearKind gear,
            int yield,
            ItemStack template) {
        if (!player.isOnline()) {
            return;
        }
        if (player.getOpenInventory().getTopInventory() instanceof CraftingInventory open
                && same(open.getMatrix(), matrix)) {
            giveEach(player, open, type, gear, yield, template);
            return;
        }
        stampInserted(player, storage, type, gear);
    }

    private void giveEach(
            Player player,
            CraftingInventory crafting,
            Material type,
            GearKind gear,
            int yield,
            ItemStack template) {
        int possible = ShiftCraft.craftsPossible(ingredientAmounts(crafting.getMatrix()));
        int actions = ShiftCraft.actionsThatFit(possible, yield, emptyStorage(player));
        int count = progress.count(player);
        int given = 0;
        for (int action = 0; action < actions; action++) {
            int placed = tryGive(player, type, gear, yield, count, template);
            if (placed <= 0) {
                break;
            }
            count += placed;
            given += placed;
            consumeOne(crafting);
        }
        if (given > 0) {
            crafting.setResult(null);
            commit(player, count, type, given);
            player.updateInventory();
        }
    }

    private int tryGive(
            Player player,
            Material type,
            GearKind gear,
            int yield,
            int count,
            ItemStack template) {
        if (!CraftSnapshotGuard.isUsableTemplate(template, s -> s.getType() == type, ItemStack::getAmount)) {
            return 0;
        }
        ArrayList<ItemStack> placed = new ArrayList<>();
        int running = count;
        for (int n = 0; n < yield; n++) {
            ItemStack one = template.clone();
            one.setAmount(1);
            items.apply(one, roll(player, gear, running));
            if (!player.getInventory().addItem(one).isEmpty()) {
                for (ItemStack stack : placed) {
                    player.getInventory().removeItem(stack);
                }
                return 0;
            }
            placed.add(one);
            running++;
        }
        return yield;
    }

    private void stampInserted(Player player, List<SlotSnap<ItemStack>> before, Material type, GearKind gear) {
        ItemStack[] storage = player.getInventory().getStorageContents();
        int count = progress.count(player);
        int stamped = 0;
        int limit = Math.min(storage.length, before.size());
        for (int i = 0; i < limit; i++) {
            ItemStack after = storage[i];
            if (!needsStamp(before.get(i), after, type)) {
                continue;
            }
            int amount = Math.max(1, after.getAmount());
            items.apply(after, roll(player, gear, count));
            player.getInventory().setItem(i, after);
            count += amount;
            stamped += amount;
        }
        if (stamped > 0) {
            commit(player, count, type, 0);
        }
    }

    private void restoreUnstamped(
            Player player, List<SlotSnap<ItemStack>> storageBefore, SlotSnap<ItemStack> cursorBefore, Material type, GearKind gear, int countBefore) {
        ItemStack cursor = player.getItemOnCursor();
        if (needsStamp(cursorBefore, cursor, type)) {
            items.apply(cursor, roll(player, gear, countBefore));
            player.setItemOnCursor(cursor);
        }
        ItemStack[] storage = player.getInventory().getStorageContents();
        int running = countBefore;
        int limit = Math.min(storage.length, storageBefore.size());
        for (int i = 0; i < limit; i++) {
            ItemStack after = storage[i];
            if (!needsStamp(storageBefore.get(i), after, type)) {
                continue;
            }
            items.apply(after, roll(player, gear, running));
            player.getInventory().setItem(i, after);
            running += Math.max(1, after.getAmount());
        }
    }

    private AffixRecord roll(Player player, GearKind gear, int count) {
        AffixRecord record =
                roller.roll(
                        gear,
                        CraftLevel.level(count, tables.thresholds()),
                        RollSource.of(ThreadLocalRandom.current()),
                        tables);
        CraftLife.note(player, record.rarity());
        return record;
    }

    private void commit(Player player, int count, Material type, int statisticAmount) {
        int told = progress.told(player);
        int level = CraftLevel.level(count, tables.thresholds());
        for (int reached : CraftLevel.levelsToAnnounce(told, level)) {
            String line = CraftTexts.levelUp(reached);
            if (line != null) {
                player.sendMessage(line);
            }
        }
        progress.save(player, count, Math.max(told, level));
        if (statisticAmount > 0) {
            player.incrementStatistic(Statistic.CRAFT_ITEM, type, statisticAmount);
        }
    }

    private boolean needsStamp(SlotSnap<ItemStack> before, ItemStack after, Material type) {
        if (after == null || after.getType() != type || after.getAmount() <= 0 || items.has(after)) {
            return false;
        }
        if (before != null
                && before.sample() != null
                && before.sample().getType() == type
                && after.getAmount() <= before.amount()
                && after.isSimilar(before.sample())) {
            return false;
        }
        return true;
    }

    private static void consumeOne(CraftingInventory inventory) {
        ItemStack[] matrix = inventory.getMatrix();
        for (int i = 0; i < matrix.length; i++) {
            ItemStack stack = matrix[i];
            if (stack == null || stack.getType().isAir()) {
                continue;
            }
            if (stack.getAmount() <= 1) {
                matrix[i] = null;
            } else {
                stack.setAmount(stack.getAmount() - 1);
            }
        }
        inventory.setMatrix(matrix);
    }

    private static int[] ingredientAmounts(ItemStack[] matrix) {
        int occupied = 0;
        if (matrix != null) {
            for (ItemStack stack : matrix) {
                if (stack != null && !stack.getType().isAir() && stack.getAmount() > 0) {
                    occupied++;
                }
            }
        }
        int[] amounts = new int[occupied];
        int index = 0;
        if (matrix == null) {
            return amounts;
        }
        for (ItemStack stack : matrix) {
            if (stack != null && !stack.getType().isAir() && stack.getAmount() > 0) {
                amounts[index++] = stack.getAmount();
            }
        }
        return amounts;
    }

    private static int emptyStorage(Player player) {
        int empty = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                empty++;
            }
        }
        return empty;
    }

    private static List<SlotSnap<ItemStack>> snap(ItemStack[] stacks) {
        ArrayList<SlotSnap<ItemStack>> out = new ArrayList<>();
        if (stacks == null) {
            return out;
        }
        for (ItemStack stack : stacks) {
            out.add(snapOne(stack));
        }
        return out;
    }

    private static SlotSnap<ItemStack> snapOne(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return new SlotSnap<>(null, 0);
        }
        return new SlotSnap<>(stack.clone(), stack.getAmount());
    }

    private static boolean same(ItemStack[] matrix, List<SlotSnap<ItemStack>> snapshot) {
        return CraftSnapshotGuard.matchesMatrix(
                matrix,
                snapshot,
                stack -> stack == null || stack.getType().isAir(),
                ItemStack::getAmount,
                ItemStack::isSimilar);
    }
}
