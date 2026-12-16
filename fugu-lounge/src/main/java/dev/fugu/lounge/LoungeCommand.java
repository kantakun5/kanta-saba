package dev.fugu.lounge;

import dev.fugu.lounge.billiards.BilliardManager;
import dev.fugu.lounge.blackjack.BlackjackManager;
import dev.fugu.lounge.blackjack.BlackjackTableEngine;
import dev.fugu.lounge.blackjack.BlackjackWorldGeometry;
import dev.fugu.lounge.billiards.BilliardSession;
import dev.fugu.lounge.cards.CardGameManager;
import dev.fugu.lounge.cards.CardGameSession;
import dev.fugu.lounge.cards.CardModels.BotDifficulty;
import dev.fugu.lounge.cards.CardModels.CardGameType;
import dev.fugu.lounge.cards.CardModels.UnoColor;
import dev.fugu.lounge.chinchiro.ChinchiroCommand;
import dev.fugu.lounge.chinchiro.ChinchiroManager;
import dev.fugu.lounge.cointoss.CoinTossCommand;
import dev.fugu.lounge.cointoss.CoinTossManager;
import dev.fugu.lounge.companion.LoungeCompanionBridge;
import dev.fugu.lounge.core.BilliardRules;
import dev.fugu.lounge.core.DartRules;
import dev.fugu.lounge.core.FeltTheme;
import dev.fugu.lounge.core.LoungeConfig;
import dev.fugu.lounge.core.LoungeGeometry;
import dev.fugu.lounge.core.LoungeGeometry.Vec3;
import dev.fugu.lounge.core.LoungeType;
import dev.fugu.lounge.darts.DartManager;
import dev.fugu.lounge.darts.DartSession;
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.lifegame.LifeGameCompanionBridge;
import dev.fugu.lounge.lifegame.LifeGameManager;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.BotPersonality;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.CourseType;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.OptionDef;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.Phase;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.RateTier;
import dev.fugu.lounge.lifegame.engine.LifeGameModels.SeatState;
import dev.fugu.lounge.pack.LoungeResourcePackService;
import dev.fugu.lounge.roulette.RouletteBetSpot;
import dev.fugu.lounge.roulette.RouletteCompanionBridge;
import dev.fugu.lounge.roulette.RouletteManager;
import dev.fugu.lounge.roulette.RouletteManager.TableRuntime;
import dev.fugu.lounge.roulette.RouletteTableEngine.ActionResult;
import dev.fugu.lounge.roulette.RouletteTableEngine.PlayerSeat;
import dev.fugu.lounge.roulette.RouletteWheel;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Command handler and tab completer for {@code /lounge} (aliases: {@code /billiards}, {@code /pool}, {@code /darts}).
 */
public final class LoungeCommand implements CommandExecutor, TabCompleter {
    private static final double NEAR_RADIUS_METERS = 8.0;

    public enum PlayTargetType { BILLIARDS, DARTS, CARD_TABLE, POKER_TABLE }

    public enum MatchFormat { SOLO, VERSUS, FOUR_PLAYER }

    public record ParsedPlayArgs(
            PlayTargetType targetType,
            BilliardRules.Mode billiardMode,
            DartRules.Mode dartMode,
            CardGameType cardGameType,
            MatchFormat format,
            int maxPlayers,
            boolean bots,
            long stakeCoins,
            boolean doubleOut) {
        public ParsedPlayArgs(
                PlayTargetType targetType,
                BilliardRules.Mode billiardMode,
                DartRules.Mode dartMode,
                MatchFormat format,
                long stakeCoins,
                boolean doubleOut) {
            this(targetType, billiardMode, dartMode, null, format, format == MatchFormat.FOUR_PLAYER ? 4 : 2,
                    format == MatchFormat.SOLO, stakeCoins, doubleOut);
        }
    }

    private final FuguLoungePlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final LoungeInstallationManager installationManager;
    private final BilliardManager billiardManager;
    private final DartManager dartManager;
    private final CardGameManager cardGameManager;
    private final RouletteManager rouletteManager;
    private final BlackjackManager blackjackManager;
    private final LoungeMenuGui menuGui;
    private final LoungeCompanionBridge companionBridge;
    private volatile RouletteCompanionBridge rouletteCompanionBridge;
    private volatile LifeGameManager lifeGameManager;
    private volatile LifeGameCompanionBridge lifeGameCompanionBridge;
    private volatile CoinTossCommand coinTossCommand;
    private volatile ChinchiroCommand chinchiroCommand;
    private volatile CoinTossManager coinTossManager;
    private volatile ChinchiroManager chinchiroManager;
    private final LoungeResourcePackService resourcePackService;

    public LoungeCommand(
            FuguLoungePlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            LoungeMenuGui menuGui,
            LoungeResourcePackService resourcePackService) {
        this(plugin, config, db, installationManager, billiardManager, dartManager, null, null, menuGui, null, resourcePackService);
    }

    public LoungeCommand(
            FuguLoungePlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            LoungeMenuGui menuGui,
            LoungeCompanionBridge companionBridge,
            LoungeResourcePackService resourcePackService) {
        this(plugin, config, db, installationManager, billiardManager, dartManager, cardGameManager, null, menuGui, companionBridge, resourcePackService);
    }

    public LoungeCommand(
            FuguLoungePlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            LoungeMenuGui menuGui,
            LoungeCompanionBridge companionBridge,
            LoungeResourcePackService resourcePackService) {
        this(plugin, config, db, installationManager, billiardManager, dartManager, cardGameManager, rouletteManager, null, menuGui, companionBridge, resourcePackService);
    }

    public LoungeCommand(
            FuguLoungePlugin plugin,
            LoungeConfig config,
            LoungeDatabase db,
            LoungeInstallationManager installationManager,
            BilliardManager billiardManager,
            DartManager dartManager,
            CardGameManager cardGameManager,
            RouletteManager rouletteManager,
            BlackjackManager blackjackManager,
            LoungeMenuGui menuGui,
            LoungeCompanionBridge companionBridge,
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
        this.menuGui = Objects.requireNonNull(menuGui, "menuGui");
        this.companionBridge = companionBridge;
        this.resourcePackService = Objects.requireNonNull(resourcePackService, "resourcePackService");
    }

    public void setRouletteCompanionBridge(RouletteCompanionBridge rouletteCompanionBridge) {
        this.rouletteCompanionBridge = rouletteCompanionBridge;
    }

    public void setLifeGameManager(LifeGameManager lifeGameManager) {
        this.lifeGameManager = lifeGameManager;
    }

    public void setLifeGameCompanionBridge(LifeGameCompanionBridge lifeGameCompanionBridge) {
        this.lifeGameCompanionBridge = lifeGameCompanionBridge;
    }

    public void setCoinTossCommand(CoinTossCommand coinTossCommand) {
        this.coinTossCommand = coinTossCommand;
    }

    public void setChinchiroCommand(ChinchiroCommand chinchiroCommand) {
        this.chinchiroCommand = chinchiroCommand;
    }

    public void setCoinTossManager(CoinTossManager coinTossManager) {
        this.coinTossManager = coinTossManager;
    }

    public void setChinchiroManager(ChinchiroManager chinchiroManager) {
        this.chinchiroManager = chinchiroManager;
    }

