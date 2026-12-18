package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabDataSource;
import dev.fugu.api.tab.TabDirectoryEntry;
import dev.fugu.api.tab.TabDirectoryResolution;
import dev.fugu.api.tab.TabDirectoryStatus;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabWireFormat;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * {@code /fugu tab ...}: privacy opt-out, public hover details, the B-135 trade bridge and admin
 * diagnostics.
 *
 * <p>Public reads (detail / offline lookup) need {@code fugu.tab.use}; diagnostics (sources, row,
 * search, rebuild, cash reload, full status) need {@code fugu.tab.admin}. Failures that a Companion
 * asked for with a nonce are answered as {@code FGT1|error|...} so the client can leave "照会中…";
 * plain chat is used only for console / non-Companion callers.
 *
 * <p>Player-facing words here are provisional (surface copy belongs to the design owner).
 */
public final class TabCommand {
    private static final long DETAIL_RATE_MS = 250L;

    private final TabCoreServices services;
    private final TabTradeGuard tradeGuard = new TabTradeGuard();
    private final Map<UUID, Long> lastDetailAt = new HashMap<>();

    public TabCommand(TabCoreServices services) {
        this.services = services;
    }

    /** Handles {@code /fugu tab ...}. {@code args[0]} is {@code tab}. */
    public boolean handle(CommandSender sender, String[] args) {
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "status";
        switch (sub) {
            case "status" -> status(sender);
            case "cash", "privacy" -> privacy(sender, args);
            case "sources" -> sources(sender);
            case "row" -> row(sender, args);
            case "detail" -> detail(sender, args);
            case "search" -> search(sender, args);
            case "trade" -> trade(sender, args);
            case "rebuild" -> rebuild(sender);
            default -> help(sender);
        }
        return true;
    }

    private void status(CommandSender sender) {
        if (!isAdmin(sender)) {
            // Public status: no provider/snapshot/vanish diagnostics.
            sender.sendMessage("TAB 稼働中");
            if (sender instanceof Player player) {
                boolean hidden = services.preferences().cashHidden(player.getUniqueId());
                sender.sendMessage(
                        "TAB 所持金表示: "
                                + (hidden ? "非公開" : "公開")
                                + (services.preferences().degraded()
                                        ? "（設定ファイル破損のため全体を非公開にしています）"
                                        : ""));
            } else {
                sender.sendMessage("診断は fugu.tab.admin が必要です");
            }
            return;
        }
        TabSnapshot snapshot = services.snapshots().snapshot();
        long age = services.snapshots().ageMillis(System.currentTimeMillis());
        sender.sendMessage(
                "TAB snapshot="
                        + (age < 0 ? "未生成" : age + "ms")
                        + " rows="
                        + snapshot.rows().size()
                        + " providers="
                        + services.providers().size()
                        + " ttl="
                        + services.snapshots().ttlMillis()
                        + "ms");
        sender.sendMessage(
                "TAB coords-visible-worlds="
                        + services.snapshots().visibleWorlds()
                        + " directory="
                        + services.directoryWriter().indexedCount()
                        + "人");
        sender.sendMessage("TAB " + services.cashCache().describe());
        if (sender instanceof Player player) {
            boolean hidden = services.preferences().cashHidden(player.getUniqueId());
            sender.sendMessage(
                    "TAB 所持金表示: "
                            + (hidden ? "非公開" : "公開")
                            + (services.preferences().degraded()
                                    ? "（設定ファイル破損のため全体を非公開にしています）"
                                    : ""));
        } else {
            sender.sendMessage(
                    "TAB cash privacy degraded=" + services.preferences().degraded());
        }
        VanishVisibilityService vanish = services.vanishVisibility();
        sender.sendMessage(
                "TAB vanish-hide="
                        + (vanish.enabled() ? (vanish.running() ? "on" : "starting") : "off")
                        + " pairs="
                        + vanish.hiddenPairs()
                        + " hide="
                        + vanish.hideCalls()
                        + " show="
                        + vanish.showCalls()
                        + " restored="
                        + vanish.restoreCalls());
    }

