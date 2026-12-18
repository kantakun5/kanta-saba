package dev.fugu.lounge;

import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.billiards.BilliardSession;
import dev.fugu.lounge.blackjack.BlackjackManager;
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
import dev.fugu.lounge.lifegame.LifeGameManager;
import dev.fugu.lounge.pack.LoungeResourcePackService;
import dev.fugu.lounge.roulette.RouletteBetSpot;
import dev.fugu.lounge.roulette.RouletteManager;
import dev.fugu.lounge.roulette.RouletteTableEngine.ActionResult;
import dev.fugu.lounge.roulette.RouletteTableEngine.Phase;
import dev.fugu.lounge.roulette.RouletteTableEngine.PlayerSeat;
import dev.fugu.lounge.roulette.RouletteWheel;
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
    private static final long[] ROULETTE_CHIPS = {100L, 500L, 1_000L, 5_000L, 10_000L};

    private static final int ROULETTE_MENU_SIZE = 54;
    private static final int SLOT_RL_MODE = 7;
    private static final int SLOT_RL_CHIP = 8;
    private static final int SLOT_RL_BET_RED = 10;
    private static final int SLOT_RL_BET_BLACK = 11;
    private static final int SLOT_RL_BET_EVEN = 12;
    private static final int SLOT_RL_BET_ODD = 13;
    private static final int SLOT_RL_BET_LOW = 14;
    private static final int SLOT_RL_BET_HIGH = 15;
    private static final int SLOT_RL_BET_DOZ1 = 19;
    private static final int SLOT_RL_BET_DOZ2 = 20;
    private static final int SLOT_RL_BET_DOZ3 = 21;
    private static final int SLOT_RL_BET_ZERO = 23;
    private static final int SLOT_RL_BET_SPLIT_17_20 = 24;
    private static final int SLOT_RL_BET_CORNER_1245 = 25;
    private static final int SLOT_RL_UNDO = 28;
    private static final int SLOT_RL_CLEAR = 29;
    private static final int SLOT_RL_REBET = 30;
    private static final int SLOT_RL_DOUBLE = 31;
    private static final int SLOT_RL_SPIN = 33;
    private static final int SLOT_RL_RESET_PRACTICE = 35;
    private static final int SLOT_RL_THEME = 37;
    private static final int SLOT_RL_LAMP = 38;
    private static final int SLOT_RL_PICKUP = 39;
    private static final int SLOT_RL_CLI_GUIDE = 41;
    private static final int SLOT_RL_LEAVE = 43;
    private static final int SLOT_RL_STATS = 49;
    private static final int SLOT_RL_PACK = 52;
    private static final int SLOT_RL_CLOSE = 53;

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

    public static final class RouletteMenuHolder implements InventoryHolder {
        private final String installId;
        private Inventory inventory;

        public RouletteMenuHolder(String installId) {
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

    public static final class BlackjackMenuHolder implements InventoryHolder {
        private final String installId;
        private Inventory inventory;

        public BlackjackMenuHolder(String installId) {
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

    public static final class LifeGameMenuHolder implements InventoryHolder {
        private final String installId;
        private Inventory inventory;

        public LifeGameMenuHolder(String installId) {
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
    private final RouletteManager rouletteManager;
    private final BlackjackManager blackjackManager;
    private volatile LifeGameManager lifeGameManager;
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
    private final Map<UUID, Integer> rouletteChipIdx = new ConcurrentHashMap<>();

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
        this(plugin, config, db, installationManager, billiardManager, dartManager, cardGameManager, null, resourcePackService);
    }

    public LoungeMenuGui(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            LoungeResourcePackService resourcePackService) {
        this(plugin, config, db, installationManager, billiardManager, dartManager, cardGameManager, rouletteManager, null, resourcePackService);
    }

    public LoungeMenuGui(
            JavaPlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            BlackjackManager blackjackManager,
            LoungeResourcePackService resourcePackService) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.billiardManager = Objects.requireNonNull(billiardManager, "billiardManager");
        this.dartManager = Objects.requireNonNull(dartManager, "dartManager");
        this.cardGameManager = cardGameManager;
        this.rouletteManager = rouletteManager;
        this.blackjackManager = blackjackManager;
        this.resourcePackService = Objects.requireNonNull(resourcePackService, "resourcePackService");
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    public void setLifeGameManager(LifeGameManager lifeGameManager) {
        this.lifeGameManager = lifeGameManager;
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
        rouletteChipIdx.remove(playerId);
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

    public static Component rouletteMenuTitle() {
        return LoungeTexts.guiTitle("ルーレットテーブル メニュー");
    }

    public static Component blackjackMenuTitle() {
        return LoungeTexts.guiTitle("ブラックジャックテーブル 設定");
    }

    public static Component lifeGameMenuTitle() {
        return LoungeTexts.guiTitle("フグ人生ゲーム卓 設定");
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
            case ROULETTE_TABLE -> openRouletteMenu(player, rec);
            case BLACKJACK_TABLE -> openBlackjackMenu(player, rec);
            case LIFE_GAME_TABLE -> openLifeGameMenu(player, rec);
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

    public void openRouletteMenu(Player player, InstallationRecord rec) {
        UUID viewerId = player.getUniqueId();
        if (rouletteManager != null && !rec.id().equals(rouletteManager.activeInstallIdForPlayer(viewerId))) {
            ActionResult seatRes = rouletteManager.seatOrOpen(player, rec, true);
            if (!seatRes.ok()) {
                LoungeTexts.sendError(player, seatRes.messageJp());
            }
        }

        RouletteMenuHolder holder = new RouletteMenuHolder(rec.id());
        Inventory inv = Bukkit.createInventory(holder, ROULETTE_MENU_SIZE, rouletteMenuTitle());
        holder.inventory = inv;
        fillFrame(inv);

        boolean isOwnerOrAdmin = viewerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        RouletteManager.TableRuntime rt = rouletteManager != null ? rouletteManager.runtimeForInstall(rec.id()).orElse(null) : null;
        PlayerSeat seat = rt != null ? rt.engine().seat(viewerId).orElse(null) : null;
        boolean practice = seat == null || seat.practiceMode();
        long chipCoins = ROULETTE_CHIPS[Math.floorMod(rouletteChipIdx.getOrDefault(viewerId, 0), ROULETTE_CHIPS.length)];
        long totalBet = seat != null ? seat.totalStagedCoins() : 0L;
        String unit = practice ? "チップ" : "コイン";
        String ownerName = resolvePlayerName(rec.owner());

        List<Component> infoLore = new ArrayList<>();
        infoLore.add(LoungeTexts.lore("ID: " + rec.id().substring(0, 8), NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("所有者: " + ownerName, NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("モード: " + (practice ? "練習モード (無料)" : "本番コインモード"),
                practice ? NamedTextColor.GREEN : NamedTextColor.GOLD));
        if (seat != null) {
            infoLore.add(LoungeTexts.lore(
                    "ベット合計: " + totalBet + unit + (practice ? " (残高: " + seat.practiceChips() + ")" : ""),
                    NamedTextColor.AQUA));
        }
        if (rt != null) {
            int win = rt.engine().activeWinningNumber();
            if (rt.engine().phase() == Phase.RESULT && RouletteWheel.isValidPocket(win)) {
                infoLore.add(LoungeTexts.lore("直近当選: " + RouletteWheel.pocketLabelJp(win), NamedTextColor.YELLOW));
            }
            List<Integer> hist = rt.engine().history();
            if (!hist.isEmpty()) {
                StringBuilder sb = new StringBuilder("履歴: ");
                int max = Math.min(8, hist.size());
                for (int i = 0; i < max; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(hist.get(i));
                }
                infoLore.add(LoungeTexts.lore(sb.toString(), NamedTextColor.GRAY));
            }
        }
        inv.setItem(SLOT_INFO, button(Material.MANGROVE_SLAB, "ヨーロピアンルーレット", NamedTextColor.GOLD, infoLore));

        inv.setItem(SLOT_RL_MODE, button(
                practice ? Material.SLIME_BALL : Material.GOLD_INGOT,
                "モード切替: " + (practice ? "練習モード" : "本番コイン"),
                practice ? NamedTextColor.GREEN : NamedTextColor.GOLD,
                List.of(
                        LoungeTexts.lore("クリックで 練習 ⇄ 本番コイン を切替", NamedTextColor.AQUA),
                        LoungeTexts.lore("※切替時に現在の未確定ベットはクリアされます", NamedTextColor.GRAY))));

        inv.setItem(SLOT_RL_CHIP, button(
                Material.EMERALD,
                "チップ額: " + chipCoins + " " + unit,
                NamedTextColor.GOLD,
                List.of(
                        LoungeTexts.lore("クリックで 100 / 500 / 1,000 / 5,000 / 10,000 切替", NamedTextColor.AQUA))));

        inv.setItem(SLOT_RL_BET_RED, rouletteSpotButton(Material.RED_CONCRETE, "RED", seat, chipCoins, unit, NamedTextColor.RED));
        inv.setItem(SLOT_RL_BET_BLACK, rouletteSpotButton(Material.BLACK_CONCRETE, "BLACK", seat, chipCoins, unit, NamedTextColor.WHITE));
        inv.setItem(SLOT_RL_BET_EVEN, rouletteSpotButton(Material.LIGHT_BLUE_CONCRETE, "EVEN", seat, chipCoins, unit, NamedTextColor.AQUA));
        inv.setItem(SLOT_RL_BET_ODD, rouletteSpotButton(Material.ORANGE_CONCRETE, "ODD", seat, chipCoins, unit, NamedTextColor.GOLD));
        inv.setItem(SLOT_RL_BET_LOW, rouletteSpotButton(Material.CYAN_CONCRETE, "LOW", seat, chipCoins, unit, NamedTextColor.AQUA));
        inv.setItem(SLOT_RL_BET_HIGH, rouletteSpotButton(Material.PURPLE_CONCRETE, "HIGH", seat, chipCoins, unit, NamedTextColor.LIGHT_PURPLE));
        inv.setItem(SLOT_RL_BET_DOZ1, rouletteSpotButton(Material.PAPER, "DOZ_1", seat, chipCoins, unit, NamedTextColor.YELLOW));
        inv.setItem(SLOT_RL_BET_DOZ2, rouletteSpotButton(Material.PAPER, "DOZ_2", seat, chipCoins, unit, NamedTextColor.YELLOW));
        inv.setItem(SLOT_RL_BET_DOZ3, rouletteSpotButton(Material.PAPER, "DOZ_3", seat, chipCoins, unit, NamedTextColor.YELLOW));
        inv.setItem(SLOT_RL_BET_ZERO, rouletteSpotButton(Material.LIME_CONCRETE, "S_0", seat, chipCoins, unit, NamedTextColor.GREEN));
        inv.setItem(SLOT_RL_BET_SPLIT_17_20, rouletteSpotButton(Material.YELLOW_CONCRETE, "H_17_20", seat, chipCoins, unit, NamedTextColor.GOLD));
        inv.setItem(SLOT_RL_BET_CORNER_1245, rouletteSpotButton(Material.GOLD_BLOCK, "C_1_2_4_5", seat, chipCoins, unit, NamedTextColor.GOLD));

        inv.setItem(SLOT_RL_UNDO, button(Material.SPECTRAL_ARROW, "1手戻す (Undo)", NamedTextColor.YELLOW,
                List.of(LoungeTexts.lore("直前のベット操作を取り消します", NamedTextColor.GRAY))));
        inv.setItem(SLOT_RL_CLEAR, button(Material.BARRIER, "全ベットクリア", NamedTextColor.RED,
                List.of(LoungeTexts.lore("配置中のベットをすべて戻します", NamedTextColor.GRAY))));
        inv.setItem(SLOT_RL_REBET, button(Material.CLOCK, "前回と同額ベット (Rebet)", NamedTextColor.AQUA,
                List.of(LoungeTexts.lore("前回スピンのベット配置を再現", NamedTextColor.GRAY))));
        inv.setItem(SLOT_RL_DOUBLE, button(Material.GOLD_NUGGET, "全ベット2倍 (2x)", NamedTextColor.GOLD,
                List.of(LoungeTexts.lore("現在のベットをすべて2倍にします", NamedTextColor.GRAY))));
        inv.setItem(SLOT_RL_SPIN, button(Material.NETHER_STAR, "スピン開始！ (SPIN)", NamedTextColor.GREEN,
                List.of(
                        LoungeTexts.lore("現在の合計ベット: " + totalBet + " " + unit, NamedTextColor.GOLD),
                        LoungeTexts.lore("クリックで回転を開始します", NamedTextColor.AQUA))));
        inv.setItem(SLOT_RL_RESET_PRACTICE, button(Material.EXPERIENCE_BOTTLE, "練習チップを回復", NamedTextColor.GREEN,
                List.of(LoungeTexts.lore("練習モード時のチップを初期値に戻します", NamedTextColor.GRAY))));

        inv.setItem(SLOT_RL_THEME, feltThemeButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_RL_LAMP, lampButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_RL_PICKUP, button(Material.CHEST_MINECART, "ルーレットテーブルを回収",
                isOwnerOrAdmin ? NamedTextColor.RED : NamedTextColor.GRAY,
                isOwnerOrAdmin
                        ? List.of(LoungeTexts.lore("クリックで安全に撤去・回収", NamedTextColor.GRAY))
                        : List.of(LoungeTexts.lore("所有者/管理者のみ回収可", NamedTextColor.RED))));
        inv.setItem(SLOT_RL_CLI_GUIDE, button(Material.WRITTEN_BOOK, "任意の157スポットにベット (コマンド)", NamedTextColor.AQUA,
                List.of(
                        LoungeTexts.lore("/lounge roulette bet <スポット> <金額>", NamedTextColor.GOLD),
                        LoungeTexts.lore("例: 17 / 14/17 / 1/2/4/5 / doz1 / col3 / red", NamedTextColor.GRAY))));
        inv.setItem(SLOT_RL_LEAVE, button(Material.IRON_DOOR, "退席して閉じる", NamedTextColor.YELLOW,
                List.of(LoungeTexts.lore("テーブルの席を離れます", NamedTextColor.GRAY))));

        inv.setItem(SLOT_RL_STATS, button(Material.WRITABLE_BOOK, "戦績＆ランキング", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("クリックで自分の戦績と TOP 5 を表示", NamedTextColor.GRAY))));
        inv.setItem(SLOT_RL_PACK, button(Material.ITEM_FRAME, "3D パック再送信", NamedTextColor.GREEN, List.of(
                LoungeTexts.lore("モデルが見えない場合に再配信", NamedTextColor.GRAY))));
        inv.setItem(SLOT_RL_CLOSE, button(Material.DARK_OAK_DOOR, "閉じる", NamedTextColor.RED, List.of()));

        player.openInventory(inv);
    }

    private static final int SLOT_BJ_RULES = 11;
    private static final int SLOT_BJ_REFILL = 13;
    private static final int SLOT_BJ_LEAVE = 15;
    private static final int SLOT_BJ_THEME = 20;
    private static final int SLOT_BJ_LAMP = 22;
    private static final int SLOT_BJ_PICKUP = 24;

    public void openBlackjackMenu(Player player, InstallationRecord rec) {
        BlackjackMenuHolder holder = new BlackjackMenuHolder(rec.id());
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, blackjackMenuTitle());
        holder.inventory = inv;
        fillFrame(inv);

        UUID viewerId = player.getUniqueId();
        boolean isOwnerOrAdmin = viewerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        String ownerName = resolvePlayerName(rec.owner());

        List<Component> infoLore = new ArrayList<>();
        infoLore.add(LoungeTexts.lore("ID: " + rec.id().substring(0, 8), NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("所有者: " + ownerName, NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("ラシャ色: " + rec.feltTheme().displayName(), NamedTextColor.AQUA));
        infoLore.add(LoungeTexts.lore("ランプ: " + (rec.lampEnabled() ? "ON" : "OFF"), NamedTextColor.YELLOW));
        if (blackjackManager != null) {
            infoLore.add(LoungeTexts.lore("練習チップ残高: " + blackjackManager.practiceChips(viewerId), NamedTextColor.GREEN));
            infoLore.add(LoungeTexts.lore("選択中チップ: " + blackjackManager.selectedChipCoins(viewerId), NamedTextColor.GOLD));
        }
        inv.setItem(SLOT_INFO, button(Material.WARPED_SLAB, "ブラックジャックテーブル", NamedTextColor.GOLD, infoLore));

        inv.setItem(SLOT_BJ_RULES, button(Material.WRITTEN_BOOK, "3D ワールド直接操作ガイド", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("席: 右=ベット/HIT/保険 | 左=取消/STAND", NamedTextColor.WHITE),
                LoungeTexts.lore("シュー(左奥): 右=ディール | 左=練習補充/SURRENDER", NamedTextColor.WHITE),
                LoungeTexts.lore("トレイ(右奥): 右=チップ額/DOUBLE | 左=練習⇄本番/SPLIT", NamedTextColor.WHITE),
                LoungeTexts.lore("6デッキ / S17 / ナチュラルBJ 3:2 / 最大5人", NamedTextColor.GRAY))));

        inv.setItem(SLOT_BJ_REFILL, button(Material.EXPERIENCE_BOTTLE, "練習チップを補充", NamedTextColor.GREEN, List.of(
                LoungeTexts.lore("無料練習チップを初期値 (50,000) に補充します", NamedTextColor.GRAY))));

        inv.setItem(SLOT_BJ_LEAVE, button(Material.IRON_DOOR, "テーブルから退席", NamedTextColor.YELLOW, List.of(
                LoungeTexts.lore("着席中の席から離れます", NamedTextColor.GRAY))));

        inv.setItem(SLOT_BJ_THEME, feltThemeButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_BJ_LAMP, lampButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_BJ_PICKUP, button(
                Material.CHEST_MINECART,
                "ブラックジャックテーブルを回収",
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

    private static final int SLOT_LG_GUIDE = 11;
    private static final int SLOT_LG_SHOP = 13;
    private static final int SLOT_LG_LEAVE = 15;
    private static final int SLOT_LG_THEME = 19;
    private static final int SLOT_LG_LAMP = 20;
    private static final int SLOT_LG_PICKUP = 21;

    public void openLifeGameMenu(Player player, InstallationRecord rec) {
        LifeGameMenuHolder holder = new LifeGameMenuHolder(rec.id());
        Inventory inv = Bukkit.createInventory(holder, MENU_SIZE, lifeGameMenuTitle());
        holder.inventory = inv;
        fillFrame(inv);

        UUID viewerId = player.getUniqueId();
        boolean isOwnerOrAdmin = viewerId.equals(rec.owner()) || player.hasPermission("fugu.lounge.admin");
        String ownerName = resolvePlayerName(rec.owner());
        LifeGameManager.TableRuntime rt = lifeGameManager != null ? lifeGameManager.runtimeForInstall(rec.id()).orElse(null) : null;

        List<Component> infoLore = new ArrayList<>();
        infoLore.add(LoungeTexts.lore("ID: " + rec.id().substring(0, 8), NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("所有者: " + ownerName, NamedTextColor.GRAY));
        infoLore.add(LoungeTexts.lore("ラシャ色: " + rec.feltTheme().displayName(), NamedTextColor.AQUA));
        infoLore.add(LoungeTexts.lore("ランプ: " + (rec.lampEnabled() ? "ON" : "OFF"), NamedTextColor.YELLOW));
        if (rt != null) {
            infoLore.add(LoungeTexts.lore("状態: " + rt.state().name() + " (着席 " + rt.engine().getOccupiedCount() + "/6)", NamedTextColor.GREEN));
            infoLore.add(LoungeTexts.lore("コース: " + rt.engine().getCourse().displayName() + " | レート: " + rt.engine().getRateTier().displayName(), NamedTextColor.GOLD));
        } else {
            infoLore.add(LoungeTexts.lore("状態: 待機中 (プレイ可能)", NamedTextColor.GREEN));
        }
        inv.setItem(SLOT_INFO, button(Material.POLISHED_BLACKSTONE_SLAB, "3D フグ人生ゲーム卓", NamedTextColor.GOLD, infoLore));

        inv.setItem(SLOT_LG_GUIDE, button(Material.WRITTEN_BOOK, "操作＆コマンドガイド", NamedTextColor.AQUA, List.of(
                LoungeTexts.lore("中央ルーレット右クリック: 着席 / 手番即スピン", NamedTextColor.WHITE),
                LoungeTexts.lore("手前プレート右クリック: 専用 3D 盤面 UI", NamedTextColor.WHITE),
                LoungeTexts.lore("/lounge lifegame <join|ready|start|spin|status>", NamedTextColor.GOLD),
                LoungeTexts.lore("/lounge lifegame <course|rate|addbot|branch|option>", NamedTextColor.GRAY))));

        if (config.lifeGamePublicPurchaseEnabled()) {
            inv.setItem(SLOT_LG_SHOP, button(Material.EMERALD, "フグ人生ゲーム卓を購入", NamedTextColor.GOLD, List.of(
                    LoungeTexts.lore("価格: " + LoungeTexts.formatCoins(config.lifeGameTablePriceMinor()), NamedTextColor.AQUA),
                    LoungeTexts.lore("クリックで見積発行 (Step 1 / 100% SINK)", NamedTextColor.GREEN),
                    LoungeTexts.lore("確定は /lounge buy confirm <quoteId>", NamedTextColor.YELLOW))));
        } else {
            inv.setItem(SLOT_LG_SHOP, button(Material.BARRIER, "一般購入: 準備中 (非公開)", NamedTextColor.RED, List.of(
                    LoungeTexts.lore("建築士トビの解放準備中のため", NamedTextColor.GRAY),
                    LoungeTexts.lore("現在は管理者試遊卓のみ利用可能です", NamedTextColor.YELLOW),
                    LoungeTexts.lore("予定価格: " + LoungeTexts.formatCoins(config.lifeGameTablePriceMinor()), NamedTextColor.GOLD))));
        }

        inv.setItem(SLOT_LG_LEAVE, button(Material.IRON_DOOR, "ロビー退席", NamedTextColor.YELLOW, List.of(
                LoungeTexts.lore("ロビー待機中の席を離れます", NamedTextColor.GRAY),
                LoungeTexts.lore("※対局中は /lounge lifegame forfeit を使用", NamedTextColor.GRAY))));

        inv.setItem(SLOT_LG_THEME, feltThemeButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_LG_LAMP, lampButton(rec, isOwnerOrAdmin));
        inv.setItem(SLOT_LG_PICKUP, button(
                Material.CHEST_MINECART,
                "フグ人生ゲーム卓を回収",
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

    private static ItemStack rouletteSpotButton(
            Material mat, String spotId, PlayerSeat seat, long chipCoins, String unit, NamedTextColor color) {
        RouletteBetSpot spot = RouletteBetSpot.requireById(spotId);
        long placed = seat != null ? seat.stagedBets().getOrDefault(spot.id(), 0L) : 0L;
        return button(mat, spot.labelJp() + " (" + spot.type().totalMultiplier() + "x)", color, List.of(
                LoungeTexts.lore("現在のベット: " + placed + " " + unit, placed > 0L ? NamedTextColor.GREEN : NamedTextColor.GRAY),
                LoungeTexts.lore("クリックで +" + chipCoins + " " + unit + " ベット", NamedTextColor.AQUA)));
    }

    public void openStatsMenu(Player player, String returnInstallId) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        record StatsData(StatsRecord self, List<StatsRecord> topBilliards,
                List<StatsRecord> topDarts, List<StatsRecord> topCountUp) {}
        db.callAsync(() -> new StatsData(
                        db.getStats(playerId).orElse(null),
                        db.topByBilliardsWins(5),
                        db.topByDartsWins(5),
                        db.topByDartsBestCountUp(5)))
                .whenComplete((data, ex) -> {
            if (!plugin.isEnabled()) {
                return;
            }
            final StatsRecord fSelf = data == null ? null : data.self();
            final List<StatsRecord> fTopB = data == null ? List.of() : data.topBilliards();
            final List<StatsRecord> fTopD = data == null ? List.of() : data.topDarts();
            final List<StatsRecord> fTopCu = data == null ? List.of() : data.topCountUp();
            Runnable openTask = () -> {
                if (!plugin.isEnabled() || !player.isOnline()) {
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
                            "ルーレット: " + fSelf.rouletteWins() + "勝 / " + fSelf.rouletteSpins() + "回転 (最高 "
                                    + LoungeTexts.formatCoins(fSelf.rouletteBestPayoutMinor()) + ")",
                            NamedTextColor.GOLD));
                    selfLore.add(LoungeTexts.lore(
                            "ブラックジャック: " + fSelf.blackjackWins() + "勝 / " + fSelf.blackjackHands()
                                    + "ハンド (BJ: " + fSelf.blackjackNaturals() + "回)",
                            NamedTextColor.AQUA));
                    selfLore.add(LoungeTexts.lore(
                            "コイントス: " + fSelf.cointossWins() + "勝 / " + fSelf.cointossGames() + "戦",
                            NamedTextColor.GRAY));
                    selfLore.add(LoungeTexts.lore(
                            "チンチロ: " + fSelf.chinchiroWins() + "勝 / " + fSelf.chinchiroGames() + "戦",
                            NamedTextColor.GRAY));
                    selfLore.add(LoungeTexts.lore(
                            "フグ人生ゲーム: " + fSelf.lifegameWins() + "勝 / " + fSelf.lifegameGames()
                                    + "戦 (最高総資産 $" + String.format(java.util.Locale.US, "%,d", fSelf.lifegameBestAsset()) + ")",
                            NamedTextColor.GOLD));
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
            if (Bukkit.getServer() == null || Bukkit.isPrimaryThread()) {
                openTask.run();
            } else if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, openTask);
            }
                });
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
                && !(holder instanceof RouletteMenuHolder)
                && !(holder instanceof BlackjackMenuHolder)
                && !(holder instanceof LifeGameMenuHolder)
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
        } else if (holder instanceof RouletteMenuHolder rm) {
            handleRouletteClick(player, rm.installId(), slot);
        } else if (holder instanceof BlackjackMenuHolder bjm) {
            handleBlackjackClick(player, bjm.installId(), slot);
        } else if (holder instanceof LifeGameMenuHolder lgm) {
            handleLifeGameClick(player, lgm.installId(), slot);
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
                || holder instanceof RouletteMenuHolder
                || holder instanceof BlackjackMenuHolder
                || holder instanceof LifeGameMenuHolder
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

    private void handleBlackjackClick(Player player, String installId, int slot) {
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
            LoungeTexts.sendError(player, "このブラックジャックテーブルはすでに撤去されています。");
            return;
        }
        switch (slot) {
            case SLOT_BJ_REFILL -> {
                if (blackjackManager != null) {
                    var res = blackjackManager.refillPracticeChips(player, installId);
                    if (res.ok()) LoungeTexts.sendSuccess(player, res.messageJp());
                    else LoungeTexts.sendWarn(player, res.messageJp());
                }
                openBlackjackMenu(player, rec);
            }
            case SLOT_BJ_LEAVE -> {
                player.closeInventory();
                if (blackjackManager != null) {
                    var res = blackjackManager.leaveSeat(player, installId);
                    if (res.ok()) LoungeTexts.sendInfo(player, res.messageJp());
                    else LoungeTexts.sendWarn(player, res.messageJp());
                }
            }
            case SLOT_BJ_THEME -> {
                FeltTheme next = rec.feltTheme().next();
                if (installationManager.updateTheme(player, installId, next)) {
                    installationManager.get(installId).ifPresent(updated -> openBlackjackMenu(player, updated));
                }
            }
            case SLOT_BJ_LAMP -> {
                if (installationManager.toggleLamp(player, installId)) {
                    installationManager.get(installId).ifPresent(updated -> openBlackjackMenu(player, updated));
                }
            }
            case SLOT_BJ_PICKUP -> {
                player.closeInventory();
                boolean admin = player.hasPermission("fugu.lounge.admin");
                installationManager.pickup(player, installId, admin);
            }
            default -> {
            }
        }
    }

    private void handleLifeGameClick(Player player, String installId, int slot) {
        if (handleCommonMenuSlots(player, installId, slot)) {
            return;
        }
        InstallationRecord rec = installationManager.get(installId).orElse(null);
        if (rec == null) {
            player.closeInventory();
            LoungeTexts.sendError(player, "このフグ人生ゲーム卓はすでに撤去されています。");
            return;
        }
        switch (slot) {
            case SLOT_LG_SHOP -> {
                player.closeInventory();
                // B-238 common purchase: Step-1 quote via TraderEquipmentService (free play on
                // the installed shared table above is unchanged); confirm via /lounge buy confirm.
                installationManager.requestEquipmentQuote(player, LoungeType.LIFE_GAME_TABLE);
            }
            case SLOT_LG_LEAVE -> {
                player.closeInventory();
                if (lifeGameManager != null) {
                    var res = lifeGameManager.leaveSeat(player, installId);
                    if (res.ok()) {
                        LoungeTexts.sendInfo(player, res.messageJp());
                    } else {
                        LoungeTexts.sendWarn(player, res.messageJp());
                    }
                }
            }
            case SLOT_LG_THEME -> {
                FeltTheme next = rec.feltTheme().next();
                if (installationManager.updateTheme(player, installId, next)) {
                    installationManager.get(installId).ifPresent(updated -> openLifeGameMenu(player, updated));
                }
            }
            case SLOT_LG_LAMP -> {
                if (installationManager.toggleLamp(player, installId)) {
                    installationManager.get(installId).ifPresent(updated -> openLifeGameMenu(player, updated));
                }
            }
            case SLOT_LG_PICKUP -> {
                player.closeInventory();
                boolean admin = player.hasPermission("fugu.lounge.admin");
                installationManager.pickup(player, installId, admin);
            }
            default -> {
            }
        }
    }

    private void handleRouletteClick(Player player, String installId, int slot) {
        if (slot == SLOT_RL_CLOSE) {
            player.closeInventory();
            return;
        }
        if (slot == SLOT_RL_STATS) {
            openStatsMenu(player, installId);
            return;
        }
        if (slot == SLOT_RL_PACK) {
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
            LoungeTexts.sendError(player, "このルーレットテーブルはすでに撤去されています。");
            return;
        }
        if (rouletteManager == null) {
            player.closeInventory();
            return;
        }
        UUID viewerId = player.getUniqueId();
        long chipCoins = ROULETTE_CHIPS[Math.floorMod(rouletteChipIdx.getOrDefault(viewerId, 0), ROULETTE_CHIPS.length)];

        String betSpot = switch (slot) {
            case SLOT_RL_BET_RED -> "RED";
            case SLOT_RL_BET_BLACK -> "BLACK";
            case SLOT_RL_BET_EVEN -> "EVEN";
            case SLOT_RL_BET_ODD -> "ODD";
            case SLOT_RL_BET_LOW -> "LOW";
            case SLOT_RL_BET_HIGH -> "HIGH";
            case SLOT_RL_BET_DOZ1 -> "DOZ_1";
            case SLOT_RL_BET_DOZ2 -> "DOZ_2";
            case SLOT_RL_BET_DOZ3 -> "DOZ_3";
            case SLOT_RL_BET_ZERO -> "S_0";
            case SLOT_RL_BET_SPLIT_17_20 -> "H_17_20";
            case SLOT_RL_BET_CORNER_1245 -> "C_1_2_4_5";
            default -> null;
        };
        if (betSpot != null) {
            ActionResult res = rouletteManager.placeBet(player, installId, betSpot, chipCoins);
            if (res.ok()) {
                LoungeTexts.sendSuccess(player, res.messageJp());
            } else {
                LoungeTexts.sendError(player, res.messageJp());
            }
            openRouletteMenu(player, rec);
            return;
        }

        switch (slot) {
            case SLOT_RL_MODE -> {
                RouletteManager.TableRuntime rt = rouletteManager.runtimeForInstall(installId).orElse(null);
                PlayerSeat seat = rt != null ? rt.engine().seat(viewerId).orElse(null) : null;
                boolean currentlyPractice = seat == null || seat.practiceMode();
                ActionResult res = rouletteManager.setMode(player, installId, !currentlyPractice);
                if (res.ok()) LoungeTexts.sendSuccess(player, res.messageJp());
                else LoungeTexts.sendError(player, res.messageJp());
                openRouletteMenu(player, rec);
            }
            case SLOT_RL_CHIP -> {
                int next = (rouletteChipIdx.getOrDefault(viewerId, 0) + 1) % ROULETTE_CHIPS.length;
                rouletteChipIdx.put(viewerId, next);
                openRouletteMenu(player, rec);
            }
            case SLOT_RL_UNDO -> {
                ActionResult res = rouletteManager.undoBet(player, installId);
                if (res.ok()) LoungeTexts.sendInfo(player, res.messageJp());
                else LoungeTexts.sendWarn(player, res.messageJp());
                openRouletteMenu(player, rec);
            }
            case SLOT_RL_CLEAR -> {
                ActionResult res = rouletteManager.clearBets(player, installId);
                if (res.ok()) LoungeTexts.sendInfo(player, res.messageJp());
                else LoungeTexts.sendWarn(player, res.messageJp());
                openRouletteMenu(player, rec);
            }
            case SLOT_RL_REBET -> {
                ActionResult res = rouletteManager.rebet(player, installId);
                if (res.ok()) LoungeTexts.sendSuccess(player, res.messageJp());
                else LoungeTexts.sendWarn(player, res.messageJp());
                openRouletteMenu(player, rec);
            }
            case SLOT_RL_DOUBLE -> {
                ActionResult res = rouletteManager.doubleBets(player, installId);
                if (res.ok()) LoungeTexts.sendSuccess(player, res.messageJp());
                else LoungeTexts.sendWarn(player, res.messageJp());
                openRouletteMenu(player, rec);
            }
            case SLOT_RL_SPIN -> {
                ActionResult res = rouletteManager.spin(player, installId);
                if (res.ok()) {
                    player.closeInventory();
                    LoungeTexts.sendSuccess(player, res.messageJp());
                } else {
                    LoungeTexts.sendError(player, res.messageJp());
                    openRouletteMenu(player, rec);
                }
            }
            case SLOT_RL_RESET_PRACTICE -> {
                ActionResult res = rouletteManager.resetPracticeChips(player, installId);
                if (res.ok()) LoungeTexts.sendSuccess(player, res.messageJp());
                else LoungeTexts.sendWarn(player, res.messageJp());
                openRouletteMenu(player, rec);
            }
            case SLOT_RL_THEME -> {
                if (installationManager.updateTheme(player, installId, rec.feltTheme().next())) {
                    installationManager.get(installId).ifPresent(updated -> openRouletteMenu(player, updated));
                }
            }
            case SLOT_RL_LAMP -> {
                if (installationManager.toggleLamp(player, installId)) {
                    installationManager.get(installId).ifPresent(updated -> openRouletteMenu(player, updated));
                }
            }
            case SLOT_RL_PICKUP -> {
                player.closeInventory();
                installationManager.pickup(player, installId, player.hasPermission("fugu.lounge.admin"));
            }
            case SLOT_RL_CLI_GUIDE -> {
                player.closeInventory();
                LoungeTexts.sendInfo(player, "/lounge roulette bet <スポット> <100|500|1000|5000|10000>");
                LoungeTexts.sendInfo(player, "例: /lounge roulette bet 17 500 | 14/17 1000 | red 500 | doz1 1000");
            }
            case SLOT_RL_LEAVE -> {
                ActionResult res = rouletteManager.unseatPlayer(player, installId);
                player.closeInventory();
                if (res.ok()) LoungeTexts.sendInfo(player, res.messageJp());
                else LoungeTexts.sendWarn(player, res.messageJp());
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
