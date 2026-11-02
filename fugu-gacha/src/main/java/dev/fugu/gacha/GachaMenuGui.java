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

/** /gacha with no args — click hub for pull / buy / claim / casino. */
public final class GachaMenuGui {
    public static final Component TITLE =
            Component.text("ガチャ", NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.BOLD, true);

    static final String PULL = "pull";
    static final String BUY1 = "buy1";
    static final String BUY5 = "buy5";
    static final String CLAIM = "claim";
    static final String RESUME = "resume";
    static final String ODDS = "odds";
    static final String PITY = "pity";
    static final String PACK = "pack";
    static final String BJ = "blackjack";
    static final String CF = "coinflip";
    static final String SLOT = "slot";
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
        fill(player, inv);
        player.openInventory(inv);
    }

    void fill(Player player, Inventory inv) {
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        UUID id = player.getUniqueId();
        int pending = pullService.pending().size(id);
        boolean session = pullService.sessions().get(id) != null;
        inv.setItem(
                4,
                GachaGuiItems.button(
                        actionKey,
                        Material.BOOK,
                        ODDS,
                        "オッズ / 説明",
                        NamedTextColor.YELLOW,
                        List.of("クリックでチャットに表示", "チケット右クリックでも開封可")));
        inv.setItem(
                10,
                GachaGuiItems.button(
                        actionKey,
                        Material.ENDER_CHEST,
                        PULL,
                        "コインで回す",
                        NamedTextColor.AQUA,
                        List.of("/gacha pull", pullService.formatCoin(pullService.pullCostMinor()))));
        inv.setItem(
                11,
                GachaGuiItems.button(
                        actionKey,
                        Material.PAPER,
                        BUY1,
                        "チケット買う ×1",
                        NamedTextColor.GREEN,
                        List.of(
                                "/gacha buy 1",
                                "Common "
                                        + pullService.formatCoin(pullService.unitCostMinor())
                                        + "・日次"
                                        + pullService.dailyCap()
                                        + "枚")));
        inv.setItem(
                12,
                GachaGuiItems.button(
                        actionKey,
                        Material.MAP,
                        BUY5,
                        "チケット買う ×5",
                        NamedTextColor.GREEN,
                        List.of("/gacha buy 5")));
        inv.setItem(
                13,
                GachaGuiItems.button(
                        actionKey,
                        Material.CHEST,
                        CLAIM,
                        "未受取を受け取る",
                        pending > 0 ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                        List.of("未受取 " + pending + " 件", "/gacha claim")));
        inv.setItem(
                14,
                GachaGuiItems.button(
                        actionKey,
                        Material.CLOCK,
                        RESUME,
                        "中断したガチャを再開",
                        session ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                        List.of(session ? "未完了あり" : "なし", "/gacha resume")));
        inv.setItem(
                15,
                GachaGuiItems.button(
                        actionKey,
                        Material.EXPERIENCE_BOTTLE,
                        PITY,
                        "天井カウンター",
                        NamedTextColor.AQUA,
                        pityLore(id)));
        inv.setItem(
                16,
                GachaGuiItems.button(
                        actionKey,
                        Material.ENDER_EYE,
                        PACK,
                        "リソースパック再送",
                        NamedTextColor.WHITE,
                        List.of("/gacha resourcepack resend")));
        inv.setItem(
                19,
                GachaGuiItems.button(
                        actionKey,
                        Material.GOLD_INGOT,
                        BJ,
                        "ブラックジャック",
                        NamedTextColor.GOLD,
                        List.of("/blackjack")));
        inv.setItem(
                20,
                GachaGuiItems.button(
                        actionKey,
                        Material.SUNFLOWER,
                        CF,
                        "コイントス",
                        NamedTextColor.YELLOW,
                        List.of("/coinflip")));
        inv.setItem(
                21,
                GachaGuiItems.button(
                        actionKey,
                        Material.NOTE_BLOCK,
                        SLOT,
                        "スロット確率",
                        NamedTextColor.WHITE,
                        List.of("/slot odds", "筐体に座ってプレイ")));
        inv.setItem(
                26,
                GachaGuiItems.button(
                        actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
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
                lore.add("クリックで全部表示");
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

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
