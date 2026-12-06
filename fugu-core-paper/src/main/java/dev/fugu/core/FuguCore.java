package dev.fugu.core;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationService;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.state.ControllerDesiredState;
import dev.fugu.core.admission.AdmissionGate;
import dev.fugu.core.control.ControlPlane;
import dev.fugu.api.economy.AnonymousAggregateService;
import dev.fugu.api.economy.CashTopService;
import dev.fugu.api.economy.ItemHoldingsService;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.economy.AnonymousAggregateCore;
import dev.fugu.core.economy.CashTopCore;
import dev.fugu.core.economy.ItemHoldingsCore;
import dev.fugu.core.economy.ItemTradeLogCore;
import dev.fugu.core.economy.JobsDailyIncomeCore;
import dev.fugu.core.economy.PriceOracleCore;
import dev.fugu.core.db.SingleWriterSqliteEngine;
import dev.fugu.core.trader.TraderStateCore;
import dev.fugu.core.delivery.DeliveryCore;
import dev.fugu.core.entitlement.EntitlementCore;
import dev.fugu.core.migration.MigrationRunner;
import dev.fugu.core.operation.OperationCoordinator;
import dev.fugu.core.pay.PayIntentStore;
import dev.fugu.core.pay.PayNotificationStore;
import dev.fugu.core.player.PlayerDirectoryCore;
import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.core.reward.DailyChallengeCore;
import dev.fugu.core.reward.LoginRewardClaimCore;
import dev.fugu.core.reward.OnlineBonusCore;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Headless FuguCore facade: owns SQLite, migrations, and Core service wiring (no Paper dependency).
 */
public final class FuguCore implements AutoCloseable {
    private final SingleWriterSqliteEngine engine;
    private final ControlPlane controlPlane;
    private final AdmissionGate admissionGate;
    private final CurrencyCore currencyCore;
    private final AnonymousAggregateCore anonymousAggregateCore;
    private final CashTopCore cashTopCore;
    private final PriceOracleCore priceOracleCore;
    private final ItemTradeLogCore itemTradeLogCore;
    private final ItemHoldingsCore itemHoldingsCore;
    private final JobsDailyIncomeCore jobsDailyIncome;
    private final EntitlementCore entitlementCore;
    private final DeliveryCore deliveryCore;
    private final OperationCoordinator operationCoordinator;
    private final LoginRewardClaimCore loginRewardClaims;
    private final OnlineBonusCore onlineBonus;
    private final DailyChallengeCore dailyChallenge;
    private final ServerDayCore serverDay;
    private final TraderStateCore traderState;
    private final PlayerDirectoryCore playerDirectory;
    private final PayIntentStore payIntents;
    private final PayNotificationStore payNotifications;
    private final ControlPlaneService controlPlaneView;

