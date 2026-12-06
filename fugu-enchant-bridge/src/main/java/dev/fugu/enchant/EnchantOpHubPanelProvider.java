package dev.fugu.enchant;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;

/** Inline companion panel provider for {@code op_enchant} (OP-only). */
public final class EnchantOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_enchant";
    public static final String PERMISSION = "fugu.enchant.admin";
    public static final String ACTION_REQ_GIVE = "req_give";
    public static final String ACTION_CONFIRM_GIVE = "confirm_give";
    public static final String ACTION_CANCEL_OP = "cancel_op";

    private static final int MAX_TRACKED_PLAYERS = 1024;
    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    record Preset(String label, String commandArgs, String description) {}

    static final List<Preset> PRESETS =
            List.of(
                    new Preset("ダイヤ剣 鋭さ Lv10", "diamond_sword sharpness 10", "近接火力テスト用"),
                    new Preset("ダイヤツルハシ 効率強化 Lv10", "diamond_pickaxe efficiency 10", "採掘速度テスト用"),
                    new Preset("ダイヤ胸当て ダメージ軽減 Lv10", "diamond_chestplate protection 10", "防御軽減テスト用"),
                    new Preset("弓 射撃ダメージ増加 Lv10", "bow power 10", "遠距離火力テスト用"),
                    new Preset("トライデント 忠誠 Lv5", "trident loyalty 5", "投擲回収テスト用"),
                    new Preset("ネザライト剣 ドロップ増加 Lv10", "netherite_sword looting 10", "ドロップ増加テスト用"));

    record ParsedGiveInput(String materialToken, String enchantToken, int level, String playerToken) {}

    record PendingGive(Material material, Enchantment enchant, int level, UUID targetId, String targetName) {}

    private final FuguEnchantBridgePlugin plugin;
    private final Map<UUID, String> inputByAdmin = new ConcurrentHashMap<>();
    private final Map<UUID, PendingGive> pendingByAdmin = new ConcurrentHashMap<>();

    public EnchantOpHubPanelProvider(FuguEnchantBridgePlugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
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
        inputByAdmin.remove(id);
        pendingByAdmin.remove(id);
    }

    public void clearState() {
        inputByAdmin.clear();
        pendingByAdmin.clear();
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        Player admin = Bukkit.getPlayer(request.playerId());
        if (admin == null || !admin.isOnline() || !admin.hasPermission(PERMISSION)) {
            return permissionDeniedView();
        }
        UUID adminId = admin.getUniqueId();
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;

        if (isAction) {
            String actionId = request.actionId();
            if (actionId.startsWith("preset_")) {
                int idx = parseIndexSuffix(actionId, "preset_");
                if (idx >= 0 && idx < PRESETS.size()) {
                    Preset p = PRESETS.get(idx);
                    putBounded(inputByAdmin, adminId, p.commandArgs());
                    pendingByAdmin.remove(adminId);
                    notice = "プリセットを入力欄へセットしました: " + p.label();
                    noticeTone = HubPanelView.TONE_INFO;
                }
            } else {
                switch (actionId) {
                    case ACTION_REQ_GIVE -> {
                        String raw = request.input() == null ? "" : request.input().trim();
                        putBounded(inputByAdmin, adminId, raw);
                        ParsedGiveInput parsed = parseInput(raw);
                        if (parsed == null) {
                            notice = "形式が不正です。例: diamond_sword sharpness 10 [プレイヤー名]";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            Material mat = EnchantGiveItems.resolveMaterial(parsed.materialToken());
                            Enchantment enc = EnchantGiveItems.resolveEnchantment(parsed.enchantToken());
                            Player target =
                                    parsed.playerToken().isEmpty()
                                            ? admin
                                            : Bukkit.getPlayerExact(parsed.playerToken());
                            if (mat == null) {
                                notice = "不明または禁止されたアイテム: " + parsed.materialToken();
                                noticeTone = HubPanelView.TONE_WARN;
                            } else if (enc == null) {
                                notice = "不明なエンチャント: " + parsed.enchantToken();
                                noticeTone = HubPanelView.TONE_WARN;
                            } else if (target == null || !target.isOnline()) {
                                notice = "オンラインプレイヤーが見つかりません: " + parsed.playerToken();
                                noticeTone = HubPanelView.TONE_WARN;
                            } else {
                                putBounded(
                                        pendingByAdmin,
                                        adminId,
                                        new PendingGive(
                                                mat,
                                                enc,
                                                parsed.level(),
                                                target.getUniqueId(),
                                                target.getName()));
                                notice =
                                        "確認: "
                                                + target.getName()
                                                + " へ "
                                                + mat.name().toLowerCase(Locale.ROOT)
                                                + " + "
                                                + enc.getKey().getKey()
                                                + " Lv"
                                                + parsed.level()
                                                + " を配布しますか？";
                                noticeTone = HubPanelView.TONE_WARN;
                            }
                        }
                    }
                    case ACTION_CONFIRM_GIVE -> {
                        PendingGive pending = pendingByAdmin.remove(adminId);
                        if (pending == null) {
                            notice = "確認期限が切れました。もう一度『エンチャント配布』を押してください";
                            noticeTone = HubPanelView.TONE_WARN;
                        } else {
                            Player target = Bukkit.getPlayer(pending.targetId());
                            if (target == null || !target.isOnline()) {
                                notice = "対象プレイヤーがオフラインです";
                                noticeTone = HubPanelView.TONE_WARN;
                            } else {
                                ItemStack stack =
                                        EnchantGiveItems.build(
                                                pending.material(),
                                                pending.enchant(),
                                                pending.level(),
                                                plugin.bridgeConfig(),
                                                plugin,
                                                plugin.loreService());
                                var leftover = target.getInventory().addItem(stack);
                                for (ItemStack drop : leftover.values()) {
                                    target.getWorld().dropItemNaturally(target.getLocation(), drop);
                                }
                                String itemDesc =
                                        pending.material().name().toLowerCase(Locale.ROOT)
                                                + " + "
                                                + pending.enchant().getKey().getKey()
                                                + " Lv"
                                                + pending.level();
                                notice = "配布しました: " + itemDesc + " → " + target.getName();
                                noticeTone = HubPanelView.TONE_OK;
                                if (!target.getUniqueId().equals(adminId)) {
                                    target.sendMessage("§a運営付与: " + itemDesc);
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

        PendingGive pending = pendingByAdmin.get(adminId);
        String inputVal = inputByAdmin.getOrDefault(adminId, PRESETS.get(0).commandArgs());
        return buildView(inputVal, pending != null).withNotice(notice, noticeTone, false);
    }

    static ParsedGiveInput parseInput(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String[] parts = trimmed.split("\\s+");
        if (parts.length < 3 || parts.length > 4) {
            return null;
        }
        int level;
        try {
            level = Integer.parseInt(parts[2]);
        } catch (NumberFormatException ex) {
            return null;
        }
        if (level < 1 || level > 10_000) {
            return null;
        }
        String playerToken = parts.length == 4 ? parts[3] : "";
        return new ParsedGiveInput(parts[0], parts[1], level, playerToken);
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
                "【OP専用】特殊エンチャント配布",
                "任意アイテムへ上限超えエンチャントを付与して配布",
                "停止中",
                HubPanelView.TONE_WARN,
                "エンチャント配布",
                "状態",
                "停止中",
                "プラグインが停止しているため操作できません");
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】特殊エンチャント配布",
                "任意アイテムへ上限超えエンチャントを付与して配布",
                "OP専用・権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス拒否",
                "権限不足",
                PERMISSION,
                "特殊エンチャント配布には fugu.enchant.admin が必要です");
    }

    static HubPanelView buildView(String inputVal, boolean confirming) {
        String safeInput = inputVal == null ? "" : inputVal;
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("プリセット", PRESETS.size() + "種", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "入力状態",
                                safeInput.isBlank() ? "未入力" : "設定済み",
                                safeInput.isBlank() ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> presetRows = new ArrayList<>(PRESETS.size());
        for (int i = 0; i < PRESETS.size(); i++) {
            Preset p = PRESETS.get(i);
            boolean active = p.commandArgs().equalsIgnoreCase(safeInput.trim());
            presetRows.add(
                    new HubPanelView.Row(
                            (active ? "▶ " : "") + p.label(),
                            p.commandArgs(),
                            p.description(),
                            active ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO,
                            "preset_" + i));
        }

        List<HubPanelView.Action> actions =
                confirming
                        ? List.of(
                                new HubPanelView.Action(
                                        ACTION_CONFIRM_GIVE,
                                        "確定: エンチャント付与配布",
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
                                        "エンチャント配布",
                                        HubPanelView.STYLE_PRIMARY,
                                        true));

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】特殊エンチャント配布",
                "任意アイテムへ上限超えエンチャントを付与して配布",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("代表プリセット（クリックで入力欄へ反映）", presetRows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false,
                new HubPanelView.Input(
                        "素材 エンチャ レベル [相手]（例: diamond_sword sharpness 10）",
                        safeInput,
                        HubPanelView.Input.MODE_TEXT,
                        64));
    }
}
