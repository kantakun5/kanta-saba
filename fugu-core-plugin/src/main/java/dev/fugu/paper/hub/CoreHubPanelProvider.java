package dev.fugu.paper.hub;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import dev.fugu.companion.bridge.CoordinateShareService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.paper.FuguCorePlugin;
import dev.fugu.paper.claim.PlayerdataPaths;
import dev.fugu.paper.companion.CompanionHudPublisher;
import dev.fugu.paper.companion.CoordinateShareBridge;
import dev.fugu.paper.difficulty.MobDayCap;
import dev.fugu.paper.difficulty.ServerDayService;
import dev.fugu.paper.reward.DailyChallengeService;
import dev.fugu.vault.VaultAmountConverter;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * B-176 {@link HubPanelProvider} for FuguCore inline panels on current main: {@code fugu_mailbox},
 * {@code fugu_claim}, {@code hud}, {@code coords_gui}, {@code difficulty}, and {@code op_core}.
 */
public final class CoreHubPanelProvider implements HubPanelProvider {
    public static final String ENTRY_MAILBOX = "fugu_mailbox";
    public static final String ENTRY_CLAIM = "fugu_claim";
    public static final String ENTRY_HUD = "hud";
    public static final String ENTRY_COORDS = "coords_gui";
    public static final String ENTRY_DIFFICULTY = "difficulty";
    public static final String ENTRY_OP_CORE = "op_core";

    public static final String MAINTENANCE_MESSAGE =
            "現在サーバーはメンテナンス中です。しばらく待ってから再度お試しください。";

    public static final String LEDGER_STOP_MESSAGE =
            "受け取りは停止しています。復元台帳の確認後に再度お試しください。";

    // fugu_mailbox / fugu_claim actions
    public static final String ACTION_CLAIM_ALL = "claim_all";

    // hud actions
    public static final String ACTION_TOGGLE_MONEY = "toggle_money";
    public static final String ACTION_TOGGLE_STATS = "toggle_stats";
    public static final String ACTION_TOGGLE_PERF = "toggle_perf";
    public static final String ACTION_OPEN_HUD_EDITOR = "open_hud_editor";

    // coords_gui actions
    public static final String ACTION_SHARE_NOW = "share_now";
    public static final String ACTION_VIS_PUBLIC = "vis_public";
    public static final String ACTION_VIS_APPROX = "vis_approx";
    public static final String ACTION_VIS_PARTY = "vis_party";
    public static final String ACTION_VIS_HIDDEN = "vis_hidden";

    // difficulty actions
    public static final String ACTION_REFRESH = "refresh";

    // op_core actions (all match ^[a-z0-9_]{1,32}$)
    public static final String ACTION_OP_SELFTEST = "run_selftest";
    public static final String ACTION_OP_REQ_SETDAY = "req_setday";
    public static final String ACTION_OP_CONFIRM_SETDAY = "confirm_setday";
    public static final String ACTION_OP_REQ_ASYNCREWARD = "req_asyncreward";
    public static final String ACTION_OP_CONFIRM_ASYNCREWARD = "confirm_asyncreward";
    public static final String ACTION_OP_REQ_SMOKE_DAILY = "req_smoke_daily";
    public static final String ACTION_OP_CONFIRM_SMOKE_DAILY = "confirm_smoke_daily";
    public static final String ACTION_OP_CANCEL = "cancel_op";

    public static final String PERMISSION_COMMAND = "fugu.command";
    public static final String PERMISSION_HUD = "fugu.hud.use";
    public static final String PERMISSION_COORDS_SHARE = "fugu.coords.share";
    public static final String PERMISSION_COORDS_VISIBILITY = "fugu.coords.visibility";
    public static final String PERMISSION_DIFFICULTY_VIEW = "fugu.difficulty.view";
    public static final String PERMISSION_DIFFICULTY_ADMIN = "fugu.difficulty.admin";
    public static final String PERMISSION_ADMIN = "fugu.admin";

    private static final int MAX_SETDAY = 10_000;
    private static final long MAX_TEST_REWARD_MINOR = 100_000_000L;

    private static final Set<String> SUPPORTED_ENTRY_IDS =
            Set.of(
                    ENTRY_MAILBOX,
                    ENTRY_CLAIM,
                    ENTRY_HUD,
                    ENTRY_COORDS,
                    ENTRY_DIFFICULTY,
                    ENTRY_OP_CORE);

    enum Access {
        ALLOWED,
        DENIED,
        OFFLINE
    }

    record PlayerState(Access access) {}

    public record ClaimBatchOutcome(
            int claimed,
            List<String> summaries,
            boolean empty,
            boolean inventoryFull,
            String stopReason,
            boolean asyncStarted) {
        public ClaimBatchOutcome {
            summaries = summaries == null ? List.of() : List.copyOf(summaries);
            stopReason = stopReason == null ? "" : stopReason;
        }

        public ClaimBatchOutcome(
                int claimed,
                List<String> summaries,
                boolean empty,
                boolean inventoryFull,
                String stopReason) {
            this(claimed, summaries, empty, inventoryFull, stopReason, false);
        }
    }

    record HudSnapshot(
            boolean moneyVisible,
            boolean statsVisible,
            boolean perfVisible,
            boolean isOp,
            double tps,
            double mspt) {}

    record CoordsSnapshot(
            String worldName,
            double x,
            double y,
            double z,
            CoordinateShareService.Visibility visibility,
            boolean canShare,
            boolean canChangeVisibility) {}

    record DifficultySnapshot(ServerDayCore.State state, MobDayCap scaling) {}

    record ControlStatusSnapshot(
            String localState,
            String deploymentId,
            long epoch,
            boolean economyActive,
            int currentDay,
            int openHoldsCount) {}

    record ActionOutcome(boolean ok, String message) {}

    interface Runtime {
        boolean isPrimaryThread();

        void runOnMain(Runnable task);

        void runAsync(Runnable task);

        PlayerState inspectPlayer(UUID playerId);

        boolean isEconomyActive();

        /**
         * B-238: external restore-ledger verification state. When {@code false}, mailbox/claim
         * panels stop entirely (no receive link, no claim action) until an administrator
         * repairs the ledger. Defaults to {@code true} for test doubles.
         */
        default boolean isClaimProofLedgerEnabled() {
            return true;
        }

        EntitlementService entitlementService();

        ControlContext controlContext();

        ClaimBatchOutcome claimAll(UUID playerId);

        default boolean hasPermission(UUID playerId, String permission) {
            PlayerState state = inspectPlayer(playerId);
            return state != null && state.access() == Access.ALLOWED;
        }

        default boolean isOp(UUID playerId) {
            return false;
        }

        default int currencyScale() {
            return 2;
        }

        default HudSnapshot hudSnapshot(UUID playerId) {
            return null;
        }

        default boolean toggleHud(UUID playerId, String noticeType) {
            return false;
        }

        default CoordsSnapshot coordsSnapshot(UUID playerId) {
            return null;
        }

        default ActionOutcome shareCoordsNow(UUID playerId) {
            return new ActionOutcome(false, "座標機能は利用できません。");
        }

        default ActionOutcome setCoordsVisibility(
                UUID playerId, CoordinateShareService.Visibility visibility) {
            return new ActionOutcome(false, "座標機能は利用できません。");
        }

        default DifficultySnapshot difficultySnapshot() {
            return null;
        }

        default DifficultySnapshot setServerDay(int day) {
            return null;
        }

        default ControlStatusSnapshot controlStatusSnapshot(UUID playerId) {
            ControlContext ctx = controlContext();
            return new ControlStatusSnapshot(
                    isEconomyActive() ? "ACTIVE" : "MAINTENANCE",
                    ctx == null ? "unknown" : ctx.deploymentId().value(),
                    ctx == null ? 0L : ctx.controlEpoch(),
                    isEconomyActive(),
                    1,
                    0);
        }

        default String runSelftest() {
            return "selftest: unavailable";
        }

        default CompletableFuture<ActionOutcome> grantAsyncTestReward(UUID playerId, long minor) {
            return CompletableFuture.completedFuture(
                    new ActionOutcome(false, "CurrencyService が利用できません。"));
        }

        default ActionOutcome smokeCompleteDaily(UUID playerId) {
            return new ActionOutcome(false, "DailyChallengeService が利用できません。");
        }
    }

    /**
     * Turns mailbox rows ({@code entitlementType} + {@code payloadJson}) into Japanese one-liners.
     * Never leaks raw JSON, {@code item_b64}, {@code entitlementId} UUID, or internal {@code fugu:}
     * keys.
     */
    public static final class MailboxFormatter {
        public static final String EMPTY = "未受取の郵便はありません。";
        public static final String CLAIM_EMPTY = "受け取れる郵便がありません。";
        public static final String UNKNOWN_LABEL = "特典アイテム";

        private static final Map<String, String> KNOWN_IDS = new LinkedHashMap<>();
        private static final Map<String, String> MATERIAL_JA = new LinkedHashMap<>();

