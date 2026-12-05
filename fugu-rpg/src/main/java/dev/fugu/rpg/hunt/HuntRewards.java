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
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/** Grants hunt coins + mailbox tickets through Core asynchronously off the main thread. */
public final class HuntRewards {
    public static final String CORE_INACTIVE_MESSAGE =
            "現在経済システム停止中のため報酬付与できませんでした（管理者に連絡してください）";
    private static final AccountId UNUSED_SINK = new AccountId("unused:sink");

    private final JavaPlugin plugin;
    private final Logger logger;
    private final CurrencyId currencyId;
    private final int currencyScale;

    public HuntRewards(Logger logger, CurrencyId currencyId, int currencyScale) {
        this(null, logger, currencyId, currencyScale);
    }

    public HuntRewards(JavaPlugin plugin, Logger logger, CurrencyId currencyId, int currencyScale) {
        this.plugin = plugin;
        this.logger = logger == null ? Logger.getLogger(HuntRewards.class.getName()) : logger;
        this.currencyId = currencyId;
        this.currencyScale = currencyScale;
    }

    public boolean isCoreActive() {
        return activeContext() != null;
    }

    public void grantBaseAsync(
            UUID playerId,
            String encounterId,
            int coins,
            HuntTicketTable.Ticket ticket,
            Consumer<String> onComplete) {
        long minor = toMinor(coins);
        String idempotency = "hunt:" + encounterId + ":" + playerId + ":base";
        if (ticket == HuntTicketTable.Ticket.NONE) {
            grantCoinsOnlyAsync(playerId, idempotency, minor, onComplete);
            return;
        }
        grantBundleAsync(playerId, idempotency, "hunt_base", minor, ticket, onComplete);
    }

    public void grantMvpExtraAsync(
            UUID playerId,
            String encounterId,
            String kind,
            HuntTicketTable.Ticket bumped,
            Consumer<String> onComplete) {
        grantBundleAsync(
                playerId,
                "hunt:" + encounterId + ":" + playerId + ":mvp-" + kind,
                "hunt_mvp_" + kind,
                0L,
                bumped,
                onComplete);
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

    private void grantCoinsOnlyAsync(
            UUID playerId, String idempotency, long minor, Consumer<String> onComplete) {
        CurrencyService currency = service(CurrencyService.class);
        ControlContext ctx = activeContext();
        if (currency == null || ctx == null) {
            logger.warning("hunt coin grant unavailable (Core inactive) player=" + playerId);
            deliver(onComplete, CORE_INACTIVE_MESSAGE);
            return;
        }
        CurrencyService.PostingRequest request =
                new CurrencyService.PostingRequest(
                        new IdempotencyKey(idempotency),
                        new PlayerId(playerId.toString()),
                        UNUSED_SINK,
                        Money.ofMinor(currencyId, minor),
                        ctx,
                        "hunt_reward");
        currency.postSourceRewardAsync(request)
                .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                logger.log(Level.WARNING, "hunt coin grant async failed " + playerId, error);
                            } else if (result == null || result.errorCode() != FuguErrorCode.OK) {
                                logger.warning(
                                        "hunt coin grant failed "
                                                + playerId
                                                + " "
                                                + (result == null ? "null" : result.errorCode()));
                            }
                            String message =
                                    formatCoinOutcome(
                                            minor,
                                            pow10(),
                                            result == null ? null : result.errorCode(),
                                            error);
                            deliver(onComplete, message);
                        });
    }

    private void grantBundleAsync(
            UUID playerId,
            String idempotency,
            String definitionId,
            long minor,
            HuntTicketTable.Ticket ticket,
            Consumer<String> onComplete) {
        OperationService operations = service(OperationService.class);
        ControlContext ctx = activeContext();
        if (operations == null || ctx == null) {
            logger.warning("hunt bundle grant unavailable (Core inactive) player=" + playerId);
            deliver(onComplete, CORE_INACTIVE_MESSAGE);
            return;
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
        CompletableFuture.supplyAsync(
                        () ->
                                grants.grant(
                                        new IdempotencyKey(idempotency),
                                        new PlayerId(playerId.toString()),
                                        def,
                                        ctx))
                .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                logger.log(Level.WARNING, "hunt bundle grant async failed " + playerId, error);
                            } else if (result == null || result.errorCode() != FuguErrorCode.OK) {
                                logger.warning(
                                        "hunt bundle grant failed "
                                                + playerId
                                                + " "
                                                + (result == null ? "null" : result.errorCode()));
                            }
                            String message =
                                    formatBundleOutcome(
                                            minor,
                                            pow10(),
                                            ticket.displayJa(),
                                            result == null ? null : result.errorCode(),
                                            error);
                            deliver(onComplete, message);
                        });
    }

    private String grantCoinsOnly(UUID playerId, String idempotency, long minor) {
        CurrencyService currency = service(CurrencyService.class);
        ControlContext ctx = activeContext();
        if (currency == null || ctx == null) {
            logger.warning("hunt coin grant unavailable (Core inactive) player=" + playerId);
            return CORE_INACTIVE_MESSAGE;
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
        }
        return formatCoinOutcome(minor, pow10(), result.errorCode(), null);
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
            logger.warning("hunt bundle grant unavailable (Core inactive) player=" + playerId);
            return CORE_INACTIVE_MESSAGE;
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
        }
        return formatBundleOutcome(minor, pow10(), ticket.displayJa(), result.errorCode(), null);
    }

    static String formatCoinOutcome(long minor, long scaleFactor, FuguErrorCode code, Throwable error) {
        if (error != null) {
            return "コイン付与失敗: 内部エラー";
        }
        if (code != FuguErrorCode.OK) {
            return "コイン付与失敗: " + code;
        }
        long divisor = Math.max(1L, scaleFactor);
        return "ふぐコイン " + (minor / divisor) + "（郵便不要）";
    }

    static String formatBundleOutcome(
            long minor, long scaleFactor, String ticketDisplayJa, FuguErrorCode code, Throwable error) {
        if (error != null) {
            return "ticket付与失敗: 内部エラー";
        }
        if (code != FuguErrorCode.OK) {
            return "ticket付与失敗: " + code;
        }
        long divisor = Math.max(1L, scaleFactor);
        String coins = minor > 0 ? "ふぐコイン " + (minor / divisor) + " + " : "";
        return coins + ticketDisplayJa + " ticket（/fugu claim）";
    }

    private void deliver(Consumer<String> onComplete, String message) {
        if (onComplete == null) {
            return;
        }
        dispatchOnMain(
                Bukkit.getServer() != null && Bukkit.isPrimaryThread(),
                plugin != null && plugin.isEnabled(),
                () -> plugin.getServer().getScheduler().runTask(plugin, () -> onComplete.accept(message)),
                () -> onComplete.accept(message),
                () -> logger.info("hunt reward callback skipped off-main (plugin inactive): " + message));
    }

    static boolean dispatchOnMain(
            boolean primaryThread,
            boolean pluginEnabled,
            Runnable scheduleMain,
            Runnable runDirect,
            Runnable onSkipped) {
        if (primaryThread) {
            if (runDirect != null) {
                runDirect.run();
            }
            return true;
        }
        if (pluginEnabled && scheduleMain != null) {
            scheduleMain.run();
            return true;
        }
        if (onSkipped != null) {
            onSkipped.run();
        }
        return false;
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
