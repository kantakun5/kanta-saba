package dev.fugu.companion.client.tab;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Screen state: one hovered/pinned target, one detail at a time, one outstanding request.
 *
 * <p>No Minecraft types and no I/O: every method takes the current client time. The screen only
 * turns {@link #tick(long)}'s optional request into a slash command on the client thread; render
 * never calls into this class except for pure reads/layout.
 *
 * <p>Target change, close, logout and screen loss all drop the pending request and the detail, so a
 * late answer for a previous target cannot be shown.
 */
public final class TabOverlayState {
    public static final long HOVER_MS = 300L;
    /** A trade request that has been sent but not answered yet; a second click must not send again. */
    public static final long TRADE_IN_FLIGHT_MS = 5_000L;
    /** A pay request that has been sent but not answered yet; prevents duplicate sends. */
    public static final long PAY_IN_FLIGHT_MS = 5_000L;
    /** Enough for a 36-character UUID plus a little padding; names/UUIDs are never truncated. */
    public static final int MAX_SEARCH_CHARS = 64;
    /** Keep the last public cash value across a detail refresh; the server cash cache is 5 s. */
    public static final long STALE_CASH_MS = 12_000L;

    /**
     * B-215R Phase 1: {@code /pay} does not exist on the server yet, so paying from TAB is fixed
     * unavailable. The setter below is retained for the Phase 2 {@code /pay} re-enable, but it can
     * never turn this on while this constant is {@code false}. Flip it only together with shipping
     * the server-side {@code /pay} feature.
     */
    public static final boolean PHASE1_PAY_ENABLED = false;

    /**
     * Set from the server's command tree (no new channel) in Phase 2. In Phase 1 (B-215R) this is
     * fixed {@code false}: the entry stays disabled and no pay command/request is ever produced.
     */
    private boolean payCommandAvailable = false;

    public enum Kind {
        DETAIL,
        TRADE,
        PAY
    }

    public record Request(Kind kind, UUID target, String expectedName, String nonce) {}

    public record PayRequest(UUID target, String amount, String nonce) {}

    public record TradeAttempt(Request request, String message) {
        public boolean sent() {
            return request != null;
        }
    }

    public record PayAttempt(PayRequest request, String message) {
        public boolean sent() {
            return request != null;
        }
    }

    private final TabResponseInbox inbox;
    private boolean open;
    private UUID viewerId;
    private UUID pinnedId;
    private String pinnedName;
    private UUID hoverId;
    private String hoverPlainName;
    private long hoverSince;
    private UUID lookupId;
    private String lookupQuery;
    private TabDetail detail;
    private long detailReceivedAt;
    private long lastRequestAt;
    private final java.util.Map<UUID, CashMemo> cashMemo =
            new java.util.LinkedHashMap<>(16, 0.75f, true);
    private static final int MAX_CASH_TARGETS = 32;
    private String notice = "";
    private long noticeAt;
    private boolean stickyNotice;
    /** One outstanding trade click: while set, the button is disabled and no second command is sent. */
    private UUID tradeInFlightTarget;
    private long tradeInFlightAt;
    /** One outstanding pay submit: while set, prevents double submission before S2C reply. */
    private UUID payInFlightTarget;
    private long payInFlightAt;

    private record CashMemo(long minor, long at) {}

    public TabOverlayState(TabResponseInbox inbox) {
        this.inbox = inbox;
    }

    public void open(UUID viewer, long now) {
        this.viewerId = viewer;
        this.open = true;
        this.pinnedId = null;
        this.pinnedName = null;
        this.hoverId = null;
        this.hoverPlainName = null;
        this.hoverSince = 0L;
        this.lookupId = null;
        this.lookupQuery = null;
        this.detail = null;
        this.detailReceivedAt = 0L;
        this.lastRequestAt = 0L;
        cashMemo.clear();
        this.notice = "";
        this.noticeAt = 0L;
        this.stickyNotice = false;
        this.tradeInFlightTarget = null;
        this.tradeInFlightAt = 0L;
        this.payInFlightTarget = null;
        this.payInFlightAt = 0L;
        inbox.sessionStart();
    }

    public void close(long now) {
        open = false;
        pinnedId = null;
        pinnedName = null;
        hoverId = null;
        hoverPlainName = null;
        hoverSince = 0L;
        lookupId = null;
        lookupQuery = null;
        detail = null;
        detailReceivedAt = 0L;
        lastRequestAt = 0L;
        cashMemo.clear();
        notice = "";
        noticeAt = 0L;
        stickyNotice = false;
        tradeInFlightTarget = null;
        tradeInFlightAt = 0L;
        payInFlightTarget = null;
        payInFlightAt = 0L;
        inbox.closeScreen(now);
    }

    public void logout(long now) {
        close(now);
        viewerId = null;
        inbox.logout(now);
    }

    public boolean isOpen() {
        return open;
    }

    public UUID viewerId() {
        return viewerId;
    }

    public UUID pinnedId() {
        return pinnedId;
    }

    public UUID hoverId() {
        return hoverId;
    }

    public UUID lookupId() {
        return lookupId;
    }

    public String lookupQuery() {
        return lookupQuery;
    }

    /** A name/UUID lookup is pending or its result is being shown; hover must not replace it. */
    public boolean isLookupActive() {
        return lookupQuery != null || lookupId != null;
    }

    public TabDetail detail() {
        return detail;
    }

    public long detailAge(long now) {
        return detailReceivedAt == 0L ? -1L : now - detailReceivedAt;
    }

    /** Prunes expired requests and reports whether one is still outstanding (tick path only). */
    public boolean isPending(long now) {
        return inbox.hasPending(now);
    }

    /** Client-clock age of the last detail request for the current target, or -1. */
    public long requestAge(long now) {
        return lastRequestAt == 0L ? -1L : now - lastRequestAt;
    }

    /** Rows are the vanilla list; the lookup target is not added to that list. */
    public UUID selectionId() {
        if (pinnedId != null) {
            return pinnedId;
        }
        if (hoverId != null) {
            return hoverId;
        }
        return lookupId;
    }

    public void hoverRow(UUID id, String plainName, long now) {
        if (!open || id == null || pinnedId != null || isLookupActive()) {
            return;
        }
        if (!id.equals(hoverId)) {
            hoverId = id;
            hoverPlainName = plainName;
            hoverSince = now;
            lastRequestAt = 0L;
            stickyNotice = false;
            notice = "";
            if (detail != null && !detail.playerId().equals(id)) {
                detail = null;
                detailReceivedAt = 0L;
            }
            inbox.focus(id, now);
        }
    }

    public void clearHover(long now) {
        if (!open || pinnedId != null || isLookupActive()) {
            return;
        }
        if (hoverId != null) {
            hoverId = null;
            hoverPlainName = null;
            hoverSince = 0L;
            detail = null;
            detailReceivedAt = 0L;
            inbox.focus(null, now);
        }
    }

    /** Click on a row: pin it, or unpin when it is already pinned. */
    public void togglePin(UUID id, String plainName, long now) {        if (!open || id == null) {
            return;
        }
        if (id.equals(pinnedId)) {
            unpin(now);
            return;
        }
        lookupId = null;
        lookupQuery = null;
        pinnedId = id;
        pinnedName = plainName;
        hoverId = id;
        hoverPlainName = plainName;
        hoverSince = now;
        lastRequestAt = 0L;
        stickyNotice = false;
        notice = "";
        if (detail == null || !detail.playerId().equals(id)) {
            TabDetail cached = inbox.cached(id, now).orElse(null);
            detail = cached;
            detailReceivedAt = cached == null ? 0L : now;
        }
        inbox.focus(id, now);
    }

    /** Pin the currently hovered row (used by the small-screen detail view). */
    public void pinHover(long now) {
        if (!open || pinnedId != null || hoverId == null) {
            return;
        }
        togglePin(hoverId, hoverPlainName, now);
    }

    public void unpin(long now) {        if (pinnedId == null) {
            return;
        }
        pinnedId = null;
        pinnedName = null;
        if (detail != null && hoverId != null && !detail.playerId().equals(hoverId)) {
            detail = null;
            detailReceivedAt = 0L;
        }
        inbox.focus(hoverId, now);
    }

    /** Offline lookup by name/UUID through the server directory; never merged into the TAB list. */
    public Optional<Request> search(String query, long now) {
        if (!open || query == null || query.isBlank()) {
            return Optional.empty();
        }
        String cleaned = query.strip();
        if (cleaned.length() > MAX_SEARCH_CHARS) {
            note("検索語が長すぎます（最大 " + MAX_SEARCH_CHARS + " 文字）", now);
            return Optional.empty();
        }
        pinnedId = null;
        pinnedName = null;
        hoverId = null;
        hoverPlainName = null;
        hoverSince = 0L;
        lookupId = null;
        lookupQuery = cleaned;
        detail = null;
        detailReceivedAt = 0L;
        lastRequestAt = 0L;
        stickyNotice = false;
        inbox.focus(null, now);
        inbox.cancelPending(now);
        String nonce = inbox.requestDetailByName(lookupQuery, now).orElse(null);
        if (nonce == null) {
            note("少し待ってからもう一度お試しください", now);
            return Optional.empty();
        }
        lastRequestAt = now;
        return Optional.of(new Request(Kind.DETAIL, null, lookupQuery, nonce));
    }

    /** Explicitly leave the offline lookup (e.g. a fresh search or a row click). */
    public void clearLookup(long now) {
        if (lookupId == null && lookupQuery == null) {
            return;
        }
        lookupId = null;
        lookupQuery = null;
        detail = null;
        detailReceivedAt = 0L;
        lastRequestAt = 0L;
        stickyNotice = false;
        inbox.focus(null, now);
    }

    /**
     * One request at a time. Pinned targets skip the 300 ms dwell; hovered targets wait for it. A
     * fresh cached detail suppresses the request until the 3 s cache expires.
     */
    public Optional<Request> tick(long now) {
        if (!open || viewerId == null) {
            return Optional.empty();
        }
        if (lookupQuery != null) {
            if (inbox.hasPending(now)) {
                return Optional.empty();
            }
            String lookupNonce = inbox.requestDetailByName(lookupQuery, now).orElse(null);
            if (lookupNonce == null) {
                return Optional.empty();
            }
            lastRequestAt = now;
            return Optional.of(new Request(Kind.DETAIL, null, lookupQuery, lookupNonce));
        }
        UUID target = selectionId();
        if (target == null) {
            return Optional.empty();
        }
        boolean lookup = lookupId != null;
        if (pinnedId == null && !lookup && now - hoverSince < HOVER_MS) {
            return Optional.empty();
        }
        if (detail != null && detail.playerId().equals(target)) {
            long age = detailAge(now);
            if (age >= 0L && age <= TabResponseInbox.CACHE_MS) {
                return Optional.empty();
            }
        }
        if (inbox.hasPending(now)) {
            return Optional.empty();
        }
        String expectedName =
                lookup
                        ? detail != null && detail.playerId().equals(lookupId) ? detail.name() : null
                        : pinnedId != null ? pinnedName : hoverPlainName;
        if (lookup && expectedName == null) {
            // No answer yet for the name lookup; the pending request is tracked by the inbox.
            return Optional.empty();
        }
        String nonce = inbox.requestDetail(target, expectedName, now).orElse(null);
        if (nonce == null) {
            return Optional.empty();
        }
        lastRequestAt = now;
        return Optional.of(new Request(Kind.DETAIL, target, expectedName, nonce));
    }

    /**
     * Trade must re-confirm the same target and a fresh summary before calling the server, which then
     * re-checks UUID/online/plugin/permission and dispatches the existing {@code /trade}.
     */
    public TradeAttempt tradeAttempt(long now) {
        if (!open) {
            return new TradeAttempt(null, "画面が開いていません");
        }
        // selectionId() is pinned > hover > lookup: a lookup-resolved online target (no pinned /
        // hover row) is shown in the same detail pane and must be tradeable like any selection.
        UUID target = selectionId();
        if (target == null || detail == null || !detail.playerId().equals(target)) {
            return new TradeAttempt(null, "対象を再確認しています。少し待ってからもう一度押してください");
        }
        if (tradeInFlight(now) && target.equals(tradeInFlightTarget)) {
            // One click = one command. The answer arrives within this window; a double click must
            // not issue a second nonce (R3 sent `/fugu tab trade` twice).
            return new TradeAttempt(null, "取引を開始しています（応答を待っています）");
        }
        TabTradeAction.Decision decision =
                TabTradeAction.validate(
                        detail, viewerId, true, true, detailAge(now), TabTradeAction.MAX_DETAIL_AGE_MS);
        if (!decision.allowed()) {
            return new TradeAttempt(null, tradeReason(decision.reason()));
        }
        String nonce = inbox.requestTrade(detail.playerId(), detail.name(), now).orElse(null);
        if (nonce == null) {
            return new TradeAttempt(null, "少し待ってからもう一度押してください");
        }
        tradeInFlightTarget = detail.playerId();
        tradeInFlightAt = now;
        return new TradeAttempt(
                new Request(Kind.TRADE, detail.playerId(), detail.name(), nonce),
                "取引を開始しています（相手の画面も開きます）");
    }

    /** True while a trade command was sent and its answer has not arrived yet. */
    public boolean tradeInFlight(long now) {
        return tradeInFlightTarget != null && now - tradeInFlightAt < TRADE_IN_FLIGHT_MS;
    }

    /** True while a pay request was sent and its answer has not arrived yet. */
    public boolean payInFlight(long now) {
        return payInFlightTarget != null && now - payInFlightAt < PAY_IN_FLIGHT_MS;
    }

    /**
     * Builds a dedicated-channel {@code FGT1|pay|<nonce>|<uuid>|<amount>} request. The server's
     * {@code PayService} owns intent creation, the 3-second delay, the final confirmation GUI, and
     * the transfer. {@code /pay confirm} is never sent from the client. In B-215R Phase 1 {@link
     * #payUsable()} is always {@code false}, so this always returns the unavailable note and never
     * issues a nonce or a {@link PayRequest}.
     */
    public PayAttempt payAttempt(String amountRaw, long now) {
        if (!open) {
            return new PayAttempt(null, "画面が開いていません");
        }
        if (!payUsable()) {
            return new PayAttempt(null, TabPayEntry.UNAVAILABLE_NOTE);
        }
        if (viewerId == null || detail == null) {
            return new PayAttempt(null, "相手が選ばれていません");
        }
        UUID selection = selectionId();
        if (selection == null || !selection.equals(detail.playerId())) {
            return new PayAttempt(null, "対象を再確認しています。少し待ってからもう一度お試しください");
        }
        if (detail.playerId().equals(viewerId)) {
            return new PayAttempt(null, "自分には送金できません");
        }
        if (payInFlight(now) && detail.playerId().equals(payInFlightTarget)) {
            return new PayAttempt(null, "送金リクエストを処理しています（応答を待っています）");
        }
        String amount = amountRaw == null ? "" : amountRaw.strip();
        if (amount.isEmpty()
                || amount.length() > TabPayEntry.MAX_AMOUNT_CHARS
                || !amount.chars().allMatch(c -> (c >= '0' && c <= '9') || c == '.')) {
            return new PayAttempt(null, "金額を入力してください（数字と . のみ）");
        }
        String nonce = inbox.requestPay(detail.playerId(), detail.name(), now).orElse(null);
        if (nonce == null) {
            return new PayAttempt(null, "少し待ってからもう一度押してください");
        }
        payInFlightTarget = detail.playerId();
        payInFlightAt = now;
        return new PayAttempt(
                new PayRequest(detail.playerId(), amount, nonce),
                "送金確認を開始しています（3秒後に最終確認画面が開きます）");
    }

    /** Always a navigation-only entry; it calls the server's existing {@code /pay} path. */
    public TabTradeAction.PayEntry payEntry() {
        return TabTradeAction.payEntry(detail, viewerId, payUsable());
    }

    /**
     * Phase 1 (B-215R) pay gate: requests to enable {@code /pay} are accepted as a no-op (the
     * signature is kept for the Phase 2 re-enable and for Fabric callers that probe the command
     * tree / channel), so no caller can make a pay request issuable while {@link
     * #PHASE1_PAY_ENABLED} is {@code false}.
     */
    public void setPayCommandAvailable(boolean available) {
        this.payCommandAvailable = available && PHASE1_PAY_ENABLED;
    }

    public boolean payCommandAvailable() {
        return payCommandAvailable;
    }

    /**
     * The single Phase 1 judgement Fabric/UI code should use: paying is usable only when the
     * Phase 1 gate is open and the server advertised {@code /pay}. Always {@code false} in
     * Phase 1, which also guarantees {@link #payAttempt} never builds a {@link PayRequest}.
     */
    public boolean payUsable() {
        return PHASE1_PAY_ENABLED && payCommandAvailable;
    }

    /**
     * Builds the exact {@code /pay <uuid> <amount>} the player would type. The client never parses
     * the amount beyond input hygiene and never touches balances or the account index: the server's
     * {@code PayService} owns intent creation, the 3-second delay, the final confirmation and the
     * transfer. {@code /pay confirm} is never sent from here.
     */
    public Optional<String> payCommand(String amountRaw) {
        if (!open || !payUsable() || viewerId == null || detail == null) {
            return Optional.empty();
        }
        UUID selection = selectionId();
        if (selection == null || !selection.equals(detail.playerId())) {
            return Optional.empty();
        }
        if (detail.playerId().equals(viewerId)) {
            return Optional.empty();
        }
        String amount = amountRaw == null ? "" : amountRaw.strip();
        if (amount.isEmpty() || !amount.chars().allMatch(c -> c >= '0' && c <= '9' || c == '.')) {
            return Optional.empty();
        }
        return Optional.of("pay " + detail.playerId() + " " + amount);
    }

    public void applyDetail(TabDetail received, long now) {
        if (!open || received == null) {
            return;
        }
        if (lookupQuery != null) {
            String query = lookupQuery.toLowerCase(java.util.Locale.ROOT);
            String name = received.name() == null ? "" : received.name().toLowerCase(java.util.Locale.ROOT);
            boolean matches =
                    name.equals(query)
                            || name.startsWith(query)
                            || received.playerId().toString().equalsIgnoreCase(lookupQuery);
            if (!matches) {
                return;
            }
            lookupId = received.playerId();
            lookupQuery = null;
            detail = received;
            detailReceivedAt = now;
            rememberCash(received, now);
            note(received.online() ? "一覧外のオンライン相手を表示中" : "オフラインの相手を表示中（一覧には出しません）", now);
            return;
        }
        UUID target = selectionId();
        if (target != null && target.equals(received.playerId())) {
            detail = received;
            detailReceivedAt = now;
            rememberCash(received, now);
        }
    }

    public void applyTradeResult(String result, String message, long now) {
        if (!open) {
            return;
        }
        clearTradeInFlight();
        note(tradeNotice(result, message), now);
        stickyNotice = true;
    }

    public void applyPayResult(String result, String message, long now) {
        if (!open) {
            return;
        }
        clearPayInFlight();
        note(payNotice(result, message), now);
        stickyNotice = true;
    }

    /** Clears pay-in-flight state and pending inbox entry when C2S transmission fails. */
    public void failPaySend(String message, long now) {
        if (!open) {
            return;
        }
        clearPayInFlight();
        inbox.cancelPending(now);
        note(message == null || message.isBlank() ? TabPayEntry.UNAVAILABLE_NOTE : message, now);
        stickyNotice = true;
    }

    private void clearTradeInFlight() {
        tradeInFlightTarget = null;
        tradeInFlightAt = 0L;
    }

    private void clearPayInFlight() {
        payInFlightTarget = null;
        payInFlightAt = 0L;
    }

    /** Server-side error envelope (e.g. NOT_FOUND, AMBIGUOUS, NO_PERMISSION). */
    public void applyError(String code, String message, long now) {
        if (!open) {
            return;
        }
        clearTradeInFlight();
        clearPayInFlight();
        if (lookupQuery != null) {
            lookupQuery = null;
            lookupId = null;
            detail = null;
            detailReceivedAt = 0L;
        }
        notice = errorText(code, message);
        noticeAt = now;
        stickyNotice = true;
    }

    public void applyReject(TabWireParse.Reject reject, long now) {
        if (!open || reject == null) {
            return;
        }
        if (isLookupActive() && reject != TabWireParse.Reject.NOT_OUTSTANDING) {
            lookupQuery = null;
            lookupId = null;
        }
        String text = rejectText(reject);
        if (!text.isEmpty()) {
            note(text, now);
        }
    }

    public void note(String text, long now) {
        notice = text == null ? "" : text;
        noticeAt = now;
        stickyNotice = false;
    }

    public String notice(long now) {
        if (notice.isEmpty()) {
            return "";
        }
        if (stickyNotice) {
            return notice;
        }
        if (now - noticeAt > 8_000L) {
            return "";
        }
        return notice;
    }

    /** An error is kept until the user hovers/pins/searches again or closes the screen. */
    public boolean hasStickyNotice() {
        return stickyNotice && !notice.isEmpty();
    }

    public List<TabFieldText.Line> lines(long now) {
        if (detail == null) {
            return List.of();
        }
        return TabFieldText.detailLines(detail, now, staleCashFor(detail, now));
    }

    /**
     * Per-target public cash retention. A HIDDEN value (opt-out) removes that target immediately; a
     * visible value replaces it. Only UNKNOWN/UNAVAILABLE/NONE may reuse the old value inside
     * {@link #STALE_CASH_MS}. Only targets the player actually viewed are stored (no prefetch).
     */
    private void rememberCash(TabDetail received, long now) {
        UUID target = received.playerId();
        TabDetail.Field cash = received.field("CASH_MINOR").orElse(null);
        if (cash != null && cash.hidden()) {
            cashMemo.remove(target);
            return;
        }
        if (cash != null && cash.visible() && cash.number() != null) {
            cashMemo.put(target, new CashMemo(cash.number(), now));
            while (cashMemo.size() > MAX_CASH_TARGETS) {
                java.util.Iterator<UUID> it = cashMemo.keySet().iterator();
                if (!it.hasNext()) {
                    break;
                }
                it.next();
                it.remove();
            }
            return;
        }
        CashMemo previous = cashMemo.get(target);
        if (previous == null || now - previous.at() > STALE_CASH_MS) {
            cashMemo.remove(target);
        }
    }

    private Long staleCashFor(TabDetail received, long now) {
        UUID target = received.playerId();
        CashMemo memo = cashMemo.get(target);
        if (memo == null || now - memo.at() > STALE_CASH_MS) {
            cashMemo.remove(target);
            return null;
        }
        TabDetail.Field cash = received.field("CASH_MINOR").orElse(null);
        if (cash != null && (cash.hidden() || cash.visible())) {
            return null;
        }
        return memo.minor();
    }

    public static String errorText(String code, String message) {
        String c = code == null ? "" : code;
        return switch (c) {
            case "NOT_FOUND" -> "索引に無い相手です。名前を確認するか、UUIDで試してください（NOT_FOUND）";
            case "AMBIGUOUS" -> "候補が複数います。完全な名前かUUIDを入力してください（AMBIGUOUS）";
            case "NO_PERMISSION" -> "TAB詳細の権限がありません（fugu.tab.use）";
            case "RATE_LIMITED" -> "少し待ってからもう一度お試しください（RATE_LIMITED）";
            case "DIRECTORY_UNAVAILABLE" -> "索引が使えません。しばらくしてから再試行してください";
            case "BAD_NONCE", "BAD_REQUEST" -> "リクエストが不正です。画面を開き直してください";
            default -> message == null || message.isBlank()
                    ? "照会できませんでした（" + c + "）"
                    : message + "（" + c + "）";
        };
    }

    public static String tradeReason(TabTradeAction.Reason reason) {
        return switch (reason) {
            case OK -> "取引を開始できます";
            case NO_TARGET -> "相手が選ばれていません";
            case SELF -> "自分自身とは取引できません";
            case OFFLINE -> "相手がオフラインのため取引できません";
            case STALE -> "情報が古いため取引できません。もう一度相手を選んでください";
            case PLUGIN_UNAVAILABLE -> "取引機能が利用できません";
            case NO_PERMISSION -> "取引の権限がありません";
        };
    }

    public static String rejectText(TabWireParse.Reject reject) {
        return switch (reject) {
            case EXPIRED -> "応答が遅れたため詳細を取得できませんでした";
            case TARGET_MISMATCH, NAME_CHANGED -> "対象が変わったため詳細を破棄しました";
            case NOT_OUTSTANDING -> "";
            default -> "詳細を取得できませんでした";
        };
    }

    public static String tradeNotice(String result, String message) {
        boolean sameWording = message != null && message.contains("相手の画面");
        String suffix =
                message == null || message.isBlank() || sameWording ? "" : "（" + message + "）";
        String code = result == null ? "" : result;
        return switch (code) {
            case "OK", "TRADE_STARTED", "SENT" ->
                    "取引を開始しました。相手の画面も開きます" + suffix;
            default -> "取引できませんでした" + (suffix.isEmpty() ? "（" + code + "）" : suffix);
        };
    }

    public static String payNotice(String result, String message) {
        String code = result == null ? "" : result;
        String cleanMsg = message == null ? "" : message.strip();
        return switch (code) {
            case "OK", "STARTED", "CREATED", "REUSED", "AWAITING_CONFIRM", "COMMITTED" ->
                    cleanMsg.isEmpty()
                            ? "送金確認を開始しました（3秒後に最終確認画面が開きます）"
                            : cleanMsg;
            default -> cleanMsg.isEmpty()
                    ? "送金を開始できませんでした（" + code + "）"
                    : cleanMsg + "（" + code + "）";
        };
    }
}
