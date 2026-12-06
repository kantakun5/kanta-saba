package dev.fugu.raid;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Vanilla 54-slot chest GUI for personal Raid lifetime stats and server Top-5 rankings (§5 UI). */
public final class RaidStatsGui {
    public static final int GUI_SIZE = 54;
    public static final Component TITLE =
            Component.text("ふぐレイド 戦績・ランキング", NamedTextColor.GOLD)
                    .decoration(TextDecoration.BOLD, true);

    public static final int SLOT_PERSONAL = 13;
    public static final int SLOT_FASTEST_T1 = 19;
    public static final int SLOT_FASTEST_T2 = 21;
    public static final int SLOT_FASTEST_T3 = 23;
    public static final int SLOT_FASTEST_T4 = 25;
    public static final int SLOT_RANK_EXTRACTS = 30;
    public static final int SLOT_RANK_COINS = 31;
    public static final int SLOT_RANK_BOSS = 32;
    public static final int SLOT_BACK_LOBBY = 45;
    public static final int SLOT_CLOSE = 53;

    private final RaidStatsStore statsStore;

    public RaidStatsGui(RaidStatsStore statsStore) {
        this.statsStore = Objects.requireNonNull(statsStore, "statsStore");
    }

    public void open(Player player) {
        if (player == null) return;
        RaidStatsHolder holder = new RaidStatsHolder(player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, GUI_SIZE, TITLE);
        holder.setInventory(inv);
        populateInventory(player.getUniqueId(), inv);
        player.openInventory(inv);
    }

    public void populateInventory(UUID viewerId, Inventory inv) {
        ItemStack filler = RaidLobbyGui.fillerPane();
        for (int i = 0; i < GUI_SIZE; i++) {
            inv.setItem(i, filler);
        }
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        RaidStatsStore.PlayerStats ps = statsStore.snapshot(viewerId);

        List<String> personalLore = new ArrayList<>();
        personalLore.add("称号: " + ps.rank().displayName());
        personalLore.add("出撃回数: " + nf.format(ps.runsStarted()));
        personalLore.add("脱出成功: " + nf.format(ps.extractions()));
        personalLore.add("死亡 / 時間切れ: " + ps.deaths() + " / " + ps.timeouts());
        personalLore.add("ボス討伐数: " + nf.format(ps.bossKills()));
        personalLore.add("累計獲得お宝: ¥" + nf.format(ps.totalLootCoins()));
        personalLore.add("最高 1周お宝: ¥" + nf.format(ps.bestRunCoins()));
        inv.setItem(
                SLOT_PERSONAL,
                RaidLobbyGui.button(
                        Material.PLAYER_HEAD,
                        "",
                        "あなたの通算戦績",
                        NamedTextColor.YELLOW,
                        personalLore,
                        true));

        inv.setItem(SLOT_FASTEST_T1, tierRecordCard(RaidTier.TIER_1, ps.fastestClearSec(RaidTier.TIER_1)));
        inv.setItem(SLOT_FASTEST_T2, tierRecordCard(RaidTier.TIER_2, ps.fastestClearSec(RaidTier.TIER_2)));
        inv.setItem(SLOT_FASTEST_T3, tierRecordCard(RaidTier.TIER_3, ps.fastestClearSec(RaidTier.TIER_3)));
        inv.setItem(SLOT_FASTEST_T4, tierRecordCard(RaidTier.TIER_4, ps.fastestClearSec(RaidTier.TIER_4)));

        inv.setItem(
                SLOT_RANK_EXTRACTS,
                rankingCard(
                        Material.DIAMOND,
                        "Top 5 脱出成功数",
                        statsStore.topByExtractions(5),
                        "回",
                        false));
        inv.setItem(
                SLOT_RANK_COINS,
                rankingCard(
                        Material.GOLD_INGOT,
                        "Top 5 最高1周お宝額",
                        statsStore.topByBestRunCoins(5),
                        "コイン",
                        true));
        inv.setItem(
                SLOT_RANK_BOSS,
                rankingCard(
                        Material.NETHERITE_SWORD,
                        "Top 5 ボス討伐数",
                        statsStore.topByBossKills(5),
                        "体",
                        false));

        inv.setItem(
                SLOT_BACK_LOBBY,
                RaidLobbyGui.button(
                        Material.OAK_DOOR,
                        "lobby:open",
                        "ロビーへ戻る",
                        NamedTextColor.AQUA,
                        List.of("クリックでロビー画面へ戻ります"),
                        false));
        inv.setItem(
                SLOT_CLOSE,
                RaidLobbyGui.button(
                        Material.BARRIER,
                        "close",
                        "閉じる",
                        NamedTextColor.RED,
                        List.of("画面を閉じます"),
                        false));
    }

    private static ItemStack tierRecordCard(RaidTier tier, int bestSec) {
        String timeText = bestSec > 0 ? (bestSec / 60) + "分" + (bestSec % 60) + "秒" : "未達成";
        Material icon =
                switch (tier) {
                    case TIER_1 -> Material.IRON_CHESTPLATE;
                    case TIER_2 -> Material.DIAMOND_CHESTPLATE;
                    case TIER_3 -> Material.NETHERITE_CHESTPLATE;
                    case TIER_4 -> Material.NETHER_STAR;
                };
        return RaidLobbyGui.button(
                icon,
                "",
                tier.displayName() + " 最速記録",
                NamedTextColor.AQUA,
                List.of("最速脱出タイム: " + timeText),
                bestSec > 0);
    }

    private static ItemStack rankingCard(
            Material icon,
            String title,
            List<RaidStatsStore.RankingEntry> entries,
            String unit,
            boolean coinPrefix) {
        NumberFormat nf = NumberFormat.getIntegerInstance(Locale.US);
        List<String> lore = new ArrayList<>();
        if (entries.isEmpty()) {
            lore.add("まだ記録がありません");
        } else {
            for (int i = 0; i < entries.size(); i++) {
                RaidStatsStore.RankingEntry e = entries.get(i);
                String val = (coinPrefix ? "¥" : "") + nf.format(e.score()) + (coinPrefix ? "" : " " + unit);
                lore.add((i + 1) + "位: " + e.name() + " - " + val + " [" + e.rank().displayName() + "]");
            }
        }
        return RaidLobbyGui.button(icon, "", title, NamedTextColor.GOLD, lore, !entries.isEmpty());
    }
}
