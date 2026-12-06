package dev.fugu.discord.hub;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.discord.hub.chat.ChatSoundService;
import dev.fugu.discord.hub.summary.ChatSummaryService;
import dev.fugu.discord.hub.summary.SummaryCoordinator;
import dev.fugu.discord.hub.summary.SummaryLimits;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** B-137 inline panel provider for {@code chatsound} and {@code matome}. */
public final class DiscordHubPanelProvider implements HubPanelProvider {
    public static final String ENTRY_CHATSOUND = "chatsound";
    public static final String ENTRY_MATOME = "matome";
    public static final String PERM_CHATSOUND = "fugu.chatsound.toggle";
    public static final String PERM_MATOME = "fugu.matome.use";

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    private final ChatSoundService chatSound;
    private final SummaryCoordinator summaryCoordinator;
    private final BiFunction<UUID, String, Access> accessCheck;

    public DiscordHubPanelProvider(
            ChatSoundService chatSound, SummaryCoordinator summaryCoordinator) {
        this(chatSound, summaryCoordinator, DiscordHubPanelProvider::bukkitAccess);
    }

    DiscordHubPanelProvider(
            ChatSoundService chatSound,
            SummaryCoordinator summaryCoordinator,
            BiFunction<UUID, String, Access> accessCheck) {
        this.chatSound = chatSound;
        this.summaryCoordinator = summaryCoordinator;
        this.accessCheck = Objects.requireNonNull(accessCheck, "accessCheck");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return Set.of(ENTRY_CHATSOUND, ENTRY_MATOME);
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return switch (request.entryId()) {
            case ENTRY_CHATSOUND -> CompletableFuture.completedFuture(inspectChatSound(request, "", HubPanelView.TONE_INFO));
            case ENTRY_MATOME -> CompletableFuture.completedFuture(inspectMatome(request, "", HubPanelView.TONE_INFO));
            default -> CompletableFuture.completedFuture(
                    HubPanelView.message(
                            request.entryId(),
                            "Discord Hub",
                            "",
                            "未対応",
                            HubPanelView.TONE_WARN,
                            "エラー",
                            "項目",
                            request.entryId(),
                            "未対応のパネル項目です"));
        };
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return switch (request.entryId()) {
            case ENTRY_CHATSOUND -> CompletableFuture.completedFuture(actChatSound(request));
            case ENTRY_MATOME -> actMatome(request);
            default -> inspect(request);
        };
    }

    private HubPanelView inspectChatSound(HubPanelRequest request, String notice, String noticeTone) {
        HubPanelView gate = gateView(request.playerId(), ENTRY_CHATSOUND, "チャット通知音", PERM_CHATSOUND);
        if (gate != null) {
            return gate;
        }
        if (chatSound == null) {
            return HubPanelView.message(
                    ENTRY_CHATSOUND,
                    "チャット通知音",
                    "ChatSound",
                    "無効",
                    HubPanelView.TONE_WARN,
                    "通知設定",
                    "状態",
                    "利用不可",
                    "チャット通知音サービスが初期化されていません");
        }
        UUID playerId = request.playerId();
        ChatSoundService.Mode current = chatSound.mode(playerId);
        ChatSoundService.Mode def = chatSound.defaultMode();

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "現在の通知モード",
                                modeShortLabel(current),
                                current == ChatSoundService.Mode.OFF ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "サーバー既定",
                                modeShortLabel(def),
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows =
                List.of(
                        modeRow(ChatSoundService.Mode.OFF, "OFF", "すべてのチャット着信音を鳴らしません", current),
                        modeRow(ChatSoundService.Mode.DISCORD, "Discord", "Discord からのチャット受信時のみ通知音を鳴らします", current),
                        modeRow(ChatSoundService.Mode.MINECRAFT, "MCのみ", "Minecraft 内のチャット受信時のみ通知音を鳴らします", current),
                        modeRow(ChatSoundService.Mode.BOTH, "両方", "Minecraft と Discord 両方のチャットで通知音を鳴らします", current));

        List<HubPanelView.Action> actions =
                List.of(
                        modeAction("mode_off", "OFF", current == ChatSoundService.Mode.OFF),
                        modeAction("mode_discord", "Discord", current == ChatSoundService.Mode.DISCORD),
                        modeAction("mode_minecraft", "MCのみ", current == ChatSoundService.Mode.MINECRAFT),
                        modeAction("mode_both", "両方", current == ChatSoundService.Mode.BOTH));

        String subtitle =
                (request.playerName().isBlank() ? "" : request.playerName() + " ・ ")
                        + "チャット着信音の受信範囲を切り替えます";
        return new HubPanelView(
                ENTRY_CHATSOUND,
                "チャット通知音",
                subtitle,
                modeShortLabel(current),
                current == ChatSoundService.Mode.OFF ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK,
                metrics,
                List.of(new HubPanelView.Section("通知モード一覧", rows)),
                actions,
                notice,
                noticeTone,
                false);
    }

