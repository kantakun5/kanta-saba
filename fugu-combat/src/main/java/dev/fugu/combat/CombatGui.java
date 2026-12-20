package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatMode;
import dev.fugu.combat.core.CombatPassiveTree;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.CombatStats;
import dev.fugu.combat.core.CombatEvolutions;
import dev.fugu.combat.core.CombatSkills;
import dev.fugu.combat.core.ElementType;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import dev.fugu.combat.core.StoredSkill;
import dev.fugu.combat.core.WeaponPowerMath;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;

/** GUI-centric unified combat hub, class, loadout, passive, and elite menus. */
public final class CombatGui {
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;
    private final CombatStatsService statsService;
    private final ClassService classService;
    private final PassiveService passives;
    private final CooldownService cooldowns;
    private final CrazyEliteService crazy;
    private final SoulService souls;
    private final CombatModeService modeService;
    private final TrainingDummyService dummyService;
    private final CombatConfig config;
    private CombatTreeGui treeGui;
    private CombatTreeService treeService;
    private ComboMacroService macroService;
    private RuneTreeBridge runeTreeBridge;
    private CombatEquipmentProvider equipmentProvider;

    public void setEquipmentProvider(CombatEquipmentProvider equipmentProvider) {
        this.equipmentProvider = equipmentProvider;
    }

    public CombatGui(
            PlayerCombatStore store,
            SkillItemFactory itemFactory,
            CombatStatsService statsService,
            ClassService classService,
            PassiveService passives,
            CooldownService cooldowns,
            CrazyEliteService crazy,
            SoulService souls,
            CombatModeService modeService,
            TrainingDummyService dummyService,
            CombatConfig config) {
        this.store = store;
        this.itemFactory = itemFactory;
        this.statsService = statsService;
        this.classService = classService;
        this.passives = passives;
        this.cooldowns = cooldowns;
        this.crazy = crazy;
        this.souls = souls;
        this.modeService = modeService;
        this.dummyService = dummyService;
        this.config = config;
    }

    public void setTreeGui(CombatTreeGui treeGui) {
        this.treeGui = treeGui;
    }

    public void setTreeService(CombatTreeService treeService) {
        this.treeService = treeService;
    }

    public void setMacroService(ComboMacroService macroService) {
        this.macroService = macroService;
    }

    public void setRuneTreeBridge(RuneTreeBridge runeTreeBridge) {
        this.runeTreeBridge = runeTreeBridge;
    }

