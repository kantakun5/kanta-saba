package dev.fugu.combat;

import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** 4-branch 29-node unified passive tree chest GUI with free out-of-combat respec. */
public final class CombatTreeGui implements Listener {
    private static final int[] NODE_SLOTS = {
        19, 20, 21, 22, 23, 24, 25,
        28, 29, 30, 31, 32, 33, 34
    };

    private final PlayerCombatStore store;
    private final CombatTreeService treeService;
    private final CombatModeService modeService;
    private final Map<UUID, CombatPassiveTree.Branch> activeBranch = new ConcurrentHashMap<>();

    public CombatTreeGui(
            PlayerCombatStore store,
            CombatTreeService treeService,
            CombatModeService modeService) {
        this.store = store;
        this.treeService = treeService;
        this.modeService = modeService;
    }

    public void open(Player player) {
        open(player, activeBranch.getOrDefault(player.getUniqueId(), CombatPassiveTree.Branch.MASTERY));
    }

    public void open(Player player, CombatPassiveTree.Branch branch) {
        if (player == null) {
            return;
        }
        CombatPassiveTree.Branch selected =
                branch == null ? CombatPassiveTree.Branch.MASTERY : branch;
        activeBranch.put(player.getUniqueId(), selected);
        treeService.syncAndMigrate(player);

        CombatPlayer data = store.getOrCreate(player);
        int avail = treeService.availableSp(player);
        int total = treeService.totalSp(player);
        Set<String> unlocked = data.passives();

        TreeHolder holder = new TreeHolder(selected);
        Inventory inv =
                Bukkit.createInventory(
                        holder,
                        54,
                        Component.text(
                                "統合戦闘ツリー [" + selected.displayName() + "] SP:" + avail + "/" + total));
        holder.inventory(inv);
        GuiUtil.filler(inv, Material.BLACK_STAINED_GLASS_PANE);

        int tabSlot = 1;
        for (CombatPassiveTree.Branch b : CombatPassiveTree.Branch.values()) {
            boolean current = b == selected;
            inv.setItem(
                    tabSlot,
                    GuiUtil.item(
                            branchIcon(b, current),
                            (current ? "§6▶ " : "§f") + b.displayName(),
                            List.of(
                                    "ノード数: " + CombatPassiveTree.byBranch(b).size(),
                                    current ? "表示中" : "クリックで切り替え"),
                            "tree:branch:" + b.name()));
            tabSlot += 2;
        }

        List<CombatPassiveTree.Node> nodes = CombatPassiveTree.byBranch(selected);
        for (int i = 0; i < nodes.size() && i < NODE_SLOTS.length; i++) {
            CombatPassiveTree.Node node = nodes.get(i);
            boolean has = unlocked.contains(node.id());
            CombatPassiveTree.UnlockCheck check =
                    CombatPassiveTree.canUnlock(unlocked, node.id(), avail);
            Material mat;
            String prefix;
            if (has) {
                mat = node.keystone() ? Material.NETHER_STAR : Material.EMERALD;
                prefix = "§a✓ ";
            } else if (check.ok()) {
                mat = node.keystone() ? Material.GOLD_BLOCK : Material.GOLD_INGOT;
                prefix = "§e";
            } else {
                mat = Material.GRAY_DYE;
                prefix = "§7";
            }
            List<String> lore = new ArrayList<>();
            lore.add("ID: " + node.id() + " / Tier " + node.tier());
            lore.add("効果: " + node.summary());
            lore.add("コスト: " + node.costSp() + " SP");
            if (!node.requiresAny().isEmpty()) {
                lore.add("前提: " + String.join(" または ", node.requiresAny()));
            }
            if (node.exclusiveGroup() != null) {
                lore.add("排他選択分岐");
            }
            lore.add("");
            lore.add(has ? "習得済み" : (check.ok() ? "クリックで習得" : check.message()));
            inv.setItem(
                    NODE_SLOTS[i],
                    GuiUtil.item(mat, prefix + node.name(), lore, "tree:unlock:" + node.id()));
        }

        inv.setItem(
                47,
                GuiUtil.item(
                        Material.BOOK,
                        "SP内訳",
                        List.of(
                                "合計SP: " + total + " (消費: " + treeService.spentSp(player) + " / 残: " + avail + ")",
                                "生涯XP: " + data.migratedLifetimeXp(),
                                "戦闘XP: " + data.combatXp(),
                                "習得ノード: " + unlocked.size() + "/" + CombatPassiveTree.all().size()),
                        ""));
        inv.setItem(
                49,
                GuiUtil.item(
                        Material.MILK_BUCKET,
                        "無料リスペック",
                        List.of("全パッシブをリセットしてSPを全額返還", "※戦闘中は不可"),
                        "tree:respec"));
        inv.setItem(
                53,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "戻る（戦闘ハブへ）",
                        List.of("/combat メニューへ戻る"),
                        "tree:back"));

        player.openInventory(inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof TreeHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() != event.getInventory()) {
            return;
        }
        String action = GuiUtil.readAction(event.getCurrentItem());
        if (action.isBlank()) {
            return;
        }
        if (action.startsWith("tree:branch:")) {
            String name = action.substring("tree:branch:".length());
            try {
                open(player, CombatPassiveTree.Branch.valueOf(name));
            } catch (IllegalArgumentException ignored) {
                open(player, holder.branch);
            }
        } else if (action.startsWith("tree:unlock:")) {
            String nodeId = action.substring("tree:unlock:".length());
            CombatTreeService.ActionResult result = treeService.unlock(player, nodeId);
            player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
            open(player, holder.branch);
        } else if ("tree:respec".equals(action)) {
            boolean inCombat = modeService != null && modeService.inCombat(player);
            CombatTreeService.ActionResult result = treeService.respec(player, inCombat);
            player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
            open(player, holder.branch);
        } else if ("tree:back".equals(action)) {
            player.performCommand("combat");
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof TreeHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        activeBranch.remove(event.getPlayer().getUniqueId());
    }

    private static Material branchIcon(CombatPassiveTree.Branch branch, boolean active) {
        if (active) {
            return Material.ENCHANTED_BOOK;
        }
        return switch (branch) {
            case MASTERY -> Material.DIAMOND_SWORD;
            case HUNT -> Material.CROSSBOW;
            case WILD -> Material.BLAZE_POWDER;
            case TRACK -> Material.FEATHER;
        };
    }

    private static final class TreeHolder implements InventoryHolder {
        private final CombatPassiveTree.Branch branch;
        private Inventory inventory;

        private TreeHolder(CombatPassiveTree.Branch branch) {
            this.branch = branch;
        }

        private void inventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