    public void setConfig(LoungeConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    // ---- Pure-Java Argument Parsing Helpers (Testable Without Bukkit) ----

    /**
     * Parses {@code /lounge play <mode> [solo|versus|4p] [stakeCoins] [doubleout|straight]}.
     * Returns empty if the mode or arguments are invalid.
     */
    public static Optional<ParsedPlayArgs> parsePlayArgs(String[] args) {
        if (args == null || args.length < 2) {
            return Optional.empty();
        }
        String rawMode = args[1] == null ? "" : args[1].trim().toLowerCase(Locale.ROOT);
        BilliardRules.Mode bMode = switch (rawMode) {
            case "8ball", "8" -> BilliardRules.Mode.EIGHT_BALL;
            case "9ball", "9" -> BilliardRules.Mode.NINE_BALL;
            case "practice", "free" -> BilliardRules.Mode.PRACTICE;
            default -> null;
        };
        DartRules.Mode dMode = switch (rawMode) {
            case "501" -> DartRules.Mode.X01_501;
            case "301" -> DartRules.Mode.X01_301;
            case "countup", "cu" -> DartRules.Mode.COUNT_UP;
            case "cricket" -> DartRules.Mode.CRICKET;
            default -> null;
        };
        CardGameType cMode = switch (rawMode) {
            case "uno" -> CardGameType.UNO;
            case "daifugo", "tycoon" -> CardGameType.DAIFUGO;
            case "oldmaid", "old_maid", "baba" -> CardGameType.OLD_MAID;
            case "sevens", "7" -> CardGameType.SEVENS;
            case "speed" -> CardGameType.SPEED;
            case "poker", "holdem", "texas_holdem" -> CardGameType.TEXAS_HOLDEM;
            default -> null;
        };
        if (bMode == null && dMode == null && cMode == null) {
            return Optional.empty();
        }

        MatchFormat format = MatchFormat.SOLO;
        int maxPlayers = 0;
        boolean bots = false;
        boolean formatExplicit = false;
        long stakeCoins = 0L;
        boolean doubleOut = true;

        for (int i = 2; i < args.length; i++) {
            String tok = args[i] == null ? "" : args[i].trim().toLowerCase(Locale.ROOT);
            if (tok.isEmpty()) {
                continue;
            }
            switch (tok) {
                case "solo", "1p" -> {
                    format = MatchFormat.SOLO;
                    bots = true;
                    formatExplicit = true;
                }
                case "bots", "bot", "ai" -> {
                    bots = true;
                    format = MatchFormat.SOLO;
                    formatExplicit = true;
                }
                case "versus", "vs", "2p" -> {
                    format = MatchFormat.VERSUS;
                    maxPlayers = 2;
                    formatExplicit = true;
                }
                case "3p" -> {
                    format = MatchFormat.VERSUS;
                    maxPlayers = 3;
                    formatExplicit = true;
                }
                case "4p" -> {
                    format = MatchFormat.FOUR_PLAYER;
                    maxPlayers = 4;
                    formatExplicit = true;
                }
                case "5p" -> {
                    format = MatchFormat.FOUR_PLAYER;
                    maxPlayers = 5;
                    formatExplicit = true;
                }
                case "6p" -> {
                    format = MatchFormat.FOUR_PLAYER;
                    maxPlayers = 6;
                    formatExplicit = true;
                }
                case "doubleout", "do" -> doubleOut = true;
                case "straight", "so", "singleout" -> doubleOut = false;
                default -> {
                    try {
                        long parsed = Long.parseLong(tok);
                        if (parsed < 0L) {
                            return Optional.empty();
                        }
                        stakeCoins = parsed;
                    } catch (NumberFormatException ex) {
                        return Optional.empty();
                    }
                }
            }
        }

        if (bMode != null) {
            if (format == MatchFormat.FOUR_PLAYER || maxPlayers > 2) {
                return Optional.empty();
            }
            if (bMode == BilliardRules.Mode.PRACTICE && format != MatchFormat.SOLO) {
                return Optional.empty();
            }
            if (format == MatchFormat.SOLO && stakeCoins > 0L) {
                return Optional.empty();
            }
            return Optional.of(new ParsedPlayArgs(
                    PlayTargetType.BILLIARDS, bMode, null, null, format, 2, format == MatchFormat.SOLO, stakeCoins, false));
        }
        if (dMode != null) {
            if (maxPlayers > 4 || maxPlayers == 3) {
                return Optional.empty();
            }
            if ((format == MatchFormat.SOLO || format == MatchFormat.FOUR_PLAYER) && stakeCoins > 0L) {
                return Optional.empty();
            }
            return Optional.of(new ParsedPlayArgs(
                    PlayTargetType.DARTS, null, dMode, null, format, maxPlayers > 0 ? maxPlayers : 2,
                    format == MatchFormat.SOLO, stakeCoins, doubleOut));
        }
        int resolvedMax = maxPlayers > 0 ? maxPlayers : (cMode == CardGameType.SPEED ? 2 : 4);
        if (cMode == CardGameType.SPEED && resolvedMax > 2) {
            return Optional.empty();
        }
        boolean resolvedBots = formatExplicit ? bots : true;
        if (resolvedBots && stakeCoins > 0L) {
            return Optional.empty();
        }
        PlayTargetType target = cMode.isPokerTable() ? PlayTargetType.POKER_TABLE : PlayTargetType.CARD_TABLE;
        return Optional.of(new ParsedPlayArgs(
                target, null, null, cMode, format, resolvedMax, resolvedBots, stakeCoins, false));
    }

    public static Optional<FeltTheme> parseStrictFeltTheme(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "green" -> Optional.of(FeltTheme.GREEN);
            case "navy", "royal_navy", "blue" -> Optional.of(FeltTheme.NAVY);
            case "wine", "red", "burgundy" -> Optional.of(FeltTheme.WINE);
            default -> Optional.empty();
        };
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                sendHelp(sender, null);
                return true;
            }
            LoungeType aliasType = aliasTypeFilter(label);
            Optional<InstallationRecord> nearest = installationManager.findNearest(
                    player.getLocation(), aliasType, NEAR_RADIUS_METERS);
            if (nearest.isPresent()) {
                openBestUi(player, nearest.get());
            } else {
                sendHelp(player, aliasType);
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help", "?" -> sendHelp(sender, aliasTypeFilter(label));
            case "menu" -> handleMenu(sender, aliasTypeFilter(label));
            case "classic" -> handleClassic(sender);
            case "buy" -> handleBuy(sender, args);
            case "list" -> handleList(sender);
            case "remove" -> handleRemove(sender, args);
            case "theme" -> handleTheme(sender, args);
            case "lamp" -> handleLamp(sender, args);
            case "play" -> handlePlay(sender, args);
            case "join", "accept" -> handleJoin(sender);
            case "start" -> handleStart(sender);
            case "leave" -> handleLeave(sender, false);
            case "forfeit" -> handleLeave(sender, true);
            case "rerack" -> handleRerack(sender);
            case "shoot" -> handleShoot(sender, args);
            case "placecue" -> handlePlaceCue(sender, args);
            case "throw" -> handleThrow(sender, args);
            case "card" -> handleCard(sender, args);
            case "poker" -> handlePoker(sender, args);
            case "roulette", "rl" -> handleRoulette(sender, args);
            case "blackjack", "bj" -> handleBlackjack(sender, args);
            case "lifegame", "life", "fugulife" -> handleLifeGame(sender, args);
            case "cointoss", "ct", "toss" -> {
                if (coinTossCommand != null) {
                    String[] forwarded = args.length > 1 ? java.util.Arrays.copyOfRange(args, 1, args.length) : new String[0];
                    coinTossCommand.execute(sender, forwarded);
                } else {
                    LoungeTexts.sendWarn(sender, "コイントス機能は現在利用できません。");
                }
            }
            case "chinchiro", "chin", "ccr" -> {
                if (chinchiroCommand != null && sender instanceof org.bukkit.entity.Player p) {
                    String[] forwarded = args.length > 1 ? java.util.Arrays.copyOfRange(args, 1, args.length) : new String[0];
                    chinchiroCommand.handle(p, forwarded);
                } else {
                    LoungeTexts.sendWarn(sender, "チンチロ機能は現在利用できません。");
                }
            }
            case "stats" -> handleStats(sender, args);
            case "ranking", "top" -> handleRanking(sender, args);
            case "pack" -> handlePack(sender);
            case "admin" -> handleAdmin(sender, args);
            default -> sendHelp(sender, aliasTypeFilter(label));
        }
        return true;
    }

    static LoungeType aliasTypeFilter(String label) {
        if (label == null) {
            return null;
        }
        return switch (label.toLowerCase(Locale.ROOT)) {
            case "billiards", "pool" -> LoungeType.BILLIARDS;
            case "darts" -> LoungeType.DARTS;
            case "cards", "uno", "daifugo" -> LoungeType.CARD_TABLE;
            case "poker" -> LoungeType.POKER_TABLE;
            case "roulette", "rl" -> LoungeType.ROULETTE_TABLE;
            case "blackjack", "bj", "bj3d" -> LoungeType.BLACKJACK_TABLE;
            case "lifegame", "life", "fugulife" -> LoungeType.LIFE_GAME_TABLE;
            default -> null;
        };
    }

    private void openBestUi(Player player, InstallationRecord rec) {
        if (companionBridge != null && companionBridge.shouldUseCompanionUi(player)
                && companionBridge.openForPlayer(player, rec)) {
            return;
        }
        menuGui.openForInstallation(player, rec);
    }

    private void handleMenu(CommandSender sender, LoungeType typeFilter) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<InstallationRecord> nearest = installationManager.findNearest(
                player.getLocation(), typeFilter, NEAR_RADIUS_METERS);
        if (nearest.isEmpty()) {
            LoungeTexts.sendWarn(player, "近くにラウンジ家具がありません (8m 以内で実行してください)。");
            return;
        }
        openBestUi(player, nearest.get());
    }

    private void handleClassic(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (companionBridge == null) {
            LoungeTexts.sendInfo(player, "クラシック UI モードを使用中です。");
            return;
        }
        boolean nowClassic = companionBridge.toggleClassicMode(player);
        if (nowClassic) {
            LoungeTexts.sendSuccess(player, "クラシックモード (チェスト/チャットUI) を ON にしました。");
        } else {
            LoungeTexts.sendSuccess(player, "クラシックモードを OFF にしました (Companion UI を使用)。");
        }
    }

    private void handleBuy(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (args.length < 2) {
            String lifeLabel = config.lifeGamePublicPurchaseEnabled()
                    ? LoungeTexts.formatCoins(config.lifeGameTablePriceMinor())
                    : "準備中(試遊のみ)";
            LoungeTexts.sendWarn(player, "使い方: /lounge buy <billiards|darts|card|poker|roulette|blackjack|lifegame>"
                    + " で見積発行 (Step 1) / /lounge buy confirm <quoteId> で確定 (Step 2)");
            LoungeTexts.sendInfo(player, "価格: ビリヤード台 " + LoungeTexts.formatCoins(config.billiardsPriceMinor())
                    + " / ダーツボード " + LoungeTexts.formatCoins(config.dartsPriceMinor())
                    + " / カードテーブル " + LoungeTexts.formatCoins(config.cardTablePriceMinor())
                    + " / ポーカーテーブル " + LoungeTexts.formatCoins(config.pokerTablePriceMinor())
                    + " / ルーレットテーブル " + LoungeTexts.formatCoins(config.rouletteTablePriceMinor())
                    + " / ブラックジャックテーブル " + LoungeTexts.formatCoins(config.blackjackTablePriceMinor())
                    + " / フグ人生ゲーム卓 " + lifeLabel);
            return;
        }
        if ("confirm".equalsIgnoreCase(args[1])) {
            if (args.length < 3 || args[2].isBlank()) {
                LoungeTexts.sendWarn(player, "使い方: /lounge buy confirm <quoteId>");
                return;
            }
            installationManager.confirmEquipmentPurchase(player, args[2]);
            return;
        }
        LoungeType type = LoungeType.parse(args[1]);
        if (type == null) {
            LoungeTexts.sendError(player, "種類は billiards / darts / card / poker / roulette / blackjack / lifegame のいずれかを指定してください。");
            return;
        }
        installationManager.requestEquipmentQuote(player, type);
    }

    /** Parsed {@code /lounge admin legacy-migrate-entitlement} arguments (B-238 §8.2). */
    public record LegacyMigrationParse(UUID opId, String evidenceId, boolean confirmUndelivered, String errorOrNull) {}

    /**
     * Pure parser for {@code legacy-migrate-entitlement <opId> --confirm-undelivered --evidence-id <id>}.
     * Both {@code --confirm-undelivered} and a non-blank {@code --evidence-id <id>} are mandatory;
     * any missing piece yields {@code errorOrNull} and the migration is never started.
     */
    public static LegacyMigrationParse parseLegacyMigrationArgs(String[] args) {
        if (args == null || args.length < 3) {
            return new LegacyMigrationParse(null, null, false, "missing-op-id");
        }
        UUID opId;
        try {
            opId = UUID.fromString(args[2].trim());
        } catch (IllegalArgumentException ex) {
            return new LegacyMigrationParse(null, null, false, "invalid-op-id");
        }
        boolean confirm = false;
        String evidenceId = null;
        for (int i = 3; i < args.length; i++) {
            String token = args[i];
            if ("--confirm-undelivered".equals(token)) {
                confirm = true;
            } else if ("--evidence-id".equals(token)) {
                if (i + 1 >= args.length || args[i + 1] == null || args[i + 1].isBlank()) {
                    return new LegacyMigrationParse(opId, null, confirm, "missing-evidence-id-value");
                }
                evidenceId = args[++i].trim();
            } else {
                return new LegacyMigrationParse(opId, evidenceId, confirm, "unknown-option:" + token);
            }
        }
        if (!confirm) {
            return new LegacyMigrationParse(opId, evidenceId, false, "missing-confirm-undelivered");
        }
        if (evidenceId == null || evidenceId.isBlank()) {
            return new LegacyMigrationParse(opId, null, true, "missing-evidence-id");
        }
        return new LegacyMigrationParse(opId, evidenceId, true, null);
    }

    private void handleList(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        List<InstallationRecord> owned = installationManager.listByOwner(player.getUniqueId());
        if (owned.isEmpty()) {
            LoungeTexts.sendInfo(player, "設置済みのラウンジ家具はありません (/lounge buy で購入可能)。");
            return;
        }
        LoungeTexts.sendInfo(player, "所有家具一覧 (" + owned.size() + " 件):");
        for (InstallationRecord rec : owned) {
            String extra = rec.type() != LoungeType.DARTS
                    ? " [" + rec.feltTheme().displayName() + " / ランプ:" + (rec.lampEnabled() ? "ON" : "OFF") + "]"
                    : "";
            player.sendMessage(LoungeTexts.lore(
                    "  • " + rec.id().substring(0, 8) + " " + rec.type().displayName()
                            + " (" + rec.world() + " " + rec.x() + "," + rec.y() + "," + rec.z() + ")" + extra,
                    NamedTextColor.GRAY));
        }
    }

    private void handleRemove(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        boolean isAdmin = player.hasPermission("fugu.lounge.admin");
        String query = args.length >= 2 ? args[1] : "near";
        Optional<InstallationRecord> target;
        if ("near".equalsIgnoreCase(query)) {
            target = installationManager.findNearest(player.getLocation(), null, NEAR_RADIUS_METERS);
        } else {
            target = installationManager.findByIdOrPrefix(query, isAdmin ? null : player.getUniqueId());
        }
        if (target.isEmpty()) {
            LoungeTexts.sendError(player, "撤去対象の家具が見つかりません (8m 以内に近づくか /lounge list でID確認)。");
            return;
        }
        installationManager.pickup(player, target.get().id(), isAdmin);
    }

    private void handleTheme(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (args.length < 2) {
            LoungeTexts.sendWarn(player, "使い方: /lounge theme <green|navy|wine>");
            return;
        }
        Optional<FeltTheme> theme = parseStrictFeltTheme(args[1]);
        if (theme.isEmpty()) {
            LoungeTexts.sendError(player, "ラシャ色は green / navy / wine のいずれかを指定してください。");
            return;
        }
        Optional<InstallationRecord> target = (args.length >= 3 && !"near".equalsIgnoreCase(args[2]))
                ? installationManager.findByIdOrPrefix(args[2], player.hasPermission("fugu.lounge.admin") ? null : player.getUniqueId())
                : findNearestThemeableTable(player);
        if (target.isEmpty() || target.get().type() == LoungeType.DARTS) {
            LoungeTexts.sendError(player, "近くにラシャ色を変更できるテーブルが見つかりません (8m 以内)。");
            return;
        }
        installationManager.updateTheme(player, target.get().id(), theme.get());
    }

    private void handleLamp(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<InstallationRecord> target = (args.length >= 2 && !"near".equalsIgnoreCase(args[1]))
                ? installationManager.findByIdOrPrefix(args[1], player.hasPermission("fugu.lounge.admin") ? null : player.getUniqueId())
                : findNearestThemeableTable(player);
        if (target.isEmpty() || target.get().type() == LoungeType.DARTS) {
            LoungeTexts.sendError(player, "近くにランプ設定を変更できるテーブルが見つかりません (8m 以内)。");
            return;
        }
        installationManager.toggleLamp(player, target.get().id());
    }

    private Optional<InstallationRecord> findNearestThemeableTable(Player player) {
        Optional<InstallationRecord> near = installationManager.findNearest(player.getLocation(), null, NEAR_RADIUS_METERS);
        if (near.isPresent() && near.get().type() != LoungeType.DARTS) {
            return near;
        }
        for (LoungeType t : List.of(
                LoungeType.BILLIARDS,
                LoungeType.CARD_TABLE,
                LoungeType.POKER_TABLE,
                LoungeType.ROULETTE_TABLE,
                LoungeType.BLACKJACK_TABLE,
                LoungeType.LIFE_GAME_TABLE)) {
            Optional<InstallationRecord> found = installationManager.findNearest(player.getLocation(), t, NEAR_RADIUS_METERS);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private void handlePlay(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<ParsedPlayArgs> parsedOpt = parsePlayArgs(args);
        if (parsedOpt.isEmpty()) {
            LoungeTexts.sendWarn(player,
                    "使い方: /lounge play <8ball|9ball|practice|501|301|countup|cricket|uno|daifugo|oldmaid|sevens|speed|poker> [solo|2p|3p|4p|bots] [賭けコイン]");
            return;
        }
        ParsedPlayArgs parsed = parsedOpt.get();
        long stakeMinor;
        try {
            stakeMinor = LoungeConfig.coinsToMinor(parsed.stakeCoins());
        } catch (ArithmeticException ex) {
            LoungeTexts.sendError(player, "賭け金額が大きすぎます。");
            return;
        }
        if (stakeMinor > config.maxWagerMinor()) {
            LoungeTexts.sendError(player, "賭け金額が上限 (" + LoungeTexts.formatCoins(config.maxWagerMinor()) + ") を超えています。");
            return;
        }

        LoungeType neededType = switch (parsed.targetType()) {
            case BILLIARDS -> LoungeType.BILLIARDS;
            case DARTS -> LoungeType.DARTS;
            case CARD_TABLE -> LoungeType.CARD_TABLE;
            case POKER_TABLE -> LoungeType.POKER_TABLE;
        };
        Optional<InstallationRecord> recOpt = installationManager.findNearest(
                player.getLocation(), neededType, NEAR_RADIUS_METERS);
        if (recOpt.isEmpty()) {
            LoungeTexts.sendError(player, "近くに " + neededType.displayName() + " がありません (8m 以内)。");
            return;
        }
        InstallationRecord rec = recOpt.get();
        switch (parsed.targetType()) {
            case BILLIARDS -> {
                if (parsed.format() == MatchFormat.SOLO) {
                    billiardManager.startSoloGame(rec, player, parsed.billiardMode());
                } else {
                    billiardManager.openLobby(rec, player, parsed.billiardMode(), stakeMinor);
                }
            }
            case DARTS -> {
                if (parsed.format() == MatchFormat.SOLO) {
                    dartManager.startSoloGame(rec, player, parsed.dartMode(), parsed.doubleOut());
                } else {
                    int maxP = parsed.format() == MatchFormat.FOUR_PLAYER ? 4 : 2;
                    dartManager.openOrJoinLobby(rec, player, parsed.dartMode(), parsed.doubleOut(), maxP, stakeMinor);
                }
            }
            case CARD_TABLE, POKER_TABLE -> {
                if (cardGameManager == null) {
                    return;
                }
                CardGameType gt = parsed.cardGameType();
                if (parsed.bots()) {
                    int bots = Math.max(1, Math.min(gt.maxPlayers() - 1, parsed.maxPlayers() - 1));
                    cardGameManager.startSoloWithBots(rec, player, gt, bots, BotDifficulty.NORMAL);
                } else {
                    cardGameManager.openLobby(rec, player, gt, parsed.maxPlayers(), stakeMinor, false, BotDifficulty.NORMAL);
                }
            }
        }
    }

    private void handleJoin(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<InstallationRecord> bOpt = installationManager.findNearest(
                player.getLocation(), LoungeType.BILLIARDS, NEAR_RADIUS_METERS);
        if (bOpt.isPresent()) {
            Optional<BilliardSession> bSes = billiardManager.sessionForInstall(bOpt.get().id());
            if (bSes.isPresent() && bSes.get().state() == BilliardSession.State.LOBBY) {
                billiardManager.joinLobby(bOpt.get().id(), player);
                return;
            }
        }
        Optional<InstallationRecord> dOpt = installationManager.findNearest(
                player.getLocation(), LoungeType.DARTS, NEAR_RADIUS_METERS);
        if (dOpt.isPresent()) {
            Optional<DartSession> dSes = dartManager.sessionForInstall(dOpt.get().id());
            if (dSes.isPresent() && dSes.get().state() == DartSession.State.LOBBY) {
                DartSession s = dSes.get();
                dartManager.openOrJoinLobby(
                        dOpt.get(), player, s.mode(), s.doubleOut(), s.maxPlayers(), s.stakeMinor());
                return;
            }
        }
        if (cardGameManager != null) {
            for (LoungeType cardType : List.of(LoungeType.CARD_TABLE, LoungeType.POKER_TABLE)) {
                Optional<InstallationRecord> cOpt = installationManager.findNearest(
                        player.getLocation(), cardType, NEAR_RADIUS_METERS);
                if (cOpt.isPresent()) {
                    Optional<CardGameSession> cSes = cardGameManager.sessionForInstall(cOpt.get().id());
                    if (cSes.isPresent() && cSes.get().state() == CardGameSession.State.LOBBY) {
                        cardGameManager.joinLobby(cOpt.get().id(), player);
                        return;
                    }
                }
            }
        }
        LoungeTexts.sendWarn(player, "近くに参加可能な対戦ロビーが見つかりません (8m 以内)。");
    }

    private void handleStart(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (cardGameManager != null) {
            Optional<CardGameSession> cActive = cardGameManager.sessionForPlayer(player.getUniqueId());
            if (cActive.isPresent() && cActive.get().state() == CardGameSession.State.LOBBY) {
                cardGameManager.startLobbyNow(cActive.get().installId(), player);
                return;
            }
        }
        Optional<DartSession> active = dartManager.sessionForPlayer(player.getUniqueId());
        if (active.isPresent()) {
            dartManager.startLobbyNow(active.get().installId(), player);
            return;
        }
        Optional<InstallationRecord> near = installationManager.findNearest(
                player.getLocation(), LoungeType.DARTS, NEAR_RADIUS_METERS);
        if (near.isPresent() && dartManager.sessionForInstall(near.get().id()).isPresent()) {
            dartManager.startLobbyNow(near.get().id(), player);
            return;
        }
        if (cardGameManager != null) {
            for (LoungeType cardType : List.of(LoungeType.CARD_TABLE, LoungeType.POKER_TABLE)) {
                Optional<InstallationRecord> nearCard = installationManager.findNearest(
                        player.getLocation(), cardType, NEAR_RADIUS_METERS);
                if (nearCard.isPresent() && cardGameManager.sessionForInstall(nearCard.get().id()).isPresent()) {
                    cardGameManager.startLobbyNow(nearCard.get().id(), player);
                    return;
                }
            }
        }
        LoungeTexts.sendWarn(player, "開始できるロビーがありません。");
    }

    private void handleLeave(CommandSender sender, boolean forfeit) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (billiardManager.isPlayerInMatch(playerId)) {
            billiardManager.leaveOrForfeit(player, forfeit);
            return;
        }
        if (dartManager.isPlayerInMatch(playerId)) {
            dartManager.leaveOrForfeit(player, forfeit);
            return;
        }
        if (cardGameManager != null && cardGameManager.isPlayerInMatch(playerId)) {
            String installId = cardGameManager.activeInstallIdForPlayer(playerId);
            cardGameManager.leaveOrForfeit(player, forfeit);
            if (companionBridge != null && installId != null) {
                companionBridge.sendCloseSnapshot(player, installId);
            }
            return;
        }
        if (rouletteManager != null && rouletteManager.isPlayerInMatch(playerId)) {
            String installId = rouletteManager.activeInstallIdForPlayer(playerId);
            ActionResult res = rouletteManager.unseatPlayer(player, installId);
            if (res.ok()) {
                if (rouletteCompanionBridge != null && installId != null
                        && !"UNSEAT_DEFERRED".equals(res.eventKind())) {
                    rouletteCompanionBridge.sendCloseSnapshot(player, installId);
                }
                LoungeTexts.sendInfo(player, res.messageJp());
            } else {
                LoungeTexts.sendError(player, res.messageJp());
            }
            return;
        }
        if (blackjackManager != null && blackjackManager.isPlayerInMatch(playerId)) {
            String installId = blackjackManager.activeInstallIdForPlayer(playerId);
            BlackjackTableEngine.ActionResult res = blackjackManager.leaveSeat(player, installId);
            if (res.ok()) {
                LoungeTexts.sendInfo(player, res.messageJp());
            } else {
                LoungeTexts.sendError(player, res.messageJp());
            }
            return;
        }
        if (lifeGameManager != null && lifeGameManager.isPlayerInMatch(playerId)) {
            String installId = lifeGameManager.activeInstallIdForPlayer(playerId);
            if (forfeit) {
                LifeGameManager.ActionResult res = lifeGameManager.forfeitMatch(playerId, installId, System.currentTimeMillis());
                if (!res.ok() && "NOT_PLAYING".equals(res.eventKind())) {
                    res = lifeGameManager.leaveSeat(player, installId);
                }
                if (res.ok()) {
                    LoungeTexts.sendInfo(player, res.messageJp());
                    if (lifeGameCompanionBridge != null && installId != null) {
                        lifeGameCompanionBridge.sendCloseSnapshot(player, installId);
                    }
                } else {
                    LoungeTexts.sendError(player, res.messageJp());
                }
            } else {
                LifeGameManager.ActionResult res = lifeGameManager.leaveSeat(player, installId);
                if (res.ok()) {
                    LoungeTexts.sendInfo(player, res.messageJp());
                    if (lifeGameCompanionBridge != null && installId != null) {
                        lifeGameCompanionBridge.sendCloseSnapshot(player, installId);
                    }
                } else if ("USE_FORFEIT".equals(res.eventKind()) || "LOCKING".equals(res.eventKind())) {
                    LoungeTexts.sendWarn(player, "対局中のため途中退席できません。途中棄権するには /lounge lifegame forfeit を実行してください。");
                } else {
                    LoungeTexts.sendError(player, res.messageJp());
                }
            }
            return;
        }
        boolean cancelledChallenge = false;
        if (coinTossManager != null && coinTossManager.cancelPendingChallenge(playerId)) {
            cancelledChallenge = true;
        }
        if (chinchiroManager != null && chinchiroManager.cancelPendingChallenge(playerId)) {
            cancelledChallenge = true;
        }
        if (cancelledChallenge) {
            LoungeTexts.sendInfo(player, "保留中の挑戦を取り消しました。");
            return;
        }
        LoungeTexts.sendWarn(player, "現在参加中のラウンジゲームはありません。");
    }

    private void handleRerack(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        billiardManager.rerack(player);
    }

    private void handleShoot(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (args.length > 3) {
            LoungeTexts.sendWarn(player, "使い方: /lounge shoot [強さ 1..100] [向き角度]");
            return;
        }
        Integer power = null;
        Double yaw = null;
        try {
            if (args.length >= 2) {
                power = Integer.valueOf(args[1]);
            }
            if (args.length >= 3) {
                yaw = Double.valueOf(args[2]);
            }
        } catch (NumberFormatException ex) {
            LoungeTexts.sendError(player, "強さ (1..100) と角度は数値で指定してください。");
            return;
        }
        if (!billiardManager.shootFromCommand(player, power, yaw)) {
            LoungeTexts.sendError(player, "現在はショットできません (自分のビリヤード手番中のみ有効)。");
        }
    }

    private void handlePlaceCue(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (args.length < 3) {
            LoungeTexts.sendWarn(player, "使い方: /lounge placecue <localX> <localZ>");
            return;
        }
        double lx;
        double lz;
        try {
            lx = Double.parseDouble(args[1]);
            lz = Double.parseDouble(args[2]);
        } catch (NumberFormatException ex) {
            LoungeTexts.sendError(player, "座標は数値で指定してください。");
            return;
        }
        if (!billiardManager.placeCueBallFromCommand(player, lx, lz)) {
            LoungeTexts.sendError(player, "手球を配置できません (フリーボール手番中の有効位置のみ)。");
        }
    }

    private void handleThrow(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Double u = null;
        Double v = null;
        if (args.length == 2 || args.length > 3) {
            LoungeTexts.sendWarn(player, "使い方: /lounge throw [u] [v]");
            return;
        }
        if (args.length == 3) {
            try {
                u = Double.parseDouble(args[1]);
                v = Double.parseDouble(args[2]);
            } catch (NumberFormatException ex) {
                LoungeTexts.sendError(player, "座標 u, v は数値で指定してください。");
                return;
            }
        }
        dartManager.throwFromCommand(player, u, v);
    }

    private void handleCard(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (cardGameManager == null || args.length < 2) {
            LoungeTexts.sendWarn(player, "使い方: /lounge card <play <indices...>|draw|pass|uno|catch <seat>|color <R|B|G|Y>|swap <seat>|pick <idx>|shuffle|speed <slot> <pile>|flip>");
            return;
        }
        String act = args[1].toLowerCase(Locale.ROOT);
        switch (act) {
            case "play" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge card play <index1> [index2 ...]");
                    return;
                }
                List<Integer> indices = new ArrayList<>();
                try {
                    for (int i = 2; i < args.length; i++) {
                        indices.add(Integer.parseInt(args[i]));
                    }
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "カード番号は整数で指定してください。");
                    return;
                }
                if (!cardGameManager.playCards(player, indices)) {
                    LoungeTexts.sendError(player, "そのカードは現在出せません。");
                }
            }
            case "draw" -> {
                if (!cardGameManager.drawCard(player)) {
                    LoungeTexts.sendError(player, "今はカードを引けません。");
                }
            }
            case "pass" -> {
                if (!cardGameManager.passTurn(player)) {
                    LoungeTexts.sendError(player, "今はパスできません。");
                }
            }
            case "uno" -> cardGameManager.callUno(player);
            case "catch" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge card catch <seat>");
                    return;
                }
                try {
                    cardGameManager.catchUno(player, Integer.parseInt(args[2]));
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "席番号は整数で指定してください。");
                }
            }
            case "color" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge card color <R|B|G|Y>");
                    return;
                }
                UnoColor color = parseUnoColorArg(args[2]);
                if (color == null) {
                    LoungeTexts.sendError(player, "色は R / B / G / Y (または RED/BLUE/GREEN/YELLOW) で指定してください。");
                    return;
                }
                cardGameManager.pickUnoColor(player, color);
            }
            case "swap" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge card swap <seat>");
                    return;
                }
                try {
                    cardGameManager.pickSwapSeat(player, Integer.parseInt(args[2]));
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "席番号は整数で指定してください。");
                }
            }
            case "pick" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge card pick <index>");
                    return;
                }
                try {
                    cardGameManager.pickOldMaidCard(player, Integer.parseInt(args[2]));
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "位置は整数で指定してください。");
                }
            }
            case "shuffle" -> cardGameManager.shuffleHand(player);
            case "speed" -> {
                if (args.length < 4) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge card speed <slot 0..3> <pile 0|1>");
                    return;
                }
                try {
                    int slot = Integer.parseInt(args[2]);
                    int pile = Integer.parseInt(args[3]);
                    if (!cardGameManager.speedPlay(player, slot, pile)) {
                        LoungeTexts.sendError(player, "その台札には出せません。");
                    }
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "スロットと場札は整数で指定してください。");
                }
            }
            case "flip" -> cardGameManager.speedFlip(player);
            default -> LoungeTexts.sendWarn(player, "使い方: /lounge card <play|draw|pass|uno|catch|color|swap|pick|shuffle|speed|flip>");
        }
    }

    private void handlePoker(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (cardGameManager == null || args.length < 2) {
            LoungeTexts.sendWarn(player, "使い方: /lounge poker <fold|check|call|raise <amount>|allin|next|cashout>");
            return;
        }
        String act = args[1].toLowerCase(Locale.ROOT);
        switch (act) {
            case "fold" -> cardGameManager.pokerFold(player);
            case "check" -> cardGameManager.pokerCheck(player);
            case "call" -> cardGameManager.pokerCall(player);
            case "raise" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge poker raise <amount>");
                    return;
                }
                try {
                    long amt = Long.parseLong(args[2]);
                    cardGameManager.pokerRaise(player, amt);
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "レイズ額は整数で指定してください。");
                }
            }
            case "allin" -> cardGameManager.pokerAllIn(player);
            case "next" -> cardGameManager.pokerNextHand(player);
            case "cashout", "leave" -> {
                String installId = cardGameManager.activeInstallIdForPlayer(player.getUniqueId());
                if (cardGameManager.cashOutPokerSeat(player) && companionBridge != null && installId != null) {
                    companionBridge.sendCloseSnapshot(player, installId);
                }
            }
            default -> LoungeTexts.sendWarn(player, "使い方: /lounge poker <fold|check|call|raise <amount>|allin|next|cashout>");
        }
    }

    private void handleRoulette(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (rouletteManager == null) {
            LoungeTexts.sendError(player, "ルーレット機能が利用できません。");
            return;
        }
        UUID pid = player.getUniqueId();
        if (args.length < 2) {
            Optional<InstallationRecord> recOpt = installationManager.findNearest(
                    player.getLocation(), LoungeType.ROULETTE_TABLE, NEAR_RADIUS_METERS);
            if (recOpt.isEmpty()) {
                LoungeTexts.sendWarn(player, "近くにルーレットテーブルがありません (8m 以内)。");
                return;
            }
            openBestUi(player, recOpt.get());
            return;
        }

        String act = args[1].toLowerCase(Locale.ROOT);
        if ("join".equals(act)) {
            Optional<InstallationRecord> recOpt = installationManager.findNearest(
                    player.getLocation(), LoungeType.ROULETTE_TABLE, NEAR_RADIUS_METERS);
            if (recOpt.isEmpty()) {
                LoungeTexts.sendError(player, "近くにルーレットテーブルがありません (8m 以内)。");
                return;
            }
            boolean practice = args.length >= 3 && "practice".equalsIgnoreCase(args[2]);
            ActionResult res = rouletteManager.seatOrOpen(player, recOpt.get(), practice);
            sendActionResult(player, res);
            return;
        }

        String installId = rouletteManager.activeInstallIdForPlayer(pid);
        if (installId == null) {
            Optional<InstallationRecord> near = installationManager.findNearest(
                    player.getLocation(), LoungeType.ROULETTE_TABLE, NEAR_RADIUS_METERS);
            if (near.isPresent() && ("bet".equals(act) || "mode".equals(act) || "status".equals(act))) {
                if ("status".equals(act)) {
                    printRouletteStatus(player, near.get().id());
                    return;
                }
                boolean initPractice = !("mode".equals(act) && args.length >= 3 && "real".equalsIgnoreCase(args[2]));
                ActionResult seatRes = rouletteManager.seatOrOpen(player, near.get(), initPractice);
                if (!seatRes.ok()) {
                    LoungeTexts.sendError(player, seatRes.messageJp());
                    return;
                }
                installId = near.get().id();
            } else {
                LoungeTexts.sendWarn(player, "先にルーレットテーブルの近くで /lounge roulette join を実行してください。");
                return;
            }
        }

        // Even when already seated, game operations require being at the table
        // (same world, within 12m, allowed world). leave/status stay remote-capable.
        if (isRouletteDistanceRequired(act)) {
            InstallationRecord rec = installationManager.get(installId).orElse(null);
            if (!rouletteInRange(player, rec)) {
                LoungeTexts.sendError(player,
                        "ルーレットテーブルから離れすぎているか、同じワールドにいません (12m 以内で操作してください)。");
                return;
            }
        }

        switch (act) {
            case "leave" -> sendActionResult(player, rouletteManager.unseatPlayer(player, installId));
            case "mode" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge roulette mode <real|practice>");
                    return;
                }
                String m = args[2].toLowerCase(Locale.ROOT);
                Boolean practice = switch (m) {
                    case "real", "本番" -> Boolean.FALSE;
                    case "practice", "練習", "free" -> Boolean.TRUE;
                    default -> null;
                };
                if (practice == null) {
                    LoungeTexts.sendError(player, "モードは real または practice を指定してください。");
                    return;
                }
                sendActionResult(player, rouletteManager.setMode(player, installId, practice));
            }
            case "bet" -> {
                if (args.length < 4) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge roulette bet <スポット> <100|500|1000|5000|10000>");
                    return;
                }
                long chipCoins;
                try {
                    chipCoins = Long.parseLong(args[args.length - 1]);
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "金額は整数 (100 / 500 / 1000 / 5000 / 10000) で指定してください。");
                    return;
                }
                String rawSpot = joinArgs(args, 2, args.length - 1);
                Optional<RouletteBetSpot> spotOpt = RouletteBetSpot.parseUserAlias(rawSpot);
                if (spotOpt.isEmpty()) {
                    LoungeTexts.sendError(player, "無効なベットスポット: " + rawSpot + " (例: 17, 14/17, 1/2/4/5, red, doz1, col3)");
                    return;
                }
                sendActionResult(player, rouletteManager.placeBet(player, installId, spotOpt.get().id(), chipCoins));
            }
            case "remove" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge roulette remove <スポット> [金額]");
                    return;
                }
                long amount = 0L;
                int spotEnd = args.length;
                if (args.length >= 4) {
                    try {
                        long parsed = Long.parseLong(args[args.length - 1]);
                        if (parsed > 0L) {
                            amount = parsed;
                            spotEnd = args.length - 1;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
                String rawSpot = joinArgs(args, 2, spotEnd);
                Optional<RouletteBetSpot> spotOpt = RouletteBetSpot.parseUserAlias(rawSpot);
                if (spotOpt.isEmpty()) {
                    LoungeTexts.sendError(player, "無効なベットスポット: " + rawSpot);
                    return;
                }
                sendActionResult(player, rouletteManager.removeBet(player, installId, spotOpt.get().id(), amount));
            }
            case "undo" -> sendActionResult(player, rouletteManager.undoBet(player, installId));
            case "clear" -> sendActionResult(player, rouletteManager.clearBets(player, installId));
            case "rebet" -> sendActionResult(player, rouletteManager.rebet(player, installId));
            case "double", "2x" -> sendActionResult(player, rouletteManager.doubleBets(player, installId));
            case "spin" -> sendActionResult(player, rouletteManager.spin(player, installId));
            case "reset" -> sendActionResult(player, rouletteManager.resetPracticeChips(player, installId));
            case "status" -> printRouletteStatus(player, installId);
            default -> LoungeTexts.sendWarn(player,
                    "使い方: /lounge roulette <join|leave|mode|bet|remove|undo|clear|rebet|double|spin|reset|status>");
        }
    }

    private void handleBlackjack(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (blackjackManager == null) {
            LoungeTexts.sendError(player, "ブラックジャック機能が利用できません。");
            return;
        }
        if (args.length < 2) {
            LoungeTexts.sendWarn(player,
                    "使い方: /lounge bj <bet|deal|hit|stand|double|split|surrender|insurance|mode|chip|refill|leave>");
            return;
        }
        String act = args[1].toLowerCase(Locale.ROOT);
        UUID pid = player.getUniqueId();

        if ("chip".equals(act)) {
            BlackjackTableEngine.ActionResult res;
            if (args.length >= 3) {
                long amt;
                try {
                    amt = Long.parseLong(args[2]);
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "チップ額は数値で指定してください (100/500/1000/5000/10000)。");
                    return;
                }
                res = blackjackManager.setChipDenomination(player, amt);
            } else {
                res = blackjackManager.cycleChipDenomination(player);
            }
            sendBlackjackResult(player, res);
            return;
        }

        if ("refill".equals(act)) {
            sendBlackjackResult(player, blackjackManager.refillPracticeChips(player, blackjackManager.activeInstallIdForPlayer(pid)));
            return;
        }

        if ("leave".equals(act)) {
            sendBlackjackResult(player, blackjackManager.leaveSeat(player, blackjackManager.activeInstallIdForPlayer(pid)));
            return;
        }

        String installId = blackjackManager.activeInstallIdForPlayer(pid);
        InstallationRecord rec = installId != null ? installationManager.get(installId).orElse(null) : null;
        if (rec == null) {
            rec = installationManager.findNearest(player.getLocation(), LoungeType.BLACKJACK_TABLE, NEAR_RADIUS_METERS)
                    .orElse(null);
            if (rec == null) {
                LoungeTexts.sendWarn(player, "近くにブラックジャックテーブルがありません (8m 以内)。");
                return;
            }
            installId = rec.id();
        }

        // Even when already seated, game operations require being at the table
        // (same world, within 12m, allowed world). leave stays remote-capable.
        if (isBlackjackDistanceRequired(act) && !blackjackInRange(player, rec)) {
            LoungeTexts.sendError(player,
                    "ブラックジャックテーブルから離れすぎているか、同じワールドにいません (12m 以内で操作してください)。");
            return;
        }

        switch (act) {
            case "bet" -> {
                long amt = blackjackManager.selectedChipCoins(pid);
                if (args.length >= 3) {
                    try {
                        amt = Long.parseLong(args[2]);
                    } catch (NumberFormatException ex) {
                        LoungeTexts.sendError(player, "ベット額は数値で指定してください。");
                        return;
                    }
                    if (!BlackjackTableEngine.isValidBetAmount(amt)) {
                        LoungeTexts.sendError(
                                player,
                                "ベット額は " + BlackjackTableEngine.MIN_BET_COINS
                                        + " 以上かつ " + BlackjackTableEngine.BET_STEP_COINS
                                        + " 単位で指定してください。");
                        return;
                    }
                }
                int seatIdx = -1;
                if (args.length >= 4) {
                    try {
                        seatIdx = Integer.parseInt(args[3]) - 1;
                    } catch (NumberFormatException ex) {
                        LoungeTexts.sendError(player, "席番号は 1〜5 で指定してください。");
                        return;
                    }
                }
                sendBlackjackResult(player, blackjackManager.betOnSeat(player, rec, seatIdx, amt));
            }
            case "deal", "ready" -> sendBlackjackResult(player, blackjackManager.dealOrReady(player, installId));
            case "hit" -> sendBlackjackResult(player, blackjackManager.hit(player, installId));
            case "stand" -> sendBlackjackResult(player, blackjackManager.stand(player, installId));
            case "double", "dd" -> sendBlackjackResult(player, blackjackManager.doubleDown(player, installId));
            case "split" -> sendBlackjackResult(player, blackjackManager.split(player, installId));
            case "surrender", "surr" -> sendBlackjackResult(player, blackjackManager.surrender(player, installId));
            case "insurance", "ins" -> {
                boolean take = args.length < 3
                        || !("no".equalsIgnoreCase(args[2]) || "off".equalsIgnoreCase(args[2]) || "skip".equalsIgnoreCase(args[2]));
                sendBlackjackResult(player, blackjackManager.decideInsurance(player, installId, take));
            }
            case "mode" -> {
                BlackjackTableEngine.ActionResult res;
                if (args.length >= 3) {
                    String m = args[2].toLowerCase(Locale.ROOT);
                    if ("practice".equals(m) || "free".equals(m)) {
                        res = blackjackManager.setPracticeMode(player, rec, true);
                    } else if ("real".equals(m) || "coin".equals(m) || "coins".equals(m)) {
                        res = blackjackManager.setPracticeMode(player, rec, false);
                    } else {
                        LoungeTexts.sendWarn(player, "使い方: /lounge bj mode <real|practice>");
                        return;
                    }
                } else {
                    res = blackjackManager.togglePracticeMode(player, rec);
                }
                sendBlackjackResult(player, res);
            }
            default -> LoungeTexts.sendWarn(player,
                    "使い方: /lounge bj <bet|deal|hit|stand|double|split|surrender|insurance|mode|chip|refill|leave>");
        }
    }

    private void handleLifeGame(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (lifeGameManager == null) {
            LoungeTexts.sendError(player, "フグ人生ゲーム機能が利用できません。");
            return;
        }
        UUID pid = player.getUniqueId();
        String act = args.length >= 2 ? args[1].trim().toLowerCase(Locale.ROOT) : "open";

        if ("open".equals(act)) {
            Optional<InstallationRecord> recOpt = installationManager.findNearest(
                    player.getLocation(), LoungeType.LIFE_GAME_TABLE, NEAR_RADIUS_METERS);
            if (recOpt.isEmpty()) {
                LoungeTexts.sendWarn(player, "近くにフグ人生ゲーム卓がありません (8m 以内)。");
                return;
            }
            InstallationRecord rec = recOpt.get();
            if (!lifeGameManager.validateTableAccess(player, rec)) {
                LoungeTexts.sendError(player, "フグ人生ゲーム卓の近く(8m以内・同じワールド・許可ワールド)で操作してください。");
                return;
            }
            if (lifeGameCompanionBridge != null && lifeGameCompanionBridge.openForPlayer(player, rec)) {
                return;
            }
            printLifeGameStatus(player, rec);
            sendLifeGameUsage(player);
            return;
        }

        String activeId = !"join".equals(act) ? lifeGameManager.activeInstallIdForPlayer(pid) : null;
        InstallationRecord rec = null;
        if (activeId != null) {
            rec = installationManager.get(activeId).orElse(null);
            if (rec == null && ("leave".equals(act) || "forfeit".equals(act) || "status".equals(act))) {
                rec = lifeGameManager.runtimeForInstall(activeId)
                        .map(LifeGameManager.TableRuntime::record)
                        .orElse(null);
            }
        }
        if (rec == null) {
            rec = installationManager.findNearest(
                    player.getLocation(), LoungeType.LIFE_GAME_TABLE, NEAR_RADIUS_METERS).orElse(null);
        }
        if (rec == null) {
            if ("leave".equals(act) || "forfeit".equals(act)) {
                LoungeTexts.sendWarn(player, "現在フグ人生ゲーム卓に着席していません。");
            } else {
                LoungeTexts.sendWarn(player, "近くにフグ人生ゲーム卓がありません (8m 以内)。");
            }
            return;
        }
        boolean allowAwayExit = "leave".equals(act) || "forfeit".equals(act)
                || ("status".equals(act) && activeId != null && activeId.equals(rec.id()));
        if (!allowAwayExit && !lifeGameManager.validateTableAccess(player, rec)) {
            LoungeTexts.sendError(player, "フグ人生ゲーム卓から離れすぎているか、利用できないワールドです (同じワールド・8m 以内)。");
            return;
        }

        String installId = rec.id();
        long now = System.currentTimeMillis();
        var rtOpt = lifeGameManager.runtimeForInstall(installId);
        long matchGen = rtOpt.map(LifeGameManager.TableRuntime::matchGeneration).orElse(-1L);

        switch (act) {
            case "join" -> {
                int seatIdx = -1;
                if (args.length >= 3) {
                    try {
                        seatIdx = Integer.parseInt(args[2]);
                    } catch (NumberFormatException ex) {
                        LoungeTexts.sendError(player, "席番号は 0〜5 の整数で指定してください。");
                        return;
                    }
                }
                sendLifeGameResult(player, lifeGameManager.joinSeat(player, rec, seatIdx));
            }
            case "leave" -> {
                LifeGameManager.ActionResult res = lifeGameManager.leaveSeat(player, installId);
                sendLifeGameResult(player, res);
                if (res.ok() && lifeGameCompanionBridge != null) {
                    lifeGameCompanionBridge.sendCloseSnapshot(player, installId);
                }
            }
            case "ready" -> sendLifeGameResult(player, lifeGameManager.toggleReady(pid, installId, now));
            case "start" -> sendLifeGameResult(player, lifeGameManager.startMatch(pid, installId, -1L, now));
            case "spin" -> sendLifeGameResult(player, lifeGameManager.spinWheel(pid, installId, matchGen, -1L, -1L, now));
            case "forfeit" -> {
                LifeGameManager.ActionResult res = lifeGameManager.forfeitMatch(pid, installId, now);
                sendLifeGameResult(player, res);
                if (res.ok() && lifeGameCompanionBridge != null) {
                    lifeGameCompanionBridge.sendCloseSnapshot(player, installId);
                }
            }
            case "fastbot" -> sendLifeGameResult(player, lifeGameManager.toggleFastBotMode(pid, installId));
            case "status" -> printLifeGameStatus(player, rec);
            case "course" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge lifegame course <short|long>");
                    return;
                }
                String rawCourse = args[2].trim().toLowerCase(Locale.ROOT);
                int courseOrd = switch (rawCourse) {
                    case "short", "short_36", "36" -> CourseType.SHORT_36.ordinal();
                    case "long", "long_68", "68" -> CourseType.LONG_68.ordinal();
                    default -> -1;
                };
                if (courseOrd < 0) {
                    LoungeTexts.sendError(player, "コースは short または long を指定してください。");
                    return;
                }
                sendLifeGameResult(player, lifeGameManager.setCourse(pid, installId, courseOrd, now));
            }
            case "rate" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge lifegame rate <0|1|2|3|4|free|light|standard|high|whale>");
                    return;
                }
                Integer tierOrd = parseLifeGameRateTier(args[2]);
                if (tierOrd == null) {
                    LoungeTexts.sendError(player, "レートは 0..4 または free / light / standard / high / whale を指定してください。");
                    return;
                }
                sendLifeGameResult(player, lifeGameManager.setRateTier(pid, installId, tierOrd, now));
            }
            case "addbot" -> {
                int persOrd = BotPersonality.STEADY.ordinal();
                if (args.length >= 3) {
                    Integer parsed = parseLifeGameBotPersonality(args[2]);
                    if (parsed == null) {
                        LoungeTexts.sendError(player, "ボット性格は steady / gambler / raid のいずれかを指定してください。");
                        return;
                    }
                    persOrd = parsed;
                }
                sendLifeGameResult(player, lifeGameManager.addBot(pid, installId, persOrd, now));
            }
            case "removebot" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge lifegame removebot <seat 0..5>");
                    return;
                }
                int seatIdx;
                try {
                    seatIdx = Integer.parseInt(args[2]);
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "席番号は 0〜5 の整数で指定してください。");
                    return;
                }
                sendLifeGameResult(player, lifeGameManager.removeBot(pid, installId, seatIdx, now));
            }
            case "branch" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge lifegame branch <index>");
                    return;
                }
                int idx;
                try {
                    idx = Integer.parseInt(args[2]);
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "選択肢番号は整数で指定してください。");
                    return;
                }
                sendLifeGameResult(player, lifeGameManager.chooseBranch(pid, installId, matchGen, -1L, -1L, idx, "", now));
            }
            case "option" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge lifegame option <index>");
                    return;
                }
                int idx;
                try {
                    idx = Integer.parseInt(args[2]);
                } catch (NumberFormatException ex) {
                    LoungeTexts.sendError(player, "選択肢番号は整数で指定してください。");
                    return;
                }
                sendLifeGameResult(player, lifeGameManager.chooseOption(pid, installId, matchGen, -1L, -1L, idx, now));
            }
            case "predict" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(player, "使い方: /lounge lifegame predict <high|low>");
                    return;
                }
                String g = args[2].trim().toLowerCase(Locale.ROOT);
                Boolean high = switch (g) {
                    case "high", "h" -> Boolean.TRUE;
                    case "low", "l" -> Boolean.FALSE;
                    default -> null;
                };
                if (high == null) {
                    LoungeTexts.sendError(player, "予想は high または low を指定してください。");
                    return;
                }
                long targetTurnSeq = rtOpt.map(r -> r.engine().nextPredictionTargetTurnSeq()).orElse(1L);
                sendLifeGameResult(player, lifeGameManager.predictGoalHighLow(pid, installId, matchGen, -1L, targetTurnSeq, high, now));
            }
            default -> sendLifeGameUsage(player);
        }
    }

    private static Integer parseLifeGameRateTier(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "0", "free", "無料" -> RateTier.FREE.ordinal();
            case "1", "light", "ライト" -> RateTier.LIGHT.ordinal();
            case "2", "standard", "std", "スタンダード" -> RateTier.STANDARD.ordinal();
            case "3", "high", "ハイ" -> RateTier.HIGH.ordinal();
            case "4", "whale", "富豪" -> RateTier.WHALE.ordinal();
            default -> null;
        };
    }

    private static Integer parseLifeGameBotPersonality(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "steady", "0" -> BotPersonality.STEADY.ordinal();
            case "gambler", "1" -> BotPersonality.GAMBLER.ordinal();
            case "raid", "raider", "raid_charger", "2" -> BotPersonality.RAIDER.ordinal();
            default -> null;
        };
    }

    private void printLifeGameStatus(Player player, InstallationRecord rec) {
        var rtOpt = lifeGameManager.runtimeForInstall(rec.id());
        if (rtOpt.isEmpty()) {
            LoungeTexts.sendInfo(player, "フグ人生ゲーム卓 [ID:" + rec.id().substring(0, 8) + "] 待機中 (/lounge lifegame join で参加)");
            return;
        }
        var rt = rtOpt.get();
        var eng = rt.engine();
        LoungeTexts.sendInfo(player, "フグ人生ゲーム状態: " + rt.state().name() + " / フェーズ=" + eng.getPhase().name()
                + " | コース=" + eng.getCourse().displayName()
                + " | レート=" + eng.getRateTier().displayName()
                + " | 席=" + eng.getOccupiedCount() + "/6");
        for (SeatState s : eng.getOccupiedSeats()) {
            player.sendMessage(LoungeTexts.lore(
                    "  席" + s.seatIndex() + ": " + s.displayName()
                            + (s.bot() ? " [AI]" : (s.ready() ? " [準備OK]" : " [準備中]"))
                            + " | $" + String.format(Locale.US, "%,d", s.cash())
                            + " | 職業=" + s.job().displayName()
                            + " | ピン=" + s.totalPins(),
                    s.seatIndex() == eng.getCurrentSeatIndex() ? NamedTextColor.GOLD : NamedTextColor.GRAY));
        }
        List<OptionDef> opts = eng.getCurrentOptions();
        if (!opts.isEmpty()) {
            player.sendMessage(LoungeTexts.lore("  現在の選択肢:", NamedTextColor.AQUA));
            for (OptionDef opt : opts) {
                player.sendMessage(LoungeTexts.lore("    [" + opt.index() + "] " + opt.label(), NamedTextColor.YELLOW));
            }
        }
    }

    private static void sendLifeGameUsage(Player player) {
        LoungeTexts.sendWarn(player, "使い方: /lounge lifegame <open|join|leave|ready|start|spin|forfeit|fastbot|status>");
        player.sendMessage(LoungeTexts.lore(
                "  ロビー設定: course <short|long> | rate <free|light|standard|high|whale> | addbot [steady|gambler|raid] | removebot <0..5>",
                NamedTextColor.GRAY));
        player.sendMessage(LoungeTexts.lore(
                "  対局操作: branch <index> | option <index> | predict <high|low>",
                NamedTextColor.GRAY));
    }

    private static void sendLifeGameResult(Player player, LifeGameManager.ActionResult res) {
        if (res.ok()) {
            LoungeTexts.sendSuccess(player, res.messageJp());
        } else {
            LoungeTexts.sendError(player, res.messageJp());
        }
    }

    /** Roulette actions that require the player to be at the table (same world, within 12m). */
    public static boolean isRouletteDistanceRequired(String action) {
        if (action == null) {
            return false;
        }
        return switch (action.trim().toLowerCase(Locale.ROOT)) {
            case "bet", "remove", "undo", "clear", "rebet", "double", "2x", "spin", "mode", "reset", "join" -> true;
            default -> false;
        };
    }

    /** Blackjack actions that require the player to be at the table (same world, within 12m). */
    public static boolean isBlackjackDistanceRequired(String action) {
        if (action == null) {
            return false;
        }
        return switch (action.trim().toLowerCase(Locale.ROOT)) {
            case "bet", "deal", "ready", "hit", "stand", "double", "dd", "split",
                    "surrender", "surr", "insurance", "ins", "mode" -> true;
            default -> false;
        };
    }

    private boolean rouletteInRange(Player player, InstallationRecord rec) {
        if (player == null || rec == null || player.getLocation() == null
                || player.getLocation().getWorld() == null) {
            return false;
        }
        Vec3 center = LoungeGeometry.rouletteTableCenter(rec.origin(), rec.facing());
        org.bukkit.Location loc = player.getLocation();
        double dx = loc.getX() - center.x();
        double dy = loc.getY() - center.y();
        double dz = loc.getZ() - center.z();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return RouletteManager.canEnterTable(config, loc.getWorld().getName(), rec.world(), distance);
    }

    private boolean blackjackInRange(Player player, InstallationRecord rec) {
        if (player == null || rec == null || player.getLocation() == null
                || player.getLocation().getWorld() == null) {
            return false;
        }
        Vec3 center = BlackjackWorldGeometry.tableCenter(rec.origin(), rec.facing());
        org.bukkit.Location loc = player.getLocation();
        double dx = loc.getX() - center.x();
        double dy = loc.getY() - center.y();
        double dz = loc.getZ() - center.z();
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return BlackjackManager.canEnterTable(config, loc.getWorld().getName(), rec.world(), distance);
    }

    private static void sendBlackjackResult(Player player, BlackjackTableEngine.ActionResult res) {
        if (res.ok()) {
            LoungeTexts.sendSuccess(player, res.messageJp());
        } else {
            LoungeTexts.sendError(player, res.messageJp());
        }
    }

    private void printRouletteStatus(Player player, String installId) {
        TableRuntime rt = rouletteManager.runtimeForInstall(installId).orElse(null);
        if (rt == null) {
            LoungeTexts.sendInfo(player, "ルーレットテーブルは待機中です。");
            return;
        }
        var eng = rt.engine();
        LoungeTexts.sendInfo(player, "ルーレット状態: " + eng.phase().name() + " | ラウンド #" + eng.roundNumber()
                + " | 着席: " + eng.seatCount() + "/6名");
        if (!eng.history().isEmpty()) {
            List<String> labels = new ArrayList<>();
            int lim = Math.min(10, eng.history().size());
            for (int i = 0; i < lim; i++) {
                labels.add(RouletteWheel.pocketLabelJp(eng.history().get(i)));
            }
            player.sendMessage(LoungeTexts.lore("  直近履歴: " + String.join(", ", labels), NamedTextColor.GRAY));
        }
        PlayerSeat seat = eng.seat(player.getUniqueId()).orElse(null);
        if (seat != null) {
            String unit = seat.practiceMode() ? "チップ" : "コイン";
            player.sendMessage(LoungeTexts.lore(
                    "  あなたの席: " + (seat.practiceMode() ? "練習モード (残高: " + seat.practiceChips() + ")" : "本番コイン")
                            + " | ベット合計: " + seat.totalStagedCoins() + unit,
                    NamedTextColor.AQUA));
        }
    }

    private static void sendActionResult(Player player, ActionResult res) {
        if (res.ok()) {
            LoungeTexts.sendSuccess(player, res.messageJp());
        } else {
            LoungeTexts.sendError(player, res.messageJp());
        }
    }

    private static String joinArgs(String[] args, int from, int to) {
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            if (i > from) sb.append(' ');
            sb.append(args[i]);
        }
        return sb.toString();
    }

    private static UnoColor parseUnoColorArg(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "R", "RED" -> UnoColor.RED;
            case "B", "BLUE" -> UnoColor.BLUE;
            case "G", "GREEN" -> UnoColor.GREEN;
            case "Y", "YELLOW" -> UnoColor.YELLOW;
            default -> null;
        };
    }

    private void handleStats(CommandSender sender, String[] args) {
        if (args.length >= 2) {
            String name = args[1];
            Player online = Bukkit.getPlayerExact(name);
            if (online != null) {
                displayStatsAsync(sender, online.getUniqueId(), online.getName());
                return;
            }
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
            if (cached != null) {
                displayStatsAsync(sender, cached.getUniqueId(),
                        cached.getName() != null ? cached.getName() : name);
                return;
            }
            // Never mint a UUID from a name: fall back to the stats DB (case-insensitive).
            db.callAsync(() -> db.findStatsByName(name))
                    .whenComplete((found, ex) -> {
                        if (!plugin.isEnabled()) {
                            return;
                        }
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (!plugin.isEnabled()) {
                                return;
                            }
                            if (ex != null) {
                                LoungeTexts.sendError(sender, "戦績の読み込みに失敗しました。");
                            } else if (found == null || found.isEmpty()) {
                                LoungeTexts.sendError(sender, "プレイヤー " + name + " が見つかりません。");
                            } else {
                                sendStatsLines(sender, found.get());
                            }
                        });
                    });
            return;
        }
        if (sender instanceof Player player) {
            displayStatsAsync(sender, player.getUniqueId(), player.getName());
        } else {
            LoungeTexts.sendWarn(sender, "コンソールからは /lounge stats <player> を指定してください。");
        }
    }

    private void displayStatsAsync(CommandSender sender, UUID targetId, String labelName) {
        db.callAsync(() -> db.getStats(targetId))
                .whenComplete((recOpt, ex) -> {
                    if (!plugin.isEnabled()) {
                        return;
                    }
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (!plugin.isEnabled()) {
                            return;
                        }
                        if (ex != null) {
                            LoungeTexts.sendError(sender, "戦績の読み込みに失敗しました。");
                        } else if (recOpt == null || recOpt.isEmpty()) {
                            LoungeTexts.sendInfo(sender, labelName + " の戦績はまだありません。");
                        } else {
                            sendStatsLines(sender, recOpt.get());
                        }
                    });
                });
    }

    private static void sendStatsLines(CommandSender sender, StatsRecord s) {
        LoungeTexts.sendInfo(sender, s.playerName() + " のラウンジ戦績:");
        sender.sendMessage(LoungeTexts.lore(
                "  ビリヤード: " + s.billiardsWins() + "勝 / " + s.billiardsGames() + "戦 (8B:" + s.billiards8BallWins()
                        + " 9B:" + s.billiards9BallWins() + " ランアウト:" + s.billiardsRunouts() + ")",
                NamedTextColor.AQUA));
        sender.sendMessage(LoungeTexts.lore(
                "  ダーツ: " + s.dartsWins() + "勝 / " + s.dartsGames() + "戦 (最高CU:" + s.dartsBestCountup()
                        + " 180:" + s.darts180Count() + " Bull:" + s.dartsBullsCount() + ")",
                NamedTextColor.GREEN));
        sender.sendMessage(LoungeTexts.lore(
                "  カード: " + s.cardGamesPlayed() + "戦 (UNO:" + s.unoWins()
                        + " 大富豪:" + s.daifugoWins() + " ババ:" + s.oldMaidWins()
                        + " 7並べ:" + s.sevensWins() + " スピード:" + s.speedWins() + ")",
                NamedTextColor.YELLOW));
        sender.sendMessage(LoungeTexts.lore(
                "  ポーカー: " + s.pokerWins() + "勝 (ハンド勝:" + s.pokerHandsWon() + ")",
                NamedTextColor.LIGHT_PURPLE));
        sender.sendMessage(LoungeTexts.lore(
                "  ルーレット: " + s.rouletteWins() + "勝 / " + s.rouletteSpins() + "回転 (最高配当:" + LoungeTexts.formatCoins(s.rouletteBestPayoutMinor()) + ")",
                NamedTextColor.GOLD));
        sender.sendMessage(LoungeTexts.lore(
                "  ブラックジャック: " + s.blackjackWins() + "勝 / " + s.blackjackHands() + "ハンド (BJ:" + s.blackjackNaturals() + "回)",
                NamedTextColor.AQUA));
        sender.sendMessage(LoungeTexts.lore(
                "  コイントス: " + s.cointossWins() + "勝 / " + s.cointossGames() + "戦",
                NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore(
                "  チンチロ: " + s.chinchiroWins() + "勝 / " + s.chinchiroGames() + "戦",
                NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore(
                "  フグ人生ゲーム: " + s.lifegameWins() + "勝 / " + s.lifegameGames()
                        + "戦 (最高総資産 $" + String.format(Locale.US, "%,d", s.lifegameBestAsset()) + ")",
                NamedTextColor.GOLD));
        sender.sendMessage(LoungeTexts.lore(
                "  賭け収支: " + (s.wagerNetMinor() >= 0 ? "+" : "") + LoungeTexts.formatCoins(s.wagerNetMinor()),
                s.wagerNetMinor() >= 0 ? NamedTextColor.GOLD : NamedTextColor.RED));
    }

    private void handleRanking(CommandSender sender, String[] args) {
        String filterRaw = args.length >= 2 ? args[1].trim().toLowerCase(Locale.ROOT) : null;
        boolean coinTossFilter = "cointoss".equals(filterRaw) || "ct".equals(filterRaw) || "toss".equals(filterRaw);
        boolean chinchiroFilter = "chinchiro".equals(filterRaw) || "chin".equals(filterRaw) || "ccr".equals(filterRaw);
        LoungeType filter = filterRaw == null || coinTossFilter || chinchiroFilter
                ? null
                : LoungeType.parse(args[1]);
        if (args.length >= 2 && filter == null && !coinTossFilter && !chinchiroFilter) {
            LoungeTexts.sendError(sender,
                    "使い方: /lounge ranking [billiards|darts|card|poker|roulette|blackjack|lifegame|cointoss|chinchiro]");
            return;
        }
        boolean all = filterRaw == null;
        record RankingData(
                List<StatsRecord> topBilliards,
                List<StatsRecord> topDarts,
                List<StatsRecord> topCountUp,
                List<StatsRecord> topUno,
                List<StatsRecord> topDaifugo,
                List<StatsRecord> topPoker,
                List<StatsRecord> topRoulette,
                List<StatsRecord> topBlackjack,
                List<StatsRecord> topLifeGame,
                List<StatsRecord> topCoinToss,
                List<StatsRecord> topChinchiro) {}
        db.callAsync(() -> {
                    List<StatsRecord> topB = List.of();
                    List<StatsRecord> topD = List.of();
                    List<StatsRecord> topCu = List.of();
                    List<StatsRecord> topUno = List.of();
                    List<StatsRecord> topDf = List.of();
                    List<StatsRecord> topPoker = List.of();
                    List<StatsRecord> topRoulette = List.of();
                    List<StatsRecord> topBlackjack = List.of();
                    List<StatsRecord> topLifeGame = List.of();
                    List<StatsRecord> topCt = List.of();
                    List<StatsRecord> topChin = List.of();
                    if (all || filter == LoungeType.BILLIARDS) {
                        topB = db.topByBilliardsWins(5);
                    }
                    if (all || filter == LoungeType.DARTS) {
                        topD = db.topByDartsWins(5);
                        topCu = db.topByDartsBestCountUp(5);
                    }
                    if (all || filter == LoungeType.CARD_TABLE) {
                        topUno = db.topByCardWins(CardGameType.UNO, 5);
                        topDf = db.topByCardWins(CardGameType.DAIFUGO, 5);
                    }
                    if (all || filter == LoungeType.POKER_TABLE) {
                        topPoker = db.topByPokerWins(5);
                    }
                    if (all || filter == LoungeType.ROULETTE_TABLE) {
                        topRoulette = db.topByRouletteWins(5);
                    }
                    if (all || filter == LoungeType.BLACKJACK_TABLE) {
                        topBlackjack = db.topByBlackjackWins(5);
                    }
                    if (all || filter == LoungeType.LIFE_GAME_TABLE) {
                        topLifeGame = db.topByLifeGameWins(5);
                    }
                    if (all || coinTossFilter) {
                        topCt = db.topByCoinTossWins(5);
                    }
                    if (all || chinchiroFilter) {
                        topChin = db.topByChinchiroWins(5);
                    }
                    return new RankingData(topB, topD, topCu, topUno, topDf, topPoker,
                            topRoulette, topBlackjack, topLifeGame, topCt, topChin);
                })
                .whenComplete((data, ex) -> {
                    if (!plugin.isEnabled()) {
                        return;
                    }
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        if (!plugin.isEnabled()) {
                            return;
                        }
                        if (ex != null || data == null) {
                            LoungeTexts.sendError(sender, "ランキングの読み込みに失敗しました。");
                            return;
                        }
                        if (all || filter == LoungeType.BILLIARDS) {
                            LoungeTexts.sendInfo(sender, "ビリヤード勝利数 TOP 5:");
                            printRankList(sender, data.topBilliards(), 0);
                        }
                        if (all || filter == LoungeType.DARTS) {
                            LoungeTexts.sendInfo(sender, "ダーツ勝利数 TOP 5:");
                            printRankList(sender, data.topDarts(), 1);
                            LoungeTexts.sendInfo(sender, "ダーツ カウントアップ最高点 TOP 5:");
                            printRankList(sender, data.topCountUp(), 2);
                        }
                        if (all || filter == LoungeType.CARD_TABLE) {
                            LoungeTexts.sendInfo(sender, "UNO 勝利数 TOP 5:");
                            printRankList(sender, data.topUno(), 3);
                            LoungeTexts.sendInfo(sender, "大富豪 勝利数 TOP 5:");
                            printRankList(sender, data.topDaifugo(), 4);
                        }
                        if (all || filter == LoungeType.POKER_TABLE) {
                            LoungeTexts.sendInfo(sender, "ポーカー勝利数 TOP 5:");
                            printRankList(sender, data.topPoker(), 5);
                        }
                        if (all || filter == LoungeType.ROULETTE_TABLE) {
                            LoungeTexts.sendInfo(sender, "ルーレット勝利数 TOP 5:");
                            printRankList(sender, data.topRoulette(), 6);
                        }
                        if (all || filter == LoungeType.BLACKJACK_TABLE) {
                            LoungeTexts.sendInfo(sender, "ブラックジャック勝利数 TOP 5:");
                            printRankList(sender, data.topBlackjack(), 7);
                        }
                        if (all || filter == LoungeType.LIFE_GAME_TABLE) {
                            LoungeTexts.sendInfo(sender, "フグ人生ゲーム勝利数 TOP 5:");
                            printRankList(sender, data.topLifeGame(), 10);
                        }
                        if (all || coinTossFilter) {
                            LoungeTexts.sendInfo(sender, "コイントス勝利数 TOP 5:");
                            printRankList(sender, data.topCoinToss(), 8);
                        }
                        if (all || chinchiroFilter) {
                            LoungeTexts.sendInfo(sender, "チンチロ勝利数 TOP 5:");
                            printRankList(sender, data.topChinchiro(), 9);
                        }
                    });
                });
    }

    private static void printRankList(CommandSender sender, List<StatsRecord> rows, int mode) {
        if (rows.isEmpty()) {
            sender.sendMessage(LoungeTexts.lore("  (記録なし)", NamedTextColor.GRAY));
            return;
        }
        for (int i = 0; i < rows.size(); i++) {
            StatsRecord r = rows.get(i);
            String metric = switch (mode) {
                case 0 -> r.billiardsWins() + "勝 / " + r.billiardsGames() + "戦";
                case 1 -> r.dartsWins() + "勝 (180: " + r.darts180Count() + ")";
                case 2 -> r.dartsBestCountup() + " 点";
                case 3 -> r.unoWins() + "勝";
                case 4 -> r.daifugoWins() + "勝";
                case 5 -> r.pokerWins() + "勝 (ハンド勝:" + r.pokerHandsWon() + ")";
                case 6 -> r.rouletteWins() + "勝 / " + r.rouletteSpins() + "回転 (最高 " + LoungeTexts.formatCoins(r.rouletteBestPayoutMinor()) + ")";
                case 7 -> r.blackjackWins() + "勝 / " + r.blackjackHands() + "ハンド (BJ: " + r.blackjackNaturals() + "回)";
                case 8 -> r.cointossWins() + "勝 / " + r.cointossGames() + "戦";
                case 10 -> r.lifegameWins() + "勝 / " + r.lifegameGames() + "戦 (最高総資産 $" + String.format(Locale.US, "%,d", r.lifegameBestAsset()) + ")";
                default -> r.chinchiroWins() + "勝 / " + r.chinchiroGames() + "戦";
            };
            sender.sendMessage(LoungeTexts.lore("  " + (i + 1) + ". " + r.playerName() + " — " + metric, NamedTextColor.YELLOW));
        }
    }

    private void handlePack(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (!resourcePackService.enabled()) {
            LoungeTexts.sendWarn(player, "現在 3D リソースパック配信は無効化されています。");
            return;
        }
        resourcePackService.sendTo(player);
        LoungeTexts.sendSuccess(player, "FuguLounge 3D リソースパックを再送信しました。");
    }

    private void handleAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("fugu.lounge.admin")) {
            LoungeTexts.sendError(sender, "権限がありません (fugu.lounge.admin)。");
            return;
        }
        if (args.length < 2) {
            LoungeTexts.sendWarn(sender, "使い方: /lounge admin <give|remove|list|reload|legacy-migrate-entitlement>");
            return;
        }
        String adminSub = args[1].toLowerCase(Locale.ROOT);
        switch (adminSub) {
            case "give" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(sender, "使い方: /lounge admin give <player> <billiards|darts|card|poker|roulette|blackjack|lifegame> または /lounge admin give lifegame [player]");
                    return;
                }
                LoungeType firstAsType = LoungeType.parse(args[2]);
                LoungeType type;
                Player target;
                if (args.length == 3) {
                    if (firstAsType == null) {
                        LoungeTexts.sendWarn(sender, "使い方: /lounge admin give <player> <type> または /lounge admin give lifegame [player]");
                        return;
                    }
                    type = firstAsType;
                    target = requirePlayer(sender);
                    if (target == null) {
                        return;
                    }
                } else if (firstAsType != null && LoungeType.parse(args[3]) == null) {
                    type = firstAsType;
                    target = Bukkit.getPlayerExact(args[3]);
                    if (target == null || !target.isOnline()) {
                        LoungeTexts.sendError(sender, "オンラインのプレイヤー " + args[3] + " が見つかりません。");
                        return;
                    }
                } else {
                    target = Bukkit.getPlayerExact(args[2]);
                    if (target == null || !target.isOnline()) {
                        LoungeTexts.sendError(sender, "オンラインのプレイヤー " + args[2] + " が見つかりません。");
                        return;
                    }
                    type = LoungeType.parse(args[3]);
                    if (type == null) {
                        LoungeTexts.sendError(sender, "種類は billiards / darts / card / poker / roulette / blackjack / lifegame のいずれかを指定してください。");
                        return;
                    }
                }
                if (type == LoungeType.LIFE_GAME_TABLE && target.getInventory().firstEmpty() == -1) {
                    LoungeTexts.sendError(sender, target.getName() + " のインベントリに空きがないため付与できません。");
                    return;
                }
                ItemStack item = LoungeItems.createPlaceableItem(type);
                var leftover = target.getInventory().addItem(item);
                boolean dropped = !leftover.isEmpty();
                if (dropped) {
                    for (ItemStack rem : leftover.values()) {
                        target.getWorld().dropItemNaturally(target.getLocation(), rem);
                    }
                }
                LoungeTexts.sendSuccess(sender, target.getName() + " に " + type.displayName() + " を付与しました"
                        + (dropped ? "（足元にドロップ）" : "") + "。");
                if (!sender.equals(target)) {
                    LoungeTexts.sendSuccess(target, "管理者から " + type.displayName() + " を受け取りました。");
                }
            }
            case "remove" -> {
                if (args.length < 3) {
                    LoungeTexts.sendWarn(sender, "使い方: /lounge admin remove <id>");
                    return;
                }
                Optional<InstallationRecord> rec = installationManager.findByIdOrPrefix(args[2], null);
                if (rec.isEmpty()) {
                    LoungeTexts.sendError(sender, "指定した ID の家具が見つかりません。");
                    return;
                }
                Player actor = sender instanceof Player p ? p : null;
                if (installationManager.pickup(actor, rec.get().id(), true)) {
                    if (actor == null) {
                        LoungeTexts.sendSuccess(sender, "家具 [ID:" + rec.get().id().substring(0, 8) + "] を撤去しました。");
                    }
                }
            }
            case "list" -> {
                if (args.length < 3) {
                    printAdminList(sender, null);
                    return;
                }
                String raw = args[2];
                UUID direct = resolveOwnerFilterDirect(raw);
                if (direct != null) {
                    printAdminList(sender, direct);
                    return;
                }
                // Name-only owners resolve through the stats DB off the main thread ([P2-1]).
                db.callAsync(() -> db.findStatsByName(raw))
                        .whenComplete((found, ex) -> {
                            if (!plugin.isEnabled()) {
                                return;
                            }
                            Bukkit.getScheduler().runTask(plugin, () -> {
                                if (!plugin.isEnabled()) {
                                    return;
                                }
                                if (ex != null) {
                                    LoungeTexts.sendError(sender, "所有者情報の読み込みに失敗しました。");
                                    return;
                                }
                                UUID owner = found == null
                                        ? null
                                        : found.map(StatsRecord::playerUuid).orElse(null);
                                if (owner == null) {
                                    LoungeTexts.sendError(sender, "プレイヤー " + raw + " が見つかりません。");
                                    return;
                                }
                                printAdminList(sender, owner);
                            });
                        });
            }
            case "reload" -> {
                LoungeConfig reloaded = plugin.reloadLoungeConfig();
                LoungeTexts.sendSuccess(sender, "config.yml を再読み込みしました (ビリヤード "
                        + LoungeTexts.formatCoins(reloaded.billiardsPriceMinor()) + " / ダーツ "
                        + LoungeTexts.formatCoins(reloaded.dartsPriceMinor()) + " / カード "
                        + LoungeTexts.formatCoins(reloaded.cardTablePriceMinor()) + " / ポーカー "
                        + LoungeTexts.formatCoins(reloaded.pokerTablePriceMinor()) + ")。");
            }
            case "legacy-migrate-entitlement" -> {
                LegacyMigrationParse parsed = parseLegacyMigrationArgs(args);
                if (parsed.errorOrNull() != null) {
                    LoungeTexts.sendWarn(sender,
                            "使い方: /lounge admin legacy-migrate-entitlement <opId> --confirm-undelivered --evidence-id <evidenceId> ("
                                    + parsed.errorOrNull() + ")");
                    return;
                }
                plugin.migrateLegacyPurchaseEntitlement(sender, parsed.opId(), parsed.evidenceId());
            }
            default -> LoungeTexts.sendWarn(sender, "使い方: /lounge admin <give|remove|list|reload|legacy-migrate-entitlement>");
        }
    }

    /**
     * Resolves an owner filter without minting UUIDs from names and without blocking the main
     * thread on the DB: online → cached offline player → literal UUID. Name-only lookups return
     * {@code null} here and are resolved asynchronously via {@code db.findStatsByName}.
     */
    private UUID resolveOwnerFilterDirect(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Player online = Bukkit.getPlayerExact(raw);
        if (online != null) {
            return online.getUniqueId();
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(raw);
        if (cached != null) {
            return cached.getUniqueId();
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private void printAdminList(CommandSender sender, UUID ownerFilter) {
        Collection<InstallationRecord> rows = installationManager.listAll();
        int count = 0;
        for (InstallationRecord rec : rows) {
            if (ownerFilter != null && !ownerFilter.equals(rec.owner())) {
                continue;
            }
            count++;
            if (count <= 30) {
                sender.sendMessage(LoungeTexts.lore(
                        "  " + rec.id().substring(0, 8) + " " + rec.type().displayName()
                                + " owner=" + rec.owner().toString().substring(0, 8)
                                + " (" + rec.world() + " " + rec.x() + "," + rec.y() + "," + rec.z() + ")",
                        NamedTextColor.GRAY));
            }
        }
        LoungeTexts.sendInfo(sender, "登録済みラウンジ家具: " + count + " 件");
    }

    private static Player requirePlayer(CommandSender sender) {
        if (sender instanceof Player player) {
            return player;
        }
        LoungeTexts.sendError(sender, "このコマンドはプレイヤーのみ実行できます。");
        return null;
    }

    private void sendHelp(CommandSender sender, LoungeType aliasType) {
        String header = switch (aliasType) {
            case BILLIARDS -> "ビリヤード コマンド一覧:";
            case DARTS -> "ダーツ コマンド一覧:";
            case CARD_TABLE -> "カードテーブル コマンド一覧:";
            case POKER_TABLE -> "テキサスホールデム コマンド一覧:";
            case ROULETTE_TABLE -> "ヨーロピアンルーレット コマンド一覧:";
            case BLACKJACK_TABLE -> "ブラックジャック コマンド一覧:";
            case LIFE_GAME_TABLE -> "3D フグ人生ゲーム コマンド一覧:";
            case null -> "Fugu Lounge コマンド一覧:";
        };
        LoungeTexts.sendInfo(sender, header);
        sender.sendMessage(LoungeTexts.lore("  /lounge — 近くの家具メニューを開く | /lounge classic — 旧UI切替", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge buy <billiards|darts|card|poker|roulette|blackjack|lifegame> — 見積発行 (Step 1) / /lounge buy confirm <quoteId> — 購入確定 (Step 2) ("
                + LoungeTexts.formatCoins(config.billiardsPriceMinor()) + " / "
                + LoungeTexts.formatCoins(config.dartsPriceMinor()) + " / "
                + LoungeTexts.formatCoins(config.cardTablePriceMinor()) + " / "
                + LoungeTexts.formatCoins(config.pokerTablePriceMinor()) + " / "
                + LoungeTexts.formatCoins(config.rouletteTablePriceMinor()) + " / "
                + LoungeTexts.formatCoins(config.blackjackTablePriceMinor()) + ")", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge play <8ball|9ball|practice|501|301|countup|cricket|uno|daifugo|oldmaid|sevens|speed|poker> [solo|2p..6p|bots] [賭け金]", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge lifegame <open|join|leave|ready|start|spin|course|rate|addbot|removebot|branch|option|predict|fastbot|forfeit|status>", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge roulette <join|leave|mode <real|practice>|bet <spot> <amt>|remove|undo|clear|rebet|double|spin|reset|status>", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge bj <bet|deal|hit|stand|double|split|surrender|insurance|mode|chip|refill|leave>", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge card <play|draw|pass|uno|catch|color|swap|pick|shuffle|speed|flip> | /lounge poker <fold|check|call|raise|allin|next|cashout>", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge join | start | leave | forfeit | rerack", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge theme <green|navy|wine> | /lounge lamp | /lounge remove [id]", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge stats [player] | /lounge ranking [billiards|darts|card|poker|roulette|blackjack|lifegame|cointoss|chinchiro] | /lounge pack", NamedTextColor.GRAY));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of(
                    "menu", "classic", "buy", "list", "remove", "theme", "lamp", "play",
                    "join", "accept", "start", "leave", "forfeit", "rerack",
                    "shoot", "placecue", "throw", "card", "poker", "roulette", "blackjack", "bj", "lifegame", "life", "cointoss", "ct", "chinchiro", "chin",
                    "stats", "ranking", "pack", "help"));
            if (sender.hasPermission("fugu.lounge.admin")) {
                subs.add("admin");
            }
            return prefixFilter(subs, args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            return switch (sub) {
                case "buy" -> prefixFilter(List.of("confirm", "billiards", "darts", "card", "poker", "roulette", "blackjack", "lifegame"), args[1]);
                case "ranking", "top" -> prefixFilter(List.of("billiards", "darts", "card", "poker", "roulette", "blackjack", "lifegame", "cointoss", "chinchiro"), args[1]);
                case "lifegame", "life", "fugulife" -> prefixFilter(
                        List.of("open", "join", "leave", "ready", "start", "spin", "forfeit", "fastbot", "status",
                                "course", "rate", "addbot", "removebot", "branch", "option", "predict"),
                        args[1]);
                case "theme" -> prefixFilter(List.of("green", "navy", "wine"), args[1]);
                case "play" -> prefixFilter(
                        List.of("8ball", "9ball", "practice", "501", "301", "countup", "cricket",
                                "uno", "daifugo", "oldmaid", "sevens", "speed", "poker"), args[1]);
                case "card" -> prefixFilter(
                        List.of("play", "draw", "pass", "uno", "catch", "color", "swap", "pick", "shuffle", "speed", "flip"),
                        args[1]);
                case "poker" -> prefixFilter(
                        List.of("fold", "check", "call", "raise", "allin", "next", "cashout", "leave"), args[1]);
                case "roulette", "rl" -> prefixFilter(
                        List.of("join", "leave", "mode", "bet", "remove", "undo", "clear", "rebet", "double", "spin", "reset", "status"),
                        args[1]);
                case "blackjack", "bj" -> prefixFilter(
                        List.of("bet", "deal", "hit", "stand", "double", "split", "surrender", "insurance", "mode", "chip", "refill", "leave"),
                        args[1]);
                case "cointoss", "ct", "toss" -> coinTossCommand != null
                        ? coinTossCommand.complete(sender, java.util.Arrays.copyOfRange(args, 1, args.length))
                        : List.of();
                case "chinchiro", "chin", "ccr" -> chinchiroCommand != null
                        ? chinchiroCommand.complete(sender, java.util.Arrays.copyOfRange(args, 1, args.length))
                        : List.of();
                case "remove" -> {
                    List<String> opts = new ArrayList<>();
                    opts.add("near");
                    if (sender instanceof Player p) {
                        for (InstallationRecord rec : installationManager.listByOwner(p.getUniqueId())) {
                            opts.add(rec.id().substring(0, 8));
                        }
                    }
                    yield prefixFilter(opts, args[1]);
                }
                case "stats" -> prefixFilter(onlineNames(), args[1]);
                case "admin" -> sender.hasPermission("fugu.lounge.admin")
                        ? prefixFilter(List.of("give", "remove", "list", "reload", "legacy-migrate-entitlement"), args[1])
                        : List.of();
                default -> List.of();
            };
        }
        if (args.length == 3 && "buy".equals(sub) && "confirm".equalsIgnoreCase(args[1])) {
            return prefixFilter(List.of("<quoteId>"), args[2]);
        }
        if (args.length == 3 && "play".equals(sub)) {
            return prefixFilter(List.of("solo", "versus", "2p", "3p", "4p", "5p", "6p", "bots"), args[2]);
        }
        if (args.length == 4 && "play".equals(sub)) {
            return prefixFilter(List.of("0", "100", "500", "1000", "5000"), args[3]);
        }
        if (args.length == 5 && "play".equals(sub)) {
            return prefixFilter(List.of("doubleout", "straight"), args[4]);
        }
        if (args.length == 3 && "card".equals(sub) && "color".equalsIgnoreCase(args[1])) {
            return prefixFilter(List.of("R", "B", "G", "Y"), args[2]);
        }
        if ("admin".equals(sub) && sender.hasPermission("fugu.lounge.admin")) {
            String adminSub = args[1].toLowerCase(Locale.ROOT);
            if (args.length == 3 && "give".equals(adminSub)) {
                List<String> opts = new ArrayList<>(onlineNames());
                opts.addAll(List.of("lifegame", "billiards", "darts", "card", "poker", "roulette", "blackjack"));
                return prefixFilter(opts, args[2]);
            }
            if (args.length == 3 && "list".equals(adminSub)) {
                return prefixFilter(onlineNames(), args[2]);
            }
            if (args.length == 3 && "remove".equals(adminSub)) {
                List<String> ids = new ArrayList<>();
                for (InstallationRecord rec : installationManager.listAll()) {
                    ids.add(rec.id().substring(0, 8));
                }
                return prefixFilter(ids, args[2]);
            }
            if (args.length == 4 && "give".equals(adminSub)) {
                if (LoungeType.parse(args[2]) != null) {
                    return prefixFilter(onlineNames(), args[3]);
                }
                return prefixFilter(List.of("billiards", "darts", "card", "poker", "roulette", "blackjack", "lifegame"), args[3]);
            }
            if ("legacy-migrate-entitlement".equals(adminSub)) {
                if (args.length == 3) {
                    List<String> quarantinedIds = new ArrayList<>();
                    try {
                        for (var row : db.listLegacyQuarantine()) {
                            quarantinedIds.add(row.opId().toString());
                        }
                    } catch (java.io.IOException ignored) {
                        // Tab completion is best-effort; the command itself validates strictly.
                    }
                    return prefixFilter(quarantinedIds, args[2]);
                }
                if (args.length == 4) {
                    return prefixFilter(List.of("--confirm-undelivered", "--evidence-id"), args[3]);
                }
                if (args.length == 5) {
                    if ("--evidence-id".equals(args[3])) {
                        return prefixFilter(List.of("<evidenceId>"), args[4]);
                    }
                    return prefixFilter(List.of("--evidence-id"), args[4]);
                }
                if (args.length == 6 && "--evidence-id".equals(args[4])) {
                    return prefixFilter(List.of("<evidenceId>"), args[5]);
                }
            }
        }
        if ("lifegame".equals(sub) || "life".equals(sub) || "fugulife".equals(sub)) {
            String lgSub = args[1].toLowerCase(Locale.ROOT);
            if (args.length == 3) {
                return switch (lgSub) {
                    case "course" -> prefixFilter(List.of("short", "long"), args[2]);
                    case "rate" -> prefixFilter(List.of("free", "light", "standard", "high", "whale", "0", "1", "2", "3", "4"), args[2]);
                    case "addbot" -> prefixFilter(List.of("steady", "gambler", "raid"), args[2]);
                    case "removebot" -> prefixFilter(List.of("0", "1", "2", "3", "4", "5"), args[2]);
                    case "predict" -> prefixFilter(List.of("high", "low"), args[2]);
                    default -> List.of();
                };
            }
        }
        if ("blackjack".equals(sub) || "bj".equals(sub)) {
            String bjSub = args[1].toLowerCase(Locale.ROOT);
            if (args.length == 3 && "mode".equals(bjSub)) {
                return prefixFilter(List.of("real", "practice"), args[2]);
            }
            if (args.length == 3 && ("bet".equals(bjSub) || "chip".equals(bjSub))) {
                return prefixFilter(List.of("100", "500", "1000", "5000", "10000"), args[2]);
            }
            if (args.length == 3 && "insurance".equals(bjSub)) {
                return prefixFilter(List.of("yes", "no"), args[2]);
            }
        }
        if ("roulette".equals(sub) || "rl".equals(sub)) {
            String rlSub = args[1].toLowerCase(Locale.ROOT);
            if (args.length == 3 && ("mode".equals(rlSub) || "join".equals(rlSub))) {
                return prefixFilter(List.of("real", "practice"), args[2]);
            }
            if (args.length == 3 && ("bet".equals(rlSub) || "remove".equals(rlSub))) {
                return prefixFilter(
                        List.of("red", "black", "even", "odd", "low", "high", "doz1", "doz2", "doz3",
                                "col1", "col2", "col3", "0", "17", "14/17", "1/2/4/5", "0/1/2/3"),
                        args[2]);
            }
            if (args.length == 4 && ("bet".equals(rlSub) || "remove".equals(rlSub))) {
                return prefixFilter(List.of("100", "500", "1000", "5000", "10000"), args[3]);
            }
        }
        return List.of();
    }

    private static List<String> onlineNames() {
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            names.add(p.getName());
        }
        return names;
    }

    private static List<String> prefixFilter(List<String> candidates, String input) {
        String lower = input == null ? "" : input.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String c : candidates) {
            if (c.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(c);
            }
        }
        return out;
    }
}