    private HubPanelView actChatSound(HubPanelRequest request) {
        HubPanelView gate = gateView(request.playerId(), ENTRY_CHATSOUND, "チャット通知音", PERM_CHATSOUND);
        if (gate != null) {
            return gate;
        }
        if (chatSound == null) {
            return inspectChatSound(request, "チャット通知音は使えません", HubPanelView.TONE_WARN);
        }
        ChatSoundService.Mode next = parseChatSoundAction(request.actionId());
        if (next == null) {
            return inspectChatSound(request, "不明な操作です", HubPanelView.TONE_WARN);
        }
        chatSound.setMode(request.playerId(), next);
        return inspectChatSound(
                request,
                "チャット通知音を " + modeShortLabel(next) + " に変更しました",
                HubPanelView.TONE_OK);
    }

    private static HubPanelView.Row modeRow(
            ChatSoundService.Mode mode, String label, String desc, ChatSoundService.Mode current) {
        boolean active = mode == current;
        return new HubPanelView.Row(
                label,
                active ? "選択中" : "切替可能",
                desc,
                active ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO);
    }

    private static HubPanelView.Action modeAction(String id, String label, boolean active) {
        return new HubPanelView.Action(
                id,
                label,
                active ? HubPanelView.STYLE_PRIMARY : HubPanelView.STYLE_SECONDARY,
                !active);
    }

    private static ChatSoundService.Mode parseChatSoundAction(String actionId) {
        if (actionId == null) {
            return null;
        }
        return switch (actionId) {
            case "mode_off" -> ChatSoundService.Mode.OFF;
            case "mode_discord" -> ChatSoundService.Mode.DISCORD;
            case "mode_minecraft" -> ChatSoundService.Mode.MINECRAFT;
            case "mode_both" -> ChatSoundService.Mode.BOTH;
            default -> null;
        };
    }

    private static String modeShortLabel(ChatSoundService.Mode mode) {
        return switch (mode) {
            case OFF -> "OFF";
            case DISCORD -> "Discord";
            case MINECRAFT -> "MCのみ";
            case BOTH -> "両方";
        };
    }

    private HubPanelView inspectMatome(HubPanelRequest request, String notice, String noticeTone) {
        HubPanelView gate = gateView(request.playerId(), ENTRY_MATOME, "不在まとめ (/matome)", PERM_MATOME);
        if (gate != null) {
            return gate;
        }
        if (summaryCoordinator == null) {
            return new HubPanelView(
                    ENTRY_MATOME,
                    "不在まとめ (/matome)",
                    "AIチャット要約",
                    "無効",
                    HubPanelView.TONE_WARN,
                    List.of(new HubPanelView.Metric("要約サービス", "無効", HubPanelView.TONE_WARN)),
                    List.of(
                            new HubPanelView.Section(
                                    "状態",
                                    List.of(
                                            new HubPanelView.Row(
                                                    "機能状態",
                                                    HubTexts.SUMMARY_OFF,
                                                    "設定またはAPIキーが未構成のため利用できません",
                                                    HubPanelView.TONE_WARN)))),
                    List.of(new HubPanelView.Action("generate", "不在まとめを生成", HubPanelView.STYLE_PRIMARY, false)),
                    notice,
                    noticeTone,
                    false);
        }
        UUID playerId = request.playerId();
        ChatSummaryService service = summaryCoordinator.service();
        SummaryLimits limits = service.limits();
        boolean serviceEnabled = service.isServiceEnabled();
        Long lastQuit = summaryCoordinator.lastQuit(playerId);
        Optional<List<String>> cached = service.peekCachedSummary(lastQuit);
        long cooldownMs = service.rateLimitRemainingMs(playerId);
        boolean rateLimited = cooldownMs > 0L;

        return buildMatomeView(
                request.playerName(),
                serviceEnabled,
                lastQuit,
                cached.orElse(null),
                rateLimited,
                cooldownMs,
                limits,
                cached.isPresent() ? "キャッシュ表示" : (serviceEnabled ? "待機中" : "無効"),
                cached.isPresent() ? HubPanelView.TONE_OK : (serviceEnabled ? HubPanelView.TONE_INFO : HubPanelView.TONE_WARN),
                notice,
                noticeTone);
    }

