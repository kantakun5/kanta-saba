package dev.fugu.proposal.bridge;

import dev.fugu.api.economy.AnonymousAggregateService;
import dev.fugu.api.economy.AnonymousAggregateSnapshot;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.proposal.ProposalDocument;
import dev.fugu.proposal.ProposalSchemaValidator;
import dev.fugu.proposal.ProposalVerifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class FuguAiCommand implements CommandExecutor, TabCompleter {
    private final FuguProposalBridgePlugin plugin;
    private final WorkerClient worker;
    private final ProposalInbox inbox;

    public FuguAiCommand(FuguProposalBridgePlugin plugin, WorkerClient worker, ProposalInbox inbox) {
        this.plugin = plugin;
        this.worker = worker;
        this.inbox = inbox;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(
                    "/fuguai <status|export|pull|list|show|prices|approve|forge-test>");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "status" -> status(sender);
            case "export" -> export(sender);
            case "pull" -> pull(sender);
            case "list" -> list(sender);
            case "show" -> show(sender, args);
            case "prices" -> prices(sender);
            case "approve" -> approve(sender, args);
            case "forge-test" -> forgeTest(sender);
            default ->
                    sender.sendMessage(
                            "/fuguai <status|export|pull|list|show|prices|approve|forge-test>");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return List.of(
                            "status",
                            "export",
                            "pull",
                            "list",
                            "show",
                            "prices",
                            "approve",
                            "forge-test")
                    .stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        if (args.length == 2
                && (args[0].equalsIgnoreCase("approve") || args[0].equalsIgnoreCase("show"))) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return inbox.list().stream()
                    .map(ProposalInbox.Entry::proposalId)
                    .filter(id -> id.toLowerCase(Locale.ROOT).startsWith(prefix))
                    .toList();
        }
        return List.of();
    }

    private ProposalVerifier verifier() {
        return new ProposalVerifier(plugin.sharedSecret(), plugin.deploymentId());
    }

    private String deploymentId() {
        return plugin.deploymentId();
    }

    private Optional<AnonymousAggregateService> aggregates() {
        return Optional.ofNullable(
                Bukkit.getServicesManager().load(AnonymousAggregateService.class));
    }

    private void status(CommandSender sender) {
        sender.sendMessage("EconomyProposalWorker probe… (" + worker.baseUrl() + ")");
        worker.healthAsync()
                .orTimeout(3, TimeUnit.SECONDS)
                .whenComplete(
                        (up, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (err != null || up.isEmpty()) {
                                                        sender.sendMessage(
                                                                "worker=DOWN（kill 耐性: ゲーム継続・AI提案のみ不可） inbox="
                                                                        + inbox.size());
                                                        return;
                                                    }
                                                    String body = up.get();
                                                    sender.sendMessage(
                                                            "worker=UP inbox="
                                                                    + inbox.size()
                                                                    + " mode="
                                                                    + modeOf(body)
                                                                    + " proposeTimeoutMs="
                                                                    + worker.proposeTimeoutMs());
                                                }));
    }

    private static String modeOf(String body) {
        String needle = "\"mode\":\"";
        int at = body == null ? -1 : body.indexOf(needle);
        if (at < 0) {
            return "aggregate-heuristic";
        }
        int start = at + needle.length();
        int end = body.indexOf('"', start);
        if (end < 0) {
            return "aggregate-heuristic";
        }
        return body.substring(start, end);
    }

    private void export(CommandSender sender) {
        Optional<AnonymousAggregateService> svc = aggregates();
        if (svc.isEmpty()) {
            sender.sendMessage("AnonymousAggregateService 未登録（FuguCore）");
            return;
        }
        sender.sendMessage("aggregate export…");
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            try {
                                AnonymousAggregateSnapshot snap = svc.get().snapshot(deploymentId());
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    sender.sendMessage("OK " + snap.summaryLine());
                                                    sender.sendMessage(
                                                            "(PIIなし JSON "
                                                                    + snap.toJson().length()
                                                                    + " bytes — worker へは /fuguai pull)");
                                                });
                            } catch (Exception ex) {
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        sender.sendMessage(
                                                                "export 失敗: " + ex.getMessage()));
                            }
                        });
    }

    private void pull(CommandSender sender) {
        if (!sender.hasPermission("fugu.ai.pull") && !sender.isOp()) {
            sender.sendMessage("permission fugu.ai.pull が必要（op または LuckPerms）");
            return;
        }
        Optional<AnonymousAggregateService> svc = aggregates();
        if (svc.isEmpty()) {
            sender.sendMessage("AnonymousAggregateService 未登録（FuguCore）");
            return;
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        long nowSec = Instant.now().getEpochSecond();
        if (oracle != null && JevCadence.paused(nowSec, oracle.jevPausedUntilEpochSec())) {
            sender.sendMessage("価格表リセット後の停止中です（次の 02:00 JST まで）");
            return;
        }
        long cooldownMs =
                Math.max(1_000L, plugin.getConfig().getLong("manual-pull-cooldown-ms", 60_000L));
        long gapMs =
                Math.max(
                        0L,
                        plugin.getConfig()
                                .getLong("jev-min-gap-millis", JevCadence.MIN_GAP_MILLIS));
        PullGate.Result gate =
                plugin.pullGate().tryBegin(System.currentTimeMillis(), cooldownMs, gapMs);
        if (gate.decision() == PullGate.Decision.BUSY) {
            sender.sendMessage("提案の取得は既に実行中です");
            return;
        }
        if (gate.decision() == PullGate.Decision.COOLDOWN) {
            long seconds = Math.max(1L, (gate.retryAfterMs() + 999L) / 1000L);
            sender.sendMessage("クールダウン中です（あと " + seconds + " 秒）");
            return;
        }
        sender.sendMessage("aggregate → worker pull…");
        try {
            runPullAsync(sender);
        } catch (RuntimeException ex) {
            plugin.pullGate().end();
            sender.sendMessage("pull 開始失敗: " + ex.getClass().getSimpleName());
        }
    }

    /** Startup and the long safety-net pass: the whole catalog. */
    void scheduledPullAndAutoApply() {
        runAuto(true);
    }

    /** Debounced pass for items traded since the last evaluation. */
    void scheduledDirty() {
        runAuto(false);
    }

    /**
     * Background loop: snapshot → worker → verify → auto-apply. Full passes run at startup and on
     * the safety-net interval. Dirty passes run after trades, at least {@link JevCadence#MIN_GAP_MILLIS}
     * apart, and only for items whose 24h cooldown has elapsed. A table reset pauses both.
     */
    private boolean autoApplyEnabled() {
        return plugin.getConfig().getBoolean("auto-apply-within-guardrail", false);
    }

    private void runAuto(boolean full) {
        Optional<AnonymousAggregateService> svc = aggregates();
        if (svc.isEmpty()) {
            plugin.getLogger().warning("schedule skip: AnonymousAggregateService missing");
            return;
        }
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        long nowSec = Instant.now().getEpochSecond();
        long pausedUntil = oracle == null ? 0L : oracle.jevPausedUntilEpochSec();
        if (JevCadence.paused(nowSec, pausedUntil)) {
            plugin.getLogger().info("schedule skip: jev paused until " + pausedUntil);
            return;
        }
        final List<String> only;
        if (!full) {
            if (oracle == null) {
                return;
            }
            List<String> ready = oracle.readyDirtyTargets(nowSec);
            if (ready.isEmpty()) {
                return;
            }
            only = ready;
        } else {
            only = null;
        }
        long gap = Math.max(0L, plugin.getConfig().getLong("jev-min-gap-millis", JevCadence.MIN_GAP_MILLIS));
        PullGate.Result gate =
                plugin.pullGate().tryBegin(System.currentTimeMillis(), gap, gap);
        if (gate.decision() != PullGate.Decision.STARTED) {
            return;
        }
        boolean handedToMain = false;
        try {
            boolean up = worker.healthAsync().orTimeout(3, TimeUnit.SECONDS).join().isPresent();
            if (!up) {
                plugin.getLogger().warning("schedule skip: worker DOWN");
                return;
            }
            AnonymousAggregateSnapshot snap = svc.get().snapshot(deploymentId());
            int maxEvalTargets = plugin.getConfig().getInt("max-eval-targets", 120);
            Set<String> allowed = only == null ? null : Set.copyOf(only);
            CatalogSlice.SliceResult sliced =
                    CatalogSlice.sliceForEval(snap.toJson(), allowed, maxEvalTargets);
            String aggJson = sliced.json();
            List<String> evaluatedTargets = sliced.evaluatedIds();
            if (evaluatedTargets.isEmpty()) {
                return;
            }
            Optional<String> json =
                    worker.proposeAsync(aggJson)
                            .orTimeout(
                                    Math.max(20, worker.proposeTimeoutMs() / 1000 + 5), TimeUnit.SECONDS)
                            .join();
            if (json.isEmpty()) {
                plugin.getLogger().warning("schedule pull: empty worker response");
                return;
            }
            final List<String> targetsFinal = evaluatedTargets;
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                try {
                                    ScheduledIngestOutcome outcome =
                                            ingestScheduled(
                                                    json.get(),
                                                    verifier(),
                                                    inbox,
                                                    oracle,
                                                    plugin.requireDualApprove(),
                                                    autoApplyEnabled(),
                                                    plugin.getLogger());
                                    if (oracle == null || !outcome.clearDirty()) {
                                        return;
                                    }
                                    List<String> toClear =
                                            dirtyTargetsToClear(targetsFinal, outcome.doc());
                                    if (!toClear.isEmpty()) {
                                        oracle.clearDirtyTargets(toClear);
                                    }
                                } finally {
                                    plugin.pullGate().end();
                                }
                            });
            handedToMain = true;
        } catch (Exception ex) {
            plugin.getLogger().warning("schedule pull failed: " + ex.getMessage());
        } finally {
            if (!handedToMain) {
                plugin.pullGate().end();
            }
        }
    }

    record ScheduledIngestOutcome(boolean clearDirty, ProposalDocument doc) {}

    static ScheduledIngestOutcome ingestScheduled(
            String proposalJson,
            ProposalVerifier verifier,
            ProposalInbox inbox,
            PriceOracleService oracle,
            boolean requireDualApprove,
            boolean autoApplyEnabled,
            Logger logger) {
        ProposalDocument doc = ProposalDocument.parseJson(proposalJson);
        ProposalVerifier.Result v = verifier.verify(doc);
        if (!v.ok()) {
            if (logger != null) {
                logger.warning("schedule REJECT " + v.code() + " " + v.detail());
            }
            return new ScheduledIngestOutcome(false, doc);
        }
        if (!inbox.putPending(doc.proposalId(), proposalJson)) {
            if (logger != null) {
                logger.info("schedule duplicate proposalId=" + doc.proposalId() + " skipped");
            }
            // Keep the dirty target so a later pass can replace/retry it.
            return new ScheduledIngestOutcome(false, doc);
        }
        if (requireDualApprove || !autoApplyEnabled) {
            if (logger != null) {
                logger.info("schedule PENDING proposalId=" + doc.proposalId() + " await approval");
            }
            // Never clear dirty marks while proposal is only PENDING human approval.
            return new ScheduledIngestOutcome(false, doc);
        }
        PriceOracleService.ApplyResult applied = OracleApplier.apply(doc, "auto:scheduler", oracle);
        if (applied.ok()) {
            inbox.markApplied(doc.proposalId(), applied.detail());
            if (logger != null) {
                logger.info(
                        "schedule AUTO-APPLY proposalId="
                                + doc.proposalId()
                                + " "
                                + OracleApplier.humanizeDetail(applied.detail()));
            }
            return new ScheduledIngestOutcome(true, doc);
        } else {
            inbox.markApplyFailed(doc.proposalId(), applied.code() + " " + applied.detail());
            if (logger != null) {
                logger.warning(
                        "schedule AUTO-APPLY failed "
                                + applied.code()
                                + " "
                                + applied.detail());
            }
            return new ScheduledIngestOutcome(false, doc);
        }
    }

    static List<String> dirtyTargetsToClear(List<String> evaluatedTargets, ProposalDocument doc) {
        if (evaluatedTargets == null || evaluatedTargets.isEmpty() || doc == null) {
            return List.of();
        }
        boolean heuristicFallback =
                doc.warnings().contains("jev-fallback-heuristic")
                        || doc.warnings().contains("deterministic-heuristic");
        // When top-12 cap is not hit and Jev ran normally, all evaluated items were applied or confirmed NO_CHANGE.
        if (!heuristicFallback && doc.proposals().size() < ProposalSchemaValidator.MAX_PROPS) {
            return List.copyOf(evaluatedTargets);
        }
        // Top-12 cap hit: keep non-proposed items dirty so cut_by_top12 items are not dropped.
        Set<String> proposedIds = new LinkedHashSet<>();
        for (ProposalDocument.PriceProposal p : doc.proposals()) {
            if (p != null && p.targetId() != null) {
                proposedIds.add(p.targetId());
            }
        }
        List<String> out = new ArrayList<>();
        for (String id : evaluatedTargets) {
            if (proposedIds.contains(id)) {
                out.add(id);
            }
        }
        return List.copyOf(out);
    }

    private void runPullAsync(CommandSender sender) {
        Optional<AnonymousAggregateService> svc = aggregates();
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            try {
                                AnonymousAggregateSnapshot snap = svc.get().snapshot(deploymentId());
                                int maxEvalTargets =
                                        plugin.getConfig().getInt("max-eval-targets", 120);
                                String aggJson =
                                        CatalogSlice.sliceForEval(snap.toJson(), null, maxEvalTargets)
                                                .json();
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        sender.sendMessage(
                                                                "agg " + snap.summaryLine()));
                                worker.proposeAsync(aggJson)
                                        .orTimeout(
                                                Math.max(20, worker.proposeTimeoutMs() / 1000 + 5),
                                                TimeUnit.SECONDS)
                                        .whenComplete(
                                                (json, err) -> {
                                                    try {
                                                        Bukkit.getScheduler()
                                                                .runTask(
                                                                        plugin,
                                                                        () -> {
                                                                            try {
                                                                                if (err != null) {
                                                                                    sender.sendMessage(
                                                                                            "pull 失敗: "
                                                                                                    + err
                                                                                                            .getClass()
                                                                                                            .getSimpleName()
                                                                                                    + " "
                                                                                                    + err
                                                                                                            .getMessage());
                                                                                    return;
                                                                                }
                                                                                if (json.isEmpty()) {
                                                                                    sender.sendMessage(
                                                                                            "pull 失敗（worker 応答不良。logs を確認）");
                                                                                    return;
                                                                                }
                                                                                ingest(
                                                                                        sender,
                                                                                        json.get(),
                                                                                        false);
                                                                            } finally {
                                                                                plugin.pullGate().end();
                                                                            }
                                                                        });
                                                    } catch (RuntimeException ex) {
                                                        plugin.pullGate().end();
                                                    }
                                                });
                            } catch (Exception ex) {
                                plugin.pullGate().end();
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () ->
                                                        sender.sendMessage(
                                                                "pull 失敗: " + ex.getMessage()));
                            }
                        });
    }

    private void ingest(CommandSender sender, String proposalJson, boolean expectFail) {
        ProposalDocument doc = ProposalDocument.parseJson(proposalJson);
        ProposalVerifier.Result v = verifier().verify(doc);
        if (!v.ok()) {
            sender.sendMessage("REJECT " + v.code() + " " + v.detail());
            if (expectFail) {
                sender.sendMessage("forge-test PASS（偽造を拒否）");
            }
            return;
        }
        if (expectFail) {
            sender.sendMessage("forge-test FAIL（通ってしまった）");
            return;
        }
        if (!inbox.putPending(doc.proposalId(), proposalJson)) {
            sender.sendMessage(
                    "REJECT DUPLICATE 同じ proposalId が既にあります（内容は上書きしません）");
            return;
        }
        sender.sendMessage(
                "OK pull proposalId="
                        + doc.proposalId()
                        + " props="
                        + doc.proposals().size()
                        + "（残高未変更）");
        if (doc.proposals().isEmpty()) {
            String reason =
                    doc.noChangeReason().isBlank() ? "(理由なし)" : doc.noChangeReason();
            sender.sendMessage("  ※価格提案なし — Oracle は NO_CHANGE: " + reason);
        }
        for (ProposalDocument.Observation o : doc.observations()) {
            if ("gini".equals(o.metric())
                    || "player_count".equals(o.metric())
                    || "total_supply_minor".equals(o.metric())
                    || "source_volume_minor".equals(o.metric())
                    || "sink_volume_minor".equals(o.metric())
                    || "basket_index".equals(o.metric())) {
                sender.sendMessage("  obs " + o.metric() + "=" + o.value());
            }
        }
        if (plugin.requireDualApprove() || !autoApplyEnabled()) {
            sender.sendMessage(
                    "承認待ち（自動適用は"
                            + (plugin.requireDualApprove() ? "dual approve 必須" : "無効")
                            + "）");
            promptApprove(sender, doc.proposalId());
            return;
        }
        if (autoApplyEnabled()) {
            PriceOracleService.ApplyResult applied = OracleApplier.apply(doc, "auto:ingest");
            if (applied.ok()) {
                inbox.markApplied(doc.proposalId(), applied.detail());
                String yen = OracleApplier.humanizeDetail(applied.detail());
                sender.sendMessage(
                        "§aAUTO-APPLY§r version="
                                + applied.catalogVersion()
                                + " "
                                + yen
                                + " — /fuguai prices");
            } else {
                inbox.markApplyFailed(doc.proposalId(), applied.code() + " " + applied.detail());
                sender.sendMessage(
                        "§eAUTO-APPLY 保留§r "
                                + applied.code()
                                + " "
                                + applied.detail()
                                + (plugin.requireDualApprove()
                                        ? " — dual approve 可: /fuguai approve"
                                        : " — 単一 approve 可: /fuguai approve"));
                promptApprove(sender, doc.proposalId());
            }
            return;
        }
        promptApprove(sender, doc.proposalId());
    }

    private void promptApprove(CommandSender sender, String proposalId) {
        String cmd = "/fuguai approve " + proposalId;
        if (sender instanceof Player player) {
            player.sendMessage(buildApprovePromptComponent(proposalId));
            player.sendMessage(
                    Component.text("（または /fuguai approve だけで最新 PENDING）", NamedTextColor.GRAY));
        } else {
            sender.sendMessage("approve: " + cmd + " または /fuguai approve（最新）");
        }
    }

    static Component buildApprovePromptComponent(String proposalId) {
        String cmd = "/fuguai approve " + proposalId;
        return Component.text("[クリックで approve] " + cmd, NamedTextColor.AQUA)
                .clickEvent(ClickEvent.runCommand(cmd))
                .hoverEvent(HoverEvent.showText(Component.text("UUID 打ち間違い防止")));
    }

    private void list(CommandSender sender) {
        if (inbox.size() == 0) {
            sender.sendMessage("inbox empty — /fuguai pull");
            return;
        }
        int shown = 0;
        for (ProposalInbox.Entry e : inbox.list()) {
            if (shown >= 50) {
                sender.sendMessage("  … 残り " + (inbox.size() - shown) + " 件");
                break;
            }
            sender.sendMessage(
                    e.proposalId()
                            + " status="
                            + e.status()
                            + " approvers="
                            + e.approvers().size());
            shown++;
        }
    }

    private void show(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("/fuguai show <proposalId>");
            return;
        }
        resolveId(args[1].trim())
                .ifPresentOrElse(
                        e -> {
                            ProposalDocument doc = ProposalDocument.parseJson(e.json());
                            sender.sendMessage(
                                    "id="
                                            + e.proposalId()
                                            + " status="
                                            + e.status()
                                            + " period="
                                            + doc.analysisPeriod());
                            for (ProposalDocument.Observation o : doc.observations()) {
                                sender.sendMessage(
                                        "  obs " + o.metric() + "=" + o.value());
                            }
                            int shown = 0;
                            for (ProposalDocument.PriceProposal p : doc.proposals()) {
                                if (shown >= 50) {
                                    sender.sendMessage(
                                            "  … 残り "
                                                    + (doc.proposals().size() - shown)
                                                    + " 件");
                                    break;
                                }
                                sender.sendMessage(
                                        "  "
                                                + p.targetId()
                                                + " "
                                                + p.current()
                                                + "→"
                                                + p.proposed()
                                                + " risk="
                                                + p.risk());
                                shown++;
                            }
                            if (!doc.warnings().isEmpty()) {
                                List<String> warnings = doc.warnings();
                                String joined =
                                        String.join(
                                                ",",
                                                warnings.subList(
                                                        0, Math.min(50, warnings.size())));
                                if (warnings.size() > 50) {
                                    joined += ",…";
                                }
                                sender.sendMessage("  warnings=" + joined);
                            }
                            if (e.applyDetail() != null && !e.applyDetail().isBlank()) {
                                sender.sendMessage("  apply=" + e.applyDetail());
                            }
                            sender.sendMessage("（S10-3: dual approve → Oracle apply / 残高は不変）");
                        },
                        () -> sender.sendMessage("unknown proposalId — /fuguai list"));
    }

    private void prices(CommandSender sender) {
        PriceOracleService oracle =
                Bukkit.getServicesManager().load(PriceOracleService.class);
        if (oracle == null) {
            sender.sendMessage("PriceOracleService 未登録（FuguCore）");
            return;
        }
        List<PriceOracleService.Quote> quotes = oracle.listQuotes();
        if (quotes.isEmpty()) {
            sender.sendMessage("oracle empty — dual approve 後に価格が入る");
            return;
        }
        sender.sendMessage("Price Oracle (" + quotes.size() + ")");
        int shown = 0;
        for (PriceOracleService.Quote q : quotes) {
            if (shown >= 50) {
                break;
            }
            sender.sendMessage(
                    "  "
                            + q.targetId()
                            + "="
                            + q.price()
                            + " v"
                            + q.version()
                            + " prop="
                            + q.lastProposalId());
            shown++;
        }
        if (quotes.size() > shown) {
            sender.sendMessage("  … 残り " + (quotes.size() - shown) + " 件");
        }
    }

    private void approve(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("players only（dual stub は player UUID）");
            return;
        }
        if (!sender.hasPermission("fugu.ai.approve") && !sender.isOp()) {
            sender.sendMessage(
                    "permission fugu.ai.approve が必要（LuckPermsなら付与するか OP に）");
            return;
        }
        if (!ApproverPolicy.allowed(
                player.getUniqueId(),
                plugin.getConfig().getStringList("approver-allowlist"))) {
            sender.sendMessage("このプレイヤーは承認者リストに含まれていません");
            return;
        }
        Optional<ProposalInbox.Entry> target;
        if (args.length < 2 || args[1].isBlank()) {
            target =
                    inbox.list().stream()
                            .filter(
                                    e ->
                                            e.status() == ProposalInbox.Status.PENDING
                                                    || e.status()
                                                            == ProposalInbox.Status.APPROVED_PARTIAL)
                            .max(Comparator.comparingLong(ProposalInbox.Entry::notedAtEpochMs));
            if (target.isEmpty()) {
                sender.sendMessage("PENDING なし — 先に /fuguai pull");
                return;
            }
            sender.sendMessage("latest → " + target.get().proposalId());
        } else {
            target = resolveId(args[1].trim());
            if (target.isEmpty()) {
                sender.sendMessage(
                        "unknown proposalId（打ち間違い？）— /fuguai list か /fuguai approve");
                return;
            }
        }
        var updated =
                inbox.approve(
                        target.get().proposalId(),
                        player.getUniqueId(),
                        plugin.requiredApprovers());
        if (updated.isEmpty()) {
            sender.sendMessage("unknown proposalId");
            return;
        }
        ProposalInbox.Entry e = updated.get();
        int need = plugin.requiredApprovers();
        sender.sendMessage(
                "approve noted by "
                        + player.getName()
                        + " status="
                        + e.status()
                        + " count="
                        + e.approvers().size()
                        + "/"
                        + need);
        if (e.status() == ProposalInbox.Status.APPROVED_PARTIAL) {
            sender.sendMessage("もう" + (need - e.approvers().size()) + "人の承認が必要");
        }
        if (e.status() == ProposalInbox.Status.ACCEPTED_STUB) {
            applyToOracle(sender, e, player.getName());
        }
    }

    private void applyToOracle(CommandSender sender, ProposalInbox.Entry e, String actor) {
        PriceOracleService oracle = Bukkit.getServicesManager().load(PriceOracleService.class);
        applyToOracle(
                sender,
                e,
                actor,
                verifier(),
                inbox,
                oracle,
                plugin.requiredApprovers());
    }

    static void applyToOracle(
            CommandSender sender,
            ProposalInbox.Entry e,
            String actor,
            ProposalVerifier verifier,
            ProposalInbox inbox,
            PriceOracleService oracle,
            int requiredApprovers) {
        ProposalDocument doc = ProposalDocument.parseJson(e.json());
        ProposalVerifier.Result verify = verifier.verify(doc);
        if (!verify.ok()) {
            inbox.reject(e.proposalId());
            sender.sendMessage(
                    "REJECT " + verify.code() + " " + verify.detail() + "（適用しません）");
            return;
        }
        if (!e.proposalId().equals(doc.proposalId())) {
            inbox.reject(e.proposalId());
            sender.sendMessage("REJECT PROPOSAL_ID（inbox と本文が一致しません）");
            return;
        }
        if (e.approvers().size() < requiredApprovers) {
            inbox.reopen(e.proposalId());
            sender.sendMessage(
                    "承認が足りません（" + e.approvers().size() + "/" + requiredApprovers + "）");
            return;
        }
        if (oracle != null
                && JevCadence.paused(
                        Instant.now().getEpochSecond(), oracle.jevPausedUntilEpochSec())) {
            inbox.reopen(e.proposalId());
            sender.sendMessage("価格表リセット後の停止中です（次の 02:00 JST まで）");
            return;
        }
        PriceOracleService.ApplyResult result = OracleApplier.apply(doc, "dual:" + actor, oracle);
        if (!result.ok()) {
            if ("PAUSED".equals(result.code())) {
                inbox.reopen(e.proposalId());
                sender.sendMessage("価格表リセット後の停止中です（次の 02:00 JST まで）");
                return;
            }
            inbox.markApplyFailed(e.proposalId(), result.code() + " " + result.detail());
            sender.sendMessage(
                    "APPLY_FAILED " + result.code() + " " + result.detail() + "（残高は不変）");
            return;
        }
        inbox.markApplied(e.proposalId(), result.detail());
        if (oracle != null && !doc.proposals().isEmpty()) {
            List<String> appliedIds = new ArrayList<>();
            for (ProposalDocument.PriceProposal p : doc.proposals()) {
                if (p != null && p.targetId() != null) {
                    appliedIds.add(p.targetId());
                }
            }
            if (!appliedIds.isEmpty()) {
                oracle.clearDirtyTargets(appliedIds);
            }
        }
        if (result.detail() != null && result.detail().startsWith("NO_CHANGE:")) {
            sender.sendMessage(
                    "APPLIED (価格変更なし) "
                            + result.detail().substring("NO_CHANGE:".length())
                            + " — /fuguai prices は空のまま可");
            return;
        }
        sender.sendMessage(
                "APPLIED Oracle v"
                        + result.catalogVersion()
                        + " "
                        + OracleApplier.humanizeDetail(result.detail())
                        + "（残高は不変・/fuguai prices）");
    }

    private Optional<ProposalInbox.Entry> resolveId(String raw) {
        Optional<ProposalInbox.Entry> exact = inbox.get(raw);
        if (exact.isPresent()) {
            return exact;
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        List<ProposalInbox.Entry> hits =
                inbox.list().stream()
                        .filter(e -> e.proposalId().toLowerCase(Locale.ROOT).startsWith(lower))
                        .toList();
        if (hits.size() == 1) {
            return Optional.of(hits.get(0));
        }
        return Optional.empty();
    }

    private void forgeTest(CommandSender sender) {
        sender.sendMessage("forgery fixture を検証…");
        worker.proposeAsync()
                .orTimeout(Math.max(20, worker.proposeTimeoutMs() / 1000 + 5), TimeUnit.SECONDS)
                .whenComplete(
                        (json, err) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                plugin,
                                                () -> {
                                                    if (err != null || json.isEmpty()) {
                                                        sender.sendMessage(
                                                                "forge-test 失敗: worker DOWN");
                                                        return;
                                                    }
                                                    ProposalDocument doc =
                                                            ProposalDocument.parseJson(json.get());
                                                    ProposalDocument forged =
                                                            doc.withSig("000000forged000000");
                                                    ingest(sender, forged.toJson(), true);
                                                }));
    }
}
