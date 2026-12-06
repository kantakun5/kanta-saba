package dev.fugu.combat;

import dev.fugu.combat.core.CombatJob;
import dev.fugu.combat.core.CombatPlayer;
import dev.fugu.combat.core.HunterEvolutions;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import org.bukkit.plugin.Plugin;

/** GUI-centric class/loadout/passive/elite menus. */
public final class CombatGui {
    private static final int LOADOUT_PAGE_SIZE = 16;

    private final Plugin plugin;
    private final PlayerCombatStore store;
    private final SkillItemFactory itemFactory;
    private final CombatStatsService statsService;
    private final ClassService classService;
    private final PassiveService passives;
    private final CooldownService cooldowns;
    private final CrazyEliteService crazy;

    public CombatGui(
            PlayerCombatStore store,
            SkillItemFactory itemFactory,
            CombatStatsService statsService,
            ClassService classService,
            PassiveService passives,
            CooldownService cooldowns,
            CrazyEliteService crazy) {
        this(null, store, itemFactory, statsService, classService, passives, cooldowns, crazy);
    }

    public CombatGui(
            Plugin plugin,
            PlayerCombatStore store,
            SkillItemFactory itemFactory,
            CombatStatsService statsService,
            ClassService classService,
            PassiveService passives,
            CooldownService cooldowns,
            CrazyEliteService crazy) {
        this.plugin = plugin;
        this.store = store;
        this.itemFactory = itemFactory;
        this.statsService = statsService;
        this.classService = classService;
        this.passives = passives;
        this.cooldowns = cooldowns;
        this.crazy = crazy;
    }

