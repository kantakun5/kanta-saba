package dev.fugu.media.bridge;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** B-137 / B-138 inline panel provider for {@code media_status} and {@code op_media}. */
public final class MediaHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "media_status";
    public static final String OP_ENTRY_ID = "op_media";
    public static final String PERMISSION = "fugu.media.use";
    public static final String PERM_SESSION = "fugu.media.session";
    public static final String PERM_ADMIN = "fugu.media.admin";

    public static final String ACTION_RECHECK = "recheck";
    public static final String ACTION_REQ_SESSION = "req_session";
    public static final String ACTION_CONFIRM_SESSION = "confirm_session";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final long HEALTH_TIMEOUT_SECONDS = 3L;
    private static final int MAX_RECENT_ASSETS = 8;
    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID, OP_ENTRY_ID);

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    @FunctionalInterface
    interface AssetPreviewOpener {
        void showAsset(UUID playerId, String assetId);
    }

    private final FuguMediaBridgePlugin plugin;
    private final GatewayClient client;
    private final AssetRegistry assetRegistry;
    private final ImageOfferBook offers;
    private final Supplier<CompletableFuture<Optional<String>>> healthProbe;
    private final IntSupplier assetCount;
    private final String publicGatewayUrl;
    private final String mediaConfigUrl;
    private final Function<UUID, Access> accessCheck;
    private final Function<UUID, Access> opAccessCheck;
    private final Function<UUID, Boolean> sessionPermCheck;
    private final AssetPreviewOpener previewOpener;
    private final Function<String, CompletableFuture<Optional<String>>> tokenIssuer;
    private final Path sessionDataDir;
    private final String controlBaseUrl;
    private final BooleanSupplier isPrimaryThread;
    private final Consumer<Runnable> mainRunner;

    private final Map<UUID, List<String>> displayedAssetsByPlayer = new ConcurrentHashMap<>();
    private final Set<UUID> confirmingSessionAdmins = ConcurrentHashMap.newKeySet();

    public MediaHubPanelProvider(
            FuguMediaBridgePlugin plugin,
            GatewayClient client,
            AssetRegistry assets,
            ImageOfferBook offers,
            String mediaConfigUrl) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.client = Objects.requireNonNull(client, "client");
        this.assetRegistry = Objects.requireNonNull(assets, "assets");
        this.offers = offers;
        this.healthProbe = client::healthAsync;
        this.assetCount = assets::size;
        this.publicGatewayUrl = client.publicBaseUrl();
        this.mediaConfigUrl = mediaConfigUrl == null ? "" : mediaConfigUrl;
        this.accessCheck = MediaHubPanelProvider::bukkitAccess;
        this.opAccessCheck = MediaHubPanelProvider::bukkitOpAccess;
        this.sessionPermCheck = MediaHubPanelProvider::bukkitHasSessionPerm;
        this.previewOpener =
                (playerId, assetId) -> {
                    Player p = Bukkit.getPlayer(playerId);
                    if (p != null && p.isOnline()) {
                        new ImageShowCommands(plugin, client).show(p, assetId);
                    }
                };
        this.tokenIssuer = client::issueTokenAsync;
        this.sessionDataDir = plugin.getDataFolder().toPath();
        this.controlBaseUrl = client.baseUrl();
        this.isPrimaryThread = Bukkit::isPrimaryThread;
        this.mainRunner =
                task -> {
                    if (!plugin.isEnabled()) {
                        throw new IllegalStateException("Plugin disabled");
                    }
                    Bukkit.getScheduler().runTask(plugin, task);
                };
    }

    public MediaHubPanelProvider(
            GatewayClient client, AssetRegistry assets, String mediaConfigUrl) {
        this(
                Objects.requireNonNull(client, "client")::healthAsync,
                Objects.requireNonNull(assets, "assets")::size,
                client.publicBaseUrl(),
                mediaConfigUrl,
                MediaHubPanelProvider::bukkitAccess,
                assets,
                null);
    }

    MediaHubPanelProvider(
            Supplier<CompletableFuture<Optional<String>>> healthProbe,
            IntSupplier assetCount,
            String publicGatewayUrl,
            String mediaConfigUrl,
            Function<UUID, Access> accessCheck) {
        this(healthProbe, assetCount, publicGatewayUrl, mediaConfigUrl, accessCheck, null, null);
    }

    MediaHubPanelProvider(
            Supplier<CompletableFuture<Optional<String>>> healthProbe,
            IntSupplier assetCount,
            String publicGatewayUrl,
            String mediaConfigUrl,
            Function<UUID, Access> accessCheck,
            AssetRegistry assetRegistry,
            AssetPreviewOpener previewOpener) {
        this(
                healthProbe,
                assetCount,
                publicGatewayUrl,
                mediaConfigUrl,
                accessCheck,
                accessCheck,
                id -> true,
                assetRegistry,
                previewOpener,
                null,
                null,
                "",
                () -> Bukkit.getServer() == null || Bukkit.isPrimaryThread(),
                Runnable::run);
    }

    MediaHubPanelProvider(
            Supplier<CompletableFuture<Optional<String>>> healthProbe,
            IntSupplier assetCount,
            String publicGatewayUrl,
            String mediaConfigUrl,
            Function<UUID, Access> accessCheck,
            Function<UUID, Access> opAccessCheck,
            Function<UUID, Boolean> sessionPermCheck,
            AssetRegistry assetRegistry,
            AssetPreviewOpener previewOpener,
            Function<String, CompletableFuture<Optional<String>>> tokenIssuer,
            Path sessionDataDir,
            String controlBaseUrl,
            BooleanSupplier isPrimaryThread,
            Consumer<Runnable> mainRunner) {
        this.plugin = null;
        this.client = null;
        this.assetRegistry = assetRegistry;
        this.offers = null;
        this.healthProbe = Objects.requireNonNull(healthProbe, "healthProbe");
        this.assetCount = Objects.requireNonNull(assetCount, "assetCount");
        this.publicGatewayUrl = publicGatewayUrl == null ? "" : publicGatewayUrl;
        this.mediaConfigUrl = mediaConfigUrl == null ? "" : mediaConfigUrl;
        this.accessCheck = Objects.requireNonNull(accessCheck, "accessCheck");
        this.opAccessCheck = Objects.requireNonNull(opAccessCheck, "opAccessCheck");
        this.sessionPermCheck = Objects.requireNonNull(sessionPermCheck, "sessionPermCheck");
        this.previewOpener = previewOpener;
        this.tokenIssuer = tokenIssuer;
        this.sessionDataDir = sessionDataDir;
        this.controlBaseUrl = controlBaseUrl == null ? "" : controlBaseUrl;
        this.isPrimaryThread = Objects.requireNonNull(isPrimaryThread, "isPrimaryThread");
        this.mainRunner = Objects.requireNonNull(mainRunner, "mainRunner");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        String entryId = request.entryId();
        return runOnMainFuture(
                        () -> {
                            if (OP_ENTRY_ID.equals(entryId)) {
                                return fetchAndRenderOp(request, false);
                            }
                            return fetchAndRender(request, false, "", HubPanelView.TONE_INFO);
                        })
                .thenCompose(f -> f)
                .exceptionally(ex -> errorView(entryId, "パネル情報の取得に失敗しました", ex));
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        String entryId = request.entryId();
        return runOnMainFuture(
                        () -> {
                            if (OP_ENTRY_ID.equals(entryId)) {
                                return handleOpAction(request);
                            }
                            String actionId = request.actionId();
                            if (ACTION_RECHECK.equals(actionId)) {
                                return fetchAndRender(request, true, "", HubPanelView.TONE_INFO);
                            }
                            if (actionId != null && actionId.startsWith("show_asset_")) {
                                return handleShowAsset(request, actionId);
                            }
                            return fetchAndRender(
                                    request, false, "不明な操作です", HubPanelView.TONE_WARN);
                        })
                .thenCompose(f -> f)
                .exceptionally(ex -> errorView(entryId, "操作の実行に失敗しました", ex));
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        displayedAssetsByPlayer.remove(id);
        confirmingSessionAdmins.remove(id);
    }

    public void clearState() {
        displayedAssetsByPlayer.clear();
        confirmingSessionAdmins.clear();
    }

    private CompletableFuture<HubPanelView> handleShowAsset(
            HubPanelRequest request, String actionId) {
        HubPanelView gate = gateView(request);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        int idx = parseIndexSuffix(actionId, "show_asset_");
        List<String> shown = displayedAssetsByPlayer.get(request.playerId());
        if (shown == null || idx < 0 || idx >= shown.size()) {
            List<AssetRegistry.Entry> fallback =
                    assetRegistry == null ? List.of() : assetRegistry.recentEntries(MAX_RECENT_ASSETS);
            if (idx < 0 || idx >= fallback.size()) {
                return fetchAndRender(
                        request, false, "対象のアセットが見つかりません", HubPanelView.TONE_WARN);
            }
            shown = fallback.stream().map(AssetRegistry.Entry::assetId).toList();
        }
        String assetId = shown.get(idx);
        if (previewOpener == null) {
            return fetchAndRender(
                    request, false, "プレビュー表示を実行できません", HubPanelView.TONE_WARN);
        }
        return runOnMainFuture(
                        () -> {
                            Access access = accessCheck.apply(request.playerId());
                            if (access != Access.ALLOWED) {
                                return access;
                            }
                            previewOpener.showAsset(request.playerId(), assetId);
                            return Access.ALLOWED;
                        })
                .thenCompose(
                        access ->
                                runOnMainFuture(
                                                () -> {
                                                    if (access != Access.ALLOWED) {
                                                        HubPanelView deniedGate = gateView(request);
                                                        if (deniedGate != null) {
                                                            return CompletableFuture.completedFuture(
                                                                    deniedGate);
                                                        }
                                                        return fetchAndRender(
                                                                request,
                                                                false,
                                                                "プレビュー表示を実行できません",
                                                                HubPanelView.TONE_WARN);
                                                    }
                                                    return fetchAndRender(
                                                            request,
                                                            false,
                                                            "画像をプレビュー表示しました: " + shortId(assetId),
                                                            HubPanelView.TONE_OK);
                                                })
                                        .thenCompose(f -> f))
                .exceptionally(
                        ex ->
                                HubPanelView.message(
                                        ENTRY_ID,
                                        "メディア機能ステータス",
                                        "",
                                        "エラー",
                                        HubPanelView.TONE_DANGER,
                                        "プレビュー表示",
                                        "失敗",
                                        ex.getMessage(),
                                        "画像表示に失敗しました"));
    }

    private CompletableFuture<HubPanelView> fetchAndRender(
            HubPanelRequest request, boolean withRecheckNotice, String fixedNotice, String fixedTone) {
        HubPanelView gate = gateView(request);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        CompletableFuture<Optional<String>> probe;
        try {
            probe = healthProbe.get();
            if (probe == null) {
                probe = CompletableFuture.completedFuture(Optional.empty());
            } else if (!probe.isDone()) {
                probe = probe.orTimeout(HEALTH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        } catch (RuntimeException ex) {
            probe = CompletableFuture.completedFuture(Optional.empty());
        }
        int noted = Math.max(0, assetCount.getAsInt());
        List<AssetRegistry.Entry> recent =
                assetRegistry == null ? List.of() : assetRegistry.recentEntries(MAX_RECENT_ASSETS);
        putBounded(
                displayedAssetsByPlayer,
                request.playerId(),
                recent.stream().map(AssetRegistry.Entry::assetId).toList());
        return probe.exceptionally(ex -> Optional.empty())
                .thenApply(
                        healthOpt -> {
                            HubPanelView view =
                                    buildView(
                                            request.playerName(),
                                            healthOpt,
                                            noted,
                                            recent,
                                            withRecheckNotice);
                            if (fixedNotice != null && !fixedNotice.isEmpty()) {
                                return view.withNotice(fixedNotice, fixedTone, false);
                            }
                            return view;
                        });
    }

    private CompletableFuture<HubPanelView> handleOpAction(HubPanelRequest request) {
        HubPanelView gate = gateOpView(request);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        UUID adminId = request.playerId();
        String actionId = request.actionId();
        switch (actionId) {
            case ACTION_RECHECK -> {
                confirmingSessionAdmins.remove(adminId);
                return fetchAndRenderOp(request, true);
            }
            case ACTION_REQ_SESSION -> {
                if (!Boolean.TRUE.equals(sessionPermCheck.apply(adminId))) {
                    return fetchAndRenderOp(
                            request,
                            false,
                            "権限がありません（fugu.media.session）",
                            HubPanelView.TONE_DANGER);
                }
                if (confirmingSessionAdmins.size() > MAX_TRACKED_PLAYERS
                        && !confirmingSessionAdmins.contains(adminId)) {
                    confirmingSessionAdmins.clear();
                }
                confirmingSessionAdmins.add(adminId);
                return fetchAndRenderOp(
                        request,
                        false,
                        "確認: アップロード用セッショントークンを発行しますか？",
                        HubPanelView.TONE_WARN);
            }
            case ACTION_CONFIRM_SESSION -> {
                boolean hadConfirm = confirmingSessionAdmins.remove(adminId);
                if (!Boolean.TRUE.equals(sessionPermCheck.apply(adminId))) {
                    return fetchAndRenderOp(
                            request,
                            false,
                            "権限がありません（fugu.media.session）",
                            HubPanelView.TONE_DANGER);
                }
                if (!hadConfirm) {
                    return fetchAndRenderOp(
                            request,
                            false,
                            "確認期限が切れました。もう一度『セッション発行』を押してください",
                            HubPanelView.TONE_WARN);
                }
                if (tokenIssuer == null) {
                    return fetchAndRenderOp(
                            request,
                            false,
                            "GatewayClient が初期化されていません",
                            HubPanelView.TONE_WARN);
                }
                return issueUploadSession(request);
            }
            case ACTION_CANCEL_OP -> {
                confirmingSessionAdmins.remove(adminId);
                return fetchAndRenderOp(
                        request, false, "操作をキャンセルしました", HubPanelView.TONE_INFO);
            }
            default -> {
                return fetchAndRenderOp(request, false, "不明な操作です", HubPanelView.TONE_WARN);
            }
        }
    }

    private CompletableFuture<HubPanelView> issueUploadSession(HubPanelRequest request) {
        UUID adminId = request.playerId();
        return tokenIssuer
                .apply(adminId.toString())
                .orTimeout(3, TimeUnit.SECONDS)
                .handle(
                        (tok, err) -> {
                            if (err != null || tok == null || tok.isEmpty() || tok.get().isBlank()) {
                                return new SessionOutcome(
                                        false, "session 発行失敗（Gateway DOWN?）", HubPanelView.TONE_DANGER);
                            }
                            String token = tok.get();
                            String playerName =
                                    request.playerName().isBlank()
                                            ? adminId.toString()
                                            : request.playerName();
                            String body =
                                    "gateway="
                                            + controlBaseUrl
                                            + "\n"
                                            + "token="
                                            + token
                                            + "\n"
                                            + "player="
                                            + adminId
                                            + "\n";
                            if (sessionDataDir == null) {
                                return new SessionOutcome(
                                        true,
                                        "アップロードセッションを発行しました",
                                        HubPanelView.TONE_OK);
                            }
                            try {
                                Files.createDirectories(sessionDataDir);
                                Path out =
                                        sessionDataDir.resolve("last-session-" + playerName + ".txt");
                                Files.writeString(out, body, StandardCharsets.UTF_8);
                                if (plugin != null) {
                                    Path shared =
                                            Path.of("media-gateway")
                                                    .toAbsolutePath()
                                                    .normalize()
                                                    .resolve("last-session.txt");
                                    try {
                                        Files.createDirectories(shared.getParent());
                                        Files.writeString(shared, body, StandardCharsets.UTF_8);
                                    } catch (Exception ignored) {
                                        // optional
                                    }
                                }
                                deliverSessionChatNotice(adminId, body, out.getFileName().toString());
                                return new SessionOutcome(
                                        true,
                                        "アップロードセッションを発行しました (" + out.getFileName() + ")",
                                        HubPanelView.TONE_OK);
                            } catch (Exception ex) {
                                return new SessionOutcome(
                                        false,
                                        "セッションファイルの保存に失敗しました: " + ex.getMessage(),
                                        HubPanelView.TONE_DANGER);
                            }
                        })
                .thenCompose(
                        outcome ->
                                runOnMainFuture(
                                                () ->
                                                        fetchAndRenderOp(
                                                                request,
                                                                false,
                                                                outcome.notice(),
                                                                outcome.tone()))
                                        .thenCompose(f -> f));
    }

    private record SessionOutcome(boolean ok, String notice, String tone) {}

    private void deliverSessionChatNotice(UUID playerId, String body, String fileName) {
        runOnMain(
                () -> {
                    Player p = Bukkit.getPlayer(playerId);
                    if (p == null || !p.isOnline()) {
                        return;
                    }
                    p.sendMessage("OK session gateway=" + controlBaseUrl + " file=" + fileName);
                    p.sendMessage(
                            Component.text(
                                            "[クリックで session をコピー] Companion: 画像をコピー→キーで upload")
                                    .color(NamedTextColor.AQUA)
                                    .clickEvent(ClickEvent.copyToClipboard(body)));
                });
    }

    private CompletableFuture<HubPanelView> fetchAndRenderOp(
            HubPanelRequest request, boolean withRecheckNotice) {
        return fetchAndRenderOp(request, withRecheckNotice, "", HubPanelView.TONE_INFO);
    }

    private CompletableFuture<HubPanelView> fetchAndRenderOp(
            HubPanelRequest request,
            boolean withRecheckNotice,
            String fixedNotice,
            String fixedTone) {
        HubPanelView gate = gateOpView(request);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        CompletableFuture<Optional<String>> probe;
        try {
            probe = healthProbe.get();
            if (probe == null) {
                probe = CompletableFuture.completedFuture(Optional.empty());
            } else if (!probe.isDone()) {
                probe = probe.orTimeout(HEALTH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            }
        } catch (RuntimeException ex) {
            probe = CompletableFuture.completedFuture(Optional.empty());
        }
        boolean confirming = confirmingSessionAdmins.contains(request.playerId());
        boolean canIssue = Boolean.TRUE.equals(sessionPermCheck.apply(request.playerId()));
        int noted = Math.max(0, assetCount.getAsInt());
        return probe.exceptionally(ex -> Optional.empty())
                .thenApply(
                        healthOpt -> {
                            HubPanelView view =
                                    buildOpView(
                                            healthOpt,
                                            noted,
                                            publicGatewayUrl,
                                            mediaConfigUrl,
                                            confirming,
                                            canIssue);
                            if (fixedNotice != null && !fixedNotice.isEmpty()) {
                                return view.withNotice(fixedNotice, fixedTone, false);
                            }
                            if (withRecheckNotice) {
                                boolean up = healthOpt != null && "UP".equals(healthOpt.orElse(null));
                                return view.withNotice(
                                        up ? "MediaGateway への接続を確認しました (UP)" : "MediaGateway に接続できません",
                                        up ? HubPanelView.TONE_OK : HubPanelView.TONE_DANGER,
                                        false);
                            }
                            return view;
                        });
    }

    private HubPanelView gateView(HubPanelRequest request) {
        if (!ENTRY_ID.equals(request.entryId())) {
            return HubPanelView.message(
                    request.entryId(),
                    "メディア機能ステータス",
                    "",
                    "未対応",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "項目",
                    request.entryId(),
                    "未対応のパネル項目です");
        }
        Access access = accessCheck.apply(request.playerId());
        if (access == Access.DENIED) {
            return HubPanelView.message(
                    ENTRY_ID,
                    "メディア機能ステータス",
                    "",
                    "権限なし",
                    HubPanelView.TONE_DANGER,
                    "アクセス制限",
                    "権限",
                    "不足 (" + PERMISSION + ")",
                    "この項目を閲覧する権限がありません");
        }
        if (access == Access.OFFLINE) {
            return HubPanelView.message(
                    ENTRY_ID,
                    "メディア機能ステータス",
                    "",
                    "オフライン",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "プレイヤー",
                    "オフライン",
                    "オンライン時に再度開いてください");
        }
        return null;
    }

    private HubPanelView gateOpView(HubPanelRequest request) {
        Access access = opAccessCheck.apply(request.playerId());
        if (access == Access.DENIED) {
            return opPermissionDeniedView();
        }
        if (access == Access.OFFLINE) {
            return HubPanelView.message(
                    OP_ENTRY_ID,
                    "【OP専用】メディアセッション管理",
                    "MediaGatewayアップロードセッション発行と管理情報",
                    "オフライン",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "プレイヤー",
                    "オフライン",
                    "オンライン時に再度開いてください");
        }
        return null;
    }

    static HubPanelView opPermissionDeniedView() {
        return HubPanelView.message(
                OP_ENTRY_ID,
                "【OP専用】メディアセッション管理",
                "MediaGatewayアップロードセッション発行と管理情報",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス制限",
                "権限不足",
                PERM_SESSION + " / " + PERM_ADMIN,
                "この管理項目を表示する権限がありません");
    }

    private HubPanelView buildView(
            String playerName,
            Optional<String> healthOpt,
            int notedAssets,
            List<AssetRegistry.Entry> recent,
            boolean withRecheckNotice) {
        String rawHealth = healthOpt == null ? null : healthOpt.orElse(null);
        boolean up = "UP".equals(rawHealth);
        String gatewayState;
        String gatewayTone;
        String healthDetail;
        if (up) {
            gatewayState = "UP";
            gatewayTone = HubPanelView.TONE_OK;
            healthDetail = "MediaGateway /health が正常応答しました";
        } else if (rawHealth != null && !rawHealth.isBlank()) {
            gatewayState = rawHealth;
            gatewayTone = HubPanelView.TONE_DANGER;
            healthDetail = "MediaGateway /health の応答が不正です (" + rawHealth + ")";
        } else {
            gatewayState = "DOWN";
            gatewayTone = HubPanelView.TONE_DANGER;
            healthDetail = "MediaGateway に接続できません（ゲームプレイは継続可能）";
        }

        int noted = Math.max(0, notedAssets);
        Optional<String> safeOrigin = GatewayOrigin.accept(publicGatewayUrl);
        boolean configEnabled = !mediaConfigUrl.isBlank();
        boolean publicReachable =
                safeOrigin.isPresent() && PublicGatewayUrlValidator.isSafePublicGatewayUrl(safeOrigin.get());

        String deliveryLabel;
        String deliveryTone;
        String deliveryDetail;
        if (!configEnabled || safeOrigin.isEmpty()) {
            deliveryLabel = "停止中";
            deliveryTone = HubPanelView.TONE_WARN;
            deliveryDetail = "公開URLが有効な http(s) origin ではないため設定配信がオフです";
        } else if (publicReachable) {
            deliveryLabel = "公開中";
            deliveryTone = HubPanelView.TONE_OK;
            deliveryDetail = "外部プレイヤーへ公開Gateway URLを配信しています";
        } else {
            deliveryLabel = "ローカル限定";
            deliveryTone = HubPanelView.TONE_WARN;
            deliveryDetail = "loopback/LAN URL のため外部プレイヤーには到達しません";
        }

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("Gateway状態", gatewayState, gatewayTone),
                        new HubPanelView.Metric("登録アセット数", noted + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("公開配信", deliveryLabel, deliveryTone));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "公開Gateway URL",
                                safeOrigin.orElse("未設定 / 無効な形式"),
                                "クライアントが参照する公開オリジン（トークン等の秘密情報は非表示）",
                                publicReachable ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Row("公開配信状態", deliveryLabel, deliveryDetail, deliveryTone),
                        new HubPanelView.Row("ヘルスチェック詳細", gatewayState, healthDetail, gatewayTone),
                        new HubPanelView.Row(
                                "登録アセット数",
                                noted + "件",
                                "Paper側メタデータ登録済み画像数（バイナリ非保持）",
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Row> assetRows = new ArrayList<>();
        if (recent == null || recent.isEmpty()) {
            assetRows.add(
                    new HubPanelView.Row(
                            "登録済み画像なし",
                            "0件",
                            "チャットやDiscordから画像が共有されると表示されます",
                            HubPanelView.TONE_INFO));
        } else {
            int limit = Math.min(MAX_RECENT_ASSETS, recent.size());
            for (int i = 0; i < limit; i++) {
                AssetRegistry.Entry entry = recent.get(i);
                String owner =
                        entry.playerName() == null || entry.playerName().isBlank()
                                ? "不明"
                                : entry.playerName();
                String when = TIME_FMT.format(Instant.ofEpochMilli(entry.notedAtEpochMs()));
                assetRows.add(
                        new HubPanelView.Row(
                                "投稿: " + owner,
                                "プレビュー表示",
                                "ID: " + shortId(entry.assetId()) + " / " + when,
                                HubPanelView.TONE_INFO,
                                "show_asset_" + i));
            }
        }

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (withRecheckNotice) {
            notice =
                    up
                            ? "MediaGateway への接続を確認しました (UP)"
                            : "MediaGateway に接続できませんでした (" + gatewayState + ")";
            noticeTone = up ? HubPanelView.TONE_OK : HubPanelView.TONE_DANGER;
        }

        String subtitle =
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ")
                        + "MediaGateway 疎通と公開配信設定";
        return new HubPanelView(
                ENTRY_ID,
                "メディア機能ステータス",
                subtitle,
                gatewayState,
                gatewayTone,
                metrics,
                List.of(
                        new HubPanelView.Section("Gateway・配信情報", rows),
                        new HubPanelView.Section("直近の登録済みアセット（クリックで表示）", assetRows)),
                List.of(new HubPanelView.Action(ACTION_RECHECK, "接続を再確認", HubPanelView.STYLE_PRIMARY, true)),
                notice,
                noticeTone,
                false);
    }

    static HubPanelView buildOpView(
            Optional<String> healthOpt,
            int notedAssets,
            String publicGatewayUrl,
            String mediaConfigUrl,
            boolean confirmingSession,
            boolean canIssueSession) {
        String rawHealth = healthOpt == null ? null : healthOpt.orElse(null);
        boolean up = "UP".equals(rawHealth);
        String gatewayState = up ? "UP" : (rawHealth != null && !rawHealth.isBlank() ? rawHealth : "DOWN");
        String gatewayTone = up ? HubPanelView.TONE_OK : HubPanelView.TONE_DANGER;
        Optional<String> safeOrigin = GatewayOrigin.accept(publicGatewayUrl);
        boolean publicReachable =
                safeOrigin.isPresent() && PublicGatewayUrlValidator.isSafePublicGatewayUrl(safeOrigin.get());
        String configStatus =
                mediaConfigUrl == null || mediaConfigUrl.isBlank()
                        ? "無効"
                        : (publicReachable ? "公開配信中" : "ローカル配信");

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("Gateway", gatewayState, gatewayTone),
                        new HubPanelView.Metric("登録アセット", Math.max(0, notedAssets) + "件", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("設定配信", configStatus, publicReachable ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "公開Gateway URL",
                                safeOrigin.orElse("未設定"),
                                "クライアントへの設定配信先オリジン",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "アップロードセッション発行",
                                canIssueSession ? "許可済み (fugu.media.session)" : "権限なし",
                                "発行されたトークンはサーバー内のファイル保存＆クリップボードコピー案内で通知されます",
                                canIssueSession ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Action> actions =
                confirmingSession
                        ? List.of(
                                new HubPanelView.Action(
                                        ACTION_CONFIRM_SESSION,
                                        "確定: セッション発行",
                                        HubPanelView.STYLE_DANGER,
                                        canIssueSession),
                                new HubPanelView.Action(
                                        ACTION_CANCEL_OP, "キャンセル", HubPanelView.STYLE_SECONDARY, true))
                        : List.of(
                                new HubPanelView.Action(
                                        ACTION_RECHECK, "疎通を再確認", HubPanelView.STYLE_SECONDARY, true),
                                new HubPanelView.Action(
                                        ACTION_REQ_SESSION,
                                        "アップロードセッション発行",
                                        HubPanelView.STYLE_PRIMARY,
                                        canIssueSession));

        return new HubPanelView(
                OP_ENTRY_ID,
                "【OP専用】メディアセッション管理",
                "MediaGatewayアップロードセッション発行と管理情報",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("メディア管理統計", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private void runOnMain(Runnable task) {
        if (plugin == null || Bukkit.getServer() == null || !plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (RuntimeException ignored) {
            // Plugin disabled or server shutting down.
        }
    }

    private <T> CompletableFuture<T> runOnMainFuture(Supplier<T> supplier) {
        if (plugin != null && Bukkit.getServer() != null && !plugin.isEnabled()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Plugin disabled"));
        }
        try {
            if (isPrimaryThread.getAsBoolean()) {
                return CompletableFuture.completedFuture(supplier.get());
            }
        } catch (RuntimeException ex) {
            return CompletableFuture.failedFuture(ex);
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            mainRunner.accept(
                    () -> {
                        try {
                            future.complete(supplier.get());
                        } catch (RuntimeException ex) {
                            future.completeExceptionally(ex);
                        }
                    });
        } catch (RuntimeException ex) {
            future.completeExceptionally(ex);
        }
        return future;
    }

    private static HubPanelView errorView(String entryId, String headline, Throwable ex) {
        Throwable cause = ex;
        while (cause != null
                && cause.getCause() != null
                && cause instanceof CompletionException) {
            cause = cause.getCause();
        }
        String detail =
                cause == null || cause.getMessage() == null || cause.getMessage().isBlank()
                        ? "再試行してください。"
                        : cause.getMessage();
        String safeEntryId = OP_ENTRY_ID.equals(entryId) ? OP_ENTRY_ID : ENTRY_ID;
        String title =
                OP_ENTRY_ID.equals(safeEntryId) ? "【OP専用】メディアセッション管理" : "メディア機能ステータス";
        return HubPanelView.message(
                safeEntryId,
                title,
                "",
                "エラー",
                HubPanelView.TONE_DANGER,
                "エラー",
                headline,
                detail,
                "");
    }

    private static int parseIndexSuffix(String actionId, String prefix) {
        if (actionId == null || !actionId.startsWith(prefix)) {
            return -1;
        }
        try {
            return Integer.parseInt(actionId.substring(prefix.length()));
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private static <V> void putBounded(Map<UUID, V> map, UUID key, V value) {
        if (map.size() > MAX_TRACKED_PLAYERS && !map.containsKey(key)) {
            map.clear();
        }
        map.put(key, value);
    }

    private static String shortId(String id) {
        if (id == null || id.isBlank()) {
            return "-";
        }
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    private static Access bukkitAccess(UUID playerId) {
        if (Bukkit.getServer() == null) {
            return Access.OFFLINE;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return Access.OFFLINE;
        }
        return player.hasPermission(PERMISSION) ? Access.ALLOWED : Access.DENIED;
    }

    private static Access bukkitOpAccess(UUID playerId) {
        if (Bukkit.getServer() == null) {
            return Access.OFFLINE;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null || !player.isOnline()) {
            return Access.OFFLINE;
        }
        return (player.hasPermission(PERM_SESSION) || player.hasPermission(PERM_ADMIN))
                ? Access.ALLOWED
                : Access.DENIED;
    }

    private static boolean bukkitHasSessionPerm(UUID playerId) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Player player = Bukkit.getPlayer(playerId);
        return player != null
                && player.isOnline()
                && (player.hasPermission(PERM_SESSION) || player.isOp());
    }
}
