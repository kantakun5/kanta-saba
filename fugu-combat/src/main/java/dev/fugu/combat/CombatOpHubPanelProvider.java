package dev.fugu.combat;

import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.combat.core.HunterSkills;
import dev.fugu.combat.core.Rarity;
import dev.fugu.combat.core.SkillDefinition;
import dev.fugu.combat.core.SkillItem;
import dev.fugu.combat.core.StatRoll;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * B-138 inline companion panel provider for {@code op_combat} (OP専用).
 */
public final class CombatOpHubPanelProvider implements HubPanelProvider, Listener {
    public static final String ENTRY_ID = "op_combat";
    public static final String PERMISSION = "fugu.combat.admin";

    private static final Set<String> SUPPORTED = Set.of(ENTRY_ID);

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    record SkillCooldownRow(String id, String name, long remainingMillis) {}

    record CombatOpSnapshot(
            int souls,
            int soulCap,
            int proofs,
            String eliteSummary,
            List<SkillCooldownRow> cooldowns) {}

    interface RuntimePort {
        boolean isEnabled();

        boolean isPrimaryThread();

        void scheduleSync(Runnable task);

        Access checkAccess(UUID playerId);

        CombatOpSnapshot capture(UUID playerId);

        void spawnElite(UUID playerId);

        int setSouls(UUID playerId, int amount);

        int setProofs(UUID playerId, int amount);

        boolean giveSkill(UUID playerId, String skillIdOrName);
    }

    private final RuntimePort runtime;
    private final ConcurrentHashMap<UUID, String> selectedSkills = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Boolean> confirmSpawnElite = new ConcurrentHashMap<>();

    public CombatOpHubPanelProvider(
            JavaPlugin plugin,
            CrazyEliteService crazy,
            SoulService souls,
            SkillForgeService forgeService,
            CooldownService cooldowns,
            SkillItemFactory itemFactory) {
        this(new BukkitRuntimePort(plugin, crazy, souls, forgeService, cooldowns, itemFactory));
    }

    CombatOpHubPanelProvider(RuntimePort runtime) {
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

    public void clearPlayer(UUID playerId) {
        if (playerId != null) {
            selectedSkills.remove(playerId);
            confirmSpawnElite.remove(playerId);
        }
    }

    public void clearAll() {
        selectedSkills.clear();
        confirmSpawnElite.clear();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            clearPlayer(event.getPlayer().getUniqueId());
        }
    }

    private void runOnMain(CompletableFuture<HubPanelView> future, String entryId, Runnable task) {
        if (!runtime.isEnabled()) {
            future.complete(stoppedView(entryId));
            return;
        }
        if (runtime.isPrimaryThread()) {
            task.run();
            return;
        }
        try {
            runtime.scheduleSync(task);
        } catch (RuntimeException ex) {
            future.complete(stoppedView(entryId));
        }
    }

