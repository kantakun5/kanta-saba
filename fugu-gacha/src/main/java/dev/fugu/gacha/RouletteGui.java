package dev.fugu.gacha;

import java.util.List;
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

/** 54-slot vanilla fallback GUI for European Neon Roulette (0–36). */
public final class RouletteGui {
    public static final Component TITLE =
            Component.text("🎡 NEON ROULETTE (0〜36)", NamedTextColor.RED).decoration(TextDecoration.BOLD, true);

    static final String SPIN_PREFIX = "spin:";
    static final String BET_PREFIX = "bet:";
    static final String NUM_DEC = "num:dec";
    static final String NUM_INC = "num:inc";
    static final String BACK = "back";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final RouletteService service;
    private final CasinoCompanionBridge bridge;
    private final NamespacedKey actionKey;

    public RouletteGui(JavaPlugin plugin, RouletteService service, CasinoCompanionBridge bridge) {
        this.plugin = plugin;
        this.service = service;
        this.bridge = bridge;
        this.actionKey = new NamespacedKey(plugin, "roulette_gui");
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, holder, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder holder) {
            fill(player, holder, player.getOpenInventory().getTopInventory());
        }
    }

    void fill(Player player, Holder holder, Inventory inv) {
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        int scale = service.scale();
        long selBet = bridge.selectedBetMinor(player.getUniqueId());
        CasinoWireCodec.RouletteView view = service.view(player.getUniqueId());
        String betLbl = BlackjackMath.formatMinor(selBet, scale) + " コイン";

        // History bar top row (slots 1..7)
        List<Integer> hist = view.historyNumbers();
        for (int i = 0; i < Math.min(7, hist.size()); i++) {
            int n = hist.get(i);
            RouletteMath.PocketColor c = RouletteMath.colorOf(n);
            Material m =
                    c == RouletteMath.PocketColor.GREEN
                            ? Material.EMERALD
                            : (c == RouletteMath.PocketColor.RED ? Material.RED_CONCRETE : Material.BLACK_CONCRETE);
            NamedTextColor tc =
                    c == RouletteMath.PocketColor.GREEN
                            ? NamedTextColor.GREEN
                            : (c == RouletteMath.PocketColor.RED ? NamedTextColor.RED : NamedTextColor.GRAY);
            inv.setItem(
                    1 + i,
                    GachaGuiItems.button(
                            actionKey, m, "noop", RouletteMath.pocketLabel(n), tc, List.of("直近の出目")));
        }

        // Main Outside Bets (row 2: slots 10..16)
        inv.setItem(
                10,
                GachaGuiItems.button(
                        actionKey, Material.RED_WOOL, SPIN_PREFIX + "RED", "🔴 赤 RED (2x)", NamedTextColor.RED, List.of("賭け金: " + betLbl)));
        inv.setItem(
                11,
                GachaGuiItems.button(
                        actionKey, Material.BLACK_WOOL, SPIN_PREFIX + "BLACK", "⚫ 黒 BLACK (2x)", NamedTextColor.GRAY, List.of("賭け金: " + betLbl)));
        inv.setItem(
                12,
                GachaGuiItems.button(
                        actionKey, Material.LIGHT_BLUE_WOOL, SPIN_PREFIX + "EVEN", "偶数 EVEN (2x)", NamedTextColor.AQUA, List.of("賭け金: " + betLbl)));
        inv.setItem(
                13,
                GachaGuiItems.button(
                        actionKey, Material.MAGENTA_WOOL, SPIN_PREFIX + "ODD", "奇数 ODD (2x)", NamedTextColor.LIGHT_PURPLE, List.of("賭け金: " + betLbl)));
        inv.setItem(
                14,
                GachaGuiItems.button(
                        actionKey, Material.YELLOW_WOOL, SPIN_PREFIX + "LOW", "1〜18 LOW (2x)", NamedTextColor.YELLOW, List.of("賭け金: " + betLbl)));
        inv.setItem(
                15,
                GachaGuiItems.button(
                        actionKey, Material.ORANGE_WOOL, SPIN_PREFIX + "HIGH", "19〜36 HIGH (2x)", NamedTextColor.GOLD, List.of("賭け金: " + betLbl)));
        inv.setItem(
                16,
                GachaGuiItems.button(
                        actionKey,
                        Material.EMERALD_BLOCK,
                        SPIN_PREFIX + "GREEN_ZERO",
                        "🟢 0 一点張り (36x!!)",
                        NamedTextColor.GREEN,
                        List.of("賭け金: " + betLbl, "的中時ミニJP 25%対象！")));

        // Dozens + Custom Straight Number (row 3: slots 19..25)
        inv.setItem(
                19,
                GachaGuiItems.button(
                        actionKey, Material.LIME_CONCRETE, SPIN_PREFIX + "DOZEN_1", "1st 1〜12 (3x)", NamedTextColor.GREEN, List.of("賭け金: " + betLbl)));
        inv.setItem(
                20,
                GachaGuiItems.button(
                        actionKey, Material.CYAN_CONCRETE, SPIN_PREFIX + "DOZEN_2", "2nd 13〜24 (3x)", NamedTextColor.AQUA, List.of("賭け金: " + betLbl)));
        inv.setItem(
                21,
                GachaGuiItems.button(
                        actionKey, Material.PURPLE_CONCRETE, SPIN_PREFIX + "DOZEN_3", "3rd 25〜36 (3x)", NamedTextColor.LIGHT_PURPLE, List.of("賭け金: " + betLbl)));
        inv.setItem(
                23,
                GachaGuiItems.button(
                        actionKey, Material.RED_DYE, NUM_DEC, "番号 -1", NamedTextColor.RED, List.of("現在: " + holder.straightNumber)));
        inv.setItem(
                24,
                GachaGuiItems.button(
                        actionKey,
                        Material.NETHER_STAR,
                        SPIN_PREFIX + "STRAIGHT",
                        "★ 一点張り: " + RouletteMath.pocketLabel(holder.straightNumber) + " (36x!!)",
                        NamedTextColor.GOLD,
                        List.of("賭け金: " + betLbl, "的中時ミニJP 25%対象！")));
        inv.setItem(
                25,
                GachaGuiItems.button(
                        actionKey, Material.LIME_DYE, NUM_INC, "番号 +1", NamedTextColor.GREEN, List.of("現在: " + holder.straightNumber)));

        // Bet Presets (row 4: slots 29..33)
        for (int i = 0; i < CasinoJuice.BET_PRESETS_MINOR.length; i++) {
            long minor = CasinoJuice.BET_PRESETS_MINOR[i];
            boolean active = selBet == minor;
            inv.setItem(
                    29 + i,
                    GachaGuiItems.button(
                            actionKey,
                            active ? Material.GOLD_BLOCK : Material.GOLD_INGOT,
                            BET_PREFIX + minor,
                            (active ? "▶ " : "") + BlackjackMath.formatMinor(minor, scale) + " コイン",
                            active ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                            List.of("クリックで賭け金を変更")));
        }

        inv.setItem(
                45,
                GachaGuiItems.button(actionKey, Material.ARROW, BACK, "← カジノロビー", NamedTextColor.YELLOW, List.of()));
        inv.setItem(
                53,
                GachaGuiItems.button(actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    public String readAction(ItemStack stack) {
        return GachaGuiItems.read(actionKey, stack);
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;
        int straightNumber = 7;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
