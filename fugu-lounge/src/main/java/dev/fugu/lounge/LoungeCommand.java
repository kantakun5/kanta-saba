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
import dev.fugu.lounge.db.LoungeDatabase;
import dev.fugu.lounge.db.LoungeDatabase.InstallationRecord;
import dev.fugu.lounge.db.LoungeDatabase.StatsRecord;
import dev.fugu.lounge.pack.LoungeResourcePackService;
import java.io.IOException;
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

    public enum PlayTargetType { BILLIARDS, DARTS }

    public enum MatchFormat { SOLO, VERSUS, FOUR_PLAYER }

    public record ParsedPlayArgs(
            PlayTargetType targetType,
            BilliardRules.Mode billiardMode,
            DartRules.Mode dartMode,
            MatchFormat format,
            long stakeCoins,
            boolean doubleOut) {}

    private final FuguLoungePlugin plugin;
    private volatile LoungeConfig config;
    private final LoungeDatabase db;
    private final LoungeInstallationManager installationManager;
    private final BilliardManager billiardManager;
    private final DartManager dartManager;
    private final LoungeMenuGui menuGui;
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
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.config = Objects.requireNonNull(config, "config");
        this.db = Objects.requireNonNull(db, "db");
        this.installationManager = Objects.requireNonNull(installationManager, "installationManager");
        this.billiardManager = Objects.requireNonNull(billiardManager, "billiardManager");
        this.dartManager = Objects.requireNonNull(dartManager, "dartManager");
        this.menuGui = Objects.requireNonNull(menuGui, "menuGui");
        this.resourcePackService = Objects.requireNonNull(resourcePackService, "resourcePackService");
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
        if (bMode == null && dMode == null) {
            return Optional.empty();
        }

        MatchFormat format = MatchFormat.SOLO;
        long stakeCoins = 0L;
        boolean doubleOut = true;

        for (int i = 2; i < args.length; i++) {
            String tok = args[i] == null ? "" : args[i].trim().toLowerCase(Locale.ROOT);
            if (tok.isEmpty()) {
                continue;
            }
            switch (tok) {
                case "solo", "1p" -> format = MatchFormat.SOLO;
                case "versus", "vs", "2p" -> format = MatchFormat.VERSUS;
                case "4p" -> format = MatchFormat.FOUR_PLAYER;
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
            if (format == MatchFormat.FOUR_PLAYER) {
                return Optional.empty();
            }
            if (bMode == BilliardRules.Mode.PRACTICE && format != MatchFormat.SOLO) {
                return Optional.empty();
            }
            if (format == MatchFormat.SOLO && stakeCoins > 0L) {
                return Optional.empty();
            }
            return Optional.of(new ParsedPlayArgs(
                    PlayTargetType.BILLIARDS, bMode, null, format, stakeCoins, false));
        }
        if ((format == MatchFormat.SOLO || format == MatchFormat.FOUR_PLAYER) && stakeCoins > 0L) {
            return Optional.empty();
        }
        return Optional.of(new ParsedPlayArgs(
                PlayTargetType.DARTS, null, dMode, format, stakeCoins, doubleOut));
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
                menuGui.openForInstallation(player, nearest.get());
            } else {
                sendHelp(player, aliasType);
            }
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "help", "?" -> sendHelp(sender, aliasTypeFilter(label));
            case "menu" -> handleMenu(sender, aliasTypeFilter(label));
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
            case "stats" -> handleStats(sender, args);
            case "ranking", "top" -> handleRanking(sender, args);
            case "pack" -> handlePack(sender);
            case "admin" -> handleAdmin(sender, args);
            default -> sendHelp(sender, aliasTypeFilter(label));
        }
        return true;
    }

    private static LoungeType aliasTypeFilter(String label) {
        if (label == null) {
            return null;
        }
        return switch (label.toLowerCase(Locale.ROOT)) {
            case "billiards", "pool" -> LoungeType.BILLIARDS;
            case "darts" -> LoungeType.DARTS;
            default -> null;
        };
    }

    private void handleMenu(CommandSender sender, LoungeType typeFilter) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<InstallationRecord> nearest = installationManager.findNearest(
                player.getLocation(), typeFilter, NEAR_RADIUS_METERS);
        if (nearest.isEmpty()) {
            LoungeTexts.sendWarn(player, "近くにビリヤード台またはダーツボードがありません (8m 以内で実行してください)。");
            return;
        }
        menuGui.openForInstallation(player, nearest.get());
    }

    private void handleBuy(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (args.length < 2) {
            LoungeTexts.sendWarn(player, "使い方: /lounge buy <billiards|darts>");
            LoungeTexts.sendInfo(player, "価格: ビリヤード台 " + LoungeTexts.formatCoins(config.billiardsPriceMinor())
                    + " / ダーツボード " + LoungeTexts.formatCoins(config.dartsPriceMinor()));
            return;
        }
        LoungeType type = LoungeType.parse(args[1]);
        if (type == null) {
            LoungeTexts.sendError(player, "種類は billiards または darts を指定してください。");
            return;
        }
        installationManager.purchase(player, type);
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
            String extra = rec.type() == LoungeType.BILLIARDS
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
                : installationManager.findNearest(player.getLocation(), LoungeType.BILLIARDS, NEAR_RADIUS_METERS);
        if (target.isEmpty() || target.get().type() != LoungeType.BILLIARDS) {
            LoungeTexts.sendError(player, "近くにビリヤード台が見つかりません (8m 以内)。");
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
                : installationManager.findNearest(player.getLocation(), LoungeType.BILLIARDS, NEAR_RADIUS_METERS);
        if (target.isEmpty() || target.get().type() != LoungeType.BILLIARDS) {
            LoungeTexts.sendError(player, "近くにビリヤード台が見つかりません (8m 以内)。");
            return;
        }
        installationManager.toggleLamp(player, target.get().id());
    }

    private void handlePlay(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<ParsedPlayArgs> parsedOpt = parsePlayArgs(args);
        if (parsedOpt.isEmpty()) {
            LoungeTexts.sendWarn(player,
                    "使い方: /lounge play <8ball|9ball|practice|501|301|countup|cricket> [solo|versus|4p] [賭けコイン] [doubleout|straight]");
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

        LoungeType neededType = parsed.targetType() == PlayTargetType.BILLIARDS
                ? LoungeType.BILLIARDS
                : LoungeType.DARTS;
        Optional<InstallationRecord> recOpt = installationManager.findNearest(
                player.getLocation(), neededType, NEAR_RADIUS_METERS);
        if (recOpt.isEmpty()) {
            LoungeTexts.sendError(player, "近くに " + neededType.displayName() + " がありません (8m 以内)。");
            return;
        }
        InstallationRecord rec = recOpt.get();
        if (parsed.targetType() == PlayTargetType.BILLIARDS) {
            if (parsed.format() == MatchFormat.SOLO) {
                billiardManager.startSoloGame(rec, player, parsed.billiardMode());
            } else {
                billiardManager.openLobby(rec, player, parsed.billiardMode(), stakeMinor);
            }
        } else {
            if (parsed.format() == MatchFormat.SOLO) {
                dartManager.startSoloGame(rec, player, parsed.dartMode(), parsed.doubleOut());
            } else {
                int maxP = parsed.format() == MatchFormat.FOUR_PLAYER ? 4 : 2;
                dartManager.openOrJoinLobby(rec, player, parsed.dartMode(), parsed.doubleOut(), maxP, stakeMinor);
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
        LoungeTexts.sendWarn(player, "近くに参加可能な対戦ロビーが見つかりません (8m 以内)。");
    }

    private void handleStart(CommandSender sender) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<DartSession> active = dartManager.sessionForPlayer(player.getUniqueId());
        if (active.isPresent()) {
            dartManager.startLobbyNow(active.get().installId(), player);
            return;
        }
        Optional<InstallationRecord> near = installationManager.findNearest(
                player.getLocation(), LoungeType.DARTS, NEAR_RADIUS_METERS);
        if (near.isPresent()) {
            dartManager.startLobbyNow(near.get().id(), player);
            return;
        }
        LoungeTexts.sendWarn(player, "開始できるダーツロビーがありません。");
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
        LoungeTexts.sendWarn(player, "現在参加中のビリヤードまたはダーツの試合はありません。");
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
        if (args.length < 2) {
            LoungeTexts.sendWarn(player, "使い方: /lounge shoot <強さ 1..100> [向き角度]");
            return;
        }
        int power;
        Double yaw = null;
        try {
            power = Integer.parseInt(args[1]);
            if (args.length >= 3) {
                yaw = Double.parseDouble(args[2]);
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

    private void handleStats(CommandSender sender, String[] args) {
        UUID targetId;
        String labelName;
        if (args.length >= 2) {
            Player online = Bukkit.getPlayerExact(args[1]);
            if (online != null) {
                targetId = online.getUniqueId();
                labelName = online.getName();
            } else {
                OfflinePlayer off = Bukkit.getOfflinePlayer(args[1]);
                if (!off.hasPlayedBefore() && !off.isOnline()) {
                    LoungeTexts.sendError(sender, "プレイヤー " + args[1] + " が見つかりません。");
                    return;
                }
                targetId = off.getUniqueId();
                labelName = off.getName() != null ? off.getName() : args[1];
            }
        } else if (sender instanceof Player player) {
            targetId = player.getUniqueId();
            labelName = player.getName();
        } else {
            LoungeTexts.sendWarn(sender, "コンソールからは /lounge stats <player> を指定してください。");
            return;
        }

        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            Optional<StatsRecord> recOpt;
            try {
                recOpt = db.getStats(targetId);
            } catch (IOException ex) {
                Bukkit.getScheduler().runTask(plugin,
                        () -> LoungeTexts.sendError(sender, "戦績の読み込みに失敗しました。"));
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (recOpt.isEmpty()) {
                    LoungeTexts.sendInfo(sender, labelName + " の戦績はまだありません。");
                    return;
                }
                StatsRecord s = recOpt.get();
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
                        "  賭け収支: " + (s.wagerNetMinor() >= 0 ? "+" : "") + LoungeTexts.formatCoins(s.wagerNetMinor()),
                        s.wagerNetMinor() >= 0 ? NamedTextColor.GOLD : NamedTextColor.RED));
            });
        });
    }

    private void handleRanking(CommandSender sender, String[] args) {
        LoungeType filter = args.length >= 2 ? LoungeType.parse(args[1]) : null;
        if (args.length >= 2 && filter == null) {
            LoungeTexts.sendError(sender, "使い方: /lounge ranking [billiards|darts]");
            return;
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<StatsRecord> topB = List.of();
            List<StatsRecord> topD = List.of();
            List<StatsRecord> topCu = List.of();
            try {
                if (filter == null || filter == LoungeType.BILLIARDS) {
                    topB = db.topByBilliardsWins(5);
                }
                if (filter == null || filter == LoungeType.DARTS) {
                    topD = db.topByDartsWins(5);
                    topCu = db.topByDartsBestCountUp(5);
                }
            } catch (IOException ex) {
                Bukkit.getScheduler().runTask(plugin,
                        () -> LoungeTexts.sendError(sender, "ランキングの読み込みに失敗しました。"));
                return;
            }
            final List<StatsRecord> fTopB = topB;
            final List<StatsRecord> fTopD = topD;
            final List<StatsRecord> fTopCu = topCu;
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (filter == null || filter == LoungeType.BILLIARDS) {
                    LoungeTexts.sendInfo(sender, "ビリヤード勝利数 TOP 5:");
                    printRankList(sender, fTopB, 0);
                }
                if (filter == null || filter == LoungeType.DARTS) {
                    LoungeTexts.sendInfo(sender, "ダーツ勝利数 TOP 5:");
                    printRankList(sender, fTopD, 1);
                    LoungeTexts.sendInfo(sender, "ダーツ カウントアップ最高点 TOP 5:");
                    printRankList(sender, fTopCu, 2);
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
                default -> r.dartsBestCountup() + " 点";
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
            LoungeTexts.sendWarn(sender, "使い方: /lounge admin <give|remove|list|reload>");
            return;
        }
        String adminSub = args[1].toLowerCase(Locale.ROOT);
        switch (adminSub) {
            case "give" -> {
                if (args.length < 4) {
                    LoungeTexts.sendWarn(sender, "使い方: /lounge admin give <player> <billiards|darts>");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null || !target.isOnline()) {
                    LoungeTexts.sendError(sender, "オンラインのプレイヤー " + args[2] + " が見つかりません。");
                    return;
                }
                LoungeType type = LoungeType.parse(args[3]);
                if (type == null) {
                    LoungeTexts.sendError(sender, "種類は billiards または darts を指定してください。");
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
                Collection<InstallationRecord> rows = installationManager.listAll();
                UUID ownerFilter = null;
                if (args.length >= 3) {
                    Player online = Bukkit.getPlayerExact(args[2]);
                    ownerFilter = online != null ? online.getUniqueId() : Bukkit.getOfflinePlayer(args[2]).getUniqueId();
                }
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
            case "reload" -> {
                LoungeConfig reloaded = plugin.reloadLoungeConfig();
                LoungeTexts.sendSuccess(sender, "config.yml を再読み込みしました (ビリヤード "
                        + LoungeTexts.formatCoins(reloaded.billiardsPriceMinor()) + " / ダーツ "
                        + LoungeTexts.formatCoins(reloaded.dartsPriceMinor()) + ")。");
            }
            default -> LoungeTexts.sendWarn(sender, "使い方: /lounge admin <give|remove|list|reload>");
        }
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
            case null -> "Fugu Lounge コマンド一覧:";
        };
        LoungeTexts.sendInfo(sender, header);
        sender.sendMessage(LoungeTexts.lore("  /lounge — 近くの台/ボードのメニューを開く", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge buy <billiards|darts> — 家具購入 ("
                + LoungeTexts.formatCoins(config.billiardsPriceMinor()) + " / "
                + LoungeTexts.formatCoins(config.dartsPriceMinor()) + ")", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge play <8ball|9ball|practice|501|301|countup|cricket> [solo|versus|4p] [賭け金]", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge join | start | leave | forfeit | rerack", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge theme <green|navy|wine> | /lounge lamp | /lounge remove [id]", NamedTextColor.GRAY));
        sender.sendMessage(LoungeTexts.lore("  /lounge stats [player] | /lounge ranking [billiards|darts] | /lounge pack", NamedTextColor.GRAY));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of(
                    "menu", "buy", "list", "remove", "theme", "lamp", "play",
                    "join", "accept", "start", "leave", "forfeit", "rerack",
                    "shoot", "placecue", "throw", "stats", "ranking", "pack", "help"));
            if (sender.hasPermission("fugu.lounge.admin")) {
                subs.add("admin");
            }
            return prefixFilter(subs, args[0]);
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 2) {
            return switch (sub) {
                case "buy", "ranking", "top" -> prefixFilter(List.of("billiards", "darts"), args[1]);
                case "theme" -> prefixFilter(List.of("green", "navy", "wine"), args[1]);
                case "play" -> prefixFilter(
                        List.of("8ball", "9ball", "practice", "501", "301", "countup", "cricket"), args[1]);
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
                        ? prefixFilter(List.of("give", "remove", "list", "reload"), args[1])
                        : List.of();
                default -> List.of();
            };
        }
        if (args.length == 3 && "play".equals(sub)) {
            return prefixFilter(List.of("solo", "versus", "4p"), args[2]);
        }
        if (args.length == 4 && "play".equals(sub)) {
            return prefixFilter(List.of("0", "100", "500", "1000", "5000"), args[3]);
        }
        if (args.length == 5 && "play".equals(sub)) {
            return prefixFilter(List.of("doubleout", "straight"), args[4]);
        }
        if ("admin".equals(sub) && sender.hasPermission("fugu.lounge.admin")) {
            String adminSub = args[1].toLowerCase(Locale.ROOT);
            if (args.length == 3 && ("give".equals(adminSub) || "list".equals(adminSub))) {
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
                return prefixFilter(List.of("billiards", "darts"), args[3]);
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
