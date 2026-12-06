package dev.fugu.bags;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/** Inline companion panel provider for {@code op_bags} (OP only). */
public final class BagOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_bags";
    public static final String PERM_GIVE = "fugu.bag.give";
    public static final String PERM_AUDIT = "fugu.bag.audit";

    public static final String ACT_CYCLE_RARITY = "cycle_rarity";
    public static final String ACT_REQ_GIVE = "req_give";
    public static final String ACT_CONFIRM_GIVE = "confirm_give";
    public static final String ACT_CANCEL_CONFIRM = "cancel_confirm";
    public static final String ACT_AUDIT_BAG = "audit_bag";
    static final String PICK_PREFIX = "pick_p_";
    static final int MAX_PLAYERS = 12;
    private static final int MAX_TRACKED_PLAYERS = 2048;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record PlayerChoice(UUID id, String name) {}

    record PendingGive(UUID targetId, String targetName, BagRarity rarity) {}

    record AuditSummary(
            String id,
            String rarityName,
            int usedSlots,
            int slotCount,
            int generation,
            long revision,
            String lockState,
            boolean empty,
            List<String> previewLines) {}

    private static final class OpSession {
        UUID targetId;
        String targetName = "";
        BagRarity rarity = BagRarity.COMMON;
        PendingGive pendingGive;
        List<PlayerChoice> lastPlayers = List.of();
        String lastAuditInput = "";
        AuditSummary lastAudit;
    }

    interface Runtime {
        boolean isEnabled();

        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        boolean isOnline(UUID playerId);

        boolean hasPermission(UUID playerId, String permission);

        List<PlayerChoice> onlinePlayers();

        int storedBagCount();

        boolean giveBag(UUID targetId, BagRarity rarity);

        AuditSummary auditBag(UUID instanceId);
    }

    private final Runtime runtime;
    private final Map<UUID, OpSession> sessions = new ConcurrentHashMap<>();

    public BagOpHubPanelProvider(FuguBagsPlugin plugin, BagService service) {
        this(
                new PluginRuntime(
                        Objects.requireNonNull(plugin, "plugin"),
                        Objects.requireNonNull(service, "service")));
    }

    BagOpHubPanelProvider(Runtime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return dispatch(request, false);
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        return dispatch(request, true);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
    }

    public void clearState() {
        sessions.clear();
    }

    private CompletableFuture<HubPanelView> dispatch(HubPanelRequest request, boolean isAction) {
        if (!runtime.isEnabled()) {
            return CompletableFuture.completedFuture(stoppedView(request.entryId()));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        Runnable task = () -> future.complete(handleOnMain(request, isAction));
        if (runtime.isPrimaryThread()) {
            task.run();
            return future;
        }
        try {
            runtime.runOnMain(task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView(request.entryId()));
        }
        return future;
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        if (!ENTRY_ID.equals(request.entryId())) {
            return HubPanelView.message(
                    request.entryId(),
                    "【OP専用】バッグ配布・監査",
                    "",
                    "不明",
                    HubPanelView.TONE_WARN,
                    "エラー",
                    "未対応項目",
                    request.entryId(),
                    "この項目はサポートされていません");
        }
        UUID playerId = request.playerId();
        if (!runtime.isOnline(playerId)) {
            return offlineView();
        }
        boolean canGive = runtime.hasPermission(playerId, PERM_GIVE);
        boolean canAudit = runtime.hasPermission(playerId, PERM_AUDIT);
        if (!canGive && !canAudit) {
            return permissionDeniedView();
        }
        OpSession session = sessionFor(playerId);
        List<PlayerChoice> online = runtime.onlinePlayers();

        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;
        if (isAction && request.hasAction()) {
            ActionOutcome out = handleAction(playerId, session, canGive, canAudit, online, request);
            notice = out.notice();
            noticeTone = out.tone();
        }

        session.lastPlayers = online.size() > MAX_PLAYERS ? online.subList(0, MAX_PLAYERS) : online;
        if (session.targetId == null && !session.lastPlayers.isEmpty()) {
            PlayerChoice first = session.lastPlayers.get(0);
            session.targetId = first.id();
            session.targetName = first.name();
        }
        return buildView(
                canGive,
                canAudit,
                runtime.storedBagCount(),
                session.lastPlayers,
                session.targetId,
                session.targetName,
                session.rarity,
                session.pendingGive,
                session.lastAuditInput,
                session.lastAudit,
                notice,
                noticeTone);
    }

    private record ActionOutcome(String notice, String tone) {}

    private ActionOutcome handleAction(
            UUID playerId,
            OpSession session,
            boolean canGive,
            boolean canAudit,
            List<PlayerChoice> online,
            HubPanelRequest request) {
        String action = request.actionId();
        if (ACT_CANCEL_CONFIRM.equals(action)) {
            session.pendingGive = null;
            return new ActionOutcome("配布確認をキャンセルしました", HubPanelView.TONE_INFO);
        }
        if (action.startsWith(PICK_PREFIX)) {
            Integer idx = parsePickIndex(action);
            List<PlayerChoice> pool = session.lastPlayers.isEmpty() ? online : session.lastPlayers;
            if (idx == null || idx < 0 || idx >= pool.size()) {
                return new ActionOutcome("対象プレイヤーが見つかりませんでした", HubPanelView.TONE_WARN);
            }
            PlayerChoice chosen = pool.get(idx);
            session.targetId = chosen.id();
            session.targetName = chosen.name();
            session.pendingGive = null;
            return new ActionOutcome("配布先を選択しました: " + chosen.name(), HubPanelView.TONE_INFO);
        }
        if (ACT_CYCLE_RARITY.equals(action)) {
            session.rarity = nextRarity(session.rarity);
            session.pendingGive = null;
            return new ActionOutcome("レア度を " + session.rarity.jaName() + " に変更しました", HubPanelView.TONE_INFO);
        }
        if (ACT_REQ_GIVE.equals(action)) {
            if (!canGive || !runtime.hasPermission(playerId, PERM_GIVE)) {
                return new ActionOutcome("配布権限 (fugu.bag.give) がありません", HubPanelView.TONE_DANGER);
            }
            if (session.targetId == null) {
                return new ActionOutcome("配布先プレイヤーを選択してください", HubPanelView.TONE_WARN);
            }
            session.pendingGive = new PendingGive(session.targetId, session.targetName, session.rarity);
            return new ActionOutcome(
                    session.targetName + " へ " + session.rarity.jaName() + " バッグを配布する確認をしてください",
                    HubPanelView.TONE_WARN);
        }
        if (ACT_CONFIRM_GIVE.equals(action)) {
            PendingGive pending = session.pendingGive;
            session.pendingGive = null;
            if (!canGive || !runtime.hasPermission(playerId, PERM_GIVE)) {
                return new ActionOutcome("配布権限 (fugu.bag.give) がありません", HubPanelView.TONE_DANGER);
            }
            if (pending == null) {
                return new ActionOutcome("先に配布確認を開始してください", HubPanelView.TONE_WARN);
            }
            if (!runtime.giveBag(pending.targetId(), pending.rarity())) {
                return new ActionOutcome("対象プレイヤーがオフラインのため配布できませんでした", HubPanelView.TONE_WARN);
            }
            return new ActionOutcome(
                    pending.targetName() + " に " + pending.rarity().jaName() + " バッグを配布しました",
                    HubPanelView.TONE_OK);
        }
        if (ACT_AUDIT_BAG.equals(action)) {
            session.pendingGive = null;
            if (!canAudit || !runtime.hasPermission(playerId, PERM_AUDIT)) {
                return new ActionOutcome("監査権限 (fugu.bag.audit) がありません", HubPanelView.TONE_DANGER);
            }
            String raw = request.input() == null ? "" : request.input().trim();
            session.lastAuditInput = raw;
            UUID id;
            try {
                id = UUID.fromString(raw);
            } catch (IllegalArgumentException ex) {
                return new ActionOutcome("有効なバッグUUIDを入力してください", HubPanelView.TONE_WARN);
            }
            AuditSummary summary = runtime.auditBag(id);
            if (summary == null) {
                session.lastAudit = null;
                return new ActionOutcome("その instance は見つかりません: " + id, HubPanelView.TONE_WARN);
            }
            session.lastAudit = summary;
            return new ActionOutcome("バッグ監査を読み込みました: " + id, HubPanelView.TONE_OK);
        }
        return new ActionOutcome("不明な操作です", HubPanelView.TONE_WARN);
    }

    static BagRarity nextRarity(BagRarity current) {
        BagRarity[] all = BagRarity.values();
        if (current == null) {
            return all[0];
        }
        return all[(current.ordinal() + 1) % all.length];
    }

    private static Integer parsePickIndex(String actionId) {
        if (actionId == null || !actionId.startsWith(PICK_PREFIX)) {
            return null;
        }
        try {
            return Integer.parseInt(actionId.substring(PICK_PREFIX.length()));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private OpSession sessionFor(UUID playerId) {
        if (sessions.size() > MAX_TRACKED_PLAYERS && !sessions.containsKey(playerId)) {
            sessions.clear();
        }
        return sessions.computeIfAbsent(playerId, ignored -> new OpSession());
    }

    static HubPanelView buildView(
            boolean canGive,
            boolean canAudit,
            int storedBagCount,
            List<PlayerChoice> onlinePlayers,
            UUID selectedTargetId,
            String selectedTargetName,
            BagRarity selectedRarity,
            PendingGive pendingGive,
            String auditInput,
            AuditSummary lastAudit,
            String notice,
            String noticeTone) {
        BagRarity rarity = selectedRarity == null ? BagRarity.COMMON : selectedRarity;
        List<PlayerChoice> players = onlinePlayers == null ? List.of() : onlinePlayers;
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("登録バッグ総数", storedBagCount + "個", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("オンライン人数", players.size() + "人", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "選択プレイヤー",
                                selectedTargetName == null || selectedTargetName.isBlank() ? "未選択" : selectedTargetName,
                                selectedTargetId != null ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric("選択レア度", rarity.jaName(), HubPanelView.TONE_INFO));

        List<HubPanelView.Section> sections = new ArrayList<>();
        if (canGive) {
            List<HubPanelView.Row> playerRows = new ArrayList<>();
            if (players.isEmpty()) {
                playerRows.add(
                        new HubPanelView.Row("オンラインプレイヤーなし", "0人", "配布可能なプレイヤーがいません", HubPanelView.TONE_WARN));
            } else {
                int limit = Math.min(players.size(), MAX_PLAYERS);
                for (int i = 0; i < limit; i++) {
                    PlayerChoice choice = players.get(i);
                    boolean selected = selectedTargetId != null && selectedTargetId.equals(choice.id());
                    playerRows.add(
                            new HubPanelView.Row(
                                    choice.name(),
                                    selected ? "選択中" : "選択",
                                    "クリックで配布先に設定（" + rarity.jaName() + "）",
                                    selected ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                                    PICK_PREFIX + i));
                }
            }
            sections.add(new HubPanelView.Section("オンラインプレイヤー（クリックで選択）", playerRows));
        }

        if (pendingGive != null) {
            sections.add(
                    new HubPanelView.Section(
                            "配布確認",
                            List.of(
                                    new HubPanelView.Row(
                                            "配布先",
                                            pendingGive.targetName(),
                                            pendingGive.rarity().jaName()
                                                    + " ("
                                                    + pendingGive.rarity().slots()
                                                    + "枠 / 上限 "
                                                    + BagMath.formatCount(pendingGive.rarity().maxStack())
                                                    + ")",
                                            HubPanelView.TONE_DANGER))));
        }

        if (canAudit) {
            List<HubPanelView.Row> auditRows = new ArrayList<>();
            if (lastAudit == null) {
                auditRows.add(
                        new HubPanelView.Row(
                                "バッグ監査",
                                "未照会",
                                "下の入力欄にバッグのUUIDを入力して「バッグ監査」を押してください",
                                HubPanelView.TONE_INFO));
            } else {
                auditRows.add(
                        new HubPanelView.Row(
                                "UUID / レア度",
                                lastAudit.rarityName(),
                                lastAudit.id(),
                                HubPanelView.TONE_INFO));
                auditRows.add(
                        new HubPanelView.Row(
                                "枠 / 世代 / ロック",
                                lastAudit.usedSlots() + "/" + lastAudit.slotCount() + "枠",
                                "gen=" + lastAudit.generation() + " rev=" + lastAudit.revision() + " lock=" + lastAudit.lockState(),
                                "ESCROW".equals(lastAudit.lockState()) ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));
                for (String preview : lastAudit.previewLines()) {
                    auditRows.add(new HubPanelView.Row("中身", preview, "", HubPanelView.TONE_INFO));
                }
            }
            sections.add(new HubPanelView.Section("バッグ監査", auditRows));
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        if (pendingGive != null) {
            actions.add(
                    new HubPanelView.Action(
                            ACT_CONFIRM_GIVE, "配布を確定", HubPanelView.STYLE_DANGER, canGive));
            actions.add(
                    new HubPanelView.Action(
                            ACT_CANCEL_CONFIRM, "キャンセル", HubPanelView.STYLE_SECONDARY, true));
        } else {
            if (canGive) {
                actions.add(
                        new HubPanelView.Action(
                                ACT_CYCLE_RARITY,
                                "レア度: " + rarity.jaName(),
                                HubPanelView.STYLE_SECONDARY,
                                true));
                actions.add(
                        new HubPanelView.Action(
                                ACT_REQ_GIVE,
                                "バッグを配布",
                                HubPanelView.STYLE_PRIMARY,
                                selectedTargetId != null));
            }
            if (canAudit) {
                actions.add(
                        new HubPanelView.Action(
                                ACT_AUDIT_BAG, "バッグ監査", HubPanelView.STYLE_PRIMARY, true));
            }
        }

        HubPanelView.Input input =
                canAudit
                        ? new HubPanelView.Input(
                                "監査するバッグUUID（例: 00000000-...）",
                                auditInput == null ? "" : auditInput,
                                HubPanelView.Input.MODE_TEXT,
                                48)
                        : null;

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】バッグ配布・監査",
                "レア度別バックパックの配布とUUIDインスタンス監査",
                "登録 " + storedBagCount + "個",
                HubPanelView.TONE_INFO,
                metrics,
                sections,
                actions,
                notice,
                noticeTone,
                false,
                input);
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】バッグ配布・監査",
                "管理者専用",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERM_GIVE + " / " + PERM_AUDIT,
                "バッグの管理権限がありません");
    }

    private static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】バッグ配布・監査",
                "管理者専用",
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "オフラインです",
                "-",
                "オンライン中に再度お試しください");
    }

    private static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                "【OP専用】バッグ配布・監査",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "FuguBags",
                "状態",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguBagsPlugin plugin;
        private final BagService service;

        PluginRuntime(FuguBagsPlugin plugin, BagService service) {
            this.plugin = plugin;
            this.service = service;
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
        public void runOnMain(Runnable task) {
            Bukkit.getScheduler().runTask(plugin, task);
        }

        @Override
        public boolean isOnline(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline();
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission(permission);
        }

        @Override
        public List<PlayerChoice> onlinePlayers() {
            List<PlayerChoice> out = new ArrayList<>();
            for (Player online : Bukkit.getOnlinePlayers()) {
                out.add(new PlayerChoice(online.getUniqueId(), online.getName()));
            }
            out.sort(Comparator.comparing(PlayerChoice::name, String.CASE_INSENSITIVE_ORDER));
            return out;
        }

        @Override
        public int storedBagCount() {
            return service.store().snapshot().size();
        }

        @Override
        public boolean giveBag(UUID targetId, BagRarity rarity) {
            Player target = Bukkit.getPlayer(targetId);
            if (target == null || !target.isOnline()) {
                return false;
            }
            ItemStack bag = service.createBag(rarity);
            var leftover = target.getInventory().addItem(bag);
            for (ItemStack rest : leftover.values()) {
                target.getWorld().dropItemNaturally(target.getLocation(), rest);
            }
            target.sendMessage("§a" + rarity.jaName() + " バックパックを受け取りました — 右クリックで開く");
            return true;
        }

        @Override
        public AuditSummary auditBag(UUID instanceId) {
            BagInstance instance = service.store().get(instanceId);
            if (instance == null) {
                return null;
            }
            List<String> lines = new ArrayList<>();
            for (BagInstance.PreviewLine line : instance.previewLines(5)) {
                if (line.translationKey() == null || line.translationKey().isEmpty()) {
                    lines.add("ほか " + line.count() + " 枠");
                } else {
                    String key = line.translationKey();
                    int dot = key.lastIndexOf('.');
                    String shortName = dot >= 0 && dot + 1 < key.length() ? key.substring(dot + 1) : key;
                    lines.add(shortName + " ×" + line.count());
                }
            }
            return new AuditSummary(
                    instance.id().toString(),
                    instance.rarity().name() + " (" + instance.rarity().jaName() + ")",
                    instance.usedSlots(),
                    instance.slotCount(),
                    instance.generation(),
                    instance.revision(),
                    instance.lock().name(),
                    instance.isEmpty(),
                    lines);
        }
    }
}
