package dev.fugu.paper;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.delivery.DeliveryService;
import dev.fugu.api.entitlement.EntitlementService;
import dev.fugu.api.entitlement.MailboxPendingQuery;
import dev.fugu.api.hub.HubPanelProvider;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.pack.PackEntry;
import dev.fugu.api.pack.ResourcePackCoordinator;
import dev.fugu.companion.bridge.CompanionFovServices;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.DeploymentId;
import dev.fugu.contracts.ids.EntitlementId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.ClaimStatus;
import dev.fugu.contracts.state.EntitlementStatus;
import dev.fugu.core.FuguCore;
import dev.fugu.core.currency.CurrencyCore;
import dev.fugu.core.operation.OperationCoordinator;
import dev.fugu.paper.claim.ClaimEvidenceWriter;
import dev.fugu.paper.claim.ClaimNosaveGate;
import dev.fugu.paper.claim.EntitlementItemPayload;
import dev.fugu.paper.claim.MailboxCounts;
import dev.fugu.paper.claim.MailboxPendingQueryRegistrar;
import dev.fugu.paper.claim.PhaseAAutoVerifyListener;
import dev.fugu.paper.claim.PlayerdataPaths;
import dev.fugu.paper.claim.PlayerdataSaveBarrier;
import dev.fugu.paper.companion.CompanionHandshakeListener;
import dev.fugu.paper.companion.CompanionHudPublisher;
import dev.fugu.paper.companion.CoordinateShareBridge;
import dev.fugu.paper.companion.DamageNumberListener;
import dev.fugu.paper.companion.EquipEnchantPanelListener;
import dev.fugu.paper.companion.CoordsCommand;
import dev.fugu.paper.companion.FuguCoordsExpansion;
import dev.fugu.paper.companion.HudCommand;
import dev.fugu.paper.menu.AchievementGui;
import dev.fugu.paper.menu.CoordsGui;
import dev.fugu.paper.menu.CoreMenusListener;
import dev.fugu.paper.menu.DailyChallengeGui;
import dev.fugu.paper.menu.DifficultyGui;
import dev.fugu.paper.menu.EconomyMenuGui;
import dev.fugu.paper.menu.HudGui;
import dev.fugu.paper.hub.CoreHubPanelProvider;
import dev.fugu.paper.mailbox.MailboxFormatter;
import dev.fugu.paper.notice.CoreJoinNoticeListener;
import dev.fugu.paper.notice.JoinNotices;
import dev.fugu.paper.pack.CorePackJoinListener;
import dev.fugu.paper.pack.CoreResourcePackCoordinator;
import dev.fugu.paper.pay.PayCommand;
import dev.fugu.paper.pay.PayGui;
import dev.fugu.paper.pay.PayGuiListener;
import dev.fugu.paper.pay.PayService;
import dev.fugu.paper.control.ControlPlaneServiceRegistrar;
import dev.fugu.paper.control.ControllerBootGate;
import dev.fugu.paper.currency.CurrencyServiceRegistrar;
import dev.fugu.paper.operation.OperationServiceRegistrar;
import dev.fugu.paper.difficulty.DifficultyCommand;
import dev.fugu.paper.difficulty.FuguDifficultyExpansion;
import dev.fugu.paper.difficulty.MobDayCap;
import dev.fugu.paper.difficulty.ServerDayQueryRegistrar;
import dev.fugu.paper.difficulty.ServerDayService;
import dev.fugu.paper.difficulty.ServerDayTicker;
import dev.fugu.api.difficulty.ServerDayQuery;
import dev.fugu.api.economy.AnonymousAggregateService;
import dev.fugu.api.economy.CashTopService;
import dev.fugu.api.economy.ItemHoldingsService;
import dev.fugu.api.economy.ItemTradeLogService;
import dev.fugu.api.economy.JobsDailyIncomeService;
import dev.fugu.api.economy.PriceOracleService;
import dev.fugu.api.reward.DailyChallengeProgressService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.paper.economy.AnonymousAggregateServiceRegistrar;
import dev.fugu.paper.economy.CashTopServiceRegistrar;
import dev.fugu.paper.economy.ItemHoldingsServiceRegistrar;
import dev.fugu.paper.economy.ItemTradeLogServiceRegistrar;
import dev.fugu.paper.economy.JobsDailyIncomeServiceRegistrar;
import dev.fugu.paper.economy.PriceOracleServiceRegistrar;
import dev.fugu.paper.reward.AchievementRewardCommand;
import dev.fugu.paper.reward.AchievementRewardConfig;
import dev.fugu.paper.reward.AchievementRewardListener;
import dev.fugu.paper.reward.AchievementRewardService;
import dev.fugu.paper.reward.DailyChallengeCommand;
import dev.fugu.paper.reward.DailyChallengeListener;
import dev.fugu.paper.reward.DailyChallengeProgressServiceRegistrar;
import dev.fugu.paper.reward.DailyChallengeService;
import dev.fugu.paper.reward.LoginRewardCommand;
import dev.fugu.paper.reward.LoginRewardGui;
import dev.fugu.paper.reward.LoginRewardGuiListener;
import dev.fugu.paper.reward.LoginRewardListener;
import dev.fugu.paper.reward.LoginRewardService;
import dev.fugu.paper.trader.TraderStateServiceRegistrar;
import dev.fugu.paper.reward.OnlineBonusCommand;
import dev.fugu.paper.reward.OnlineBonusGui;
import dev.fugu.paper.reward.OnlineBonusGuiListener;
import dev.fugu.paper.reward.OnlineBonusListener;
import dev.fugu.paper.reward.OnlineBonusService;
import dev.fugu.paper.ticket.GachaTicketRarity;
import java.time.Clock;
import java.time.ZoneId;
import dev.fugu.paper.vault.FuguVaultEconomy;
import dev.fugu.paper.vault.FuguVaultEconomyRegistrar;
import dev.fugu.rewards.MailboxClaimOrchestrator;
import dev.fugu.rewards.RewardDefinition;
import dev.fugu.rewards.RewardGrantService;
import dev.fugu.vault.VaultAmountConverter;
import dev.fugu.vault.VaultBridgeEconomy;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Paper runtime: S0–S3 server-side finish (controller boot, companion gate switch, Vault, mailbox).
 */
public final class FuguCorePlugin extends JavaPlugin {
    private FuguCore core;
    private ControlContext controlContext;
    private CurrencyId currencyId;
    private int currencyScale;
    private long rewardAmountMinor;
    private String rewardItemPayload;
    private VaultBridgeEconomy vaultEconomy;
    private RewardGrantService rewardGrantService;
    private LoginRewardService loginRewardService;
    private OnlineBonusService onlineBonusService;
    private OnlineBonusListener onlineBonusListener;
    private DailyChallengeService dailyChallengeService;
    private DailyChallengeGui dailyChallengeGui;
    private DailyChallengeCommand dailyChallengeCommand;
    private AchievementRewardService achievementRewardService;
    private AchievementGui achievementGui;
    private EconomyMenuGui economyMenuGui;
    private HudGui hudGui;
    private DifficultyGui difficultyGui;
    private CoordsGui coordsGui;
    private MailboxClaimOrchestrator mailbox;
    private MailboxCounts mailboxCounts;
    private MailboxFormatter mailboxFormatter;
    private CoreResourcePackCoordinator packCoordinator;
    private CoreHubPanelProvider hubPanelProvider;
    private PayService payService;
    private PayGui payGui;
    private FuguVaultEconomy registeredVaultEconomy;
    private CurrencyService registeredCurrencyService;
    private AnonymousAggregateService registeredAnonymousAggregates;
    private CashTopService registeredCashTop;
    private PriceOracleService registeredPriceOracle;
    private ItemTradeLogService registeredItemTradeLog;
    private ItemHoldingsService registeredItemHoldings;
    private JobsDailyIncomeService registeredJobsDailyIncome;
    private TraderStateService registeredTraderState;
    private DailyChallengeProgressService registeredDailyProgress;
    private ControlPlaneService registeredControlPlane;
    private OperationService registeredOperationService;
    private MailboxPendingQuery registeredMailboxPendingQuery;
    private PlayerdataSaveBarrier saveBarrier;
    private ClaimEvidenceWriter claimEvidence;
    private CompanionHudPublisher companionHudPublisher;
    private CoordinateShareBridge coordinateShareBridge;
    private ServerDayService serverDayService;
    private MobDayCap mobDayCap;
    private ServerDayTicker serverDayTicker;
    private ServerDayQuery registeredServerDayQuery;
    private boolean economyActive;
    /** buyer UUID → last hold for /fugu capture|release without UUID */
    private final Map<UUID, PendingHold> pendingHolds = new ConcurrentHashMap<>();

    private record PendingHold(OperationId operationId, String sellerName, long amountMinor) {}

    private static final String COMMAND_USAGE =
            "/fugu <balance|mailbox|claim|packs|status|hold|capture|release|transfer|holds"
                    + "|reward|asyncreward|vault>";