    private FuguCore(SingleWriterSqliteEngine engine) {
        this.engine = engine;
        engine.submitAndJoin(() -> {
            MigrationRunner.migrate(engine.connection());
            return null;
        });
        this.controlPlane = new ControlPlane(engine);
        this.admissionGate = new AdmissionGate(controlPlane);
        this.currencyCore = new CurrencyCore(engine, controlPlane);
        this.anonymousAggregateCore = new AnonymousAggregateCore(engine);
        this.cashTopCore = new CashTopCore(engine);
        this.priceOracleCore = new PriceOracleCore(engine);
        this.itemTradeLogCore = new ItemTradeLogCore(engine);
        this.itemHoldingsCore = new ItemHoldingsCore(engine);
        this.jobsDailyIncome = new JobsDailyIncomeCore(engine);
        this.entitlementCore = new EntitlementCore(engine, controlPlane);
        this.deliveryCore = new DeliveryCore(engine, admissionGate);
        this.operationCoordinator =
                new OperationCoordinator(engine, admissionGate, controlPlane, currencyCore, entitlementCore);
        this.loginRewardClaims = new LoginRewardClaimCore(engine);
        this.onlineBonus = new OnlineBonusCore(engine);
        this.dailyChallenge = new DailyChallengeCore(engine);
        this.serverDay = new ServerDayCore(engine);
        this.traderState = new TraderStateCore(engine);
        this.playerDirectory = new PlayerDirectoryCore(engine);
        this.payIntents = new PayIntentStore(engine);
        this.payNotifications = new PayNotificationStore(engine);
        this.currencyCore.ensureFixtureCurrencyAndAccounts();
        this.priceOracleCore.ensureSeedCatalog();
        this.itemHoldingsCore.warmTrackedIds();
        this.controlPlaneView = new ControlPlaneService() {
            @Override
            public AdoptResult adoptContract(AdoptRequest request) {
                AdoptResult result = controlPlane.adoptContract(request);
                if (result.errorCode().isOk()) {
                    admissionGate.setControllerDesired(
                            request.desireActive()
                                    ? ControllerDesiredState.ACTIVE
                                    : ControllerDesiredState.MAINTENANCE);
                }
                return result;
            }

            @Override
            public StatusResult status() {
                return controlPlane.status();
            }
        };
    }

    public static FuguCore openInMemory() {
        return openInMemory(64);
    }

    public static FuguCore openInMemory(int queueCapacity) {
        return open("jdbc:sqlite:file:fugu-mem-" + System.nanoTime() + "?mode=memory&cache=shared", queueCapacity);
    }

    public static FuguCore open(Path dbFile) {
        Objects.requireNonNull(dbFile, "dbFile");
        return open("jdbc:sqlite:" + dbFile.toAbsolutePath(), 64);
    }

    public static FuguCore open(String jdbcUrl, int queueCapacity) {
        Objects.requireNonNull(jdbcUrl, "jdbcUrl");
        return new FuguCore(new SingleWriterSqliteEngine(jdbcUrl, queueCapacity));
    }

    public SingleWriterSqliteEngine engine() {
        return engine;
    }

    public ControlPlaneService controlPlane() {
        return controlPlaneView;
    }

    public AdmissionService admission() {
        return admissionGate;
    }

    public OperationService operations() {
        return operationCoordinator;
    }

    public CurrencyService currency() {
        return currencyCore;
    }

    public AnonymousAggregateService anonymousAggregates() {
        return anonymousAggregateCore;
    }

    public CashTopService cashTop() {
        return cashTopCore;
    }

    public PriceOracleService priceOracle() {
        return priceOracleCore;
    }

    public ItemTradeLogService itemTradeLog() {
        return itemTradeLogCore;
    }

    public ItemHoldingsService itemHoldings() {
        return itemHoldingsCore;
    }

    public JobsDailyIncomeService jobsDailyIncome() {
        return jobsDailyIncome;
    }

    public EntitlementService entitlements() {
        return entitlementCore;
    }

    public DeliveryService delivery() {
        return deliveryCore;
    }

    public LoginRewardClaimCore loginRewardClaims() {
        return loginRewardClaims;
    }

    public OnlineBonusCore onlineBonus() {
        return onlineBonus;
    }

    public DailyChallengeCore dailyChallenge() {
        return dailyChallenge;
    }

    public ServerDayCore serverDay() {
        return serverDay;
    }

    public TraderStateCore traderState() {
        return traderState;
    }

    /** Core-owned offline index (V14). Login/quit writers live in the Paper runtime. */
    public PlayerDirectoryCore playerDirectory() {
        return playerDirectory;
    }

    /** V15 pay intents. B-136's service lives in the Paper runtime; the store owns persistence. */
    public PayIntentStore payIntents() {
        return payIntents;
    }

    /** V15 pay notifications (at-most-once delivery, no TTL). */
    public PayNotificationStore payNotifications() {
        return payNotifications;
    }

    @Override
    public void close() {
        engine.close();
    }
}
