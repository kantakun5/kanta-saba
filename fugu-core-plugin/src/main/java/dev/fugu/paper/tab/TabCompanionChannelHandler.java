package dev.fugu.paper.tab;

import dev.fugu.api.tab.TabDirectory;
import dev.fugu.api.tab.TabDirectoryResolution;
import dev.fugu.api.tab.TabDirectoryStatus;
import dev.fugu.api.tab.TabQuery;
import dev.fugu.api.tab.TabWireFormat;
import dev.fugu.api.trade.TradeSessionView;
import dev.fugu.paper.pay.PayResultCode;
import dev.fugu.paper.pay.PayRuntime;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.jetbrains.annotations.NotNull;

/**
 * Dedicated Companion custom payload handler for B-215 TAB detail / trade / pay actions.
 *
 * <p>Channels:
 * <ul>
 *   <li>C2S {@code fugu:tab_c2s} (max 512 bytes UTF-8)
 *   <li>S2C {@code fugu:tab_s2c} (max 16,384 bytes UTF-8)
 * </ul>
 *
 * <p>All malformed inputs, oversized frames, or invalid nonces fail closed. Per-player rate
 * limiting is enforced at 250 ms across requests.
 */
public final class TabCompanionChannelHandler implements PluginMessageListener {
    public static final String C2S_CHANNEL = "fugu:tab_c2s";
    public static final String S2C_CHANNEL = "fugu:tab_s2c";
    public static final int MAX_C2S_BYTES = 512;
    public static final int MAX_S2C_BYTES = 16_384;
    public static final long RATE_LIMIT_MS = 250L;
    private static final long NONCE_TTL_MS = 30_000L;
    private static final int MAX_TRACKED_PLAYERS = 512;
    private static final int MAX_PAY_NONCES = 256;

    /** Result of a delegated /pay start operation. */
    public record PayOutcome(String code, String message) {}

    /** Abstraction over Bukkit/Paper APIs so every protocol branch is unit-testable. */
    interface Bridge {
        void sendBytes(UUID playerId, byte[] payload);

        boolean hasTabPermission(UUID playerId);

        boolean hasTradePermission(UUID playerId);

        boolean hasPayPermission(UUID playerId);

        Optional<UUID> onlineIdByExactName(String name);

        Optional<String> onlineNameById(UUID playerId);

        boolean isFuguTradeEnabled();

        TradeSessionView tradeSessionView();

        boolean dispatchTradeCommand(UUID viewerId, String targetCurrentName);

        CompletableFuture<PayOutcome> startPay(UUID senderId, UUID targetId, String amountRaw);

        void runOnMain(Runnable task);

        long nowMillis();
    }

    private final JavaPlugin plugin;
    private final TabAggregationService aggregation;
    private final TabDirectory directory;
    private final Bridge bridge;
    private final Logger logger;
    private final TabTradeGuard tradeGuard = new TabTradeGuard();
    private final Map<UUID, Long> lastRequestAt = new LinkedHashMap<>();
    private final Map<String, Long> usedPayNonces = new LinkedHashMap<>();
    private volatile boolean started;

    public TabCompanionChannelHandler(
            JavaPlugin plugin, TabCoreServices tabServices, PayRuntime payRuntime) {
        this(
                Objects.requireNonNull(plugin, "plugin"),
                Objects.requireNonNull(tabServices, "tabServices").aggregation(),
                tabServices.directory(),
                new BukkitBridge(plugin, payRuntime),
                plugin.getLogger());
    }

    TabCompanionChannelHandler(
            TabAggregationService aggregation,
            TabDirectory directory,
            Bridge bridge,
            Logger logger) {
        this(null, aggregation, directory, bridge, logger);
    }

    private TabCompanionChannelHandler(
            JavaPlugin plugin,
            TabAggregationService aggregation,
            TabDirectory directory,
            Bridge bridge,
            Logger logger) {
        this.plugin = plugin;
        this.aggregation = Objects.requireNonNull(aggregation, "aggregation");
        this.directory = directory;
        this.bridge = Objects.requireNonNull(bridge, "bridge");
        this.logger =
                logger != null ? logger : Logger.getLogger(TabCompanionChannelHandler.class.getName());
    }

