package dev.fugu.rpg.hunt;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import java.io.File;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Grants hunt coins + mailbox tickets through Core, with durable retry outbox (BUG-036). */
public final class HuntRewards {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private final Logger logger;
    private final CurrencyId currencyId;
    private final int currencyScale;
    private final HuntRewardOutbox outbox;

    public HuntRewards(Logger logger, CurrencyId currencyId, int currencyScale) {
        this(logger, currencyId, currencyScale, null);
    }

    public HuntRewards(Logger logger, CurrencyId currencyId, int currencyScale, File dataFolder) {
        this.logger = logger;
        this.currencyId = currencyId;
        this.currencyScale = currencyScale;
        this.outbox = dataFolder == null ? null : new HuntRewardOutbox(dataFolder, logger);
    }

    /**
     * Outcome of one reward attempt. {@code settled} is true only when the reward is final: Core
     * accepted it now, or the outbox holds it durably on disk. A {@code false} result means the
     * reward is only in the outbox memory retry queue and the encounter must not finish yet
     * (BUG-036 / P-017).
     */
    public record Grant(String message, boolean settled) {}

    /** Replays pending hunt rewards using their original idempotency keys (BUG-036). */
    public int flushPending() {
        if (outbox == null) {
            return 0;
        }
        // P-017: re-persist rewards that earlier failed to save before trying to deliver them.
        outbox.retrySave();
        if (outbox.size() == 0) {
            return 0;
        }
        ControlContext ctx = activeContext();
        if (ctx == null) {
            return 0;
        }
        int delivered = 0;
        for (HuntRewardOutbox.Entry entry : outbox.snapshot()) {
            boolean ok =
                    entry.kind() == HuntRewardOutbox.Kind.COINS
                            ? tryGrantCoins(entry.playerId(), entry.idempotencyKey(), entry.minor(), ctx)
                            : tryGrantBundle(
                                    entry.playerId(),
                                    entry.idempotencyKey(),
                                    entry.definitionId(),
                                    entry.minor(),
                                    entry.ticket(),
                                    ctx);
            if (ok) {
                outbox.remove(entry.idempotencyKey());
                delivered++;
                Player p = Bukkit.getPlayer(entry.playerId());
                if (p != null && p.isOnline()) {
                    p.sendMessage(HuntService.PREFIX + "保留されていたハント報酬を付与しました（/fugu claim）");
                }
            }
        }
        return delivered;
    }

    /** Retries the atomic outbox write; true when every queued reward is durable on disk. */
    public boolean retryOutbox() {
        return outbox == null || outbox.retrySave();
    }

    /** Number of rewards currently held in the outbox (durable or still dirty). */
    public int outboxSize() {
        return outbox == null ? 0 : outbox.size();
    }

    /** Deterministic SOURCE idempotency key for a player's base hunt reward (P-017). */
    public static String baseIdempotencyKey(String encounterId, UUID playerId) {
        return "hunt:" + encounterId + ":" + playerId + ":base";
    }

    /** Deterministic idempotency key for an MVP extra leg (P-017). */
    public static String mvpIdempotencyKey(String encounterId, UUID playerId, String kind) {
        return "hunt:" + encounterId + ":" + playerId + ":mvp-" + kind;
    }

    public Grant grantBase(
            UUID playerId, String encounterId, int coins, HuntTicketTable.Ticket ticket) {
        long minor = toMinor(coins);
        String key = baseIdempotencyKey(encounterId, playerId);
        if (ticket == HuntTicketTable.Ticket.NONE) {
            return grantCoinsOnly(playerId, key, minor);
        }
        return grantBundle(playerId, key, "hunt_base", minor, ticket);
    }

    public Grant grantMvpExtra(
            UUID playerId, String encounterId, String kind, HuntTicketTable.Ticket bumped) {
        return grantBundle(
                playerId,
                mvpIdempotencyKey(encounterId, playerId, kind),
                "hunt_mvp_" + kind,
                0L,
                bumped);
    }

    private Grant grantCoinsOnly(UUID playerId, String idempotency, long minor) {
        HuntRewardOutbox.Entry entry =
                new HuntRewardOutbox.Entry(
                        idempotency,
                        playerId,
                        HuntRewardOutbox.Kind.COINS,
                        "hunt_base",
                        minor,
                        HuntTicketTable.Ticket.NONE);
        CurrencyService currency = service(CurrencyService.class);
        ControlContext ctx = activeContext();
        if (currency == null || ctx == null) {
            return enqueuePending("Core 未ACTIVE", entry);
        }
        CurrencyService.PostingResult result;
        try {
            result =
                    currency.postSourceReward(
                            new CurrencyService.PostingRequest(
                                    new IdempotencyKey(idempotency),
                                    new PlayerId(playerId.toString()),
                                    UNUSED_SINK,
                                    Money.ofMinor(currencyId, minor),
                                    ctx,
                                    "hunt_reward"));
        } catch (RuntimeException ex) {
            // Never lose the reward because Core threw instead of returning an error code.
            logger.log(java.util.logging.Level.WARNING, "hunt coin grant threw " + playerId, ex);
            return enqueuePending("コイン付与例外", entry);
        }
        if (result.errorCode() != FuguErrorCode.OK) {
            logger.warning("hunt coin grant failed " + playerId + " " + result.errorCode());
            return enqueuePending("コイン付与失敗: " + result.errorCode(), entry);
        }
        return new Grant("ふぐコイン " + (minor / pow10()) + "（郵便不要）", true);
    }

