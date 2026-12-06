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

/** 54-slot unified VIP Casino Lobby GUI for vanilla / classic / bot players. */
public final class CasinoHubGui {
    public static final Component TITLE =
            Component.text("★ FUGU VIP CASINO ★", NamedTextColor.GOLD).decoration(TextDecoration.BOLD, true);

    static final String GAME_CRASH = "game:crash";
    static final String GAME_ROULETTE = "game:roulette";
    static final String GAME_BLACKJACK = "game:blackjack";
    static final String GAME_SLOT = "game:slot";
    static final String GAME_COINFLIP = "game:coinflip";
    static final String BET_PREFIX = "bet:";
    static final String STATS = "stats";
    static final String BACK_MENU = "menu";
    static final String CLOSE = "close";

    private final JavaPlugin plugin;
    private final CasinoWagerGate wagerGate;
    private final CasinoStatsStore statsStore;
    private final CasinoCompanionBridge bridge;
    private final NamespacedKey actionKey;
    private final int scale;

    public CasinoHubGui(
            JavaPlugin plugin,
            CasinoWagerGate wagerGate,
            CasinoStatsStore statsStore,
            CasinoCompanionBridge bridge) {
        this.plugin = plugin;
        this.wagerGate = wagerGate;
        this.statsStore = statsStore;
        this.bridge = bridge;
        this.actionKey = new NamespacedKey(plugin, "casino_hub");
        this.scale = plugin.getConfig().getInt("currency-scale", 2);
    }

    public void open(Player player) {
        Holder holder = new Holder();
        Inventory inv = Bukkit.createInventory(holder, 54, TITLE);
        holder.inventory = inv;
        fill(player, inv);
        player.openInventory(inv);
    }

    public void refresh(Player player) {
        if (player.getOpenInventory().getTopInventory().getHolder() instanceof Holder) {
            fill(player, player.getOpenInventory().getTopInventory());
        }
    }

