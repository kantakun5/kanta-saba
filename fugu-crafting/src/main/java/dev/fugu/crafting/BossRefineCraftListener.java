package dev.fugu.crafting;

import dev.fugu.api.skill.BossProcessingRewards;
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
 * 精錬（生残滓 + 石炭 → 精錬残滓）の作業台クラフト判定（B-268 §2）。
 *
 * <p>受け皿レシピ（{@link BossRefineRecipes}）の結果表示・確定時に生残滓の PDC
 * （{@code fugu_bosslife:residue_id} がそのレシピの正規残滓 ID と一致し {@code refined_id} が無い、
 * Material も一致）を厳密検証する。通常素材だけの組み合わせは結果を null / 取消し、既存の通常レシピ・
 * 無関係アイテムには一切触れない。シフトクリックは取り消して次tickに手動で最大 64 個まで作成し、
 * 確定時に採掘師 XP（8 XP/個・コイン 0）を非同期で記録する。自動作業台（Crafter）も同じ検証を通す
 * （プレイヤーがいないため XP は付与しない）。精錬は config ゲートなしで常時有効。</p>
 */
final class BossRefineCraftListener implements Listener {
    private final JavaPlugin plugin;

    BossRefineCraftListener(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        if (!(event.getInventory() instanceof CraftingInventory crafting)) {
            return;
        }
        Optional<BossRefineCatalog.RefineDefinition> recipeDefinition =
                definitionForRecipe(event.getRecipe());
        boolean refinedResult =
                BossRefineItems.refinedDefinitionOf(crafting.getResult()).isPresent();
        Optional<BossRefineCatalog.RefineDefinition> matched =
                BossRefineCatalog.matchesMatrix(slotsOf(crafting));
        boolean refineIntent =
                recipeDefinition.isPresent() || refinedResult || matched.isPresent();
        if (!refineIntent) {
            return;
        }
        if (!recipeMatches(recipeDefinition, matched)) {
            crafting.setResult(null);
            return;
        }
        crafting.setResult(BossRefineItems.createRefined(matched.get()));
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
        Optional<BossRefineCatalog.RefineDefinition> recipeDefinition =
                definitionForRecipe(event.getRecipe());
        boolean refinedResult =
                BossRefineItems.refinedDefinitionOf(event.getCurrentItem()).isPresent();
        if (recipeDefinition.isEmpty() && !refinedResult) {
            return;
        }
        Optional<BossRefineCatalog.RefineDefinition> matched =
                BossRefineCatalog.matchesMatrix(slotsOf(crafting));
        if (!recipeMatches(recipeDefinition, matched)) {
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
        event.setCurrentItem(BossRefineItems.createRefined(matched.get()));
        BossProcessingAccess.record(
                plugin, BossProcessingRewards.ACTION_BOSS_REFINE, player, 1);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (event.isCancelled()) {
            return;
        }
        boolean refineRecipe =
                event.getRecipe() != null
                        && BossRefineRecipes.isRefineRecipeKey(event.getRecipe().getKey());
        Optional<BossRefineCatalog.RefineDefinition> recipeDefinition =
                event.getRecipe() == null
                        ? Optional.empty()
                        : BossRefineRecipes.definitionForRecipeKey(event.getRecipe().getKey());
        boolean refinedResult =
                BossRefineItems.refinedDefinitionOf(event.getResult()).isPresent();
        List<BossRefineCatalog.MatrixSlot> gridSlots = List.of();
        if (!(event.getBlock().getState() instanceof Crafter crafter)) {
            if (!refineRecipe && !refinedResult) {
                return;
            }
        } else {
            gridSlots = crafterGridSlots(slotsOfStacks(crafter.getInventory().getContents()));
        }
        CrafterDecision decision =
                decideCrafter(refineRecipe, refinedResult, recipeDefinition, gridSlots);
        switch (decision.action()) {
            case PASS_THROUGH -> {
                // 既存レシピ・無関係な自動作業台には触れない。
            }
            case CANCEL -> event.setCancelled(true);
            case REPLACE_RESULT -> event.setResult(
                    BossRefineItems.createRefined(decision.matched().orElseThrow()));
        }
    }

    enum CrafterAction {
        PASS_THROUGH,
        CANCEL,
        REPLACE_RESULT
    }

    record CrafterDecision(
            CrafterAction action, Optional<BossRefineCatalog.RefineDefinition> matched) {}

    /**
     * 自動作業台の判定（純関数）。精錬レシピでも結果精錬残滓でもなければ素通し、不一致・別ボスは
     * 取り消し、一致のみ差し替え対象を返す。レシピ定義とマッチ定義が食い違う場合も fail-closed で取り消す。
     */
    static CrafterDecision decideCrafter(
            boolean refineRecipe,
            boolean resultIsRefined,
            Optional<BossRefineCatalog.RefineDefinition> recipeDefinition,
            List<BossRefineCatalog.MatrixSlot> gridSlots) {
        if (!refineRecipe && !resultIsRefined) {
            return new CrafterDecision(CrafterAction.PASS_THROUGH, Optional.empty());
        }
        Optional<BossRefineCatalog.RefineDefinition> matched =
                BossRefineCatalog.matchesMatrix(gridSlots);
        if (!recipeMatches(recipeDefinition, matched)) {
            return new CrafterDecision(CrafterAction.CANCEL, Optional.empty());
        }
        return new CrafterDecision(CrafterAction.REPLACE_RESULT, matched);
    }

    /** レシピ定義（受け皿レシピのボス種別）とマッチ結果の整合。レシピ定義が無ければマッチ有無のみで判定。 */
    static boolean recipeMatches(
            Optional<BossRefineCatalog.RefineDefinition> recipeDefinition,
            Optional<BossRefineCatalog.RefineDefinition> matched) {
        if (matched.isEmpty()) {
            return false;
        }
        return recipeDefinition.isEmpty() || recipeDefinition.get().equals(matched.get());
    }

    /** 自動作業台の内容（9枠＋結果枠）からグリッド枠だけを取り出す。 */
    static List<BossRefineCatalog.MatrixSlot> crafterGridSlots(
            List<BossRefineCatalog.MatrixSlot> contents) {
        if (contents == null) {
            return List.of();
        }
        if (contents.size() > 9) {
            return List.copyOf(contents.subList(0, 9));
        }
        return contents;
    }

    private void finishShift(
            Player player,
            List<ItemStack> matrixSnapshot,
            BossRefineCatalog.RefineDefinition definition) {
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
            Optional<BossRefineCatalog.RefineDefinition> matched =
                    BossRefineCatalog.matchesMatrix(slotsOf(crafting));
            if (matched.isEmpty() || !matched.get().equals(definition)) {
                break;
            }
            ItemStack refined = BossRefineItems.createRefined(definition);
            if (!player.getInventory().addItem(refined).isEmpty()) {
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
            BossProcessingAccess.record(
                    plugin, BossProcessingRewards.ACTION_BOSS_REFINE, player, crafted);
        }
    }

    private static Optional<BossRefineCatalog.RefineDefinition> definitionForRecipe(
            org.bukkit.inventory.Recipe recipe) {
        if (recipe instanceof org.bukkit.inventory.CraftingRecipe craftingRecipe) {
            return BossRefineRecipes.definitionForRecipeKey(craftingRecipe.getKey());
        }
        return Optional.empty();
    }

    static List<BossRefineCatalog.MatrixSlot> slotsOf(CraftingInventory crafting) {
        if (crafting == null) {
            return List.of();
        }
        return slotsOfStacks(crafting.getMatrix());
    }

    static List<BossRefineCatalog.MatrixSlot> slotsOfStacks(ItemStack[] stacks) {
        ArrayList<BossRefineCatalog.MatrixSlot> slots = new ArrayList<>();
        if (stacks == null) {
            return slots;
        }
        for (ItemStack stack : stacks) {
            slots.add(BossRefineItems.slotOf(stack));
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
