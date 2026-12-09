package dev.fugu.paper.pay;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.pay.PayConfirmationWindow;
import dev.fugu.api.pay.PayRequest;
import dev.fugu.api.tab.TabDirectory;
import dev.fugu.api.tab.TabDirectoryEntry;
import dev.fugu.api.tab.TabDirectoryLookup;
import dev.fugu.api.tab.TabDirectoryResolution;
import dev.fugu.api.tab.TabDirectoryStatus;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.OperationStatus;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.pay.PayAmount;
import dev.fugu.core.pay.PayIntent;
import dev.fugu.core.pay.PayIntentState;
import dev.fugu.core.pay.PayIntentStore;
import dev.fugu.core.pay.PayNotificationStore;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * B-136 server-authoritative player payment flow.
 *
 * <p>Rules locked by the plan:
 * <ul>
 *   <li>the recipient must exist in {@link TabDirectory} before anything else happens, so Core's
 *       {@code ensurePlayerAccount} never creates an account for an unknown or unindexed player;
 *   <li>one intent per user action, key {@code player-pay-<intentId>}, per-sender in-flight lock;
 *   <li>3,000 ms wait, then only the sender may press the final confirmation. Nothing is ever sent
 *       automatically, and a second click, GUI reopen or restart never sends twice;
 *   <li>SENDING/UNKNOWN are settled by reading the Core operation with the same key. No new key and
 *       no re-send is possible from this class.
 * </ul>
 *
 * <p>No Bukkit type is used here, so the state machine is unit-tested without a server. Database
 * calls are short single-writer operations; the transfer uses {@code transferAsync} and result
 * persistence runs on the supplied executor, never on the SQLite writer thread.
 */
public final class PayService {
    public static final String REASON = "player_pay";

    /**
     * Core's writer waits up to 30 s for one task. While a SENDING intent is younger than this and
     * its operation is not visible yet, it is reported as "processing", never as UNKNOWN.
     */
    public static final long SENDING_GRACE_MILLIS = 30_000L;

    private final PayIntentStore intents;
    private final PayNotificationStore notifications;
    private final TabDirectory directory;
    private final CurrencyService currency;
    private final PayOperationReader operationReader;
    private final Supplier<ControlContext> controlContext;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final PayPresence presence;
    private final LongSupplier clock;
    private final Executor executor;
    private final Consumer<UUID> onReceipt;
    private final Logger logger;

    public PayService(
            PayIntentStore intents,
            PayNotificationStore notifications,
            TabDirectory directory,
            CurrencyService currency,
            PayOperationReader operationReader,
            Supplier<ControlContext> controlContext,
            CurrencyId currencyId,
            int currencyScale,
            PayPresence presence,
            LongSupplier clock,
            Executor executor,
            Consumer<UUID> onReceipt,
            Logger logger) {
        this.intents = Objects.requireNonNull(intents, "intents");
        this.notifications = Objects.requireNonNull(notifications, "notifications");
        this.directory = directory;
        this.currency = Objects.requireNonNull(currency, "currency");
        this.operationReader =
                operationReader == null ? PayOperationReader.NONE : operationReader;
        this.controlContext = Objects.requireNonNull(controlContext, "controlContext");
        this.currencyId = Objects.requireNonNull(currencyId, "currencyId");
        this.currencyScale = currencyScale;
        this.presence = presence == null ? PayPresence.NONE : presence;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.onReceipt = onReceipt;
        this.logger = logger == null ? Logger.getLogger(PayService.class.getName()) : logger;
    }

    // ------------------------------------------------------------------ start

