package dev.fugu.gacha;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** Inline Companion {@code /menu} panel provider for {@code slot_odds}. */
public final class SlotOddsHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "slot_odds";
    public static final String PERMISSION = "fugu.casino.use";
    public static final long DEFAULT_STAKE_MAJOR = 100L;
    private static final long[] STAKE_TIERS_MAJOR = {1L, 10L, 100L, 1000L, 10000L};
    private static final long MINOR_PER_MAJOR = 100L;
    private static final int MAX_TRACKED_PLAYERS = 2048;

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        Access checkAccess(UUID playerId);

        SlotLuck luck();
    }

    private final ConcurrentHashMap<UUID, Long> selectedStakes = new ConcurrentHashMap<>();
    private final RuntimePort runtime;

    public SlotOddsHubPanelProvider() {
        this(SlotOddsHubPanelProvider::bukkitAccess, SlotLuck::current);
    }

    public SlotOddsHubPanelProvider(JavaPlugin plugin) {
        this(new BukkitRuntimePort(Objects.requireNonNull(plugin, "plugin")));
    }

    SlotOddsHubPanelProvider(Function<UUID, Access> accessCheck, Supplier<SlotLuck> luckSupplier) {
        this(new InlineRuntimePort(accessCheck, luckSupplier));
    }

    SlotOddsHubPanelProvider(RuntimePort runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return Set.of(ENTRY_ID);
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

    public long selectedStakeMajor(UUID playerId) {
        if (playerId == null) {
            return DEFAULT_STAKE_MAJOR;
        }
        return selectedStakes.getOrDefault(playerId, DEFAULT_STAKE_MAJOR);
    }

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            selectedStakes.remove(playerId);
        }
    }

    public void clearAll() {
        selectedStakes.clear();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            clearPlayer(event.getPlayer().getUniqueId());
        }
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
                            future.complete(errorView(entryId));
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
        HubPanelView gate = gateView(request);
        if (gate != null) {
            return gate;
        }
        if (!isAction) {
            long major = selectedStakeMajor(request.playerId());
            return buildView(major, request.playerName(), "", HubPanelView.TONE_INFO);
        }
        Long parsedStake = parseStakeAction(request.actionId());
        if (parsedStake == null) {
            long current = selectedStakeMajor(request.playerId());
            return buildView(current, request.playerName(), "不明な操作です", HubPanelView.TONE_WARN);
        }
        if (selectedStakes.size() >= MAX_TRACKED_PLAYERS
                && !selectedStakes.containsKey(request.playerId())) {
            selectedStakes.clear();
        }
        selectedStakes.put(request.playerId(), parsedStake);
        return buildView(
                parsedStake,
                request.playerName(),
                "ベット額を " + parsedStake + "F に切り替えました",
                HubPanelView.TONE_OK);
    }

    private HubPanelView gateView(HubPanelRequest request) {
        if (!ENTRY_ID.equals(request.entryId())) {
            return HubPanelView.message(
                    request.entryId(),
                    "スロット配当・確率",
                    "",
                    "未対応",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "項目",
                    request.entryId(),
                    "未対応のパネル項目です");
        }
        Access access = runtime.checkAccess(request.playerId());
        if (access == Access.DENIED) {
            return HubPanelView.message(
                    ENTRY_ID,
                    "スロット配当・確率",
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
                    "スロット配当・確率",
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

    private HubPanelView buildView(
            long stakeMajor, String playerName, String notice, String noticeTone) {
        long stakeMinor = stakeMajor * MINOR_PER_MAJOR;
        double rtpPct = SlotStakeOdds.rtpNumerator(stakeMinor) * 100.0 / SlotMath.DENOMINATOR;
        double hitPct = SlotStakeOdds.hitPercent(stakeMinor);
        double losePct = SlotStakeOdds.loseWeight(stakeMinor) * 100.0 / SlotMath.DENOMINATOR;
        SlotLuck luck = runtime.luck();
        if (luck == null) {
            luck = SlotLuck.NONE;
        }
        int maxMult = 0;
        for (SlotMath.Symbol s : SlotMath.Symbol.values()) {
            maxMult = Math.max(maxMult, s.profitMultiplier());
        }

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("選択ベット", stakeMajor + "F", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "理論還元率",
                                String.format(Locale.ROOT, "%.2f%%", rtpPct),
                                HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "現在の運気",
                                luck.active() ? luck.shortLabel() : "通常 (本番)",
                                luck.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "最大倍率/役数",
                                "×" + maxMult + " / " + SlotMath.Symbol.values().length + "役",
                                HubPanelView.TONE_OK));

        List<HubPanelView.Row> payoutRows = new ArrayList<>();
        payoutRows.add(
                new HubPanelView.Row(
                        "総合当たり率",
                        SlotOddsPanel.formatPct(hitPct),
                        "各賭け金額で特徴が変化（低額＝小当たり中心 / 高額＝高配当寄り）",
                        HubPanelView.TONE_INFO));
        for (SlotMath.Symbol symbol : SlotMath.Symbol.values()) {
            double pct = SlotStakeOdds.symbolPercent(stakeMinor, symbol);
            long payoutMajor = stakeMajor * symbol.profitMultiplier();
            String value = "×" + symbol.profitMultiplier() + " (" + SlotOddsPanel.formatPct(pct) + ")";
            String subtext =
                    "払戻 "
                            + String.format(Locale.ROOT, "%,dF", payoutMajor)
                            + " (賭け金込み)"
                            + (symbol.pekaSymbol() ? " ・ 強演出対象" : "");
            String tone =
                    symbol.profitMultiplier() >= SlotMath.HYPE_MULT
                            ? HubPanelView.TONE_OK
                            : HubPanelView.TONE_INFO;
            payoutRows.add(new HubPanelView.Row(symbol.label() + "×3", value, subtext, tone));
        }
        payoutRows.add(
                new HubPanelView.Row(
                        "はずれ",
                        "×0 (" + SlotOddsPanel.formatPct(losePct) + ")",
                        "賭け金没収（おまけチケット抽選は継続）",
                        HubPanelView.TONE_WARN));

        List<HubPanelView.Row> ticketRows = new ArrayList<>();
        for (GachaTicketItems.Rarity rarity : GachaTicketItems.Rarity.values()) {
            if (!rarity.chestLoot()) {
                continue;
            }
            double inPlayPct = SlotStakeOdds.ticketChancePct(rarity, stakeMinor);
            double payPct = SlotStakeOdds.ticketPayPercent(rarity, stakeMinor);
            ticketRows.add(
                    new HubPanelView.Row(
                            SlotOddsPanel.plainTicket(rarity),
                            SlotOddsPanel.formatPct(payPct),
                            "抽選 "
                                    + SlotOddsPanel.formatPct(inPlayPct)
                                    + " → 3揃い("
                                    + SlotMath.TICKET_ALIGN_THREE_PCT
                                    + "%)で×"
                                    + SlotMath.TICKET_PAYOUT
                                    + "枚",
                            SlotMath.ultimateOrAbove(rarity)
                                    ? HubPanelView.TONE_OK
                                    : HubPanelView.TONE_INFO));
        }

        List<HubPanelView.Section> sections = new ArrayList<>();
        sections.add(new HubPanelView.Section("当選確率・配当表", payoutRows));
        sections.add(new HubPanelView.Section("おまけチケット確率", ticketRows));
        if (luck.active()) {
            List<HubPanelView.Row> luckRows = new ArrayList<>();
            int idx = 1;
            for (String line : luck.statusLines()) {
                luckRows.add(
                        new HubPanelView.Row(
                                "項目" + idx++, stripSection(line), "", HubPanelView.TONE_WARN));
            }
            sections.add(new HubPanelView.Section("テスト運オーバーライド", luckRows));
        }

        List<HubPanelView.Action> actions = new ArrayList<>(STAKE_TIERS_MAJOR.length);
        for (long tier : STAKE_TIERS_MAJOR) {
            String style =
                    tier == stakeMajor ? HubPanelView.STYLE_PRIMARY : HubPanelView.STYLE_SECONDARY;
            actions.add(new HubPanelView.Action("stake_" + tier, tier + "F", style, true));
        }

        String subtitle = "賭け金別の当選確率・配当表";
        String badge = stakeMajor + "F テーブル";
        String badgeTone = luck.active() ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;

        return new HubPanelView(
                ENTRY_ID,
                "スロット配当・確率",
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

    private static Long parseStakeAction(String actionId) {
        if (actionId == null) {
            return null;
        }
        return switch (actionId) {
            case "stake_1" -> 1L;
            case "stake_10" -> 10L;
            case "stake_100" -> 100L;
            case "stake_1000" -> 1000L;
            case "stake_10000" -> 10000L;
            default -> null;
        };
    }

    private static String stripSection(String raw) {
        return raw == null ? "" : raw.replaceAll("§[0-9A-FK-ORa-fk-or]", "");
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

    private static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                "スロット配当・確率",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "プラグイン",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static HubPanelView errorView(String entryId) {
        return HubPanelView.message(
                entryId,
                "スロット配当・確率",
                "",
                "取得エラー",
                HubPanelView.TONE_DANGER,
                "エラー",
                "状態",
                "取得失敗",
                "少し待ってから再読み込みしてください");
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JavaPlugin plugin;

        private BukkitRuntimePort(JavaPlugin plugin) {
            this.plugin = plugin;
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
        public Access checkAccess(UUID playerId) {
            return bukkitAccess(playerId);
        }

        @Override
        public SlotLuck luck() {
            return SlotLuck.current();
        }
    }

    private static final class InlineRuntimePort implements RuntimePort {
        private final Function<UUID, Access> accessCheck;
        private final Supplier<SlotLuck> luckSupplier;

        private InlineRuntimePort(
                Function<UUID, Access> accessCheck, Supplier<SlotLuck> luckSupplier) {
            this.accessCheck = Objects.requireNonNull(accessCheck, "accessCheck");
            this.luckSupplier = Objects.requireNonNull(luckSupplier, "luckSupplier");
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        public boolean isPrimaryThread() {
            return true;
        }

        @Override
        public void scheduleSync(Runnable task) {
            task.run();
        }

        @Override
        public Access checkAccess(UUID playerId) {
            return accessCheck.apply(playerId);
        }

        @Override
        public SlotLuck luck() {
            return luckSupplier.get();
        }
    }
}