    @Override
    public void onEnable() {
        saveDefaultConfig();
        currencyId = new CurrencyId(getConfig().getString("currency-id", "fugu_coin"));
        // Core fixture currency is scale=2 (D-018).
        currencyScale = getConfig().getInt("currency-scale", 2);
        rewardAmountMinor = getConfig().getLong("reward-amount-minor", 100L);
        rewardItemPayload =
                getConfig().getString("reward-item-payload", "{\"id\":\"minecraft:diamond\",\"count\":1}");

        Path serverRoot = getServer().getWorldContainer().toPath().toAbsolutePath().normalize();
        Path controllerPath = Path.of(getConfig().getString("controller-snapshot", "controller/desired-state.json"));
        ControllerBootGate.Decision boot = ControllerBootGate.evaluate(serverRoot, controllerPath);
        getLogger().info("Controller boot: " + boot.reason());

        boolean desireActive = boot.allowActive();
        String deploymentId;
        long epoch;
        if (boot.snapshot() != null) {
            deploymentId = boot.snapshot().deploymentId().value();
            epoch = boot.snapshot().controlEpoch();
        } else {
            deploymentId = getConfig().getString("deployment-id", "deploy-s3-paper-26.2-87");
            epoch = getConfig().getLong("control-epoch", 1L);
            desireActive = false;
        }

        Path db = getDataFolder().toPath().resolve("fugu-core.db");
        try {
            getDataFolder().mkdirs();
            core = FuguCore.open(db);
            ControlPlaneService.AdoptResult adopted =
                    core.controlPlane()
                            .adoptContract(
                                    new ControlPlaneService.AdoptRequest(
                                            new DeploymentId(deploymentId), epoch, desireActive));
            if (!adopted.errorCode().isOk()) {
                getLogger().severe("Control adopt failed: " + adopted.errorCode());
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
            controlContext = adopted.adoptedContext();
            economyActive = desireActive && adopted.localState().name().equals("ACTIVE");

            boolean companionRequired = getConfig().getBoolean("companion-required", false);
            if (companionRequired) {
                // Enforce fail-closed when explicitly configured (BUG-013); never silently downgrade.
                getLogger()
                        .warning(
                                "companion-required=true is enforced fail-closed during CONFIGURE.");
            }
            long timeoutMillis = getConfig().getLong("companion-timeout-millis", 8_000L);
            String clientContractId = getConfig().getString("client-contract-id", "cc-s0-s3-v1");
            List<String> features = getConfig().getStringList("required-features");
            if (features.isEmpty()) {
                features = List.of("hud");
            }
            getServer()
                    .getPluginManager()
                    .registerEvents(
                            new CompanionHandshakeListener(
                                    getLogger(),
                                    companionRequired,
                                    timeoutMillis,
                                    getConfig().getString("required-mod-version", "0.1.0"),
                                    features,
                                    clientContractId,
                                    deploymentId),
                            this);
            CompanionFovServices.install(this);

            // B-134: one owner for every player-facing pack. Providers (gacha / soundboard / rpg)
            // register here and stop calling Player#addResourcePack on join themselves.
            mailboxFormatter = new MailboxFormatter(currencyScale);
            packCoordinator = new CoreResourcePackCoordinator(this);
            Bukkit.getServicesManager()
                    .register(
                            ResourcePackCoordinator.class,
                            packCoordinator,
                            this,
                            ServicePriority.Normal);
            getServer()
                    .getPluginManager()
                    .registerEvents(new CorePackJoinListener(this, packCoordinator), this);
            long payMinMinor = Math.max(1L, getConfig().getLong("pay-min-minor", PayService.DEFAULT_MIN_MINOR));
            long payMaxMinor = Math.max(payMinMinor, getConfig().getLong("pay-max-minor", PayService.DEFAULT_MAX_MINOR));
            payService =
                    PayService.createForPlugin(
                            this,
                            () -> registeredCurrencyService,
                            () -> controlContext,
                            () -> economyActive,
                            currencyId,
                            currencyScale,
                            payMinMinor,
                            payMaxMinor);
            payGui = new PayGui(this, payService);
            PayCommand payCmd = new PayCommand(this, payService, payGui);
            var payCommand = getCommand("pay");
            if (payCommand != null) {
                payCommand.setExecutor(payCmd);
                payCommand.setTabCompleter(payCmd);
            } else {
                getLogger().severe("plugin.yml missing command pay");
            }
            hubPanelProvider = new CoreHubPanelProvider(this);
            getServer()
                    .getPluginManager()
                    .registerEvents(
                            new PayGuiListener(
                                    payGui,
                                    uuid -> {
                                        if (hubPanelProvider != null) {
                                            hubPanelProvider.clearPlayerState(uuid);
                                        }
                                    }),
                            this);
            getServer()
                    .getServicesManager()
                    .register(
                            HubPanelProvider.class,
                            hubPanelProvider,
                            this,
                            ServicePriority.Normal);

            if (!economyActive) {
                getLogger()
                        .warning(
                                "FuguCore staying MAINTENANCE — economy/Vault/login-reward disabled until controller ACTIVE");
                getLogger()
                        .info(
                                "FuguCore enabled db="
                                        + db
                                        + " state="
                                        + adopted.localState()
                                        + " deployment="
                                        + deploymentId
                                        + " epoch="
                                        + epoch);
                return;
            }

            vaultEconomy = new VaultBridgeEconomy(core.currency(), currencyId, currencyScale);
            rewardGrantService = new RewardGrantService(core.operations());
            mailbox = new MailboxClaimOrchestrator(core.entitlements(), core.delivery());
            saveBarrier = new PlayerdataSaveBarrier(getLogger());
            claimEvidence = new ClaimEvidenceWriter(getDataFolder().toPath());

            registeredVaultEconomy =
                    FuguVaultEconomyRegistrar.register(
                            this, vaultEconomy, () -> controlContext, currencyScale, currencyId.value());
            if (!enforceVaultExclusive()) {
                return;
            }

            registeredCurrencyService = core.currency();
            CurrencyServiceRegistrar.register(this, registeredCurrencyService);
            registeredAnonymousAggregates = core.anonymousAggregates();
            AnonymousAggregateServiceRegistrar.register(this, registeredAnonymousAggregates);
            registeredCashTop = core.cashTop();
            CashTopServiceRegistrar.register(this, registeredCashTop);
            registeredPriceOracle = core.priceOracle();
            PriceOracleServiceRegistrar.register(this, registeredPriceOracle);
            registeredItemTradeLog = core.itemTradeLog();
            ItemTradeLogServiceRegistrar.register(this, registeredItemTradeLog);
            registeredItemHoldings = core.itemHoldings();
            ItemHoldingsServiceRegistrar.register(this, registeredItemHoldings);
            registeredJobsDailyIncome = core.jobsDailyIncome();
            JobsDailyIncomeServiceRegistrar.register(this, registeredJobsDailyIncome);
            registeredTraderState = core.traderState();
            TraderStateServiceRegistrar.register(this, registeredTraderState);
            registeredControlPlane = core.controlPlane();
            ControlPlaneServiceRegistrar.register(this, registeredControlPlane);
            registeredOperationService = core.operations();
            OperationServiceRegistrar.register(this, registeredOperationService);
            mailboxCounts =
                    new MailboxCounts(
                            this,
                            playerId -> {
                                if (mailbox == null
                                        || controlContext == null
                                        || playerId == null) {
                                    return MailboxCounts.UNKNOWN;
                                }
                                try {
                                    return mailbox
                                            .availableCount(
                                                    new PlayerId(playerId.toString()),
                                                    controlContext)
                                            .orElse(MailboxCounts.UNKNOWN);
                                } catch (RuntimeException ex) {
                                    getLogger()
                                            .log(
                                                    Level.FINE,
                                                    "mailbox pending count failed",
                                                    ex);
                                    return MailboxCounts.UNKNOWN;
                                }
                            });
            mailboxCounts.start();
            if (core.operations() instanceof OperationCoordinator coordinator) {
                coordinator.addEntitlementListener(
                        playerId -> {
                            UUID id;
                            try {
                                id = UUID.fromString(playerId.value());
                            } catch (IllegalArgumentException ex) {
                                return;
                            }
                            Bukkit.getScheduler()
                                    .runTask(
                                            this,
                                            () -> {
                                                if (mailboxCounts != null) {
                                                    mailboxCounts.invalidate(id);
                                                }
                                            });
                        });
            }
            registeredMailboxPendingQuery = mailboxCounts::count;
            MailboxPendingQueryRegistrar.register(this, registeredMailboxPendingQuery);
            getServer()
                    .getPluginManager()
                    .registerEvents(
                            new CoreJoinNoticeListener(
                                    this,
                                    getConfig().getBoolean("vanilla-companion-hint-enabled", true),
                                    uuid -> {
                                        if (mailbox == null || controlContext == null) {
                                            return 0;
                                        }
                                        try {
                                            return mailbox
                                                    .listAvailable(
                                                            new PlayerId(uuid.toString()),
                                                            controlContext)
                                                    .size();
                                        } catch (RuntimeException ex) {
                                            getLogger()
                                                    .log(
                                                            Level.FINE,
                                                            "mailbox join count failed",
                                                            ex);
                                            return 0;
                                        }
                                    },
                                    uuid -> {
                                        if (mailboxCounts != null) {
                                            mailboxCounts.invalidate(uuid);
                                        }
                                    }),
                            this);

            RewardDefinition commonTicket =
                    new RewardDefinition(
                            "login_daily_common",
                            1,
                            currencyId.value(),
                            0L,
                            "item",
                            GachaTicketRarity.COMMON.entitlementPayloadJson(1));
            RewardDefinition uncommonTicket =
                    new RewardDefinition(
                            "login_daily_uncommon",
                            1,
                            currencyId.value(),
                            0L,
                            "item",
                            GachaTicketRarity.UNCOMMON.entitlementPayloadJson(1));
            RewardDefinition rareMilestone =
                    new RewardDefinition(
                            "login_milestone_rare_7",
                            1,
                            currencyId.value(),
                            0L,
                            "item",
                            GachaTicketRarity.RARE.entitlementPayloadJson(1));
            RewardDefinition epicMilestone =
                    new RewardDefinition(
                            "login_milestone_epic_30",
                            1,
                            currencyId.value(),
                            0L,
                            "item",
                            GachaTicketRarity.EPIC.entitlementPayloadJson(1));
            int backlogDays = getConfig().getInt("login-reward-backlog-days", 90);
            int uncommonChance =
                    getConfig().getInt("login-reward-uncommon-chance-percent", 10);
            loginRewardService =
                    new LoginRewardService(
                            rewardGrantService,
                            core.loginRewardClaims(),
                            commonTicket,
                            uncommonTicket,
                            rareMilestone,
                            epicMilestone,
                            controlContext,
                            Clock.system(ZoneId.of("Asia/Tokyo")),
                            backlogDays,
                            uncommonChance);
            java.util.function.ToIntFunction<Player> mailboxPendingFn =
                    player ->
                            registeredMailboxPendingQuery == null
                                    ? 0
                                    : registeredMailboxPendingQuery.availableCount(
                                            player.getUniqueId());
            economyMenuGui = new EconomyMenuGui(this, mailboxPendingFn);
            LoginRewardGui loginGui =
                    new LoginRewardGui(
                            this,
                            loginRewardService,
                            mailboxPendingFn,
                            player -> {
                                if (economyMenuGui != null) {
                                    economyMenuGui.open(player);
                                } else {
                                    dev.fugu.paper.menu.MenuItems.run(this, player, "fugu");
                                }
                            });
            LoginRewardCommand loginCmd = new LoginRewardCommand(loginRewardService, loginGui);
            var loginRewardCommand = getCommand("loginreward");
            if (loginRewardCommand != null) {
                loginRewardCommand.setExecutor(loginCmd);
                loginRewardCommand.setTabCompleter(loginCmd);
            } else {
                getLogger().severe("plugin.yml missing command loginreward");
            }
            getServer()
                    .getPluginManager()
                    .registerEvents(new LoginRewardGuiListener(loginGui, loginCmd), this);
            getServer()
                    .getPluginManager()
                    .registerEvents(
                            new LoginRewardListener(
                                    getLogger(),
                                    getConfig().getBoolean("login-reward-enabled", true),
                                    loginRewardService),
                            this);

            // Nested records/enums live as Foo$Bar.class. Hot-replacing FuguCore.jar while Paper
            // is running keeps the old JarFile open, so these fail ~15min later on first credit.
            try {
                Class.forName(
                        "dev.fugu.core.reward.OnlineBonusCore$PlayerState",
                        true,
                        getClass().getClassLoader());
                Class.forName(
                        "dev.fugu.paper.reward.DailyChallengeService$ClaimTarget",
                        true,
                        getClass().getClassLoader());
                Class.forName(
                        "dev.fugu.core.difficulty.ServerDayCore$State",
                        true,
                        getClass().getClassLoader());
            } catch (ClassNotFoundException | NoClassDefFoundError ex) {
                getLogger()
                        .log(
                                Level.SEVERE,
                                "reward nested class missing from FuguCore.jar — stop Paper, replace the jar, then start (do not overwrite while running)",
                                ex);
            }

            if (getConfig().getBoolean("online-bonus-enabled", true)) {
                RewardDefinition onlineTicket =
                        new RewardDefinition(
                                "online_bonus_common",
                                1,
                                currencyId.value(),
                                0L,
                                "item",
                                GachaTicketRarity.COMMON.entitlementPayloadJson(1));
                long coinPer15 = getConfig().getLong("online-bonus-coin-minor", 15_000L);
                onlineBonusService =
                        new OnlineBonusService(
                                core.onlineBonus(),
                                core.currency(),
                                rewardGrantService,
                                onlineTicket,
                                controlContext,
                                currencyId,
                                coinPer15,
                                Clock.system(ZoneId.of("Asia/Tokyo")),
                                getLogger());
                onlineBonusListener = new OnlineBonusListener(onlineBonusService);
                getServer().getPluginManager().registerEvents(onlineBonusListener, this);
                onlineBonusListener.startTicker(this);
                for (Player online : getServer().getOnlinePlayers()) {
                    onlineBonusService.onJoin(online);
                }
                OnlineBonusGui onlineGui = new OnlineBonusGui(this, onlineBonusService, currencyScale);
                OnlineBonusCommand onlineCmd =
                        new OnlineBonusCommand(onlineBonusService, onlineGui, currencyScale);
                getServer()
                        .getPluginManager()
                        .registerEvents(new OnlineBonusGuiListener(onlineGui, onlineCmd), this);
                var onlineBonusCommand = getCommand("onlinebonus");
                if (onlineBonusCommand != null) {
                    onlineBonusCommand.setExecutor(onlineCmd);
                    onlineBonusCommand.setTabCompleter(onlineCmd);
                } else {
                    getLogger().severe("plugin.yml missing command onlinebonus");
                }
            }

            if (getConfig().getBoolean("daily-challenge-enabled", true)) {
                String dailySecret = getConfig().getString("daily-challenge-secret", "");
                if (dailySecret == null || dailySecret.isBlank()) {
                    getLogger()
                            .warning(
                                    "daily-challenge-secret blank — daily challenges disabled");
                } else {
                    RewardDefinition dailySharedCommon =
                            new RewardDefinition(
                                    "daily_shared_common",
                                    1,
                                    currencyId.value(),
                                    0L,
                                    "item",
                                    GachaTicketRarity.COMMON.entitlementPayloadJson(1));
                    RewardDefinition dailyBonusUncommon =
                            new RewardDefinition(
                                    "daily_bonus_uncommon",
                                    1,
                                    currencyId.value(),
                                    0L,
                                    "item",
                                    GachaTicketRarity.UNCOMMON.entitlementPayloadJson(1));
                    long dailySharedCoin =
                            Math.max(0L, getConfig().getLong("daily-challenge-shared-coin-minor", 5_000L));
                    long dailyPersonalCoin =
                            Math.max(0L, getConfig().getLong("daily-challenge-personal-coin-minor", 3_000L));
                    dailyChallengeService =
                            new DailyChallengeService(
                                    core.dailyChallenge(),
                                    core.currency(),
                                    rewardGrantService,
                                    dailySharedCommon,
                                    dailyBonusUncommon,
                                    controlContext,
                                    currencyId,
                                    dailySharedCoin,
                                    dailyPersonalCoin,
                                    dailySecret,
                                    Clock.system(ZoneId.of("Asia/Tokyo")),
                                    getLogger());
                    dailyChallengeGui =
                            new DailyChallengeGui(
                                    this, dailyChallengeService, currencyScale, mailboxPendingFn);
                    dailyChallengeCommand =
                            new DailyChallengeCommand(
                                    dailyChallengeService, dailyChallengeGui, currencyScale);
                    dailyChallengeService.startFlush(this);
                    registeredDailyProgress = dailyChallengeService;
                    DailyChallengeProgressServiceRegistrar.register(
                            this, registeredDailyProgress);
                    var dailyCommand = getCommand("daily");
                    if (dailyCommand != null) {
                        dailyCommand.setExecutor(dailyChallengeCommand);
                        dailyCommand.setTabCompleter(dailyChallengeCommand);
                    } else {
                        getLogger().severe("plugin.yml missing command daily");
                    }
                    getServer()
                            .getPluginManager()
                            .registerEvents(
                                    new DailyChallengeListener(dailyChallengeService), this);
                    for (Player online : getServer().getOnlinePlayers()) {
                        dailyChallengeService.ensureFor(
                                new PlayerId(online.getUniqueId().toString()));
                    }
                }
            }

            if (getConfig().getBoolean("achievement-rewards-enabled", true)) {
                AchievementRewardConfig achievementConfig =
                        AchievementRewardConfig.fromPluginConfig(getConfig());
                if (!achievementConfig.coverAll()
                        && achievementConfig.rewardsByAdvancement().isEmpty()) {
                    getLogger().warning("achievement-rewards section empty — no coin rewards configured");
                } else {
                    achievementRewardService =
                            new AchievementRewardService(
                                    this,
                                    core.currency(),
                                    rewardGrantService,
                                    controlContext,
                                    currencyId,
                                    currencyScale,
                                    achievementConfig,
                                    getLogger());
                    getServer()
                            .getPluginManager()
                            .registerEvents(
                                    new AchievementRewardListener(achievementRewardService), this);
                    achievementGui =
                            new AchievementGui(this, achievementRewardService, currencyScale);
                    AchievementRewardCommand achievementCmd =
                            new AchievementRewardCommand(
                                    achievementRewardService, currencyScale, achievementGui);
                    var achievementsCommand = getCommand("achievements");
                    if (achievementsCommand != null) {
                        achievementsCommand.setExecutor(achievementCmd);
                        achievementsCommand.setTabCompleter(achievementCmd);
                    } else {
                        getLogger().severe("plugin.yml missing command achievements");
                    }
                    getLogger()
                            .info(
                                    "Achievement rewards enabled coverAll="
                                            + achievementConfig.coverAll()
                                            + " overrides="
                                            + achievementConfig.rewardsByAdvancement().size());
                    for (Player online : getServer().getOnlinePlayers()) {
                        achievementRewardService.syncCompletedRewards(online);
                    }
                }
            }

            if (getConfig().getBoolean("phase-a-auto-verify", false)) {
                getServer()
                        .getPluginManager()
                        .registerEvents(
                                new PhaseAAutoVerifyListener(
                                        this,
                                        true,
                                        () -> {
                                            Player p = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
                                            if (p == null) {
                                                return;
                                            }
                                            CommandSender console = Bukkit.getConsoleSender();
                                            grantReward(console, p, new String[] {"reward", "phase-a-" + System.currentTimeMillis()});
                                            claimFirst(console, p, new String[] {"claim"});
                                        },
                                        () -> {
                                            Player p = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
                                            if (p == null) {
                                                return;
                                            }
                                            CommandSender console = Bukkit.getConsoleSender();
                                            grantReward(
                                                    console,
                                                    p,
                                                    new String[] {
                                                        "reward", "phase-a-nosave-" + System.currentTimeMillis()
                                                    });
                                            claimFirst(console, p, new String[] {"claim", "nosave"});
                                        }),
                                this);
                getLogger().info("Phase A auto-verify armed (runs once on next join)");
            }

            if (getConfig().getBoolean("companion-hud-enabled", true)) {
                boolean sidebarEnabled = getConfig().getBoolean("companion-sidebar-enabled", false);
                companionHudPublisher =
                        new CompanionHudPublisher(
                                this,
                                registeredCurrencyService,
                                controlContext,
                                currencyId,
                                sidebarEnabled,
                                currencyScale);
                if (registeredCurrencyService instanceof CurrencyCore currencyCore) {
                    currencyCore.addCommitListener(
                            playerId ->
                                    Bukkit.getScheduler()
                                            .runTask(
                                                    this,
                                                    () -> {
                                                        CompanionHudPublisher hud = companionHudPublisher;
                                                        if (hud != null) {
                                                            hud.refresh(playerId);
                                                        }
                                                    }));
                }
                long hudInterval = getConfig().getLong("companion-hud-interval-ticks", 5L);
                companionHudPublisher.start(hudInterval);
                hudGui = new HudGui(this, companionHudPublisher);
                HudCommand hudCmd = new HudCommand(companionHudPublisher, hudGui);
                var hudCommand = getCommand("hud");
                if (hudCommand != null) {
                    hudCommand.setExecutor(hudCmd);
                } else {
                    getLogger().severe("plugin.yml missing command hud");
                }
                getLogger()
                        .info(
                                "Companion HUD publisher enabled intervalTicks="
                                        + hudInterval
                                        + " sidebar="
                                        + sidebarEnabled);
                getServer()
                        .getPluginManager()
                        .registerEvents(
                                new EquipEnchantPanelListener(this, companionHudPublisher), this);
            }
            getServer()
                    .getPluginManager()
                    .registerEvents(new DamageNumberListener(this, companionHudPublisher), this);

            coordinateShareBridge = new CoordinateShareBridge(this);
            coordinateShareBridge.start();
            coordsGui = new CoordsGui(this, coordinateShareBridge);
            CoordsCommand coordsCmd = new CoordsCommand(coordinateShareBridge, coordsGui);
            var coordsCommand = getCommand("coords");
            if (coordsCommand != null) {
                coordsCommand.setExecutor(coordsCmd);
                coordsCommand.setTabCompleter(coordsCmd);
            } else {
                getLogger().severe("plugin.yml missing command coords");
            }
            if (getConfig().getBoolean("server-day-enabled", true)) {
                serverDayService =
                        new ServerDayService(
                                core.serverDay(), Clock.systemUTC(), getLogger());
                serverDayTicker = new ServerDayTicker(serverDayService);
                serverDayTicker.start(this);
                registeredServerDayQuery =
                        new ServerDayQuery() {
                            @Override
                            public int currentDay() {
                                return serverDayService.cachedOrLoad().currentDay();
                            }

                            @Override
                            public int difficultyPercent() {
                                return serverDayService.cachedOrLoad().difficultyPercent();
                            }

                            @Override
                            public int percentPerDay() {
                                return dev.fugu.core.difficulty.ServerDayCore.PCT_PER_DAY;
                            }
                        };
                ServerDayQueryRegistrar.register(this, registeredServerDayQuery);
                mobDayCap = MobDayCap.fromConfig(getConfig());
                difficultyGui = new DifficultyGui(this, serverDayService, mobDayCap);
                DifficultyCommand difficultyCmd =
                        new DifficultyCommand(serverDayService, difficultyGui, mobDayCap);
                var difficultyCommand = getCommand("difficulty");
                if (difficultyCommand != null) {
                    difficultyCommand.setExecutor(difficultyCmd);
                    difficultyCommand.setTabCompleter(difficultyCmd);
                } else {
                    getLogger().severe("plugin.yml missing command difficulty");
                }
            }
            if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
                boolean coordsOk = new FuguCoordsExpansion(coordinateShareBridge).register();
                getLogger().info("PlaceholderAPI expansion fugucoords registered=" + coordsOk);
                if (serverDayService != null) {
                    boolean dayOk = new FuguDifficultyExpansion(serverDayService).register();
                    getLogger().info("PlaceholderAPI expansion fugu (server_day) registered=" + dayOk);
                }
            }

            getServer()
                    .getPluginManager()
                    .registerEvents(
                            new CoreMenusListener(
                                    economyMenuGui,
                                    dailyChallengeGui,
                                    dailyChallengeCommand,
                                    hudGui,
                                    companionHudPublisher,
                                    difficultyGui,
                                    achievementGui,
                                    coordsGui,
                                    coordinateShareBridge),
                            this);

            getLogger()
                    .info(
                            "FuguCore enabled db="
                                    + db
                                    + " state="
                                    + adopted.localState()
                                    + " deployment="
                                    + deploymentId
                                    + " epoch="
                                    + epoch
                                    + " companionRequired="
                                    + companionRequired
                                    + " currencyScale="
                                    + currencyScale);
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "FuguCore failed to start", ex);
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private boolean enforceVaultExclusive() {
        boolean exclusive = getConfig().getBoolean("vault-exclusive", true);
        int foreign = 0;
        for (RegisteredServiceProvider<Economy> rsp :
                Bukkit.getServicesManager().getRegistrations(Economy.class)) {
            if (rsp.getPlugin() != this) {
                foreign++;
                getLogger()
                        .warning(
                                "Foreign Vault Economy provider: "
                                        + rsp.getProvider().getName()
                                        + " from "
                                        + rsp.getPlugin().getName());
            }
        }
        if (foreign > 0 && exclusive) {
            getLogger().severe("vault-exclusive=true and foreign Economy present — disabling FuguCore");
            getServer().getPluginManager().disablePlugin(this);
            return false;
        }
        return true;
    }

    @Override
    public void onDisable() {
        CompanionFovServices.uninstall(this);
        if (companionHudPublisher != null) {
            companionHudPublisher.stop();
            companionHudPublisher = null;
        }
        if (coordinateShareBridge != null) {
            coordinateShareBridge.stop();
            coordinateShareBridge = null;
        }
        if (onlineBonusListener != null) {
            onlineBonusListener.stopTicker();
            onlineBonusListener = null;
        }
        onlineBonusService = null;
        if (serverDayTicker != null) {
            serverDayTicker.stop();
            serverDayTicker = null;
        }
        ServerDayQueryRegistrar.unregister(this, registeredServerDayQuery);
        registeredServerDayQuery = null;
        serverDayService = null;
        if (dailyChallengeService != null) {
            DailyChallengeProgressServiceRegistrar.unregister(this, registeredDailyProgress);
            registeredDailyProgress = null;
            dailyChallengeService.stopFlush();
            dailyChallengeService = null;
        }
        achievementRewardService = null;
        payGui = null;
        payService = null;
        mobDayCap = null;
        if (hubPanelProvider != null) {
            getServer().getServicesManager().unregister(HubPanelProvider.class, hubPanelProvider);
            hubPanelProvider = null;
        }
        if (packCoordinator != null) {
            Bukkit.getServicesManager().unregister(ResourcePackCoordinator.class, packCoordinator);
            packCoordinator = null;
        }
        mailboxFormatter = null;
        MailboxPendingQueryRegistrar.unregister(this, registeredMailboxPendingQuery);
        registeredMailboxPendingQuery = null;
        if (mailboxCounts != null) {
            mailboxCounts.stop();
            mailboxCounts = null;
        }
        ControlPlaneServiceRegistrar.unregister(this, registeredControlPlane);
        registeredControlPlane = null;
        OperationServiceRegistrar.unregister(this, registeredOperationService);
        registeredOperationService = null;
        PriceOracleServiceRegistrar.unregister(this, registeredPriceOracle);
        registeredPriceOracle = null;
        JobsDailyIncomeServiceRegistrar.unregister(this, registeredJobsDailyIncome);
        registeredJobsDailyIncome = null;
        TraderStateServiceRegistrar.unregister(this, registeredTraderState);
        registeredTraderState = null;
        ItemHoldingsServiceRegistrar.unregister(this, registeredItemHoldings);
        registeredItemHoldings = null;
        ItemTradeLogServiceRegistrar.unregister(this, registeredItemTradeLog);
        registeredItemTradeLog = null;
        CashTopServiceRegistrar.unregister(this, registeredCashTop);
        registeredCashTop = null;
        AnonymousAggregateServiceRegistrar.unregister(this, registeredAnonymousAggregates);
        registeredAnonymousAggregates = null;
        CurrencyServiceRegistrar.unregister(this, registeredCurrencyService);
        registeredCurrencyService = null;
        FuguVaultEconomyRegistrar.unregister(this, registeredVaultEconomy);
        registeredVaultEconomy = null;
        if (core != null) {
            try {
                core.close();
            } catch (Exception ex) {
                getLogger().log(Level.WARNING, "FuguCore close failed", ex);
            }
            core = null;
        }
    }

    @Override
    public boolean onCommand(
            @NotNull CommandSender sender,
            @NotNull Command command,
            @NotNull String label,
            @NotNull String[] args) {
        if (!command.getName().equalsIgnoreCase("fugu")) {
            return false;
        }
        if (core == null || controlContext == null) {
            sender.sendMessage("ただいま起動中です。少し待ってからもう一度お試しください。");
            return true;
        }
        if (args.length == 0) {
            if (sender instanceof Player player && economyMenuGui != null) {
                economyMenuGui.open(player);
                return true;
            }
            sender.sendMessage(COMMAND_USAGE);
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("help")) {
            sender.sendMessage(COMMAND_USAGE);
            return true;
        }
        if (!economyActive
                && !sub.equals("status")
                && !sub.equals("selftest")
                && !sub.equals("packs")) {
            sender.sendMessage(JoinNotices.MAINTENANCE);
            return true;
        }
        boolean admin = sender.hasPermission("fugu.admin") || sender.isOp();
        return switch (sub) {
            case "status" -> {
                ControlPlaneService.StatusResult status = core.controlPlane().status();
                RegisteredServiceProvider<CurrencyService> currencyRsp =
                        Bukkit.getServicesManager().getRegistration(CurrencyService.class);
                sender.sendMessage(
                        "state="
                                + status.localState()
                                + " deployment="
                                + controlContext.deploymentId().value()
                                + " epoch="
                                + controlContext.controlEpoch()
                                + " economyActive="
                                + economyActive
                                + " currencyService="
                                + (currencyRsp != null ? currencyRsp.getPlugin().getName() : "none"));
                yield true;
            }
            case "selftest" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                Path world = getServer().getWorldContainer().toPath().resolve("world");
                boolean modern = PlayerdataPaths.isModernLayout(world);
                sender.sendMessage(
                        "selftest modernLayout="
                                + modern
                                + " playersDir="
                                + world.resolve("players")
                                + " pathExample="
                                + PlayerdataPaths.resolve(
                                        world, UUID.fromString("7f6ea1ec-386e-3cbd-a126-cc5c3d13273f")));
                yield true;
            }
            case "balance" -> {
                if (!sender.hasPermission("fugu.balance") && !admin) {
                    sender.sendMessage("permission fugu.balance が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> {
                    BigDecimal major = vaultEconomy.getBalance(toPlayerId(player), controlContext);
                    sender.sendMessage(
                            player.getName() + " の残高=" + formatMajor(major) + " " + currencyId.value());
                });
            }
            case "reward" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> grantReward(sender, player, args));
            }
            case "asyncreward" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> asyncRewardProbe(sender, player, args));
            }
            case "hold" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> holdProbe(sender, player, args));
            }
            case "capture" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> settleHoldProbe(sender, player, args, true));
            }
            case "release" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> settleHoldProbe(sender, player, args, false));
            }
            case "transfer" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> transferProbe(sender, player, args));
            }
            case "holds" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> listHoldsProbe(sender, player));
            }
            case "mailbox" -> requirePlayer(sender, player -> listMailbox(sender, player, args));
            case "claim" -> requirePlayer(sender, player -> claimFirst(sender, player, args));
            case "packs" -> listPacks(sender, args);
            case "vault" -> {
                if (!admin) {
                    sender.sendMessage("permission fugu.admin が必要");
                    yield true;
                }
                yield requirePlayer(sender, player -> vaultProbe(sender, player));
            }
            default -> {
                sender.sendMessage("不明なサブコマンド。 " + COMMAND_USAGE);
                yield true;
            }
        };
    }

    private void asyncRewardProbe(CommandSender sender, Player player, String[] args) {
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        if (rsp == null) {
            sender.sendMessage("asyncreward: CurrencyService not registered");
            return;
        }
        String amountText = args.length >= 2 ? args[1] : "1.00";
        final long minor;
        try {
            minor = VaultAmountConverter.fromDoubleExact(Double.parseDouble(amountText), currencyScale);
        } catch (RuntimeException ex) {
            sender.sendMessage("asyncreward: invalid amount '" + amountText + "' (" + ex.getMessage() + ")");
            return;
        }
        if (minor <= 0) {
            sender.sendMessage("asyncreward: amount must be positive");
            return;
        }
        PlayerId playerId = toPlayerId(player);
        BigDecimal before = vaultEconomy.getBalance(playerId, controlContext);
        IdempotencyKey key =
                new IdempotencyKey("s5-2-probe-" + player.getUniqueId() + "-" + System.currentTimeMillis());
        CurrencyService.PostingRequest request =
                new CurrencyService.PostingRequest(
                        key,
                        playerId,
                        new AccountId("unused:sink"),
                        Money.ofMinor(currencyId, minor),
                        controlContext,
                        "s5_2_probe");
        sender.sendMessage("asyncreward submitted minor=" + minor + " before=" + before.toPlainString());
        rsp.getProvider()
                .postSourceRewardAsync(request)
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                this,
                                                () -> reportTradeResult(
                                                        sender,
                                                        player,
                                                        "asyncreward",
                                                        result,
                                                        error,
                                                        "system",
                                                        player.getName(),
                                                        minor)));
    }

    private void holdProbe(CommandSender sender, Player player, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("使い方: /fugu hold <売り手プレイヤー名> <金額>");
            return;
        }
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        if (rsp == null) {
            sender.sendMessage("hold: CurrencyService が無い（FuguCore 未起動？）");
            return;
        }
        Player seller = resolveOnlinePlayer(args[1]);
        if (seller == null) {
            sender.sendMessage("hold: 売り手がオンラインでない: " + args[1]);
            return;
        }
        if (seller.getUniqueId().equals(player.getUniqueId())) {
            sender.sendMessage("hold: 自分自身には hold できない");
            return;
        }
        final long minor;
        try {
            minor = VaultAmountConverter.fromDoubleExact(Double.parseDouble(args[2]), currencyScale);
        } catch (RuntimeException ex) {
            sender.sendMessage("hold: 金額が不正: " + args[2]);
            return;
        }
        if (minor <= 0) {
            sender.sendMessage("hold: 金額は正の数が必要");
            return;
        }
        PlayerId buyerId = toPlayerId(player);
        BigDecimal before = vaultEconomy.getBalance(buyerId, controlContext);
        String sellerName = seller.getName();
        IdempotencyKey key =
                new IdempotencyKey("s6-0-hold-" + player.getUniqueId() + "-" + System.currentTimeMillis());
        sender.sendMessage(
                "hold 送信: "
                        + player.getName()
                        + " → (預かり) → "
                        + sellerName
                        + " 金額="
                        + formatMinor(minor)
                        + " いまの残高="
                        + formatMajor(before));
        rsp.getProvider()
                .holdFundsAsync(
                        new CurrencyService.HoldRequest(
                                key,
                                buyerId,
                                toPlayerId(seller),
                                Money.ofMinor(currencyId, minor),
                                controlContext,
                                "s6_0_probe"))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                this,
                                                () -> {
                                                    if (error == null
                                                            && result != null
                                                            && result.errorCode() == FuguErrorCode.OK
                                                            && result.operationId().isPresent()) {
                                                        pendingHolds.put(
                                                                player.getUniqueId(),
                                                                new PendingHold(
                                                                        result.operationId().get(),
                                                                        sellerName,
                                                                        minor));
                                                    }
                                                    reportTradeResult(
                                                            sender,
                                                            player,
                                                            "hold",
                                                            result,
                                                            error,
                                                            player.getName(),
                                                            sellerName,
                                                            minor);
                                                }));
    }

    private void settleHoldProbe(CommandSender sender, Player player, String[] args, boolean capture) {
        String label = capture ? "capture" : "release";
        String verb = capture ? "確定（売り手へ渡す）" : "取消（自分へ戻す）";
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        if (rsp == null) {
            sender.sendMessage(label + ": CurrencyService が無い");
            return;
        }

        ResolvedHold resolved = resolveHoldForSettle(sender, player, args, rsp.getProvider());
        if (resolved == null) {
            return;
        }

        IdempotencyKey key =
                new IdempotencyKey(
                        "s6-0-" + label + "-" + player.getUniqueId() + "-" + System.currentTimeMillis());
        sender.sendMessage(
                label
                        + " 送信 ("
                        + verb
                        + "): 相手="
                        + resolved.sellerName()
                        + " 金額="
                        + formatMinor(resolved.amountMinor()));
        var future =
                capture
                        ? rsp.getProvider()
                                .captureHoldAsync(
                                        new CurrencyService.CaptureRequest(
                                                key, resolved.operationId(), controlContext))
                        : rsp.getProvider()
                                .releaseHoldAsync(
                                        new CurrencyService.ReleaseRequest(
                                                key, resolved.operationId(), controlContext));
        future.whenComplete(
                (result, error) ->
                        Bukkit.getScheduler()
                                .runTask(
                                        this,
                                        () -> {
                                            if (error == null
                                                    && result != null
                                                    && result.errorCode() == FuguErrorCode.OK) {
                                                pendingHolds.remove(player.getUniqueId());
                                            }
                                            reportTradeResult(
                                                    sender,
                                                    player,
                                                    label,
                                                    result,
                                                    error,
                                                    player.getName(),
                                                    resolved.sellerName(),
                                                    resolved.amountMinor());
                                        }));
    }

    private ResolvedHold resolveHoldForSettle(
            CommandSender sender, Player player, String[] args, CurrencyService currency) {
        // /fugu capture|release
        // /fugu capture|release <売り手名>
        if (args.length >= 2) {
            Player seller = resolveOnlinePlayer(args[1]);
            if (seller == null) {
                sender.sendMessage("相手プレイヤーがオンラインでない: " + args[1] + "（または /fugu holds）");
                return null;
            }
            PlayerId sellerId = toPlayerId(seller);
            List<CurrencyService.OpenHold> open =
                    currency.listOpenHolds(toPlayerId(player), controlContext);
            CurrencyService.OpenHold match =
                    open.stream()
                            .filter(h -> h.sellerId().equals(sellerId))
                            .findFirst()
                            .orElse(null);
            if (match == null) {
                sender.sendMessage(
                        player.getName()
                                + " → "
                                + seller.getName()
                                + " の未確定 hold が無い。/fugu holds で確認");
                return null;
            }
            return new ResolvedHold(
                    match.operationId(), seller.getName(), match.amount().amountMinor());
        }

        PendingHold pending = pendingHolds.get(player.getUniqueId());
        if (pending != null) {
            return new ResolvedHold(pending.operationId(), pending.sellerName(), pending.amountMinor());
        }

        List<CurrencyService.OpenHold> open =
                currency.listOpenHolds(toPlayerId(player), controlContext);
        if (open.isEmpty()) {
            sender.sendMessage("未確定の hold が無い。先に /fugu hold <売り手> <金額>");
            return null;
        }
        if (open.size() == 1) {
            CurrencyService.OpenHold only = open.get(0);
            return new ResolvedHold(
                    only.operationId(),
                    displayName(only.sellerId()),
                    only.amount().amountMinor());
        }
        sender.sendMessage("未確定 hold が複数ある。/fugu capture <売り手名> か /fugu holds");
        for (CurrencyService.OpenHold h : open) {
            sender.sendMessage(
                    " - 相手="
                            + displayName(h.sellerId())
                            + " 金額="
                            + formatMinor(h.amount().amountMinor()));
        }
        return null;
    }

    private void listHoldsProbe(CommandSender sender, Player player) {
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        if (rsp == null) {
            sender.sendMessage("holds: CurrencyService が無い");
            return;
        }
        List<CurrencyService.OpenHold> open =
                rsp.getProvider().listOpenHolds(toPlayerId(player), controlContext);
        if (open.isEmpty()) {
            sender.sendMessage(player.getName() + " の未確定 hold: なし");
            return;
        }
        sender.sendMessage(player.getName() + " の未確定 hold (" + open.size() + "件):");
        for (CurrencyService.OpenHold h : open) {
            sender.sendMessage(
                    " - 相手="
                            + displayName(h.sellerId())
                            + " 金額="
                            + formatMinor(h.amount().amountMinor())
                            + " 理由="
                            + (h.reason() == null || h.reason().isBlank() ? "-" : h.reason())
                            + " → /fugu capture "
                            + displayName(h.sellerId())
                            + " または /fugu release "
                            + displayName(h.sellerId()));
        }
    }

    private void transferProbe(CommandSender sender, Player player, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("使い方: /fugu transfer <相手プレイヤー名> <金額>");
            return;
        }
        RegisteredServiceProvider<CurrencyService> rsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        if (rsp == null) {
            sender.sendMessage("transfer: CurrencyService が無い");
            return;
        }
        Player to = resolveOnlinePlayer(args[1]);
        if (to == null) {
            sender.sendMessage("transfer: 相手がオンラインでない: " + args[1]);
            return;
        }
        if (to.getUniqueId().equals(player.getUniqueId())) {
            sender.sendMessage("transfer: 自分自身には送れない");
            return;
        }
        final long minor;
        try {
            minor = VaultAmountConverter.fromDoubleExact(Double.parseDouble(args[2]), currencyScale);
        } catch (RuntimeException ex) {
            sender.sendMessage("transfer: 金額が不正: " + args[2]);
            return;
        }
        if (minor <= 0) {
            sender.sendMessage("transfer: 金額は正の数が必要");
            return;
        }
        PlayerId fromId = toPlayerId(player);
        BigDecimal before = vaultEconomy.getBalance(fromId, controlContext);
        String toName = to.getName();
        IdempotencyKey key =
                new IdempotencyKey("s6-0-xfer-" + player.getUniqueId() + "-" + System.currentTimeMillis());
        sender.sendMessage(
                "transfer 送信: "
                        + player.getName()
                        + " → "
                        + toName
                        + " 金額="
                        + formatMinor(minor)
                        + " いまの残高="
                        + formatMajor(before));
        rsp.getProvider()
                .transferAsync(
                        new CurrencyService.TransferRequest(
                                key,
                                fromId,
                                toPlayerId(to),
                                Money.ofMinor(currencyId, minor),
                                controlContext,
                                "s6_0_probe"))
                .whenComplete(
                        (result, error) ->
                                Bukkit.getScheduler()
                                        .runTask(
                                                this,
                                                () -> reportTradeResult(
                                                        sender,
                                                        player,
                                                        "transfer",
                                                        result,
                                                        error,
                                                        player.getName(),
                                                        toName,
                                                        minor)));
    }

    private void reportTradeResult(
            CommandSender sender,
            Player player,
            String label,
            CurrencyService.PostingResult result,
            Throwable error,
            String fromName,
            String toName,
            long amountMinor) {
        if (error != null) {
            sender.sendMessage(label + " 失敗: " + error.getMessage());
            getLogger().log(Level.WARNING, label + " failed", error);
            return;
        }
        if (result.errorCode() != FuguErrorCode.OK) {
            sender.sendMessage(label + " 失敗: " + friendlyError(result.errorCode()));
            return;
        }
        BigDecimal after = vaultEconomy.getBalance(toPlayerId(player), controlContext);
        String statusJa =
                result.status()
                        .map(
                                s ->
                                        switch (s) {
                                            case HELD -> "預かり中";
                                            case COMMITTED -> "完了";
                                            case RELEASED -> "取消し済み";
                                            default -> s.name();
                                        })
                        .orElse("?");
        String nextHint =
                switch (label) {
                    case "hold" -> "次: /fugu capture で " + toName + " に渡す / /fugu release で戻す";
                    case "capture" -> toName + " に " + formatMinor(amountMinor) + " 渡した";
                    case "release" -> fromName + " に " + formatMinor(amountMinor) + " 戻した";
                    case "transfer" -> fromName + " → " + toName + " " + formatMinor(amountMinor);
                    default -> "";
                };
        sender.sendMessage(
                label
                        + " OK "
                        + fromName
                        + "→"
                        + toName
                        + " "
                        + formatMinor(amountMinor)
                        + " 状態="
                        + statusJa
                        + (result.replay() ? " (再送)" : "")
                        + " "
                        + fromName
                        + "残高="
                        + formatMajor(after));
        if (!nextHint.isEmpty()) {
            sender.sendMessage(nextHint);
        }
        getLogger()
                .info(
                        label
                                + " ok from="
                                + fromName
                                + " to="
                                + toName
                                + " amount="
                                + formatMinor(amountMinor)
                                + " status="
                                + result.status().map(Enum::name).orElse("none")
                                + " operation="
                                + result.operationId().map(OperationId::value).orElse("none"));
    }

    private static String friendlyError(FuguErrorCode code) {
        return switch (code) {
            case VALIDATION_FAILED -> "残高不足か、すでに確定/取消済み";
            case NOT_FOUND -> "対象の hold が無い";
            case IDEMPOTENCY_CONFLICT -> "同じキーで中身が違う";
            case STALE_CONTROL_EPOCH -> "制御 epoch 不一致（再起動後？）";
            case QUEUE_FULL, CORE_BACKPRESSURE -> "混雑中。少し待って再試行";
            default -> code.name();
        };
    }

    private Player resolveOnlinePlayer(String name) {
        Player exact = Bukkit.getPlayerExact(name);
        if (exact != null) {
            return exact;
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getName().equalsIgnoreCase(name)) {
                return online;
            }
        }
        return null;
    }

    private String displayName(PlayerId playerId) {
        try {
            UUID uuid = UUID.fromString(playerId.value());
            Player online = Bukkit.getPlayer(uuid);
            if (online != null) {
                return online.getName();
            }
            var offline = Bukkit.getOfflinePlayer(uuid);
            String name = offline.getName();
            return name != null ? name : playerId.value();
        } catch (IllegalArgumentException ex) {
            return playerId.value();
        }
    }

    private String formatMinor(long minor) {
        return formatMajor(VaultAmountConverter.toMajorExact(minor, currencyScale));
    }

    private static String formatMajor(BigDecimal major) {
        return major.stripTrailingZeros().toPlainString();
    }

    private record ResolvedHold(OperationId operationId, String sellerName, long amountMinor) {}

    private void vaultProbe(CommandSender sender, Player player) {
        RegisteredServiceProvider<Economy> rsp =
                Bukkit.getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            sender.sendMessage("vault: no Economy provider registered");
            return;
        }
        Economy economy = rsp.getProvider();
        double bal = economy.getBalance(player);
        EconomyResponse deposit = economy.depositPlayer(player, 1.0d);
        sender.sendMessage(
                "vault provider="
                        + economy.getName()
                        + " plugin="
                        + rsp.getPlugin().getName()
                        + " balance="
                        + bal
                        + " depositSyncSuccess="
                        + deposit.transactionSuccess()
                        + " depositError="
                        + deposit.errorMessage);
    }

    private void grantReward(CommandSender sender, Player player, String[] args) {
        String key = args.length >= 2 ? args[1] : ("s3-reward-" + player.getUniqueId());
        RewardDefinition def =
                new RewardDefinition(
                        "s3_login_bonus",
                        1,
                        currencyId.value(),
                        rewardAmountMinor,
                        "item",
                        rewardItemPayload);
        OperationService.OperationResult result =
                rewardGrantService.grant(
                        new IdempotencyKey(key), toPlayerId(player), def, controlContext);
        if (!result.errorCode().isOk()) {
            sender.sendMessage("reward failed: " + result.errorCode());
            return;
        }
        sender.sendMessage(
                "reward ok replay="
                        + result.replay()
                        + " entitlement="
                        + result.entitlementId().orElse("none")
                        + " key="
                        + key);
        if (mailboxCounts != null) {
            mailboxCounts.invalidate(player.getUniqueId());
        }
    }

    private boolean listPacks(CommandSender sender, String[] args) {
        CoreResourcePackCoordinator coordinator = packCoordinator;
        if (coordinator == null) {
            sender.sendMessage("リソースパックの管理はまだ準備できていません。");
            return true;
        }
        boolean reapply =
                args.length >= 2
                        && ("apply".equalsIgnoreCase(args[1])
                                || "reload".equalsIgnoreCase(args[1]));
        if (reapply) {
            if (!(sender instanceof Player player)) {
                sender.sendMessage("プレイヤーのみ実行できます。");
                return true;
            }
            coordinator.applyTo(player);
            for (String line : coordinator.describe(player)) {
                player.sendMessage(line);
            }
            return true;
        }
        if (sender instanceof Player player) {
            for (String line : coordinator.describe(player)) {
                player.sendMessage(line);
            }
            return true;
        }
        List<PackEntry> registered = coordinator.registered();
        if (registered.isEmpty()) {
            sender.sendMessage("登録されたリソースパックはありません。");
            return true;
        }
        sender.sendMessage("=== リソースパック（" + registered.size() + " 件）===");
        for (PackEntry entry : registered) {
            sender.sendMessage(
                    entry.describe()
                            + " publicUrl="
                            + (entry.publicUrl().isBlank() ? "-" : entry.publicUrl())
                            + " lanUrl="
                            + (entry.lanUrl().isBlank() ? "-" : entry.lanUrl())
                            + " sha1="
                            + entry.sha1Hex());
        }
        return true;
    }

    public MailboxFormatter mailboxFormatter() {
        if (mailboxFormatter == null) {
            mailboxFormatter = new MailboxFormatter(currencyScale);
        }
        return mailboxFormatter;
    }

    private void listMailbox(CommandSender sender, Player player, String[] args) {
        boolean raw = args.length >= 2 && "raw".equalsIgnoreCase(args[1]);
        if (raw && !ClaimNosaveGate.isAdmin(sender)) {
            sender.sendMessage(ClaimNosaveGate.OP_ONLY_MESSAGE);
            return;
        }
        List<EntitlementService.MailboxEntry> entries =
                mailbox.listAvailable(toPlayerId(player), controlContext);
        if (raw) {
            if (entries.isEmpty()) {
                sender.sendMessage("mailbox empty (AVAILABLE)");
                return;
            }
            for (EntitlementService.MailboxEntry entry : entries) {
                sender.sendMessage(
                        entry.entitlementId().value()
                                + " type="
                                + entry.entitlementType()
                                + " payload="
                                + entry.payloadJson());
            }
            return;
        }
        for (String line : mailboxFormatter().mailboxLines(entries)) {
            sender.sendMessage(line);
        }
    }

    private enum ClaimStep {
        EMPTY,
        OK,
        STOP
    }

    private record ClaimOneOutcome(ClaimStep step, boolean inventoryFull, String failureMessage) {
        static ClaimOneOutcome ok() {
            return new ClaimOneOutcome(ClaimStep.OK, false, "");
        }

        static ClaimOneOutcome empty() {
            return new ClaimOneOutcome(ClaimStep.EMPTY, false, "");
        }

        static ClaimOneOutcome stopped(boolean inventoryFull, String failureMessage) {
            return new ClaimOneOutcome(
                    ClaimStep.STOP,
                    inventoryFull,
                    failureMessage == null ? "" : failureMessage);
        }
    }

    /**
     * Executes the safe mailbox batch claim (up to 64 entries) for the Companion inline panel
     * without emitting chat messages.
     */
    public CoreHubPanelProvider.ClaimBatchOutcome claimAllFromPanel(Player player) {
        return runClaimBatch(null, player);
    }

    private void claimFirst(CommandSender sender, Player player, String[] args) {
        if (!ClaimNosaveGate.authorizeClaim(sender, args)) {
            return;
        }
        boolean forceNosave = ClaimNosaveGate.isForceNosave(args);
        if (forceNosave) {
            if (claimOne(sender, player, true, null).step() == ClaimStep.EMPTY) {
                sender.sendMessage("mailbox empty");
            }
            if (mailboxCounts != null) {
                mailboxCounts.invalidate(player.getUniqueId());
            }
            return;
        }
        CoreHubPanelProvider.ClaimBatchOutcome outcome = runClaimBatch(sender, player);
        if (outcome.claimed() == 0 && outcome.empty()) {
            sender.sendMessage(MailboxFormatter.CLAIM_EMPTY);
        }
    }

    private CoreHubPanelProvider.ClaimBatchOutcome runClaimBatch(
            @Nullable CommandSender sender, Player player) {
        if (core == null || controlContext == null || mailbox == null || saveBarrier == null) {
            return new CoreHubPanelProvider.ClaimBatchOutcome(
                    0, List.of(), false, false, JoinNotices.MAINTENANCE);
        }
        List<String> summaries = new ArrayList<>();
        int claimed = 0;
        ClaimOneOutcome last = ClaimOneOutcome.empty();
        for (int i = 0; i < 64; i++) {
            last = claimOne(sender, player, false, summaries);
            if (last.step() != ClaimStep.OK) {
                break;
            }
            claimed++;
        }
        if (claimed > 0) {
            int left = mailbox.listAvailable(toPlayerId(player), controlContext).size();
            if (sender != null) {
                for (String line : mailboxFormatter().claimLines(claimed, left, summaries)) {
                    sender.sendMessage(line);
                }
            }
            // Phase A gate (distribution/scripts/verify-phase-a-claim-path.ps1) greps the server log
            // for "claimStatus=CLAIMED" plus "saveObserved=true": keep this exact wording.
            getLogger()
                    .info(
                            "mailbox claim player="
                                    + player.getName()
                                    + " uuid="
                                    + player.getUniqueId()
                                    + " claimed="
                                    + claimed
                                    + " claimStatus=CLAIMED saveObserved=true remaining="
                                    + left);
        }
        if (mailboxCounts != null) {
            mailboxCounts.invalidate(player.getUniqueId());
        }
        return new CoreHubPanelProvider.ClaimBatchOutcome(
                claimed,
                List.copyOf(summaries),
                last.step() == ClaimStep.EMPTY,
                last.inventoryFull(),
                last.failureMessage());
    }

    private static void notifySender(@Nullable CommandSender sender, String message) {
        if (sender != null) {
            sender.sendMessage(message);
        }
    }

    private ClaimOneOutcome claimOne(
            @Nullable CommandSender sender,
            Player player,
            boolean forceNosave,
            List<String> summaries) {
        List<EntitlementService.MailboxEntry> entries =
                mailbox.listAvailable(toPlayerId(player), controlContext);
        if (entries.isEmpty()) {
            return ClaimOneOutcome.empty();
        }
        EntitlementService.MailboxEntry entry = entries.getFirst();
        EntitlementId entitlementId = entry.entitlementId();
        PlayerId playerId = toPlayerId(player);

        DeliveryService.ClaimResult started =
                core.delivery()
                        .startClaim(new DeliveryService.StartClaimRequest(playerId, entitlementId, controlContext));
        if (!started.errorCode().isOk()) {
            notifySender(sender, "郵便の受け取りを開始できませんでした。少し待ってから /fugu claim を試してください。");
            return ClaimOneOutcome.stopped(
                    false, "郵便の受け取りを開始できませんでした。少し待ってから再試行してください。");
        }

        var attemptId = started.claimAttemptId().orElseThrow();
        var claimMarker = new dev.fugu.paper.claim.ClaimAttemptMarker(this);

        if (!forceNosave && claimMarker.hasRecorded(player, attemptId.value())) {
            // BUG-109: Previous run already saved this item + attemptId to playerdata before crash.
            // Reconcile DB directly without adding the item a second time.
            DeliveryService.ClaimResult reconciled =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            playerId,
                                            entitlementId,
                                            attemptId,
                                            controlContext,
                                            true,
                                            true));
            boolean delivered = reconciled.claimStatus().orElse(null) == ClaimStatus.CLAIMED;
            writeClaimEvidence(reconciled, true, delivered, false);
            if (delivered && summaries != null) {
                summaries.add(mailboxFormatter().describe(entry));
            }
            return delivered
                    ? ClaimOneOutcome.ok()
                    : ClaimOneOutcome.stopped(false, "受け取りの整合性確定に失敗しました。");
        }

        if (forceNosave) {
            DeliveryService.ClaimResult quarantined =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            playerId,
                                            entitlementId,
                                            attemptId,
                                            controlContext,
                                            false,
                                            false));
            writeClaimEvidence(quarantined, false, false, true);
            // Phase A nosave evidence: this line must never look like a successful claim.
            getLogger()
                    .info(
                            "mailbox claim player="
                                    + player.getName()
                                    + " uuid="
                                    + player.getUniqueId()
                                    + " claimed=1 nosave=true saveObserved=false");
            notifySender(
                    sender,
                    "claim claimStatus="
                            + quarantined.claimStatus().orElse(null)
                            + " entitlementStatus="
                            + quarantined.entitlementStatus().orElse(null)
                            + " saveObserved=false physicalDelivered=false attempt="
                            + quarantined.claimAttemptId().map(id -> id.value()).orElse("?"));
            return ClaimOneOutcome.stopped(false, "");
        }

        try {
            var parsed = EntitlementItemPayload.parse(entry.payloadJson());
            if (parsed.isEmpty()) {
                String msg = "受け取れませんでした（内容を確認できません）。運営に連絡してください。";
                notifySender(sender, msg);
                core.delivery()
                        .completeClaim(
                                new DeliveryService.CompleteClaimRequest(
                                        playerId,
                                        entitlementId,
                                        attemptId,
                                        controlContext,
                                        false,
                                        false));
                return ClaimOneOutcome.stopped(false, msg);
            }

            var giftOpt = EntitlementItemPayload.toItemStack(parsed.get());
            if (giftOpt.isEmpty()) {
                String msg = "受け取れませんでした（このアイテムは現在受け取れません）。運営に連絡してください。";
                notifySender(sender, msg);
                core.delivery()
                        .completeClaim(
                                new DeliveryService.CompleteClaimRequest(
                                        playerId,
                                        entitlementId,
                                        attemptId,
                                        controlContext,
                                        false,
                                        false));
                return ClaimOneOutcome.stopped(false, msg);
            }
            ItemStack gift = giftOpt.get();
            notifySender(sender, "受け取り中: " + mailboxFormatter().describe(entry));
            ItemStack[] before = player.getInventory().getStorageContents();
            for (int i = 0; i < before.length; i++) {
                if (before[i] != null) {
                    before[i] = before[i].clone();
                }
            }
            var leftover = player.getInventory().addItem(gift);
            if (!leftover.isEmpty()) {
                // addItem may have added part of the stack. Roll the inventory back before
                // quarantining, otherwise a later claim after making space grants it again.
                player.getInventory().setStorageContents(before);
                notifySender(sender, "カバンがいっぱいです。空きを作ってから /fugu claim をやり直してください。");
                core.delivery()
                        .completeClaim(
                                new DeliveryService.CompleteClaimRequest(
                                        playerId,
                                        entitlementId,
                                        attemptId,
                                        controlContext,
                                        false,
                                        false));
                return ClaimOneOutcome.stopped(
                        true, "カバンがいっぱいです。空きを作ってから再度受け取ってください。");
            }

            claimMarker.record(player, attemptId.value());
            boolean saveObserved = saveBarrier.observeSave(player);
            if (!saveObserved) {
                player.getInventory().setStorageContents(before);
                claimMarker.remove(player, attemptId.value());
                try {
                    player.saveData();
                } catch (RuntimeException ignored) {
                    // Best-effort flush of rolled-back inventory.
                }
                DeliveryService.ClaimResult quarantined =
                        core.delivery()
                                .completeClaim(
                                        new DeliveryService.CompleteClaimRequest(
                                                playerId,
                                                entitlementId,
                                                attemptId,
                                                controlContext,
                                                false,
                                                false));
                writeClaimEvidence(quarantined, false, false, false);
                getLogger()
                        .info(
                                "mailbox claim player="
                                        + player.getName()
                                        + " uuid="
                                        + player.getUniqueId()
                                        + " claimed=0 claimStatus="
                                        + quarantined.claimStatus().orElse(null)
                                        + " saveObserved=false remaining=retry");
                notifySender(
                        sender,
                        "受け取りを確定できませんでした。カバンと接続を確認して /fugu claim をやり直してください。");
                return ClaimOneOutcome.stopped(
                        false, "受け取りを確定できませんでした。カバンと接続を確認して再試行してください。");
            }

            DeliveryService.ClaimResult result =
                    core.delivery()
                            .completeClaim(
                                    new DeliveryService.CompleteClaimRequest(
                                            playerId,
                                            entitlementId,
                                            attemptId,
                                            controlContext,
                                            true,
                                            true));
            if (!result.errorCode().isOk()
                    || result.claimStatus().orElse(null) != ClaimStatus.CLAIMED
                    || result.entitlementStatus().orElse(null) != EntitlementStatus.FULFILLED) {
                // BUG-134: Restore full inventory snapshot, clear marker, and persist rollback.
                // If saveData fails or crashes before flush, disk retains both item + attemptId
                // so restart reconciliation prevents duplication.
                player.getInventory().setStorageContents(before);
                claimMarker.remove(player, attemptId.value());
                try {
                    player.saveData();
                } catch (RuntimeException ex) {
                    getLogger()
                            .log(
                                    Level.WARNING,
                                    "claim rollback saveData failed attempt=" + attemptId.value(),
                                    ex);
                }
            }
            boolean delivered = result.claimStatus().orElse(null) == ClaimStatus.CLAIMED;
            writeClaimEvidence(result, true, delivered, false);
            if (delivered && summaries != null) {
                summaries.add(mailboxFormatter().describe(entry));
            }
            if (forceNosave || !delivered) {
                notifySender(
                        sender,
                        "受け取りを確定できませんでした。少し待ってから /fugu claim をやり直してください。");
                return ClaimOneOutcome.stopped(
                        false, "受け取りを確定できませんでした。少し待ってから再試行してください。");
            }
            return ClaimOneOutcome.ok();
        } catch (RuntimeException ex) {
            getLogger().log(Level.SEVERE, "claim delivery failed entitlement=" + entitlementId.value(), ex);
            try {
                core.delivery()
                        .completeClaim(
                                new DeliveryService.CompleteClaimRequest(
                                        playerId,
                                        entitlementId,
                                        attemptId,
                                        controlContext,
                                        false,
                                        false));
            } catch (RuntimeException nested) {
                getLogger().log(Level.SEVERE, "claim quarantine after failure also failed", nested);
            }
            notifySender(sender, "受け取りに失敗しました。もう一度 /fugu claim を試してください。");
            return ClaimOneOutcome.stopped(false, "受け取りに失敗しました。もう一度お試しください。");
        }
    }

    private void writeClaimEvidence(
            DeliveryService.ClaimResult result,
            boolean saveObserved,
            boolean physicalDelivered,
            boolean forceNosave) {
        if (claimEvidence == null) {
            return;
        }
        try {
            claimEvidence.write(
                    String.valueOf(result.claimStatus().orElse(null)),
                    String.valueOf(result.entitlementStatus().orElse(null)),
                    saveObserved,
                    physicalDelivered,
                    forceNosave,
                    result.claimAttemptId().map(id -> id.value()).orElse("?"));
        } catch (Exception ex) {
            getLogger().log(Level.WARNING, "claim evidence write failed", ex);
        }
    }

    private boolean requirePlayer(CommandSender sender, PlayerAction action) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("Player only.");
            return true;
        }
        action.run(player);
        return true;
    }

    private static PlayerId toPlayerId(Player player) {
        UUID id = player.getUniqueId();
        return new PlayerId(id.toString());
    }

    @FunctionalInterface
    private interface PlayerAction {
        void run(Player player);
    }

    public @Nullable FuguCore core() {
        return core;
    }

    public @Nullable ControlContext controlContext() {
        return controlContext;
    }

    public boolean isEconomyActive() {
        return economyActive;
    }

    public @Nullable EntitlementService entitlementService() {
        return core == null ? null : core.entitlements();
    }

    public @Nullable CoreResourcePackCoordinator packCoordinator() {
        return packCoordinator;
    }

    public int currencyScale() {
        return currencyScale;
    }

    public @Nullable CurrencyId currencyId() {
        return currencyId;
    }

    public @Nullable PayService payService() {
        return payService;
    }

    public @Nullable CompanionHudPublisher companionHudPublisher() {
        return companionHudPublisher;
    }

    public @Nullable CoordinateShareBridge coordinateShareBridge() {
        return coordinateShareBridge;
    }

    public @Nullable ServerDayService serverDayService() {
        return serverDayService;
    }

    public @Nullable MobDayCap mobDayCap() {
        return mobDayCap;
    }

    public @Nullable DailyChallengeService dailyChallengeService() {
        return dailyChallengeService;
    }
}
