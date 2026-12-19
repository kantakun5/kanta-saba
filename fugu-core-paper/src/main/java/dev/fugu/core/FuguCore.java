package dev.fugu.core;

import dev.fugu.api.admission.AdmissionService;
import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.delivery.ClaimProofJournalReader;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.operation.OperationAuthorizationService;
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
import dev.fugu.core.operation.CoreOperationControlRegistry;
import dev.fugu.core.operation.OperationAuthorizationCore;
import dev.fugu.core.operation.OperationCoordinator;
import dev.fugu.core.player.PlayerDirectoryCore;
import dev.fugu.core.difficulty.ServerDayCore;
import dev.fugu.core.reward.DailyChallengeCore;
import dev.fugu.core.reward.LoginRewardClaimCore;
import dev.fugu.core.reward.OnlineBonusCore;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Objects;

/**
 * Headless FuguCore facade: owns SQLite, migrations, and Core service wiring (no Paper dependency).
 * All B-238 components share the single {@link CoreOperationControlRegistry} instance passed to
 * {@code open(..., registry)} (or created by the convenience overloads and exposed via
 * {@link #controlRegistry()}).
 */
public final class FuguCore implements AutoCloseable {
    private final SingleWriterSqliteEngine engine;
    private final CoreOperationControlRegistry controlRegistry;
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
    private final OperationAuthorizationCore operationAuthorizationCore;
    private final LoginRewardClaimCore loginRewardClaims;
    private final OnlineBonusCore onlineBonus;
    private final DailyChallengeCore dailyChallenge;
    private final ServerDayCore serverDay;
    private final TraderStateCore traderState;
    private final PlayerDirectoryCore playerDirectory;
    private final ControlPlaneService controlPlaneView;
    private volatile ClaimProofJournalReader claimProofJournalReader;

    private FuguCore(SingleWriterSqliteEngine engine, CoreOperationControlRegistry controlRegistry) {
        this.engine = engine;
        this.controlRegistry =
                controlRegistry == null ? new CoreOperationControlRegistry() : controlRegistry;
        try {
            engine.submitAndJoin(() -> {
                MigrationRunner.migrate(engine.connection());
                return null;
            });
        } catch (RuntimeException ex) {
            try {
                engine.close();
            } catch (RuntimeException ignored) {
                // Preserve the migration failure as the startup failure.
            }
            throw ex;
        }
        this.controlPlane = new ControlPlane(engine);
        this.admissionGate = new AdmissionGate(controlPlane);
        this.entitlementCore = new EntitlementCore(engine, controlPlane);
        this.currencyCore = new CurrencyCore(engine, controlPlane, this.controlRegistry, entitlementCore);
        this.operationAuthorizationCore =
                new OperationAuthorizationCore(this.controlRegistry, engine, controlPlane);
        this.anonymousAggregateCore = new AnonymousAggregateCore(engine);
        this.cashTopCore = new CashTopCore(engine);
        this.priceOracleCore = new PriceOracleCore(engine);
        this.itemTradeLogCore = new ItemTradeLogCore(engine);
        this.itemHoldingsCore = new ItemHoldingsCore(engine);
        this.jobsDailyIncome = new JobsDailyIncomeCore(engine);
        this.deliveryCore = new DeliveryCore(engine, admissionGate, controlPlane, this.controlRegistry);
        this.operationCoordinator = new OperationCoordinator(
                engine, admissionGate, controlPlane, currencyCore, entitlementCore, this.controlRegistry);
        this.loginRewardClaims = new LoginRewardClaimCore(engine);
        this.onlineBonus = new OnlineBonusCore(engine);
        this.dailyChallenge = new DailyChallengeCore(engine);
        this.serverDay = new ServerDayCore(engine);
        this.traderState = new TraderStateCore(engine, this.controlRegistry);
        this.playerDirectory = new PlayerDirectoryCore(engine);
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
        return openInMemory(queueCapacity, new CoreOperationControlRegistry());
    }

    public static FuguCore openInMemory(int queueCapacity, CoreOperationControlRegistry controlRegistry) {
        return open(
                "jdbc:sqlite:file:fugu-mem-" + System.nanoTime() + "?mode=memory&cache=shared",
                queueCapacity,
                controlRegistry);
    }

    public static FuguCore open(Path dbFile) {
        Objects.requireNonNull(dbFile, "dbFile");
        return open(dbFile, new CoreOperationControlRegistry());
    }

    public static FuguCore open(Path dbFile, CoreOperationControlRegistry controlRegistry) {
        Objects.requireNonNull(dbFile, "dbFile");
        return open("jdbc:sqlite:" + dbFile.toAbsolutePath(), 64, controlRegistry);
    }

