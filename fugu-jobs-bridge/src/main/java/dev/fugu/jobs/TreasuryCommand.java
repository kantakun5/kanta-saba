package dev.fugu.jobs;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;

/** {@code /treasury}: player treasury visibility + OP zero-inflation redemption actions (1-C). */
public final class TreasuryCommand implements TabCompleter {
    private final JavaPlugin plugin;
    private final TreasuryService service;
    private final TreasuryCompanionBridge companionBridge;

    public TreasuryCommand(JavaPlugin plugin, TreasuryService service) {
        this(plugin, service, null);
    }

    TreasuryCommand(
            JavaPlugin plugin, TreasuryService service, TreasuryCompanionBridge companionBridge) {
        this.plugin = plugin;
        this.service = service;
        this.companionBridge = companionBridge;
    }

    public boolean handle(CommandSender sender, String[] args) {
        if (service == null) {
            sender.sendMessage("国庫サービスが準備できていません");
            return true;
        }
        if ((args == null || args.length == 0)
                && sender instanceof Player player
                && companionBridge != null
                && companionBridge.isCompanionCapable(player)) {
            companionBridge.open(player, TreasuryWireCodec.TAB_OVERVIEW);
            return true;
        }
        String sub = (args == null || args.length == 0) ? "status" : args[0].toLowerCase(Locale.ROOT);
        return switch (sub) {
            case "ui", "gui" -> openCompanionTab(sender, TreasuryWireCodec.TAB_OVERVIEW);
            case "classic", "chat" -> toggleClassic(sender);
            case "admin", "管理" -> openCompanionTab(sender, TreasuryWireCodec.TAB_ADMIN);
            case "status", "info", "確認" -> {
                if (sender instanceof Player player
                        && companionBridge != null
                        && companionBridge.isCompanionCapable(player)
                        && (args == null || args.length <= 1 || !"chat".equalsIgnoreCase(args[1]))) {
                    companionBridge.open(player, TreasuryWireCodec.TAB_OVERVIEW);
                    yield true;
                }
                yield showStatus(sender);
            }
            case "history", "履歴" -> {
                if (sender instanceof Player player
                        && companionBridge != null
                        && companionBridge.isCompanionCapable(player)) {
                    companionBridge.open(player, TreasuryWireCodec.TAB_HISTORY);
                    yield true;
                }
                yield showHistory(sender);
            }
            case "dividend", "配当" -> handleDividend(sender, args);
            case "boost", "ブースト" -> handleBoost(sender, args);
            case "grant", "event", "支給" -> handleGrant(sender, args);
            case "burn", "焼却" -> handleBurn(sender, args);
            case "auto", "自動" -> handleAuto(sender, args);
            default -> {
                sender.sendMessage("使い方: /treasury [status|history|classic|dividend|boost|grant|burn|auto]");
                yield true;
            }
        };
    }

    private boolean openCompanionTab(CommandSender sender, String tab) {
        if (sender instanceof Player player && companionBridge != null && companionBridge.isCompanionCapable(player)) {
            companionBridge.open(player, tab);
            return true;
        }
        return showStatus(sender);
    }

    private boolean toggleClassic(CommandSender sender) {
        if (sender instanceof Player player && companionBridge != null) {
            boolean classicNow = companionBridge.toggleClassic(player);
            player.sendMessage(
                    classicNow
                            ? "国庫・税をチャット表示モードに切り替えました（もう一度 /treasury classic で専用UIに戻せます）"
                            : "国庫・税を Companion 専用UIモードに戻しました");
            if (!classicNow && companionBridge.isCompanionCapable(player)) {
                companionBridge.open(player, TreasuryWireCodec.TAB_OVERVIEW);
                return true;
            }
        }
        return showStatus(sender);
    }

    private boolean showStatus(CommandSender sender) {
        boolean isAdmin = sender.hasPermission("fugu.treasury.admin");
        service.readBalanceAsync()
                .thenAccept(
                        balOpt ->
                                runAsync(
                                        () -> {
                                            List<String> lines = service.buildStatusLines(balOpt, isAdmin);
                                            runSync(
                                                    () -> {
                                                        for (String line : lines) {
                                                            sender.sendMessage(line);
                                                        }
                                                    });
                                        }));
        return true;
    }