    private void privacy(CommandSender sender, String[] args) {
        if (args.length >= 3 && args[2].equalsIgnoreCase("reload")) {
            if (!isAdmin(sender)) {
                sender.sendMessage("permission fugu.tab.admin が必要");
                return;
            }
            services.preferences().reload();
            // A reload must not make the amount disappear: keep the last known values and ask for
            // a refresh of every online player instead of clearing the cache.
            for (java.util.UUID id : services.snapshots().snapshot().onlineIds()) {
                services.cashCache().request(id);
            }
            sender.sendMessage(
                    "TAB privacy 再読み込み degraded=" + services.preferences().degraded());
            return;
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("この操作はプレイヤーのみ");
            return;
        }
        if (!player.hasPermission("fugu.tab.privacy") && !isAdmin(player)) {
            sender.sendMessage("permission fugu.tab.privacy が必要");
            return;
        }
        if (args.length < 3) {
            sender.sendMessage("使い方: /fugu tab cash <on|off>");
            return;
        }
        Boolean visible = parseVisibility(args[2]);
        if (visible == null) {
            sender.sendMessage("使い方: /fugu tab cash <on|off>");
            return;
        }
        boolean saved = services.preferences().setCashVisible(player.getUniqueId(), visible);
        // Whether it turns public or private, forget the cached amount: a public read must not
        // reuse a value from before the switch, and a private player must not keep an amount in
        // the cache. On opt-in we also start the read now so the next detail has a number.
        services.cashCache().invalidate(player.getUniqueId());
        if (visible) {
            services.cashCache().request(player.getUniqueId());
        }
        if (!saved) {
            sender.sendMessage(
                    "TAB 所持金表示を"
                            + (visible ? "公開" : "非公開")
                            + "にしました（保存に失敗したため、再起動後は元に戻る可能性があります）");
            return;
        }
        sender.sendMessage(
                visible
                        ? "TAB 所持金表示を公開にしました"
                        : "TAB 所持金表示を非公開にしました（TAB・詳細に値は出ません）");
    }

