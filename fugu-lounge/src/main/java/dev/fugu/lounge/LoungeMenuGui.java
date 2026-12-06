package dev.fugu.lounge;

import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.billiards.BilliardSession;
import dev.fugu.lounge.cards.CardGameManager;
import dev.fugu.lounge.cards.CardGameSession;
import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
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

    private static final int SLOT_CARD_BOT_DIFF = 7;
    private static final int SLOT_CARD_LOBBY_GAME = 8;
    private static final int SLOT_CARD_SOLO_UNO = 10;
    private static final int SLOT_CARD_SOLO_DAIFUGO = 11;
    private static final int SLOT_CARD_SOLO_OLDMAID = 12;
    private static final int SLOT_CARD_SOLO_SEVENS = 13;
    private static final int SLOT_CARD_SOLO_SPEED = 14;
    private static final int SLOT_CARD_LOBBY_PRIMARY = 15;
    private static final int SLOT_CARD_LOBBY_SECONDARY = 16;
    private static final int SLOT_CARD_STAKE = 18;
    private static final int SLOT_CARD_THEME = 19;
    private static final int SLOT_CARD_LAMP = 20;
    private static final int SLOT_CARD_PICKUP = 21;

    private static final int SLOT_POKER_BOT_DIFF = 7;
    private static final int SLOT_POKER_MAX_PLAYERS = 8;
    private static final int SLOT_POKER_BOT_1 = 10;
    private static final int SLOT_POKER_BOT_3 = 11;
    private static final int SLOT_POKER_BOT_5 = 12;
    private static final int SLOT_POKER_LOBBY_PRIMARY = 15;
    private static final int SLOT_POKER_LOBBY_SECONDARY = 16;
    private static final int SLOT_POKER_STAKE = 18;
    private static final int SLOT_POKER_THEME = 19;
    private static final int SLOT_POKER_LAMP = 20;
    private static final int SLOT_POKER_PICKUP = 21;

    private static final DartRules.Mode[] DART_MODES = {
        DartRules.Mode.X01_501, DartRules.Mode.X01_301, DartRules.Mode.COUNT_UP, DartRules.Mode.CRICKET
    };
    private static final CardGameType[] CARD_TABLE_MODES = {
        CardGameType.UNO, CardGameType.DAIFUGO, CardGameType.OLD_MAID, CardGameType.SEVENS, CardGameType.SPEED
    };
    private static final BotDifficulty[] BOT_DIFFS = {
        BotDifficulty.EASY, BotDifficulty.NORMAL, BotDifficulty.HARD
    };
    private static final int[] POKER_SEAT_PRESETS = {2, 4, 6};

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

    public static final class CardMenuHolder implements InventoryHolder {
        private final String installId;
        private Inventory inventory;

        public CardMenuHolder(String installId) {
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

    public static final class PokerMenuHolder implements InventoryHolder {
        private final String installId;
        private Inventory inventory;

        public PokerMenuHolder(String installId) {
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
    private final CardGameManager cardGameManager;
    private final LoungeResourcePackService resourcePackService;

    private final Map<UUID, Integer> billiardStakeIdx = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> dartStakeIdx = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> dartDoubleOut = new ConcurrentHashMap<>();
    private final Map<UUID, DartRules.Mode> dartLobbyMode = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> cardStakeIdx = new ConcurrentHashMap<>();
    private final Map<UUID, BotDifficulty> cardBotDiff = new ConcurrentHashMap<>();
    private final Map<UUID, CardGameType> cardLobbyMode = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> pokerStakeIdx = new ConcurrentHashMap<>();
    private final Map<UUID, BotDifficulty> pokerBotDiff = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> pokerMaxSeats = new ConcurrentHashMap<>();

    public LoungeMenuGui(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            LoungeResourcePackService resourcePackService) {
        this(plugin, config, db, installationManager, billiardManager, dartManager, null, resourcePackService);
    }

    public LoungeMenuGui(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            LoungeResourcePackService resourcePackService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.billiardManager = Objects.requireNonNull(billiardManager, "billiardManager");
        this.dartManager = Objects.requireNonNull(dartManager, "dartManager");
        this.cardGameManager = cardGameManager;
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
        cardStakeIdx.remove(playerId);
        cardBotDiff.remove(playerId);
        cardLobbyMode.remove(playerId);
        pokerStakeIdx.remove(playerId);
        pokerBotDiff.remove(playerId);
        pokerMaxSeats.remove(playerId);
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

    public static Component cardMenuTitle() {
        return LoungeTexts.guiTitle("カードテーブル メニュー");
    }

    public static Component pokerMenuTitle() {
        return LoungeTexts.guiTitle("ポーカーテーブル メニュー");
    }

    public static Component statsMenuTitle() {
        return LoungeTexts.guiTitle("ラウンジ 戦績・ランキング");
    }

    // ---- Opening Menus ----

    public void openForInstallation(Player player, InstallationRecord rec) {
        if (player == null || rec == null) {
            return;
        }
        switch (rec.type()) {
            case BILLIARDS -> openBilliardMenu(player, rec);
            case DARTS -> openDartMenu(player, rec);
            case CARD_TABLE -> openCardMenu(player, rec);
            case POKER_TABLE -> openPokerMenu(player, rec);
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

    public void openCardMenu(Player player, InstallationRecord rec) {
        CardMenuHolder holder = new CardMenuHolder(rec.id());
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, cardMenuTitle());
        holder.inventory = inv;
        fillFrame(inv);

        UUID viewerId = player.getUniqueId();
        boolean isOwnerOrAdmin = viewerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        CardGameSession session = cardGameManager != null ? cardGameManager.sessionForInstall(rec.id()).orElse(null) : null;
        BotDifficulty diff = cardBotDiff.getOrDefault(viewerId, BotDifficulty.NORMAL);
        CardGameType lobbyGame = cardLobbyMode.getOrDefault(viewerId, CardGameType.UNO);
        long stakeCoins = stakeAt(config.wagerStakesCoins(), cardStakeIdx.getOrDefault(viewerId, 0));
        String ownerName = resolvePlayerName(rec.owner());

        List<Component> infoLore = new ArrayList<>();
        infoLore.add(LoungeTexts.lore("ID: " + rec.id().substring(0, 8), NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("所有者: " + ownerName, NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("ラシャ色: " + rec.feltTheme().displayName(), NamedTextColor.AQUA));
        infoLore.add(LoungeTexts.lore("ランプ: " + (rec.lampEnabled() ? "ON" : "OFF"), NamedTextColor.YELLOW));
        if (session != null) {
            infoLore.add(LoungeTexts.lore("状態: " + session.gameType().displayNameJp() + " — " + session.lastEvent(), NamedTextColor.GREEN));
        } else {
            infoLore.add(LoungeTexts.lore("状態: 待機中 (プレイ可能)", NamedTextColor.GREEN));
        }
        inv.setItem(SLOT_INFO, button(Material.SPRUCE_SLAB, "カードテーブル", NamedTextColor.GOLD, infoLore));

        inv.setItem(SLOT_CARD_BOT_DIFF, button(Material.COMPARATOR, "AI難易度: " + botDiffLabel(diff), NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("ソロ(AI戦)の強さを切替", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで 初級→中級→上級", NamedTextColor.YELLOW))));
        inv.setItem(SLOT_CARD_LOBBY_GAME, button(Material.PAPER, "ロビー種目: " + lobbyGame.displayNameJp(), NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("対人ロビー作成時のゲーム", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで切替", NamedTextColor.YELLOW))));

        inv.setItem(SLOT_CARD_SOLO_UNO, button(Material.RED_WOOL, "ソロ(AI戦): UNO", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("AI 3人と公式ルール UNO (無料)", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_CARD_SOLO_DAIFUGO, button(Material.DIAMOND, "ソロ(AI戦): 大富豪", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("革命・8切り・縛り・階段・スペ3返し", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_CARD_SOLO_OLDMAID, button(Material.SKELETON_SKULL, "ソロ(AI戦): ババ抜き", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("AI 3人とババ抜き (無料)", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_CARD_SOLO_SEVENS, button(Material.GOLD_NUGGET, "ソロ(AI戦): 7並べ", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("パス3回まで・4回目ドボン", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));
        inv.setItem(SLOT_CARD_SOLO_SPEED, button(Material.FEATHER, "ソロ(AI戦): スピード", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("AI 1人とリアルタイム勝負 (無料)", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始", NamedTextColor.GREEN))));

        if (session != null && session.state() == CardGameSession.State.LOBBY) {
            boolean inLobby = session.involvesHuman(viewerId);
            boolean isHost = viewerId.equals(session.hostUuid());
            String stakeLabel = session.stakeMinor() > 0L ? LoungeTexts.formatCoins(session.stakeMinor()) : "無料 (0 コイン)";
            if (isHost) {
                inv.setItem(SLOT_CARD_LOBBY_PRIMARY, button(Material.LIME_CONCRETE, "今すぐ試合開始", NamedTextColor.GREEN, List.of(
                        LoungeTexts.lore("種目: " + session.gameType().displayNameJp(), NamedTextColor.AQUA),
                        LoungeTexts.lore("参加者: " + session.seatCount() + "/" + session.maxSeats() + "人", NamedTextColor.GRAY),
                        LoungeTexts.lore("賭け金: " + stakeLabel, NamedTextColor.GOLD))));
                inv.setItem(SLOT_CARD_LOBBY_SECONDARY, button(Material.RED_CONCRETE, "ロビーをキャンセル", NamedTextColor.RED, List.of(
                        LoungeTexts.lore("クリックで解散", NamedTextColor.YELLOW))));
            } else if (inLobby) {
                inv.setItem(SLOT_CARD_LOBBY_PRIMARY, button(Material.YELLOW_CONCRETE, "ロビー待機中...", NamedTextColor.YELLOW, List.of(
                        LoungeTexts.lore("参加者: " + session.seatCount() + "/" + session.maxSeats() + "人", NamedTextColor.GRAY))));
                inv.setItem(SLOT_CARD_LOBBY_SECONDARY, button(Material.RED_CONCRETE, "ロビーから退出", NamedTextColor.RED, List.of(
                        LoungeTexts.lore("クリックで退出", NamedTextColor.YELLOW))));
            } else {
                inv.setItem(SLOT_CARD_LOBBY_PRIMARY, button(Material.LIME_CONCRETE, "このロビーに参加する", NamedTextColor.GREEN, List.of(
                        LoungeTexts.lore("種目: " + session.gameType().displayNameJp(), NamedTextColor.AQUA),
                        LoungeTexts.lore("参加者: " + session.seatCount() + "/" + session.maxSeats() + "人", NamedTextColor.GRAY),
                        LoungeTexts.lore("賭け金: " + stakeLabel, NamedTextColor.GOLD))));
                inv.setItem(SLOT_CARD_LOBBY_SECONDARY, button(Material.GRAY_DYE, "ロビー募集中", NamedTextColor.GRAY, List.of(
                        LoungeTexts.lore("左の緑ボタンから参加できます", NamedTextColor.GRAY))));
            }
        } else {
            String stakeLabel = stakeCoins > 0L ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins)) : "無料 (0 コイン)";
            int cap = lobbyGame == CardGameType.SPEED ? 2 : 4;
            inv.setItem(SLOT_CARD_LOBBY_PRIMARY, button(Material.IRON_SWORD, "対人ロビーを開く (" + cap + "人)", NamedTextColor.YELLOW, List.of(
                    LoungeTexts.lore("種目: " + lobbyGame.displayNameJp(), NamedTextColor.AQUA),
                    LoungeTexts.lore("賭け金: " + stakeLabel, NamedTextColor.GOLD),
                    LoungeTexts.lore("クリックでロビー作成", NamedTextColor.GREEN))));
            inv.setItem(SLOT_CARD_LOBBY_SECONDARY, button(Material.GRAY_DYE, "チャットコマンド操作", NamedTextColor.GRAY, List.of(
                    LoungeTexts.lore("/lounge play <uno|daifugo|oldmaid|sevens|speed>", NamedTextColor.AQUA),
                    LoungeTexts.lore("/lounge card <play|draw|pass|uno>", NamedTextColor.GRAY))));
        }

        String curStakeText = stakeCoins > 0L ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins)) : "0 コイン (無料)";
        inv.setItem(SLOT_CARD_STAKE, button(Material.EMERALD, "賭け金設定: " + curStakeText, NamedTextColor.GOLD, List.of(
                LoungeTexts.lore("クリックで賭け金額を切替", NamedTextColor.GRAY),
                LoungeTexts.lore("候補: " + formatStakeCandidates(config.wagerStakesCoins()), NamedTextColor.AQUA))));
        inv.setItem(SLOT_CARD_THEME, feltThemeButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_CARD_LAMP, lampButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_CARD_PICKUP, button(Material.CHEST_MINECART, "カードテーブルを回収",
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

    public void openPokerMenu(Player player, InstallationRecord rec) {
        PokerMenuHolder holder = new PokerMenuHolder(rec.id());
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, pokerMenuTitle());
        holder.inventory = inv;
        fillFrame(inv);

        UUID viewerId = player.getUniqueId();
        boolean isOwnerOrAdmin = viewerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        CardGameSession session = cardGameManager != null ? cardGameManager.sessionForInstall(rec.id()).orElse(null) : null;
        BotDifficulty diff = pokerBotDiff.getOrDefault(viewerId, BotDifficulty.NORMAL);
        int maxSeats = pokerMaxSeats.getOrDefault(viewerId, 4);
        long stakeCoins = stakeAt(config.wagerStakesCoins(), pokerStakeIdx.getOrDefault(viewerId, 0));
        String ownerName = resolvePlayerName(rec.owner());

        List<Component> infoLore = new ArrayList<>();
        infoLore.add(LoungeTexts.lore("ID: " + rec.id().substring(0, 8), NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("所有者: " + ownerName, NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("ラシャ色: " + rec.feltTheme().displayName(), NamedTextColor.AQUA));
        infoLore.add(LoungeTexts.lore("ランプ: " + (rec.lampEnabled() ? "ON" : "OFF"), NamedTextColor.YELLOW));
        infoLore.add(LoungeTexts.lore("ブラインド: SB 10 / BB 20 (初期1,000)", NamedTextColor.GOLD));
        if (session != null) {
            infoLore.add(LoungeTexts.lore("状態: " + session.lastEvent(), NamedTextColor.GREEN));
        } else {
            infoLore.add(LoungeTexts.lore("状態: 待機中 (プレイ可能)", NamedTextColor.GREEN));
        }
        inv.setItem(SLOT_INFO, button(Material.CRIMSON_SLAB, "ポーカーテーブル", NamedTextColor.GOLD, infoLore));

        inv.setItem(SLOT_POKER_BOT_DIFF, button(Material.COMPARATOR, "AI難易度: " + botDiffLabel(diff), NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("クリックで 初級→中級→上級", NamedTextColor.YELLOW))));
        inv.setItem(SLOT_POKER_MAX_PLAYERS, button(Material.PLAYER_HEAD, "ロビー最大人数: " + maxSeats + "人", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("クリックで 2人→4人→6人", NamedTextColor.YELLOW))));

        inv.setItem(SLOT_POKER_BOT_1, button(Material.IRON_INGOT, "ソロ(AI戦): ヘッズアップ (2人)", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("AI 1人とノーリミット・ホールデム", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始 (無料)", NamedTextColor.GREEN))));
        inv.setItem(SLOT_POKER_BOT_3, button(Material.GOLD_INGOT, "ソロ(AI戦): 4人テーブル", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("AI 3人とノーリミット・ホールデム", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始 (無料)", NamedTextColor.GREEN))));
        inv.setItem(SLOT_POKER_BOT_5, button(Material.DIAMOND, "ソロ(AI戦): 6人フルリング", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("AI 5人とノーリミット・ホールデム", NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで開始 (無料)", NamedTextColor.GREEN))));

        if (session != null && session.state() == CardGameSession.State.LOBBY) {
            boolean inLobby = session.involvesHuman(viewerId);
            boolean isHost = viewerId.equals(session.hostUuid());
            String stakeLabel = session.stakeMinor() > 0L ? LoungeTexts.formatCoins(session.stakeMinor()) : "無料 (0 コイン)";
            if (isHost) {
                inv.setItem(SLOT_POKER_LOBBY_PRIMARY, button(Material.LIME_CONCRETE, "今すぐ試合開始", NamedTextColor.GREEN, List.of(
                        LoungeTexts.lore("参加者: " + session.seatCount() + "/" + session.maxSeats() + "人", NamedTextColor.GRAY),
                        LoungeTexts.lore("バイイン賭け金: " + stakeLabel, NamedTextColor.GOLD))));
                inv.setItem(SLOT_POKER_LOBBY_SECONDARY, button(Material.RED_CONCRETE, "ロビーをキャンセル", NamedTextColor.RED, List.of(
                        LoungeTexts.lore("クリックで解散", NamedTextColor.YELLOW))));
            } else if (inLobby) {
                inv.setItem(SLOT_POKER_LOBBY_PRIMARY, button(Material.YELLOW_CONCRETE, "ロビー待機中...", NamedTextColor.YELLOW, List.of(
                        LoungeTexts.lore("参加者: " + session.seatCount() + "/" + session.maxSeats() + "人", NamedTextColor.GRAY))));
                inv.setItem(SLOT_POKER_LOBBY_SECONDARY, button(Material.RED_CONCRETE, "ロビーから退出", NamedTextColor.RED, List.of(
                        LoungeTexts.lore("クリックで退出", NamedTextColor.YELLOW))));
            } else {
                inv.setItem(SLOT_POKER_LOBBY_PRIMARY, button(Material.LIME_CONCRETE, "この卓に参加する", NamedTextColor.GREEN, List.of(
                        LoungeTexts.lore("参加者: " + session.seatCount() + "/" + session.maxSeats() + "人", NamedTextColor.GRAY),
                        LoungeTexts.lore("バイイン賭け金: " + stakeLabel, NamedTextColor.GOLD))));
                inv.setItem(SLOT_POKER_LOBBY_SECONDARY, button(Material.GRAY_DYE, "ロビー募集中", NamedTextColor.GRAY, List.of(
                        LoungeTexts.lore("左の緑ボタンから参加できます", NamedTextColor.GRAY))));
            }
        } else {
            String stakeLabel = stakeCoins > 0L ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins)) : "無料 (0 コイン)";
            inv.setItem(SLOT_POKER_LOBBY_PRIMARY, button(Material.GOLDEN_SWORD, "対人ポーカー卓を開く (" + maxSeats + "人)", NamedTextColor.YELLOW, List.of(
                    LoungeTexts.lore("バイイン賭け金: " + stakeLabel, NamedTextColor.GOLD),
                    LoungeTexts.lore("クリックでロビー作成", NamedTextColor.GREEN))));
            inv.setItem(SLOT_POKER_LOBBY_SECONDARY, button(Material.GRAY_DYE, "チャットコマンド操作", NamedTextColor.GRAY, List.of(
                    LoungeTexts.lore("/lounge poker <fold|check|call|raise|allin|next>", NamedTextColor.AQUA))));
        }

        String curStakeText = stakeCoins > 0L ? LoungeTexts.formatCoins(LoungeConfig.coinsToMinor(stakeCoins)) : "0 コイン (無料)";
        inv.setItem(SLOT_POKER_STAKE, button(Material.EMERALD, "バイイン賭け金: " + curStakeText, NamedTextColor.GOLD, List.of(
                LoungeTexts.lore("クリックで賭け金額を切替", NamedTextColor.GRAY),
                LoungeTexts.lore("候補: " + formatStakeCandidates(config.wagerStakesCoins()), NamedTextColor.AQUA))));
        inv.setItem(SLOT_POKER_THEME, feltThemeButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_POKER_LAMP, lampButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_POKER_PICKUP, button(Material.CHEST_MINECART, "ポーカーテーブルを回収",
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
                            "カード: " + fSelf.cardGamesPlayed() + "戦 (UNO:" + fSelf.unoWins()
                                    + " 大富豪:" + fSelf.daifugoWins() + " ババ:" + fSelf.oldMaidWins()
                                    + " 7並べ:" + fSelf.sevensWins() + " スピード:" + fSelf.speedWins() + ")",
                            NamedTextColor.YELLOW));
                    selfLore.add(LoungeTexts.lore(
                            "ポーカー: " + fSelf.pokerWins() + "勝 (ハンド勝: " + fSelf.pokerHandsWon() + ")",
                            NamedTextColor.LIGHT_PURPLE));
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
                && !(holder instanceof CardMenuHolder)
                && !(holder instanceof PokerMenuHolder)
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
        } else if (holder instanceof CardMenuHolder cm) {
            handleCardClick(player, cm.installId(), slot);
        } else if (holder instanceof PokerMenuHolder pm) {
            handlePokerClick(player, pm.installId(), slot);
        } else if (holder instanceof StatsMenuHolder sm) {
            handleStatsClick(player, sm.returnInstallId(), slot);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder();
        if (holder instanceof BilliardMenuHolder
                || holder instanceof DartMenuHolder
                || holder instanceof CardMenuHolder
                || holder instanceof PokerMenuHolder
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

    private void handleCardClick(Player player, String installId, int slot) {
        if (handleCommonMenuSlots(player, installId, slot)) {
            return;
        }
        InstallationRecord rec = installationManager.get(installId).orElse(null);
        if (rec == null) {
            player.closeInventory();
            LoungeTexts.sendError(player, "このカードテーブルはすでに撤去されています。");
            return;
        }
        if (cardGameManager == null) {
            player.closeInventory();
            return;
        }
        UUID viewerId = player.getUniqueId();
        BotDifficulty diff = cardBotDiff.getOrDefault(viewerId, BotDifficulty.NORMAL);
        CardGameType lobbyGame = cardLobbyMode.getOrDefault(viewerId, CardGameType.UNO);
        CardGameSession session = cardGameManager.sessionForInstall(installId).orElse(null);

        switch (slot) {
            case SLOT_CARD_BOT_DIFF -> {
                cardBotDiff.put(viewerId, nextBotDiff(diff));
                openCardMenu(player, rec);
            }
            case SLOT_CARD_LOBBY_GAME -> {
                int idx = 0;
                for (int i = 0; i < CARD_TABLE_MODES.length; i++) {
                    if (CARD_TABLE_MODES[i] == lobbyGame) {
                        idx = (i + 1) % CARD_TABLE_MODES.length;
                        break;
                    }
                }
                cardLobbyMode.put(viewerId, CARD_TABLE_MODES[idx]);
                openCardMenu(player, rec);
            }
            case SLOT_CARD_SOLO_UNO -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.UNO, 3, diff);
            }
            case SLOT_CARD_SOLO_DAIFUGO -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.DAIFUGO, 3, diff);
            }
            case SLOT_CARD_SOLO_OLDMAID -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.OLD_MAID, 3, diff);
            }
            case SLOT_CARD_SOLO_SEVENS -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.SEVENS, 3, diff);
            }
            case SLOT_CARD_SOLO_SPEED -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.SPEED, 1, diff);
            }
            case SLOT_CARD_LOBBY_PRIMARY -> {
                player.closeInventory();
                if (session != null && session.state() == CardGameSession.State.LOBBY) {
                    if (viewerId.equals(session.hostUuid())) {
                        cardGameManager.startLobbyNow(installId, player);
                    } else if (!session.involvesHuman(viewerId)) {
                        cardGameManager.joinLobby(installId, player);
                    }
                } else {
                    long stakeCoins = stakeAt(config.wagerStakesCoins(), cardStakeIdx.getOrDefault(viewerId, 0));
                    int maxP = lobbyGame == CardGameType.SPEED ? 2 : 4;
                    cardGameManager.openLobby(
                            rec, player, lobbyGame, maxP, LoungeConfig.coinsToMinor(stakeCoins), false, diff);
                }
            }
            case SLOT_CARD_LOBBY_SECONDARY -> {
                if (session != null && session.state() == CardGameSession.State.LOBBY && session.involvesHuman(viewerId)) {
                    player.closeInventory();
                    cardGameManager.leaveOrForfeit(player, false);
                }
            }
            case SLOT_CARD_STAKE -> {
                int cur = cardStakeIdx.getOrDefault(viewerId, 0);
                cardStakeIdx.put(viewerId, nextStakeIndex(config.wagerStakesCoins(), cur));
                openCardMenu(player, rec);
            }
            case SLOT_CARD_THEME -> {
                if (installationManager.updateTheme(player, installId, rec.feltTheme().next())) {
                    installationManager.get(installId).ifPresent(updated -> openCardMenu(player, updated));
                }
            }
            case SLOT_CARD_LAMP -> {
                if (installationManager.toggleLamp(player, installId)) {
                    installationManager.get(installId).ifPresent(updated -> openCardMenu(player, updated));
                }
            }
            case SLOT_CARD_PICKUP -> {
                player.closeInventory();
                installationManager.pickup(player, installId, player.hasPermission("fugu.lounge.admin"));
            }
            default -> {}
        }
    }

    private void handlePokerClick(Player player, String installId, int slot) {
        if (handleCommonMenuSlots(player, installId, slot)) {
            return;
        }
        InstallationRecord rec = installationManager.get(installId).orElse(null);
        if (rec == null) {
            player.closeInventory();
            LoungeTexts.sendError(player, "このポーカーテーブルはすでに撤去されています。");
            return;
        }
        if (cardGameManager == null) {
            player.closeInventory();
            return;
        }
        UUID viewerId = player.getUniqueId();
        BotDifficulty diff = pokerBotDiff.getOrDefault(viewerId, BotDifficulty.NORMAL);
        int maxSeats = pokerMaxSeats.getOrDefault(viewerId, 4);
        CardGameSession session = cardGameManager.sessionForInstall(installId).orElse(null);

        switch (slot) {
            case SLOT_POKER_BOT_DIFF -> {
                pokerBotDiff.put(viewerId, nextBotDiff(diff));
                openPokerMenu(player, rec);
            }
            case SLOT_POKER_MAX_PLAYERS -> {
                int next = 4;
                for (int i = 0; i < POKER_SEAT_PRESETS.length; i++) {
                    if (POKER_SEAT_PRESETS[i] == maxSeats) {
                        next = POKER_SEAT_PRESETS[(i + 1) % POKER_SEAT_PRESETS.length];
                        break;
                    }
                }
                pokerMaxSeats.put(viewerId, next);
                openPokerMenu(player, rec);
            }
            case SLOT_POKER_BOT_1 -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.TEXAS_HOLDEM, 1, diff);
            }
            case SLOT_POKER_BOT_3 -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.TEXAS_HOLDEM, 3, diff);
            }
            case SLOT_POKER_BOT_5 -> {
                player.closeInventory();
                cardGameManager.startSoloWithBots(rec, player, CardGameType.TEXAS_HOLDEM, 5, diff);
            }
            case SLOT_POKER_LOBBY_PRIMARY -> {
                player.closeInventory();
                if (session != null && session.state() == CardGameSession.State.LOBBY) {
                    if (viewerId.equals(session.hostUuid())) {
                        cardGameManager.startLobbyNow(installId, player);
                    } else if (!session.involvesHuman(viewerId)) {
                        cardGameManager.joinLobby(installId, player);
                    }
                } else {
                    long stakeCoins = stakeAt(config.wagerStakesCoins(), pokerStakeIdx.getOrDefault(viewerId, 0));
                    cardGameManager.openLobby(
                            rec, player, CardGameType.TEXAS_HOLDEM, maxSeats, LoungeConfig.coinsToMinor(stakeCoins), false, diff);
                }
            }
            case SLOT_POKER_LOBBY_SECONDARY -> {
                if (session != null && session.state() == CardGameSession.State.LOBBY && session.involvesHuman(viewerId)) {
                    player.closeInventory();
                    cardGameManager.leaveOrForfeit(player, false);
                }
            }
            case SLOT_POKER_STAKE -> {
                int cur = pokerStakeIdx.getOrDefault(viewerId, 0);
                pokerStakeIdx.put(viewerId, nextStakeIndex(config.wagerStakesCoins(), cur));
                openPokerMenu(player, rec);
            }
            case SLOT_POKER_THEME -> {
                if (installationManager.updateTheme(player, installId, rec.feltTheme().next())) {
                    installationManager.get(installId).ifPresent(updated -> openPokerMenu(player, updated));
                }
            }
            case SLOT_POKER_LAMP -> {
                if (installationManager.toggleLamp(player, installId)) {
                    installationManager.get(installId).ifPresent(updated -> openPokerMenu(player, updated));
                }
            }
            case SLOT_POKER_PICKUP -> {
                player.closeInventory();
                installationManager.pickup(player, installId, player.hasPermission("fugu.lounge.admin"));
            }
            default -> {}
        }
    }

    private boolean handleCommonMenuSlots(Player player, String installId, int slot) {
        if (slot == SLOT_CLOSE) {
            player.closeInventory();
            return true;
        }
        if (slot == SLOT_STATS) {
            openStatsMenu(player, installId);
            return true;
        }
        if (slot == SLOT_PACK) {
            player.closeInventory();
            if (!resourcePackService.enabled()) {
                LoungeTexts.sendWarn(player, "現在 3D リソースパック配信は無効化されています。");
            } else {
                resourcePackService.sendTo(player);
                LoungeTexts.sendSuccess(player, "3D リソースパックを再送信しました。");
            }
            return true;
        }
        return false;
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

    private static ItemStack feltThemeButton(InstallationRecord rec, boolean isOwnerOrAdmin) {
        Material feltMat = switch (rec.feltTheme()) {
            case GREEN -> Material.GREEN_CARPET;
            case NAVY -> Material.BLUE_CARPET;
            case WINE -> Material.RED_CARPET;
        };
        return button(
                feltMat,
                "ラシャ色: " + rec.feltTheme().displayName(),
                isOwnerOrAdmin ? NamedTextColor.AQUA : NamedTextColor.GRAY,
                isOwnerOrAdmin
                        ? List.of(LoungeTexts.lore("クリックで 緑 → 紺 → 赤 に切替", NamedTextColor.GRAY))
                        : List.of(LoungeTexts.lore("所有者/管理者のみ変更可", NamedTextColor.RED)));
    }

    private static ItemStack lampButton(InstallationRecord rec, boolean isOwnerOrAdmin) {
        return button(
                rec.lampEnabled() ? Material.LANTERN : Material.SOUL_LANTERN,
                "頭上ランプ: " + (rec.lampEnabled() ? "ON" : "OFF"),
                isOwnerOrAdmin ? NamedTextColor.YELLOW : NamedTextColor.GRAY,
                isOwnerOrAdmin
                        ? List.of(LoungeTexts.lore("クリックで点灯 / 消灯を切替", NamedTextColor.GRAY))
                        : List.of(LoungeTexts.lore("所有者/管理者のみ変更可", NamedTextColor.RED)));
    }

    private static String botDiffLabel(BotDifficulty diff) {
        return switch (diff) {
            case EASY -> "初級";
            case NORMAL -> "中級";
            case HARD -> "上級";
        };
    }

    private static BotDifficulty nextBotDiff(BotDifficulty diff) {
        return BOT_DIFFS[(diff.ordinal() + 1) % BOT_DIFFS.length];
    }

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
