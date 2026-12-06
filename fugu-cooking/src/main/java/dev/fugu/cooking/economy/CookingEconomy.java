package dev.fugu.cooking.economy;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.cooking.catalog.DishCatalog;
import dev.fugu.cooking.catalog.SeasoningType;
import dev.fugu.cooking.core.CookingConfig;
import dev.fugu.cooking.db.CookingDatabase;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.AccountId;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.contracts.state.CoreLocalState;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Core ledger bridge for FuguCooking:
 * <ul>
 *   <li>SINK charges ({@code postSinkChargeAsync}) for seasonings and iron skillet purchases</li>
 *   <li>SOURCE rewards ({@code postSourceRewardAsync}) with one-time idempotency keys for Dex milestones</li>
 * </ul>
 */
public final class CookingEconomy {
    public static final AccountId UNUSED_SINK = new AccountId("unused:sink");
    public static final String SINK_REASON = "cooking_shop";
    public static final String REWARD_REASON = "cooking_dex_milestone";

    public enum MilestoneTier {
        DEX_10("dex_10", 10, false),
        DEX_20("dex_20", 20, false),
        DEX_30("dex_30", 30, false),
        DEX_ALL_3STAR("dex_all_3star", 30, true);

        private final String id;
        private final int requiredDishes;
        private final boolean requiresAllThreeStar;

        MilestoneTier(String id, int requiredDishes, boolean requiresAllThreeStar) {
            this.id = id;
            this.requiredDishes = requiredDishes;
            this.requiresAllThreeStar = requiresAllThreeStar;
        }

        public String id() {
            return id;
        }

        public int requiredDishes() {
            return requiredDishes;
        }

        public boolean requiresAllThreeStar() {
            return requiresAllThreeStar;
        }

        public long rewardCoins(CookingConfig config) {
            return switch (this) {
                case DEX_10 -> config.milestone10Coins();
                case DEX_20 -> config.milestone20Coins();
                case DEX_30 -> config.milestone30Coins();
                case DEX_ALL_3STAR -> config.milestoneAll3StarCoins();
            };
        }
    }

    public record TxResult(boolean ok, boolean nsf, FuguErrorCode errorCode, String operationId) {
        public static TxResult ok(String operationId) {
            return new TxResult(true, false, FuguErrorCode.OK, operationId == null ? "" : operationId);
        }

        public static TxResult error(FuguErrorCode code) {
            FuguErrorCode c = code == null ? FuguErrorCode.INTERNAL : code;
            return new TxResult(false, c == FuguErrorCode.VALIDATION_FAILED, c, "");
        }
    }

    public interface LedgerGateway {
        Optional<CurrencyService> currencyService();

        Optional<ControlContext> activeControlContext();
    }

    public static final class BukkitLedgerGateway implements LedgerGateway {
        @Override
        public Optional<CurrencyService> currencyService() {
            RegisteredServiceProvider<CurrencyService> rsp =
                    Bukkit.getServicesManager().getRegistration(CurrencyService.class);
            return rsp == null ? Optional.empty() : Optional.of(rsp.getProvider());
        }

        @Override
        public Optional<ControlContext> activeControlContext() {
            RegisteredServiceProvider<ControlPlaneService> rsp =
                    Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
            if (rsp == null) {
                return Optional.empty();
            }
            ControlPlaneService.StatusResult status = rsp.getProvider().status();
            if (status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext().isEmpty()) {
                return Optional.empty();
            }
            return status.adoptedContext();
        }
    }

    private final CookingConfig config;
    private final CurrencyId currencyId;
    private final LedgerGateway gateway;

    public CookingEconomy(CookingConfig config) {
        this(config, new BukkitLedgerGateway());
    }

    public CookingEconomy(CookingConfig config, LedgerGateway gateway) {
        this.config = config == null ? CookingConfig.defaults() : config;
        this.currencyId = new CurrencyId(this.config.currencyId());
        this.gateway = Objects.requireNonNull(gateway, "gateway");
    }

    public CompletableFuture<TxResult> chargeSeasoningAsync(
            UUID playerUuid, SeasoningType seasoning, UUID operationNonce) {
        Objects.requireNonNull(seasoning, "seasoning");
        long coins = switch (seasoning) {
            case SECRET_DASHI -> config.secretDashiCoins();
            case SPECIAL_SPICE -> config.specialSpiceCoins();
            case GOLD_LEAF -> config.goldLeafCoins();
        };
        return chargeSinkAsync(playerUuid, "seasoning_" + seasoning.id(), coins, operationNonce);
    }

    public CompletableFuture<TxResult> chargeSkilletAsync(UUID playerUuid, UUID operationNonce) {
        return chargeSinkAsync(playerUuid, "iron_skillet", config.ironSkilletCoins(), operationNonce);
    }

