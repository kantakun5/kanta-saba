package dev.fugu.combat;

import dev.fugu.combat.core.HunterEvolutions;
import dev.fugu.combat.core.SkillForgeRules;
import dev.fugu.combat.core.SkillItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** /skillforge list, detail and confirmation GUIs. */
public final class SkillForgeGui {
    private final SkillForgeService service;
    private final SkillItemFactory items;

    public SkillForgeGui(SkillForgeService service, SkillItemFactory items) {
        this.service = service;
        this.items = items;
    }

    public void openList(Player player) {
        SkillForgeHolder holder = new SkillForgeHolder(SkillForgeHolder.Type.LIST);
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("スキル鍛冶"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);

        int guiSlot = 0;
        for (int inventorySlot = 0; inventorySlot < 36; inventorySlot++) {
            ItemStack stack = player.getInventory().getItem(inventorySlot);
            Optional<SkillItem> item = items.read(stack);
            if (item.isEmpty()) {
                continue;
            }
            if (guiSlot >= 45) {
                break;
            }
            inventory.setItem(guiSlot, stack.clone());
            holder.map(guiSlot, inventorySlot);
            guiSlot++;
        }
        if (guiSlot == 0) {
            inventory.setItem(
                    22,
                    GuiUtil.item(
                            Material.BARRIER,
                            "スキルアイテムがありません",
                            List.of("精英を倒してスキルを集める"),
                            ""));
        }
        inventory.setItem(
                49,
                GuiUtil.item(
                        Material.GOLD_NUGGET,
                        "狩人の証: " + service.proofs(player),
                        List.of(
                                "重複スキルを分解して集める",
                                "Lv5まで強化し、進化に使う"),
                        ""));
        inventory.setItem(
                53,
                GuiUtil.item(
                        Material.BOOK,
                        "戻る",
                        List.of("ロードアウトへ"),
                        "forge:back"));
        player.openInventory(inventory);
    }

    public void openDetail(Player player, int inventorySlot) {
        ItemStack stack = player.getInventory().getItem(inventorySlot);
        Optional<SkillItem> optional = items.read(stack);
        if (optional.isEmpty()) {
            openList(player);
            return;
        }
        SkillItem item = optional.get();
        SkillForgeHolder holder =
                new SkillForgeHolder(SkillForgeHolder.Type.DETAIL, inventorySlot);
        Inventory inventory =
                Bukkit.createInventory(
                        holder,
                        27,
                        Component.text("スキル鍛冶: " + service.displayName(item)));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        ItemStack preview = items.create(item);
        inventory.setItem(13, preview == null ? new ItemStack(Material.PAPER) : preview);

        int proofs = service.proofs(player);
        if (item.level() < SkillForgeRules.MAX_LEVEL) {
            int cost = SkillForgeRules.upgradeCost(item.level());
            boolean can = proofs >= cost;
            List<String> lore = new ArrayList<>();
            lore.add("Lv." + item.level() + " → Lv." + (item.level() + 1));
            lore.add("必要: 狩人の証 " + cost);
            lore.add("所持: " + proofs);
            lore.add(can ? "クリックで強化" : "証が足りません");
            inventory.setItem(
                    10,
                    GuiUtil.item(
                            can ? Material.ANVIL : Material.BARRIER,
                            "強化",
                            lore,
                            can ? "forge:upgrade" : ""));
        } else {
            inventory.setItem(
                    10,
                    GuiUtil.item(
                            Material.BARRIER,
                            "Lv5（上限）",
                            List.of("強化はここまで", "進化できます"),
                            ""));
        }

        if (!HunterEvolutions.has(item.skillId())) {
            inventory.setItem(
                    12,
                    GuiUtil.item(
                            Material.BARRIER,
                            "進化なし",
                            List.of("このスキルはまだ進化できません"),
                            ""));
        } else if (item.evolved()) {
            inventory.setItem(
                    12,
                    GuiUtil.item(
                            Material.NETHER_STAR,
                            "進化済み",
                            List.of("これ以上は進化できません"),
                            ""));
        } else if (item.level() < SkillForgeRules.MAX_LEVEL) {
            inventory.setItem(
                    12,
                    GuiUtil.item(
                            Material.BARRIER,
                            "進化",
                            List.of("Lv5で解放", "現在 Lv." + item.level()),
                            ""));
        } else {
            boolean can = proofs >= SkillForgeRules.EVOLUTION_COST;
            List<String> lore = new ArrayList<>();
            lore.add("進化先: " + HunterEvolutions.name(item.skillId()));
            lore.add(HunterEvolutions.description(item.skillId()));
            lore.add("必要: 狩人の証 " + SkillForgeRules.EVOLUTION_COST);
            lore.add("所持: " + proofs);
            lore.add(can ? "クリックで進化" : "証が足りません");
            inventory.setItem(
                    12,
                    GuiUtil.item(
                            can ? Material.NETHER_STAR : Material.BARRIER,
                            "進化",
                            lore,
                            can ? "forge:evolve" : ""));
        }

        int gain = SkillForgeRules.proofsFor(item.rarity());
        int copies = service.countCopies(player, item.skillId());
        List<String> dismantleLore = new ArrayList<>();
        dismantleLore.add("獲得: 狩人の証 " + gain);
        if (copies <= 1) {
            dismantleLore.add("※このスキルの最後の1個です");
        }
        dismantleLore.add("クリックで確認");
        inventory.setItem(
                14,
                GuiUtil.item(Material.SHEARS, "分解", dismantleLore, "forge:dismantle"));
        inventory.setItem(
                16,
                GuiUtil.item(Material.ARROW, "戻る", List.of("一覧へ"), "forge:list"));
        player.openInventory(inventory);
    }

