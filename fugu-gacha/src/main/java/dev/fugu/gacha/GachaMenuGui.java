package dev.fugu.gacha;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** /gacha with no args — click hub for pull / buy / claim / odds / pity / casino. */
public final class GachaMenuGui {
    public static final Component TITLE =
            Component.text("ガチャ", NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.BOLD, true);

    enum Page {
        MAIN,
        ODDS,
        PITY,
        SLOT_ODDS
    }

    static final String PULL = "pull";
    static final String BUY1 = "buy1";
    static final String BUY2 = "buy2";
    static final String BUY5 = "buy5";
    static final String BUY10 = "buy10";
    static final String CLAIM = "claim";
    static final String RESUME = "resume";
    static final String ODDS = "odds";
    static final String PITY = "pity";
    static final String PACK = "pack";
    static final String BJ = "blackjack";
    static final String CF = "coinflip";
    static final String SLOT = "slot";
    static final String BACK_MAIN = "back_main";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final GachaPullService pullService;
    private final NamespacedKey actionKey;

    public GachaMenuGui(JavaPlugin plugin, GachaPullService pullService) {
        this.plugin = plugin;
        this.pullService = pullService;
        this.actionKey = new NamespacedKey(plugin, "gacha_menu");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 27, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    void fill(Player player, Inventory inv) {
        Holder holder = inv.getHolder() instanceof Holder h ? h : new Holder();
        fill(player, holder, inv);
    }

    void fill(Player player, Holder holder, Inventory inv) {
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        switch (holder.page) {
            case ODDS -> fillOdds(inv);
            case PITY -> fillPity(player, inv);
            case SLOT_ODDS -> fillSlotOdds(inv);
            case MAIN -> fillMain(player, inv);
        }
    }

    private void fillMain(Player player, Inventory inv) {
        UUID id = player.getUniqueId();
        int pending = pullService.pending().size(id);
        boolean session = pullService.sessions().get(id) != null;
        int cap = pullService.dailyCap();
        int bought = pullService.boughtToday(id);
        int remaining = Math.max(0, cap - bought);
        long unitCost = pullService.unitCostMinor();

        inv.setItem(
                4,
                GachaGuiItems.button(
                        actionKey,
                        Material.BOOK,
                        ODDS,
                        "オッズ / 説明",
                        NamedTextColor.YELLOW,
                        List.of("クリックでGUI内に確率・ルールを表示", "チケット右クリックでも開封可")));
        inv.setItem(
                8,
                GachaGuiItems.button(
                        actionKey,
                        Material.NAME_TAG,
                        "noop",
                        "本日のチケット購入枠",
                        remaining > 0 ? NamedTextColor.GREEN : NamedTextColor.RED,
                        List.of(
                                "購入済み: " + bought + " / " + cap + " 枚",
                                "当日残購入枠: " + remaining + " 枚",
                                "Common単価: " + pullService.formatCoin(unitCost))));
        inv.setItem(
                10,
                GachaGuiItems.button(
                        actionKey,
                        Material.ENDER_CHEST,
                        PULL,
                        "コインで回す",
                        NamedTextColor.AQUA,
                        List.of("1回 " + pullService.formatCoin(pullService.pullCostMinor()))));
        inv.setItem(
                11,
                buyButton(BUY1, Material.PAPER, 1, unitCost, bought, cap, remaining));
        inv.setItem(
                12,
                buyButton(BUY2, Material.PAPER, 2, unitCost, bought, cap, remaining));
        inv.setItem(
                13,
                buyButton(BUY5, Material.MAP, 5, unitCost, bought, cap, remaining));
        inv.setItem(
                14,
                buyButton(BUY10, Material.FILLED_MAP, 10, unitCost, bought, cap, remaining));
        inv.setItem(
                15,
                GachaGuiItems.button(
                        actionKey,
                        Material.CHEST,
                        CLAIM,
                        "未受取を受け取る",
                        pending > 0 ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                        List.of("未受取 " + pending + " 件", "クリックでインベントリへ受取")));
        inv.setItem(
                16,
                GachaGuiItems.button(
                        actionKey,
                        Material.CLOCK,
                        RESUME,
                        "中断したガチャを再開",
                        session ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                        List.of(session ? "未完了あり" : "なし")));
        inv.setItem(
                17,
                GachaGuiItems.button(
                        actionKey,
                        Material.EXPERIENCE_BOTTLE,
                        PITY,
                        "天井カウンター",
                        NamedTextColor.AQUA,
                        pityLore(id)));
        inv.setItem(
                19,
                GachaGuiItems.button(
                        actionKey,
                        Material.GOLD_INGOT,
                        BJ,
                        "ブラックジャック",
                        NamedTextColor.GOLD,
                        List.of("クリックでテーブルを開く")));
        inv.setItem(
                20,
                GachaGuiItems.button(
                        actionKey,
                        Material.SUNFLOWER,
                        CF,
                        "コイントス",
                        NamedTextColor.YELLOW,
                        List.of("クリックで対戦画面を開く")));
        inv.setItem(
                21,
                GachaGuiItems.button(
                        actionKey,
                        Material.NOTE_BLOCK,
                        SLOT,
                        "スロット確率",
                        NamedTextColor.WHITE,
                        List.of("クリックでGUI内に配当を表示", "筐体に座ってプレイ")));
        inv.setItem(
                23,
                GachaGuiItems.button(
                        actionKey,
                        Material.ENDER_EYE,
                        PACK,
                        "リソースパック再送",
                        NamedTextColor.WHITE,
                        List.of("ガチャパックを再送信します")));
        inv.setItem(
                26,
                GachaGuiItems.button(
                        actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    private ItemStack buyButton(
            String action, Material mat, int count, long unitCost, int bought, int cap, int remaining) {
        boolean withinCap = remaining >= count;
        List<String> lore = new ArrayList<>();
        lore.add("価格: " + pullService.formatCoin(unitCost * count));
        lore.add("当日残購入枠: " + remaining + " / " + cap + " 枚 (購入済 " + bought + " 枚)");
        lore.add(withinCap ? "クリックで購入" : "日次上限(" + cap + "枚)を超えています");
        return GachaGuiItems.button(
                actionKey,
                mat,
                action,
                "チケット買う ×" + count,
                withinCap ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                lore);
    }

    private void fillOdds(Inventory inv) {
        List<String> all = pullService.oddsLines().stream().map(GachaMenuGui::stripColor).toList();
        List<String> bandLines = new ArrayList<>();
        List<String> gokujoLines = new ArrayList<>();
        List<String> metaLines = new ArrayList<>();
        for (String line : all) {
            if (line.contains("極上") || line.contains("リアル") || line.contains("当選")) {
                gokujoLines.add(line);
            } else if (line.contains("プール") || line.contains("コモン店") || line.contains("再抽選") || line.contains("抽選順")) {
                metaLines.add(line);
            } else {
                bandLines.add(line);
            }
        }
        inv.setItem(
                4,
                GachaGuiItems.button(
                        actionKey, Material.BOOK, "noop", "ガチャオッズ・仕様", NamedTextColor.YELLOW, List.of("全項目をGUI内で確認できます")));
        inv.setItem(
                11,
                GachaGuiItems.button(
                        actionKey,
                        Material.DIAMOND,
                        "noop",
                        "レベル帯・天井仕様",
                        NamedTextColor.AQUA,
                        bandLines.isEmpty() ? List.of("情報なし") : bandLines));
        inv.setItem(
                13,
                GachaGuiItems.button(
                        actionKey,
                        Material.ENCHANTED_BOOK,
                        "noop",
                        "プール・ショップ・再抽選",
                        NamedTextColor.GREEN,
                        metaLines.isEmpty() ? List.of("情報なし") : metaLines));
        inv.setItem(
                15,
                GachaGuiItems.button(
                        actionKey,
                        Material.NETHER_STAR,
                        "noop",
                        "極上プライズ仕様",
                        NamedTextColor.GOLD,
                        gokujoLines.isEmpty() ? List.of("情報なし") : gokujoLines));
        inv.setItem(
                22,
                GachaGuiItems.button(
                        actionKey, Material.ARROW, BACK_MAIN, "ガチャメニューへ戻る", NamedTextColor.AQUA, List.of()));
    }

    private void fillPity(Player player, Inventory inv) {
        UUID id = player.getUniqueId();
        int threshold = pullService.pity().threshold();
        inv.setItem(
                4,
                GachaGuiItems.button(
                        actionKey,
                        Material.EXPERIENCE_BOTTLE,
                        "noop",
                        "全レア天井カウンター",
                        NamedTextColor.AQUA,
                        List.of("天井上限: " + threshold + " 回 (レア別・非共有)")));
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22};
        int idx = 0;
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (idx >= slots.length) {
                break;
            }
            int n = rarity == GachaTicketItems.Rarity.GOKUJO ? 0 : pullService.pity().get(id, rarity);
            String title = stripColor(GachaJaNames.ticketRarity(rarity));
            List<String> lore = new ArrayList<>();
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                lore.add("極上チケットは天井対象外");
                lore.add("専用プライズ抽選");
            } else {
                lore.add("現在: " + n + " / " + threshold);
                lore.add("天井まであと " + Math.max(0, threshold - n) + " 回");
            }
            inv.setItem(
                    slots[idx++],
                    GachaGuiItems.button(
                            actionKey,
                            rarity == GachaTicketItems.Rarity.GOKUJO ? Material.NETHER_STAR : Material.PAPER,
                            "noop",
                            title,
                            rarity == GachaTicketItems.Rarity.GOKUJO ? NamedTextColor.GOLD : NamedTextColor.GREEN,
                            lore));
        }
        inv.setItem(
                26,
                GachaGuiItems.button(
                        actionKey, Material.ARROW, BACK_MAIN, "戻る", NamedTextColor.AQUA, List.of()));
    }

    private void fillSlotOdds(Inventory inv) {
        List<String> lines = SlotMath.oddsLines().stream().map(GachaMenuGui::stripColor).toList();
        inv.setItem(
                4,
                GachaGuiItems.button(
                        actionKey, Material.NOTE_BLOCK, "noop", "スロット基本配当一覧", NamedTextColor.GOLD, List.of("筐体に座ってプレイできます")));
        int[] slots = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22};
        int idx = 0;
        for (String line : lines) {
            if (idx >= slots.length || line.isBlank()) {
                continue;
            }
            inv.setItem(
                    slots[idx++],
                    GachaGuiItems.button(
                            actionKey, Material.GOLD_NUGGET, "noop", line, NamedTextColor.YELLOW, List.of()));
        }
        inv.setItem(
                26,
                GachaGuiItems.button(
                        actionKey, Material.ARROW, BACK_MAIN, "戻る", NamedTextColor.AQUA, List.of()));
    }

    private static String stripColor(String raw) {
        return raw == null ? "" : raw.replaceAll("§[0-9A-FK-ORa-fk-or]", "");
    }

    private List<String> pityLore(UUID id) {
        List<String> lore = new ArrayList<>();
        lore.add("上限=" + pullService.pity().threshold());
        int shown = 0;
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (rarity == GachaTicketItems.Rarity.GOKUJO) {
                continue;
            }
            if (shown++ >= 4) {
                lore.add("クリックで全レアをGUI表示");
                break;
            }
            lore.add(rarity.name() + " " + pullService.pity().get(id, rarity) + "/" + pullService.pity().threshold());
        }
        return lore;
    }

    public String readAction(ItemStack stack) {
        return GachaGuiItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public GachaPullService pullService() {
        return pullService;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        Page page = Page.MAIN;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
