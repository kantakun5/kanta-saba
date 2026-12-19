package dev.fugu.chatai;

import dev.fugu.chatai.consent.ConsentPolicy;
import dev.fugu.chatai.consent.ConsentService;
import dev.fugu.chatai.knowledge.KnowledgeDoc;
import dev.fugu.chatai.store.StoredMessage;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * Bukkit command surface for {@code /ai} / {@code /a}. All durable work is delegated off the
 * main thread through {@link ChatAiService}; this class only resolves sender/permission gates
 * and renders replies on the main thread. It references no Core API types, so a missing or old
 * Core cannot break basic commands/chat.
 *
 * <p>Permissions: question/help/docs/persona/clear/consent-show/grant/deny/history require
 * {@code fugu.chatai.use}; status/reload require {@code fugu.chatai.admin} (or console);
 * {@code consent revoke} requires only the player's identity — never use permission and never
 * a running route. Payloads (question/persona/docs words/nonce) are read from the raw args,
 * with the parser used for intent classification, so parser field conventions cannot corrupt
 * user text. ({@code consent categories ...} is handled from raw args first because the L0
 * parser has no kind for the category-selection step.)
 */
public final class ChatAiCommand implements CommandExecutor, TabCompleter {

    private static final String PERM_USE = "fugu.chatai.use";
    private static final String PERM_ADMIN = "fugu.chatai.admin";
    private static final DateTimeFormatter DAY_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.of("Asia/Tokyo"));

    private final ChatAiService service;
    private final ChatAiCommandParser parser;
    private volatile Runnable reloadAction;

    public ChatAiCommand(ChatAiService service) {
        this(service, new ChatAiCommandParser());
    }

    public ChatAiCommand(ChatAiService service, ChatAiCommandParser parser) {
        this.service = service;
        this.parser = parser == null ? new ChatAiCommandParser() : parser;
    }

    /** Plugin wiring hook (addition): re-reads file config, then reloads the service. */
    void setReloadAction(Runnable reloadAction) {
        this.reloadAction = reloadAction;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender == null) {
            return true;
        }
        String[] safeArgs = args == null ? new String[0] : args;

        // Identity-only revocation first: it must work without use permission, while the
        // feature/route is OFF, and even when the service was stopped.
        if (isConsentRevoke(safeArgs)) {
            handleConsentRevoke(sender);
            return true;
        }
        // External category selection (raw args; see class javadoc).
        if (isConsentCategories(safeArgs)) {
            handleConsentCategories(sender, safeArgs);
            return true;
        }

        ChatAiCommandParser.ParsedCommand parsed;
        try {
            parsed = parser.parse(safeArgs);
        } catch (RuntimeException ex) {
            parsed = ChatAiCommandParser.ParsedCommand.of(ChatAiCommandParser.Kind.UNKNOWN);
        }
        if (parsed == null) {
            parsed = ChatAiCommandParser.ParsedCommand.of(ChatAiCommandParser.Kind.UNKNOWN);
        }

        switch (parsed.kind()) {
            case STATUS -> handleStatus(sender);
            case RELOAD -> handleReload(sender);
            case CONSENT_REVOKE -> handleConsentRevoke(sender);
            default -> handlePlayerCommand(sender, safeArgs, parsed);
        }
        return true;
    }

    private void handlePlayerCommand(
            CommandSender sender, String[] args, ChatAiCommandParser.ParsedCommand parsed) {
        if (!(sender instanceof Player player)) {
            send(sender, "[AI] このコマンドはプレイヤーのみ使用できます。");
            return;
        }
        if (!hasPermission(sender, PERM_USE)) {
            send(sender, "[AI] このコマンドを使用する権限がありません。");
            return;
        }
        if (service == null) {
            sendDisabled(sender);
            return;
        }
        switch (parsed.kind()) {
            case HELP -> sendHelp(player);
            case DOCS -> handleDocs(player, rawDocsArgument(args));
            case PERSONA_SHOW -> handlePersonaShow(player);
            case PERSONA_RESET -> handlePersonaReset(player);
            case PERSONA_SET -> handlePersonaSet(player, joinFrom(args, 1));
            case CLEAR -> handleClear(player);
            case CONSENT_SHOW -> handleConsentShow(player);
            case CONSENT_GRANT -> handleConsentGrant(player, rawConsentNonce(args));
            case CONSENT_DENY -> handleConsentDeny(player, rawConsentNonce(args));
            case HISTORY -> handleHistory(player, rawHistoryCount(args, parsed.historyCount()));
            case QUESTION -> handleQuestion(player, joinFrom(args, 0));
            case STATUS, RELOAD, CONSENT_REVOKE -> {
                // Handled above; reaching here means a permission/sender mismatch already sent.
            }
            case UNKNOWN -> sendHelp(player);
        }
    }

    private void handleQuestion(Player player, String questionText) {
        String question = questionText == null ? "" : questionText.trim();
        try {
            service.submitQuestion(player, question);
        } catch (RuntimeException ex) {
            send(player, "[AI] 応答を取得できませんでした。必要なら時間をおいて新しい質問をしてください。");
        }
    }

    private void handleDocs(Player player, String argument) {
        String query = argument == null ? "" : argument.trim();
        List<KnowledgeDoc> docs = safeDocs();
        if (docs.isEmpty()) {
            send(player, "[AI] ガイドはまだ用意されていません。");
            return;
        }
        if (query.isEmpty()) {
            send(player, "[AI] ガイド一覧");
            for (KnowledgeDoc doc : docs) {
                if (doc != null) {
                    send(player, doc.number() + ": " + safeTitle(doc));
                }
            }
            send(player, "[AI] 本文は /ai docs <番号>、検索は /ai docs <検索語> です。");
            return;
        }
        Integer number = parseIntOrNull(query);
        if (number != null && query.chars().allMatch(Character::isDigit)) {
            KnowledgeDoc doc = findByNumber(docs, number.intValue());
            if (doc == null) {
                send(player, "[AI] その番号のガイドはありません。一覧は /ai docs です。");
                return;
            }
            sendDocBody(player, doc);
            return;
        }
        List<KnowledgeDoc> hits;
        try {
            hits = service.searchKnowledge(query, 5);
        } catch (RuntimeException ex) {
            hits = List.of();
        }
        if (hits == null || hits.isEmpty()) {
            send(player, "[AI] 「" + query + "」に合うガイドは見つかりませんでした。");
            return;
        }
        send(player, "[AI] 検索結果: " + query);
        for (KnowledgeDoc hit : hits) {
            if (hit != null) {
                send(player, hit.number() + ": " + safeTitle(hit));
            }
        }
    }

    private void sendDocBody(Player player, KnowledgeDoc doc) {
        String tag = "[ガイド " + doc.number() + ": " + safeTitle(doc) + "] ";
        List<String> chunks;
        try {
            chunks = doc.splitForChat(1500);
        } catch (RuntimeException ex) {
            chunks = null;
        }
        if (chunks == null || chunks.isEmpty()) {
            chunks = manualChunks(doc.body() == null ? "" : doc.body(), 1500);
        }
        for (String chunk : chunks) {
            if (chunk != null && !chunk.isEmpty()) {
                send(player, tag + chunk);
            }
        }
    }

    private void handlePersonaShow(Player player) {
        UUID playerId = player.getUniqueId();
        runAsyncReply(
                player,
                () -> service.personaOf(playerId),
                persona -> {
                    String text =
                            persona != null && persona.isPresent() && !persona.get().isBlank()
                                    ? persona.get()
                                    : defaultPersonaText();
                    send(player, "[AI] 現在の人格: " + text);
                    send(player, "[AI] 変更は /ai persona <自由文>、既定へ戻すのは /ai persona reset です。");
                },
                () -> send(player, "[AI] 現在の人格: " + defaultPersonaText()));
    }

    private void handlePersonaSet(Player player, String text) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) {
            handlePersonaShow(player);
            return;
        }
        int maxChars = personaMaxChars();
        int chars = value.codePointCount(0, value.length());
        if (chars > Math.max(1, maxChars)) {
            send(
                    player,
                    "[AI] 人格は "
                            + maxChars
                            + " 文字以内で入力してください（現在 "
                            + chars
                            + " 文字）。");
            return;
        }
        UUID playerId = player.getUniqueId();
        runAsyncReply(
                player,
                () -> service.savePersona(playerId, value),
                ignored -> send(player, "[AI] 人格を設定しました。"),
                () -> send(player, "[AI] 人格を保存できませんでした。"));
    }

    private void handlePersonaReset(Player player) {
        UUID playerId = player.getUniqueId();
        runAsyncReply(
                player,
                () -> service.resetPersona(playerId),
                ignored -> send(player, "[AI] 人格を既定（" + defaultPersonaName() + "）へ戻しました。"),
                () -> send(player, "[AI] 人格を既定へ戻せませんでした。"));
    }

    private void handleClear(Player player) {
        UUID playerId = player.getUniqueId();
        // Close old searches/sends/commits/displays at acceptance, before any DB work.
        try {
            service.invalidatePlayer(playerId);
        } catch (RuntimeException ignored) {
            // Clear itself must still be attempted durably below.
        }
        runAsyncReply(
                player,
                () -> service.clearHistory(playerId),
                cleared ->
                        send(
                                player,
                                Boolean.TRUE.equals(cleared)
                                        ? "[AI] 会話履歴を削除しました。"
                                        : "[AI] 履歴の削除に失敗しました。もう一度お試しください。"),
                () -> send(player, "[AI] 履歴の削除に失敗しました。もう一度お試しください。"));
    }

    private void handleHistory(Player player, int requestedTurns) {
        int turns = Math.max(1, Math.min(20, requestedTurns <= 0 ? 5 : requestedTurns));
        UUID playerId = player.getUniqueId();
        AtomicLong generationBefore = new AtomicLong(-1L);
        runAsyncReply(
                player,
                () ->
                        service
                                .reloadHistoryGeneration(playerId)
                                .thenCompose(
                                        generation -> {
                                            long captured =
                                                    generation == null ? -1L : generation.longValue();
                                            generationBefore.set(captured);
                                            return service.historyForDisplay(playerId, turns, captured);
                                        }),
                rows -> {
                    long capturedGeneration = generationBefore.get();
                    if (capturedGeneration >= 0
                            && service.currentHistoryGeneration(playerId) != capturedGeneration) {
                        send(
                                player,
                                "[AI] 履歴が更新されました。もう一度 /ai history を入力してください。");
                        return;
                    }
                    displayHistory(player, rows, turns);
                },
                () -> send(player, "[AI] 履歴を表示できませんでした。"));
    }

    private void displayHistory(Player player, List<StoredMessage> rows, int maxTurns) {
        if (rows == null || rows.isEmpty()) {
            send(player, "[AI] 保存された会話履歴はありません。");
            return;
        }
        List<StoredMessage> safeRows = new ArrayList<>();
        for (StoredMessage row : rows) {
            if (row != null) {
                safeRows.add(row);
            }
        }
        if (safeRows.isEmpty()) {
            send(player, "[AI] 保存された会話履歴はありません。");
            return;
        }
        send(player, "[AI] 保存された会話履歴（直近 " + maxTurns + " ターン）");
        int sentChars = 0;
        int turnsSent = 0;
        int index = 0;
        while (index < safeRows.size() && turnsSent < maxTurns) {
            StoredMessage user = safeRows.get(index);
            if (user.role() != StoredMessage.Role.USER) {
                index++;
                continue;
            }
            StoredMessage assistant =
                    index + 1 < safeRows.size()
                                    && safeRows.get(index + 1).role() == StoredMessage.Role.ASSISTANT
                                    && ObjectsEquals(user.requestId(), safeRows.get(index + 1).requestId())
                            ? safeRows.get(index + 1)
                            : null;
            String userLine = "あなた: " + truncateForHistory(user.content());
            if (sentChars + userLine.length() > 6000) {
                break;
            }
            send(player, userLine);
            sentChars += userLine.length();
            turnsSent++;
            index += assistant == null ? 1 : 2;
            if (assistant != null) {
                String assistantLine = "フグAI: " + truncateForHistory(assistant.content());
                if (sentChars + assistantLine.length() > 6000) {
                    break;
                }
                send(player, assistantLine);
                sentChars += assistantLine.length();
            }
        }
    }

    private void handleConsentShow(Player player) {
        UUID playerId = player.getUniqueId();
        runAsyncReply(
                player,
                () -> service.consentStatusFor(playerId),
                statusOpt -> displayConsentStatus(player, statusOpt),
                () ->
                        send(
                                player,
                                "[AI] 同意状態を確認できませんでした。質問すると同意案内が表示されます。"));
    }

    private void displayConsentStatus(Player player, Optional<ConsentService.Status> statusOpt) {
        if (statusOpt == null || statusOpt.isEmpty()) {
            send(player, "[AI] 有効な同意はありません。質問すると同意案内が表示されます。");
            return;
        }
        ConsentService.Status status = statusOpt.get();
        if (status.revoked()) {
            send(player, "[AI] AIへの送信同意は撤回されています。質問すると同意案内が表示されます。");
            return;
        }
        ConsentPolicy.Policy policy = status.policy();
        if (policy == null) {
            send(player, "[AI] 有効な同意はありません。質問すると同意案内が表示されます。");
            return;
        }
        Instant now = service == null ? Instant.now() : service.currentInstant();
        boolean expired = status.expiresAt() == null || !status.expiresAt().isAfter(now);
        ConsentPolicy.Policy fresh =
                new ConsentPolicy(service.config()).policyFor(policy.scope(), policy.approvedCategories());
        boolean policyChanged = !java.util.Objects.equals(fresh.policyHash(), policy.policyHash());
        if (expired) {
            send(player, "[AI] 同意の有効期限が切れています。質問すると同意案内が表示されます。");
            return;
        }
        if (policyChanged) {
            send(
                    player,
                    "[AI] 送信設定が変更されているため再同意が必要です。質問すると同意案内が表示されます。");
            return;
        }
        send(player, "[AI] AIへの送信に同意済みです。");
        send(player, "[AI] 送信先: " + policy.destination() + "（" + policy.scope().configValue() + "）");
        send(player, "[AI] モデル: " + policy.model());
        if (!policy.approvedCategories().isEmpty()) {
            send(player, "[AI] 承認したカテゴリ: " + ConsentService.joinCategories(policy.approvedCategories()));
        }
        if (status.grantedAt() != null) {
            send(player, "[AI] 同意日: " + DAY_FORMAT.format(status.grantedAt()));
        }
        if (status.expiresAt() != null) {
            send(player, "[AI] 有効期限: " + DAY_FORMAT.format(status.expiresAt()));
        }
        send(player, "[AI] 撤回: /ai consent revoke");
    }

    private void handleConsentGrant(Player player, String nonce) {
        if (nonce == null || nonce.isBlank()) {
            send(player, expiredConsentText());
            return;
        }
        runOffMainReply(
                player,
                () -> service.grantConsentByNonce(player, nonce),
                granted ->
                        send(
                                player,
                                Boolean.TRUE.equals(granted)
                                        ? "[AI] 同意を保存しました。質問は自動で再送されません。もう一度 /ai <質問> と入力してください。"
                                        : expiredConsentText()),
                () -> send(player, expiredConsentText()));
    }

    private void handleConsentDeny(Player player, String nonce) {
        if (nonce == null || nonce.isBlank()) {
            send(player, expiredConsentText());
            return;
        }
        runOffMainReply(
                player,
                () -> service.denyConsentByNonce(player, nonce),
                denied ->
                        send(
                                player,
                                Boolean.TRUE.equals(denied)
                                        ? "[AI] 同意しなかったため、質問は送信されませんでした。ガイドは /ai docs で読めます。"
                                        : expiredConsentText()),
                () -> send(player, expiredConsentText()));
    }

    private void handleConsentRevoke(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            send(sender, "[AI] このコマンドはプレイヤーのみ使用できます。");
            return;
        }
        UUID playerId = player.getUniqueId();
        // Stop acceptance/display/commit eligibility immediately, on the main thread, before
        // the durable revocation runs off-main. No use permission or enabled route is required.
        if (service != null) {
            try {
                service.invalidatePlayer(playerId);
            } catch (RuntimeException ignored) {
                // Revocation below still closes consent itself.
            }
            if (service.consentService() != null) {
                try {
                    // Synchronous local closure on the main thread (patrol A-4): challenges
                    // invalidated, cached consent dropped and the write-ahead tombstone
                    // persisted before the async durable revoke below starts.
                    service.consentService().closeLocally(playerId, service.currentInstant());
                } catch (RuntimeException ignored) {
                    // revokeAll also closes locally before its durable attempt.
                }
            }
            runOffMainReply(
                    player,
                    () -> service.revokeConsent(player),
                    revoked ->
                            send(
                                    player,
                                    Boolean.TRUE.equals(revoked)
                                            ? "[AI] 同意を撤回しました。今後の質問・送信・表示は停止されます。"
                                            : "[AI] 撤回の保存に失敗しました。同意は停止状態を維持します。時間をおいてもう一度撤回してください。"),
                    () ->
                            send(
                                    player,
                                    "[AI] 撤回の保存に失敗しました。同意は停止状態を維持します。時間をおいてもう一度撤回してください。"));
        } else {
            send(player, "[AI] 撤回の保存に失敗しました。同意は停止状態を維持します。");
        }
    }

    private void handleConsentCategories(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            send(sender, "[AI] このコマンドはプレイヤーのみ使用できます。");
            return;
        }
        if (!hasPermission(sender, PERM_USE)) {
            send(sender, "[AI] このコマンドを使用する権限がありません。");
            return;
        }
        if (service == null) {
            sendDisabled(sender);
            return;
        }
        String joined = joinFrom(args, 2).trim();
        Set<ConsentPolicy.Category> selected = EnumSet.noneOf(ConsentPolicy.Category.class);
        if (!joined.isEmpty()) {
            for (String token : joined.split("[,\\s]+")) {
                if (token.isBlank()) {
                    continue;
                }
                try {
                    selected.add(ConsentPolicy.Category.valueOf(token.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException invalid) {
                    send(player, "[AI] カテゴリ名が正しくありません: " + token);
                    send(player, "[AI] 使えるカテゴリ: BALANCE,LIFE_JOBS,LIFE_QUESTS,COMBAT,JOBS,RPG,ADVANCEMENTS,FISHING,COOKING,RAID,HUNT,INVENTORY");
                    return;
                }
            }
        }
        ChatAiConfig cfg = service.config();
        if (service.currentScope() != ConsentPolicy.Scope.EXTERNAL
                || cfg == null
                || cfg.sarashina() == null
                || !cfg.sarashina().personalData()) {
            send(player, "[AI] 外部への個人データ送信は現在有効ではありません。");
            return;
        }
        if (!selected.isEmpty() && !cfg.sarashina().externalEnabled()) {
            send(player, "[AI] 外部への個人データ送信は現在有効ではありません。");
            return;
        }
        Optional<ConsentService.Challenge> challenge = service.prepareConsentChallenge(player, selected);
        if (challenge.isEmpty()) {
            send(player, "[AI] 同意の最終確認を表示できませんでした。");
            return;
        }
        service.displayConsentGuidance(player, challenge.get());
    }

    private void handleStatus(CommandSender sender) {
        // Read-only by contract: this handler only reads snapshots and must never stop the
        // service, cancel requests, touch progress tracking or acquire/release bar leases.
        if (!hasAdminPermission(sender)) {
            send(sender, "[AI] このコマンドを使用する権限がありません。");
            return;
        }
        if (service == null) {
            send(sender, "[AI] AI アシスタントは利用できません。");
            return;
        }
        ChatAiConfig cfg = service.config();
        String scope = service.currentScope() == null ? "" : service.currentScope().configValue();
        String destination = "";
        String model = "";
        if (cfg != null) {
            if (service.currentScope() == ConsentPolicy.Scope.EXTERNAL) {
                if (cfg.sarashina() != null) {
                    destination = nullToEmpty(cfg.sarashina().baseUrl());
                    model = nullToEmpty(cfg.sarashina().model());
                }
            } else if (cfg.local() != null) {
                destination = nullToEmpty(cfg.local().baseUrl());
                model = nullToEmpty(cfg.local().model());
            }
        }
        int knowledgeSize = service.knowledgeSize();
        String knowledgeVersion = service.knowledgeVersion();
        int active = 0;
        try {
            if (service.rateLimiter() != null) {
                active = service.rateLimiter().activeCount();
            }
        } catch (RuntimeException ignored) {
            active = 0;
        }
        send(sender, "[AI] 稼働状態: " + (service.isEnabled() ? "有効" : "停止中"));
        send(sender, "[AI] 実行中: " + service.isRunning() + " / 準備完了: " + service.isStartupReady());
        send(sender, "[AI] 送信先: " + destination + "（" + scope + "）");
        send(sender, "[AI] モデル: " + model);
        send(
                sender,
                "[AI] 処理中: "
                        + service.inFlightCount()
                        + " 件 / 同時枠: "
                        + active
                        + " 件 / 構成世代: "
                        + service.currentConfigGeneration());
        send(
                sender,
                "[AI] 知識ガイド: "
                        + knowledgeSize
                        + " 件"
                        + (knowledgeVersion.isEmpty() ? "" : "（版 " + knowledgeVersion + "）"));
    }

    private void handleReload(CommandSender sender) {
        if (!hasAdminPermission(sender)) {
            send(sender, "[AI] このコマンドを使用する権限がありません。");
            return;
        }
        if (service == null) {
            send(sender, "[AI] AI アシスタントは利用できません。");
            return;
        }
        try {
            Runnable action = reloadAction;
            if (action != null) {
                action.run();
            } else {
                service.reload(service.config());
            }
            send(sender, "[AI] 設定を再読込しました。");
        } catch (RuntimeException ex) {
            send(sender, "[AI] 設定の再読込に失敗しました。");
        }
    }

    private void sendHelp(Player player) {
        int maxChars = service == null ? 200 : service.config().limits().maxQuestionChars();
        send(player, "[AI] 使い方");
        send(player, "/ai <質問> … AIに質問（最大 " + maxChars + " 文字）");
        send(player, "/ai docs [番号|検索語] … プレイヤー向けガイドの閲覧・検索");
        send(player, "/ai persona … 人格表示 / /ai persona reset … 既定へ戻す");
        send(player, "/ai persona <自由文> … 人格を設定（最大 " + personaMaxChars() + " 文字）");
        send(player, "/ai clear … 自分の会話履歴を削除");
        send(player, "/ai consent … 同意状態 / /ai consent revoke … 同意を撤回");
        send(player, "/ai history [件数] … 保存済み履歴を表示");
        send(player, "質問の送信先・項目・保持条件は同意案内に表示されます。");
        send(player, "秘密や個人情報は質問文・人格に書かないでください。");
    }

    private void sendDisabled(CommandSender sender) {
        send(sender, "[AI] AI アシスタントは現在停止中です。ガイドは /ai docs で読めます。");
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender, Command command, String alias, String[] args) {
        if (sender == null) {
            return List.of();
        }
        int docsCount = 0;
        try {
            if (service != null) {
                docsCount = service.knowledgeSize();
            }
        } catch (RuntimeException ignored) {
            docsCount = 0;
        }
        boolean admin = isConsole(sender) || hasPermission(sender, PERM_ADMIN);
        try {
            List<String> completion = parser.complete(args == null ? new String[0] : args, docsCount, admin);
            return completion == null ? List.of() : completion;
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    public ChatAiService service() {
        return service;
    }

    public ChatAiCommandParser parser() {
        return parser;
    }

    // ---- Async reply plumbing ----

    private <T> void runAsyncReply(
            Player player,
            java.util.function.Supplier<CompletableFuture<T>> supplier,
            java.util.function.Consumer<T> onSuccess,
            Runnable onFailure) {
        if (service == null) {
            onFailure.run();
            return;
        }
        CompletableFuture<T> future;
        try {
            future = supplier.get();
        } catch (RuntimeException ex) {
            onFailure.run();
            return;
        }
        if (future == null) {
            onFailure.run();
            return;
        }
        future.whenComplete(
                (value, error) -> {
                    Runnable reply =
                            () -> {
                                if (error != null) {
                                    onFailure.run();
                                } else {
                                    try {
                                        onSuccess.accept(value);
                                    } catch (RuntimeException replyError) {
                                        onFailure.run();
                                    }
                                }
                            };
                    try {
                        service.dispatchMain(reply);
                    } catch (RuntimeException dispatchError) {
                        reply.run();
                    }
                });
    }

    /**
     * Runs blocking (durable) work on the service worker and replies on the main thread.
     * Used for consent grant/deny/revoke, whose service methods deliberately wait for the
     * database and therefore must never run on the command (main) thread.
     */
    private <T> void runOffMainReply(
            Player player,
            java.util.function.Supplier<T> work,
            java.util.function.Consumer<T> onSuccess,
            Runnable onFailure) {
        if (service == null) {
            onFailure.run();
            return;
        }
        service.runAsync(
                () -> {
                    T value;
                    try {
                        value = work.get();
                    } catch (RuntimeException ex) {
                        service.dispatchMain(onFailure);
                        return;
                    }
                    T result = value;
                    service.dispatchMain(
                            () -> {
                                try {
                                    onSuccess.accept(result);
                                } catch (RuntimeException replyError) {
                                    onFailure.run();
                                }
                            });
                });
    }

    // ---- Raw-arg helpers / misc ----

    private static boolean isConsentRevoke(String[] args) {
        return args.length >= 2 && "consent".equalsIgnoreCase(args[0]) && "revoke".equalsIgnoreCase(args[1]);
    }

    private static boolean isConsentCategories(String[] args) {
        return args.length >= 2
                && "consent".equalsIgnoreCase(args[0])
                && "categories".equalsIgnoreCase(args[1]);
    }

    private static String joinFrom(String[] args, int start) {
        if (args == null || start >= args.length) {
            return "";
        }
        StringBuilder joined = new StringBuilder();
        for (int index = start; index < args.length; index++) {
            if (index > start) {
                joined.append(' ');
            }
            joined.append(args[index] == null ? "" : args[index]);
        }
        return joined.toString();
    }

    private static String rawDocsArgument(String[] args) {
        return joinFrom(args, 1);
    }

    private static String rawConsentNonce(String[] args) {
        return args != null && args.length >= 3 && args[2] != null ? args[2] : "";
    }

    private static int rawHistoryCount(String[] args, int parserCount) {
        if (args != null && args.length >= 2 && args[1] != null) {
            Integer parsed = parseIntOrNull(args[1].trim());
            if (parsed != null) {
                return parsed.intValue();
            }
        }
        return parserCount;
    }

    private static Integer parseIntOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private List<KnowledgeDoc> safeDocs() {
        try {
            if (service == null) {
                return List.of();
            }
            List<KnowledgeDoc> docs = service.knowledgeDocs();
            return docs == null ? List.of() : docs;
        } catch (RuntimeException ex) {
            return List.of();
        }
    }

    private static KnowledgeDoc findByNumber(List<KnowledgeDoc> docs, int number) {
        for (KnowledgeDoc doc : docs) {
            if (doc != null && doc.number() == number) {
                return doc;
            }
        }
        return null;
    }

    private static String safeTitle(KnowledgeDoc doc) {
        return doc.title() == null || doc.title().isBlank() ? doc.fileName() : doc.title();
    }

    private static List<String> manualChunks(String body, int maxChars) {
        List<String> chunks = new ArrayList<>();
        int limit = Math.max(1, maxChars);
        int start = 0;
        while (start < body.length()) {
            int end = Math.min(body.length(), start + limit);
            if (end < body.length() && Character.isHighSurrogate(body.charAt(end - 1))) {
                end--;
            }
            if (end <= start) {
                end = Math.min(body.length(), start + 1);
            }
            chunks.add(body.substring(start, end));
            start = end;
        }
        if (chunks.isEmpty()) {
            chunks.add("");
        }
        return chunks;
    }

    private static String truncateForHistory(String content) {
        if (content == null) {
            return "";
        }
        String singleLine = content.replace('\n', ' ').trim();
        if (singleLine.length() <= 500) {
            return singleLine;
        }
        int cut = 500;
        if (Character.isHighSurrogate(singleLine.charAt(cut - 1))) {
            cut--;
        }
        return singleLine.substring(0, cut) + "…";
    }

    private static boolean ObjectsEquals(String left, String right) {
        return java.util.Objects.equals(left, right);
    }

    private String defaultPersonaText() {
        ChatAiConfig cfg = service == null ? null : service.config();
        return cfg != null && cfg.persona() != null && cfg.persona().defaultText() != null
                ? cfg.persona().defaultText()
                : ChatAiConfig.DEFAULT_PERSONA_TEXT;
    }

    private String defaultPersonaName() {
        ChatAiConfig cfg = service == null ? null : service.config();
        return cfg != null && cfg.persona() != null && cfg.persona().defaultName() != null
                ? cfg.persona().defaultName()
                : ChatAiConfig.DEFAULT_PERSONA_NAME;
    }

    private int personaMaxChars() {
        ChatAiConfig cfg = service == null ? null : service.config();
        return cfg != null && cfg.persona() != null ? cfg.persona().maxChars() : 200;
    }

    private static String expiredConsentText() {
        return "[AI] 同意の有効期限が切れました。もう一度 /ai <質問> からやり直してください。";
    }

    private static boolean isConsole(CommandSender sender) {
        return !(sender instanceof Player);
    }

    private static boolean hasPermission(CommandSender sender, String permission) {
        try {
            return sender.hasPermission(permission);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static boolean hasAdminPermission(CommandSender sender) {
        if (isConsole(sender)) {
            return true;
        }
        return hasPermission(sender, PERM_ADMIN);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static void send(CommandSender sender, String text) {
        try {
            sender.sendMessage(text);
        } catch (RuntimeException ignored) {
            // A vanished sender must never break command dispatch.
        }
    }
}