    public void openConfirm(Player player, int inventorySlot) {
        ItemStack stack = player.getInventory().getItem(inventorySlot);
        Optional<SkillItem> optional = items.read(stack);
        if (optional.isEmpty()) {
            openList(player);
            return;
        }
        SkillItem item = optional.get();
        SkillForgeHolder holder =
                new SkillForgeHolder(SkillForgeHolder.Type.CONFIRM, inventorySlot);
        Inventory inventory =
                Bukkit.createInventory(holder, 27, Component.text("分解の確認"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        ItemStack preview = items.create(item);
        inventory.setItem(13, preview == null ? new ItemStack(Material.PAPER) : preview);
        inventory.setItem(
                11,
                GuiUtil.item(
                        Material.LIME_CONCRETE,
                        "分解する",
                        List.of(
                                "獲得: 狩人の証 "
                                        + SkillForgeRules.proofsFor(item.rarity())),
                        "forge:confirm-dismantle"));
        inventory.setItem(
                15,
                GuiUtil.item(
                        Material.RED_CONCRETE,
                        "やめる",
                        List.of("詳細へ戻る"),
                        "forge:detail"));
        player.openInventory(inventory);
    }

    public void handleClick(InventoryClickEvent event, SkillForgeHolder holder) {
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() != event.getInventory()) {
            return;
        }
        String action = GuiUtil.readAction(event.getCurrentItem());
        int rawSlot = event.getRawSlot();
        switch (holder.type()) {
            case LIST -> {
                if ("forge:back".equals(action)) {
                    player.closeInventory();
                    player.performCommand("loadout");
                    return;
                }
                int inventorySlot = holder.inventorySlotFor(rawSlot);
                if (inventorySlot >= 0) {
                    openDetail(player, inventorySlot);
                }
            }
            case DETAIL -> {
                if ("forge:list".equals(action)) {
                    openList(player);
                    return;
                }
                if ("forge:upgrade".equals(action)) {
                    report(player, service.upgrade(player, holder.inventorySlot()));
                    openDetail(player, holder.inventorySlot());
                    return;
                }
                if ("forge:evolve".equals(action)) {
                    report(player, service.evolve(player, holder.inventorySlot()));
                    openDetail(player, holder.inventorySlot());
                    return;
                }
                if ("forge:dismantle".equals(action)) {
                    openConfirm(player, holder.inventorySlot());
                }
            }
            case CONFIRM -> {
                if ("forge:confirm-dismantle".equals(action)) {
                    report(player, service.dismantle(player, holder.inventorySlot()));
                    openList(player);
                    return;
                }
                if ("forge:detail".equals(action)) {
                    openDetail(player, holder.inventorySlot());
                }
            }
        }
    }

    private static void report(Player player, SkillForgeService.Result result) {
        player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
    }
}