    public static FuguCore open(String jdbcUrl, int queueCapacity) {
        Objects.requireNonNull(jdbcUrl, "jdbcUrl");
        return open(jdbcUrl, queueCapacity, new CoreOperationControlRegistry());
    }

    /** Primary B-238 wiring entry point: every component shares this one registry instance. */
    public static FuguCore open(String jdbcUrl, int queueCapacity, CoreOperationControlRegistry controlRegistry) {
        Objects.requireNonNull(jdbcUrl, "jdbcUrl");
        Objects.requireNonNull(controlRegistry, "controlRegistry");
        return new FuguCore(new SingleWriterSqliteEngine(jdbcUrl, queueCapacity), controlRegistry);
    }

    public SingleWriterSqliteEngine engine() {
        return engine;
    }

    /** The single shared control registry (design §3.1: {@code core.controlRegistry()}). */
    public CoreOperationControlRegistry controlRegistry() {
        return controlRegistry;
    }

    /** Core-owned authorization service (token issuance, principal registry, connection epochs). */
    public OperationAuthorizationCore operationAuthorizationCore() {
        return operationAuthorizationCore;
    }

    public OperationAuthorizationService operationAuthorization() {
        return operationAuthorizationCore;
    }

    /** Alias: the authorization service as seen through the API surface. */
    public OperationAuthorizationService authorization() {
        return operationAuthorizationCore;
    }

    /**
     * Injects the claim-proof journal / restore-ledger reader (implemented in {@code fugu-core-plugin},
     * wired by {@code FuguCorePlugin} at startup) into delivery, inspection, and proof issuance.
     */
    public void setClaimProofJournalReader(ClaimProofJournalReader reader) {
        this.claimProofJournalReader = reader;
        deliveryCore.setClaimProofJournalReader(reader);
        operationCoordinator.setClaimProofJournalReader(reader);
        operationAuthorizationCore.setClaimProofJournalReader(reader);
    }

    public ClaimProofJournalReader claimProofJournalReader() {
        return claimProofJournalReader;
    }

    /**
     * Shares the boot-scoped {@code VerifiedItemPayload} seal secret (generated by {@code
     * FuguCorePlugin} and also handed to {@code PaperMailboxItemPayloadVerifier}) with the shared
     * registry, {@link OperationCoordinator}, and {@link CurrencyCore}. Once set, entitlement-
     * granting TXs in this Core re-verify the HMAC item seal at TX begin; forged, empty, or
     * mismatched seals are rejected before any write. With no secret wired the gate fails closed
     * unless the explicit test-only opt-in {@link #setAllowUnsealedItemPayloadForTesting(boolean)}
     * is set.
     */
    public void setItemPayloadSealSecret(byte[] secret) {
        controlRegistry.setItemPayloadSealSecret(secret);
        operationCoordinator.setItemPayloadSealSecret(secret);
        currencyCore.setItemPayloadSealSecret(secret);
    }

    /**
     * Test-only opt-in (default {@code false}): lets headless unit tests use fake item seals
     * without wiring a secret. Production wiring must leave this {@code false} and wire a real
     * secret via {@link #setItemPayloadSealSecret(byte[])} — an unwired default core rejects
     * every {@code VerifiedItemPayload} at TX begin (fail-closed).
     */
    public void setAllowUnsealedItemPayloadForTesting(boolean allow) {
        controlRegistry.setAllowUnsealedItemPayloadForTesting(allow);
        operationCoordinator.setAllowUnsealedItemPayloadForTesting(allow);
        currencyCore.setAllowUnsealedItemPayloadForTesting(allow);
    }

    /**
     * Startup restore-ledger verification hook: runs after migrations, before claim work is accepted,
     * with the pre-open Core DB hash sampled by the caller (design §3.4.2 ordering).
     */
    public ClaimProofJournalReader.RestoreLedgerVerification verifyRestoreLedgerOnStartup(
            String deploymentId, String preOpenCoreDbSha256) {
        long opsCount = engine.submitAndJoin(() -> {
            try (Statement st = engine.connection().createStatement();
                    ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM operations")) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        });
        return deliveryCore.verifyRestoreLedgerOnStartup(deploymentId, preOpenCoreDbSha256, opsCount);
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

    /** Concrete delivery core (async protocol + journal-reader hook) for plugin wiring. */
    public DeliveryCore deliveryCore() {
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

    /** Core-owned offline index (V16). Login/quit writers live in the Paper runtime. */
    public PlayerDirectoryCore playerDirectory() {
        return playerDirectory;
    }

    @Override
    public void close() {
        engine.close();
    }
}
