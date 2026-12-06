package dev.fugu.playerux;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Inline companion panel provider for {@code deathcoords}, {@code rtp}, and {@code mirror}.
 *
 * <p>Note: {@code pet} is intentionally excluded so B-169 Pet Reborn's dedicated Companion UI
 * handles {@code /pet}.
 */
public final class PlayerUxHubPanelProvider implements HubPanelProvider {
    public static final String ENTRY_DEATHCOORDS = "deathcoords";
    public static final String ENTRY_RTP = "rtp";
    public static final String ENTRY_MIRROR = "mirror";

    public static final String PERM_DEATHCOORDS = "fugu.deathcoords.use";
    public static final String PERM_DEATHKEEP = "fugu.deathkeep.use";
    public static final String PERM_RTP = "fugu.rtp.use";
    public static final String PERM_MIRROR = "fugu.mirror.use";

    private static final Set<String> SUPPORTED =
            Set.of(ENTRY_DEATHCOORDS, ENTRY_RTP, ENTRY_MIRROR);

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    record RtpSnapshot(
            long costMinor,
            long balanceMinor,
            long cooldownRemainingMs,
            boolean overworld,
            String worldDisplay,
            boolean inCombat,
            boolean raidBlocked,
            int minRadius,
            int maxRadius) {}

    record MirrorSnapshot(
            long costMinor,
            long balanceMinor,
            long cooldownRemainingMs,
            long castMs,
            boolean hasRespawnLocation,
            String destWorldDisplay,
            int destX,
            int destY,
            int destZ,
            boolean inCombat,
            boolean raidBlocked) {}

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        Access checkAccess(UUID playerId, String permission);

        String playerWorldName(UUID playerId);

        Location playerLocation(UUID playerId);

        List<DeathLocationStore.Entry> recentDeaths(UUID playerId);

        void sendDeathCopyLine(
                UUID playerId, int index, DeathLocationStore.Entry entry, long nowMs);

        boolean openDeathKeep(UUID playerId);

        RtpSnapshot captureRtp(UUID playerId);

        void executeRtp(UUID playerId);

        MirrorSnapshot captureMirror(UUID playerId);

        void executeMirror(UUID playerId);