    public void start() {
        if (started || plugin == null) {
            return;
        }
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, C2S_CHANNEL, this);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, S2C_CHANNEL);
        started = true;
        logger.info("TAB Companion channel registered c2s=" + C2S_CHANNEL + " s2c=" + S2C_CHANNEL);
    }

    public void stop() {
        if (started && plugin != null) {
            plugin.getServer()
                    .getMessenger()
                    .unregisterIncomingPluginChannel(plugin, C2S_CHANNEL, this);
            plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, S2C_CHANNEL);
        }
        started = false;
        synchronized (lastRequestAt) {
            lastRequestAt.clear();
        }
        synchronized (usedPayNonces) {
            usedPayNonces.clear();
        }
    }

    @Override
    public void onPluginMessageReceived(
            @NotNull String channel, @NotNull Player player, byte @NotNull [] message) {
        if (!C2S_CHANNEL.equals(channel) || player == null) {
            return;
        }
        handleMessage(player.getUniqueId(), message);
    }

    /** Parses and handles one C2S payload. Fail-closed on malformed or oversized input. */
    void handleMessage(UUID viewerId, byte[] rawBytes) {
        if (viewerId == null || rawBytes == null || rawBytes.length == 0 || rawBytes.length > MAX_C2S_BYTES) {
            return;
        }
        String raw = decodeUtf8Strict(rawBytes);
        if (raw == null || containsControlChars(raw)) {
            return;
        }
        String[] parts = raw.split("\\|", -1);
        if (parts.length < 4 || !TabWireFormat.PREFIX.equals(parts[0])) {
            return;
        }
        String kind = parts[1];
        String nonce = parts[2];
        if (!TabWireFormat.isValidNonce(nonce)) {
            return;
        }
        switch (kind) {
            case TabWireFormat.DETAIL -> handleDetail(viewerId, nonce, parts);
            case TabWireFormat.TRADE -> handleTrade(viewerId, nonce, parts);
            case TabWireFormat.PAY -> handlePay(viewerId, nonce, parts);
            default -> sendError(viewerId, nonce, "BAD_REQUEST", "未対応のリクエスト種別です");
        }
    }

    private void handleDetail(UUID viewerId, String nonce, String[] parts) {
        if (parts.length != 4) {
            sendError(viewerId, nonce, "BAD_REQUEST", "詳細リクエストの形式が不正です");
            return;
        }
        if (!bridge.hasTabPermission(viewerId)) {
            sendError(viewerId, nonce, "NO_PERMISSION", "TAB詳細の権限がありません（fugu.tab.use）");
            return;
        }
        if (!allowRate(viewerId, bridge.nowMillis())) {
            sendError(viewerId, nonce, "RATE_LIMITED", "少し待ってからもう一度お試しください");
            return;
        }
        String targetRaw = parts[3].strip();
        if (targetRaw.isEmpty()) {
            sendError(viewerId, nonce, "BAD_REQUEST", "対象プレイヤー名かUUIDを指定してください");
            return;
        }
        UUID targetId = resolveTarget(viewerId, nonce, targetRaw);
        if (targetId == null) {
            return;
        }
        Optional<String> line =
                aggregation.detailLine(
                        nonce,
                        new TabQuery(viewerId, targetId),
                        TabAggregationService.DETAIL_KINDS);
        if (line.isEmpty()) {
            sendError(viewerId, nonce, "NOT_FOUND", "対象の詳細を取得できませんでした");
            return;
        }
        sendPayload(viewerId, nonce, line.orElseThrow());
    }

    private void handleTrade(UUID viewerId, String nonce, String[] parts) {
        if (parts.length != 4) {
            sendTrade(viewerId, nonce, "BAD_REQUEST", "取引リクエストの形式が不正です");
            return;
        }
        if (!bridge.hasTabPermission(viewerId)) {
            sendTrade(viewerId, nonce, "NO_PERMISSION", "TABの権限がありません（fugu.tab.use）");
            return;
        }
        long now = bridge.nowMillis();
        if (!allowRate(viewerId, now)) {
            sendTrade(viewerId, nonce, "RATE_LIMITED", "少し待ってからもう一度お試しください");
            return;
        }
        UUID targetId = TabDirectory.parseUuid(parts[3].strip()).orElse(null);
        if (targetId == null) {
            sendTrade(viewerId, nonce, "BAD_TARGET", "対象のUUIDが正しくありません");
            return;
        }
        boolean pluginEnabled = bridge.isFuguTradeEnabled();
        if (!pluginEnabled) {
            sendTrade(viewerId, nonce, "PLUGIN_UNAVAILABLE", "取引機能が利用できません");
            return;
        }
        TradeSessionView statusView = bridge.tradeSessionView();
        if (statusView == null) {
            sendTrade(
                    viewerId,
                    nonce,
                    "PLUGIN_UNAVAILABLE",
                    "取引状態を確認できません（FuguTrade の更新が必要です）");
            return;
        }
        Optional<String> targetNameOpt = bridge.onlineNameById(targetId);
        boolean online = targetNameOpt.isPresent();
        boolean tradePermission = bridge.hasTradePermission(viewerId);
        if (!online && !viewerId.equals(targetId)) {
            sendTrade(viewerId, nonce, "OFFLINE", "相手がオンラインではありません");
            return;
        }
        TabTradeGuard.Decision decision =
                tradeGuard.check(
                        viewerId, targetId, online, pluginEnabled, tradePermission, nonce, now);
        if (!decision.allowed()) {
            sendTrade(viewerId, nonce, decision.code(), decision.message());
            return;
        }
        TradeSessionView.Status before = safeStatus(statusView, viewerId, targetId);
        if (!startable(before)) {
            sendTrade(viewerId, nonce, statusCode(before), statusMessage(before));
            return;
        }
        try {
            boolean dispatched =
                    bridge.dispatchTradeCommand(viewerId, targetNameOpt.orElseThrow());
            if (!dispatched) {
                sendTrade(
                        viewerId,
                        nonce,
                        "DISPATCH_FAILED",
                        "取引コマンドを開始できませんでした（FuguTrade の状態を確認してください）");
                return;
            }
            TradeSessionView.Status after = safeStatus(statusView, viewerId, targetId);
            if (after == TradeSessionView.Status.RESUME) {
                sendTrade(viewerId, nonce, decision.code(), decision.message());
            } else {
                sendTrade(
                        viewerId,
                        nonce,
                        after == TradeSessionView.Status.AVAILABLE
                                ? "NOT_STARTED"
                                : statusCode(after),
                        after == TradeSessionView.Status.AVAILABLE
                                ? "取引は開始されませんでした（相手または自分の状態を確認してください）"
                                : statusMessage(after));
            }
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "TAB companion trade dispatch failed", ex);
            sendTrade(viewerId, nonce, "ERROR", "取引の開始に失敗しました");
        }
    }

    private void handlePay(UUID viewerId, String nonce, String[] parts) {
        if (parts.length != 5) {
            sendPay(viewerId, nonce, "BAD_REQUEST", "送金リクエストの形式が不正です");
            return;
        }
        if (!bridge.hasPayPermission(viewerId)) {
            sendPay(viewerId, nonce, "NO_PERMISSION", "送金の権限がありません（fugu.pay.use）");
            return;
        }
        long now = bridge.nowMillis();
        if (!allowRate(viewerId, now)) {
            sendPay(viewerId, nonce, "RATE_LIMITED", "少し待ってからもう一度お試しください");
            return;
        }
        if (!claimPayNonce(viewerId, nonce, now)) {
            sendPay(viewerId, nonce, "REPLAY", "同じ送金リクエストがすでに処理されています");
            return;
        }
        UUID targetId = TabDirectory.parseUuid(parts[3].strip()).orElse(null);
        if (targetId == null) {
            sendPay(viewerId, nonce, "BAD_TARGET", "送金先のUUIDが正しくありません");
            return;
        }
        String amountRaw = parts[4].strip();
        if (amountRaw.isEmpty()) {
            sendPay(viewerId, nonce, "REJECTED_AMOUNT", "金額を指定してください");
            return;
        }
        CompletableFuture<PayOutcome> future;
        try {
            future = bridge.startPay(viewerId, targetId, amountRaw);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "TAB companion pay start threw", ex);
            sendPay(viewerId, nonce, "ERROR", "送金の開始に失敗しました");
            return;
        }
        if (future == null) {
            sendPay(viewerId, nonce, "REJECTED_UNAVAILABLE", "送金機能は現在利用できません");
            return;
        }
        future.whenComplete(
                (outcome, error) ->
                        bridge.runOnMain(
                                () -> {
                                    if (error != null || outcome == null) {
                                        if (error != null) {
                                            logger.log(
                                                    Level.WARNING,
                                                    "TAB companion pay start failed",
                                                    error);
                                        }
                                        sendPay(viewerId, nonce, "ERROR", "送金の開始に失敗しました");
                                        return;
                                    }
                                    String code =
                                            outcome.code() == null || outcome.code().isBlank()
                                                    ? "ERROR"
                                                    : outcome.code();
                                    String msg =
                                            outcome.message() == null
                                                    ? ""
                                                    : outcome.message();
                                    sendPay(viewerId, nonce, code, msg);
                                }));
    }

    private UUID resolveTarget(UUID viewerId, String nonce, String raw) {
        Optional<UUID> online = bridge.onlineIdByExactName(raw);
        if (online.isPresent()) {
            return online.orElseThrow();
        }
        Optional<UUID> parsed = TabDirectory.parseUuid(raw);
        if (parsed.isPresent()) {
            return parsed.orElseThrow();
        }
        if (directory == null) {
            sendError(viewerId, nonce, "DIRECTORY_UNAVAILABLE", "索引が使えません");
            return null;
        }
        TabDirectoryResolution resolution = directory.resolve(raw);
        if (resolution == null || resolution.status() == TabDirectoryStatus.UNAVAILABLE) {
            sendError(viewerId, nonce, "DIRECTORY_UNAVAILABLE", "索引が使えません");
            return null;
        }
        if (resolution.status() == TabDirectoryStatus.OK && !resolution.candidates().isEmpty()) {
            return resolution.candidates().get(0).playerId();
        }
        if (resolution.status() == TabDirectoryStatus.AMBIGUOUS) {
            sendError(
                    viewerId,
                    nonce,
                    "AMBIGUOUS",
                    "名前が曖昧です。UUIDか完全な名前を指定してください");
            return null;
        }
        sendError(viewerId, nonce, "NOT_FOUND", "索引に無いプレイヤーです");
        return null;
    }

    private boolean allowRate(UUID playerId, long now) {
        synchronized (lastRequestAt) {
            Long last = lastRequestAt.get(playerId);
            if (last != null && now - last >= 0L && now - last < RATE_LIMIT_MS) {
                return false;
            }
            lastRequestAt.put(playerId, now);
            if (lastRequestAt.size() > MAX_TRACKED_PLAYERS) {
                lastRequestAt.entrySet().removeIf(entry -> now - entry.getValue() > 60_000L);
            }
            return true;
        }
    }

    private boolean claimPayNonce(UUID playerId, String nonce, long now) {
        String key = playerId + ":" + nonce;
        synchronized (usedPayNonces) {
            Iterator<Map.Entry<String, Long>> it = usedPayNonces.entrySet().iterator();
            while (it.hasNext()) {
                if (it.next().getValue() <= now) {
                    it.remove();
                }
            }
            Long existing = usedPayNonces.get(key);
            if (existing != null && existing > now) {
                return false;
            }
            usedPayNonces.put(key, now + NONCE_TTL_MS);
            while (usedPayNonces.size() > MAX_PAY_NONCES) {
                Iterator<String> oldest = usedPayNonces.keySet().iterator();
                if (!oldest.hasNext()) {
                    break;
                }
                oldest.next();
                oldest.remove();
            }
            return true;
        }
    }

    private void sendError(UUID viewerId, String nonce, String code, String message) {
        try {
            sendPayload(viewerId, nonce, TabWireFormat.encodeError(nonce, code, message));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "TAB companion error encode failed", ex);
        }
    }

    private void sendTrade(UUID viewerId, String nonce, String code, String message) {
        try {
            sendPayload(viewerId, nonce, TabWireFormat.encodeTrade(nonce, code, message));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "TAB companion trade encode failed", ex);
        }
    }

    private void sendPay(UUID viewerId, String nonce, String code, String message) {
        try {
            sendPayload(viewerId, nonce, TabWireFormat.encodePay(nonce, code, message));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "TAB companion pay encode failed", ex);
        }
    }

    private void sendPayload(UUID viewerId, String nonce, String line) {
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_S2C_BYTES) {
            bytes =
                    TabWireFormat.encodeError(nonce, "PAYLOAD_TOO_LARGE", "応答サイズ上限を超えました")
                            .getBytes(StandardCharsets.UTF_8);
        }
        bridge.sendBytes(viewerId, bytes);
    }

    private static String decodeUtf8Strict(byte[] rawBytes) {
        try {
            return StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(rawBytes))
                    .toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    private static boolean containsControlChars(String raw) {
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r' || cp == '\n' || cp == '\0' || Character.isISOControl(cp)) {
                return true;
            }
        }
        return false;
    }

    private static TradeSessionView.Status safeStatus(
            TradeSessionView view, UUID viewerId, UUID targetId) {
        try {
            TradeSessionView.Status status = view.status(viewerId, targetId);
            return status == null ? TradeSessionView.Status.UNAVAILABLE : status;
        } catch (RuntimeException ex) {
            return TradeSessionView.Status.UNAVAILABLE;
        }
    }

    private static boolean startable(TradeSessionView.Status status) {
        return status == TradeSessionView.Status.AVAILABLE
                || status == TradeSessionView.Status.RESUME;
    }

    private static String statusCode(TradeSessionView.Status status) {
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

    private static String statusMessage(TradeSessionView.Status status) {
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

    private static final class BukkitBridge implements Bridge {
        private final JavaPlugin plugin;
        private final PayRuntime payRuntime;

        private BukkitBridge(JavaPlugin plugin, PayRuntime payRuntime) {
            this.plugin = plugin;
            this.payRuntime = payRuntime;
        }

        @Override
        public void sendBytes(UUID playerId, byte[] payload) {
            runOnMain(
                    () -> {
                        Player player = Bukkit.getPlayer(playerId);
                        if (player != null && player.isOnline()) {
                            player.sendPluginMessage(plugin, S2C_CHANNEL, payload);
                        }
                    });
        }

        @Override
        public boolean hasTabPermission(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null
                    && (player.hasPermission("fugu.tab.use")
                            || player.hasPermission("fugu.tab.admin")
                            || player.hasPermission("fugu.admin")
                            || player.isOp());
        }

        @Override
        public boolean hasTradePermission(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null
                    && (player.hasPermission("fugu.trade.use")
                            || player.hasPermission("fugu.admin")
                            || player.isOp());
        }

        @Override
        public boolean hasPayPermission(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null
                    && (player.hasPermission("fugu.pay.use")
                            || player.hasPermission("fugu.admin")
                            || player.isOp());
        }

        @Override
        public Optional<UUID> onlineIdByExactName(String name) {
            Player target = Bukkit.getPlayerExact(name);
            return target != null && target.isOnline()
                    ? Optional.of(target.getUniqueId())
                    : Optional.empty();
        }

        @Override
        public Optional<String> onlineNameById(UUID playerId) {
            Player target = Bukkit.getPlayer(playerId);
            return target != null && target.isOnline()
                    ? Optional.of(target.getName())
                    : Optional.empty();
        }

        @Override
        public boolean isFuguTradeEnabled() {
            return Bukkit.getPluginManager().isPluginEnabled("FuguTrade");
        }

        @Override
        public TradeSessionView tradeSessionView() {
            return Bukkit.getServicesManager().load(TradeSessionView.class);
        }

        @Override
        public boolean dispatchTradeCommand(UUID viewerId, String targetCurrentName) {
            Player viewer = Bukkit.getPlayer(viewerId);
            if (viewer == null || !viewer.isOnline()) {
                return false;
            }
            return Bukkit.dispatchCommand(viewer, "trade " + targetCurrentName);
        }

        @Override
        public CompletableFuture<PayOutcome> startPay(
                UUID senderId, UUID targetId, String amountRaw) {
            if (payRuntime == null) {
                return null;
            }
            Player sender = Bukkit.getPlayer(senderId);
            if (sender == null || !sender.isOnline()) {
                return CompletableFuture.completedFuture(
                        new PayOutcome(PayResultCode.REJECTED_STATE.name(), "オンラインではありません"));
            }
            return payRuntime
                    .start(sender, targetId.toString(), amountRaw)
                    .thenApply(
                            reply -> {
                                String code =
                                        reply != null && reply.result() != null
                                                ? reply.result().code().name()
                                                : "OK";
                                String msg =
                                        reply != null && !reply.lines().isEmpty()
                                                ? reply.lines().get(0)
                                                : "送金リクエストを処理しました";
                                return new PayOutcome(code, msg);
                            });
        }

        @Override
        public void runOnMain(Runnable task) {
            if (Bukkit.isPrimaryThread()) {
                task.run();
            } else {
                Bukkit.getScheduler().runTask(plugin, task);
            }
        }

        @Override
        public long nowMillis() {
            return System.currentTimeMillis();
        }
    }
}
