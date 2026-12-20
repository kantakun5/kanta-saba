package dev.fugu.crafting;

import dev.fugu.api.actionbar.ActionBarOutbox;
import dev.fugu.api.skill.BossProcessingRewards;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.block.Crafter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 王殺しの道具の作業台クラフト判定（B-251 / B-268）。
 *
 * <p>受け皿レシピ（{@link BossToolRecipes}）の結果表示・確定時に PDC 精錬残滓を
 * 厳密検証する。ゲート OFF 時は結果を出さず、既存レシピには触れない。
 * ゲート ON 時は鍛冶職人 Lv10 未満のプレイヤーに結果を出さず（未登録時は Lv1 として fail-closed）、
 * 確定時に鍛冶職人 XP（20 XP/個・コイン 0）を非同期で記録する。
 * シフトクリックは取り消して次tickに手動で回数分だけ作成する（素の鉄インゴットへの
 * すり抜けを防ぐ）。付加効果は付かない（道具のベース素材は装備対象外）。
 * 自動作業台（{@link CrafterCraftEvent}）はプレイヤーを特定できないため fail-closed で取り消す。</p>
 */
final class BossToolCraftListener implements Listener {
    private static final long LOCKED_NOTIFY_COOLDOWN_MS = 2_000L;
    private static final int MAX_TRACKED_PLAYERS = 2048;

    private final JavaPlugin plugin;
    private final BossToolConfig config;
    private final Map<UUID, Long> lastLockedNotifyMs = new ConcurrentHashMap<>();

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
        boolean bossIntent = shim || toolResult || matched.isPresent();
        if (!bossIntent) {
            return;
        }
        Player player = viewerPlayer(event);
        boolean unlocked =
                player != null
                        && BossProcessingAccess.isBlacksmithUnlocked(player.getUniqueId());
        if (!toolCraftAllowed(config.enabled(), unlocked, matched.isPresent())) {
            crafting.setResult(null);
            if (player != null && config.enabled() && matched.isPresent() && !unlocked) {
                notifyLocked(player);
            }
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
        boolean unlocked = BossProcessingAccess.isBlacksmithUnlocked(player.getUniqueId());
        if (!toolCraftAllowed(config.enabled(), unlocked, matched.isPresent())) {
            event.setCancelled(true);
            event.setCurrentItem(null);
            if (config.enabled() && matched.isPresent() && !unlocked) {
                notifyLocked(player);
            }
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
        BossProcessingAccess.record(
                plugin, BossProcessingRewards.ACTION_BOSS_TOOL, player, 1);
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
        // 自動作業台はプレイヤーを特定できないため常時 fail-closed（unlocked=false）。
        CrafterDecision decision =
                decideCrafter(config.enabled(), false, bossRecipe, toolResult, gridSlots);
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
     * 道具クラフトの許可条件（純関数）。ゲート ON・鍛冶職人 Lv10 解禁・マトリクス一致の全てが必要。
     * プレイヤーが特定できない文脈（自動作業台）は解禁扱いにせず fail-closed にする。
     */
    static boolean toolCraftAllowed(boolean enabled, boolean unlocked, boolean matchedPresent) {
        return enabled && unlocked && matchedPresent;
    }

    /**
     * 自動作業台の判定（純関数）。道具レシピでも結果道具でもなければ素通し、OFF・未解禁・不一致は
     * 取り消し、一致のみ差し替え対象を返す。イベント側はプレイヤーを特定できないため
     * 常に {@code unlocked=false} を渡し、ボス道具レシピは fail-closed で取り消される。
     */
    static CrafterDecision decideCrafter(
            boolean enabled,
            boolean unlocked,
            boolean bossRecipe,
            boolean resultIsTool,
            List<BossToolCatalog.MatrixSlot> gridSlots) {
        if (!bossRecipe && !resultIsTool) {
            return new CrafterDecision(CrafterAction.PASS_THROUGH, Optional.empty());
        }
        if (!enabled || !unlocked) {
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
        if (!BossProcessingAccess.isBlacksmithUnlocked(player.getUniqueId())) {
            notifyLocked(player);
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
            BossProcessingAccess.record(
                    plugin, BossProcessingRewards.ACTION_BOSS_TOOL, player, crafted);
        }
    }

    private static Player viewerPlayer(PrepareItemCraftEvent event) {
        try {
            if (event.getView() != null && event.getView().getPlayer() instanceof Player player) {
                return player;
            }
        } catch (RuntimeException ignored) {
            // 判定不能時は未解禁として fail-closed。
        }
        return null;
    }

    /** 未解禁の提示（ActionBar・節流つき。既存の非ネオン文言体系に合わせる）。 */
    private void notifyLocked(Player player) {
        if (player == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastLockedNotifyMs.get(player.getUniqueId());
        if (last != null && now - last < LOCKED_NOTIFY_COOLDOWN_MS) {
            return;
        }
        if (lastLockedNotifyMs.size() >= MAX_TRACKED_PLAYERS
                && !lastLockedNotifyMs.containsKey(player.getUniqueId())) {
            lastLockedNotifyMs.clear();
        }
        lastLockedNotifyMs.put(player.getUniqueId(), now);
        try {
            ActionBarOutbox.show("FuguCrafting", player, Component.text(BossToolCatalog.LOCKED_MESSAGE, NamedTextColor.YELLOW));
        } catch (RuntimeException | LinkageError ignored) {
            // Core API不在(LinkageError含む)・通知の失敗でクラフト判定を妨げない。
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            lastLockedNotifyMs.remove(event.getPlayer().getUniqueId());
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