    private Grant grantBundle(
            UUID playerId,
            String idempotency,
            String definitionId,
            long minor,
            HuntTicketTable.Ticket ticket) {
        HuntRewardOutbox.Entry entry =
                new HuntRewardOutbox.Entry(
                        idempotency, playerId, HuntRewardOutbox.Kind.BUNDLE, definitionId, minor, ticket);
        OperationService operations = service(OperationService.class);
        ControlContext ctx = activeContext();
        if (operations == null || ctx == null) {
            return enqueuePending("Core 未ACTIVE", entry);
        }
        RewardDefinition def =
                new RewardDefinition(
                        definitionId,
                        1,
                        currencyId.value(),
                        minor,
                        "item",
                        "{\"id\":\"" + ticket.itemId() + "\",\"count\":1}");
        OperationService.OperationResult result;
        try {
            result =
                    new RewardGrantService(operations)
                            .grant(
                                    new IdempotencyKey(idempotency),
                                    new PlayerId(playerId.toString()),
                                    def,
                                    ctx);
        } catch (RuntimeException ex) {
            logger.log(java.util.logging.Level.WARNING, "hunt bundle grant threw " + playerId, ex);
            return enqueuePending("ticket付与例外", entry);
        }
        if (result.errorCode() != FuguErrorCode.OK) {
            logger.warning("hunt bundle grant failed " + playerId + " " + result.errorCode());
            return enqueuePending("ticket付与失敗: " + result.errorCode(), entry);
        }
        String coins = minor > 0 ? "ふぐコイン " + (minor / pow10()) + " + " : "";
        return new Grant(coins + ticket.displayJa() + " ticket（/fugu claim）", true);
    }

    private boolean tryGrantCoins(UUID playerId, String idempotency, long minor, ControlContext ctx) {
        CurrencyService currency = service(CurrencyService.class);
        if (currency == null) {
            return false;
        }
        CurrencyService.PostingResult result =
                currency.postSourceReward(
                        new CurrencyService.PostingRequest(
                                new IdempotencyKey(idempotency),
                                new PlayerId(playerId.toString()),
                                UNUSED_SINK,
                                Money.ofMinor(currencyId, minor),
                                ctx,
                                "hunt_reward"));
        return result.errorCode() == FuguErrorCode.OK;
    }

    private boolean tryGrantBundle(
            UUID playerId,
            String idempotency,
            String definitionId,
            long minor,
            HuntTicketTable.Ticket ticket,
            ControlContext ctx) {
        OperationService operations = service(OperationService.class);
        if (operations == null) {
            return false;
        }
        RewardDefinition def =
                new RewardDefinition(
                        definitionId,
                        1,
                        currencyId.value(),
                        minor,
                        "item",
                        "{\"id\":\"" + ticket.itemId() + "\",\"count\":1}");
        OperationService.OperationResult result =
                new RewardGrantService(operations)
                        .grant(
                                new IdempotencyKey(idempotency),
                                new PlayerId(playerId.toString()),
                                def,
                                ctx);
        return result.errorCode() == FuguErrorCode.OK;
    }

    /**
     * BUG-036 / P-017: the caller must never report success (or finish the encounter) just because
     * a retry was attempted. {@link HuntRewardOutbox#enqueue} returning {@code false} means the
     * reward is only held in memory, so {@link Grant#settled()} stays {@code false}.
     */
    private Grant enqueuePending(String cause, HuntRewardOutbox.Entry entry) {
        boolean saved = persistPending(entry);
        return new Grant(pendingMessage(cause, saved), saved);
    }

    /** Keeps the reward for retry; returns {@code true} only when it is durable on disk. */
    boolean persistPending(HuntRewardOutbox.Entry entry) {
        if (outbox == null) {
            logger.warning(
                    "hunt reward outbox disabled (no data folder); reward held in memory key="
                            + (entry == null ? "null" : entry.idempotencyKey()));
            return false;
        }
        boolean saved = outbox.enqueue(entry);
        if (!saved) {
            logger.warning(
                    "hunt reward outbox save failed; reward kept in memory for retry key="
                            + (entry == null ? "null" : entry.idempotencyKey()));
        }
        return saved;
    }

    /** Message helper kept pure so the wording can be asserted without a Bukkit server. */
    public static String pendingMessage(String cause, boolean persisted) {
        return persisted
                ? cause + " — 報酬を再送キューへ保管"
                : cause + " — 保存できていないため報酬は未確定です";
    }

    private ControlContext activeContext() {
        ControlPlaneService plane = service(ControlPlaneService.class);
        if (plane == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = plane.status();
        if (status.localState() != CoreLocalState.ACTIVE) {
            return null;
        }
        Optional<ControlContext> ctx = status.adoptedContext();
        return ctx.orElse(null);
    }

    private <T> T service(Class<T> type) {
        RegisteredServiceProvider<T> rsp = Bukkit.getServicesManager().getRegistration(type);
        return rsp == null ? null : rsp.getProvider();
    }

    private long toMinor(int coins) {
        return Math.multiplyExact((long) coins, pow10());
    }

    private long pow10() {
        long n = 1L;
        for (int i = 0; i < currencyScale; i++) {
            n *= 10L;
        }
        return n;
    }
}
