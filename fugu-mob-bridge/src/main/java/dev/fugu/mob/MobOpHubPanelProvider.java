package dev.fugu.mob;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** Inline companion panel provider for {@code op_rgbmob} (OP-only). */
public final class MobOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_rgbmob";
    public static final String PERMISSION = "fugumob.rgb.spawn";
    public static final String ACTION_REQ_SPAWN = "req_spawn";
    public static final String ACTION_CONFIRM_SPAWN = "confirm_spawn";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record MobOption(String key, String displayName, EntityType entityType) {}

    static final List<MobOption> MOBS =
            List.of(
                    new MobOption("zombie", "ゾンビ", EntityType.ZOMBIE),
                    new MobOption("husk", "ハスク", EntityType.HUSK),
                    new MobOption("drowned", "ドラウンド", EntityType.DROWNED),
                    new MobOption("skeleton", "スケルトン", EntityType.SKELETON),
                    new MobOption("stray", "ストレイ", EntityType.STRAY),
                    new MobOption("wither_skeleton", "ウィザースケルトン", EntityType.WITHER_SKELETON),
                    new MobOption("pillager", "ピリジャー", EntityType.PILLAGER),
                    new MobOption("vindicator", "ヴィンディケーター", EntityType.VINDICATOR),
                    new MobOption("piglin", "ピグリン", EntityType.PIGLIN),
                    new MobOption("zombified_piglin", "ゾンビピグリン", EntityType.ZOMBIFIED_PIGLIN));

    record PendingSpawn(MobOption mob, int amount) {}

    private final FuguMobBridgePlugin plugin;
    private final RainbowMobHandler rainbow;
    private final Map<UUID, Integer> selectedIndexByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, String> amountInputByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, PendingSpawn> pendingByAdmin = new ConcurrentHashMap<>();

    public MobOpHubPanelProvider(FuguMobBridgePlugin plugin, RainbowMobHandler rainbow) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.rainbow = Objects.requireNonNull(rainbow, "rainbow");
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
        selectedIndexByAdmin.remove(id);
        amountInputByAdmin.remove(id);
        pendingByAdmin.remove(id);
    }

    public void clearState() {
        selectedIndexByAdmin.clear();
        amountInputByAdmin.clear();
        pendingByAdmin.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || !player.hasPermission(PERMISSION)) {
            return permissionDeniedView();
        }
        UUID adminId = player.getUniqueId();
        int selectedIdx = Math.max(0, Math.min(MOBS.size() - 1, selectedIndexByAdmin.getOrDefault(adminId, 0)));
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;

        if (isAction) {
            String actionId = request.actionId();
            if (actionId.startsWith("select_mob_")) {
                int idx = parseIndexSuffix(actionId, "select_mob_");
                if (idx >= 0 && idx < MOBS.size()) {
                    selectedIdx = idx;
                    putBounded(selectedIndexByAdmin, adminId, idx);
                    pendingByAdmin.remove(adminId);
                    notice = "召喚モブを選択しました: " + MOBS.get(idx).displayName();
                    noticeTone = HubPanelView.TONE_INFO;
                }
            } else {
                switch (actionId) {
                    case ACTION_REQ_SPAWN -> {
                        String raw = request.input() == null ? "" : request.input().trim();
                        if (raw.isEmpty()) {
                            raw = "1";
                        }
                        putBounded(amountInputByAdmin, adminId, raw);
                        Integer amount = parseAmount(raw);
                        if (amount == null) {
                            notice = "召喚数は 1〜16 の整数で入力してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            MobOption mob = MOBS.get(selectedIdx);
                            putBounded(pendingByAdmin, adminId, new PendingSpawn(mob, amount));
                            notice =
                                    "確認: "
                                            + mob.displayName()
                                            + " ×"
                                            + amount
                                            + " を視線先へ召喚しますか？";
                            noticeTone = HubPanelView.TONE_WARN;
                        }
                    }
                    case ACTION_CONFIRM_SPAWN -> {
                        PendingSpawn pending = pendingByAdmin.remove(adminId);
                        if (pending == null) {
                            notice = "確認期限が切れました。もう一度『視線先に召喚』を押してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            int spawned = spawnRainbowMobs(player, pending.mob().entityType(), pending.amount());
                            notice =
                                    "RGBモブを召喚しました: "
                                            + pending.mob().displayName()
                                            + " ×"
                                            + spawned;
                            noticeTone = spawned > 0 ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN;
                        }
                    }
                    case ACTION_CANCEL_OP -> {
                        pendingByAdmin.remove(adminId);
                        notice = "召喚をキャンセルしました";
                        noticeTone = HubPanelView.TONE_INFO;
                    }
                    default -> {
                        // Refresh view.
                    }
                }
            }
        }

        PendingSpawn pending = pendingByAdmin.get(adminId);
        String amountInput = amountInputByAdmin.getOrDefault(adminId, "1");
        return buildView(selectedIdx, amountInput, pending != null).withNotice(notice, noticeTone, false);
    }

    private int spawnRainbowMobs(Player player, EntityType type, int amount) {
        Location at = player.getLocation().add(player.getLocation().getDirection().multiply(2.0));
        at.setY(at.getBlockY());
        int spawned = 0;
        for (int i = 0; i < amount; i++) {
            Location spot = at.clone().add((i % 4) * 0.6, 0, (i / 4) * 0.6);
            var entity = player.getWorld().spawnEntity(spot, type);
            if (!(entity instanceof LivingEntity living)) {
                entity.remove();
                continue;
            }
            rainbow.apply(living);
            spawned++;
        }
        return spawned;
    }

    static Integer parseAmount(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return 1;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val >= 1 && val <= 16 ? val : null;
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
                "【OP専用】RGBテストモブ召喚",
                "10種のRGBエンチャント付きテストモブを視線先に召喚",
                "停止中",
                HubPanelView.TONE_WARN,
                "RGBモブ召喚",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】RGBテストモブ召喚",
                "10種のRGBエンチャント付きテストモブを視線先に召喚",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                "RGBテストモブの召喚には fugumob.rgb.spawn が必要です");
    }

    static HubPanelView buildView(int selectedIdx, String amountInput, boolean confirming) {
        int safeIdx = Math.max(0, Math.min(MOBS.size() - 1, selectedIdx));
        MobOption selected = MOBS.get(safeIdx);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("モブ種類", MOBS.size() + "種", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("選択中", selected.displayName(), HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "召喚数入力",
                                (amountInput == null || amountInput.isBlank()) ? "1" : amountInput,
                                HubPanelView.TONE_INFO));

        List<HubPanelView.Row> mobRows = new ArrayList<>(MOBS.size());
        for (int i = 0; i < MOBS.size(); i++) {
            MobOption opt = MOBS.get(i);
            boolean isSel = i == safeIdx;
            mobRows.add(
                    new HubPanelView.Row(
                            (isSel ? "▶ " : "") + opt.displayName(),
                            isSel ? "選択中" : "クリックで選択",
                            "ID: " + opt.key(),
                            isSel ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                            "select_mob_" + i));
        }

        List<HubPanelView.Action> actions =
                confirming
                        ? List.of(
                                new HubPanelView.Action(
                                        ACTION_CONFIRM_SPAWN,
                                        "確定: 視線先に召喚",
                                        HubPanelView.STYLE_DANGER,
                                        true),
                                new HubPanelView.Action(
                                        ACTION_CANCEL_OP,
                                        "キャンセル",
                                        HubPanelView.STYLE_SECONDARY,
                                        true))
                        : List.of(
                                new HubPanelView.Action(
                                        ACTION_REQ_SPAWN,
                                        "視線先に召喚",
                                        HubPanelView.STYLE_PRIMARY,
                                        true));

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】RGBテストモブ召喚",
                "10種のRGBエンチャント付きテストモブを視線先に召喚",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("モブ種類一覧（クリック選択）", mobRows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false,
                new HubPanelView.Input(
                        "召喚数 (1-16)",
                        amountInput == null ? "1" : amountInput,
                        HubPanelView.Input.MODE_NUMBER,
                        4));
    }
}