    private CompletableFuture<HubPanelView> actMatome(HubPanelRequest request) {
        HubPanelView gate = gateView(request.playerId(), ENTRY_MATOME, "不在まとめ (/matome)", PERM_MATOME);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        if (!"generate".equals(request.actionId())) {
            return CompletableFuture.completedFuture(
                    inspectMatome(request, "不明な操作です", HubPanelView.TONE_WARN));
        }
        if (summaryCoordinator == null) {
            return CompletableFuture.completedFuture(
                    inspectMatome(request, HubTexts.SUMMARY_OFF, HubPanelView.TONE_WARN));
        }
        UUID playerId = request.playerId();
        ChatSummaryService service = summaryCoordinator.service();
        SummaryLimits limits = service.limits();
        Long lastQuit = summaryCoordinator.lastQuit(playerId);
        ChatSummaryService.Manual manual = service.manual(playerId, lastQuit);

        return manual.future()
                .handle(
                        (answer, error) -> {
                            boolean serviceEnabled = service.isServiceEnabled();
                            long cooldownMs = service.rateLimitRemainingMs(playerId);
                            boolean rateLimited = cooldownMs > 0L;
                            if (error != null || answer == null) {
                                return buildMatomeView(
                                        request.playerName(),
                                        serviceEnabled,
                                        lastQuit,
                                        service.peekCachedSummary(lastQuit).orElse(null),
                                        rateLimited,
                                        cooldownMs,
                                        limits,
                                        "生成失敗",
                                        HubPanelView.TONE_DANGER,
                                        HubTexts.SUMMARY_FAIL,
                                        HubPanelView.TONE_DANGER);
                            }
                            return switch (answer) {
                                case ChatSummaryService.Lines lines ->
                                        buildMatomeView(
                                                request.playerName(),
                                                serviceEnabled,
                                                lastQuit,
                                                lines.lines(),
                                                rateLimited,
                                                cooldownMs,
                                                limits,
                                                "生成完了",
                                                HubPanelView.TONE_OK,
                                                "不在まとめを生成しました",
                                                HubPanelView.TONE_OK);
                                case ChatSummaryService.Note note ->
                                        buildMatomeView(
                                                request.playerName(),
                                                serviceEnabled,
                                                lastQuit,
                                                service.peekCachedSummary(lastQuit).orElse(null),
                                                rateLimited,
                                                cooldownMs,
                                                limits,
                                                "お知らせ",
                                                HubPanelView.TONE_WARN,
                                                note.text(),
                                                HubPanelView.TONE_WARN);
                                case ChatSummaryService.Silent ignored ->
                                        buildMatomeView(
                                                request.playerName(),
                                                serviceEnabled,
                                                lastQuit,
                                                service.peekCachedSummary(lastQuit).orElse(null),
                                                rateLimited,
                                                cooldownMs,
                                                limits,
                                                "対象なし",
                                                HubPanelView.TONE_INFO,
                                                HubTexts.SUMMARY_EMPTY,
                                                HubPanelView.TONE_INFO);
                            };
                        });
    }