    public void openClass(Player player) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.CLASS);
        Inventory inventory = Bukkit.createInventory(holder, 27, Component.text("戦闘ジョブ"));
        holder.inventory(inventory);
        GuiUtil.filler(inventory, Material.BLACK_STAINED_GLASS_PANE);
        inventory.setItem(
                13,
                GuiUtil.item(
                        Material.CROSSBOW,
                        "ハンター",
                        List.of(
                                "クロスボウ／剣",
                                "ソウル: キルで獲得",
                                "スキル: 8種から6枠を選択",
                                "",
                                "クリックで選択"),
                        "class:hunter"));
        inventory.setItem(
                11,
                GuiUtil.item(
                        Material.BARRIER,
                        "農家（準備中）",
                        List.of("P1では未実装"),
                        ""));
        inventory.setItem(
                15,
                GuiUtil.item(
                        Material.BARRIER,
                        "鉱夫（準備中）",
                        List.of("P1では未実装"),
                        ""));
        inventory.setItem(
                26,
                GuiUtil.item(
                        Material.ARROW,
                        "/menu へ戻る",
                        List.of("ふぐメニューを開きます"),
                        "hub:menu"));
        player.openInventory(inventory);
    }

    public void openLoadout(Player player) {
        CombatGuiHolder holder = new CombatGuiHolder(CombatGuiHolder.Type.LOADOUT);
        Inventory inventory = Bukkit.createInventory(holder, 54, Component.text("ロードアウト"));
        holder.inventory(inventory);
        fillLoadout(player, holder, inventory);
        player.openInventory(inventory);
    }

    private void fillLoadout(Player player, CombatGuiHolder holder, Inventory inventory) {
        inventory.clear();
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
            Optional<SkillDefinition> definition = HunterSkills.byId(skillId);
            if (definition.isEmpty()) {
                continue;
            }
            Optional<SkillItem> item = statsService.findItem(player, skillId).flatMap(itemFactory::read);
            inventory.setItem(
                    guiSlot,
                    GuiUtil.item(
                            definition.get().ultimate() ? Material.NETHER_STAR : Material.PAPER,
                            "[" + (slot + 1) + "] " + displayName(item.orElse(null), definition.get()),
                            loadoutLore(player, definition.get(), item.orElse(null)),
                            "loadout:clear:" + slot));
        }
        List<Map.Entry<String, SkillItem>> owned = new ArrayList<>(ownedSkills(player).entrySet());
        int totalPages = Math.max(1, (owned.size() + LOADOUT_PAGE_SIZE - 1) / LOADOUT_PAGE_SIZE);
        if (holder.page() >= totalPages) {
            holder.page(totalPages - 1);
        }
        int start = holder.page() * LOADOUT_PAGE_SIZE;
        int end = Math.min(owned.size(), start + LOADOUT_PAGE_SIZE);
        int index = 28;
        for (int i = start; i < end; i++) {
            Map.Entry<String, SkillItem> entry = owned.get(i);
            Optional<SkillDefinition> definition = HunterSkills.byId(entry.getKey());
            if (definition.isEmpty()) {
                continue;
            }
            inventory.setItem(
                    index++,
                    GuiUtil.item(
                            definition.get().ultimate() ? Material.NETHER_STAR : Material.PAPER,
                            "所持: " + displayName(entry.getValue(), definition.get()) + " Lv." + entry.getValue().level(),
                            ownedLore(entry.getValue(), definition.get(), holder.targetSlot()),
                            "loadout:assign:" + entry.getKey()));
        }
        if (holder.page() > 0) {
            inventory.setItem(
                    45,
                    GuiUtil.item(
                            Material.ARROW,
                            "前のページ (" + holder.page() + "/" + totalPages + ")",
                            List.of("クリックで前ページ"),
                            "loadout:page:prev"));
        }
        int targetSlot = holder.targetSlot();
        inventory.setItem(
                47,
                GuiUtil.item(
                        Material.COMPASS,
                        targetSlot < 0 ? "割当先: 空きスロット自動" : "割当先: スロット " + (targetSlot + 1),
                        List.of(
                                "クリックで切替（空き自動 → スロット 1〜6）",
                                "選択したスロットへ直接セットできます"),
                        "loadout:target:cycle"));
        inventory.setItem(
                49,
                GuiUtil.item(
                        Material.ANVIL,
                        "スキル鍛冶",
                        List.of("狩人の証で強化・進化", "分解して証を集める"),
                        "forge:open"));
        if (holder.page() + 1 < totalPages) {
            inventory.setItem(
                    51,
                    GuiUtil.item(
                            Material.ARROW,
                            "次のページ (" + (holder.page() + 2) + "/" + totalPages + ")",
                            List.of("クリックで次ページ"),
                            "loadout:page:next"));
        }
        inventory.setItem(
                53,
                GuiUtil.item(
                        Material.BARRIER,
                        "/menu へ戻る",
                        List.of("ふぐメニューを開きます"),
                        "hub:menu"));
    }

    public void openPassives(Player player) {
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
                        Material.ARROW,
                        "/menu へ戻る",
                        List.of("ふぐメニューを開きます"),
                        "hub:menu"));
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
                                "スキルアイテム 12%",
                                "インベントリ満杯なら郵便へ"),
                        ""));
        inventory.setItem(
                26,
                GuiUtil.item(
                        Material.ARROW,
                        "/menu へ戻る",
                        List.of("ふぐメニューを開きます"),
                        "hub:menu"));
        player.openInventory(inventory);
    }

    public void handleClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof CombatGuiHolder holder)) {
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
        if (action.equals("hub:menu")) {
            closeToHub(player);
            return;
        }
        if (action.equals("class:hunter")) {
            classService.select(player, CombatJob.HUNTER);
            player.closeInventory();
            return;
        }
        if (action.equals("forge:open")) {
            player.closeInventory();
            player.performCommand("skillforge");
            return;
        }
        if (action.startsWith("passive:")) {
            classService.unlock(player, action.substring("passive:".length()));
            openPassives(player);
            return;
        }
        if (action.equals("loadout:target:cycle")) {
            holder.targetSlot(nextTargetSlot(holder.targetSlot()));
            fillLoadout(player, holder, holder.getInventory());
            return;
        }
        if (action.equals("loadout:page:prev")) {
            holder.page(Math.max(0, holder.page() - 1));
            fillLoadout(player, holder, holder.getInventory());
            return;
        }
        if (action.equals("loadout:page:next")) {
            holder.page(holder.page() + 1);
            fillLoadout(player, holder, holder.getInventory());
            return;
        }
        if (action.startsWith("loadout:assign:")) {
            String skillId = action.substring("loadout:assign:".length());
            if (holder.targetSlot() >= 0 && holder.targetSlot() < 6) {
                setLoadoutSlot(player, holder.targetSlot(), skillId);
            } else {
                assign(player, skillId);
            }
            fillLoadout(player, holder, holder.getInventory());
            return;
        }
        if (action.startsWith("loadout:clear:")) {
            clearSlot(player, action.substring("loadout:clear:".length()));
            fillLoadout(player, holder, holder.getInventory());
            return;
        }
        if (action.equals("elite:spawn")) {
            if (!player.hasPermission("fugu.combat.admin")) {
                player.sendMessage("§cOPのみ");
                return;
            }
            crazy.spawnTest(player);
            player.closeInventory();
        }
    }

    static int nextTargetSlot(int current) {
        return current >= 5 ? -1 : current + 1;
    }

    private void closeToHub(Player player) {
        player.closeInventory();
        Plugin p = plugin != null ? plugin : Bukkit.getPluginManager().getPlugin("FuguCombat");
        if (p != null && p.isEnabled()) {
            try {
                Bukkit.getScheduler()
                        .runTask(
                                p,
                                () -> {
                                    if (player.isOnline()
                                            && Bukkit.getPluginManager().isPluginEnabled("FuguCommandHub")) {
                                        player.performCommand("menu");
                                    }
                                });
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void assign(Player player, String skillId) {
        if (skillId == null || skillId.isBlank()) {
            return;
        }
        if (!statsService.owns(player, skillId)) {
            player.sendMessage("§cそのスキルアイテムを持っていません");
            return;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        for (int slot = 0; slot < 6; slot++) {
            if (data.loadout().get(slot).isBlank()) {
                data.setLoadoutSlot(slot, skillId);
                passives.apply(player);
                store.save(data);
                player.sendMessage("§aスロット " + (slot + 1) + " にセット: " + skillId);
                return;
            }
        }
        player.sendMessage("§e空きスロットがありません。先に外してください。");
    }

    /** Explicit slot binding for commands and live tests. */
    public boolean setLoadoutSlot(Player player, int slot, String skillId) {
        if (player == null || slot < 0 || slot >= 6) {
            return false;
        }
        String value = skillId == null ? "" : skillId.trim();
        if (!value.isBlank() && !statsService.owns(player, value)) {
            player.sendMessage("§cそのスキルアイテムを持っていません");
            return false;
        }
        CombatPlayer data = store.getOrCreate(player);
        data.ensureLoadout();
        data.setLoadoutSlot(slot, value);
        passives.apply(player);
        store.save(data);
        player.sendMessage(
                "§aスロット " + (slot + 1) + " = " + (value.isBlank() ? "空" : value));
        return true;
    }

    private void clearSlot(Player player, String rawSlot) {
        try {
            int slot = Integer.parseInt(rawSlot);
            CombatPlayer data = store.getOrCreate(player);
            data.setLoadoutSlot(slot, "");
            passives.apply(player);
            store.save(data);
        } catch (NumberFormatException ignored) {
            // ignore
        }
    }

    private Map<String, SkillItem> ownedSkills(Player player) {
        Map<String, SkillItem> out = new LinkedHashMap<>();
        for (ItemStack stack : player.getInventory().getContents()) {
            itemFactory.read(stack).ifPresent(item -> out.putIfAbsent(item.skillId(), item));
        }
        return out;
    }

    private String displayName(SkillItem item, SkillDefinition definition) {
        if (item != null && item.evolved()) {
            String evolved = HunterEvolutions.name(item.skillId());
            if (evolved != null) {
                return evolved;
            }
        }
        return definition.name();
    }

    private List<String> loadoutLore(Player player, SkillDefinition definition, SkillItem item) {
        List<String> lore = new ArrayList<>();
        lore.add("属性: " + definition.element());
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
        lore.add(remaining <= 0 ? "CD: 準備OK" : "CD: " + String.format(java.util.Locale.ROOT, "%.1fs", remaining / 1000.0));
        lore.add("");
        lore.add("クリックで外す");
        return lore;
    }

    private List<String> ownedLore(SkillItem item, SkillDefinition definition, int targetSlot) {
        List<String> lore = new ArrayList<>();
        lore.add("属性: " + definition.element());
        lore.add("レアリティ: " + item.rarity().display() + " / Lv." + item.level());
        if (item.evolved()) {
            lore.add("進化: " + definition.name() + " → " + displayName(item, definition));
        }
        String unique = UniqueEffects.text(item.skillId(), item.uniqueTier());
        if (!unique.isBlank()) {
            lore.add(unique);
        }
        for (Map.Entry<StatKey, Integer> entry : item.stats().entrySet()) {
            lore.add(entry.getKey().display() + " +" + entry.getValue() + (entry.getKey().flat() ? "" : "%"));
        }
        lore.add("");
        lore.add(targetSlot < 0 ? "クリックで空きスロットにセット" : "クリックでスロット " + (targetSlot + 1) + " に直接セット");
        return lore;
    }

    private record PassiveDef(String id, String name, Material material, String description) {}

    private static final List<PassiveDef> PASSIVES =
            List.of(
                    new PassiveDef(PassiveService.QUICK, "迅速", Material.SUGAR, "攻撃速度 +10%"),
                    new PassiveDef(PassiveService.CRIT, "急所", Material.ARROW, "スキルクリ率 +5%"),
                    new PassiveDef(PassiveService.MARK, "狩人の印", Material.TARGET, "マーク与ダメ +10%"),
                    new PassiveDef(PassiveService.COMBO, "連撃", Material.IRON_SWORD, "3連コンボ3段目 +15%"),
                    new PassiveDef(PassiveService.RANGED, "遠距離の達人", Material.CROSSBOW, "クロスボウ与ダメ +10%"));
}