    /**
     * Validates the recipient and amount, then creates (or reuses) one PENDING intent.
     * Self-payment and the exact amount format are rejected before any database write.
     */
    public PayResult start(UUID senderId, String target, String amountRaw) {
        if (senderId == null) {
            return PayResult.rejected(PayResultCode.REJECTED_STATE);
        }
        UUID targetAsUuid = TabDirectory.parseUuid(target).orElse(null);
        if (targetAsUuid != null && targetAsUuid.equals(senderId)) {
            return PayResult.rejected(PayResultCode.REJECTED_SELF);
        }

        final long amountMinor;
        try {
            amountMinor = PayAmount.parseMinor(currencyId, amountRaw, currencyScale);
        } catch (PayAmount.InvalidAmountException ex) {
            return PayResult.rejected(
                    ex.code() == PayAmount.InvalidAmountException.Code.TOO_LARGE
                            ? PayResultCode.REJECTED_LIMIT
                            : PayResultCode.REJECTED_AMOUNT);
        }

        if (directory == null) {
            return PayResult.rejected(PayResultCode.REJECTED_DIRECTORY_UNAVAILABLE);
        }
        RecipientResolution resolved = resolveRecipient(target);
        if (resolved.rejection() != null) {
            return PayResult.rejected(resolved.rejection());
        }
        TabDirectoryEntry entry = resolved.entry();
        if (entry.playerId().equals(senderId)) {
            return PayResult.rejected(PayResultCode.REJECTED_SELF);
        }
        // Re-check against the live server state: an online name must still point at the same UUID
        // that the directory returned. The directory itself never uses last_seen for eligibility.
        Optional<UUID> online = presence.onlineIdByName(entry.currentName());
        if (online.isPresent() && !online.orElseThrow().equals(entry.playerId())) {
            return PayResult.rejected(PayResultCode.REJECTED_TARGET_MISMATCH);
        }

        final long now = clock.getAsLong();
        try {
            PayIntentStore.CreateOutcome outcome =
                    intents.createOrReuse(
                            senderId,
                            entry.playerId(),
                            amountMinor,
                            currencyId.value(),
                            REASON,
                            now,
                            now + PayConfirmationWindow.CONFIRMATION_DELAY_MILLIS);
            return switch (outcome.status()) {
                case CREATED -> PayResult.of(PayResultCode.CREATED, outcome.intent());
                case REUSED -> PayResult.of(PayResultCode.REUSED, outcome.intent());
                case LOCKED ->
                        PayResult.rejected(PayResultCode.REJECTED_IN_FLIGHT, outcome.intent());
            };
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay intent create failed", ex);
            return PayResult.rejected(PayResultCode.REJECTED_UNAVAILABLE);
        }
    }