    private static Boolean parseVisibility(String raw) {
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "on", "true", "public", "公開" -> Boolean.TRUE;
            case "off", "false", "hidden", "private", "非公開" -> Boolean.FALSE;
            default -> null;
        };
    }

    private void sources(CommandSender sender) {
        if (!isAdmin(sender)) {
            sender.sendMessage("permission fugu.tab.admin が必要");
            return;
        }
        sender.sendMessage("TAB providers=" + services.providers().size());
        for (TabDataSource source : services.providers().current()) {
            sender.sendMessage(" - " + source.providerId() + " " + source.supportedKinds());
        }
        sender.sendMessage(
                "TAB directory="
                        + services.directoryWriter().indexedCount()
                        + "人 directoryService="
                        + (services.directory() != null));
    }

    private void row(CommandSender sender, String[] args) {
        if (!isAdmin(sender)) {
            sender.sendMessage("permission fugu.tab.admin が必要");
            return;
        }
        UUID target = resolveTarget(sender, args, 2, null);
        if (target == null) {
            return;
        }
        UUID viewer = sender instanceof Player player ? player.getUniqueId() : target;
        String line = services.aggregation().rowLine(new TabQuery(viewer, target));
        sender.sendMessage(
                line.isEmpty()
                        ? "TAB row: (非表示: オフライン / vanish / spectator)"
                        : "TAB row: " + line);
    }

    /**
     * Public detail for the Companion. The old admin restriction is kept only for diagnostics; the
     * returned data is the same post-masking summary as the server TAB row.
     */
    private void detail(CommandSender sender, String[] args) {
        String nonce = args.length >= 4 ? args[3] : "dbg";
        if (!canUseTab(sender)) {
            replyError(
                    sender, nonce, "NO_PERMISSION", "TAB詳細の権限がありません（fugu.tab.use）");
            return;
        }
        if (sender instanceof Player player && !rateDetail(player.getUniqueId(), now())) {
            replyError(sender, nonce, "RATE_LIMITED", "少し待ってからもう一度お試しください");
            return;
        }
        UUID target = resolveTarget(sender, args, 2, nonce);
        if (target == null) {
            return;
        }
        UUID viewer = sender instanceof Player player ? player.getUniqueId() : target;
        Optional<String> line =
                services
                        .aggregation()
                        .detailLine(
                                nonce,
                                new TabQuery(viewer, target),
                                TabAggregationService.DETAIL_KINDS);
        if (line.isEmpty()) {
            replyError(sender, nonce, "NOT_FOUND", "対象の詳細を取得できませんでした");
            return;
        }
        sendLine(sender, line.orElseThrow());
    }

    /**
     * {@code /fugu tab trade <uuid> <nonce>}: re-check the target and dispatch the existing
     * {@code /trade <exactName>}. No second trade path, no money/goods action here.
     */
    private void trade(CommandSender sender, String[] args) {
        if (!(sender instanceof Player viewer)) {
            sender.sendMessage("このコマンドはゲーム内のプレイヤーだけが使えます。");
            return;
        }
        String nonce = args.length >= 4 ? args[3] : null;
        if (args.length < 4) {
            replyTrade(nonce, viewer, "BAD_REQUEST", "使い方: /fugu tab trade <uuid> <nonce>");
            return;
        }
        if (!canUseTab(viewer)) {
            replyTrade(nonce, viewer, "NO_PERMISSION", "TABの権限がありません（fugu.tab.use）");
            return;
        }
        UUID targetId = dev.fugu.api.tab.TabDirectory.parseUuid(args[2]).orElse(null);
        if (targetId == null) {
            replyTrade(nonce, viewer, "BAD_TARGET", "対象のUUIDが正しくありません");
            return;
        }
        Player target = Bukkit.getPlayer(targetId);
        boolean online = target != null && target.isOnline();
        boolean pluginEnabled = Bukkit.getPluginManager().isPluginEnabled("FuguTrade");
        boolean tradePermission =
                viewer.hasPermission("fugu.trade.use") || viewer.hasPermission("fugu.admin");
        if (!pluginEnabled) {
            replyTrade(nonce, viewer, "PLUGIN_UNAVAILABLE", "取引機能が利用できません");
            return;
        }
        dev.fugu.api.trade.TradeSessionView statusView =
                Bukkit.getServicesManager().load(dev.fugu.api.trade.TradeSessionView.class);
        if (statusView == null) {
            replyTrade(
                    nonce,
                    viewer,
                    "PLUGIN_UNAVAILABLE",
                    "取引状態を確認できません（FuguTrade の更新が必要です）");
            return;
        }
        // A concealed (vanish/spectator) target is indistinguishable from offline for viewers
        // without see-vanished privilege: same OFFLINE reply, and /trade is never dispatched.
        // Vanish is re-checked live on the target player (the snapshot can lag), and a missing
        // snapshot row for a Bukkit-online target fails closed for unprivileged viewers.
        TabSnapshot.Row targetRow = services.snapshots().snapshot().row(targetId).orElse(null);
        boolean concealedFromViewer =
                isConcealedFromViewer(
                        targetRow,
                        safeIsVanished(target),
                        viewer.getUniqueId(),
                        targetId,
                        viewer.hasPermission(VanishVisibilityService.SEE_VANISHED_PERMISSION));
        if (!online || concealedFromViewer) {
            replyTrade(nonce, viewer, "OFFLINE", "相手がオンラインではありません");
            return;
        }
        dev.fugu.api.trade.TradeSessionView.Status before =
                safeStatus(statusView, viewer.getUniqueId(), targetId);
        if (!startable(before)) {
            replyTrade(nonce, viewer, statusCode(before), statusMessage(before));
            return;
        }
        TabTradeGuard.Decision decision =
                tradeGuard.check(
                        viewer.getUniqueId(),
                        targetId,
                        online,
                        pluginEnabled,
                        tradePermission,
                        nonce,
                        now(),
                        concealedFromViewer);
        if (!decision.allowed()) {
            replyTrade(nonce, viewer, decision.code(), decision.message());
            return;
        }
        try {
            boolean dispatched =
                    Bukkit.dispatchCommand(viewer, "trade " + target.getName());
            if (!dispatched) {
                replyTrade(
                        nonce,
                        viewer,
                        "DISPATCH_FAILED",
                        "取引コマンドを開始できませんでした（FuguTrade の状態を確認してください）");
                return;
            }
            // The trade GUI opens synchronously. Report OK only if the session actually exists now.
            dev.fugu.api.trade.TradeSessionView.Status after =
                    safeStatus(statusView, viewer.getUniqueId(), targetId);
            if (after == dev.fugu.api.trade.TradeSessionView.Status.RESUME) {
                replyTrade(nonce, viewer, decision.code(), decision.message());
            } else {
                replyTrade(
                        nonce,
                        viewer,
                        after == dev.fugu.api.trade.TradeSessionView.Status.AVAILABLE
                                ? "NOT_STARTED"
                                : statusCode(after),
                        after == dev.fugu.api.trade.TradeSessionView.Status.AVAILABLE
                                ? "取引は開始されませんでした（相手または自分の状態を確認してください）"
                                : statusMessage(after));
            }
        } catch (RuntimeException | LinkageError ex) {
            viewer.getServer()
                    .getLogger()
                    .log(java.util.logging.Level.WARNING, "TAB trade dispatch failed", ex);
            replyTrade(nonce, viewer, "ERROR", "取引の開始に失敗しました");
        }
    }

    /**
     * Trade-bridge concealment rule. The target is hidden from this viewer when the viewer lacks
     * see-vanished privilege, is not the target themselves, and any of: the live vanish state
     * says vanished, the snapshot row is concealed, or there is no snapshot row at all (fail
     * closed for a Bukkit-online target whose row is missing). Package-private so the decision is
     * unit tested without a Bukkit server.
     */
    static boolean isConcealedFromViewer(
            TabSnapshot.Row targetRow,
            boolean liveVanished,
            UUID viewerId,
            UUID targetId,
            boolean viewerCanSeeVanished) {
        if (viewerCanSeeVanished || viewerId.equals(targetId)) {
            return false;
        }
        return liveVanished || targetRow == null || targetRow.concealed();
    }

    /** Live vanish read on the main thread; absent/failed reads fail closed (true). */
    private static boolean safeIsVanished(Player player) {
        try {
            return player == null || !player.isOnline() || TabVanishState.isVanished(player);
        } catch (RuntimeException | LinkageError ex) {
            return true;
        }
    }

    private static dev.fugu.api.trade.TradeSessionView.Status safeStatus(
            dev.fugu.api.trade.TradeSessionView view, UUID viewerId, UUID targetId) {
        try {
            dev.fugu.api.trade.TradeSessionView.Status status = view.status(viewerId, targetId);
            return status == null
                    ? dev.fugu.api.trade.TradeSessionView.Status.UNAVAILABLE
                    : status;
        } catch (RuntimeException | LinkageError ex) {
            return dev.fugu.api.trade.TradeSessionView.Status.UNAVAILABLE;
        }
    }

    private static boolean startable(dev.fugu.api.trade.TradeSessionView.Status status) {        return status == dev.fugu.api.trade.TradeSessionView.Status.AVAILABLE
                || status == dev.fugu.api.trade.TradeSessionView.Status.RESUME;
    }

    private static String statusCode(dev.fugu.api.trade.TradeSessionView.Status status) {
        return switch (status) {
            case VIEWER_BUSY -> "VIEWER_BUSY";
            case TARGET_BUSY -> "TARGET_BUSY";
            case BOTH_BUSY -> "BOTH_BUSY";
            case SETTLING -> "SETTLING";
            case UNAVAILABLE -> "PLUGIN_UNAVAILABLE";
            case AVAILABLE -> "AVAILABLE";
            case RESUME -> "RESUME";
        };
    }

    private static String statusMessage(dev.fugu.api.trade.TradeSessionView.Status status) {
        return switch (status) {
            case VIEWER_BUSY -> "自分が別の取引中です。先にその取引を終えてください";
            case TARGET_BUSY -> "相手が別の取引中です。少し待ってからもう一度お試しください";
            case BOTH_BUSY -> "自分と相手がそれぞれ別の取引中です";
            case SETTLING -> "自分または相手の取引が精算中です";
            case UNAVAILABLE -> "取引状態を確認できません";
            case AVAILABLE -> "取引を開始できませんでした";
            case RESUME -> "既存の取引を開きます";
        };
    }

    private void search(CommandSender sender, String[] args) {
        if (!isAdmin(sender)) {
            sender.sendMessage("permission fugu.tab.admin が必要");
            return;
        }
        if (args.length < 3) {
            sender.sendMessage("使い方: /fugu tab search <名前|UUID>");
            return;
        }
        TabDirectoryResolution resolution = services.directory().resolve(args[2]);
        switch (resolution.status()) {
            case OK -> {
                TabDirectoryEntry entry = resolution.candidates().get(0);
                sender.sendMessage(
                        "TAB search OK "
                                + entry.currentName()
                                + " "
                                + entry.playerId()
                                + " lastSeen="
                                + Instant.ofEpochMilli(entry.lastSeenEpochMs()));
            }
            case AMBIGUOUS -> {
                sender.sendMessage(
                        "TAB search AMBIGUOUS（1人に寄せません）: "
                                + resolution.candidates().size()
                                + "件");
                for (TabDirectoryEntry entry : resolution.candidates()) {
                    sender.sendMessage(" - " + entry.currentName() + " " + entry.playerId());
                }
            }
            case NOT_FOUND ->
                    sender.sendMessage("TAB search NOT_FOUND（索引に無いIDは検索・送金できません）");
            case UNAVAILABLE -> sender.sendMessage("TAB search UNAVAILABLE（索引が使えません）");
        }
    }

    private void rebuild(CommandSender sender) {
        if (!isAdmin(sender)) {
            sender.sendMessage("permission fugu.tab.admin が必要");
            return;
        }
        TabSnapshot snapshot = services.snapshots().publishNow();
        sender.sendMessage(
                "TAB snapshot rebuilt rows="
                        + snapshot.rows().size()
                        + " generation="
                        + snapshot.generation());
    }

    private void help(CommandSender sender) {
        sender.sendMessage("/fugu tab status");
        sender.sendMessage("/fugu tab cash <on|off>");
        sender.sendMessage("/fugu tab detail <player|uuid> [nonce]");
        sender.sendMessage("/fugu tab trade <uuid> <nonce>");
        if (isAdmin(sender)) {
            sender.sendMessage("/fugu tab sources | row <player> | search <name> | rebuild");
            sender.sendMessage("/fugu tab cash reload");
        }
    }

    private UUID resolveTarget(CommandSender sender, String[] args, int index, String nonce) {
        if (args.length <= index) {
            replyError(sender, nonce, "BAD_REQUEST", "対象プレイヤー名かUUIDを指定してください");
            return null;
        }
        String raw = args[index];
        Player online = Bukkit.getPlayerExact(raw);
        if (online != null) {
            return online.getUniqueId();
        }
        Optional<UUID> parsed = dev.fugu.api.tab.TabDirectory.parseUuid(raw);
        if (parsed.isPresent()) {
            return parsed.orElseThrow();
        }
        TabDirectoryResolution resolution = services.directory().resolve(raw);
        if (resolution.status() == TabDirectoryStatus.OK) {
            return resolution.candidates().get(0).playerId();
        }
        if (resolution.status() == TabDirectoryStatus.AMBIGUOUS) {
            replyError(
                    sender,
                    nonce,
                    "AMBIGUOUS",
                    "名前が曖昧です。UUIDか完全な名前を指定してください");
        } else if (resolution.status() == TabDirectoryStatus.UNAVAILABLE) {
            replyError(sender, nonce, "DIRECTORY_UNAVAILABLE", "索引が使えません");
        } else {
            replyError(sender, nonce, "NOT_FOUND", "索引に無いプレイヤーです");
        }
        return null;
    }

    private boolean rateDetail(UUID playerId, long now) {
        Long last = lastDetailAt.get(playerId);
        if (last != null && now - last >= 0L && now - last < DETAIL_RATE_MS - 5L) {
            return false;
        }
        lastDetailAt.put(playerId, now);
        if (lastDetailAt.size() > 512) {
            lastDetailAt.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
        }
        return true;
    }

    private static void replyError(
            CommandSender sender, String nonce, String code, String message) {
        if (sender instanceof Player && TabWireFormat.isValidNonce(nonce)) {
            try {
                sender.sendMessage(
                        Component.text(TabWireFormat.encodeError(nonce, code, message)));
                return;
            } catch (RuntimeException | LinkageError ignored) {
                // fall through to plain chat
            }
        }
        sender.sendMessage(message);
    }

    private static void replyTrade(String nonce, Player viewer, String code, String message) {
        if (TabWireFormat.isValidNonce(nonce)) {
            try {
                viewer.sendMessage(
                        Component.text(TabWireFormat.encodeTrade(nonce, code, message)));
                return;
            } catch (RuntimeException | LinkageError ignored) {
                // fall through to plain chat
            }
        }
        viewer.sendMessage(message);
    }

    private static void sendLine(CommandSender sender, String line) {
        try {
            sender.sendMessage(Component.text(line));
        } catch (RuntimeException | LinkageError ex) {
            sender.sendMessage(line);
        }
    }

    private static boolean canUseTab(CommandSender sender) {
        return sender.hasPermission("fugu.tab.use") || isAdmin(sender);
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static boolean isAdmin(CommandSender sender) {
        return sender.hasPermission("fugu.tab.admin")
                || sender.hasPermission("fugu.admin")
                || sender.isOp();
    }
}