        static {
            KNOWN_IDS.put("fugu:gacha_ticket_common", "ガチャチケット（コモン）");
            KNOWN_IDS.put("fugu:gacha_ticket_uncommon", "ガチャチケット（アンコモン）");
            KNOWN_IDS.put("fugu:gacha_ticket_rare", "ガチャチケット（レア）");
            KNOWN_IDS.put("fugu:gacha_ticket_epic", "ガチャチケット（エピック）");
            KNOWN_IDS.put("fugu:gacha_ticket_legendary", "ガチャチケット（レジェンダリー）");
            KNOWN_IDS.put("fugu:gacha_ticket_ultimate", "ガチャチケット（アルティメット）");
            KNOWN_IDS.put("fugu:gacha_ticket_godlike", "ガチャチケット（ゴッド）");
            KNOWN_IDS.put("fugu:gacha_ticket_dirt", "ガチャチケット（ダート）");
            KNOWN_IDS.put("fugu:gacha_ticket_morimori", "ガチャチケット（かんたもりもり）");
            KNOWN_IDS.put("fugu:gacha_ticket_poteto", "ガチャチケット（ポテト）");
            KNOWN_IDS.put("fugu:gacha_ticket_gokujo", "ガチャチケット（極上）");
            KNOWN_IDS.put("fugu:skill_item", "スキルアイテム");
            KNOWN_IDS.put("fugu:trader_delivery", "トレーダー納品の報酬");
            KNOWN_IDS.put("fugu:raid_loot", "レイドの戦利品");

            MATERIAL_JA.put("diamond", "ダイヤモンド");
            MATERIAL_JA.put("diamond_block", "ダイヤモンドブロック");
            MATERIAL_JA.put("netherite_ingot", "ネザライトインゴット");
            MATERIAL_JA.put("netherite_scrap", "ネザライトの欠片");
            MATERIAL_JA.put("emerald", "エメラルド");
            MATERIAL_JA.put("gold_ingot", "金インゴット");
            MATERIAL_JA.put("iron_ingot", "鉄インゴット");
            MATERIAL_JA.put("copper_ingot", "銅インゴット");
            MATERIAL_JA.put("coal", "石炭");
            MATERIAL_JA.put("redstone", "レッドストーン");
            MATERIAL_JA.put("lapis_lazuli", "ラピスラズリ");
            MATERIAL_JA.put("quartz", "ネザークォーツ");
            MATERIAL_JA.put("amethyst_shard", "アメジストの欠片");
            MATERIAL_JA.put("echo_shard", "エコーの欠片");
            MATERIAL_JA.put("paper", "紙");
            MATERIAL_JA.put("book", "本");
            MATERIAL_JA.put("enchanted_book", "エンチャントの本");
            MATERIAL_JA.put("wheat", "小麦");
            MATERIAL_JA.put("bread", "パン");
            MATERIAL_JA.put("apple", "リンゴ");
            MATERIAL_JA.put("golden_apple", "金のリンゴ");
            MATERIAL_JA.put("cooked_beef", "ステーキ");
            MATERIAL_JA.put("oak_log", "オークの原木");
            MATERIAL_JA.put("cobblestone", "丸石");
            MATERIAL_JA.put("gunpowder", "火薬");
            MATERIAL_JA.put("ender_pearl", "エンダーパール");
            MATERIAL_JA.put("blaze_rod", "ブレイズロッド");
            MATERIAL_JA.put("totem_of_undying", "不死のトーテム");
            MATERIAL_JA.put("elytra", "エリトラ");
        }

        private final int currencyScale;

        public MailboxFormatter(int currencyScale) {
            this.currencyScale = Math.max(0, Math.min(6, currencyScale));
        }

        public record Summary(int totalCount, long coinTotalMinor, int itemCount) {}

        private record ParsedEntry(boolean isCoin, long coinMinor, String description) {}

        public Summary summarize(List<EntitlementService.MailboxEntry> entries) {
            if (entries == null || entries.isEmpty()) {
                return new Summary(0, 0L, 0);
            }
            long coinTotal = 0L;
            int itemCount = 0;
            for (EntitlementService.MailboxEntry entry : entries) {
                ParsedEntry parsed = parseEntry(entry);
                if (parsed.isCoin()) {
                    coinTotal = saturatingAdd(coinTotal, Math.max(0L, parsed.coinMinor()));
                } else {
                    itemCount++;
                }
            }
            return new Summary(entries.size(), coinTotal, itemCount);
        }

        public String describe(EntitlementService.MailboxEntry entry) {
            return parseEntry(entry).description();
        }

        public String formatCoins(long amountMinor) {
            BigDecimal major = BigDecimal.valueOf(amountMinor, currencyScale);
            String text = major.stripTrailingZeros().toPlainString();
            return text.isEmpty() ? "0" : text;
        }

        private ParsedEntry parseEntry(EntitlementService.MailboxEntry entry) {
            if (entry == null) {
                return new ParsedEntry(false, 0L, UNKNOWN_LABEL);
            }
            String type =
                    entry.entitlementType() == null
                            ? ""
                            : entry.entitlementType().toLowerCase(Locale.ROOT);
            String payload = entry.payloadJson() == null ? "" : entry.payloadJson();

            Long amountMinor = longField(payload, "amount_minor");
            if (amountMinor == null) {
                amountMinor = longField(payload, "amount");
            }
            String itemId = stringField(payload, "id");
            if (itemId == null || itemId.isBlank()) {
                itemId = stringField(payload, "material");
            }
            boolean coinType =
                    type.contains("coin") || type.contains("currency") || type.contains("money");
            boolean hasItem = itemId != null && !itemId.isBlank();
            if (hasItem && !(coinType && amountMinor != null)) {
                Integer explicitCount = intField(payload, "count", null);
                if (explicitCount == null) {
                    explicitCount = intField(payload, "amount", null);
                }
                String label = itemLabel(itemId, stringField(payload, "item_name"));
                if (UNKNOWN_LABEL.equals(label) && explicitCount == null) {
                    return new ParsedEntry(false, 0L, UNKNOWN_LABEL);
                }
                int count = explicitCount == null ? 1 : Math.max(1, explicitCount);
                return new ParsedEntry(false, 0L, label + " ×" + count);
            }
            if (amountMinor != null) {
                return new ParsedEntry(true, amountMinor, "コイン " + formatCoins(amountMinor));
            }
            if (coinType) {
                return new ParsedEntry(true, 0L, "コイン 0");
            }
            return new ParsedEntry(false, 0L, UNKNOWN_LABEL);
        }

        private static String itemLabel(String itemId, String itemName) {
            if (itemName != null && !itemName.isBlank()) {
                return itemName.trim();
            }
            String key = itemId.trim().toLowerCase(Locale.ROOT);
            String known = KNOWN_IDS.get(key);
            if (known != null) {
                return known;
            }
            if (key.contains(":")) {
                String namespace = key.substring(0, key.indexOf(':'));
                String path = key.substring(key.indexOf(':') + 1);
                if (!namespace.equals("minecraft")) {
                    return UNKNOWN_LABEL;
                }
                return MATERIAL_JA.getOrDefault(path, path.replace('_', ' '));
            }
            return MATERIAL_JA.getOrDefault(key, key.replace('_', ' '));
        }

        private static String stringField(String json, String field) {
            if (json == null || json.isBlank()) {
                return null;
            }
            String needle = "\"" + field + "\"";
            int i = json.indexOf(needle);
            if (i < 0) {
                return null;
            }
            int colon = json.indexOf(':', i + needle.length());
            if (colon < 0) {
                return null;
            }
            int cursor = colon + 1;
            while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                cursor++;
            }
            if (cursor >= json.length() || json.charAt(cursor) != '"') {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            for (int p = cursor + 1; p < json.length(); p++) {
                char c = json.charAt(p);
                if (c == '\\' && p + 1 < json.length()) {
                    sb.append(json.charAt(++p));
                    continue;
                }
                if (c == '"') {
                    return sb.toString();
                }
                sb.append(c);
            }
            return null;
        }

        private static Integer intField(String json, String field, Integer defaultValue) {
            Long value = longField(json, field);
            if (value == null) {
                return defaultValue;
            }
            if (value > Integer.MAX_VALUE) {
                return Integer.MAX_VALUE;
            }
            return value.intValue();
        }

        private static Long longField(String json, String field) {
            if (json == null || json.isBlank()) {
                return null;
            }
            String needle = "\"" + field + "\"";
            int i = json.indexOf(needle);
            if (i < 0) {
                return null;
            }
            int colon = json.indexOf(':', i + needle.length());
            if (colon < 0) {
                return null;
            }
            int cursor = colon + 1;
            while (cursor < json.length() && Character.isWhitespace(json.charAt(cursor))) {
                cursor++;
            }
            int start = cursor;
            if (cursor < json.length() && (json.charAt(cursor) == '-' || json.charAt(cursor) == '+')) {
                cursor++;
            }
            int digits = cursor;
            while (cursor < json.length() && Character.isDigit(json.charAt(cursor))) {
                cursor++;
            }
            if (cursor == digits) {
                return null;
            }
            try {
                return Long.parseLong(json.substring(start, cursor));
            } catch (NumberFormatException ex) {
                return null;
            }
        }
    }

    private record Notice(String text, String tone) {}

    private enum OpActionKind {
        SET_DAY,
        ASYNC_REWARD,
        SMOKE_DAILY
    }

    private record OpPending(OpActionKind kind, int dayValue, long minorValue) {}

    private final Runtime runtime;
    private final MailboxFormatter mailboxFormatter;
    private final Map<UUID, OpPending> opPendingActions = new ConcurrentHashMap<>();

    public CoreHubPanelProvider(FuguCorePlugin plugin) {
        this(
                new PluginRuntime(Objects.requireNonNull(plugin, "plugin")),
                new MailboxFormatter(plugin.currencyScale()));
    }

