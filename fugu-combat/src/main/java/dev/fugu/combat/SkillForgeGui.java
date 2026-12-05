package dev.fugu.combat;

import dev.fugu.combat.core.CombatEvolutions;
import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillForgeRules;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StoredSkill;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** /skillforge list, detail, reroll, promote, bulk-dismantle, craft-ult, and confirm GUIs. */
public final class SkillForgeGui {
    private static final int[] REROLL_SLOTS = {19, 20, 21, 22};

    private final SkillForgeService service;
    private final SkillItemFactory items;
    private final PlayerCombatStore store;
    private final CombatStatsService statsService;

    public SkillForgeGui(
            SkillForgeService service,
            SkillItemFactory items,
            PlayerCombatStore store,
            CombatStatsService statsService) {
        this.service = service;
        this.items = items;
        this.store = store;
        this.statsService = statsService;
    }

    public void openList(Player player) {
        SkillForgeHolder holder = new SkillForgeHolder(SkillForgeHolder.Type.LIST);
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("スキル鍛冶"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);

        CombatJob activeJob = store.getOrCreate(player).job();
        List<CombatStatsService.SkillEntry> entries = new ArrayList<>(statsService.allEntries(player));
        entries.sort(
                Comparator.comparingInt(
                                (CombatStatsService.SkillEntry e) ->
                                        (activeJob != null
                                                        && CombatSkills.jobOf(e.item().skillId())
                                                                .map(j -> j == activeJob)
                                                                .orElse(false))
                                                ? 0
                                                : 1)
                        .thenComparing(
                                Comparator.comparingLong(
                                                (CombatStatsService.SkillEntry e) ->
                                                        StoredSkill.score(e.item()))
                                        .reversed()));

        int guiSlot = 0;
        for (CombatStatsService.SkillEntry entry : entries) {
            if (guiSlot >= 45) {
                break;
            }
            SkillItem item = entry.item();
            SkillDefinition def = CombatSkills.byId(item.skillId()).orElse(null);
            List<String> lore = new ArrayList<>();
            lore.add(entry.virtual() ? (entry.locked() ? "仮想倉庫 [保護中]" : "仮想倉庫") : "所持品（紙）");
            ElementType element = ElementType.forSkill(item.skillId(), item.evolved());
            String elementDisplay =
                    element != null ? element.display() : (def != null ? def.element() : "");
            if (!elementDisplay.isBlank()) {
                lore.add("属性: " + elementDisplay);
            }
            lore.add("レアリティ: " + item.rarity().display() + " / Lv." + item.level());
            if (item.evolved()) {
                lore.add("進化済み");
            }
            String unique = UniqueEffects.text(item.skillId(), item.uniqueTier());
            if (!unique.isBlank()) {
                lore.add(unique);
            }
            for (Map.Entry<StatKey, Integer> stat : item.stats().entrySet()) {
                lore.add(
                        stat.getKey().display()
                                + " +"
                                + stat.getValue()
                                + (stat.getKey().flat() ? "" : "%"));
            }
            lore.add("");
            lore.add("クリックで強化・昇格・再抽選・進化・分解");
            Material icon =
                    (def != null && def.ultimate())
                            ? Material.NETHER_STAR
                            : (entry.locked() ? Material.ENCHANTED_BOOK : Material.PAPER);
            inventory.setItem(
                    guiSlot,
                    GuiUtil.item(
                            icon,
                            "["
                                    + item.rarity().display()
                                    + "] "
                                    + service.displayName(item)
                                    + " Lv."
                                    + item.level()
                                    + (entry.locked() ? " [保護]" : ""),
                            lore,
                            ""));
            if (entry.virtual()) {
                holder.mapVirtual(guiSlot, entry.uid());
            } else {
                holder.map(guiSlot, entry.inventorySlot());
            }
            guiSlot++;
        }
        if (guiSlot == 0) {
            inventory.setItem(
                    22,
                    GuiUtil.item(
                            Material.BARRIER,
                            "スキルがありません",
                            List.of("精英を倒してスキルを集める"),
                            ""));
        }
        inventory.setItem(
                45,
                GuiUtil.item(
                        Material.ARROW,
                        "ロードアウトへ",
                        List.of("スキル装備画面へ"),
                        "forge:loadout"));

        SkillForgeService.BulkDismantlePreview commonPreview =
                service.previewBulkDismantle(player, Rarity.COMMON);
        inventory.setItem(
                46,
                GuiUtil.item(
                        commonPreview.count() > 0 ? Material.SHEARS : Material.BARRIER,
                        "コモン一括分解",
                        List.of(
                                "対象: " + commonPreview.count() + "個（未装備・未保護のみ）",
                                "獲得予定: 狩人の証 +" + commonPreview.proofsGained(),
                                commonPreview.count() > 0 ? "クリックで確認画面へ" : "対象スキルがありません"),
                        commonPreview.count() > 0 ? "forge:bulk-common" : ""));

        SkillForgeService.BulkDismantlePreview rarePreview =
                service.previewBulkDismantle(player, Rarity.RARE);
        inventory.setItem(
                47,
                GuiUtil.item(
                        rarePreview.count() > 0 ? Material.IRON_AXE : Material.BARRIER,
                        "レア以下一括分解",
                        List.of(
                                "対象: " + rarePreview.count() + "個（未装備・未保護のみ）",
                                "獲得予定: 狩人の証 +" + rarePreview.proofsGained(),
                                rarePreview.count() > 0 ? "クリックで確認画面へ" : "対象スキルがありません"),
                        rarePreview.count() > 0 ? "forge:bulk-rare" : ""));

        int proofs = service.proofs(player);
        inventory.setItem(
                49,
                GuiUtil.item(
                        Material.GOLD_NUGGET,
                        "狩人の証: " + proofs,
                        List.of(
                                "重複スキルを分解して集める",
                                "強化・昇格・再抽選・進化・必殺鍛造に使用"),
                        ""));

        String ultName = currentUltName(player);
        boolean canCraftUlt = SkillForgeRules.canCraftUlt(proofs);
        inventory.setItem(
                51,
                GuiUtil.item(
                        canCraftUlt ? Material.NETHER_STAR : Material.BARRIER,
                        "エピック必殺を鍛造（証" + SkillForgeRules.ULT_CRAFT_COST + "）",
                        List.of(
                                ultName + " [エピック Lv.1] を作成",
                                "固有II＋ランダムサブステ2枠付き",
                                "必要: 狩人の証 " + SkillForgeRules.ULT_CRAFT_COST + " / 所持 " + proofs,
                                canCraftUlt ? "クリックで確認画面へ" : "証が足りません"),
                        canCraftUlt ? "forge:craft-ult" : ""));

        inventory.setItem(
                53,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "戻る（戦闘ハブへ）",
                        List.of("/combat メニューへ戻る"),
                        "forge:hub"));
        player.openInventory(inventory);
    }

    public void openDetail(Player player, SkillForgeHolder.Target target) {
        if (target == null) {
            openList(player);
            return;
        }
        Optional<SkillItem> optional = readTarget(player, target);
        if (optional.isEmpty()) {
            openList(player);
            return;
        }
        SkillItem item = optional.get();
        boolean locked = isLocked(player, target);
        SkillForgeHolder holder = new SkillForgeHolder(SkillForgeHolder.Type.DETAIL, target);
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

        Rarity nextRarity = SkillForgeRules.nextRarity(item.rarity());
        if (!target.isVirtual()) {
            inventory.setItem(
                    11,
                    GuiUtil.item(
                            Material.BARRIER,
                            "レアリティ昇格",
                            List.of("仮想倉庫のスキルのみ昇格できます"),
                            ""));
        } else if (nextRarity == null) {
            inventory.setItem(
                    11,
                    GuiUtil.item(
                            Material.GOLD_BLOCK,
                            "レアリティ昇格（上限）",
                            List.of("すでに最高レアリティです"),
                            ""));
        } else {
            int promoteCost = SkillForgeRules.promoteCost(item.rarity());
            boolean canPromote = SkillForgeRules.canPromote(item.rarity(), proofs);
            inventory.setItem(
                    11,
                    GuiUtil.item(
                            canPromote ? Material.DIAMOND : Material.BARRIER,
                            "レアリティ昇格（証" + promoteCost + "）",
                            List.of(
                                    item.rarity().display() + " → " + nextRarity.display(),
                                    "既存ステを維持し不足枠を追加抽選",
                                    "必要: 狩人の証 " + promoteCost + " / 所持 " + proofs,
                                    canPromote ? "クリックで昇格" : "証が足りません"),
                            canPromote ? "forge:promote" : ""));
        }

        if (!CombatEvolutions.has(item.skillId())) {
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
            lore.add("進化先: " + CombatEvolutions.name(item.skillId()));
            String evoDesc = CombatEvolutions.description(item.skillId());
            if (evoDesc != null && !evoDesc.isBlank()) {
                lore.add(evoDesc);
            }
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
        if (locked) {
            dismantleLore.add("※ロック中のため分解不可");
        } else if (copies <= 1) {
            dismantleLore.add("※このスキルの最後の1個です");
        }
        dismantleLore.add(locked ? "先にロック解除してください" : "クリックで確認");
        inventory.setItem(
                14,
                GuiUtil.item(
                        locked ? Material.BARRIER : Material.SHEARS,
                        locked ? "分解不可（保護中）" : "分解",
                        dismantleLore,
                        locked ? "" : "forge:dismantle"));
        if (target.isVirtual()) {
            inventory.setItem(
                    15,
                    GuiUtil.item(
                            locked ? Material.TRIPWIRE_HOOK : Material.IRON_INGOT,
                            locked ? "ロック中（クリックで解除）" : "ロックする",
                            List.of("誤分解・一括分解から保護します"),
                            "forge:lock"));
            List<Map.Entry<StatKey, Integer>> statEntries = new ArrayList<>(item.stats().entrySet());
            for (int i = 0; i < Math.min(REROLL_SLOTS.length, statEntries.size()); i++) {
                Map.Entry<StatKey, Integer> entry = statEntries.get(i);
                boolean canReroll = SkillForgeRules.canReroll(statEntries.size(), proofs);
                String statLabel =
                        entry.getKey().display()
                                + " +"
                                + entry.getValue()
                                + (entry.getKey().flat() ? "" : "%");
                int slot = REROLL_SLOTS[i];
                inventory.setItem(
                        slot,
                        GuiUtil.item(
                                canReroll ? Material.AMETHYST_SHARD : Material.BARRIER,
                                "サブステ再抽選 #" + (i + 1) + "（証" + SkillForgeRules.REROLL_COST + "）",
                                List.of(
                                        "現在: " + statLabel,
                                        "他枠と重複しない別ステータスへ変更",
                                        "必要: 狩人の証 " + SkillForgeRules.REROLL_COST + " / 所持 " + proofs,
                                        canReroll ? "クリックで再抽選" : "証が足りません"),
                                canReroll ? "forge:reroll" : ""));
                holder.mapRerollIndex(slot, i);
            }
        }
        inventory.setItem(
                16,
                GuiUtil.item(Material.ARROW, "戻る（一覧へ）", List.of("一覧へ"), "forge:list"));
        inventory.setItem(
                26,
                GuiUtil.item(Material.NETHER_STAR, "戻る（戦闘ハブへ）", List.of("/combat へ"), "forge:hub"));
        player.openInventory(inventory);
    }

    public void openConfirm(Player player, SkillForgeHolder.Target target) {
        Optional<SkillItem> optional = readTarget(player, target);
        if (optional.isEmpty()) {
            openList(player);
            return;
        }
        if (isLocked(player, target)) {
            player.sendMessage("§cロック中のスキルは分解できません");
            openDetail(player, target);
            return;
        }
        SkillItem item = optional.get();
        SkillForgeHolder holder = new SkillForgeHolder(SkillForgeHolder.Type.CONFIRM, target);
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

    public void openBulkConfirm(Player player, Rarity maxRarity) {
        if (maxRarity == null) {
            openList(player);
            return;
        }
        SkillForgeService.BulkDismantlePreview preview =
                service.previewBulkDismantle(player, maxRarity);
        if (preview.count() <= 0) {
            player.sendMessage("§c一括分解できるスキルがありません（装備中・保護中を除く）");
            openList(player);
            return;
        }
        String title =
                maxRarity == Rarity.COMMON ? "コモン一括分解の確認" : "レア以下一括分解の確認";
        SkillForgeHolder holder =
                new SkillForgeHolder(SkillForgeHolder.Type.BULK_CONFIRM, maxRarity);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text(title));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        inventory.setItem(
                13,
                GuiUtil.item(
                        Material.SHEARS,
                        title,
                        List.of(
                                "対象件数: " + preview.count() + "個",
                                "獲得予定: 狩人の証 +" + preview.proofsGained(),
                                "※装備中・ロック中は自動で除外されます"),
                        ""));
        inventory.setItem(
                11,
                GuiUtil.item(
                        Material.LIME_CONCRETE,
                        "一括分解を実行",
                        List.of("獲得: 狩人の証 +" + preview.proofsGained()),
                        "forge:confirm-bulk"));
        inventory.setItem(
                15,
                GuiUtil.item(
                        Material.RED_CONCRETE,
                        "やめる",
                        List.of("一覧へ戻る"),
                        "forge:list"));
        player.openInventory(inventory);
    }

    public void openCraftUltConfirm(Player player) {
        int proofs = service.proofs(player);
        if (!SkillForgeRules.canCraftUlt(proofs)) {
            player.sendMessage("§c狩人の証が足りません（必要 " + SkillForgeRules.ULT_CRAFT_COST + "）");
            openList(player);
            return;
        }
        SkillForgeHolder holder =
                new SkillForgeHolder(SkillForgeHolder.Type.CRAFT_ULT_CONFIRM);
        Inventory inventory =
                Bukkit.createInventory(holder, 27, Component.text("エピック必殺の鍛造確認"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        inventory.setItem(
                13,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        currentUltName(player) + " [エピック Lv.1]",
                        List.of(
                                "消費: 狩人の証 " + SkillForgeRules.ULT_CRAFT_COST,
                                "所持: " + proofs,
                                "固有II＋ランダムサブステ2枠付きで仮想倉庫へ追加"),
                        ""));
        inventory.setItem(
                11,
                GuiUtil.item(
                        Material.LIME_CONCRETE,
                        "鍛造する",
                        List.of("消費: 狩人の証 " + SkillForgeRules.ULT_CRAFT_COST),
                        "forge:confirm-craft-ult"));
        inventory.setItem(
                15,
                GuiUtil.item(
                        Material.RED_CONCRETE,
                        "やめる",
                        List.of("一覧へ戻る"),
                        "forge:list"));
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
        if ("forge:hub".equals(action)) {
            player.closeInventory();
            player.performCommand("combat");
            return;
        }
        if ("forge:loadout".equals(action)) {
            player.closeInventory();
            player.performCommand("loadout");
            return;
        }
        switch (holder.type()) {
            case LIST -> {
                if ("forge:bulk-common".equals(action)) {
                    openBulkConfirm(player, Rarity.COMMON);
                    return;
                }
                if ("forge:bulk-rare".equals(action)) {
                    openBulkConfirm(player, Rarity.RARE);
                    return;
                }
                if ("forge:craft-ult".equals(action)) {
                    openCraftUltConfirm(player);
                    return;
                }
                SkillForgeHolder.Target target = holder.targetFor(rawSlot);
                if (target != null) {
                    openDetail(player, target);
                }
            }
            case DETAIL -> {
                SkillForgeHolder.Target target = holder.target();
                if ("forge:list".equals(action)) {
                    openList(player);
                    return;
                }
                if ("forge:lock".equals(action) && target.isVirtual()) {
                    report(player, service.toggleLockByUid(player, target.uid()));
                    openDetail(player, target);
                    return;
                }
                if ("forge:upgrade".equals(action)) {
                    SkillForgeService.Result res =
                            target.isVirtual()
                                    ? service.upgradeByUid(player, target.uid())
                                    : service.upgrade(player, target.inventorySlot());
                    report(player, res);
                    openDetail(player, target);
                    return;
                }
                if ("forge:promote".equals(action) && target.isVirtual()) {
                    report(player, service.promoteRarityByUid(player, target.uid()));
                    openDetail(player, target);
                    return;
                }
                if ("forge:reroll".equals(action) && target.isVirtual()) {
                    int statIndex = holder.rerollIndexFor(rawSlot);
                    if (statIndex >= 0) {
                        report(player, service.rerollStatByUid(player, target.uid(), statIndex));
                        openDetail(player, target);
                    }
                    return;
                }
                if ("forge:evolve".equals(action)) {
                    SkillForgeService.Result res =
                            target.isVirtual()
                                    ? service.evolveByUid(player, target.uid())
                                    : service.evolve(player, target.inventorySlot());
                    report(player, res);
                    openDetail(player, target);
                    return;
                }
                if ("forge:dismantle".equals(action)) {
                    openConfirm(player, target);
                }
            }
            case CONFIRM -> {
                SkillForgeHolder.Target target = holder.target();
                if ("forge:confirm-dismantle".equals(action)) {
                    SkillForgeService.Result res =
                            target.isVirtual()
                                    ? service.dismantleByUid(player, target.uid())
                                    : service.dismantle(player, target.inventorySlot());
                    report(player, res);
                    openList(player);
                    return;
                }
                if ("forge:detail".equals(action)) {
                    openDetail(player, target);
                }
            }
            case BULK_CONFIRM -> {
                if ("forge:confirm-bulk".equals(action)) {
                    SkillForgeService.BulkDismantleResult res =
                            service.bulkDismantle(player, holder.bulkMaxRarity());
                    player.sendMessage((res.ok() ? "§a" : "§c") + res.message());
                    openList(player);
                    return;
                }
                if ("forge:list".equals(action)) {
                    openList(player);
                }
            }
            case CRAFT_ULT_CONFIRM -> {
                if ("forge:confirm-craft-ult".equals(action)) {
                    report(player, service.craftEpicUlt(player));
                    openList(player);
                    return;
                }
                if ("forge:list".equals(action)) {
                    openList(player);
                }
            }
        }
    }

    private Optional<SkillItem> readTarget(Player player, SkillForgeHolder.Target target) {
        if (target == null) {
            return Optional.empty();
        }
        if (target.isVirtual()) {
            CombatPlayer data = store.getOrCreate(player);
            StoredSkill stored = data.findSkill(target.uid());
            return stored == null ? Optional.empty() : Optional.of(stored.item());
        }
        int slot = target.inventorySlot();
        if (slot < 0 || slot >= 36) {
            return Optional.empty();
        }
        return items.read(player.getInventory().getItem(slot));
    }

    private boolean isLocked(Player player, SkillForgeHolder.Target target) {
        if (target == null || !target.isVirtual()) {
            return false;
        }
        StoredSkill stored = store.getOrCreate(player).findSkill(target.uid());
        return stored != null && stored.locked();
    }

    private String currentUltName(Player player) {
        CombatJob job = store.getOrCreate(player).job();
        if (job == null) {
            job = CombatJob.HUNTER;
        }
        return CombatSkills.ultForJob(job).map(SkillDefinition::name).orElse("必殺スキル");
    }

    private static void report(Player player, SkillForgeService.Result result) {
        player.sendMessage((result.ok() ? "§a" : "§c") + result.message());
    }
}
