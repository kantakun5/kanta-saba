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
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/** Grants hunt coins + mailbox tickets through Core. */
public final class HuntRewards {
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    private final Logger logger;
    private final CurrencyId currencyId;
    private final int currencyScale;

    public HuntRewards(Logger logger, CurrencyId currencyId, int currencyScale) {
        this.logger = logger;
        this.currencyId = currencyId;
        this.currencyScale = currencyScale;
    }

    public String grantBase(UUID playerId, String encounterId, int coins, HuntTicketTable.Ticket ticket) {
        long minor = toMinor(coins);
        if (ticket == HuntTicketTable.Ticket.NONE) {
            return grantCoinsOnly(playerId, "hunt:" + encounterId + ":" + playerId + ":base", minor);
        }
        return grantBundle(
                playerId,
                "hunt:" + encounterId + ":" + playerId + ":base",
                "hunt_base",
                minor,
                ticket);
    }

    public String grantMvpExtra(
            UUID playerId, String encounterId, String kind, HuntTicketTable.Ticket bumped) {
        return grantBundle(
                playerId,
                "hunt:" + encounterId + ":" + playerId + ":mvp-" + kind,
                "hunt_mvp_" + kind,
                0L,
                bumped);
    }

    private String grantCoinsOnly(UUID playerId, String idempotency, long minor) {
        CurrencyService currency = service(CurrencyService.class);
        ControlContext ctx = activeContext();
        if (currency == null || ctx == null) {
            return "Core 未ACTIVE — 報酬保留";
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
        if (result.errorCode() != FuguErrorCode.OK) {
            logger.warning("hunt coin grant failed " + playerId + " " + result.errorCode());
            return "コイン付与失敗: " + result.errorCode();
        }
        return "ふぐコイン " + (minor / pow10()) + "（郵便不要）";
    }

    private String grantBundle(
            UUID playerId,
            String idempotency,
            String definitionId,
            long minor,
            HuntTicketTable.Ticket ticket) {
        OperationService operations = service(OperationService.class);
        ControlContext ctx = activeContext();
        if (operations == null || ctx == null) {
            return "Core 未ACTIVE — 報酬保留";
        }
        RewardGrantService grants = new RewardGrantService(operations);
        RewardDefinition def =
                new RewardDefinition(
                        definitionId,
                        1,
                        currencyId.value(),
                        minor,
                        "item",
                        "{\"id\":\"" + ticket.itemId() + "\",\"count\":1}");
        OperationService.OperationResult result =
                grants.grant(
                        new IdempotencyKey(idempotency),
                        new PlayerId(playerId.toString()),
                        def,
                        ctx);
        if (result.errorCode() != FuguErrorCode.OK) {
            logger.warning("hunt bundle grant failed " + playerId + " " + result.errorCode());
            return "ticket付与失敗: " + result.errorCode();
        }
        String coins = minor > 0 ? "ふぐコイン " + (minor / pow10()) + " + " : "";
        return coins + ticket.displayJa() + " ticket（/fugu claim）";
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