    void fill(Player player, Inventory inv) {
        ItemStack filler = GachaGuiItems.filler();
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
        long jp = statsStore == null ? 0L : statsStore.getJackpotPoolMinor();
        CasinoStatsStore.PlayerStats st =
                statsStore == null ? CasinoStatsStore.PlayerStats.EMPTY : statsStore.getStats(player.getUniqueId());
        CasinoWagerGate.BudgetView budget = wagerGate.budget(player.getUniqueId());
        long selBet = bridge.selectedBetMinor(player.getUniqueId());

        // Top VIP Banner
        inv.setItem(
                2,
                GachaGuiItems.button(
                        actionKey,
                        Material.EMERALD,
                        "noop",
                        "今日の残り賭け枠",
                        NamedTextColor.GREEN,
                        List.of(
                                "残り: " + BlackjackMath.formatMinor(budget.remainingMinor(), scale) + " コイン",
                                "上限: " + BlackjackMath.formatMinor(budget.limitMinor(), scale) + " コイン",
                                "お仕事で稼ぐほど上限アップ！")));
        inv.setItem(
                4,
                GachaGuiItems.button(
                        actionKey,
                        Material.NETHER_STAR,
                        "noop",
                        "★ PROGRESSIVE JACKPOT ★",
                        NamedTextColor.GOLD,
                        List.of(
                                "現在プール: " + BlackjackMath.formatMinor(jp, scale) + " コイン",
                                "スロット TOTEM×3 で 100% 放出！",
                                "CRASH 10x+ / ルーレット一点 / GOLD×3 で 25% ミニJP！")));
        inv.setItem(
                6,
                GachaGuiItems.button(
                        actionKey,
                        st.feverActive() ? Material.BLAZE_POWDER : Material.CLOCK,
                        STATS,
                        st.feverActive()
                                ? "🔥 FEVER 発動中! (" + st.currentStreak() + "連勝)"
                                : "あなたの戦績 (連勝: " + st.currentStreak() + ")",
                        st.feverActive() ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.AQUA,
                        List.of(
                                "プレイ数: " + st.gamesPlayed() + " / 勝利: " + st.wins(),
                                "最高連勝: " + st.bestStreak() + " / 最大払戻: " + BlackjackMath.formatMinor(st.bestPayoutMinor(), scale),
                                "クリックでチャットに詳細戦績を表示")));

        // 5 Game Cards
        inv.setItem(
                19,
                GachaGuiItems.button(
                        actionKey,
                        Material.FIREWORK_ROCKET,
                        GAME_CRASH,
                        "🚀 CRASH（チキンレース）",
                        NamedTextColor.AQUA,
                        List.of(
                                "爆発する前に利確！ 最大 50.00x!!",
                                "オート利確対応 / 10x+ でミニJP対象",
                                "▶ クリックでプレイ")));
        inv.setItem(
                21,
                GachaGuiItems.button(
                        actionKey,
                        Material.COMPASS,
                        GAME_ROULETTE,
                        "🎡 NEON ROULETTE",
                        NamedTextColor.RED,
                        List.of(
                                "赤黒・偶奇 2x / ダズン 3x / 一点張り 36x!!",
                                "一点的中でミニJP 25% 対象！",
                                "▶ クリックでプレイ")));
        inv.setItem(
                23,
                GachaGuiItems.button(
                        actionKey,
                        Material.PAPER,
                        GAME_BLACKJACK,
                        "🃏 VIP BLACKJACK",
                        NamedTextColor.GOLD,
                        List.of(
                                "3:2 BJ・ダブル・保険・サレンダー対応",
                                "3連勝FEVER中のBJでミニJP対象！",
                                "▶ クリックでプレイ")));
        inv.setItem(
                25,
                GachaGuiItems.button(
                        actionKey,
                        Material.TOTEM_OF_UNDYING,
                        GAME_SLOT,
                        "🎰 NEON SLOT (98% RTP)",
                        NamedTextColor.YELLOW,
                        List.of(
                                "最大 50x + ガチャチケおまけ + JP 100%!",
                                "現在の賭け金 " + BlackjackMath.formatMinor(selBet, scale) + " で即スピン！",
                                "▶ クリックでスピン")));
        inv.setItem(
                31,
                GachaGuiItems.button(
                        actionKey,
                        Material.SUNFLOWER,
                        GAME_COINFLIP,
                        "🪙 COINFLIP (ソロ 1.96x / PvP 0%)",
                        NamedTextColor.GREEN,
                        List.of(
                                "ソロ表裏勝負 1.96x & プレイヤー対戦",
                                "▶ クリックでプレイ")));

        // Unified Bet Preset Bar (100 / 500 / 1,000 / 5,000 / 10,000)
        Material[] mats = {
            Material.IRON_NUGGET,
            Material.GOLD_NUGGET,
            Material.GOLD_INGOT,
            Material.DIAMOND,
            Material.NETHERITE_INGOT
        };
        for (int i = 0; i < CasinoJuice.BET_PRESETS_MINOR.length; i++) {
            long minor = CasinoJuice.BET_PRESETS_MINOR[i];
            boolean active = selBet == minor;
            String label = BlackjackMath.formatMinor(minor, scale) + " コイン";
            inv.setItem(
                    38 + i,
                    GachaGuiItems.button(
                            actionKey,
                            mats[i],
                            BET_PREFIX + minor,
                            (active ? "▶ " : "") + "賭け金: " + label,
                            active ? NamedTextColor.GOLD : NamedTextColor.GRAY,
                            List.of(active ? "選択中" : "クリックで既定ベットを変更")));
        }

        inv.setItem(
                45,
                GachaGuiItems.button(
                        actionKey, Material.ARROW, BACK_MENU, "← ふぐメニューへ戻る", NamedTextColor.YELLOW, List.of("/menu を開く")));
        inv.setItem(
                53,
                GachaGuiItems.button(
                        actionKey, Material.BARRIER, CLOSE, "閉じる", NamedTextColor.RED, List.of()));
    }

    public String readAction(ItemStack stack) {
        return GachaGuiItems.read(actionKey, stack);
    }

    public JavaPlugin plugin() {
        return plugin;
    }

    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
