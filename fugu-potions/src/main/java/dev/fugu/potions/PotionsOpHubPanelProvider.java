package dev.fugu.potions;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.HashMap;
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

/** Inline companion panel provider for {@code op_potions} (OP-only). */
public final class PotionsOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_potions";
    public static final String PERMISSION = "fugu.potions.admin";
    public static final String ACTION_REQ_GIVE = "req_give";
    public static final String ACTION_CONFIRM_GIVE = "confirm_give";
    public static final String ACTION_REQ_CLEAR = "req_clear";
    public static final String ACTION_CONFIRM_CLEAR = "confirm_clear";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    enum PendingOp {
        GIVE,
        CLEAR
    }

    record PendingConfirm(PendingOp op, PotionKind kind, UUID targetId, String targetName, int count) {}

    record GiveTargetSpec(String playerName, int count) {}

    private final FuguPotionsPlugin plugin;
    private final PotionService service;
    private final Map<UUID, PotionKind> selectedKindByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, String> inputByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, PendingConfirm> pendingByAdmin = new ConcurrentHashMap<>();

    public PotionsOpHubPanelProvider(FuguPotionsPlugin plugin, PotionService service) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.service = Objects.requireNonNull(service, "service");
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED;
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, () -> future.complete(handleOnMain(request, false)));
        return future;
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        runOnMain(future, () -> future.complete(handleOnMain(request, true)));
        return future;
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        selectedKindByAdmin.remove(id);
        inputByAdmin.remove(id);
        pendingByAdmin.remove(id);
    }

    public void clearState() {
        selectedKindByAdmin.clear();
        inputByAdmin.clear();
        pendingByAdmin.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        Player admin = Bukkit.getPlayer(request.playerId());
        if (admin == null || !admin.isOnline() || !admin.hasPermission(PERMISSION)) {
            return permissionDeniedView();
        }
        UUID adminId = admin.getUniqueId();
        PotionKind[] kinds = PotionKind.values();
        PotionKind selected = selectedKindByAdmin.getOrDefault(adminId, kinds[0]);
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;

        if (isAction) {
            String actionId = request.actionId();
            if (actionId.startsWith("select_pot_")) {
                int idx = parseIndexSuffix(actionId, "select_pot_");
                if (idx >= 0 && idx < kinds.length) {
                    selected = kinds[idx];
                    putBounded(selectedKindByAdmin, adminId, selected);
                    pendingByAdmin.remove(adminId);
                    notice = "ポーションを選択しました: " + PotionTexts.name(selected);
                    noticeTone = HubPanelView.TONE_INFO;
                }
            } else {
                switch (actionId) {
                    case ACTION_REQ_GIVE -> {
                        String raw = request.input() == null ? "" : request.input().trim();
                        putBounded(inputByAdmin, adminId, raw);
                        GiveTargetSpec spec = parseGiveInput(raw);
                        if (spec == null) {
                            notice = "入力形式が不正です。例: Steve 3（空欄で自分 1個）";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            Player target =
                                    spec.playerName().isEmpty()
                                            ? admin
                                            : Bukkit.getPlayerExact(spec.playerName());
                            if (target == null || !target.isOnline()) {
                                notice = PotionTexts.playerMissing() + ": " + spec.playerName();
                                noticeTone = HubPanelView.TONE_WARN;
                            } else {
                                putBounded(
                                        pendingByAdmin,
                                        adminId,
                                        new PendingConfirm(
                                                PendingOp.GIVE,
                                                selected,
                                                target.getUniqueId(),
                                                target.getName(),
                                                spec.count()));
                                notice =
                                        "確認: "
                                                + target.getName()
                                                + " に "
                                                + PotionTexts.name(selected)
                                                + " ×"
                                                + spec.count()
                                                + " を配布しますか？";
                                noticeTone = HubPanelView.TONE_WARN;
                            }
                        }
                    }
                    case ACTION_CONFIRM_GIVE -> {
                        PendingConfirm pending = pendingByAdmin.remove(adminId);
                        if (pending == null || pending.op() != PendingOp.GIVE) {
                            notice = "確認期限が切れました。もう一度『ポーション配布』を押してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            Player target = Bukkit.getPlayer(pending.targetId());
                            if (target == null || !target.isOnline()) {
                                notice = PotionTexts.playerMissing();
                                noticeTone = HubPanelView.TONE_WARN;
                            } else {
                                int placed = givePotion(target, pending.kind(), pending.count());
                                if (placed == pending.count()) {
                                    notice = PotionTexts.gave(target.getName(), pending.kind(), pending.count());
                                    noticeTone = HubPanelView.TONE_OK;
                                } else {
                                    notice = PotionTexts.inventoryFull(target.getName());
                                    noticeTone = HubPanelView.TONE_WARN;
                                }
                                if (placed > 0) {
                                    target.sendMessage(
                                            PotionFeedback.chat(
                                                    PotionTexts.received(pending.kind(), placed)));
                                }
                            }
                        }
                    }
                    case ACTION_REQ_CLEAR -> {
                        String raw = request.input() == null ? "" : request.input().trim();
                        putBounded(inputByAdmin, adminId, raw);
                        String targetName = parseClearTarget(raw);
                        Player target =
                                targetName.isEmpty() ? admin : Bukkit.getPlayerExact(targetName);
                        if (target == null || !target.isOnline()) {
                            notice = PotionTexts.playerMissing() + ": " + targetName;
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            putBounded(
                                    pendingByAdmin,
                                    adminId,
                                    new PendingConfirm(
                                            PendingOp.CLEAR,
                                            selected,
                                            target.getUniqueId(),
                                            target.getName(),
                                            0));
                            notice = "確認: " + target.getName() + " の極端ポーション効果をすべて解除しますか？";
                            noticeTone = HubPanelView.TONE_WARN;
                        }
                    }
                    case ACTION_CONFIRM_CLEAR -> {
                        PendingConfirm pending = pendingByAdmin.remove(adminId);
                        if (pending == null || pending.op() != PendingOp.CLEAR) {
                            notice = "確認期限が切れました。もう一度『効果解除』を押してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            Player target = Bukkit.getPlayer(pending.targetId());
                            if (target == null || !target.isOnline()) {
                                notice = PotionTexts.playerMissing();
                                noticeTone = HubPanelView.TONE_WARN;
                            } else {
                                List<PotionKind> cleared = service.discard(target);
                                if (cleared.isEmpty()) {
                                    notice = PotionTexts.clearedNone(target.getName());
                                    noticeTone = HubPanelView.TONE_INFO;
                                } else {
                                    notice = PotionTexts.clearedSender(target.getName(), cleared);
                                    noticeTone = HubPanelView.TONE_OK;
                                    if (!target.getUniqueId().equals(adminId)) {
                                        target.sendMessage(
                                                PotionFeedback.chat(
                                                        PotionTexts.clearedTarget(cleared)));
                                    }
                                }
                            }
                        }
                    }
                    case ACTION_CANCEL_OP -> {
                        pendingByAdmin.remove(adminId);
                        notice = "操作をキャンセルしました";
                        noticeTone = HubPanelView.TONE_INFO;
                    }
                    default -> {
                        // Refresh view.
                    }
                }
            }
        }

        PendingConfirm pending = pendingByAdmin.get(adminId);
        String inputVal = inputByAdmin.getOrDefault(adminId, "");
        return buildView(selected, pending, inputVal).withNotice(notice, noticeTone, false);
    }

    private int givePotion(Player target, PotionKind kind, int count) {
        int placed = 0;
        int remaining = count;
        while (remaining > 0) {
            int size = Math.min(64, remaining);
            ItemStack stack = service.createItem(kind, size);
            HashMap<Integer, ItemStack> leftover = target.getInventory().addItem(stack);
            int left = 0;
            for (ItemStack item : leftover.values()) {
                left += item.getAmount();
                target.getWorld().dropItemNaturally(target.getLocation(), item);
            }
            placed += size - left;
            remaining -= size;
        }
        return placed;
    }

    static GiveTargetSpec parseGiveInput(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            return new GiveTargetSpec("", 1);
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length == 1) {
            Integer count = parseCount(parts[0]);
            if (count != null) {
                return new GiveTargetSpec("", count);
            }
            return new GiveTargetSpec(parts[0], 1);
        }
        if (parts.length == 2) {
            Integer count = parseCount(parts[1]);
            if (count == null) {
                return null;
            }
            return new GiveTargetSpec(parts[0], count);
        }
        return null;
    }

    static String parseClearTarget(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        String first = trimmed.split("\\s+")[0];
        return parseCount(first) != null ? "" : first;
    }

    private static Integer parseCount(String raw) {
        if (raw == null || raw.length() > 9 || !raw.matches("[0-9]+")) {
            return null;
        }
        try {
            int count = Integer.parseInt(raw);
            return count >= 1 && count <= 2304 ? count : null;
        } catch (NumberFormatException ex) {
            return null;
        }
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

    private void runOnMain(CompletableFuture<HubPanelView> future, Runnable task) {
        if (!plugin.isEnabled()) {
            future.complete(stoppedView());
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            try {
                task.run();
            } catch (RuntimeException ex) {
                future.complete(stoppedView());
            }
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView());
        }
    }

    private static HubPanelView stoppedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】極端ポーション配布",
                "13種ポーション配布・効果解除",
                "停止中",
                HubPanelView.TONE_WARN,
                "ポーション管理",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】極端ポーション配布",
                "13種ポーション配布・効果解除",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                PotionTexts.noPermission());
    }

    static HubPanelView buildView(PotionKind selected, PendingConfirm pending, String inputVal) {
        PotionKind[] kinds = PotionKind.values();
        PotionKind safeSelected = selected == null ? kinds[0] : selected;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("収録数", kinds.length + "種", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "選択中",
                                PotionTexts.shortName(safeSelected),
                                HubPanelView.TONE_OK));

        List<HubPanelView.Row> rows = new ArrayList<>(kinds.length);
        for (int i = 0; i < kinds.length; i++) {
            PotionKind kind = kinds[i];
            boolean isSelected = kind == safeSelected;
            rows.add(
                    new HubPanelView.Row(
                            (isSelected ? "▶ " : "") + PotionTexts.name(kind),
                            isSelected ? "選択中" : "クリックで選択",
                            PotionTexts.loreFirst(kind),
                            isSelected ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                            "select_pot_" + i));
        }

        List<HubPanelView.Action> actions =
                pending != null
                        ? List.of(
                                new HubPanelView.Action(
                                        pending.op() == PendingOp.GIVE
                                                ? ACTION_CONFIRM_GIVE
                                                : ACTION_CONFIRM_CLEAR,
                                        pending.op() == PendingOp.GIVE
                                                ? "確定: 配布実行"
                                                : "確定: 効果解除",
                                        HubPanelView.STYLE_DANGER,
                                        true),
                                new HubPanelView.Action(
                                        ACTION_CANCEL_OP,
                                        "キャンセル",
                                        HubPanelView.STYLE_SECONDARY,
                                        true))
                        : List.of(
                                new HubPanelView.Action(
                                        ACTION_REQ_GIVE,
                                        "ポーション配布",
                                        HubPanelView.STYLE_PRIMARY,
                                        true),
                                new HubPanelView.Action(
                                        ACTION_REQ_CLEAR,
                                        "効果解除",
                                        HubPanelView.STYLE_DANGER,
                                        true));

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】極端ポーション配布",
                "13種ポーション配布・対象プレイヤーの効果解除",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("極端ポーション一覧（クリック選択）", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false,
                new HubPanelView.Input(
                        "配布先プレイヤー名 [個数]（空欄=自分 1個）",
                        inputVal == null ? "" : inputVal,
                        HubPanelView.Input.MODE_TEXT,
                        48));
    }
}