    private HubPanelView buildMatomeView(
            String playerName,
            boolean serviceEnabled,
            Long lastQuit,
            List<String> summaryLines,
            boolean rateLimited,
            long cooldownMs,
            SummaryLimits limits,
            String badge,
            String badgeTone,
            String notice,
            String noticeTone) {
        boolean hasLines = summaryLines != null && !summaryLines.isEmpty();
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "要約サービス",
                                serviceEnabled ? "有効" : "無効",
                                serviceEnabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric(
                                "まとめ状態",
                                hasLines ? summaryLines.size() + "行" : "未生成",
                                hasLines ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "クールダウン",
                                rateLimited ? formatCooldown(cooldownMs) : "実行可能",
                                rateLimited ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> summaryRows = new ArrayList<>();
        if (hasLines) {
            int count = Math.min(summaryLines.size(), HubPanelView.MAX_ROWS_PER_SECTION);
            for (int i = 0; i < count; i++) {
                String label = i == 0 ? "見出し" : "#" + i;
                summaryRows.add(new HubPanelView.Row(label, summaryLines.get(i), "", HubPanelView.TONE_INFO));
            }
        } else {
            summaryRows.add(
                    new HubPanelView.Row(
                            "案内",
                            "下のボタンを押すと不在中のチャットをAIが要約します",
                            "選択だけではAI要約は実行されません",
                            HubPanelView.TONE_INFO));
        }

        List<HubPanelView.Row> statusRows =
                List.of(
                        new HubPanelView.Row(
                                "サービス",
                                serviceEnabled ? "オンライン" : HubTexts.SUMMARY_OFF,
                                "手動生成・キャッシュはオンメモリ参照のみ",
                                serviceEnabled ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Row(
                                "対象範囲",
                                lastQuit == null ? "直近の保存ログ" : "前回ログアウト以降",
                                "最低発言数目安: " + limits.minMessages() + "件",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "レート制限",
                                rateLimited ? "残り " + formatCooldown(cooldownMs) : "制限なし",
                                "連続生成間隔: " + Math.max(0L, limits.rateMs() / 60_000L) + "分",
                                rateLimited ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Section> sections =
                List.of(
                        new HubPanelView.Section("最新の不在まとめ", summaryRows),
                        new HubPanelView.Section("サービス状態", statusRows));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                "generate", "不在まとめを生成", HubPanelView.STYLE_PRIMARY, serviceEnabled));

        String subtitle =
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ")
                        + "不在中の公開チャット・Discord会話をAIで要約";
        return new HubPanelView(
                ENTRY_MATOME,
                "不在まとめ (/matome)",
                subtitle,
                badge,
                badgeTone,
                metrics,
                sections,
                actions,
                notice == null ? "" : notice,
                noticeTone == null ? HubPanelView.TONE_INFO : noticeTone,
                false);
    }

    private static String formatCooldown(long ms) {
        long totalSeconds = Math.max(1L, (ms + 999L) / 1000L);
        long mins = totalSeconds / 60L;
        long secs = totalSeconds % 60L;
        if (mins > 0L) {
            return mins + "分" + (secs > 0L ? secs + "秒" : "");
        }
        return secs + "秒";
    }

    private HubPanelView gateView(UUID playerId, String entryId, String title, String permission) {
        Access access = accessCheck.apply(playerId, permission);
        if (access == Access.DENIED) {
            return HubPanelView.message(
                    entryId,
                    title,
                    "",
                    "権限なし",
                    HubPanelView.TONE_DANGER,
                    "アクセス制限",
                    "権限",
                    "不足 (" + permission + ")",
                    "この項目を利用する権限がありません");
        }
        if (access == Access.OFFLINE) {
            return HubPanelView.message(
                    entryId,
                    title,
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

    private static Access bukkitAccess(UUID playerId, String permission) {
        if (Bukkit.getServer() == null) {
            return Access.OFFLINE;
        }
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) {
            return Access.OFFLINE;
        }
        return player.hasPermission(permission) ? Access.ALLOWED : Access.DENIED;
    }
}