    public void openHub(Player player) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.HUB);
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("戦闘ハブ"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);

        CombatPlayer data = store.getOrCreate(player);
        CombatStats stats = statsService.stats(player);
        String jobName = data.job() == null ? "未選択" : data.job().display();
        Material jobIcon = data.job() == null ? Material.CROSSBOW : data.job().icon();
        CombatMode mode = data.mode();
        int paperCount = statsService.countPaperSkills(player);

        inventory.setItem(
                10,
                GuiUtil.item(
                        jobIcon,
                        "ジョブ選択: " + jobName,
                        List.of("現在の戦闘ジョブ: " + jobName, "クリックでジョブ選択を開く"),
                        "hub:class"));
        inventory.setItem(
                11,
                GuiUtil.item(
                        mode == CombatMode.COMBAT ? Material.DIAMOND_SWORD : Material.FEATHER,
                        "モード切替: " + mode.display(),
                        List.of(
                                mode == CombatMode.COMBAT
                                        ? "現在: 戦闘モード（スキル/回避/重撃）"
                                        : "現在: 生活モード（通常操作）",
                                "戦闘外は即時、戦闘中は3秒CD",
                                "クリックで切り替え"),
                        "hub:mode"));
        inventory.setItem(
                12,
                GuiUtil.item(
                        Material.CHEST,
                        "仮想ロードアウト（6枠）",
                        List.of(
                                "仮想倉庫スキル: " + data.storage().size() + "個",
                                "同名スキルは最高レア自動優先",
                                "クリックで装備を編集"),
                        "hub:loadout"));
        inventory.setItem(
                13,
                GuiUtil.item(
                        Material.ANVIL,
                        "スキル鍛冶",
                        List.of(
                                "狩人の証: " + data.proofs(),
                                "強化・進化・分解・保護",
                                "クリックで開く"),
                        "forge:open"));
        List<String> passiveLore;
        if (treeService != null) {
            int combatSp = treeService.combatPoolAvailableSp(player.getUniqueId());
            int lifeSp = treeService.lifePoolAvailableSp(player.getUniqueId());
            int jobSp = data.job() == null ? 0 : treeService.jobPoolAvailableSp(player.getUniqueId(), data.job());
            passiveLore =
                    List.of(
                            "戦闘SP: " + combatSp + " / 生活SP: " + lifeSp,
                            (data.job() == null ? "職SP: -" : data.job().display() + "SP: " + jobSp),
                            "クリックで開く");
        } else {
            passiveLore =
                    List.of(
                            "残りSP: " + data.passivePoints(),
                            "習得済み: " + data.passives().size() + "/" + CombatPassiveTree.all().size(),
                            "クリックで開く");
        }
        inventory.setItem(
                14,
                GuiUtil.item(
                        Material.ENCHANTED_BOOK,
                        "ルーン / パッシブツリー",
                        passiveLore,
                        "hub:passives"));

        List<String> statLore = new ArrayList<>();
        statLore.add(
                String.format(
                        Locale.ROOT,
                        "武器基礎値: %.1f / ソウル: %d/%d",
                        WeaponPowerMath.weaponBase(player),
                        souls.souls(player),
                        souls.cap(player)));
        boolean hasSniper = passives.has(player, PassiveService.SNIPER);
        boolean hasVanguard = passives.has(player, PassiveService.VANGUARD);
        int elemPct = stats.elementDamagePercent() + (passives.has(player, PassiveService.BERSERK) ? 18 : 0);
        statLore.add(
                "与ダメ +"
                        + stats.damagePercent()
                        + "% / スキル +"
                        + stats.skillDamagePercent()
                        + "% / 属性 +"
                        + elemPct
                        + "%");
        statLore.add(
                "ソウルダメ +"
                        + stats.soulDamagePercent()
                        + "% / 精英ダメ +"
                        + stats.eliteDamagePercent()
                        + "%");
        double critChance =
                config.critBasePercent()
                        + stats.critChancePercent()
                        + (passives.has(player, PassiveService.CRIT) ? 6.0 : 0.0);
        double critDmg =
                config.critDamageBasePercent()
                        + stats.critDamagePercent()
                        + (hasSniper ? 25.0 : 0.0);
        statLore.add(
                String.format(
                        Locale.ROOT,
                        "クリ率 %.0f%% / クリダメ %.0f%%",
                        critChance,
                        critDmg));
        int cdPct =
                Math.min(
                        config.globalCooldownCapPercent(),
                        stats.cooldownPercent(config.globalCooldownCapPercent())
                                + (passives.has(player, PassiveService.BARRAGE) ? 10 : 0));
        int castPct =
                Math.min(
                        50,
                        stats.castSpeedPercent() + (passives.has(player, PassiveService.QUICK) ? 8 : 0));
        statLore.add("全体CD -" + cdPct + "% / 詠唱短縮 -" + castPct + "%");
        statLore.add(
                String.format(
                        Locale.ROOT,
                        "射程 +%.1fm / 範囲 +%.1fm",
                        stats.effectiveSkillRangeBonus() + (hasSniper ? 3.0 : 0.0),
                        stats.effectiveAoeBonus()));
        int hpPct = stats.maxHealthPercent() + (hasVanguard ? 15 : 0);
        int movePct = stats.moveSpeedPercent() + (passives.has(player, PassiveService.AGILITY) ? 8 : 0);
        int drPct = Math.min(80, stats.damageReductionPercent() + (hasVanguard ? 8 : 0));
        int ccPct = Math.min(75, stats.effectiveCcResistPercent() + (hasVanguard ? 15 : 0));
        statLore.add("最大HP +" + hpPct + "% / 移動 +" + movePct + "% / 軽減 " + drPct + "%");
        statLore.add("回復力 +" + stats.healingPercent() + "% / 状態異常耐性 -" + ccPct + "%");
        inventory.setItem(
                16, GuiUtil.item(Material.SPYGLASS, "ステータス要約", statLore, ""));

        inventory.setItem(
                28,
                GuiUtil.item(
                        paperCount > 0 ? Material.PAPER : Material.MAP,
                        "紙スキルを仮想倉庫へ取込 (" + paperCount + ")",
                        List.of(
                                "インベントリの紙スキルをすべて",
                                "安全な仮想ストレージへ収納します",
                                "クリックで取り込み"),
                        "hub:migrate"));
        inventory.setItem(
                29,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "最適スキルを自動装備",
                        List.of("進化・高レア優先で6枠を自動編成"),
                        "hub:autoequip"));
        long dummyPriceMinor = config == null ? 0L : config.dummyPriceMinor();
        inventory.setItem(
                30,
                GuiUtil.item(
                        Material.ARMOR_STAND,
                        "訓練かかしを購入（見積発行）"
                                + (dummyPriceMinor > 0 ? " " + (dummyPriceMinor / 100L) + " C" : ""),
                        List.of(
                                "地面に置いてDPS・累計・最大単発を計測",
                                "1人2体まで設置可能（武器屋ガルド解放が必要）",
                                "クリックで見積を発行し、チャットで確定してください",
                                "決済後は /fugu claim で受け取り"),
                        "hub:dummy"));
        inventory.setItem(
                31,
                GuiUtil.item(
                        Material.REPEATER,
                        "コンボマクロ設定",
                        List.of(
                                "Cキーで順番発動（最大5枠）",
                                "現在: " + formatMacro(data.effectiveMacro()),
                                "クリックで編集"),
                        "hub:macro"));
        inventory.setItem(
                32,
                GuiUtil.item(
                        Material.ROTTEN_FLESH,
                        "強化イカれモブ情報",
                        List.of(crazy.describe(), "クリックで詳細を開く"),
                        "hub:elite"));
        inventory.setItem(
                49,
                GuiUtil.item(Material.BARRIER, "閉じる", List.of("メニューを閉じる"), "hub:close"));
        player.openInventory(inventory);
    }

    private static final int[] CLASS_SLOTS = {10, 11, 12, 14, 15, 16};

    public void openClass(Player player) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.CLASS);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("戦闘ジョブ"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        CombatJob currentJob = store.getOrCreate(player).job();
        List<CombatJob> jobs = CombatJob.all();
        for (int i = 0; i < Math.min(CLASS_SLOTS.length, jobs.size()); i++) {
            CombatJob job = jobs.get(i);
            boolean selected = job == currentJob;
            inventory.setItem(
                    CLASS_SLOTS[i],
                    GuiUtil.item(
                            job.icon(),
                            job.display() + (selected ? " §a✓" : ""),
                            List.of(
                                    job.weapons(),
                                    job.roleSummary(),
                                    "スキル: 8種（スターター4種自動付与）",
                                    "",
                                    "クリックで選択"),
                            "class:" + job.id()));
        }
        inventory.setItem(
                26,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "戻る（戦闘ハブへ）",
                        List.of("/combat メニューへ戻る"),
                        "hub:open"));
        player.openInventory(inventory);
    }

    public void openLoadout(Player player) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.LOADOUT);
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("ロードアウト"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        for (int slot = 0; slot < 6; slot++) {
            String skillId = data.loadout().get(slot);
            int guiSlot = 10 + slot;
            if (skillId == null || skillId.isBlank()) {
                inventory.setItem(
                        guiSlot,
                        GuiUtil.item(
                                Material.GRAY_DYE,
                                "空きスロット " + (slot + 1),
                                List.of("下の所持スキルをクリックで割り当て"),
                                "loadout:clear:" + slot));
                continue;
            }
            Optional<SkillDefinition> definition = CombatSkills.byId(skillId);
            if (definition.isEmpty()) {
                continue;
            }
            Optional<SkillItem> item = statsService.resolveSlot(player, slot);
            inventory.setItem(
                    guiSlot,
                    GuiUtil.item(
                            definition.get().ultimate() ? Material.NETHER_STAR : Material.PAPER,
                            "[" + (slot + 1) + "] " + displayName(item.orElse(null), definition.get()),
                            loadoutLore(player, definition.get(), item.orElse(null)),
                            "loadout:clear:" + slot));
        }

        CombatJob activeJob = data.job();
        int index = 28;
        Map<String, CombatStatsService.SkillEntry> bestBySkill = new LinkedHashMap<>();
        for (CombatStatsService.SkillEntry entry : statsService.allEntries(player)) {
            String id = entry.item().skillId();
            if (activeJob != null) {
                Optional<SkillDefinition> def = CombatSkills.byId(id);
                if (def.isEmpty() || !def.get().jobId().equals(activeJob.id())) {
                    continue;
                }
            }
            CombatStatsService.SkillEntry prev = bestBySkill.get(id);
            if (prev == null || StoredSkill.score(entry.item()) > StoredSkill.score(prev.item())) {
                bestBySkill.put(id, entry);
            }
        }
        for (CombatStatsService.SkillEntry entry : bestBySkill.values()) {
            if (index >= 44) {
                break;
            }
            Optional<SkillDefinition> definition = CombatSkills.byId(entry.item().skillId());
            if (definition.isEmpty()) {
                continue;
            }
            String action =
                    entry.virtual()
                            ? "loadout:assign-uid:" + entry.uid()
                            : "loadout:assign:" + entry.item().skillId();
            inventory.setItem(
                    index++,
                    GuiUtil.item(
                            definition.get().ultimate() ? Material.NETHER_STAR : Material.PAPER,
                            "所持: "
                                    + displayName(entry.item(), definition.get())
                                    + " Lv."
                                    + entry.item().level(),
                            ownedLore(entry, definition.get()),
                            action));
        }
        inventory.setItem(
                49,
                GuiUtil.item(
                        Material.ANVIL,
                        "スキル鍛冶",
                        List.of("狩人の証で強化・進化", "分解して証を集める"),
                        "forge:open"));
        inventory.setItem(
                50,
                GuiUtil.item(
                        Material.EMERALD,
                        "最適自動装備",
                        List.of("最高レアを自動セット"),
                        "loadout:autoequip"));
        inventory.setItem(
                53,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "戻る（戦闘ハブへ）",
                        List.of("/combat メニューへ戻る"),
                        "hub:open"));
        player.openInventory(inventory);
    }

    public void openPassives(Player player) {
        if (runeTreeBridge != null && runeTreeBridge.openTree(player, "combat")) {
            return;
        }
        if (treeGui != null) {
            treeGui.open(player);
            return;
        }
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.PASSIVES);
        int points = classService.points(player);
        Inventory inventory =
                Bukkit.createInventory(holder, 27, Component.text("パッシブ (ポイント: " + points + ")"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        int slot = 11;
        for (PassiveDef def : PASSIVES) {
            boolean unlocked = passives.has(player, def.id());
            List<String> lore = new ArrayList<>();
            lore.add(def.description());
            lore.add("");
            lore.add(unlocked ? "取得済み" : "クリックで1ポイント消費");
            inventory.setItem(
                    slot++,
                    GuiUtil.item(
                            def.material(),
                            def.name() + (unlocked ? " ✓" : ""),
                            lore,
                            "passive:" + def.id()));
        }
        inventory.setItem(
                26,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "戻る（戦闘ハブへ）",
                        List.of("/combat メニューへ戻る"),
                        "hub:open"));
        player.openInventory(inventory);
    }

    public void openElite(Player player) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.ELITE);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("強化イカれモブ"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        inventory.setItem(
                4,
                GuiUtil.item(
                        Material.BOOK,
                        "強化イカれモブ",
                        List.of(
                                crazy.describe(),
                                "",
                                "自然湧きのイカれモブが対象。",
                                "ボスバーや専用アリーナはありません。",
                                "報酬は参加者ごとに配布。"),
                        ""));
        boolean admin = player.hasPermission("fugu.combat.admin");
        inventory.setItem(
                13,
                GuiUtil.item(
                        admin ? Material.ROTTEN_FLESH : Material.BARRIER,
                        "テスト湧き",
                        List.of(admin ? "強化イカれモブを1体出す" : "OPのみ"),
                        admin ? "elite:spawn" : ""));
        inventory.setItem(
                22,
                GuiUtil.item(
                        Material.PAPER,
                        "報酬",
                        List.of(
                                "コイン 20〜40",
                                "スキルアイテム 12%（仮想倉庫へ直送）",
                                "エリート5% / ボス10%でUlt抽選"),
                        ""));
        inventory.setItem(
                26,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "戻る（戦闘ハブへ）",
                        List.of("/combat メニューへ戻る"),
                        "hub:open"));
        player.openInventory(inventory);
    }

    public void openMacro(Player player) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.MACRO);
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("コンボマクロ設定"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);

        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        List<Integer> custom = data.macro();
        List<Integer> effective = data.effectiveMacro();
        inventory.setItem(
                4,
                GuiUtil.item(
                        Material.BOOK,
                        "現在のマクロ: " + formatMacro(effective),
                        List.of(
                                custom.isEmpty() ? "状態: デフォルト [3, 1, 2]" : "状態: カスタム設定",
                                "最大5枠 / 8tick間隔で1回発動",
                                "下の装備スロット1〜6クリックで末尾追加"),
                        ""));

        for (int i = 0; i < ComboMacroService.MAX_STEPS; i++) {
            int guiSlot = 11 + i;
            if (i < custom.size()) {
                int slotIndex = custom.get(i);
                String skillName = slotDisplayName(player, data, slotIndex);
                inventory.setItem(
                        guiSlot,
                        GuiUtil.item(
                                Material.EMERALD,
                                "順序 " + (i + 1) + ": スロット " + (slotIndex + 1),
                                List.of("スキル: " + skillName, "クリックでこの枠を削除"),
                                "macro:remove:" + i));
            } else {
                String hint =
                        custom.isEmpty() && i < effective.size()
                                ? "既定: スロット " + (effective.get(i) + 1) + " (" + slotDisplayName(player, data, effective.get(i)) + ")"
                                : "空き枠（下の1〜6をクリックで追加）";
                inventory.setItem(
                        guiSlot,
                        GuiUtil.item(
                                Material.GRAY_DYE,
                                "枠 " + (i + 1),
                                List.of(hint),
                                ""));
            }
        }

        for (int slot = 0; slot < 6; slot++) {
            String skillId = data.loadout().get(slot);
            String skillName = slotDisplayName(player, data, slot);
            boolean assigned = skillId != null && !skillId.isBlank();
            inventory.setItem(
                    28 + slot,
                    GuiUtil.item(
                            assigned ? Material.PAPER : Material.LIGHT_GRAY_DYE,
                            "スロット " + (slot + 1) + ": " + skillName,
                            List.of("クリックでマクロ末尾に追加", "(最大" + ComboMacroService.MAX_STEPS + "枠)"),
                            "macro:add:" + slot));
        }

        inventory.setItem(
                47,
                GuiUtil.item(
                        Material.BARRIER,
                        "クリア",
                        List.of("カスタム順をリセット（未設定時は [3,1,2]）"),
                        "macro:clear"));
        inventory.setItem(
                48,
                GuiUtil.item(
                        Material.COMPASS,
                        "デフォルト [3,1,2] 復元",
                        List.of("初期コンボ順 [3, 1, 2] をセット"),
                        "macro:default"));
        inventory.setItem(
                50,
                GuiUtil.item(
                        Material.LIME_CONCRETE,
                        "テスト実行",
                        List.of("戦闘モード中に現在のマクロを1回実行"),
                        "macro:run"));
        inventory.setItem(
                53,
                GuiUtil.item(
                        Material.NETHER_STAR,
                        "戻る（戦闘ハブへ）",
                        List.of("/combat メニューへ戻る"),
                        "hub:open"));
        player.openInventory(inventory);
    }

    private boolean rejectIfStoreDegraded(Player player) {
        if (player == null) {
            return true;
        }
        if (!store.ensureHealthy()) {
            player.sendMessage("§c現在戦闘データの保護モード中のため変更できません。管理者に連絡してください。");
            return true;
        }
        return false;
    }

    public void handleClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof CombatGuiHolder)) {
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
        switch (action) {
            case "hub:open" -> openHub(player);
            case "hub:close" -> player.closeInventory();
            case "hub:class" -> openClass(player);
            case "hub:loadout" -> openLoadout(player);
            case "hub:passives" -> openPassives(player);
            case "hub:macro" -> openMacro(player);
            case "hub:elite" -> openElite(player);
            case "hub:mode" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                modeService.toggleMode(player);
                openHub(player);
            }
            case "hub:migrate" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                int migrated = statsService.migratePaperSkills(player);
                passives.apply(player);
                player.sendMessage(
                        migrated > 0
                                ? "§a紙スキル " + migrated + "個を仮想倉庫へ取り込みました"
                                : "§eインベントリに取り込める紙スキルがありません");
                openHub(player);
            }
            case "hub:autoequip" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                int equipped = statsService.autoEquipBest(player);
                passives.apply(player);
                player.sendMessage("§a最適スキル " + equipped + "枠を自動装備しました");
                openHub(player);
            }
            case "loadout:autoequip" -> {
                if (rejectIfStoreDegraded(player)) {
                    return;
                }
                int equipped = statsService.autoEquipBest(player);
                passives.apply(player);
                player.sendMessage("§a最適スキル " + equipped + "枠を自動装備しました");
                openLoadout(player);
            }
            case "hub:dummy" -> {
                // B-238 two-step purchase: the GUI click issues the durable quote (Step 1);
                // confirmation happens via /combat dummy confirm <quoteId> (Step 2).
                player.closeInventory();
                if (equipmentProvider == null) {
                    player.sendMessage("§c共通購入サービスが利用できません");
                    return;
                }
                equipmentProvider.requestDummyQuoteFromCommand(player);
            }
            case "forge:open" -> {
                player.closeInventory();
                player.performCommand("skillforge");
            }
            case "elite:spawn" -> {
                if (!player.hasPermission("fugu.combat.admin")) {
                    player.sendMessage("§cOPのみ");
                    return;
                }
                crazy.spawnTest(player);
                player.closeInventory();
            }
            default -> {
                if (action.startsWith("class:")) {
                    CombatJob.fromId(action.substring("class:".length()))
                            .ifPresent(
                                    job -> {
                                        classService.select(player, job);
                                        openHub(player);
                                    });
                } else if (action.startsWith("passive:")) {
                    classService.unlock(player, action.substring("passive:".length()));
                    openPassives(player);
                } else if (action.startsWith("loadout:assign-uid:")) {
                    if (rejectIfStoreDegraded(player)) {
                        return;
                    }
                    assignUid(player, action.substring("loadout:assign-uid:".length()));
                    openLoadout(player);
                } else if (action.startsWith("loadout:assign:")) {
                    if (rejectIfStoreDegraded(player)) {
                        return;
                    }
                    assign(player, action.substring("loadout:assign:".length()));
                    openLoadout(player);
                } else if (action.startsWith("loadout:clear:")) {
                    if (rejectIfStoreDegraded(player)) {
                        return;
                    }
                    clearSlot(player, action.substring("loadout:clear:".length()));
                    openLoadout(player);
                } else if ("macro:clear".equals(action)) {
                    if (rejectIfStoreDegraded(player)) {
                        return;
                    }
                    CombatPlayer data = store.getOrCreate(player);
                    data.macro(List.of());
                    store.save(data);
                    player.sendMessage("§eマクロ設定をクリアしました（実行時はデフォルト [3, 1, 2]）");
                    openMacro(player);
                } else if ("macro:default".equals(action)) {
                    if (rejectIfStoreDegraded(player)) {
                        return;
                    }
                    CombatPlayer data = store.getOrCreate(player);
                    data.macro(ComboMacroService.DEFAULT_SEQUENCE);
                    store.save(data);
                    player.sendMessage("§aデフォルトマクロ [3, 1, 2] を復元しました");
                    openMacro(player);
                } else if ("macro:run".equals(action)) {
                    player.closeInventory();
                    if (macroService != null) {
                        macroService.trigger(player);
                    }
                } else if (action.startsWith("macro:add:")) {
                    if (rejectIfStoreDegraded(player)) {
                        return;
                    }
                    appendMacroSlot(player, action.substring("macro:add:".length()));
                    openMacro(player);
                } else if (action.startsWith("macro:remove:")) {
                    if (rejectIfStoreDegraded(player)) {
                        return;
                    }
                    removeMacroIndex(player, action.substring("macro:remove:".length()));
                    openMacro(player);
                }
            }
        }
    }

    private void appendMacroSlot(Player player, String rawSlot) {
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        try {
            int slot = Integer.parseInt(rawSlot);
            if (slot < 0 || slot > 5) {
                return;
            }
            CombatPlayer data = store.getOrCreate(player);
            List<Integer> next = new ArrayList<>(data.macro());
            if (next.size() >= ComboMacroService.MAX_STEPS) {
                player.sendMessage("§cマクロは最大" + ComboMacroService.MAX_STEPS + "枠までです");
                return;
            }
            next.add(slot);
            data.macro(next);
            store.save(data);
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    private void removeMacroIndex(Player player, String rawIndex) {
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        try {
            int index = Integer.parseInt(rawIndex);
            CombatPlayer data = store.getOrCreate(player);
            List<Integer> next = new ArrayList<>(data.macro());
            if (index >= 0 && index < next.size()) {
                next.remove(index);
                data.macro(next);
                store.save(data);
            }
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    private String slotDisplayName(Player player, CombatPlayer data, int slot) {
        data.ensureLoadout();
        String skillId = data.loadout().get(slot);
        if (skillId == null || skillId.isBlank()) {
            return "空き";
        }
        Optional<SkillDefinition> def = CombatSkills.byId(skillId);
        if (def.isEmpty()) {
            return skillId;
        }
        Optional<SkillItem> item = statsService.resolveSlot(player, slot);
        return displayName(item.orElse(null), def.get());
    }

    private static String formatMacro(List<Integer> slots) {
        if (slots == null || slots.isEmpty()) {
            return "未設定";
        }
        List<String> parts = new ArrayList<>(slots.size());
        for (Integer s : slots) {
            if (s != null) {
                parts.add(String.valueOf(s + 1));
            }
        }
        return "[" + String.join(", ", parts) + "]";
    }

    private void assignUid(Player player, String uid) {
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        StoredSkill stored = data.findSkill(uid);
        if (stored == null) {
            player.sendMessage("§c仮想倉庫にそのスキルが見つかりません");
            return;
        }
        String skillId = stored.item().skillId();
        if (!isSkillAllowedForJob(player, data, skillId)) {
            return;
        }
        data.ensureLoadout();
        int targetSlot = findEmptyOrExistingSlot(data, skillId);
        if (targetSlot < 0) {
            player.sendMessage("§e空きスロットがありません。先に外してください。");
            return;
        }
        clearDuplicateSkillSlots(data, skillId, targetSlot);
        data.setLoadoutBinding(targetSlot, skillId, stored.uid());
        passives.apply(player);
        store.save(data);
        player.sendMessage("§aスロット " + (targetSlot + 1) + " にセット: " + skillId);
    }

    private void assign(Player player, String skillId) {
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        if (skillId == null || skillId.isBlank()) {
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        if (!isSkillAllowedForJob(player, data, skillId)) {
            return;
        }
        if (!statsService.owns(player, skillId)) {
            player.sendMessage("§cそのスキルを所持していません");
            return;
        }
        data.ensureLoadout();
        int targetSlot = findEmptyOrExistingSlot(data, skillId);
        if (targetSlot < 0) {
            player.sendMessage("§e空きスロットがありません。先に外してください。");
            return;
        }
        clearDuplicateSkillSlots(data, skillId, targetSlot);
        String uid = resolveBestUidOrEmptyIfPaperBetter(player, data, skillId);
        data.setLoadoutBinding(targetSlot, skillId, uid);
        passives.apply(player);
        store.save(data);
        player.sendMessage("§aスロット " + (targetSlot + 1) + " にセット: " + skillId);
    }

    /** Explicit slot binding for commands and live tests. */
    public boolean setLoadoutSlot(Player player, int slot, String skillId) {
        if (player == null || slot < 0 || slot >= 6) {
            return false;
        }
        if (rejectIfStoreDegraded(player)) {
            return false;
        }
        String value = skillId == null ? "" : skillId.trim();
        CombatPlayer data = store.getOrCreate(player);
        if (!value.isBlank()) {
            if (!isSkillAllowedForJob(player, data, value)) {
                return false;
            }
            if (!statsService.owns(player, value)) {
                player.sendMessage("§cそのスキルを持っていません");
                return false;
            }
        }
        data.ensureLoadout();
        if (!value.isBlank()) {
            clearDuplicateSkillSlots(data, value, slot);
        }
        String uid = value.isBlank() ? "" : resolveBestUidOrEmptyIfPaperBetter(player, data, value);
        data.setLoadoutBinding(slot, value, uid);
        passives.apply(player);
        store.save(data);
        player.sendMessage(
                "§aスロット " + (slot + 1) + " = " + (value.isBlank() ? "空" : value));
        return true;
    }

    private static boolean isSkillAllowedForJob(Player player, CombatPlayer data, String skillId) {
        CombatJob activeJob = data.job();
        if (activeJob == null) {
            return true;
        }
        Optional<SkillDefinition> def = CombatSkills.byId(skillId);
        if (def.isEmpty()) {
            player.sendMessage("§c未知のスキルです: " + skillId);
            return false;
        }
        if (!def.get().jobId().equals(activeJob.id())) {
            String skillJob = CombatSkills.jobOf(skillId).map(CombatJob::display).orElse(def.get().jobId());
            player.sendMessage(
                    "§c現在のジョブ（"
                            + activeJob.display()
                            + "）では他ジョブ（"
                            + skillJob
                            + "）のスキルは装備できません");
            return false;
        }
        return true;
    }

    private String resolveBestUidOrEmptyIfPaperBetter(Player player, CombatPlayer data, String skillId) {
        StoredSkill bestStored = data.bestSkill(skillId);
        Optional<SkillItem> bestAny = statsService.findBestSkill(player, skillId);
        if (bestAny.isPresent()
                && (bestStored == null || StoredSkill.score(bestAny.get()) > StoredSkill.score(bestStored.item()))) {
            return "";
        }
        return bestStored == null ? "" : bestStored.uid();
    }

    private static int findEmptyOrExistingSlot(CombatPlayer data, String skillId) {
        for (int slot = 0; slot < 6; slot++) {
            if (skillId.equals(data.loadout().get(slot))) {
                return slot;
            }
        }
        for (int slot = 0; slot < 6; slot++) {
            if (data.loadout().get(slot).isBlank()) {
                return slot;
            }
        }
        return -1;
    }

    private static void clearDuplicateSkillSlots(CombatPlayer data, String skillId, int keepSlot) {
        for (int s = 0; s < 6; s++) {
            if (s != keepSlot && skillId.equals(data.loadout().get(s))) {
                data.setLoadoutBinding(s, "", "");
            }
        }
    }

    private void clearSlot(Player player, String rawSlot) {
        if (rejectIfStoreDegraded(player)) {
            return;
        }
        try {
            int slot = Integer.parseInt(rawSlot);
            CombatPlayer data = store.getOrCreate(player);
            data.setLoadoutBinding(slot, "", "");
            passives.apply(player);
            store.save(data);
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    private String displayName(SkillItem item, SkillDefinition definition) {
        if (item != null && item.evolved()) {
            String evolved = CombatEvolutions.name(item.skillId());
            if (evolved != null) {
                return evolved;
            }
        }
        return definition.name();
    }

    private List<String> loadoutLore(Player player, SkillDefinition definition, SkillItem item) {
        List<String> lore = new ArrayList<>();
        ElementType element = ElementType.forSkill(definition.id(), item != null && item.evolved());
        lore.add("属性: " + (element != null ? element.display() : definition.element()));
        if (item != null) {
            lore.add("レアリティ: " + item.rarity().display() + " / Lv." + item.level());
            if (item.evolved()) {
                lore.add("進化: " + definition.name() + " → " + displayName(item, definition));
            }
            for (Map.Entry<StatKey, Integer> entry : item.stats().entrySet()) {
                lore.add(entry.getKey().display() + " +" + entry.getValue() + (entry.getKey().flat() ? "" : "%"));
            }
        }
        long remaining = cooldowns.remainingMillis(player.getUniqueId(), definition.id());
        lore.add(remaining <= 0 ? "CD: 準備OK" : "CD: " + String.format(Locale.ROOT, "%.1fs", remaining / 1000.0));
        lore.add("");
        lore.add("クリックで外す");
        return lore;
    }

    private List<String> ownedLore(CombatStatsService.SkillEntry entry, SkillDefinition definition) {
        SkillItem item = entry.item();
        List<String> lore = new ArrayList<>();
        lore.add(entry.virtual() ? (entry.locked() ? "仮想倉庫 [保護中]" : "仮想倉庫") : "所持品（紙）");
        ElementType element = ElementType.forSkill(item.skillId(), item.evolved());
        lore.add("属性: " + (element != null ? element.display() : definition.element()));
        lore.add("レアリティ: " + item.rarity().display() + " / Lv." + item.level());
        if (item.evolved()) {
            lore.add("進化: " + definition.name() + " → " + displayName(item, definition));
        }
        String unique = UniqueEffects.text(item.skillId(), item.uniqueTier());
        if (!unique.isBlank()) {
            lore.add(unique);
        }
        for (Map.Entry<StatKey, Integer> stat : item.stats().entrySet()) {
            lore.add(stat.getKey().display() + " +" + stat.getValue() + (stat.getKey().flat() ? "" : "%"));
        }
        lore.add("");
        lore.add("クリックで空きスロットにセット");
        return lore;
    }

    private record PassiveDef(String id, String name, Material material, String description) {}

    private static final List<PassiveDef> PASSIVES =
            List.of(
                    new PassiveDef(PassiveService.QUICK, "迅速", Material.SUGAR, "攻撃速度 +10%"),
                    new PassiveDef(PassiveService.CRIT, "急所", Material.ARROW, "スキルクリ率 +5%"),
                    new PassiveDef(PassiveService.MARK, "狩人の印", Material.TARGET, "マーク敵与ダメ +10%"),
                    new PassiveDef(PassiveService.COMBO, "連撃", Material.IRON_SWORD, "3連コンボ3段目 +15%"),
                    new PassiveDef(PassiveService.RANGED, "遠距離の達人", Material.CROSSBOW, "クロスボウ与ダメ +10%"));
}