    /**
     * Strict recipient resolution for {@code /pay}: canonical UUID, or an exact current-name match.
     * {@link TabDirectory#resolve} prefers exact matches but falls back to a unique prefix; that
     * fallback is fine for TAB search and must never move coins here.
     */
    private RecipientResolution resolveRecipient(String target) {
        try {
            UUID uuid = TabDirectory.parseUuid(target).orElse(null);
            if (uuid != null) {
                TabDirectoryLookup lookup = directory.lookup(uuid);
                return switch (lookup.status()) {
                    case OK -> new RecipientResolution(lookup.entry().orElseThrow(), null);
                    case NOT_FOUND ->
                            new RecipientResolution(null, PayResultCode.REJECTED_NOT_FOUND);
                    case UNAVAILABLE, AMBIGUOUS ->
                            new RecipientResolution(
                                    null, PayResultCode.REJECTED_DIRECTORY_UNAVAILABLE);
                };
            }
            if (target == null) {
                return new RecipientResolution(null, PayResultCode.REJECTED_NOT_FOUND);
            }
            String trimmed = target.strip();
            if (trimmed.isEmpty()) {
                return new RecipientResolution(null, PayResultCode.REJECTED_NOT_FOUND);
            }
            TabDirectoryResolution resolution = directory.resolve(trimmed);
            if (resolution == null) {
                return new RecipientResolution(
                        null, PayResultCode.REJECTED_DIRECTORY_UNAVAILABLE);
            }
            return switch (resolution.status()) {
                case UNAVAILABLE ->
                        new RecipientResolution(
                                null, PayResultCode.REJECTED_DIRECTORY_UNAVAILABLE);
                case NOT_FOUND ->
                        new RecipientResolution(null, PayResultCode.REJECTED_NOT_FOUND);
                case AMBIGUOUS -> {
                    boolean exactDuplicate =
                            resolution.candidates().stream()
                                    .anyMatch(
                                            candidate ->
                                                    candidate.currentName()
                                                            .equalsIgnoreCase(trimmed));
                    // Several prefixes are not a name match. Only two rows with the *same* exact
                    // name are genuinely ambiguous.
                    yield new RecipientResolution(
                            null,
                            exactDuplicate
                                    ? PayResultCode.REJECTED_AMBIGUOUS
                                    : PayResultCode.REJECTED_NOT_FOUND);
                }
                case OK -> {
                    if (resolution.candidates().size() != 1) {
                        yield new RecipientResolution(null, PayResultCode.REJECTED_AMBIGUOUS);
                    }
                    TabDirectoryEntry entry = resolution.candidates().get(0);
                    if (!entry.currentName().equalsIgnoreCase(trimmed)) {
                        // A unique prefix is not an exact name; never guess a recipient.
                        yield new RecipientResolution(null, PayResultCode.REJECTED_NOT_FOUND);
                    }
                    yield new RecipientResolution(entry, null);
                }
            };
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "pay directory resolve failed", ex);
            return new RecipientResolution(null, PayResultCode.REJECTED_DIRECTORY_UNAVAILABLE);
        }
    }

    private record RecipientResolution(TabDirectoryEntry entry, PayResultCode rejection) {}

    // ---------------------------------------------------------- 3 second gate
    /**
     * Moves PENDING to AWAITING_CONFIRM once the {@link PayConfirmationWindow} allows it. No money
     * moves here: the sender still has to confirm.
     */
    public PayResult advance(UUID senderId, UUID intentId, long now) {
        Optional<PayIntent> loaded = load(intentId);
        if (loaded.isEmpty()) {
            return PayResult.rejected(PayResultCode.REJECTED_STATE);
        }
        PayIntent intent = loaded.orElseThrow();
        if (!intent.from().equals(senderId)) {
            return PayResult.rejected(PayResultCode.REJECTED_NOT_OWNER, intent);
        }
        if (intent.state() == PayIntentState.AWAITING_CONFIRM) {
            return PayResult.of(PayResultCode.AWAITING_CONFIRM, intent);
        }
        if (intent.state() != PayIntentState.PENDING) {
            return stateResult(intent);
        }
        PayConfirmationWindow window = PayConfirmationWindow.of(intent.createdUtc());
        if (!window.canConfirm(now)) {
            return PayResult.early(intent, window.remainingMillis(now));
        }
        try {
            if (!intents.markAwaitingConfirm(intentId, now)) {
                return reloadResult(intentId);
            }
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay advance failed", ex);
            return PayResult.rejected(PayResultCode.REJECTED_UNAVAILABLE, intent);
        }
        return PayResult.of(PayResultCode.AWAITING_CONFIRM, load(intentId).orElse(intent));
    }

    // ------------------------------------------------------------- confirm

    /**
     * Final confirmation. The conditional AWAITING_CONFIRM -> SENDING update is the single-use
     * gate, so a double click or a reopened GUI produces at most one transfer. SENDING/UNKNOWN
     * never transfer here; they only read the existing Core operation.
     */
    public CompletableFuture<PayResult> confirm(UUID senderId, UUID intentId) {
        long now = clock.getAsLong();
        Optional<PayIntent> loaded = load(intentId);
        if (loaded.isEmpty()) {
            return CompletableFuture.completedFuture(
                    PayResult.rejected(PayResultCode.REJECTED_STATE));
        }
        PayIntent intent = loaded.orElseThrow();
        if (!intent.from().equals(senderId)) {
            return CompletableFuture.completedFuture(
                    PayResult.rejected(PayResultCode.REJECTED_NOT_OWNER, intent));
        }
        if (intent.state().needsInquiry()) {
            return CompletableFuture.completedFuture(settleFromInquiry(intent, true));
        }
        if (intent.state() == PayIntentState.COMMITTED) {
            return CompletableFuture.completedFuture(
                    PayResult.of(PayResultCode.COMMITTED, intent));
        }
        if (intent.state() != PayIntentState.PENDING
                && intent.state() != PayIntentState.AWAITING_CONFIRM) {
            return CompletableFuture.completedFuture(stateResult(intent));
        }

        PayConfirmationWindow window = PayConfirmationWindow.of(intent.createdUtc());
        if (!window.canConfirm(now)) {
            return CompletableFuture.completedFuture(
                    PayResult.early(intent, window.remainingMillis(now)));
        }

        try {
            if (intent.state() == PayIntentState.PENDING
                    && !intents.markAwaitingConfirm(intentId, now)) {
                return CompletableFuture.completedFuture(reloadResult(intentId));
            }
            if (!intents.claimSending(intentId, now)) {
                // Another click, GUI reopen or another server state already took this intent.
                return CompletableFuture.completedFuture(reloadResult(intentId));
            }
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay confirm state change failed", ex);
            return CompletableFuture.completedFuture(
                    PayResult.rejected(PayResultCode.REJECTED_UNAVAILABLE, intent));
        }

        PayIntent sending = load(intentId).orElse(intent);
        return transfer(sending);
    }

    private CompletableFuture<PayResult> transfer(PayIntent intent) {
        final PayRequest request;
        try {
            request =
                    new PayRequest(
                            intent.intentId(),
                            intent.from(),
                            intent.to(),
                            intent.amountMinor());
        } catch (IllegalArgumentException ex) {
            return CompletableFuture.completedFuture(fail(intent, FuguErrorCode.INVALID_ARGUMENT));
        }

        final ControlContext ctx;
        try {
            ctx = controlContext.get();
            if (ctx == null) {
                return CompletableFuture.completedFuture(markUnknown(intent, "NO_CONTROL_CONTEXT"));
            }
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(markUnknown(intent, "NO_CONTROL_CONTEXT"));
        }

        CurrencyService.TransferRequest transferRequest;
        try {
            transferRequest =
                    new CurrencyService.TransferRequest(
                            new IdempotencyKey(request.operationKey()),
                            new PlayerId(intent.from().toString()),
                            new PlayerId(intent.to().toString()),
                            Money.ofMinor(new CurrencyId(intent.currencyId()), intent.amountMinor()),
                            ctx,
                            REASON);
        } catch (RuntimeException ex) {
            return CompletableFuture.completedFuture(fail(intent, FuguErrorCode.INVALID_ARGUMENT));
        }

        final CompletableFuture<CurrencyService.PostingResult> future;
        try {
            future = currency.transferAsync(transferRequest);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay transferAsync threw", ex);
            return CompletableFuture.completedFuture(markUnknown(intent, "TRANSFER_CALL_FAILED"));
        }
        if (future == null) {
            return CompletableFuture.completedFuture(markUnknown(intent, "TRANSFER_NO_RESULT"));
        }
        return future.handleAsync((result, error) -> finish(intent, result, error), executor);
    }

    private PayResult finish(
            PayIntent intent, CurrencyService.PostingResult result, Throwable error) {
        long now = clock.getAsLong();
        if (error != null) {
            logger.log(Level.WARNING, "pay transfer failed (result unknown) intent=" + intent.intentId(), error);
            return markUnknown(intent, errorCode(error));
        }
        if (result == null) {
            return markUnknown(intent, "TRANSFER_NO_RESULT");
        }
        if (result.errorCode() == FuguErrorCode.OK) {
            OperationStatus status = result.status().orElse(null);
            if (status != OperationStatus.COMMITTED) {
                // A non-committed status is not a success; treat it as unknown and never re-send.
                return markUnknown(intent, "NON_COMMITTED_STATUS");
            }
            String operationId = result.operationId().map(op -> op.value()).orElse(null);
            try {
                intents.markCommitted(intent.intentId(), operationId, now);
                PayIntent committed = load(intent.intentId()).orElse(null);
                if (committed == null
                        || committed.state() != PayIntentState.COMMITTED) {
                    logger.severe(
                            "pay committed but intent is not COMMITTED intent="
                                    + intent.intentId()
                                    + " state="
                                    + (committed == null ? "missing" : committed.state()));
                    return PayResult.of(PayResultCode.UNKNOWN, committed, "STATE_NOT_COMMITTED");
                }
                boolean inserted = notifications.recordReceipt(committed, now);
                if (inserted) {
                    pokeReceipt(committed.to());
                }
                logger.info(
                        "pay committed intent="
                                + intent.intentId()
                                + " key="
                                + intent.operationKey()
                                + " operation="
                                + (operationId == null ? "none" : operationId)
                                + " replay="
                                + result.replay());
                return PayResult.of(PayResultCode.COMMITTED, committed);
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "pay committed but intent/notification write failed", ex);
                return PayResult.of(PayResultCode.COMMITTED, intent);
            }
        }
        if (result.errorCode() == FuguErrorCode.IDEMPOTENCY_CONFLICT) {
            // Same key with a different payload: Core may have committed something we cannot
            // explain. Do not claim the balance is unchanged; lock and settle by inquiry only.
            return markUnknown(intent, "IDEMPOTENCY_CONFLICT");
        }
        return fail(intent, result.errorCode());
    }

    private PayResult fail(PayIntent intent, FuguErrorCode code) {
        long now = clock.getAsLong();
        try {
            intents.markFailed(intent.intentId(), code.name(), now);
            return PayResult.of(PayResultCode.FAILED, load(intent.intentId()).orElse(intent), code.name());
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "pay failure state write failed", ex);
            return PayResult.of(PayResultCode.FAILED, intent, code.name());
        }
    }

    private PayResult markUnknown(PayIntent intent, String errorCode) {
        long now = clock.getAsLong();
        try {
            intents.markUnknown(intent.intentId(), errorCode, now);
            return PayResult.of(
                    PayResultCode.UNKNOWN, load(intent.intentId()).orElse(intent), errorCode);
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "pay unknown state write failed", ex);
            return PayResult.of(PayResultCode.UNKNOWN, intent, errorCode);
        }
    }

    // ------------------------------------------------------------- cancel

    public PayResult cancel(UUID senderId, UUID intentId) {
        Optional<PayIntent> loaded = load(intentId);
        if (loaded.isEmpty()) {
            return PayResult.rejected(PayResultCode.REJECTED_STATE);
        }
        PayIntent intent = loaded.orElseThrow();
        if (!intent.from().equals(senderId)) {
            return PayResult.rejected(PayResultCode.REJECTED_NOT_OWNER, intent);
        }
        if (!intent.cancellable()) {
            return PayResult.rejected(PayResultCode.REJECTED_STATE, intent);
        }
        try {
            if (!intents.cancel(intentId, clock.getAsLong())) {
                return reloadResult(intentId);
            }
            return PayResult.of(
                    PayResultCode.CANCELLED, load(intentId).orElse(intent));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay cancel failed", ex);
            return PayResult.rejected(PayResultCode.REJECTED_UNAVAILABLE, intent);
        }
    }

    /** Cancels every waiting intent of one sender. Returns the number cancelled. */
    public int cancelAll(UUID senderId) {
        int count = 0;
        for (PayIntent intent : intents.findInFlight(senderId)) {
            if (intent.cancellable() && intents.cancel(intent.intentId(), clock.getAsLong())) {
                count++;
            }
        }
        return count;
    }

    // -------------------------------------------------------------- status

    /** Read-only status. SENDING/UNKNOWN perform same-key inquiry; nothing is re-sent. */
    public PayResult status(UUID senderId, UUID intentId) {
        Optional<PayIntent> loaded = load(intentId);
        if (loaded.isEmpty()) {
            return PayResult.rejected(PayResultCode.REJECTED_STATE);
        }
        PayIntent intent = loaded.orElseThrow();
        if (!intent.from().equals(senderId)) {
            return PayResult.rejected(PayResultCode.REJECTED_NOT_OWNER, intent);
        }
        if (intent.state().needsInquiry()) {
            return settleFromInquiry(intent, true);
        }
        return stateResult(intent);
    }

    public Optional<PayIntent> find(UUID intentId) {
        return load(intentId);
    }

    public List<PayIntent> history(UUID player, int page, int pageSize) {
        int size = Math.max(1, Math.min(pageSize, 50));
        int start = Math.max(0, (Math.max(1, page) - 1) * size);
        return intents.history(player, size, start);
    }

    /** Current in-flight intents of one sender (used by {@code /pay status} without an id). */
    public List<PayIntent> inFlight(UUID senderId) {
        return intents.findInFlight(senderId);
    }

    public String displayName(UUID playerId) {
        if (playerId == null) {
            return "?";
        }
        if (directory != null) {
            try {
                var lookup = directory.lookup(playerId);
                if (lookup.status() == TabDirectoryStatus.OK && lookup.entry().isPresent()) {
                    return lookup.entry().orElseThrow().currentName();
                }
            } catch (RuntimeException ex) {
                logger.log(Level.FINE, "pay display name lookup failed", ex);
            }
        }
        return playerId.toString();
    }

    // ------------------------------------------------------------- recovery

    /**
     * Restart recovery. Waiting intents expire (a confirmation window must not survive a restart);
     * SENDING/UNKNOWN are settled by same-key inquiry only.
     */
    public CompletableFuture<Integer> recoverOnStartup() {
        return CompletableFuture.supplyAsync(
                () -> {
                    long now = clock.getAsLong();
                    int expired = intents.expireAllPending(now);
                    int settled = 0;
                    int failed = 0;
                    for (PayIntent intent : intents.findRecoverable()) {
                        PayResult result = settleFromInquiry(intent, true, true);
                        if (result.code() == PayResultCode.COMMITTED) {
                            settled++;
                        } else if (result.code() == PayResultCode.FAILED) {
                            failed++;
                        }
                    }
                    int receipts = backfillMissingReceipts(now);
                    logger.info(
                            "pay recovery expired="
                                    + expired
                                    + " settled="
                                    + settled
                                    + " failed="
                                    + failed
                                    + " receipts="
                                    + receipts);
                    return settled + failed;
                },
                executor);
    }

    /** Per-player recovery on join: only that sender's SENDING/UNKNOWN are inspected. */
    public CompletableFuture<Integer> recoverForSender(UUID senderId) {
        return CompletableFuture.supplyAsync(
                () -> {
                    int settled = 0;
                    for (PayIntent intent : intents.findRecoverable(senderId)) {
                        if (settleFromInquiry(intent, true).code().settled()) {
                            settled++;
                        }
                    }
                    return settled;
                },
                executor);
    }

    /** Logout/restart of one sender: waiting intents expire and never transfer. */
    public int expireForSender(UUID senderId) {
        return intents.expireForSender(senderId, clock.getAsLong());
    }

    public PayNotificationStore notifications() {
        return notifications;
    }

    public int currencyScale() {
        return currencyScale;
    }

    // -------------------------------------------------------------- helpers

    private PayResult settleFromInquiry(PayIntent intent, boolean notifySender) {
        return settleFromInquiry(intent, notifySender, false);
    }

    /**
     * Same-key inquiry only. Never sends. On startup, an old SENDING/UNKNOWN with no operation at
     * all and no recorded operation id is a definite non-payment (the previous process is gone), so
     * it becomes FAILED(COMMIT_UNKNOWN) and releases the sender's lock. In the live process a young
     * SENDING stays SENDING until Core's 30 s writer timeout has passed.
     */
    private PayResult settleFromInquiry(
            PayIntent intent, boolean notifySender, boolean startup) {
        long now = clock.getAsLong();
        final Optional<CurrencyCore.OperationSnapshot> found;
        try {
            found = operationReader.lookup(intent.operationKey());
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay inquiry failed", ex);
            return PayResult.of(PayResultCode.UNKNOWN, intent, "INQUIRY_FAILED");
        }
        if (found.isEmpty()) {
            if (startup && operationReader.available() && intent.operationId() == null) {
                return failForRecovery(intent, "COMMIT_UNKNOWN");
            }
            if (intent.state() == PayIntentState.SENDING) {
                if (!startup && withinSendingGrace(intent, now)) {
                    return PayResult.of(PayResultCode.SENDING, intent);
                }
                return markUnknown(intent, "COMMIT_UNKNOWN");
            }
            return PayResult.of(PayResultCode.UNKNOWN, intent, "COMMIT_UNKNOWN");
        }
        CurrencyCore.OperationSnapshot operation = found.orElseThrow();
        String expectedHash =
                CurrencyCore.transferPayloadHash(
                        intent.operationKey(),
                        intent.from().toString(),
                        intent.to().toString(),
                        intent.currencyId(),
                        intent.amountMinor(),
                        intent.reason());
        boolean samePayload =
                expectedHash.equals(operation.payloadHash())
                        && intent.from().toString().equals(operation.playerId());
        if (!samePayload) {
            // Same key, different payload: never treat it as our transfer and never re-send.
            logger.severe(
                    "pay key collision/conflict intent="
                            + intent.intentId()
                            + " operation="
                            + operation.operationId().value());
            try {
                intents.markUnknown(intent.intentId(), "IDEMPOTENCY_CONFLICT", now);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "pay conflict write failed", ex);
            }
            return PayResult.of(
                    PayResultCode.UNKNOWN,
                    load(intent.intentId()).orElse(intent),
                    "IDEMPOTENCY_CONFLICT");
        }
        if (operation.status() != OperationStatus.COMMITTED) {
            if (!startup
                    && intent.state() == PayIntentState.SENDING
                    && withinSendingGrace(intent, now)) {
                return PayResult.of(PayResultCode.SENDING, intent);
            }
            PayIntent current = load(intent.intentId()).orElse(intent);
            return PayResult.of(PayResultCode.UNKNOWN, current, "NOT_COMMITTED");
        }
        try {
            intents.markCommitted(intent.intentId(), operation.operationId().value(), now);
            PayIntent committed = load(intent.intentId()).orElse(null);
            if (committed == null || committed.state() != PayIntentState.COMMITTED) {
                logger.severe(
                        "pay inquiry could not mark COMMITTED intent=" + intent.intentId());
                return PayResult.of(PayResultCode.UNKNOWN, committed, "STATE_NOT_COMMITTED");
            }
            boolean receipt = notifications.recordReceipt(committed, now);
            if (receipt) {
                pokeReceipt(committed.to());
            }
            if (notifySender) {
                notifications.recordSenderResult(committed, now);
            }
            logger.info(
                    "pay inquiry settled COMMITTED intent="
                            + intent.intentId()
                            + " operation="
                            + operation.operationId().value());
            return PayResult.of(PayResultCode.COMMITTED, committed);
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "pay inquiry settling failed", ex);
            return PayResult.of(PayResultCode.UNKNOWN, intent, "SETTLE_FAILED");
        }
    }

    private PayResult failForRecovery(PayIntent intent, String errorCode) {
        long now = clock.getAsLong();
        try {
            intents.markFailed(intent.intentId(), errorCode, now);
            PayIntent failed = load(intent.intentId()).orElse(null);
            if (failed == null || failed.state() != PayIntentState.FAILED) {
                logger.warning(
                        "pay recovery could not fail intent="
                                + intent.intentId()
                                + " state="
                                + (failed == null ? "missing" : failed.state()));
                return PayResult.of(PayResultCode.UNKNOWN, failed, errorCode);
            }
            logger.info(
                    "pay recovery FAILED (no operation exists) intent="
                            + intent.intentId()
                            + " key="
                            + intent.operationKey());
            try {
                notifications.recordSenderResult(failed, now);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "pay recovery sender notice failed", ex);
            }
            return PayResult.of(PayResultCode.FAILED, failed, errorCode);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay recovery failure write failed", ex);
            return PayResult.of(PayResultCode.UNKNOWN, intent, errorCode);
        }
    }

    private static boolean withinSendingGrace(PayIntent intent, long now) {
        long started = intent.confirmedUtc() == null ? intent.updatedUtc() : intent.confirmedUtc();
        return now - started < SENDING_GRACE_MILLIS;
    }

    /** Recreates a missing recipient receipt for an already COMMITTED intent. Never transfers. */
    private int backfillMissingReceipts(long now) {
        int written = 0;
        for (PayIntent intent : intents.findCommittedMissingReceipt()) {
            try {
                if (notifications.recordReceipt(intent, now)) {
                    written++;
                    pokeReceipt(intent.to());
                }
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "pay receipt backfill failed", ex);
            }
        }
        return written;
    }

    private Optional<PayIntent> load(UUID intentId) {
        if (intentId == null) {
            return Optional.empty();
        }
        try {
            return intents.find(intentId);
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "pay intent read failed", ex);
            return Optional.empty();
        }
    }

    private PayResult reloadResult(UUID intentId) {
        PayIntent current = load(intentId).orElse(null);
        if (current == null) {
            return PayResult.rejected(PayResultCode.REJECTED_STATE);
        }
        if (current.state() == PayIntentState.COMMITTED) {
            return PayResult.of(PayResultCode.COMMITTED, current);
        }
        if (current.state().needsInquiry()) {
            return settleFromInquiry(current, true);
        }
        return stateResult(current);
    }

    private PayResult stateResult(PayIntent intent) {
        return switch (intent.state()) {
            case PENDING -> PayResult.of(PayResultCode.PENDING, intent);
            case AWAITING_CONFIRM -> PayResult.of(PayResultCode.AWAITING_CONFIRM, intent);
            case COMMITTED -> PayResult.of(PayResultCode.COMMITTED, intent);
            case FAILED -> PayResult.of(PayResultCode.FAILED, intent);
            case CANCELLED -> PayResult.of(PayResultCode.CANCELLED, intent);
            case EXPIRED -> PayResult.of(PayResultCode.EXPIRED, intent);
            case SENDING -> PayResult.of(PayResultCode.SENDING, intent);
            case UNKNOWN -> PayResult.of(PayResultCode.UNKNOWN, intent);
        };
    }

    private void pokeReceipt(UUID recipient) {
        if (onReceipt == null) {
            return;
        }
        try {
            onReceipt.accept(recipient);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "pay receipt poke failed", ex);
        }
    }

    private static String errorCode(Throwable error) {
        Throwable cause = error;
        while (cause instanceof CompletionException && cause.getCause() != null) {
            cause = cause.getCause();
        }
        if (cause instanceof dev.fugu.core.db.SingleWriterSqliteEngine.QueueFullException) {
            return FuguErrorCode.QUEUE_FULL.name();
        }
        return cause.getClass().getSimpleName();
    }
}
