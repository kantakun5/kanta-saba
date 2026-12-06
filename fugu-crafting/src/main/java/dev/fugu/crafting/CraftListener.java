package dev.fugu.crafting;

import dev.fugu.contracts.enchant.EnchantBridgeContract;
import dev.fugu.crafting.CraftSnapshotGuard.SlotSnap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Statistic;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Shift-click is cancelled and finished on the next tick. If the grid is still intact, each result
 * is rolled and given on its own. If vanilla already inserted clones, each new unstamped stack is
 * rolled instead. A normal click stamps the single result in the event.
 */
final class CraftListener implements Listener {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final NamespacedKey STAT_LORE_SIG_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.BRIDGE_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.STAT_LORE_SIG_KEY);
    private static final NamespacedKey GACHA_PRIZE_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.GACHA_PRIZE_KEY);
    private static final NamespacedKey LEGACY_TRUE_LEVEL_KEY =
            NamespacedKey.fromString(
                    EnchantBridgeContract.PDC_NAMESPACE
                            + ":"
                            + EnchantBridgeContract.LEGACY_TRUE_LEVEL_KEY);

    private final JavaPlugin plugin;
    private final CraftTables tables;
    private final AffixItems items;
    private final PlayerCraftProgress progress;
    private final WorkbenchLevelDisplay workbenchDisplay;
    private final WorkbenchCompanionSync workbenchSync;
    private final AffixRoller roller = new AffixRoller();

    CraftListener(JavaPlugin plugin, CraftTables tables, AffixItems items, PlayerCraftProgress progress) {
        this(plugin, tables, items, progress, null, null);
    }

    CraftListener(
            JavaPlugin plugin,
            CraftTables tables,
            AffixItems items,
            PlayerCraftProgress progress,
            WorkbenchLevelDisplay workbenchDisplay) {
        this(plugin, tables, items, progress, workbenchDisplay, null);
    }

    CraftListener(
            JavaPlugin plugin,
            CraftTables tables,
            AffixItems items,
            PlayerCraftProgress progress,
            WorkbenchLevelDisplay workbenchDisplay,
            WorkbenchCompanionSync workbenchSync) {
        this.plugin = plugin;
        this.tables = tables;
        this.items = items;
        this.progress = progress;
        this.workbenchDisplay = workbenchDisplay;
        this.workbenchSync = workbenchSync;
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
        ItemStack updated = applyPreserved(result, decision.preservedAffix(), decision.preservedRerolls());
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
            ItemStack updated = applyPreserved(base, decision.preservedAffix(), decision.preservedRerolls());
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
            inputs.add(new CraftRules.MatrixInput(stack.getType().name(), items.read(stack), items.readRerolls(stack)));
        }
        return inputs;
    }

    private ItemStack applyPreserved(ItemStack result, AffixRecord kept, int keptRerolls) {
        if (result == null || result.getType().isAir()) {
            return null;
        }
        if (kept == null) {
            if (!items.has(result) && items.readRerolls(result) == 0) {
                return null;
            }
            ItemStack stripped = result.clone();
            items.strip(stripped);
            return stripped;
        }
        if (items.matches(result, kept) && items.readRerolls(result) == keptRerolls) {
            return null;
        }
        ItemStack out = result.clone();
        items.apply(out, kept, keptRerolls);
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
        if (isProtectedFromNewStamp(shown)) {
            return;
        }
        int amount = shown.getAmount();
        int count = progress.count(player);
        ItemStack stamped = shown.clone();
        stamped.setAmount(amount);
        AffixRecord rolled = roll(player, gear, count);
        items.apply(stamped, rolled);
        event.setCurrentItem(stamped);
        CraftFeedback.playCraft(player, rolled.rarity(), tables.feedbackEnabled());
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
        if (isProtectedFromNewStamp(template)) {
            return;
        }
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
        Rarity[] best = new Rarity[1];
        for (int action = 0; action < actions; action++) {
            int placed = tryGive(player, type, gear, yield, count, template, best);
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
            CraftFeedback.playCraft(player, best[0], tables.feedbackEnabled());
            player.updateInventory();
        }
    }

    private int tryGive(
            Player player,
            Material type,
            GearKind gear,
            int yield,
            int count,
            ItemStack template,
            Rarity[] best) {
        if (!CraftSnapshotGuard.isUsableTemplate(template, s -> s.getType() == type, ItemStack::getAmount)
                || isProtectedFromNewStamp(template)) {
            return 0;
        }
        ArrayList<ItemStack> placed = new ArrayList<>();
        int running = count;
        Rarity yieldBest = null;
        for (int n = 0; n < yield; n++) {
            ItemStack one = template.clone();
            one.setAmount(1);
            AffixRecord rolled = roll(player, gear, running);
            items.apply(one, rolled);
            if (!player.getInventory().addItem(one).isEmpty()) {
                for (ItemStack stack : placed) {
                    player.getInventory().removeItem(stack);
                }
                return 0;
            }
            yieldBest = CraftFeedback.highest(yieldBest, rolled.rarity());
            placed.add(one);
            running++;
        }
        best[0] = CraftFeedback.highest(best[0], yieldBest);
        return yield;
    }

    private void stampInserted(Player player, List<SlotSnap<ItemStack>> before, Material type, GearKind gear) {
        ItemStack[] storage = player.getInventory().getStorageContents();
        int count = progress.count(player);
        int stamped = 0;
        Rarity best = null;
        int limit = Math.min(storage.length, before.size());
        for (int i = 0; i < limit; i++) {
            ItemStack after = storage[i];
            if (!needsStamp(before.get(i), after, type)) {
                continue;
            }
            int amount = Math.max(1, after.getAmount());
            AffixRecord rolled = roll(player, gear, count);
            items.apply(after, rolled);
            player.getInventory().setItem(i, after);
            best = CraftFeedback.highest(best, rolled.rarity());
            count += amount;
            stamped += amount;
        }
        if (stamped > 0) {
            commit(player, count, type, 0);
            CraftFeedback.playCraft(player, best, tables.feedbackEnabled());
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
        if (workbenchDisplay != null) {
            workbenchDisplay.refreshIfOpen(player, count);
        }
        if (workbenchSync != null) {
            workbenchSync.sendSnapshot(player, count);
        }
        if (statisticAmount > 0) {
            player.incrementStatistic(Statistic.CRAFT_ITEM, type, statisticAmount);
        }
    }

    private boolean needsStamp(SlotSnap<ItemStack> before, ItemStack after, Material type) {
        if (after == null || after.getType() != type || after.getAmount() <= 0 || items.has(after)) {
            return false;
        }
        boolean protectedItem = isProtectedFromNewStamp(after);
        boolean beforeMatches =
                before != null
                        && before.sample() != null
                        && before.sample().getType() == type
                        && after.getAmount() <= before.amount();
        boolean sameIgnoringBridge =
                beforeMatches && sameIgnoringBridgeStatRefresh(after, before.sample());
        return CraftSnapshotGuard.shouldStampSlot(false, protectedItem, beforeMatches, sameIgnoringBridge);
    }

    static boolean isProtectedFromNewStamp(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        boolean hasGachaPrize = hasGachaPrize(pdc);
        Map<String, Integer> perEnchantTrue = new LinkedHashMap<>();
        Integer legacyLevel = null;
        if (pdc != null) {
            if (LEGACY_TRUE_LEVEL_KEY != null
                    && pdc.has(LEGACY_TRUE_LEVEL_KEY, PersistentDataType.INTEGER)) {
                legacyLevel = pdc.get(LEGACY_TRUE_LEVEL_KEY, PersistentDataType.INTEGER);
            }
            for (NamespacedKey key : pdc.getKeys()) {
                if (key == null || !EnchantBridgeContract.PDC_NAMESPACE.equals(key.getNamespace())) {
                    continue;
                }
                String enchantKey = EnchantBridgeContract.extractEnchantKeyFromTruePdc(key.getKey());
                if (enchantKey != null && pdc.has(key, PersistentDataType.INTEGER)) {
                    Integer level = pdc.get(key, PersistentDataType.INTEGER);
                    if (level != null) {
                        perEnchantTrue.merge(enchantKey, level, Math::max);
                    }
                }
            }
        }
        Map<String, Integer> enchants = new LinkedHashMap<>();
        collectEnchants(enchants, meta.getEnchants());
        if (meta instanceof EnchantmentStorageMeta storage) {
            collectEnchants(enchants, storage.getStoredEnchants());
        }
        return CraftSnapshotGuard.isProtectedFromNewStampParts(
                hasGachaPrize, perEnchantTrue, legacyLevel, enchants);
    }

    private static boolean hasGachaPrize(PersistentDataContainer pdc) {
        if (pdc == null || GACHA_PRIZE_KEY == null) {
            return false;
        }
        if (pdc.has(GACHA_PRIZE_KEY, PersistentDataType.BYTE)) {
            Byte val = pdc.get(GACHA_PRIZE_KEY, PersistentDataType.BYTE);
            return val == null || val != 0;
        }
        return pdc.has(GACHA_PRIZE_KEY) || pdc.getKeys().contains(GACHA_PRIZE_KEY);
    }

    private static void collectEnchants(Map<String, Integer> out, Map<Enchantment, Integer> src) {
        if (src == null || src.isEmpty()) {
            return;
        }
        for (Map.Entry<Enchantment, Integer> e : src.entrySet()) {
            if (e.getKey() != null && e.getKey().getKey() != null && e.getValue() != null) {
                out.merge(e.getKey().getKey().toString(), e.getValue(), Math::max);
            }
        }
    }

    static boolean sameIgnoringBridgeStatRefresh(ItemStack after, ItemStack before) {
        if (after == null || before == null) {
            return false;
        }
        if (after.isSimilar(before)) {
            return true;
        }
        ItemStack normAfter = normalizeForBridgeStatCompare(after);
        ItemStack normBefore = normalizeForBridgeStatCompare(before);
        return normAfter != null && normBefore != null && normAfter.isSimilar(normBefore);
    }

    static ItemStack normalizeForBridgeStatCompare(ItemStack stack) {
        if (stack == null) {
            return null;
        }
        ItemStack copy = stack.clone();
        ItemMeta meta = copy.hasItemMeta() ? copy.getItemMeta() : null;
        if (meta != null) {
            if (STAT_LORE_SIG_KEY != null) {
                meta.getPersistentDataContainer().remove(STAT_LORE_SIG_KEY);
            }
            if (meta.hasLore()) {
                List<Component> stripped = stripBridgeStatLore(meta.lore());
                meta.lore(stripped.isEmpty() ? null : stripped);
            }
            meta.removeItemFlags(ItemFlag.HIDE_ENCHANTS, ItemFlag.HIDE_STORED_ENCHANTS);
            copy.setItemMeta(meta);
        }
        return copy;
    }

    static List<Component> stripBridgeStatLore(List<Component> lore) {
        if (lore == null || lore.isEmpty()) {
            return List.of();
        }
        boolean hasBridgeInsertion = false;
        for (Component line : lore) {
            if (line != null && EnchantBridgeContract.isBridgeLoreInsertion(line.insertion())) {
                hasBridgeInsertion = true;
                break;
            }
        }
        if (hasBridgeInsertion) {
            List<Component> kept = new ArrayList<>(lore.size());
            for (Component line : lore) {
                if (line == null || !EnchantBridgeContract.isBridgeLoreInsertion(line.insertion())) {
                    kept.add(line);
                }
            }
            return kept;
        }
        boolean inLegacyBridge = false;
        List<Component> kept = new ArrayList<>(lore.size());
        for (Component line : lore) {
            if (line == null) {
                if (!inLegacyBridge) {
                    kept.add(null);
                }
                continue;
            }
            String insertion = line.insertion();
            if (EnchantBridgeContract.isAffixLoreInsertion(insertion)
                    || EnchantBridgeContract.isBagLoreInsertion(insertion)) {
                inLegacyBridge = false;
                kept.add(line);
                continue;
            }
            String plain = PLAIN.serialize(line);
            if (!inLegacyBridge) {
                if (EnchantBridgeContract.isLegacyBridgeHeader(plain)) {
                    inLegacyBridge = true;
                    continue;
                }
                kept.add(line);
                continue;
            }
            if (EnchantBridgeContract.isLegacyBridgeFooter(plain)) {
                inLegacyBridge = false;
            }
        }
        return kept;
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