    public CompletableFuture<TxResult> chargeSinkAsync(
            UUID playerUuid, String itemKey, long coins, UUID operationNonce) {
        if (coins <= 0L) {
            return CompletableFuture.completedFuture(TxResult.ok(""));
        }
        Optional<CurrencyService> currency = gateway.currencyService();
        Optional<ControlContext> ctx = gateway.activeControlContext();
        if (currency.isEmpty() || ctx.isEmpty() || playerUuid == null || operationNonce == null) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        long minor = config.toMinor(coins);
        IdempotencyKey idem = new IdempotencyKey("cook-sink-" + sanitizeKeyPart(itemKey) + "-" + operationNonce);
        CurrencyService.PostingRequest req = new CurrencyService.PostingRequest(
                idem,
                new PlayerId(playerUuid.toString()),
                UNUSED_SINK,
                Money.ofMinor(currencyId, minor),
                ctx.get(),
                SINK_REASON);
        return currency.get()
                .postSinkChargeAsync(req)
                .handle((res, err) -> err != null ? TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : mapPosting(res));
    }

    public CompletableFuture<TxResult> rewardMilestoneAsync(UUID playerUuid, MilestoneTier tier) {
        Objects.requireNonNull(tier, "tier");
        long coins = tier.rewardCoins(config);
        if (coins <= 0L) {
            return CompletableFuture.completedFuture(TxResult.ok(""));
        }
        Optional<CurrencyService> currency = gateway.currencyService();
        Optional<ControlContext> ctx = gateway.activeControlContext();
        if (currency.isEmpty() || ctx.isEmpty() || playerUuid == null) {
            return CompletableFuture.completedFuture(TxResult.error(FuguErrorCode.MAINTENANCE_REQUIRED));
        }
        long minor = config.toMinor(coins);
        IdempotencyKey idem = new IdempotencyKey("cook-milestone-" + tier.id() + "-" + playerUuid);
        CurrencyService.PostingRequest req = new CurrencyService.PostingRequest(
                idem,
                new PlayerId(playerUuid.toString()),
                UNUSED_SINK,
                Money.ofMinor(currencyId, minor),
                ctx.get(),
                REWARD_REASON);
        return currency.get()
                .postSourceRewardAsync(req)
                .handle((res, err) -> err != null ? TxResult.error(FuguErrorCode.COMMIT_UNKNOWN) : mapPosting(res));
    }

    /**
     * Evaluates standard Dex counts and grants any newly unlocked milestones exactly once.
     */
    public CompletableFuture<List<MilestoneTier>> checkAndClaimMilestonesAsync(
            UUID playerUuid, CookingDatabase db, long nowMs) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(db, "db");
        Set<String> standardIds = DishCatalog.allIds();
        int cookedCount;
        int threeStarCount;
        CookingDatabase.ProfileRow profile;
        try {
            cookedCount = db.countStandardDishesCooked(playerUuid, standardIds);
            threeStarCount = db.countStandardDishesThreeStar(playerUuid, standardIds);
            profile = db.getOrCreateProfile(playerUuid, nowMs);
        } catch (SQLException ex) {
            return CompletableFuture.completedFuture(List.of());
        }

        List<MilestoneTier> eligible = new ArrayList<>();
        for (MilestoneTier tier : MilestoneTier.values()) {
            if (profile.hasClaimedMilestone(tier.id())) {
                continue;
            }
            boolean reached = tier.requiresAllThreeStar()
                    ? threeStarCount >= tier.requiredDishes()
                    : cookedCount >= tier.requiredDishes();
            if (reached) {
                eligible.add(tier);
            }
        }
        if (eligible.isEmpty()) {
            return CompletableFuture.completedFuture(List.of());
        }

        CompletableFuture<List<MilestoneTier>> chain = CompletableFuture.completedFuture(new ArrayList<>());
        for (MilestoneTier tier : eligible) {
            chain = chain.thenCompose(claimed -> rewardMilestoneAsync(playerUuid, tier).thenApply(res -> {
                if (res.ok()) {
                    try {
                        String title = tier == MilestoneTier.DEX_ALL_3STAR ? config.all3StarTitle() : null;
                        db.markMilestoneClaimed(playerUuid, tier.id(), title, nowMs);
                        claimed.add(tier);
                    } catch (SQLException ignored) {
                    }
                }
                return claimed;
            }));
        }
        return chain.thenApply(List::copyOf);
    }

    private static TxResult mapPosting(CurrencyService.PostingResult res) {
        if (res == null) {
            return TxResult.error(FuguErrorCode.COMMIT_UNKNOWN);
        }
        if (res.errorCode() == FuguErrorCode.OK) {
            return TxResult.ok(res.operationId().map(id -> id.value()).orElse(""));
        }
        return TxResult.error(res.errorCode());
    }

    private static String sanitizeKeyPart(String raw) {
        if (raw == null || raw.isBlank()) {
            return "item";
        }
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length() && sb.length() < 32; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "item" : sb.toString();
    }
}
