package dev.fugu.lounge;

import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.billiards.BilliardSession;
import dev.fugu.lounge.core.BilliardRules;
import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.darts.DartManager;
import dev.fugu.lounge.darts.DartSession;
import dev.fugu.lounge.darts.DartboardVisuals;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.pack.LoungeResourcePackService;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * 27-slot vanilla-styled chest GUIs for Billiards, Darts, and Lounge Stats/Rankings.
 * Compliant with MINECRAFT-UI-DESIGN-SYSTEM v2 (#3F3F3F title, non-neon colors, zero item steal).
 */
public final class LoungeMenuGui implements Listener {
    public static final int MENU_SIZE = 27;

    private static final int SLOT_INFO = 4;
    private static final int SLOT_DART_DOUBLE_OUT = 7;
    private static final int SLOT_DART_LOBBY_MODE = 8;

    private static final int SLOT_BILLIARD_SOLO_8 = 10;
    private static final int SLOT_BILLIARD_SOLO_9 = 11;
    private static final int SLOT_BILLIARD_PRACTICE = 12;
    private static final int SLOT_BILLIARD_LOBBY_8 = 14;
    private static final int SLOT_BILLIARD_LOBBY_9 = 15;
    private static final int SLOT_BILLIARD_STAKE = 16;
    private static final int SLOT_BILLIARD_THEME = 18;
    private static final int SLOT_BILLIARD_LAMP = 19;
    private static final int SLOT_BILLIARD_PICKUP = 20;

    private static final int SLOT_DART_SOLO_501 = 10;
    private static final int SLOT_DART_SOLO_301 = 11;
    private static final int SLOT_DART_SOLO_COUNTUP = 12;
    private static final int SLOT_DART_SOLO_CRICKET = 13;
    private static final int SLOT_DART_LOBBY_2P = 15;
    private static final int SLOT_DART_LOBBY_4P = 16;
    private static final int SLOT_DART_STAKE = 18;
    private static final int SLOT_DART_PICKUP = 20;

    private static final int SLOT_STATS = 22;
    private static final int SLOT_PACK = 25;
    private static final int SLOT_CLOSE = 26;

    private static final int SLOT_STATS_SELF = 4;
    private static final int SLOT_STATS_TOP_BILLIARDS = 11;
    private static final int SLOT_STATS_TOP_DARTS = 13;
    private static final int SLOT_STATS_TOP_COUNTUP = 15;
    private static final int SLOT_STATS_BACK = 18;

    private static final DartRules.Mode[] DART_MODES = {
        DartRules.Mode.X01_501, DartRules.Mode.X01_301, DartRules.Mode.COUNT_UP, DartRules.Mode.CRICKET
    };

    public static final class BilliardMenuHolder implements InventoryHolder {
        private final String installId;
        private Inventory inventory;

        public BilliardMenuHolder(String installId) {
            this.installId = Objects.requireNonNull(installId, "installId");
        }

        public String installId() {
            return installId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static final class DartMenuHolder implements InventoryHolder {
        private final String installId;
        private Inventory inventory;

        public DartMenuHolder(String installId) {
            this.installId = Objects.requireNonNull(installId, "installId");
        }

        public String installId() {
            return installId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    public static final class StatsMenuHolder implements InventoryHolder {
        private final String returnInstallId;
        private Inventory inventory;

        public StatsMenuHolder(String returnInstallId) {
            this.returnInstallId = returnInstallId;
        }

        public String returnInstallId() {
            return returnInstallId;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final JavaPlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final LoungeInstallationManager installationManager;
    private final BilliardManager billiardManager;
    private final DartManager dartManager;
    private final LoungeResourcePackService resourcePackService;

    private final Map<UUID, Integer> billiardStakeIdx = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> dartStakeIdx = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> dartDoubleOut = new ConcurrentHashMap<>();
    private final Map<UUID, DartRules.Mode> dartLobbyMode = new ConcurrentHashMap<>();

    public LoungeMenuGui(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            LoungeResourcePackService resourcePackService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.billiardManager = Objects.requireNonNull(billiardManager, "billiardManager");
        this.dartManager = Objects.requireNonNull(dartManager, "dartManager");
        this.resourcePackService = Objects.requireNonNull(resourcePackService, "resourcePackService");
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public void handlePlayerQuit(UUID playerId) {
        if (playerId == null) {
            return;
        }
        billiardStakeIdx.remove(playerId);
        dartStakeIdx.remove(playerId);
        dartDoubleOut.remove(playerId);
        dartLobbyMode.remove(playerId);
    }

    // ---- Pure-Java Helpers (Testable Without Bukkit) ----

    public static int nextStakeIndex(List<Long> stakes, int currentIndex) {
        if (stakes == null || stakes.isEmpty()) {
            return 0;
        }
        int cur = Math.floorMod(currentIndex, stakes.size());
        return (cur + 1) % stakes.size();
    }

    public static long stakeAt(List<Long> stakes, int index) {
        if (stakes == null || stakes.isEmpty()) {
            return 0L;
        }
        return Math.max(0L, stakes.get(Math.floorMod(index, stakes.size())));
    }

    public static String formatStakeCandidates(List<Long> stakes) {
        if (stakes == null || stakes.isEmpty()) {
            return "0";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stakes.size(); i++) {
            if (i > 0) {
                sb.append(" / ");
            }
            long coins = Math.max(0L, stakes.get(i));
            sb.append(LoungeTexts.formatCoinsNumber(LoungeConfig.coinsToMinor(coins)));
        }
        return sb.toString();
    }

    public static Component billiardMenuTitle() {
        return LoungeTexts.guiTitle("ビリヤード台 メニュー");
    }

    public static Component dartMenuTitle() {
        return LoungeTexts.guiTitle("ダーツボード メニュー");
    }

    public static Component statsMenuTitle() {
        return LoungeTexts.guiTitle("ラウンジ 戦績・ランキング");
    }

    // ---- Opening Menus ----

    public void openForInstallation(Player player, InstallationRecord rec) {
        if (player == null || rec == null) {
            return;
        }
        if (rec.type() == LoungeType.BILLIARDS) {
            openBilliardMenu(player, rec);
        } else {
            openDartMenu(player, rec);
        }
    }

    public void openBilliardMenu(Player player, InstallationRecord rec) {
        BilliardMenuHolder holder = new BilliardMenuHolder(rec.id());
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, billiardMenuTitle());
        holder.inventory = inv;
        fillFrame(inv);

        UUID viewerId = player.getUniqueId();
        boolean isOwnerOrAdmin = viewerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        Optional<BilliardSession> sessionOpt = billiardManager.sessionForInstall(rec.id());
        BilliardSession session = sessionOpt.orElse(null);
        long stakeCoins = stakeAt(config.wagerStakesCoins(), billiardStakeIdx.getOrDefault(viewerId, 0));
        String ownerName = resolvePlayerName(rec.owner());

        List<Component> infoLore = new ArrayList<>();
        infoLore.add(LoungeTexts.lore("ID: " + rec.id().substring(0, 8), NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("所有者: " + ownerName, NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("ラシャ色: " + rec.feltTheme().displayName(), NamedTextColor.AQUA));
        infoLore.add(LoungeTexts.lore("ランプ: " + (rec.lampEnabled() ? "ON" : "OFF"), NamedTextColor.YELLOW));
        if (session != null) {
            infoLore.add(LoungeTexts.lore("状態: " + session.summaryLine(), NamedTextColor.GREEN));
        } else {
            infoLore.add(LoungeTexts.lore("状態: 待機中 (プレイ可能)", NamedTextColor.GREEN));
        }
        inv.setItem(SLOT_INFO, button(Material.DARK_OAK_SLAB, "ビリヤード台", NamedTextColor.GOLD, infoLore));

        inv.setItem(SLOT_BILLIARD_SOLO_8, button(Material.COAL, "ソロ: 8ボール", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("1人で 8ボール をプレイ", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_BILLIARD_SOLO_9, button(Material.GOLD_INGOT, "ソロ: 9ボール", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("1人で 9ボール をプレイ", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_BILLIARD_PRACTICE, button(Material.SNOWBALL, "ソロ: フリー練習", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("ファウルなし・自由にショット練習", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));

        if (session != null && session.state() == BilliardSession.State.LOBBY) {
            String stakeText = session.stakeMinor() > 0L ? LoungeTexts.formatCoins(session.stakeMinor()) : "無料 (0 コイン)";
            if (viewerId.equals(session.hostUuid())) {
                inv.setItem(SLOT_BILLIARD_LOBBY_8, button(Material.RED_CONCRETE, "ロビーをキャンセル", NamedTextColor.RED, List.of(
                        LoungeTexts.lore("モード: " + session.mode().displayName(), NamedTextColor.GRAY),
                        LoungeTexts.lore("賭け金: " + stakeText, NamedTextColor.GOLD),
                        LoungeTexts.lore("クリックでロビーを解散", NamedTextColor.YELLOW))));
                inv.setItem(SLOT_BILLIARD_LOBBY_9, button(Material.YELLOW_CONCRETE, "対戦相手を待機中...", NamedTextColor.YELLOW, List.of(
                        LoungeTexts.lore("相手が台を右クリックすると開始", NamedTextColor.GRAY))));
            } else {
                inv.setItem(SLOT_BILLIARD_LOBBY_8, button(Material.LIME_CONCRETE, "この対戦に参加する", NamedTextColor.GREEN, List.of(
                        LoungeTexts.lore("ホスト: " + session.hostName(), NamedTextColor.GRAY),
                        LoungeTexts.lore("モード: " + session.mode().displayName(), NamedTextColor.AQUA),
                        LoungeTexts.lore("賭け金: " + stakeText, NamedTextColor.GOLD),
                        LoungeTexts.lore("クリックで対戦開始！", NamedTextColor.GREEN))));
                inv.setItem(SLOT_BILLIARD_LOBBY_9, button(Material.GRAY_DYE, "ロビー開催中", NamedTextColor.GRAY, List.of(
                        LoungeTexts.lore("左の緑ボタンから参加できます", NamedTextColor.GRAY))));
            }
        } else {
            String stakeText = stakeCoins > 0L ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins)) : "無料 (0 コイン)";
            inv.setItem(SLOT_BILLIARD_LOBBY_8, button(Material.IRON_SWORD, "2人対戦ロビー: 8ボール", NamedTextColor.YELLOW, List.of(
                    LoungeTexts.lore("設定賭け金: " + stakeText, NamedTextColor.GOLD),
                    LoungeTexts.lore("クリックでロビーを作成", NamedTextColor.GREEN))));
            inv.setItem(SLOT_BILLIARD_LOBBY_9, button(Material.GOLDEN_SWORD, "2人対戦ロビー: 9ボール", NamedTextColor.YELLOW, List.of(
                    LoungeTexts.lore("設定賭け金: " + stakeText, NamedTextColor.GOLD),
                    LoungeTexts.lore("クリックでロビーを作成", NamedTextColor.GREEN))));
        }

        String curStakeLabel = stakeCoins > 0L
                ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins))
                : "0 コイン (無料)";
        inv.setItem(SLOT_BILLIARD_STAKE, button(Material.EMERALD, "賭け金設定: " + curStakeLabel, NamedTextColor.GOLD, List.of(
                LoungeTexts.lore("クリックで賭け金額を切替", NamedTextColor.GRAY),
                LoungeTexts.lore("候補: " + formatStakeCandidates(config.wagerStakesCoins()), NamedTextColor.AQUA))));

        Material feltMat = switch (rec.feltTheme()) {
            case GREEN -> Material.GREEN_CARPET;
            case NAVY -> Material.BLUE_CARPET;
            case WINE -> Material.RED_CARPET;
        };
        inv.setItem(SLOT_BILLIARD_THEME, button(
                feltMat,
                "ラシャ色: " + rec.feltTheme().displayName(),
                isOwnerOrAdmin ? NamedTextColor.AQUA : NamedTextColor.GRAY,
                isOwnerOrAdmin
                        ? List.of(LoungeTexts.lore("クリックで 緑 → 紺 → 赤 に切替", NamedTextColor.GRAY))
                        : List.of(LoungeTexts.lore("所有者/管理者のみ変更可", NamedTextColor.RED))));
        inv.setItem(SLOT_BILLIARD_LAMP, button(
                rec.lampEnabled() ? Material.LANTERN : Material.SOUL_LANTERN,
                "頭上ランプ: " + (rec.lampEnabled() ? "ON" : "OFF"),
                isOwnerOrAdmin ? NamedTextColor.YELLOW : NamedTextColor.GRAY,
                isOwnerOrAdmin
                        ? List.of(LoungeTexts.lore("クリックで点灯 / 消灯を切替", NamedTextColor.GRAY))
                        : List.of(LoungeTexts.lore("所有者/管理者のみ変更可", NamedTextColor.RED))));
        inv.setItem(SLOT_BILLIARD_PICKUP, button(
                Material.CHEST_MINECART,
                "ビリヤード台を回収",
                isOwnerOrAdmin ? NamedTextColor.RED : NamedTextColor.GRAY,
                isOwnerOrAdmin
                        ? List.of(LoungeTexts.lore("クリックで安全に撤去・回収", NamedTextColor.GRAY))
                        : List.of(LoungeTexts.lore("所有者/管理者のみ回収可", NamedTextColor.RED))));

        inv.setItem(SLOT_STATS, button(Material.WRITABLE_BOOK, "戦績＆ランキング", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("クリックで自分の戦績と TOP 5 を表示", NamedTextColor.GRAY))));
        inv.setItem(SLOT_PACK, button(Material.ITEM_FRAME, "3D パック再送信", NamedTextColor.GREEN, List.of(
                LoungeTexts.lore("モデルが見えない場合に再配信", NamedTextColor.GRAY))));
        inv.setItem(SLOT_CLOSE, button(Material.DARK_OAK_DOOR, "閉じる", NamedTextColor.RED, List.of()));

        player.openInventory(inv);
    }

    public void openDartMenu(Player player, InstallationRecord rec) {
        DartMenuHolder holder = new DartMenuHolder(rec.id());
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, dartMenuTitle());
        holder.inventory = inv;
        fillFrame(inv);

        UUID viewerId = player.getUniqueId();
        boolean isOwnerOrAdmin = viewerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        DartSession session = dartManager.sessionForInstall(rec.id()).orElse(null);
        boolean doubleOut = dartDoubleOut.getOrDefault(viewerId, Boolean.TRUE);
        DartRules.Mode lobbyMode = dartLobbyMode.getOrDefault(viewerId, DartRules.Mode.X01_501);
        long stakeCoins = stakeAt(config.wagerStakesCoins(), dartStakeIdx.getOrDefault(viewerId, 0));
        String ownerName = resolvePlayerName(rec.owner());

        List<Component> infoLore = new ArrayList<>();
        infoLore.add(LoungeTexts.lore("ID: " + rec.id().substring(0, 8), NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("所有者: " + ownerName, NamedTextColor.GRAY));
        if (session != null) {
            infoLore.add(LoungeTexts.lore("状態: " + session.summaryLine(), NamedTextColor.GREEN));
        } else {
            infoLore.add(LoungeTexts.lore("状態: 待機中 (プレイ可能)", NamedTextColor.GREEN));
        }
        inv.setItem(SLOT_INFO, button(Material.TARGET, "ダーツボード", NamedTextColor.GOLD, infoLore));

        inv.setItem(SLOT_DART_DOUBLE_OUT, button(
                doubleOut ? Material.REPEATER : Material.LEVER,
                "ダブルアウト: " + (doubleOut ? "ON" : "OFF"),
                doubleOut ? NamedTextColor.GREEN : NamedTextColor.GRAY,
                List.of(
                        LoungeTexts.lore("501 / 301 の上がり条件を切替", NamedTextColor.GRAY),
                        LoungeTexts.lore("クリックで切替", NamedTextColor.AQUA))));

        inv.setItem(SLOT_DART_LOBBY_MODE, button(
                Material.COMPARATOR,
                "対戦モード: " + lobbyMode.displayName(),
                NamedTextColor.AQUA,
                List.of(
                        LoungeTexts.lore("2人 / 4人ロビー作成時のモード", NamedTextColor.GRAY),
                        LoungeTexts.lore("クリックで 501→301→CU→Cricket 切替", NamedTextColor.YELLOW))));

        inv.setItem(SLOT_DART_SOLO_501, button(Material.ARROW, "ソロ: 501", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("ダブルアウト: " + (doubleOut ? "ON" : "OFF"), NamedTextColor.YELLOW),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_DART_SOLO_301, button(Material.GOLD_NUGGET, "ソロ: 301", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("ダブルアウト: " + (doubleOut ? "ON" : "OFF"), NamedTextColor.YELLOW),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_DART_SOLO_COUNTUP, button(Material.CLOCK, "ソロ: カウントアップ (8R)", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("8ラウンドの合計点を競う", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_DART_SOLO_CRICKET, button(Material.PAPER, "ソロ: クリケット", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("20〜15 とブルをクローズ", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));

        if (session != null && session.state() == DartSession.State.LOBBY) {
            boolean inLobby = session.playerUuids().contains(viewerId);
            boolean isHost = viewerId.equals(session.hostUuid());
            String stakeLabel = session.stakeMinor() > 0L ? LoungeTexts.formatCoins(session.stakeMinor()) : "無料 (0 コイン)";
            if (isHost) {
                inv.setItem(SLOT_DART_LOBBY_2P, button(Material.LIME_CONCRETE, "今すぐ試合開始", NamedTextColor.GREEN, List.of(
                        LoungeTexts.lore("モード: " + DartboardVisuals.formatModeTitle(session.mode(), session.doubleOut()), NamedTextColor.AQUA),
                        LoungeTexts.lore("参加者: " + session.playerUuids().size() + " / " + session.maxPlayers() + "人", NamedTextColor.GRAY),
                        LoungeTexts.lore("賭け金: " + stakeLabel, NamedTextColor.GOLD))));
                inv.setItem(SLOT_DART_LOBBY_4P, button(Material.RED_CONCRETE, "ロビーをキャンセル", NamedTextColor.RED, List.of(
                        LoungeTexts.lore("クリックでロビーを解散", NamedTextColor.YELLOW))));
            } else if (inLobby) {
                inv.setItem(SLOT_DART_LOBBY_2P, button(Material.YELLOW_CONCRETE, "ロビー待機中...", NamedTextColor.YELLOW, List.of(
                        LoungeTexts.lore("参加者: " + session.playerUuids().size() + " / " + session.maxPlayers() + "人", NamedTextColor.GRAY),
                        LoungeTexts.lore("ホストの開始を待っています", NamedTextColor.GRAY))));
                inv.setItem(SLOT_DART_LOBBY_4P, button(Material.RED_CONCRETE, "ロビーから退出", NamedTextColor.RED, List.of(
                        LoungeTexts.lore("クリックで退出", NamedTextColor.YELLOW))));
            } else {
                inv.setItem(SLOT_DART_LOBBY_2P, button(Material.LIME_CONCRETE, "このロビーに参加する", NamedTextColor.GREEN, List.of(
                        LoungeTexts.lore("モード: " + DartboardVisuals.formatModeTitle(session.mode(), session.doubleOut()), NamedTextColor.AQUA),
                        LoungeTexts.lore("参加者: " + session.playerUuids().size() + " / " + session.maxPlayers() + "人", NamedTextColor.GRAY),
                        LoungeTexts.lore("賭け金: " + stakeLabel, NamedTextColor.GOLD))));
                inv.setItem(SLOT_DART_LOBBY_4P, button(Material.GRAY_DYE, "ロビー募集中", NamedTextColor.GRAY, List.of(
                        LoungeTexts.lore("左の緑ボタンから参加できます", NamedTextColor.GRAY))));
            }
        } else {
            String stakeLabel2p = stakeCoins > 0L ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins)) : "無料 (0 コイン)";
            inv.setItem(SLOT_DART_LOBBY_2P, button(Material.IRON_SWORD, "2人対戦ロビーを開く", NamedTextColor.YELLOW, List.of(
                    LoungeTexts.lore("モード: " + DartboardVisuals.formatModeTitle(lobbyMode, doubleOut), NamedTextColor.AQUA),
                    LoungeTexts.lore("1v1 賭け金: " + stakeLabel2p, NamedTextColor.GOLD),
                    LoungeTexts.lore("クリックでロビーを作成", NamedTextColor.GREEN))));
            inv.setItem(SLOT_DART_LOBBY_4P, button(Material.DIAMOND_SWORD, "最大4人ロビーを開く", NamedTextColor.YELLOW, List.of(
                    LoungeTexts.lore("モード: " + DartboardVisuals.formatModeTitle(lobbyMode, doubleOut), NamedTextColor.AQUA),
                    LoungeTexts.lore("賭け金: 0 コイン (4人戦は自動無料)", NamedTextColor.GRAY),
                    LoungeTexts.lore("クリックでロビーを作成", NamedTextColor.GREEN))));
        }

        String curStakeText = stakeCoins > 0L
                ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins))
                : "0 コイン (無料)";
        inv.setItem(SLOT_DART_STAKE, button(Material.EMERALD, "1v1 賭け金: " + curStakeText, NamedTextColor.GOLD, List.of(
                LoungeTexts.lore("クリックで 2人対戦の賭け金を切替", NamedTextColor.GRAY),
                LoungeTexts.lore("候補: " + formatStakeCandidates(config.wagerStakesCoins()), NamedTextColor.AQUA),
                LoungeTexts.lore("※4人ロビーは自動で 0 コインになります", NamedTextColor.YELLOW))));

        inv.setItem(SLOT_DART_PICKUP, button(
                Material.CHEST_MINECART,
                "ダーツボードを回収",
                isOwnerOrAdmin ? NamedTextColor.RED : NamedTextColor.GRAY,
                isOwnerOrAdmin
                        ? List.of(LoungeTexts.lore("クリックで安全に撤去・回収", NamedTextColor.GRAY))
                        : List.of(LoungeTexts.lore("所有者/管理者のみ回収可", NamedTextColor.RED))));

        inv.setItem(SLOT_STATS, button(Material.WRITABLE_BOOK, "戦績＆ランキング", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("クリックで自分の戦績と TOP 5 を表示", NamedTextColor.GRAY))));
        inv.setItem(SLOT_PACK, button(Material.ITEM_FRAME, "3D パック再送信", NamedTextColor.GREEN, List.of(
                LoungeTexts.lore("モデルが見えない場合に再配信", NamedTextColor.GRAY))));
        inv.setItem(SLOT_CLOSE, button(Material.DARK_OAK_DOOR, "閉じる", NamedTextColor.RED, List.of()));

        player.openInventory(inv);
    }

    public void openStatsMenu(Player player, String returnInstallId) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        Runnable fetchAndOpen = () -> {
            StatsRecord selfStats = null;
            List<StatsRecord> topBilliards = List.of();
            List<StatsRecord> topDarts = List.of();
            List<StatsRecord> topCountUp = List.of();
            try {
                selfStats = db.getStats(playerId).orElse(null);
                topBilliards = db.topByBilliardsWins(5);
                topDarts = db.topByDartsWins(5);
                topCountUp = db.topByDartsBestCountUp(5);
            } catch (IOException ignored) {
            }
            final StatsRecord fSelf = selfStats;
            final List<StatsRecord> fTopB = topBilliards;
            final List<StatsRecord> fTopD = topDarts;
            final List<StatsRecord> fTopCu = topCountUp;
            Runnable openTask = () -> {
                if (!player.isOnline()) {
                    return;
                }
                StatsMenuHolder holder = new StatsMenuHolder(returnInstallId);
                Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, statsMenuTitle());
                holder.inventory = inv;
                fillFrame(inv);

                List<Component> selfLore = new ArrayList<>();
                if (fSelf == null) {
                    selfLore.add(LoungeTexts.lore("まだ対戦記録がありません", NamedTextColor.GRAY));
                } else {
                    selfLore.add(LoungeTexts.lore(
                            "ビリヤード: " + fSelf.billiardsWins() + "勝 / " + fSelf.billiardsGames() + "戦 (ランアウト "
                                    + fSelf.billiardsRunouts() + ")",
                            NamedTextColor.AQUA));
                    selfLore.add(LoungeTexts.lore(
                            "  8ボール " + fSelf.billiards8BallWins() + "勝 | 9ボール " + fSelf.billiards9BallWins() + "勝",
                            NamedTextColor.GRAY));
                    selfLore.add(LoungeTexts.lore(
                            "ダーツ: " + fSelf.dartsWins() + "勝 / " + fSelf.dartsGames() + "戦 (最高CU "
                                    + fSelf.dartsBestCountup() + ")",
                            NamedTextColor.GREEN));
                    selfLore.add(LoungeTexts.lore(
                            "  180: " + fSelf.darts180Count() + "回 | Bull: " + fSelf.dartsBullsCount() + "回",
                            NamedTextColor.GRAY));
                    selfLore.add(LoungeTexts.lore(
                            "賭け収支: " + (fSelf.wagerNetMinor() >= 0 ? "+" : "")
                                    + LoungeTexts.formatCoins(fSelf.wagerNetMinor()),
                            fSelf.wagerNetMinor() >= 0 ? NamedTextColor.GOLD : NamedTextColor.RED));
                }
                inv.setItem(SLOT_STATS_SELF, button(Material.BOOK, player.getName() + " の戦績", NamedTextColor.GOLD, selfLore));
                inv.setItem(SLOT_STATS_TOP_BILLIARDS, button(
                        Material.GOLD_INGOT,
                        "ビリヤード勝利数 TOP 5",
                        NamedTextColor.YELLOW,
                        formatRankingLore(fTopB, RankMetric.BILLIARDS_WINS)));
                inv.setItem(SLOT_STATS_TOP_DARTS, button(
                        Material.ARROW,
                        "ダーツ勝利数 TOP 5",
                        NamedTextColor.AQUA,
                        formatRankingLore(fTopD, RankMetric.DARTS_WINS)));
                inv.setItem(SLOT_STATS_TOP_COUNTUP, button(
                        Material.CLOCK,
                        "カウントアップ最高点 TOP 5",
                        NamedTextColor.GREEN,
                        formatRankingLore(fTopCu, RankMetric.DARTS_COUNTUP)));

                if (returnInstallId != null) {
                    inv.setItem(SLOT_STATS_BACK, button(Material.ARROW, "戻る", NamedTextColor.YELLOW, List.of()));
                }
                inv.setItem(SLOT_CLOSE, button(Material.DARK_OAK_DOOR, "閉じる", NamedTextColor.RED, List.of()));
                player.openInventory(inv);
            };
            if (Bukkit.isPrimaryThread()) {
                openTask.run();
            } else if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, openTask);
            }
        };
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, fetchAndOpen);
        } else {
            fetchAndOpen.run();
        }
    }

    // ---- Inventory Protection & Click Handling ----

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (!(holder instanceof BilliardMenuHolder)
                && !(holder instanceof DartMenuHolder)
                && !(holder instanceof StatsMenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null || event.getClickedInventory() != top) {
            return;
        }
        int slot = event.getRawSlot();
        playClick(player);

        if (holder instanceof BilliardMenuHolder bm) {
            handleBilliardClick(player, bm.installId(), slot);
        } else if (holder instanceof DartMenuHolder dm) {
            handleDartClick(player, dm.installId(), slot);
        } else if (holder instanceof StatsMenuHolder sm) {
            handleStatsClick(player, sm.returnInstallId(), slot);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof BilliardMenuHolder
                || holder instanceof DartMenuHolder
                || holder instanceof StatsMenuHolder) {
            event.setCancelled(true);
        }
    }

    private void handleBilliardClick(Player player, String installId, int slot) {
        if (slot == SLOT_CLOSE) {
            player.closeInventory();
            return;
        }
        if (slot == SLOT_STATS) {
            openStatsMenu(player, installId);
            return;
        }
        if (slot == SLOT_PACK) {
            player.closeInventory();
            if (!resourcePackService.enabled()) {
                LoungeTexts.sendWarn(player, "現在 3D リソースパック配信は無効化されています。");
            } else {
                resourcePackService.sendTo(player);
                LoungeTexts.sendSuccess(player, "3D リソースパックを再送信しました。");
            }
            return;
        }
        InstallationRecord rec = installationManager.get(installId).orElse(null);
        if (rec == null) {
            player.closeInventory();
            LoungeTexts.sendError(player, "このビリヤード台はすでに撤去されています。");
            return;
        }

        UUID viewerId = player.getUniqueId();
        BilliardSession session = billiardManager.sessionForInstall(installId).orElse(null);

        switch (slot) {
            case SLOT_BILLIARD_SOLO_8 -> {
                player.closeInventory();
                billiardManager.startSoloGame(rec, player, BilliardRules.Mode.EIGHT_BALL);
            }
            case SLOT_BILLIARD_SOLO_9 -> {
                player.closeInventory();
                billiardManager.startSoloGame(rec, player, BilliardRules.Mode.NINE_BALL);
            }
            case SLOT_BILLIARD_PRACTICE -> {
                player.closeInventory();
                billiardManager.startSoloGame(rec, player, BilliardRules.Mode.PRACTICE);
            }
            case SLOT_BILLIARD_LOBBY_8 -> {
                player.closeInventory();
                if (session != null && session.state() == BilliardSession.State.LOBBY) {
                    if (viewerId.equals(session.hostUuid())) {
                        billiardManager.leaveOrForfeit(player, false);
                    } else {
                        billiardManager.joinLobby(installId, player);
                    }
                } else {
                    long stakeCoins = stakeAt(config.wagerStakesCoins(), billiardStakeIdx.getOrDefault(viewerId, 0));
                    billiardManager.openLobby(
                            rec, player, BilliardRules.Mode.EIGHT_BALL, LoungeConfig.coinsToMinor(stakeCoins));
                }
            }
            case SLOT_BILLIARD_LOBBY_9 -> {
                if (session != null && session.state() == BilliardSession.State.LOBBY) {
                    return;
                }
                player.closeInventory();
                long stakeCoins = stakeAt(config.wagerStakesCoins(), billiardStakeIdx.getOrDefault(viewerId, 0));
                billiardManager.openLobby(
                        rec, player, BilliardRules.Mode.NINE_BALL, LoungeConfig.coinsToMinor(stakeCoins));
            }
            case SLOT_BILLIARD_STAKE -> {
                int cur = billiardStakeIdx.getOrDefault(viewerId, 0);
                billiardStakeIdx.put(viewerId, nextStakeIndex(config.wagerStakesCoins(), cur));
                openBilliardMenu(player, rec);
            }
            case SLOT_BILLIARD_THEME -> {
                FeltTheme next = rec.feltTheme().next();
                if (installationManager.updateTheme(player, installId, next)) {
                    installationManager.get(installId).ifPresent(updated -> openBilliardMenu(player, updated));
                }
            }
            case SLOT_BILLIARD_LAMP -> {
                if (installationManager.toggleLamp(player, installId)) {
                    installationManager.get(installId).ifPresent(updated -> openBilliardMenu(player, updated));
                }
            }
            case SLOT_BILLIARD_PICKUP -> {
                player.closeInventory();
                installationManager.pickup(player, installId, player.hasPermission("fugu.lounge.admin"));
            }
            default -> {
            }
        }
    }

    private void handleDartClick(Player player, String installId, int slot) {
        if (slot == SLOT_CLOSE) {
            player.closeInventory();
            return;
        }
        if (slot == SLOT_STATS) {
            openStatsMenu(player, installId);
            return;
        }
        if (slot == SLOT_PACK) {
            player.closeInventory();
            if (!resourcePackService.enabled()) {
                LoungeTexts.sendWarn(player, "現在 3D リソースパック配信は無効化されています。");
            } else {
                resourcePackService.sendTo(player);
                LoungeTexts.sendSuccess(player, "3D リソースパックを再送信しました。");
            }
            return;
        }
        InstallationRecord rec = installationManager.get(installId).orElse(null);
        if (rec == null) {
            player.closeInventory();
            LoungeTexts.sendError(player, "このダーツボードはすでに撤去されています。");
            return;
        }

        UUID viewerId = player.getUniqueId();
        boolean doubleOut = dartDoubleOut.getOrDefault(viewerId, Boolean.TRUE);
        DartRules.Mode lobbyMode = dartLobbyMode.getOrDefault(viewerId, DartRules.Mode.X01_501);
        DartSession session = dartManager.sessionForInstall(installId).orElse(null);

        switch (slot) {
            case SLOT_DART_DOUBLE_OUT -> {
                dartDoubleOut.put(viewerId, !doubleOut);
                openDartMenu(player, rec);
            }
            case SLOT_DART_LOBBY_MODE -> {
                DartRules.Mode next = DART_MODES[(lobbyMode.ordinal() + 1) % DART_MODES.length];
                dartLobbyMode.put(viewerId, next);
                openDartMenu(player, rec);
            }
            case SLOT_DART_SOLO_501 -> {
                player.closeInventory();
                dartManager.startSoloGame(rec, player, DartRules.Mode.X01_501, doubleOut);
            }
            case SLOT_DART_SOLO_301 -> {
                player.closeInventory();
                dartManager.startSoloGame(rec, player, DartRules.Mode.X01_301, doubleOut);
            }
            case SLOT_DART_SOLO_COUNTUP -> {
                player.closeInventory();
                dartManager.startSoloGame(rec, player, DartRules.Mode.COUNT_UP, false);
            }
            case SLOT_DART_SOLO_CRICKET -> {
                player.closeInventory();
                dartManager.startSoloGame(rec, player, DartRules.Mode.CRICKET, false);
            }
            case SLOT_DART_LOBBY_2P -> {
                player.closeInventory();
                if (session != null && session.state() == DartSession.State.LOBBY) {
                    if (viewerId.equals(session.hostUuid())) {
                        dartManager.startLobbyNow(installId, player);
                    } else if (!session.playerUuids().contains(viewerId)) {
                        dartManager.openOrJoinLobby(
                                rec, player, session.mode(), session.doubleOut(), session.maxPlayers(), session.stakeMinor());
                    }
                } else {
                    long stakeCoins = stakeAt(config.wagerStakesCoins(), dartStakeIdx.getOrDefault(viewerId, 0));
                    dartManager.openOrJoinLobby(
                            rec, player, lobbyMode, doubleOut, 2, LoungeConfig.coinsToMinor(stakeCoins));
                }
            }
            case SLOT_DART_LOBBY_4P -> {
                player.closeInventory();
                if (session != null && session.state() == DartSession.State.LOBBY) {
                    if (session.playerUuids().contains(viewerId)) {
                        dartManager.leaveOrForfeit(player, false);
                    }
                } else {
                    dartManager.openOrJoinLobby(rec, player, lobbyMode, doubleOut, 4, 0L);
                }
            }
            case SLOT_DART_STAKE -> {
                int cur = dartStakeIdx.getOrDefault(viewerId, 0);
                dartStakeIdx.put(viewerId, nextStakeIndex(config.wagerStakesCoins(), cur));
                openDartMenu(player, rec);
            }
            case SLOT_DART_PICKUP -> {
                player.closeInventory();
                installationManager.pickup(player, installId, player.hasPermission("fugu.lounge.admin"));
            }
            default -> {
            }
        }
    }

    private void handleStatsClick(Player player, String returnInstallId, int slot) {
        if (slot == SLOT_CLOSE) {
            player.closeInventory();
            return;
        }
        if (slot == SLOT_STATS_BACK && returnInstallId != null) {
            InstallationRecord rec = installationManager.get(returnInstallId).orElse(null);
            if (rec != null) {
                openForInstallation(player, rec);
            } else {
                player.closeInventory();
            }
        }
    }

    // ---- Helpers ----

    private enum RankMetric { BILLIARDS_WINS, DARTS_WINS, DARTS_COUNTUP }

    private static List<Component> formatRankingLore(List<StatsRecord> rows, RankMetric metric) {
        if (rows == null || rows.isEmpty()) {
            return List.of(LoungeTexts.lore("まだ記録がありません", NamedTextColor.GRAY));
        }
        List<Component> out = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            StatsRecord r = rows.get(i);
            String value = switch (metric) {
                case BILLIARDS_WINS -> r.billiardsWins() + "勝 (" + r.billiardsGames() + "戦)";
                case DARTS_WINS -> r.dartsWins() + "勝 (180: " + r.darts180Count() + ")";
                case DARTS_COUNTUP -> r.dartsBestCountup() + " 点";
            };
            NamedTextColor color = i == 0 ? NamedTextColor.GOLD : (i <= 2 ? NamedTextColor.YELLOW : NamedTextColor.GRAY);
            out.add(LoungeTexts.lore((i + 1) + ". " + r.playerName() + " — " + value, color));
        }
        return out;
    }

    private static void fillFrame(Inventory inv) {
        ItemStack filler = new ItemStack(Material.GRAY_STAINED_GLASS_PANE);
        ItemMeta meta = filler.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.empty().decoration(TextDecoration.ITALIC, false));
            filler.setItemMeta(meta);
        }
        for (int i = 0; i < inv.getSize(); i++) {
            inv.setItem(i, filler);
        }
    }

    private static ItemStack button(Material mat, String name, NamedTextColor color, List<Component> lore) {
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(LoungeTexts.itemNameBold(name, color));
            if (lore != null && !lore.isEmpty()) {
                meta.lore(lore);
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    private static void playClick(Player player) {
        player.playSound(player.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.2f);
    }

    private static String resolvePlayerName(UUID uuid) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            return online.getName();
        }
        OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
        return offline.getName() != null ? offline.getName() : uuid.toString().substring(0, 8);
    }
}