    CoreHubPanelProvider(Runtime runtime, MailboxFormatter mailboxFormatter) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.mailboxFormatter =
                mailboxFormatter == null ? new MailboxFormatter(runtime.currencyScale()) : mailboxFormatter;
    }

    @Override
    public Set<String> supportedEntryIds() {
        return SUPPORTED_ENTRY_IDS;
    }

    public void clearPlayerState(UUID playerId) {
        if (playerId != null) {
            opPendingActions.remove(playerId);
        }
    }

    public void clearAll() {
        opPendingActions.clear();
    }

    @Override
    public CompletableFuture<HubPanelView> inspect(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        String entryId = request.entryId();
        if (!SUPPORTED_ENTRY_IDS.contains(entryId)) {
            return CompletableFuture.completedFuture(unsupportedEntryView(entryId));
        }
        try {
            return runOnMainFuture(
                            () -> {
                                UUID playerId = request.playerId();
                                PlayerState state = runtime.inspectPlayer(playerId);
                                return dispatchInspect(playerId, entryId, state);
                            })
                    .thenCompose(
                            f ->
                                    f == null
                                            ? CompletableFuture.completedFuture(
                                                    errorView(entryId, "パネル情報の取得に失敗しました", null))
                                            : f)
                    .exceptionally(ex -> errorView(entryId, "パネル情報の取得に失敗しました", unwrapMessage(ex)));
        } catch (Throwable ex) {
            return CompletableFuture.completedFuture(
                    errorView(entryId, "パネル情報の取得に失敗しました", unwrapMessage(ex)));
        }
    }

    private CompletableFuture<HubPanelView> dispatchInspect(
            UUID playerId, String entryId, PlayerState state) {
        HubPanelView gate = gateView(playerId, entryId, state);
        if (gate != null) {
            return CompletableFuture.completedFuture(gate);
        }
        return switch (entryId) {
            case ENTRY_HUD -> CompletableFuture.completedFuture(buildHudView(playerId));
            case ENTRY_COORDS -> CompletableFuture.completedFuture(buildCoordsView(playerId));
            case ENTRY_DIFFICULTY -> CompletableFuture.completedFuture(buildDifficultyView());
            case ENTRY_OP_CORE -> inspectOpCoreAsync(playerId, "", HubPanelView.TONE_INFO, false);
            case ENTRY_MAILBOX, ENTRY_CLAIM -> inspectMailboxAsync(
                    playerId, entryId, null, "", HubPanelView.TONE_INFO, false);
            default -> CompletableFuture.completedFuture(unsupportedEntryView(entryId));
        };
    }

    @Override
    public CompletableFuture<HubPanelView> act(HubPanelRequest request) {
        Objects.requireNonNull(request, "request");
        String entryId = request.entryId();
        if (!SUPPORTED_ENTRY_IDS.contains(entryId)) {
            return CompletableFuture.completedFuture(unsupportedEntryView(entryId));
        }
        String actionId = request.actionId();
        try {
            return runOnMainFuture(
                            () -> {
                                UUID playerId = request.playerId();
                                PlayerState state = runtime.inspectPlayer(playerId);
                                HubPanelView gate = gateView(playerId, entryId, state);
                                if (gate != null) {
                                    return CompletableFuture.completedFuture(gate);
                                }
                                return switch (entryId) {
                                    case ENTRY_HUD -> actHud(playerId, actionId);
                                    case ENTRY_COORDS -> actCoords(playerId, actionId);
                                    case ENTRY_DIFFICULTY -> actDifficulty(actionId);
                                    case ENTRY_OP_CORE -> actOpCore(request);
                                    case ENTRY_MAILBOX, ENTRY_CLAIM -> actMailbox(
                                            playerId, entryId, actionId);
                                    default -> CompletableFuture.completedFuture(
                                            unsupportedEntryView(entryId));
                                };
                            })
                    .thenCompose(
                            f ->
                                    f == null
                                            ? CompletableFuture.completedFuture(
                                                    errorView(entryId, "操作の実行に失敗しました", null))
                                            : f)
                    .exceptionally(ex -> errorView(entryId, "操作の実行に失敗しました", unwrapMessage(ex)));
        } catch (Throwable ex) {
            return CompletableFuture.completedFuture(
                    errorView(entryId, "操作の実行に失敗しました", unwrapMessage(ex)));
        }
    }

    // ------------------------------------------------------------------------- fugu_mailbox / fugu_claim

    private CompletableFuture<HubPanelView> actMailbox(
            UUID playerId, String entryId, String actionId) {
        if (!runtime.isEconomyActive()) {
            return CompletableFuture.completedFuture(
                    maintenanceMailboxView(entryId)
                            .withNotice(MAINTENANCE_MESSAGE, HubPanelView.TONE_WARN, false));
        }
        if (!runtime.isClaimProofLedgerEnabled()) {
            return CompletableFuture.completedFuture(
                    ledgerStoppedMailboxView(entryId)
                            .withNotice(LEDGER_STOP_MESSAGE, HubPanelView.TONE_WARN, false));
        }
        if (!ACTION_CLAIM_ALL.equals(actionId)) {
            return inspectMailboxAsync(
                    playerId,
                    entryId,
                    null,
                    "未対応の操作です: " + actionId,
                    HubPanelView.TONE_WARN,
                    false);
        }
        ClaimBatchOutcome outcome = runtime.claimAll(playerId);
        return inspectMailboxAsync(playerId, entryId, outcome, "", HubPanelView.TONE_INFO, true);
    }

    private CompletableFuture<HubPanelView> inspectMailboxAsync(
            UUID playerId,
            String entryId,
            ClaimBatchOutcome outcome,
            String fixedNotice,
            String fixedNoticeTone,
            boolean refreshDashboard) {
        if (!runtime.isEconomyActive()) {
            return CompletableFuture.completedFuture(
                    applyMailboxOutcomeNotice(
                            maintenanceMailboxView(entryId),
                            outcome,
                            0,
                            fixedNotice,
                            fixedNoticeTone,
                            refreshDashboard));
        }
        if (!runtime.isClaimProofLedgerEnabled()) {
            return CompletableFuture.completedFuture(
                    applyMailboxOutcomeNotice(
                            ledgerStoppedMailboxView(entryId),
                            outcome,
                            0,
                            fixedNotice,
                            fixedNoticeTone,
                            refreshDashboard));
        }
        EntitlementService entitlements = runtime.entitlementService();
        ControlContext ctx = runtime.controlContext();
        if (entitlements == null || ctx == null) {
            HubPanelView unavailable =
                    HubPanelView.message(
                            entryId,
                            mailboxTitle(entryId),
                            mailboxSubtitle(entryId),
                            "準備中",
                            HubPanelView.TONE_WARN,
                            "状態",
                            "郵便受け",
                            "ただいま起動中です。少し待ってから再度お試しください。",
                            "");
            return CompletableFuture.completedFuture(
                    applyMailboxOutcomeNotice(
                            unavailable,
                            outcome,
                            0,
                            fixedNotice,
                            fixedNoticeTone,
                            refreshDashboard));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        try {
            runtime.runAsync(
                    () -> {
                        try {
                            EntitlementService.MailboxResult result =
                                    entitlements.listMailbox(
                                            new EntitlementService.MailboxRequest(
                                                    new PlayerId(playerId.toString()), ctx));
                            if (result == null || !result.errorCode().isOk()) {
                                String code =
                                        result == null ? "null" : result.errorCode().name();
                                future.complete(
                                        applyMailboxOutcomeNotice(
                                                mailboxErrorView(entryId, code),
                                                outcome,
                                                0,
                                                fixedNotice,
                                                fixedNoticeTone,
                                                refreshDashboard));
                                return;
                            }
                            List<EntitlementService.MailboxEntry> available = new ArrayList<>();
                            for (EntitlementService.MailboxEntry entry : result.entries()) {
                                if (entry != null && entry.status() == EntitlementStatus.AVAILABLE) {
                                    available.add(entry);
                                }
                            }
                            future.complete(
                                    applyMailboxOutcomeNotice(
                                            buildMailboxView(entryId, available),
                                            outcome,
                                            available.size(),
                                            fixedNotice,
                                            fixedNoticeTone,
                                            refreshDashboard));
                        } catch (Throwable ex) {
                            future.complete(
                                    applyMailboxOutcomeNotice(
                                            mailboxErrorView(entryId, unwrapMessage(ex)),
                                            outcome,
                                            0,
                                            fixedNotice,
                                            fixedNoticeTone,
                                            refreshDashboard));
                        }
                    });
        } catch (Throwable ex) {
            future.complete(
                    applyMailboxOutcomeNotice(
                            mailboxErrorView(entryId, unwrapMessage(ex)),
                            outcome,
                            0,
                            fixedNotice,
                            fixedNoticeTone,
                            refreshDashboard));
        }
        return future;
    }

    // ------------------------------------------------------------------------- hud

    private HubPanelView buildHudView(UUID playerId) {
        HudSnapshot snap = runtime.hudSnapshot(playerId);
        if (snap == null) {
            return HubPanelView.message(
                    ENTRY_HUD,
                    "HUD表示",
                    "所持金・ステータス表示のON/OFF切替",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "HUD",
                    "HUD機能は現在無効またはメンテナンス中です。",
                    "");
        }
        List<HubPanelView.Metric> metrics = new ArrayList<>();
        metrics.add(
                new HubPanelView.Metric(
                        "所持金 HUD",
                        snap.moneyVisible() ? "ON" : "OFF",
                        snap.moneyVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        metrics.add(
                new HubPanelView.Metric(
                        "ステータス HUD",
                        snap.statsVisible() ? "ON" : "OFF",
                        snap.statsVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        if (snap.isOp()) {
            metrics.add(
                    new HubPanelView.Metric(
                            "TPS / MSPT HUD",
                            snap.perfVisible() ? "ON" : "OFF",
                            snap.perfVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN));
        }

        List<HubPanelView.Row> rows = new ArrayList<>();
        rows.add(
                new HubPanelView.Row(
                        "所持金 HUD",
                        snap.moneyVisible() ? "ON (表示中)" : "OFF (非表示)",
                        "Companion 所持金オーバーレイとバニラサイドバーを切り替えます",
                        snap.moneyVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        rows.add(
                new HubPanelView.Row(
                        "ATK / DEF / REG ステータス HUD",
                        snap.statsVisible() ? "ON (表示中)" : "OFF (非表示)",
                        "現在の攻撃力・防御力・回復表示を切り替えます",
                        snap.statsVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        if (snap.isOp()) {
            rows.add(
                    new HubPanelView.Row(
                            "TPS / MSPT パフォーマンス HUD (OP限定)",
                            snap.perfVisible() ? "ON (表示中)" : "OFF (非表示)",
                            String.format(
                                    Locale.ROOT,
                                    "現在 TPS: %.2f / MSPT: %.2f ms",
                                    snap.tps(),
                                    snap.mspt()),
                            snap.perfVisible() ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        }

        List<HubPanelView.Action> actions = new ArrayList<>();
        actions.add(
                new HubPanelView.Action(
                        ACTION_TOGGLE_MONEY,
                        "所持金: " + (snap.moneyVisible() ? "ON" : "OFF"),
                        HubPanelView.STYLE_PRIMARY,
                        true));
        actions.add(
                new HubPanelView.Action(
                        ACTION_TOGGLE_STATS,
                        "ステ: " + (snap.statsVisible() ? "ON" : "OFF"),
                        HubPanelView.STYLE_SECONDARY,
                        true));
        if (snap.isOp()) {
            actions.add(
                    new HubPanelView.Action(
                            ACTION_TOGGLE_PERF,
                            "TPS: " + (snap.perfVisible() ? "ON" : "OFF"),
                            HubPanelView.STYLE_SECONDARY,
                            true));
        }
        actions.add(
                new HubPanelView.Action(
                        ACTION_OPEN_HUD_EDITOR,
                        "配置・編集",
                        HubPanelView.STYLE_SECONDARY,
                        true));
        return new HubPanelView(
                ENTRY_HUD,
                "HUD表示",
                "所持金・ステータス表示のON/OFFを即切替",
                "表示設定",
                HubPanelView.TONE_INFO,
                metrics,
                List.of(new HubPanelView.Section("現在の HUD 状態", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> actHud(UUID playerId, String actionId) {
        if (!runtime.hasPermission(playerId, PERMISSION_HUD)) {
            return CompletableFuture.completedFuture(deniedView(ENTRY_HUD));
        }
        if (ACTION_TOGGLE_MONEY.equals(actionId)) {
            boolean ok = runtime.toggleHud(playerId, "hud_money_toggle");
            return CompletableFuture.completedFuture(
                    buildHudView(playerId)
                            .withNotice(
                                    ok ? "所持金 HUD を切り替えました" : "HUD機能が利用できません",
                                    ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        if (ACTION_TOGGLE_STATS.equals(actionId)) {
            boolean ok = runtime.toggleHud(playerId, "hud_stats_toggle");
            return CompletableFuture.completedFuture(
                    buildHudView(playerId)
                            .withNotice(
                                    ok ? "ステータス HUD (ATK/DEF/REG) を切り替えました" : "HUD機能が利用できません",
                                    ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        if (ACTION_TOGGLE_PERF.equals(actionId)) {
            if (!runtime.isOp(playerId)) {
                return CompletableFuture.completedFuture(
                        buildHudView(playerId)
                                .withNotice("TPS/MSPT HUD の切替は OP 専用です", HubPanelView.TONE_DANGER, false));
            }
            boolean ok = runtime.toggleHud(playerId, "hud_perf_toggle");
            return CompletableFuture.completedFuture(
                    buildHudView(playerId)
                            .withNotice(
                                    ok ? "TPS/MSPT HUD を切り替えました" : "HUD機能が利用できません",
                                    ok ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        if (ACTION_OPEN_HUD_EDITOR.equals(actionId)) {
            return CompletableFuture.completedFuture(
                    buildHudView(playerId)
                            .withNotice(
                                    "HUD配置・再生バーデザイン編集は専用クライアント導入時に利用できます",
                                    HubPanelView.TONE_INFO,
                                    false));
        }
        return CompletableFuture.completedFuture(
                buildHudView(playerId)
                        .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
    }

    // ------------------------------------------------------------------------- coords_gui

    private HubPanelView buildCoordsView(UUID playerId) {
        CoordsSnapshot snap = runtime.coordsSnapshot(playerId);
        if (snap == null) {
            return HubPanelView.message(
                    ENTRY_COORDS,
                    "座標共有",
                    "現在座標の即時共有とTAB表示設定",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "座標共有",
                    "座標機能は現在利用できません。",
                    "");
        }
        String modeLabel = visibilityLabel(snap.visibility());
        String coordsText =
                String.format(Locale.ROOT, "%.1f, %.1f, %.1f", snap.x(), snap.y(), snap.z());
        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("ワールド", snap.worldName(), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("現在座標", coordsText, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("TAB 表示", modeLabel, visibilityTone(snap.visibility())));

        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "現在地",
                                snap.worldName() + " (" + coordsText + ")",
                                "「今すぐ座標共有」でチャットへ正確な座標を共有できます",
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Row(
                                "TAB 可視性モード",
                                modeLabel,
                                "公開: 正確な座標 / だいたい: 100m単位 / パーティ限定: パーティのみ / 隠す: TAB非表示",
                                visibilityTone(snap.visibility())));

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_SHARE_NOW, "今すぐ座標共有", HubPanelView.STYLE_PRIMARY, snap.canShare()),
                        new HubPanelView.Action(
                                ACTION_VIS_PUBLIC,
                                "TAB: 公開",
                                snap.visibility() == CoordinateShareService.Visibility.PUBLIC
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                snap.canChangeVisibility()),
                        new HubPanelView.Action(
                                ACTION_VIS_APPROX,
                                "TAB: だいたい",
                                snap.visibility() == CoordinateShareService.Visibility.APPROXIMATE
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                snap.canChangeVisibility()),
                        new HubPanelView.Action(
                                ACTION_VIS_PARTY,
                                "TAB: パーティ限定",
                                snap.visibility() == CoordinateShareService.Visibility.PARTY
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                snap.canChangeVisibility()),
                        new HubPanelView.Action(
                                ACTION_VIS_HIDDEN,
                                "TAB: 隠す",
                                snap.visibility() == CoordinateShareService.Visibility.HIDDEN
                                        ? HubPanelView.STYLE_PRIMARY
                                        : HubPanelView.STYLE_SECONDARY,
                                snap.canChangeVisibility()));
        return new HubPanelView(
                ENTRY_COORDS,
                "座標共有",
                "現在座標の即時共有とTAB表示モード切替",
                "TAB: " + modeLabel,
                visibilityTone(snap.visibility()),
                metrics,
                List.of(new HubPanelView.Section("座標とTAB表示", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> actCoords(UUID playerId, String actionId) {
        if (ACTION_SHARE_NOW.equals(actionId)) {
            if (!runtime.hasPermission(playerId, PERMISSION_COORDS_SHARE)) {
                return CompletableFuture.completedFuture(deniedView(ENTRY_COORDS));
            }
            ActionOutcome outcome = runtime.shareCoordsNow(playerId);
            return CompletableFuture.completedFuture(
                    buildCoordsView(playerId)
                            .withNotice(
                                    outcome.message(),
                                    outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                    false));
        }
        CoordinateShareService.Visibility target =
                switch (actionId) {
                    case ACTION_VIS_PUBLIC -> CoordinateShareService.Visibility.PUBLIC;
                    case ACTION_VIS_APPROX -> CoordinateShareService.Visibility.APPROXIMATE;
                    case ACTION_VIS_PARTY -> CoordinateShareService.Visibility.PARTY;
                    case ACTION_VIS_HIDDEN -> CoordinateShareService.Visibility.HIDDEN;
                    default -> null;
                };
        if (target == null) {
            return CompletableFuture.completedFuture(
                    buildCoordsView(playerId)
                            .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
        }
        if (!runtime.hasPermission(playerId, PERMISSION_COORDS_VISIBILITY)) {
            return CompletableFuture.completedFuture(
                    buildCoordsView(playerId)
                            .withNotice(
                                    "権限がありません (" + PERMISSION_COORDS_VISIBILITY + ")",
                                    HubPanelView.TONE_DANGER,
                                    false));
        }
        ActionOutcome outcome = runtime.setCoordsVisibility(playerId, target);
        return CompletableFuture.completedFuture(
                buildCoordsView(playerId)
                        .withNotice(
                                outcome.message(),
                                outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                                false));
    }

    private static String visibilityLabel(CoordinateShareService.Visibility v) {
        return switch (v) {
            case PUBLIC -> "公開";
            case APPROXIMATE -> "だいたい";
            case HIDDEN -> "隠す";
            case PARTY -> "パーティ限定";
        };
    }

    private static String visibilityTone(CoordinateShareService.Visibility v) {
        return switch (v) {
            case PUBLIC -> HubPanelView.TONE_OK;
            case APPROXIMATE -> HubPanelView.TONE_INFO;
            case HIDDEN, PARTY -> HubPanelView.TONE_WARN;
        };
    }

    // ------------------------------------------------------------------------- difficulty

    private HubPanelView buildDifficultyView() {
        DifficultySnapshot snap = runtime.difficultySnapshot();
        if (snap == null || snap.state() == null || snap.scaling() == null) {
            return HubPanelView.message(
                    ENTRY_DIFFICULTY,
                    "稼働日・モブ強化",
                    "稼働日数とモブ倍率の段階表",
                    "停止中",
                    HubPanelView.TONE_WARN,
                    "状態",
                    "稼働日機能",
                    "現在稼働日サービスは利用できません。",
                    "");
        }
        ServerDayCore.State state = snap.state();
        MobDayCap scaling = snap.scaling();
        int day = Math.max(1, state.currentDay());
        long remMs = ServerDayCore.MS_PER_DAY - (state.cumulativeUptimeMs() % ServerDayCore.MS_PER_DAY);
        if (remMs == ServerDayCore.MS_PER_DAY) {
            remMs = 0L;
        }
        long remH = remMs / (60L * 60L * 1000L);
        long remM = (remMs / (60L * 1000L)) % 60L;
        boolean atCap = scaling.atCap(day);

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric("現在稼働日", "Day " + day, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "HP / ATK 倍率",
                                formatMult(scaling.hpMultiplier(day)) + (atCap ? " (上限)" : ""),
                                atCap ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "ドロップ / XP 倍率",
                                formatMult(scaling.dropMultiplier(day)),
                                HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("次日までの残り", remH + "h " + remM + "m", HubPanelView.TONE_INFO));

        List<HubPanelView.Row> summaryRows =
                List.of(
                        new HubPanelView.Row(
                                "現在倍率",
                                "体力・攻撃 " + formatMult(scaling.hpMultiplier(day)) + " / 報酬 " + formatMult(scaling.dropMultiplier(day)),
                                "サーバー停止中は経過しません（/time set の影響を受けません）",
                                atCap ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Row(
                                "上限設定",
                                "Day " + scaling.capDay() + " で " + scaling.capLabel(),
                                "HP/攻撃 +" + scaling.hpPercentPerDay() + "%/日 / ドロップ・XP +" + scaling.dropPercentPerDay() + "%/日",
                                HubPanelView.TONE_INFO));

        Set<Integer> milestones = new LinkedHashSet<>();
        milestones.add(1);
        milestones.add(7);
        milestones.add(14);
        milestones.add(scaling.capDay());
        milestones.add(30);
        milestones.add(60);
        List<Integer> sortedDays = milestones.stream().sorted().toList();
        List<HubPanelView.Row> tableRows = new ArrayList<>();
        for (int stageDay : sortedDays) {
            boolean reached = day >= stageDay;
            boolean isCap = stageDay == scaling.capDay();
            String label = "Day " + stageDay + (isCap ? " (上限到達)" : "");
            String value =
                    "HP/ATK "
                            + formatMult(scaling.hpMultiplier(stageDay))
                            + " / Drop "
                            + formatMult(scaling.dropMultiplier(stageDay));
            String sub = reached ? "到達済み" : "未到達（あと " + (stageDay - day) + " 日）";
            tableRows.add(
                    new HubPanelView.Row(
                            label,
                            value,
                            sub,
                            reached ? HubPanelView.TONE_OK : HubPanelView.TONE_INFO));
        }

        return new HubPanelView(
                ENTRY_DIFFICULTY,
                "稼働日・モブ強化",
                "現在稼働日とモブHP/ATK・ドロップ倍率",
                "Day " + day + (atCap ? " (上限)" : ""),
                atCap ? HubPanelView.TONE_WARN : HubPanelView.TONE_INFO,
                metrics,
                List.of(
                        new HubPanelView.Section("現在の倍率", summaryRows),
                        new HubPanelView.Section("稼働日段階表", tableRows)),
                List.of(
                        new HubPanelView.Action(
                                ACTION_REFRESH, "最新状態に更新", HubPanelView.STYLE_SECONDARY, true)),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private CompletableFuture<HubPanelView> actDifficulty(String actionId) {
        if (ACTION_REFRESH.equals(actionId)) {
            return CompletableFuture.completedFuture(
                    buildDifficultyView().withNotice("稼働日情報を更新しました", HubPanelView.TONE_OK, false));
        }
        return CompletableFuture.completedFuture(
                buildDifficultyView()
                        .withNotice("未対応の操作です: " + actionId, HubPanelView.TONE_WARN, false));
    }

    private static String formatMult(double mult) {
        String formatted = String.format(Locale.ROOT, "%.2f", mult);
        if (formatted.endsWith("0")) {
            formatted = formatted.substring(0, formatted.length() - 1);
        }
        return "x" + formatted;
    }

    // ------------------------------------------------------------------------- op_core

    private CompletableFuture<HubPanelView> inspectOpCoreAsync(
            UUID playerId, String notice, String noticeTone, boolean refreshDashboard) {
        if (!hasAdminPermission(playerId)) {
            opPendingActions.remove(playerId);
            return CompletableFuture.completedFuture(deniedView(ENTRY_OP_CORE));
        }
        CompletableFuture<HubPanelView> future = new CompletableFuture<>();
        try {
            runtime.runAsync(
                    () -> {
                        try {
                            ControlStatusSnapshot snap = runtime.controlStatusSnapshot(playerId);
                            runOnMainFuture(
                                            () -> {
                                                if (!hasAdminPermission(playerId)) {
                                                    opPendingActions.remove(playerId);
                                                    return deniedView(ENTRY_OP_CORE);
                                                }
                                                return buildOpCoreView(
                                                        playerId,
                                                        snap,
                                                        notice,
                                                        noticeTone,
                                                        refreshDashboard);
                                            })
                                    .whenComplete(
                                            (view, err) -> {
                                                if (err != null) {
                                                    future.complete(
                                                            errorView(
                                                                    ENTRY_OP_CORE,
                                                                    "OP管理パネルの構築に失敗しました",
                                                                    unwrapMessage(err)));
                                                } else {
                                                    future.complete(view);
                                                }
                                            });
                        } catch (Throwable ex) {
                            future.complete(
                                    errorView(
                                            ENTRY_OP_CORE,
                                            "OP管理情報の取得に失敗しました",
                                            unwrapMessage(ex)));
                        }
                    });
        } catch (Throwable ex) {
            future.complete(
                    errorView(ENTRY_OP_CORE, "非同期取得を開始できませんでした", unwrapMessage(ex)));
        }
        return future;
    }

    private CompletableFuture<HubPanelView> actOpCore(HubPanelRequest request) {
        UUID playerId = request.playerId();
        String action = request.actionId();
        // Strict fail-closed gate: op_core requires fugu.admin or OP on every action.
        if (!hasAdminPermission(playerId)) {
            opPendingActions.remove(playerId);
            return CompletableFuture.completedFuture(deniedView(ENTRY_OP_CORE));
        }
        boolean isDifficultyAdmin = hasDifficultyAdminPermission(playerId);

        if (ACTION_OP_CANCEL.equals(action)) {
            opPendingActions.remove(playerId);
            return inspectOpCoreAsync(playerId, "確認をキャンセルしました", HubPanelView.TONE_INFO, false);
        }
        if (ACTION_OP_SELFTEST.equals(action)) {
            opPendingActions.remove(playerId);
            String result = runtime.runSelftest();
            return inspectOpCoreAsync(playerId, result, HubPanelView.TONE_OK, false);
        }
        if (ACTION_OP_REQ_SETDAY.equals(action)) {
            if (!isDifficultyAdmin) {
                return inspectOpCoreAsync(
                        playerId,
                        "権限がありません (" + PERMISSION_DIFFICULTY_ADMIN + ")",
                        HubPanelView.TONE_DANGER,
                        false);
            }
            OptionalLong dayOpt = parsePositiveInt(request.input(), MAX_SETDAY);
            if (dayOpt.isEmpty()) {
                return inspectOpCoreAsync(
                        playerId,
                        "上の入力欄に稼働日数（1〜" + MAX_SETDAY + " の整数）を入力してください",
                        HubPanelView.TONE_WARN,
                        false);
            }
            opPendingActions.put(
                    playerId, new OpPending(OpActionKind.SET_DAY, (int) dayOpt.getAsLong(), 0L));
            return inspectOpCoreAsync(
                    playerId,
                    "稼働日を Day " + dayOpt.getAsLong() + " に変更する準備ができました",
                    HubPanelView.TONE_INFO,
                    false);
        }
        if (ACTION_OP_CONFIRM_SETDAY.equals(action)) {
            if (!isDifficultyAdmin) {
                opPendingActions.remove(playerId);
                return inspectOpCoreAsync(
                        playerId,
                        "権限がありません (" + PERMISSION_DIFFICULTY_ADMIN + ")",
                        HubPanelView.TONE_DANGER,
                        false);
            }
            OpPending pending = opPendingActions.remove(playerId);
            if (pending == null || pending.kind() != OpActionKind.SET_DAY) {
                return inspectOpCoreAsync(
                        playerId, "確認状態が無効です。再度操作してください", HubPanelView.TONE_WARN, false);
            }
            DifficultySnapshot updated = runtime.setServerDay(pending.dayValue());
            if (updated == null || updated.state() == null) {
                return inspectOpCoreAsync(
                        playerId, "稼働日サービスが利用できません", HubPanelView.TONE_WARN, false);
            }
            return inspectOpCoreAsync(
                    playerId,
                    "稼働日を Day "
                            + updated.state().currentDay()
                            + " (+"
                            + updated.state().difficultyPercent()
                            + "%) に変更しました",
                    HubPanelView.TONE_OK,
                    true);
        }
        if (ACTION_OP_REQ_ASYNCREWARD.equals(action)) {
            if (!runtime.isEconomyActive()) {
                return inspectOpCoreAsync(playerId, MAINTENANCE_MESSAGE, HubPanelView.TONE_WARN, false);
            }
            long minor;
            if (!request.hasInput()) {
                minor = 100L;
            } else {
                OptionalLong parsed =
                        parseMajorToMinor(request.input(), runtime.currencyScale(), MAX_TEST_REWARD_MINOR);
                if (parsed.isEmpty()) {
                    return inspectOpCoreAsync(
                            playerId,
                            "正しい正のテスト額を入力してください（空欄で 1 コイン）",
                            HubPanelView.TONE_WARN,
                            false);
                }
                minor = parsed.getAsLong();
            }
            opPendingActions.put(playerId, new OpPending(OpActionKind.ASYNC_REWARD, 0, minor));
            return inspectOpCoreAsync(
                    playerId,
                    "テスト報酬 +" + mailboxFormatter.formatCoins(minor) + " コインの付与確認へ進みます",
                    HubPanelView.TONE_INFO,
                    false);
        }
        if (ACTION_OP_CONFIRM_ASYNCREWARD.equals(action)) {
            OpPending pending = opPendingActions.remove(playerId);
            if (pending == null || pending.kind() != OpActionKind.ASYNC_REWARD) {
                return inspectOpCoreAsync(
                        playerId, "確認状態が無効です。再度操作してください", HubPanelView.TONE_WARN, false);
            }
            if (!runtime.isEconomyActive()) {
                return inspectOpCoreAsync(playerId, MAINTENANCE_MESSAGE, HubPanelView.TONE_WARN, false);
            }
            return runtime.grantAsyncTestReward(playerId, pending.minorValue())
                    .handle(
                            (outcome, err) -> {
                                if (err != null || outcome == null) {
                                    return new ActionOutcome(
                                            false,
                                            "テスト報酬失敗: "
                                                    + (err == null ? "null" : unwrapMessage(err)));
                                }
                                return outcome;
                            })
                    .thenCompose(
                            outcome ->
                                    runOnMainFuture(
                                                    () ->
                                                            inspectOpCoreAsync(
                                                                    playerId,
                                                                    outcome.message(),
                                                                    outcome.ok()
                                                                            ? HubPanelView.TONE_OK
                                                                            : HubPanelView.TONE_WARN,
                                                                    outcome.ok()))
                                            .thenCompose(f -> f));
        }
        if (ACTION_OP_REQ_SMOKE_DAILY.equals(action)) {
            opPendingActions.put(playerId, new OpPending(OpActionKind.SMOKE_DAILY, 0, 0L));
            return inspectOpCoreAsync(
                    playerId, "デイリー課題テスト完了の確認へ進みます", HubPanelView.TONE_INFO, false);
        }
        if (ACTION_OP_CONFIRM_SMOKE_DAILY.equals(action)) {
            OpPending pending = opPendingActions.remove(playerId);
            if (pending == null || pending.kind() != OpActionKind.SMOKE_DAILY) {
                return inspectOpCoreAsync(
                        playerId, "確認状態が無効です。再度操作してください", HubPanelView.TONE_WARN, false);
            }
            ActionOutcome outcome = runtime.smokeCompleteDaily(playerId);
            return inspectOpCoreAsync(
                    playerId,
                    outcome.message(),
                    outcome.ok() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                    false);
        }
        return inspectOpCoreAsync(playerId, "未対応の操作です: " + action, HubPanelView.TONE_WARN, false);
    }

    private HubPanelView buildOpCoreView(
            UUID playerId,
            ControlStatusSnapshot snap,
            String notice,
            String noticeTone,
            boolean refreshDashboard) {
        boolean isAdmin = hasAdminPermission(playerId);
        boolean isDifficultyAdmin = hasDifficultyAdminPermission(playerId);
        String depPrefix =
                snap.deploymentId() == null || snap.deploymentId().isBlank()
                        ? "unknown"
                        : snap.deploymentId().substring(0, Math.min(12, snap.deploymentId().length()));

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "ControlPlane",
                                snap.localState(),
                                snap.economyActive() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                        new HubPanelView.Metric(
                                "Epoch / Deploy", "e" + snap.epoch() + " / " + depPrefix, HubPanelView.TONE_INFO),
                        new HubPanelView.Metric("現在稼働日", "Day " + snap.currentDay(), HubPanelView.TONE_INFO),
                        new HubPanelView.Metric(
                                "保留 hold", snap.openHoldsCount() + " 件", HubPanelView.TONE_INFO));

        OpPending pending = opPendingActions.get(playerId);
        List<HubPanelView.Section> sections = new ArrayList<>();
        sections.add(
                new HubPanelView.Section(
                        "Core 稼働状態",
                        List.of(
                                new HubPanelView.Row(
                                        "ControlPlane / 経済状態",
                                        snap.localState() + " (economyActive=" + snap.economyActive() + ")",
                                        "deploymentId: " + depPrefix + " / epoch: " + snap.epoch(),
                                        snap.economyActive() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN),
                                new HubPanelView.Row(
                                        "現在稼働日 / 保留 hold",
                                        "Day " + snap.currentDay() + " / hold " + snap.openHoldsCount() + " 件",
                                        "OP専用管理操作パネル",
                                        HubPanelView.TONE_INFO))));

        if (pending != null) {
            String confirmDesc =
                    switch (pending.kind()) {
                        case SET_DAY -> "稼働日を Day " + pending.dayValue() + " に強制変更";
                        case ASYNC_REWARD ->
                                "自分にテスト報酬 +" + mailboxFormatter.formatCoins(pending.minorValue()) + " コインを付与";
                        case SMOKE_DAILY -> "自分の本日のデイリー課題 3 件を即時完了にする";
                    };
            String confirmActionId =
                    switch (pending.kind()) {
                        case SET_DAY -> ACTION_OP_CONFIRM_SETDAY;
                        case ASYNC_REWARD -> ACTION_OP_CONFIRM_ASYNCREWARD;
                        case SMOKE_DAILY -> ACTION_OP_CONFIRM_SMOKE_DAILY;
                    };
            sections.add(
                    new HubPanelView.Section(
                            "【OP専用】2段階確認中",
                            List.of(
                                    new HubPanelView.Row(
                                            "実行予定の操作",
                                            confirmDesc,
                                            "実行ボタンを押すまで反映されません。",
                                            HubPanelView.TONE_DANGER))));
            return new HubPanelView(
                    ENTRY_OP_CORE,
                    "経済・稼働日・報酬管理",
                    "【OP専用】確認待ち",
                    "OP専用 / 確認中",
                    HubPanelView.TONE_WARN,
                    metrics,
                    sections,
                    List.of(
                            new HubPanelView.Action(
                                    confirmActionId, "実行を確定", HubPanelView.STYLE_DANGER, true),
                            new HubPanelView.Action(
                                    ACTION_OP_CANCEL, "確認取消", HubPanelView.STYLE_SECONDARY, true)),
                    notice,
                    noticeTone,
                    refreshDashboard,
                    null);
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_OP_SELFTEST, "selftest 実行", HubPanelView.STYLE_SECONDARY, isAdmin),
                        new HubPanelView.Action(
                                ACTION_OP_REQ_SETDAY,
                                "稼働日変更(要確認)",
                                HubPanelView.STYLE_PRIMARY,
                                isAdmin && isDifficultyAdmin),
                        new HubPanelView.Action(
                                ACTION_OP_REQ_ASYNCREWARD,
                                "テスト報酬(要確認)",
                                HubPanelView.STYLE_PRIMARY,
                                isAdmin && snap.economyActive()),
                        new HubPanelView.Action(
                                ACTION_OP_REQ_SMOKE_DAILY,
                                "デイリー完了(要確認)",
                                HubPanelView.STYLE_DANGER,
                                isAdmin && snap.economyActive()));

        return new HubPanelView(
                ENTRY_OP_CORE,
                "経済・稼働日・報酬管理",
                "【OP専用】Core稼働状態・稼働日・テスト操作",
                "OP専用 / " + snap.localState(),
                snap.economyActive() ? HubPanelView.TONE_OK : HubPanelView.TONE_WARN,
                metrics,
                sections,
                actions,
                notice,
                noticeTone,
                refreshDashboard,
                new HubPanelView.Input(
                        "稼働日数(例: 14) または テスト額(例: 100)",
                        "",
                        HubPanelView.Input.MODE_TEXT,
                        32));
    }

    // ------------------------------------------------------------------------- mailbox builders & helpers

    private HubPanelView applyMailboxOutcomeNotice(
            HubPanelView view,
            ClaimBatchOutcome outcome,
            int remaining,
            String fixedNotice,
            String fixedNoticeTone,
            boolean refreshDashboard) {
        Notice notice =
                outcome != null
                        ? claimNotice(outcome, remaining)
                        : new Notice(fixedNotice, fixedNoticeTone);
        boolean shouldRefresh = refreshDashboard || outcome != null;
        if (!notice.text().isEmpty() || shouldRefresh) {
            return view.withNotice(notice.text(), notice.tone(), shouldRefresh);
        }
        return view;
    }

    private Notice claimNotice(ClaimBatchOutcome outcome, int remaining) {
        if (outcome.asyncStarted() && outcome.claimed() == 0) {
            return new Notice("受取を開始しました。順次処理中です。", HubPanelView.TONE_INFO);
        }
        if (outcome.claimed() > 0 && outcome.inventoryFull()) {
            return new Notice(
                    outcome.claimed()
                            + " 件受け取りましたが、カバンがいっぱいのため残り "
                            + remaining
                            + " 件は保留されました",
                    HubPanelView.TONE_WARN);
        }
        if (outcome.claimed() > 0 && !outcome.stopReason().isEmpty()) {
            return new Notice(
                    outcome.claimed() + " 件受け取り後に中断しました: " + outcome.stopReason(),
                    HubPanelView.TONE_WARN);
        }
        if (outcome.claimed() > 0) {
            if (remaining <= 0) {
                return new Notice(outcome.claimed() + " 件の郵便を受け取りました", HubPanelView.TONE_OK);
            }
            return new Notice(
                    outcome.claimed() + " 件受け取りました（残り " + remaining + " 件）",
                    HubPanelView.TONE_OK);
        }
        if (outcome.inventoryFull()) {
            return new Notice(
                    "カバンがいっぱいです。空きを作ってから再度受け取ってください。", HubPanelView.TONE_WARN);
        }
        if (!outcome.stopReason().isEmpty()) {
            return new Notice(outcome.stopReason(), HubPanelView.TONE_WARN);
        }
        return new Notice(MailboxFormatter.CLAIM_EMPTY, HubPanelView.TONE_INFO);
    }

    private HubPanelView buildMailboxView(
            String entryId, List<EntitlementService.MailboxEntry> available) {
        int pending = available.size();
        MailboxFormatter.Summary summary = mailboxFormatter.summarize(available);
        String statusBadge = pending > 0 ? "未受取 " + pending + "件" : "未受取なし";
        String statusTone = pending > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK;

        List<HubPanelView.Metric> metrics =
                List.of(
                        new HubPanelView.Metric(
                                "未受取件数",
                                pending + " 件",
                                pending > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "コイン合計",
                                mailboxFormatter.formatCoins(summary.coinTotalMinor()) + " コイン",
                                summary.coinTotalMinor() > 0
                                        ? HubPanelView.TONE_INFO
                                        : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "アイテム件数",
                                summary.itemCount() + " 件",
                                summary.itemCount() > 0
                                        ? HubPanelView.TONE_INFO
                                        : HubPanelView.TONE_OK),
                        new HubPanelView.Metric(
                                "受取状態",
                                pending > 0 ? "受取可能" : "受取済み",
                                pending > 0 ? HubPanelView.TONE_WARN : HubPanelView.TONE_OK));

        List<HubPanelView.Row> rows = new ArrayList<>();
        if (pending == 0) {
            rows.add(
                    new HubPanelView.Row(
                            "状態",
                            MailboxFormatter.EMPTY,
                            "新しい報酬が届くとここに表示されます。",
                            HubPanelView.TONE_OK));
        } else {
            int limit =
                    pending > HubPanelView.MAX_ROWS_PER_SECTION
                            ? HubPanelView.MAX_ROWS_PER_SECTION - 1
                            : pending;
            for (int i = 0; i < limit; i++) {
                String description = mailboxFormatter.describe(available.get(i));
                rows.add(
                        new HubPanelView.Row(
                                (i + 1) + ". " + description, "未受取", "", HubPanelView.TONE_INFO));
            }
            if (pending > limit) {
                rows.add(
                        new HubPanelView.Row(
                                "ほか " + (pending - limit) + " 件",
                                "省略表示",
                                "「すべて受け取る」でまとめて受け取れます。",
                                HubPanelView.TONE_INFO));
            }
        }

        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_CLAIM_ALL,
                                "すべて受け取る",
                                HubPanelView.STYLE_PRIMARY,
                                pending > 0));

        return new HubPanelView(
                entryId,
                mailboxTitle(entryId),
                mailboxSubtitle(entryId),
                statusBadge,
                statusTone,
                metrics,
                List.of(new HubPanelView.Section("未受取一覧", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private HubPanelView maintenanceMailboxView(String entryId) {
        List<HubPanelView.Metric> metrics =
                List.of(new HubPanelView.Metric("受取状態", "メンテナンス中", HubPanelView.TONE_WARN));
        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "案内",
                                MAINTENANCE_MESSAGE,
                                "経済機能の再開後に受け取れます。",
                                HubPanelView.TONE_WARN));
        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_CLAIM_ALL, "すべて受け取る", HubPanelView.STYLE_PRIMARY, false));
        return new HubPanelView(
                entryId,
                mailboxTitle(entryId),
                mailboxSubtitle(entryId),
                "メンテナンス中",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("状態", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private HubPanelView ledgerStoppedMailboxView(String entryId) {
        List<HubPanelView.Metric> metrics =
                List.of(new HubPanelView.Metric("受取状態", "受取停止中", HubPanelView.TONE_WARN));
        List<HubPanelView.Row> rows =
                List.of(
                        new HubPanelView.Row(
                                "案内",
                                LEDGER_STOP_MESSAGE,
                                "復元台帳の修復後に受け取れるようになります。",
                                HubPanelView.TONE_WARN));
        List<HubPanelView.Action> actions =
                List.of(
                        new HubPanelView.Action(
                                ACTION_CLAIM_ALL, "すべて受け取る", HubPanelView.STYLE_PRIMARY, false));
        return new HubPanelView(
                entryId,
                mailboxTitle(entryId),
                mailboxSubtitle(entryId),
                "受取停止中",
                HubPanelView.TONE_WARN,
                metrics,
                List.of(new HubPanelView.Section("状態", rows)),
                actions,
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private HubPanelView mailboxErrorView(String entryId, String detail) {
        return new HubPanelView(
                entryId,
                mailboxTitle(entryId),
                mailboxSubtitle(entryId),
                "取得エラー",
                HubPanelView.TONE_DANGER,
                List.of(new HubPanelView.Metric("受取状態", "取得失敗", HubPanelView.TONE_DANGER)),
                List.of(
                        new HubPanelView.Section(
                                "エラー",
                                List.of(
                                        new HubPanelView.Row(
                                                "郵便受け",
                                                "一覧を取得できませんでした",
                                                detail == null || detail.isBlank()
                                                        ? "少し待ってから再度お試しください。"
                                                        : detail,
                                                HubPanelView.TONE_DANGER)))),
                List.of(
                        new HubPanelView.Action(
                                ACTION_CLAIM_ALL, "すべて受け取る", HubPanelView.STYLE_PRIMARY, false)),
                "",
                HubPanelView.TONE_INFO,
                false);
    }

    private <T> CompletableFuture<T> runOnMainFuture(Supplier<T> supplier) {
        if (runtime.isPrimaryThread()) {
            try {
                return CompletableFuture.completedFuture(supplier.get());
            } catch (Throwable ex) {
                return CompletableFuture.failedFuture(ex);
            }
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            runtime.runOnMain(
                    () -> {
                        try {
                            future.complete(supplier.get());
                        } catch (Throwable ex) {
                            future.completeExceptionally(ex);
                        }
                    });
        } catch (Throwable ex) {
            future.completeExceptionally(ex);
        }
        return future;
    }

    private HubPanelView gateView(UUID playerId, String entryId, PlayerState state) {
        if (state == null || state.access() == Access.OFFLINE) {
            return offlineView(entryId);
        }
        if (state.access() == Access.DENIED || !hasEntryAccess(playerId, entryId)) {
            return deniedView(entryId);
        }
        return null;
    }

    private boolean hasEntryAccess(UUID playerId, String entryId) {
        return switch (entryId) {
            case ENTRY_MAILBOX, ENTRY_CLAIM -> runtime.hasPermission(playerId, PERMISSION_COMMAND);
            case ENTRY_HUD -> runtime.hasPermission(playerId, PERMISSION_HUD);
            case ENTRY_COORDS -> runtime.hasPermission(playerId, PERMISSION_COORDS_SHARE);
            case ENTRY_DIFFICULTY -> runtime.hasPermission(playerId, PERMISSION_DIFFICULTY_VIEW);
            case ENTRY_OP_CORE -> hasAdminPermission(playerId);
            default -> false;
        };
    }

    private boolean hasAdminPermission(UUID playerId) {
        return runtime.isOp(playerId) || runtime.hasPermission(playerId, PERMISSION_ADMIN);
    }

    private boolean hasDifficultyAdminPermission(UUID playerId) {
        return runtime.isOp(playerId) || runtime.hasPermission(playerId, PERMISSION_DIFFICULTY_ADMIN);
    }

    private HubPanelView offlineView(String entryId) {
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                subtitleFor(entryId),
                "オフライン",
                HubPanelView.TONE_WARN,
                "状態",
                "プレイヤー",
                "オフラインのため表示できません",
                "オンライン時に再度開いてください。");
    }

    private HubPanelView deniedView(String entryId) {
        String permLabel = requiredPermissionLabel(entryId);
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                subtitleFor(entryId),
                "権限なし",
                HubPanelView.TONE_DANGER,
                "アクセス制限",
                "権限",
                "不足 (" + permLabel + ")",
                "この項目を表示する権限がありません。");
    }

    private static String requiredPermissionLabel(String entryId) {
        return switch (entryId) {
            case ENTRY_HUD -> PERMISSION_HUD;
            case ENTRY_COORDS -> PERMISSION_COORDS_SHARE;
            case ENTRY_DIFFICULTY -> PERMISSION_DIFFICULTY_VIEW;
            case ENTRY_OP_CORE -> PERMISSION_ADMIN + " / OP";
            default -> PERMISSION_COMMAND;
        };
    }

    private static HubPanelView unsupportedEntryView(String entryId) {
        return HubPanelView.message(
                entryId,
                "未対応のパネル",
                "",
                "未対応",
                HubPanelView.TONE_WARN,
                "エラー",
                "項目",
                entryId,
                "未対応のパネル項目です。");
    }

    private static HubPanelView errorView(String entryId, String headline, String detail) {
        return HubPanelView.message(
                entryId,
                titleFor(entryId),
                subtitleFor(entryId),
                "エラー",
                HubPanelView.TONE_DANGER,
                "エラー",
                headline,
                detail == null || detail.isBlank() ? "再試行してください。" : detail,
                "");
    }

    private static String unwrapMessage(Throwable ex) {
        if (ex == null) {
            return null;
        }
        Throwable cause = ex instanceof CompletionException && ex.getCause() != null ? ex.getCause() : ex;
        String msg = cause.getMessage();
        return (msg == null || msg.isBlank()) ? cause.getClass().getSimpleName() : msg;
    }

    private static String titleFor(String entryId) {
        return switch (entryId) {
            case ENTRY_CLAIM -> "郵便受け取り";
            case ENTRY_MAILBOX -> "郵便受け";
            case ENTRY_HUD -> "HUD表示";
            case ENTRY_COORDS -> "座標共有";
            case ENTRY_DIFFICULTY -> "稼働日・モブ強化";
            case ENTRY_OP_CORE -> "経済・稼働日・報酬管理";
            default -> "FuguCore";
        };
    }

    private static String subtitleFor(String entryId) {
        return switch (entryId) {
            case ENTRY_CLAIM, ENTRY_MAILBOX -> mailboxSubtitle(entryId);
            case ENTRY_HUD -> "所持金・ステータス表示のON/OFF切替";
            case ENTRY_COORDS -> "現在座標の即時共有とTAB表示設定";
            case ENTRY_DIFFICULTY -> "稼働日数とモブHP/ATK・ドロップ倍率";
            case ENTRY_OP_CORE -> "【OP専用】Core稼働状態・稼働日・テスト操作";
            default -> "";
        };
    }

    private static String mailboxTitle(String entryId) {
        return ENTRY_CLAIM.equals(entryId) ? "郵便受け取り" : "郵便受け";
    }

    private static String mailboxSubtitle(String entryId) {
        return ENTRY_CLAIM.equals(entryId)
                ? "未受取アイテム・報酬の一括受取"
                : "報酬アイテム・コインの受取箱";
    }

    private static OptionalLong parsePositiveInt(String raw, int max) {
        if (raw == null) {
            return OptionalLong.empty();
        }
        String trimmed = raw.replace('\u3000', ' ').trim();
        if (trimmed.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            long val = Long.parseLong(trimmed);
            if (val < 1L || val > max) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(val);
        } catch (NumberFormatException ex) {
            return OptionalLong.empty();
        }
    }

    private static OptionalLong parseMajorToMinor(String raw, int scale, long maxMinor) {
        if (raw == null) {
            return OptionalLong.empty();
        }
        String cleaned = raw.replace('\u3000', ' ').trim().replace(",", "");
        if (cleaned.isEmpty()) {
            return OptionalLong.empty();
        }
        try {
            BigDecimal major = new BigDecimal(cleaned);
            if (major.signum() <= 0) {
                return OptionalLong.empty();
            }
            long minor = VaultAmountConverter.toMinorExact(major, scale);
            if (minor <= 0L || minor > maxMinor) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(minor);
        } catch (RuntimeException ex) {
            return OptionalLong.empty();
        }
    }

    private static long saturatingAdd(long a, long b) {
        if (b > 0L && Long.MAX_VALUE - a < b) {
            return Long.MAX_VALUE;
        }
        return a + b;
    }

    private static final class PluginRuntime implements Runtime {
        private final FuguCorePlugin plugin;

        private PluginRuntime(FuguCorePlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean isPrimaryThread() {
            return Bukkit.isPrimaryThread();
        }

        @Override
        public void runOnMain(Runnable task) {
            if (Bukkit.isPrimaryThread()) {
                task.run();
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, task);
        }

        @Override
        public void runAsync(Runnable task) {
            plugin.getServer().getScheduler().runTaskAsynchronously(plugin, task);
        }

        @Override
        public PlayerState inspectPlayer(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new PlayerState(Access.OFFLINE);
            }
            return new PlayerState(Access.ALLOWED);
        }

        @Override
        public boolean hasPermission(UUID playerId, String permission) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.hasPermission(permission);
        }

        @Override
        public boolean isOp(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            return player != null && player.isOnline() && player.isOp();
        }

        @Override
        public int currencyScale() {
            return plugin.currencyScale();
        }

        @Override
        public boolean isEconomyActive() {
            return plugin.isEconomyActive();
        }

        @Override
        public boolean isClaimProofLedgerEnabled() {
            return plugin.claimsEnabled();
        }

        @Override
        public EntitlementService entitlementService() {
            return plugin.entitlementService();
        }

        @Override
        public ControlContext controlContext() {
            return plugin.controlContext();
        }

        @Override
        public ClaimBatchOutcome claimAll(UUID playerId) {
            Player player = Bukkit.getPlayer(playerId);
            if (player == null || !player.isOnline()) {
                return new ClaimBatchOutcome(0, List.of(), false, false, "オフラインのため受け取れません。");
            }
            if (!player.hasPermission(PERMISSION_COMMAND)) {
                return new ClaimBatchOutcome(0, List.of(), false, false, "権限がありません。");
            }
            if (!plugin.isEconomyActive()) {
                return new ClaimBatchOutcome(0, List.of(), false, false, MAINTENANCE_MESSAGE);
            }
            if (!plugin.claimsEnabled()) {
                return new ClaimBatchOutcome(0, List.of(), false, false, LEDGER_STOP_MESSAGE);
            }
            return plugin.claimAllFromPanel(player);
        }

        @Override
        public HudSnapshot hudSnapshot(UUID playerId) {
            CompanionHudPublisher hud = plugin.companionHudPublisher();
            if (hud == null) {
                return null;
            }
            Player player = Bukkit.getPlayer(playerId);
            boolean isOp = player != null && player.isOp();
            return new HudSnapshot(
                    hud.isMoneyVisible(playerId),
                    hud.isStatsVisible(playerId),
                    hud.isPerfVisible(playerId),
                    isOp,
                    isOp ? hud.currentTps() : -1.0d,
                    isOp ? hud.currentMspt() : -1.0d);
        }

        @Override
        public boolean toggleHud(UUID playerId, String noticeType) {
            CompanionHudPublisher hud = plugin.companionHudPublisher();
            Player player = Bukkit.getPlayer(playerId);
            if (hud == null || player == null || !player.isOnline()) {
                return false;
            }
            hud.sendHudToggle(player, noticeType);
            return true;
        }

        @Override
        public CoordsSnapshot coordsSnapshot(UUID playerId) {
            CoordinateShareBridge bridge = plugin.coordinateShareBridge();
            Player player = Bukkit.getPlayer(playerId);
            if (bridge == null || player == null || !player.isOnline()) {
                return null;
            }
            CoordinateShareService.ServerCoordinates coords = bridge.currentCoordinates(player);
            return new CoordsSnapshot(
                    coords.worldName(),
                    coords.x(),
                    coords.y(),
                    coords.z(),
                    bridge.visibilityOf(playerId),
                    player.hasPermission(PERMISSION_COORDS_SHARE),
                    player.hasPermission(PERMISSION_COORDS_VISIBILITY));
        }

        @Override
        public ActionOutcome shareCoordsNow(UUID playerId) {
            CoordinateShareBridge bridge = plugin.coordinateShareBridge();
            Player player = Bukkit.getPlayer(playerId);
            if (bridge == null || player == null || !player.isOnline()) {
                return new ActionOutcome(false, "座標機能は利用できません。");
            }
            CoordinateShareBridge.PanelShareResult res = bridge.shareFromPanel(player);
            return new ActionOutcome(res.shared(), res.message());
        }

        @Override
        public ActionOutcome setCoordsVisibility(
                UUID playerId, CoordinateShareService.Visibility visibility) {
            CoordinateShareBridge bridge = plugin.coordinateShareBridge();
            Player player = Bukkit.getPlayer(playerId);
            if (bridge == null || player == null || !player.isOnline()) {
                return new ActionOutcome(false, "座標機能は利用できません。");
            }
            boolean ok = bridge.setVisibility(player, visibility);
            return new ActionOutcome(
                    ok,
                    ok
                            ? "TAB座標表示を「" + visibilityLabel(visibility) + "」に変更しました"
                            : "TAB座標表示を変更できませんでした");
        }

        @Override
        public DifficultySnapshot difficultySnapshot() {
            ServerDayService service = plugin.serverDayService();
            MobDayCap cap = plugin.mobDayCap();
            if (service == null || cap == null) {
                return null;
            }
            return new DifficultySnapshot(service.snapshot(), cap);
        }

        @Override
        public DifficultySnapshot setServerDay(int day) {
            ServerDayService service = plugin.serverDayService();
            MobDayCap cap = plugin.mobDayCap();
            if (service == null || cap == null) {
                return null;
            }
            return new DifficultySnapshot(service.setDay(day), cap);
        }

        @Override
        public ControlStatusSnapshot controlStatusSnapshot(UUID playerId) {
            var core = plugin.core();
            ControlContext ctx = plugin.controlContext();
            String localState = "UNINITIALIZED";
            if (core != null) {
                ControlPlaneService.StatusResult status = core.controlPlane().status();
                localState = status.localState().name();
            }
            String depId = ctx == null ? "none" : ctx.deploymentId().value();
            long epoch = ctx == null ? 0L : ctx.controlEpoch();
            ServerDayService dayService = plugin.serverDayService();
            int day = dayService == null ? 1 : dayService.cachedOrLoad().currentDay();
            int openHolds = 0;
            if (core != null && ctx != null && plugin.isEconomyActive()) {
                openHolds =
                        core.currency()
                                .listOpenHolds(new PlayerId(playerId.toString()), ctx)
                                .size();
            }
            return new ControlStatusSnapshot(
                    localState, depId, epoch, plugin.isEconomyActive(), day, openHolds);
        }

        @Override
        public String runSelftest() {
            Path world = plugin.getServer().getWorldContainer().toPath().resolve("world");
            boolean modern = PlayerdataPaths.isModernLayout(world);
            return "selftest modernLayout="
                    + modern
                    + " playersDir="
                    + world.resolve("players");
        }

        @Override
        public CompletableFuture<ActionOutcome> grantAsyncTestReward(UUID playerId, long minor) {
            var core = plugin.core();
            ControlContext ctx = plugin.controlContext();
            CurrencyId curId = plugin.currencyId();
            if (core == null || ctx == null || curId == null || !plugin.isEconomyActive()) {
                return CompletableFuture.completedFuture(
                        new ActionOutcome(false, MAINTENANCE_MESSAGE));
            }
            IdempotencyKey key =
                    new IdempotencyKey(
                            "op-panel-reward-" + playerId + "-" + System.currentTimeMillis());
            CurrencyService.PostingRequest req =
                    new CurrencyService.PostingRequest(
                            key,
                            new PlayerId(playerId.toString()),
                            new AccountId("unused:sink"),
                            Money.ofMinor(curId, minor),
                            ctx,
                            "op_panel_asyncreward");
            MailboxFormatter fmt = new MailboxFormatter(plugin.currencyScale());
            try {
                return core.currency()
                        .postSourceRewardAsync(req)
                        .handle(
                                (result, err) -> {
                                    if (err != null) {
                                        return new ActionOutcome(
                                                false, "テスト報酬失敗: " + unwrapMessage(err));
                                    }
                                    if (result == null || result.errorCode() != FuguErrorCode.OK) {
                                        return new ActionOutcome(
                                                false,
                                                "テスト報酬失敗: "
                                                        + (result == null
                                                                ? "null"
                                                                : result.errorCode().name()));
                                    }
                                    return new ActionOutcome(
                                            true,
                                            "テスト報酬 +" + fmt.formatCoins(minor) + " コインを付与しました");
                                });
            } catch (Throwable ex) {
                return CompletableFuture.completedFuture(
                        new ActionOutcome(false, "テスト報酬失敗: " + unwrapMessage(ex)));
            }
        }

        @Override
        public ActionOutcome smokeCompleteDaily(UUID playerId) {
            DailyChallengeService daily = plugin.dailyChallengeService();
            if (daily == null) {
                return new ActionOutcome(false, "デイリー課題サービスが無効です。");
            }
            daily.smokeComplete(
                    new PlayerId(playerId.toString()), DailyChallengeService.ClaimTarget.ALL);
            return new ActionOutcome(true, "本日のデイリー課題 3 件を完了状態にしました。");
        }
    }
}
