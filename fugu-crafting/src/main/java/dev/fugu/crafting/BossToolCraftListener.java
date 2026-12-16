package dev.fugu.crafting;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bukkit.block.Crafter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 王殺しの道具の作業台クラフト判定（B-251）。
 *
 * <p>受け皿レシピ（{@link BossToolRecipes}）の結果表示・確定時に PDC 精錬残滓を
 * 厳密検証する。ゲート OFF 時は結果を出さず、既存レシピには触れない。
 * シフトクリックは取り消して次tickに手動で回数分だけ作成する（素の鉄インゴットへの
 * すり抜けを防ぐ）。付加効果は付かない（道具のベース素材は装備対象外）。
 * 自動作業台（{@link CrafterCraftEvent}）も同じ検証を通し、OFF・不一致は取り消し、
 * 一致のみ正しい道具へ差し替える。</p>
 */
final class BossToolCraftListener implements Listener {
    private final JavaPlugin plugin;
    private final BossToolConfig config;

    BossToolCraftListener(JavaPlugin plugin, BossToolConfig config) {
        this.plugin = plugin;
        this.config = config == null ? BossToolConfig.DISABLED : config;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (!(event.getInventory() instanceof CraftingInventory crafting)) {
            return;
        }
        boolean shim = isBossRecipe(event.getRecipe());
        boolean toolResult = BossToolItems.toolDefinitionOf(crafting.getResult()).isPresent();
        Optional<BossToolCatalog.Definition> matched =
                config.enabled()
                        ? BossToolCatalog.matchesMatrix(slotsOf(crafting))
                        : Optional.empty();
        if (!shim && !toolResult) {
            matched.ifPresent(
                    definition -> crafting.setResult(BossToolItems.createTool(definition)));
            return;
        }
        if (!config.enabled() || matched.isEmpty()) {
            crafting.setResult(null);
            return;
        }
        crafting.setResult(BossToolItems.createTool(matched.get()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCraft(CraftItemEvent event) {
        if (event.isCancelled()) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getInventory() instanceof CraftingInventory crafting)) {
            return;
        }
        boolean shim = isBossRecipe(event.getRecipe());
        boolean toolResult = BossToolItems.toolDefinitionOf(event.getCurrentItem()).isPresent();
        if (!shim && !toolResult) {
            return;
        }
        Optional<BossToolCatalog.Definition> matched =
                config.enabled()
                        ? BossToolCatalog.matchesMatrix(slotsOf(crafting))
                        : Optional.empty();
        if (!config.enabled() || matched.isEmpty()) {
            event.setCancelled(true);
            event.setCurrentItem(null);
            return;
        }
        if (event.isShiftClick()) {
            event.setCancelled(true);
            List<ItemStack> matrixSnapshot = snapshot(crafting.getMatrix());
            plugin.getServer()
                    .getScheduler()
                    .runTask(
                            plugin,
                            () -> finishShift(player, matrixSnapshot, matched.get()));
            return;
        }
        event.setCurrentItem(BossToolItems.createTool(matched.get()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (event.isCancelled()) {
            return;
        }
        boolean bossRecipe =
                event.getRecipe() != null
                        && BossToolRecipes.isBossRecipeKey(event.getRecipe().getKey());
        boolean toolResult = BossToolItems.toolDefinitionOf(event.getResult()).isPresent();
        List<BossToolCatalog.MatrixSlot> gridSlots = List.of();
        if (!(event.getBlock().getState() instanceof Crafter crafter)) {
            if (!bossRecipe && !toolResult) {
                return;
            }
        } else {
            gridSlots = crafterGridSlots(slotsOfStacks(crafter.getInventory().getContents()));
        }
        CrafterDecision decision =
                decideCrafter(config.enabled(), bossRecipe, toolResult, gridSlots);
        switch (decision.action()) {
            case PASS_THROUGH -> {
                // 既存レシピ・無関係な自動作業台には触れない。
            }
            case CANCEL -> event.setCancelled(true);
            case REPLACE_RESULT ->
                    event.setResult(BossToolItems.createTool(decision.matched().orElseThrow()));
        }
    }

    enum CrafterAction {
        PASS_THROUGH,
        CANCEL,
        REPLACE_RESULT
    }

    record CrafterDecision(CrafterAction action, Optional<BossToolCatalog.Definition> matched) {}

    /**
     * 自動作業台の判定（純関数）。道具レシピでも結果道具でもなければ素通し、
     * OFF・不一致は取り消し、一致のみ差し替え対象を返す。
     */
    static CrafterDecision decideCrafter(
            boolean enabled,
            boolean bossRecipe,
            boolean resultIsTool,
            List<BossToolCatalog.MatrixSlot> gridSlots) {
        if (!bossRecipe && !resultIsTool) {
            return new CrafterDecision(CrafterAction.PASS_THROUGH, Optional.empty());
        }
        if (!enabled) {
            return new CrafterDecision(CrafterAction.CANCEL, Optional.empty());
        }
        Optional<BossToolCatalog.Definition> matched = BossToolCatalog.matchesMatrix(gridSlots);
        if (matched.isEmpty()) {
            return new CrafterDecision(CrafterAction.CANCEL, Optional.empty());
        }
        return new CrafterDecision(CrafterAction.REPLACE_RESULT, matched);
    }

    /** 自動作業台の内容（9枠＋結果枠）からグリッド枠だけを取り出す。 */
    static List<BossToolCatalog.MatrixSlot> crafterGridSlots(List<BossToolCatalog.MatrixSlot> contents) {
        if (contents == null) {
            return List.of();
        }
        if (contents.size() > 9) {
            return List.copyOf(contents.subList(0, 9));
        }
        return contents;
    }

    private void finishShift(
            Player player, List<ItemStack> matrixSnapshot, BossToolCatalog.Definition definition) {
        if (!player.isOnline()) {
            return;
        }
        if (!(player.getOpenInventory().getTopInventory() instanceof CraftingInventory crafting)) {
            return;
        }
        if (!sameMatrix(crafting.getMatrix(), matrixSnapshot)) {
            return;
        }
        int crafted = 0;
        while (true) {
            Optional<BossToolCatalog.Definition> matched =
                    BossToolCatalog.matchesMatrix(slotsOf(crafting));
            if (matched.isEmpty() || !matched.get().equals(definition)) {
                break;
            }
            ItemStack tool = BossToolItems.createTool(definition);
            if (!player.getInventory().addItem(tool).isEmpty()) {
                break;
            }
            consumeOneEach(crafting);
            crafted++;
            if (crafted >= 64) {
                break;
            }
        }
        if (crafted > 0) {
            crafting.setResult(null);
            player.updateInventory();
        }
    }

    private static boolean isBossRecipe(org.bukkit.inventory.Recipe recipe) {
        return recipe instanceof org.bukkit.inventory.CraftingRecipe craftingRecipe
                && BossToolRecipes.isBossRecipeKey(craftingRecipe.getKey());
    }

    static List<BossToolCatalog.MatrixSlot> slotsOf(CraftingInventory crafting) {
        if (crafting == null) {
            return List.of();
        }
        return slotsOfStacks(crafting.getMatrix());
    }

    static List<BossToolCatalog.MatrixSlot> slotsOfStacks(ItemStack[] stacks) {
        ArrayList<BossToolCatalog.MatrixSlot> slots = new ArrayList<>();
        if (stacks == null) {
            return slots;
        }
        for (ItemStack stack : stacks) {
            slots.add(BossToolItems.slotOf(stack));
        }
        return slots;
    }

    private static List<ItemStack> snapshot(ItemStack[] matrix) {
        ArrayList<ItemStack> copy = new ArrayList<>();
        if (matrix == null) {
            return copy;
        }
        for (ItemStack stack : matrix) {
            copy.add(stack == null ? null : stack.clone());
        }
        return copy;
    }

    private static boolean sameMatrix(ItemStack[] current, List<ItemStack> snapshot) {
        if (current == null || snapshot == null || current.length != snapshot.size()) {
            return false;
        }
        for (int i = 0; i < current.length; i++) {
            ItemStack now = current[i];
            ItemStack before = snapshot.get(i);
            boolean nowEmpty = now == null || now.getType().isAir();
            boolean beforeEmpty = before == null || before.getType().isAir();
            if (nowEmpty || beforeEmpty) {
                if (nowEmpty != beforeEmpty) {
                    return false;
                }
                continue;
            }
            if (now.getAmount() != before.getAmount() || !now.isSimilar(before)) {
                return false;
            }
        }
        return true;
    }

    private static void consumeOneEach(CraftingInventory crafting) {
        ItemStack[] matrix = crafting.getMatrix();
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
        crafting.setMatrix(matrix);
    }
}