    private HubPanelView handleOnMain(HubPanelRequest request, boolean isAction) {
        if (!ENTRY_ID.equals(request.entryId())) {
            return HubPanelView.message(
                    request.entryId(),
                    "【OP専用】戦闘・スキル管理",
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
            return permissionDeniedView();
        }
        if (access == Access.OFFLINE) {
            return offlineView();
        }

        UUID playerId = request.playerId();
        CombatOpSnapshot snap = runtime.capture(playerId);
        String selectedSkill = selectedSkills.getOrDefault(playerId, defaultSkillId(snap));
        boolean pendingSpawn = Boolean.TRUE.equals(confirmSpawnElite.get(playerId));
        String notice = "";
        String noticeTone = HubPanelView.TONE_INFO;

        if (isAction && request.hasAction()) {
            String actionId = request.actionId();
            if ("cancel_confirm".equals(actionId)) {
                pendingSpawn = false;
                confirmSpawnElite.remove(playerId);
                notice = "強化モブ召喚の確認をキャンセルしました";
            } else if (actionId.startsWith("select_skill_")) {
                pendingSpawn = false;
                confirmSpawnElite.remove(playerId);
                Integer idx = parseTrailingIndex(actionId, "select_skill_", snap.cooldowns().size());
                if (idx != null) {
                    SkillCooldownRow chosen = snap.cooldowns().get(idx);
                    selectedSkill = chosen.id();
                    selectedSkills.put(playerId, selectedSkill);
                    notice = "配布対象スキルを選択しました: " + chosen.name() + " (" + chosen.id() + ")";
                    noticeTone = HubPanelView.TONE_OK;
                } else {
                    notice = "対象のスキルが見つかりません";
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("req_spawn_elite".equals(actionId)) {
                pendingSpawn = true;
                confirmSpawnElite.put(playerId, Boolean.TRUE);
                notice = "【確認】現在位置付近へ強化イカれモブを召喚します。確定ボタンをもう一度押してください";
                noticeTone = HubPanelView.TONE_WARN;
            } else if ("confirm_spawn_elite".equals(actionId)) {
                if (!pendingSpawn) {
                    notice = "先に『強化モブ召喚』を押して確認状態にしてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    pendingSpawn = false;
                    confirmSpawnElite.remove(playerId);
                    runtime.spawnElite(playerId);
                    notice = "強化イカれモブを召喚しました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("set_souls".equals(actionId)) {
                pendingSpawn = false;
                confirmSpawnElite.remove(playerId);
                Integer amount = parseNonNegativeInt(request.input());
                if (amount == null) {
                    notice = "ソウル数（0以上の整数）を入力欄に入れてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    int actual = runtime.setSouls(playerId, amount);
                    snap = runtime.capture(playerId);
                    notice = "ソウル数を " + actual + " / " + snap.soulCap() + " に設定しました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("set_proofs".equals(actionId)) {
                pendingSpawn = false;
                confirmSpawnElite.remove(playerId);
                Integer amount = parseNonNegativeInt(request.input());
                if (amount == null) {
                    notice = "狩人の証の数（0以上の整数）を入力欄に入れてください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else {
                    int actual = runtime.setProofs(playerId, amount);
                    snap = runtime.capture(playerId);
                    notice = "狩人の証を " + actual + " 個に設定しました";
                    noticeTone = HubPanelView.TONE_OK;
                }
            } else if ("give_skill".equals(actionId)) {
                pendingSpawn = false;
                confirmSpawnElite.remove(playerId);
                String targetSkill = request.hasInput() && !request.input().trim().isEmpty()
                        ? request.input().trim()
                        : selectedSkill;
                if (targetSkill == null || targetSkill.isBlank()) {
                    notice = "スキルIDを入力するか、下のスキル一覧から選択してください";
                    noticeTone = HubPanelView.TONE_WARN;
                } else if (runtime.giveSkill(playerId, targetSkill)) {
                    notice = "スキルアイテムを付与しました: " + targetSkill;
                    noticeTone = HubPanelView.TONE_OK;
                } else {
                    notice = "不明なスキルIDです: " + targetSkill;
                    noticeTone = HubPanelView.TONE_WARN;
                }
            } else if ("refresh".equals(actionId)) {
                pendingSpawn = false;
                confirmSpawnElite.remove(playerId);
                notice = "最新状態に更新しました";
            } else {
                pendingSpawn = false;
                confirmSpawnElite.remove(playerId);
                notice = "不明な操作です";
                noticeTone = HubPanelView.TONE_WARN;
            }
        }

        return buildView(request.playerName(), snap, selectedSkill, pendingSpawn, notice, noticeTone);
    }

    static HubPanelView buildView(
            String playerName,
            CombatOpSnapshot snap,
            String selectedSkillId,
            boolean pendingSpawn,
            String notice,
            String noticeTone) {
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("ソウル", snap.souls() + " / " + snap.soulCap(), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("狩人の証", snap.proofs() + "個", HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("選択スキル", selectedSkillId == null || selectedSkillId.isBlank() ? "なし" : selectedSkillId, HubPanelView.TONE_OK),
                        new HubPanelView.Metric("スキル数", snap.cooldowns().size() + "種", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (pendingSpawn) {
            rows.add(
                    new HubPanelView.Row(
                            "確認待ち: 強化モブ召喚",
                            "クリックでキャンセル",
                            "誤操作防止の2段階確認中です",
                            HubPanelView.TONE_WARN,
                            "cancel_confirm"));
        }
        rows.add(new HubPanelView.Row("強化モブ設定", snap.eliteSummary(), "テスト召喚は現在地に出現します", HubPanelView.TONE_INFO));
        for (int i = 0; i < snap.cooldowns().size(); i++) {
            SkillCooldownRow cd = snap.cooldowns().get(i);
            boolean selected = cd.id().equals(selectedSkillId);
            String cdText = cd.remainingMillis() <= 0L
                    ? "準備OK"
                    : String.format(Locale.ROOT, "CD %.1fs", cd.remainingMillis() / 1000.0d);
            rows.add(
                    new HubPanelView.Row(
                            (selected ? "▶ " : "") + cd.name() + " (" + cd.id() + ")",
                            cdText,
                            "クリックで配布対象スキルに選択",
                            selected ? HubPanelView.TONE_OK : (cd.remainingMillis() > 0L ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO),
                            "select_skill_" + i));
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                pendingSpawn ? "confirm_spawn_elite" : "req_spawn_elite",
                                pendingSpawn ? "確定: 強化モブ召喚" : "強化モブ召喚",
                                HubPanelView.STYLE_DANGER,
                                true),
                        new HubPanelView.Action("set_souls", "ソウル設定", HubPanelView.STYLE_SECONDARY, true),
                        new HubPanelView.Action("set_proofs", "証の数設定", HubPanelView.STYLE_SECONDARY, true),
                        new HubPanelView.Action("give_skill", "スキル付与", HubPanelView.STYLE_PRIMARY, true),
                        new HubPanelView.Action("refresh", "更新", HubPanelView.STYLE_SECONDARY, true));

        HubPanelView.Input input =
                new HubPanelView.Input("数値(ソウル/証) または スキルID", "", HubPanelView.Input.MODE_TEXT, 48);

        return new HubPanelView(
                ENTRY_ID,
                "【OP専用】戦闘・スキル・強化モブ管理",
                (playerName == null || playerName.isBlank() ? "" : playerName + " ・ ") + "OP専用管理パネル",
                "OP専用",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("スキルCD・選択（クリックで付与対象選択）", rows)),
                actions,
                notice,
                noticeTone,
                false,
                input);
    }

    private static String defaultSkillId(CombatOpSnapshot snap) {
        if (snap == null || snap.cooldowns().isEmpty()) {
            return HunterSkills.RAPID;
        }
        return snap.cooldowns().get(0).id();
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

    private static Integer parseNonNegativeInt(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            int val = Integer.parseInt(raw.trim());
            return val >= 0 ? val : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static HubPanelView permissionDeniedView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】戦闘・スキル・強化モブ管理",
                "",
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス制限",
                "権限",
                "不足 (" + PERMISSION + ")",
                "この項目を閲覧する権限がありません");
    }

    static HubPanelView offlineView() {
        return HubPanelView.message(
                ENTRY_ID,
                "【OP専用】戦闘・スキル・強化モブ管理",
                "",
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "プレイヤー",
                "オフライン",
                "オンライン時に再度開いてください");
    }

    static HubPanelView stoppedView(String entryId) {
        return HubPanelView.message(
                entryId,
                "【OP専用】戦闘・スキル・強化モブ管理",
                "",
                "停止中",
                HubPanelView.TONE_WARN,
                "状態",
                "プラグイン",
                "停止中",
                "プラグインが停止しているため表示できません");
    }

    private static final class BukkitRuntimePort implements RuntimePort {
        private final JavaPlugin plugin;
        private final CrazyEliteService crazy;
        private final SoulService souls;
        private final SkillForgeService forgeService;
        private final CooldownService cooldowns;
        private final SkillItemFactory itemFactory;

        private BukkitRuntimePort(
                JavaPlugin plugin,
                CrazyEliteService crazy,
                SoulService souls,
                SkillForgeService forgeService,
                CooldownService cooldowns,
                SkillItemFactory itemFactory) {
            this.plugin = Objects.requireNonNull(plugin, "plugin");
            this.crazy = crazy;
            this.souls = souls;
            this.forgeService = forgeService;
            this.cooldowns = cooldowns;
            this.itemFactory = itemFactory;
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
            if (Bukkit.getServer() == null) {
                return Access.OFFLINE;
            }
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return Access.OFFLINE;
            }
            return player.hasPermission(PERMISSION) ? Access.ALLOWED : Access.DENIED;
        }

        @Override
        public CombatOpSnapshot capture(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            int curSouls = (player != null && souls != null) ? souls.souls(player) : 0;
            int cap = (player != null && souls != null) ? souls.cap(player) : 100;
            int curProofs = (player != null && forgeService != null) ? forgeService.proofs(player) : 0;
            String eliteDesc = crazy != null ? crazy.describe() : "無効";
            List<SkillCooldownRow> rows = new ArrayList<>();
            for (SkillDefinition def : HunterSkills.all()) {
                long rem = cooldowns != null ? cooldowns.remainingMillis(playerId, def.id()) : 0L;
                rows.add(new SkillCooldownRow(def.id(), def.name(), rem));
            }
            return new CombatOpSnapshot(curSouls, cap, curProofs, eliteDesc, List.copyOf(rows));
        }

        @Override
        public void spawnElite(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player != null && player.isOnline() && crazy != null) {
                crazy.spawnTest(player);
            }
        }

        @Override
        public int setSouls(UUID playerId, int amount) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || souls == null) {
                return 0;
            }
            souls.set(player, amount);
            return souls.souls(player);
        }

        @Override
        public int setProofs(UUID playerId, int amount) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || forgeService == null) {
                return 0;
            }
            int clamped = Math.max(0, Math.min(999, amount));
            forgeService.setProofs(player, clamped);
            return forgeService.proofs(player);
        }

        @Override
        public boolean giveSkill(UUID playerId, String skillIdOrName) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline() || itemFactory == null || skillIdOrName == null) {
                return false;
            }
            SkillDefinition definition =
                    HunterSkills.byId(skillIdOrName)
                            .orElseGet(
                                    () ->
                                            HunterSkills.all().stream()
                                                    .filter(
                                                            d ->
                                                                    d.id().equalsIgnoreCase(skillIdOrName)
                                                                            || d.name().equalsIgnoreCase(skillIdOrName))
                                                    .findFirst()
                                                    .orElse(null));
            if (definition == null) {
                return false;
            }
            SkillItem item =
                    new SkillItem(
                            definition.id(),
                            1,
                            Rarity.COMMON,
                            Rarity.COMMON.uniqueTier(),
                            StatRoll.roll(Rarity.COMMON, ThreadLocalRandom.current()));
            ItemStack stack = itemFactory.create(item);
            if (stack == null) {
                return false;
            }
            if (!player.getInventory().addItem(stack).isEmpty()) {
                player.getWorld().dropItemNaturally(player.getLocation(), stack);
            }
            return true;
        }
    }
}