        String formatCoin(long minor);
    }

    private final RuntimePort runtime;

    public PlayerUxHubPanelProvider(
            FuguPlayerUxPlugin plugin,
            DeathLocationStore deathLocations,
            DeathEscrowStore deathEscrowStore,
            DeathKeepGui deathKeepGui) {
        this(new BukkitRuntimePort(plugin, deathLocations, deathEscrowStore, deathKeepGui));
    }

    PlayerUxHubPanelProvider(RuntimePort runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, request.entryId(), () -> future.complete(handleOnMain(request, false)));
        return future;
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, request.entryId(), () -> future.complete(handleOnMain(request, true)));
        return future;
    }

    private void runOnMain(
            CompletableFuture<HubPanelView> future, String entryId, Runnable task) {
        try {
            if (!runtime.isEnabled()) {
                future.complete(stoppedView(entryId));
                return;
            }
            Runnable guarded =
                    () -> {
                        try {
                            task.run();
                        } catch (Throwable t) {
                            future.complete(stoppedView(entryId));
                        }
                    };
            if (runtime.isPrimaryThread()) {
                guarded.run();
                return;
            }
            runtime.scheduleSync(guarded);
        } catch (Throwable t) {
            future.complete(stoppedView(entryId));
        }
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        String entryId = request.entryId();
        if (!SUPPORTED.contains(entryId)) {
            return HubPanelView.message(
                    entryId,
                    "未対応パネル",
                    "",
                    "未対応",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "項目",
                    entryId,
                    "未対応のパネル項目です");
        }
        String perm = permissionFor(entryId);
        Access access = runtime.checkAccess(request.playerId(), perm);
        if (access == Access.OFFLINE) {
            return offlineView(entryId);
        }
        if (access == Access.DENIED) {
            return permissionDeniedView(entryId, perm);
        }
        return switch (entryId) {
            case ENTRY_DEATHCOORDS -> handleDeathCoords(request, isAction);
            case ENTRY_RTP -> handleRtp(request, isAction);
            case ENTRY_MIRROR -> handleMirror(request, isAction);
            default -> offlineView(entryId);
        };
    }

    private HubPanelView handleDeathCoords(HubPanelRequest request, boolean isAction) {
        UUID playerId = request.playerId();
        List<DeathLocationStore.Entry> recent = runtime.recentDeaths(playerId);
        long now = System.currentTimeMillis();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            String actionId = request.actionId();
            if ("open_deathkeep".equals(actionId)) {
                Access deathKeepAccess = runtime.checkAccess(playerId, PERM_DEATHKEEP);
                if (deathKeepAccess == Access.OFFLINE) {
                    return offlineView(ENTRY_DEATHCOORDS);
                }
                if (deathKeepAccess == Access.DENIED) {
                    notice = "デスキープを利用する権限がありません (" + PERM_DEATHKEEP + ")";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else {
                    boolean opened = runtime.openDeathKeep(playerId);
                    notice =
                            opened
                                    ? "デスキープ画面を開きました"
                                    : "未処理の死亡品保管（デスキープ）がありません";
                    noticeTone = opened ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                }
            } else if (actionId.startsWith("copy_")) {
                Integer idx = parseTrailingIndex(actionId, "copy_", DeathLocationStore.MAX_RECENT);
                if (idx != null && idx < recent.size()) {
                    runtime.sendDeathCopyLine(playerId, idx, recent.get(idx), now);
                    notice =
                            "#"
                                    + (idx + 1)
                                    + " の死亡座標をチャットへ送信しました（クリックでコピー可）";
                    noticeTone = HubPanelView.TONE_OK;
                } else {
                    notice = "対象の死亡記録が見つかりません";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("refresh".equals(actionId)) {
                notice = "最新の死亡座標を読み込みました";
            } else {
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }
        return buildDeathCoordsView(
                request.playerName(),
                runtime.playerWorldName(playerId),
                runtime.playerLocation(playerId),
                recent,
                now,
                notice,
                noticeTone);
    }

    static HubPanelView buildDeathCoordsView(
            String playerName,
            String playerWorldName,
            Location playerLoc,
            List<DeathLocationStore.Entry> recent,
            long nowMs,
            String notice,
            String noticeTone) {
        List<DeathLocationStore.Entry> list = recent == null ? List.of() : recent;
        String latestText =
                list.isEmpty()
                        ? "なし"
                        : list.get(0).displayName()
                                + " ("
                                + Math.round(list.get(0).x())
                                + ", "
                                + Math.round(list.get(0).y())
                                + ", "
                                + Math.round(list.get(0).z())
                                + ")";
        String currentLocText =
                playerLoc == null
                        ? "-"
                        : String.format(
                                Locale.ROOT,
                                "%d, %d, %d",
                                playerLoc.getBlockX(),
                                playerLoc.getBlockY(),
                                playerLoc.getBlockZ());

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "直近記録数",
                                list.size() + " / " + DeathLocationStore.MAX_RECENT,
                                list.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "最新死亡場所",
                                latestText,
                                list.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("現在座標", currentLocText, HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (list.isEmpty()) {
            rows.add(
                    new HubPanelView.Row(
                            "履歴なし",
                            "記録なし",
                            "まだ死亡座標の履歴がありません",
                            HubPanelView.TONE_INFO));
        } else {
            int count = Math.min(DeathLocationStore.MAX_RECENT, list.size());
            for (int i = 0; i < count; i++) {
                DeathLocationStore.Entry e = list.get(i);
                String coords =
                        DeathCoordMessages.formatLine(e.displayName(), e.x(), e.y(), e.z());
                String dist = formatDistance(playerWorldName, playerLoc, e);
                String ago = DeathCoordMessages.relativeAgo(nowMs - e.diedAtMs());
                rows.add(
                        new HubPanelView.Row(
                                "#" + (i + 1) + " " + coords,
                                dist + " ・ " + ago,
                                "クリックでチャットへコピーリンク送信",
                                i == 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO,
                                "copy_" + i));
            }
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                "open_deathkeep", "デスキープを開く", HubPanelView.STYLE_PRIMARY, true),
                        new HubPanelView.Action(
                                "refresh", "更新", HubPanelView.STYLE_SECONDARY, true));

        String subtitle =
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ")
                        + "直近5件の死亡座標";
        return new HubPanelView(
                ENTRY_DEATHCOORDS,
                "死亡座標",
                subtitle,
                list.isEmpty() ? "記録なし" : list.size() + "件記録",
                list.isEmpty() ? HubPanelView.TONE_INFO : HubPanelView.TONE_OK,
                metrics,
                List.of(new HubPanelView.Section("直近の死亡履歴（クリックでチャット送信）", rows)),
                actions,
                notice,
                noticeTone,
                false);
    }

    private HubPanelView handleRtp(HubPanelRequest request, boolean isAction) {
        UUID playerId = request.playerId();
        RtpSnapshot snap = runtime.captureRtp(playerId);
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;
        if (isAction && request.hasAction()) {
            if ("exec_rtp".equals(request.actionId())) {
                if (snap.raidBlocked()) {
                    notice = "レイド中はランダムTPできません";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else if (snap.inCombat()) {
                    notice = "戦闘中はランダムTPできません";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else if (!snap.overworld()) {
                    notice = "オーバーワールドでのみ実行できます";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (snap.cooldownRemainingMs() > 0L) {
                    notice =
                            "クールダウン中です（残り "
                                    + formatSeconds(snap.cooldownRemainingMs())
                                    + "）";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (snap.balanceMinor() >= 0L && snap.balanceMinor() < snap.costMinor()) {
                    notice = "残高不足です（必要: " + runtime.formatCoin(snap.costMinor()) + "）";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else {
                    runtime.executeRtp(playerId);
                    snap = runtime.captureRtp(playerId);
                    refreshDashboard = true;
                    notice = "ランダムTPを実行しました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("refresh".equals(request.actionId())) {
                notice = "最新の状態を確認しました";
            } else {
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }
        return buildRtpView(
                request.playerName(),
                snap,
                runtime::formatCoin,
                notice,
                noticeTone,
                refreshDashboard);
    }

    static HubPanelView buildRtpView(
            String playerName,
            RtpSnapshot snap,
            java.util.function.LongFunction<String> coinFormatter,
            String notice,
            String noticeTone) {
        return buildRtpView(playerName, snap, coinFormatter, notice, noticeTone, false);
    }

    static HubPanelView buildRtpView(
            String playerName,
            RtpSnapshot snap,
            java.util.function.LongFunction<String> coinFormatter,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        boolean affordable = snap.balanceMinor() < 0L || snap.balanceMinor() >= snap.costMinor();
        boolean ready =
                !snap.raidBlocked()
                        && !snap.inCombat()
                        && snap.overworld()
                        && snap.cooldownRemainingMs() <= 0L
                        && affordable;
        String cdText =
                snap.cooldownRemainingMs() > 0L
                        ? formatSeconds(snap.cooldownRemainingMs())
                        : "利用可能";
        String balText =
                snap.balanceMinor() < 0L
                        ? "確認中/不明"
                        : coinFormatter.apply(snap.balanceMinor()) + " コイン";
        String costText = coinFormatter.apply(snap.costMinor()) + " コイン";

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("費用", costText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "現在残高",
                                balText,
                                affordable ? HubPanelView.TONE_OK : HubPanelView.TONE_DANGER),
                        new HubPanelView.Metric(
                                "クールダウン",
                                cdText,
                                snap.cooldownRemainingMs() > 0L
                                        ? HubPanelView.TONE_WARN
                                        : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "対象ワールド",
                                snap.overworld()
                                        ? "オーバーワールド (可)"
                                        : snap.worldDisplay() + " (不可)",
                                snap.overworld() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "検索半径",
                                snap.minRadius() + "m 〜 " + snap.maxRadius() + "m",
                                "危険ブロックを避けて安全な地点を検索します",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "状態チェック",
                                ready ? "実行可能" : blockReason(snap, affordable),
                                "下の『ランダムTPを実行』ボタンを押すまで課金されません",
                                ready ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                "exec_rtp", "ランダムTPを実行", HubPanelView.STYLE_PRIMARY, ready),
                        new HubPanelView.Action(
                                "refresh", "再確認", HubPanelView.STYLE_SECONDARY, true));

        String subtitle =
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ")
                        + "ランダムTP 確認";
        return new HubPanelView(
                ENTRY_RTP,
                "ランダムTP",
                subtitle,
                ready ? "実行可能" : "実行不可",
                ready ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("テレポート条件・費用確認", rows)),
                actions,
                notice,
                noticeTone,
                refreshDashboard);
    }

    private HubPanelView handleMirror(HubPanelRequest request, boolean isAction) {
        UUID playerId = request.playerId();
        MirrorSnapshot snap = runtime.captureMirror(playerId);
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        boolean refreshDashboard = false;
        if (isAction && request.hasAction()) {
            if ("exec_mirror".equals(request.actionId())) {
                if (snap.raidBlocked()) {
                    notice = "レイド中は魔法の鏡を使えません";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else if (snap.inCombat()) {
                    notice = "戦闘中は魔法の鏡を使えません";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else if (snap.cooldownRemainingMs() > 0L) {
                    notice =
                            "クールダウン中です（残り "
                                    + formatSeconds(snap.cooldownRemainingMs())
                                    + "）";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (snap.balanceMinor() >= 0L && snap.balanceMinor() < snap.costMinor()) {
                    notice = "残高不足です（必要: " + runtime.formatCoin(snap.costMinor()) + "）";
                    noticeTone = HubPanelView.TONE_DANGER;
                } else {
                    runtime.executeMirror(playerId);
                    snap = runtime.captureMirror(playerId);
                    refreshDashboard = true;
                    notice =
                            "魔法の鏡の詠唱を開始しました（"
                                    + formatCastSeconds(snap.castMs())
                                    + "秒間動かないでください）";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("refresh".equals(request.actionId())) {
                notice = "最新の状態を確認しました";
            } else {
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }
        return buildMirrorView(
                request.playerName(),
                snap,
                runtime::formatCoin,
                notice,
                noticeTone,
                refreshDashboard);
    }

    static HubPanelView buildMirrorView(
            String playerName,
            MirrorSnapshot snap,
            java.util.function.LongFunction<String> coinFormatter,
            String notice,
            String noticeTone) {
        return buildMirrorView(playerName, snap, coinFormatter, notice, noticeTone, false);
    }

    static HubPanelView buildMirrorView(
            String playerName,
            MirrorSnapshot snap,
            java.util.function.LongFunction<String> coinFormatter,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        boolean affordable = snap.balanceMinor() < 0L || snap.balanceMinor() >= snap.costMinor();
        boolean ready =
                !snap.raidBlocked()
                        && !snap.inCombat()
                        && snap.cooldownRemainingMs() <= 0L
                        && affordable;
        String cdText =
                snap.cooldownRemainingMs() > 0L
                        ? formatSeconds(snap.cooldownRemainingMs())
                        : "利用可能";
        String balText =
                snap.balanceMinor() < 0L
                        ? "確認中/不明"
                        : coinFormatter.apply(snap.balanceMinor()) + " コイン";
        String costText = coinFormatter.apply(snap.costMinor()) + " コイン";
        String destKind = snap.hasRespawnLocation() ? "ベッド / リスポーンアンカー" : "ワールドスポーン";
        String destCoord =
                snap.destWorldDisplay()
                        + " ("
                        + snap.destX()
                        + ", "
                        + snap.destY()
                        + ", "
                        + snap.destZ()
                        + ")";

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("費用", costText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "現在残高",
                                balText,
                                affordable ? HubPanelView.TONE_OK : HubPanelView.TONE_DANGER),
                        new HubPanelView.Metric(
                                "クールダウン",
                                cdText,
                                snap.cooldownRemainingMs() > 0L
                                        ? HubPanelView.TONE_WARN
                                        : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "詠唱時間",
                                formatCastSeconds(snap.castMs()) + "秒",
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row("帰還先種別", destKind, destCoord, HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "状態チェック",
                                ready ? "実行可能" : mirrorBlockReason(snap, affordable),
                                "詠唱中に移動するとキャンセルされ課金されません",
                                ready ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                "exec_mirror", "魔法の鏡で帰還", HubPanelView.STYLE_PRIMARY, ready),
                        new HubPanelView.Action(
                                "refresh", "再確認", HubPanelView.STYLE_SECONDARY, true));

        String subtitle =
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ")
                        + "魔法の鏡 確認";
        return new HubPanelView(
                ENTRY_MIRROR,
                "魔法の鏡",
                subtitle,
                ready ? "帰還可能" : "使用不可",
                ready ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("帰還先・費用確認", rows)),
                actions,
                notice,
                noticeTone,
                refreshDashboard);
    }

    private static String blockReason(RtpSnapshot snap, boolean affordable) {
        if (snap.raidBlocked()) {
            return "レイド中は利用不可";
        }
        if (snap.inCombat()) {
            return "戦闘中は利用不可";
        }
        if (!snap.overworld()) {
            return "オーバーワールドでのみ利用可";
        }
        if (snap.cooldownRemainingMs() > 0L) {
            return "クールダウン中 (残り " + formatSeconds(snap.cooldownRemainingMs()) + ")";
        }
        if (!affordable) {
            return "残高不足";
        }
        return "条件確認";
    }

    private static String mirrorBlockReason(MirrorSnapshot snap, boolean affordable) {
        if (snap.raidBlocked()) {
            return "レイド中は利用不可";
        }
        if (snap.inCombat()) {
            return "戦闘中は利用不可";
        }
        if (snap.cooldownRemainingMs() > 0L) {
            return "クールダウン中 (残り " + formatSeconds(snap.cooldownRemainingMs()) + ")";
        }
        if (!affordable) {
            return "残高不足";
        }
        return "条件確認";
    }

    private static String formatSeconds(long ms) {
        long sec = Math.max(1L, (ms + 999L) / 1000L);
        if (sec >= 60L) {
            return (sec / 60L) + "分" + (sec % 60L) + "秒";
        }
        return sec + "秒";
    }

    private static String formatCastSeconds(long castMs) {
        return String.format(Locale.ROOT, "%.1f", Math.max(0L, castMs) / 1000.0d);
    }

    private static String formatDistance(
            String playerWorld, Location playerLoc, DeathLocationStore.Entry entry) {
        if (playerLoc == null || playerWorld == null || !playerWorld.equals(entry.worldName())) {
            return "別ワールド";
        }
        double dx = playerLoc.getX() - entry.x();
        double dy = playerLoc.getY() - entry.y();
        double dz = playerLoc.getZ() - entry.z();
        long dist = Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
        return dist + "m";
    }

    private static Integer parseTrailingIndex(String actionId, String prefix, int maxExclusive) {
        if (actionId == null || !actionId.startsWith(prefix)) {
            return null;
        }
        try {
            int idx = Integer.parseInt(actionId.substring(prefix.length()));
            return (idx >= 0 && idx < maxExclusive) ? idx : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String permissionFor(String entryId) {
        return switch (entryId) {
            case ENTRY_DEATHCOORDS -> PERM_DEATHCOORDS;
            case ENTRY_RTP -> PERM_RTP;
            case ENTRY_MIRROR -> PERM_MIRROR;
            default -> "";
        };
    }

    private static String titleFor(String entryId) {
        return switch (entryId) {
            case ENTRY_DEATHCOORDS -> "死亡座標";
            case ENTRY_RTP -> "ランダムTP";
            case ENTRY_MIRROR -> "魔法の鏡";
            default -> "プレイヤー機能";
        };
    }

    static HubPanelView permissionDeniedView(String entryId, String permission) {
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                "",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス制限",
                "権限不足",
                permission,
                "この項目を利用する権限がありません");
    }

    static HubPanelView offlineView(String entryId) {
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                "",
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "プレイヤー",
                "オフライン",
                "オンライン時に再度開いてください");
    }

    static long safeBalanceMinor(java.util.function.Supplier<Optional<Long>> lookup) {
        if (lookup == null) {
            return -1L;
        }
        try {
            Optional<Long> result = lookup.get();
            return result == null ? -1L : result.orElse(-1L);
        } catch (Throwable t) {
            return -1L;
        }
    }

    static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "プラグイン",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    /**
     * Fail-closed raid guard: blocks RTP / Magic Mirror when the player is in the raid world or
     * is an active FuguRaid participant.
     */
    static boolean isRaidBlocked(Player player) {
        if (player == null) {
            return false;
        }
        String worldName = player.getWorld() == null ? null : player.getWorld().getName();
        String raidWorld = "fugu_raid";
        if (Bukkit.getServer() == null) {
            return raidWorld.equals(worldName);
        }
        Plugin raidPlugin;
        try {
            var pm = Bukkit.getPluginManager();
            raidPlugin = pm == null ? null : pm.getPlugin("FuguRaid");
        } catch (Throwable ex) {
            return raidWorld.equals(worldName);
        }
        if (raidPlugin == null || !raidPlugin.isEnabled()) {
            return raidWorld.equals(worldName);
        }
        try {
            var config = raidPlugin.getConfig();
            if (config != null) {
                String configured = config.getString("raid.world", "fugu_raid");
                if (configured != null && !configured.isBlank()) {
                    raidWorld = configured;
                }
            }
        } catch (Throwable ex) {
            return true;
        }
        if (raidWorld.equals(worldName)) {
            return true;
        }
        UUID playerId = player.getUniqueId();
        if (playerId == null) {
            return true;
        }
        try {
            Object active =
                    raidPlugin
                            .getClass()
                            .getMethod("isActiveRaidParticipant", UUID.class)
                            .invoke(raidPlugin, playerId);
            if (!(active instanceof Boolean result)) {
                return true;
            }
            return result;
        } catch (Throwable ex) {
            return true;
        }
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final FuguPlayerUxPlugin plugin;
        private final DeathLocationStore deathLocations;
        private final DeathEscrowStore deathEscrowStore;
        private final DeathKeepGui deathKeepGui;

        private BukkitRuntimePort(
                FuguPlayerUxPlugin plugin,
                DeathLocationStore deathLocations,
                DeathEscrowStore deathEscrowStore,
                DeathKeepGui deathKeepGui) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
            this.deathLocations = Objects.requireNonNull(deathLocations, "deathLocations");
            this.deathEscrowStore = deathEscrowStore;
            this.deathKeepGui = deathKeepGui;
        }

        @Override
        public boolean isEnabled() {
            return plugin.isEnabled();
        }

        @Override
        public boolean isPrimaryThread() {
            return Bukkit.isPrimaryThread();
        }

        @Override
        public void scheduleSync(Runnable task) {
            Bukkit.getScheduler().runTask(plugin, task);
        }

        @Override
        public Access checkAccess(UUID playerId, String permission) {
            if (Bukkit.getServer() == null) {
                return Access.OFFLINE;
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return Access.OFFLINE;
            }
            if (permission != null && !permission.isEmpty() && !player.hasPermission(permission)) {
                return Access.DENIED;
            }
            return Access.ALLOWED;
        }

        @Override
        public String playerWorldName(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player == null || player.getWorld() == null ? null : player.getWorld().getName();
        }

        @Override
        public Location playerLocation(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player == null ? null : player.getLocation();
        }

        @Override
        public List<DeathLocationStore.Entry> recentDeaths(UUID playerId) {
            return deathLocations.recent(playerId);
        }

        @Override
        public void sendDeathCopyLine(
                UUID playerId, int index, DeathLocationStore.Entry entry, long nowMs) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                player.sendMessage(DeathCoordMessages.recentLine(index + 1, entry, nowMs));
            }
        }

        @Override
        public boolean openDeathKeep(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null
                    || !player.isOnline()
                    || !player.hasPermission(PERM_DEATHKEEP)
                    || deathKeepGui == null
                    || deathEscrowStore == null) {
                return false;
            }
            Optional<DeathEscrow> escrow = deathEscrowStore.openFor(playerId);
            if (escrow.isPresent()) {
                deathKeepGui.open(player, escrow.get());
                return true;
            }
            return false;
        }

        @Override
        public RtpSnapshot captureRtp(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            long cost = plugin.getConfig().getLong("rtp-cost-minor", 250_000L);
            int minR = plugin.getConfig().getInt("rtp-min-radius", 500);
            int maxR = plugin.getConfig().getInt("rtp-max-radius", 3000);
            long balance = safeBalanceMinor(() -> plugin.economy().balanceMinor(playerId));
            long now = System.currentTimeMillis();
            Long until = plugin.rtpCooldownUntil().get(playerId);
            long rem = until == null ? 0L : Math.max(0L, until - now);
            World world = player == null ? null : player.getWorld();
            boolean overworld = world != null && world.getEnvironment() == World.Environment.NORMAL;
            String worldDisplay =
                    world == null ? "-" : DeathCoordMessages.worldDisplayName(world);
            return new RtpSnapshot(
                    cost,
                    balance,
                    rem,
                    overworld,
                    worldDisplay,
                    plugin.inCombat(playerId),
                    isRaidBlocked(player),
                    minR,
                    maxR);
        }

        @Override
        public void executeRtp(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                RtpService.run(plugin, player);
            }
        }

        @Override
        public MirrorSnapshot captureMirror(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            long cost = plugin.getConfig().getLong("mirror-cost-minor", 150_000L);
            long castMs = plugin.getConfig().getLong("mirror-cast-ms", 3000L);
            long balance = safeBalanceMinor(() -> plugin.economy().balanceMinor(playerId));
            long now = System.currentTimeMillis();
            Long until = plugin.mirrorCooldownUntil().get(playerId);
            long rem = until == null ? 0L : Math.max(0L, until - now);
            boolean hasRespawn =
                    player != null
                            && player.getRespawnLocation() != null
                            && player.getRespawnLocation().getWorld() != null;
            Location dest = player == null ? null : MirrorService.resolveHome(player);
            String destWorld =
                    dest != null && dest.getWorld() != null
                            ? DeathCoordMessages.worldDisplayName(dest.getWorld())
                            : "Overworld";
            return new MirrorSnapshot(
                    cost,
                    balance,
                    rem,
                    castMs,
                    hasRespawn,
                    destWorld,
                    dest == null ? 0 : dest.getBlockX(),
                    dest == null ? 64 : dest.getBlockY(),
                    dest == null ? 0 : dest.getBlockZ(),
                    plugin.inCombat(playerId),
                    isRaidBlocked(player));
        }

        @Override
        public void executeMirror(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline()) {
                MirrorService.run(plugin, player);
            }
        }

        @Override
        public String formatCoin(long minor) {
            return CoinText.format(plugin, minor);
        }
    }
}