    private boolean showHistory(CommandSender sender) {
        for (String line : service.buildHistoryLines(10)) {
            sender.sendMessage(line);
        }
        return true;
    }

    private boolean requireAdmin(CommandSender sender) {
        if (!sender.hasPermission("fugu.treasury.admin")) {
            sender.sendMessage("この操作には管理者権限（fugu.treasury.admin）が必要です");
            return false;
        }
        return true;
    }

    private boolean handleDividend(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        long amountMinor;
        if (args.length < 2) {
            amountMinor = service.settings().defaultDividendMinor();
        } else {
            try {
                amountMinor = JobsBracketTax.parseMajorToMinor(args[1], service.scale());
            } catch (RuntimeException ex) {
                sender.sendMessage("金額が不正です。例: /treasury dividend 10000");
                return true;
            }
        }
        service.executeDividend(sender.getName(), amountMinor)
                .thenAccept(
                        res ->
                                runSync(
                                        () -> {
                                            if (!res.ok()) {
                                                sender.sendMessage("§c" + res.message());
                                            } else if (!(sender instanceof Player)) {
                                                sender.sendMessage(res.message());
                                            }
                                        }));
        return true;
    }

    private boolean handleBoost(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length >= 2 && ("stop".equalsIgnoreCase(args[1]) || "off".equalsIgnoreCase(args[1]))) {
            String actor = sender.getName();
            runAsync(
                    () -> {
                        TreasuryService.ActionOutcome res = service.stopBoost(actor);
                        runSync(
                                () -> {
                                    if (!res.ok() || !(sender instanceof Player)) {
                                        sender.sendMessage((res.ok() ? "" : "§c") + res.message());
                                    }
                                });
                    });
            return true;
        }
        TreasurySettings cfg = service.settings();
        long budgetMinor = cfg.defaultBoostBudgetMinor();
        int bonusBps = cfg.defaultBoostBonusBps();
        int durationMinutes = cfg.defaultBoostDurationMinutes();
        try {
            if (args.length >= 2) {
                budgetMinor = JobsBracketTax.parseMajorToMinor(args[1], service.scale());
            }
            if (args.length >= 3) {
                int pct = Integer.parseInt(args[2].trim().replace("%", ""));
                bonusBps = Math.multiplyExact(pct, 100);
            }
            if (args.length >= 4) {
                durationMinutes = Integer.parseInt(args[3].trim());
            }
        } catch (RuntimeException ex) {
            sender.sendMessage("使い方: /treasury boost [予算=20000] [倍率%=25] [時間分=60] または /treasury boost stop");
            return true;
        }
        service.activateBoost(sender.getName(), budgetMinor, bonusBps, durationMinutes)
                .thenAccept(
                        res ->
                                runSync(
                                        () -> {
                                            if (!res.ok()) {
                                                sender.sendMessage("§c" + res.message());
                                            } else if (!(sender instanceof Player)) {
                                                sender.sendMessage(res.message());
                                            }
                                        }));
        return true;
    }

    private boolean handleGrant(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("使い方: /treasury grant <オンラインプレイヤー> <金額> [理由]");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            sender.sendMessage("プレイヤーがオンラインではありません: " + args[1]);
            return true;
        }
        long amountMinor;
        try {
            amountMinor = JobsBracketTax.parseMajorToMinor(args[2], service.scale());
        } catch (RuntimeException ex) {
            sender.sendMessage("金額が不正です。例: /treasury grant " + target.getName() + " 5000 イベント賞金");
            return true;
        }
        String note = joinArgs(args, 3);
        service.executeGrant(sender.getName(), target.getUniqueId(), target.getName(), amountMinor, note)
                .thenAccept(
                        res ->
                                runSync(
                                        () -> {
                                            if (!res.ok()) {
                                                sender.sendMessage("§c" + res.message());
                                            } else if (!(sender instanceof Player)) {
                                                sender.sendMessage(res.message());
                                            }
                                        }));
        return true;
    }

    private boolean handleBurn(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("使い方: /treasury burn <金額> [理由]");
            return true;
        }
        long amountMinor;
        try {
            amountMinor = JobsBracketTax.parseMajorToMinor(args[1], service.scale());
        } catch (RuntimeException ex) {
            sender.sendMessage("金額が不正です。例: /treasury burn 10000 インフレ調整");
            return true;
        }
        String note = joinArgs(args, 2);
        service.executeBurn(sender.getName(), amountMinor, note)
                .thenAccept(
                        res ->
                                runSync(
                                        () ->
                                                sender.sendMessage((res.ok() ? "" : "§c") + res.message())));
        return true;
    }

    private boolean handleAuto(CommandSender sender, String[] args) {
        if (!requireAdmin(sender)) {
            return true;
        }
        if (args.length < 2) {
            TreasuryStateStore.AutoTriggerState st = service.stateStore().autoState();
            sender.sendMessage(
                    "自動還元設定: "
                            + (st.enabled() ? "ON" : "OFF")
                            + " / 方式="
                            + st.mode().label()
                            + " / 閾値="
                            + JobsTaxMessages.coins(st.thresholdMinor(), service.scale())
                            + " ふぐコイン");
            sender.sendMessage("変更: /treasury auto <on|off> [boost|dividend] [閾値]");
            return true;
        }
        String toggle = args[1].trim().toLowerCase(Locale.ROOT);
        boolean enable;
        if ("on".equals(toggle) || "true".equals(toggle)) {
            enable = true;
        } else if ("off".equals(toggle) || "false".equals(toggle)) {
            enable = false;
        } else {
            sender.sendMessage("使い方: /treasury auto <on|off> [boost|dividend] [閾値]");
            return true;
        }
        TreasurySettings.AutoMode mode = null;
        if (args.length >= 3) {
            mode = TreasurySettings.AutoMode.parse(args[2], null);
            if (mode == null) {
                sender.sendMessage("方式は boost または dividend を指定してください");
                return true;
            }
        }
        long threshold = -1L;
        if (args.length >= 4) {
            try {
                threshold = JobsBracketTax.parseMajorToMinor(args[3], service.scale());
            } catch (RuntimeException ex) {
                sender.sendMessage("閾値が不正です。例: /treasury auto on boost 100000");
                return true;
            }
        }
        final TreasurySettings.AutoMode finalMode = mode;
        final long finalThreshold = threshold;
        runAsync(
                () -> {
                    TreasuryStateStore.AutoTriggerState updated =
                            service.stateStore().updateAutoState(enable, finalMode, finalThreshold);
                    runSync(
                            () ->
                                    sender.sendMessage(
                                            "§a自動還元を更新しました: "
                                                    + (updated.enabled() ? "ON" : "OFF")
                                                    + " / 方式="
                                                    + updated.mode().label()
                                                    + " / 閾値="
                                                    + JobsTaxMessages.coins(updated.thresholdMinor(), service.scale())
                                                    + " ふぐコイン"));
                });
        return true;
    }

    private void runAsync(Runnable task) {
        if (plugin == null || !plugin.isEnabled()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        }
    }

    private void runSync(Runnable task) {
        if (plugin == null || !plugin.isEnabled() || Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private static String joinArgs(String[] args, int from) {
        if (args == null || from >= args.length) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < args.length; i++) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(args[i]);
        }
        return sb.toString().trim();
    }

    @Override
    public List<String> onTabComplete(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String alias,
            @NotNull String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("status", "history", "classic"));
            if (sender.hasPermission("fugu.treasury.admin")) {
                subs.addAll(List.of("admin", "dividend", "boost", "grant", "burn", "auto"));
            }
            String pref = args[0].toLowerCase(Locale.ROOT);
            return subs.stream().filter(s -> s.startsWith(pref)).toList();
        }
        if (args.length == 2 && sender.hasPermission("fugu.treasury.admin")) {
            return switch (args[0].toLowerCase(Locale.ROOT)) {
                case "boost" -> List.of("20000", "50000", "stop");
                case "dividend" -> List.of("10000", "25000", "50000");
                case "auto" -> List.of("on", "off");
                case "grant" ->
                        Bukkit.getOnlinePlayers().stream()
                                .map(Player::getName)
                                .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                                .toList();
                default -> List.of();
            };
        }
        if (args.length == 3 && "auto".equalsIgnoreCase(args[0]) && sender.hasPermission("fugu.treasury.admin")) {
            return List.of("boost", "dividend");
        }
        return List.of();
    }
}
