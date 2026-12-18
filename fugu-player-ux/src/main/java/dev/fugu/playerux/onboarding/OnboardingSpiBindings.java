package dev.fugu.playerux.onboarding;

import dev.fugu.api.combat.CombatOnboardingQuerySpi;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.entitlement.MailboxPendingQuery;
import dev.fugu.api.onboarding.ChatSummaryProbe;
import dev.fugu.api.onboarding.JoinDigestGate;
import dev.fugu.api.onboarding.SignShopSalesProbe;
import dev.fugu.api.operation.OperationService;
import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.Money;
import dev.fugu.playerux.EconomyClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Production bindings from the onboarding ports to the shared SPIs:
 * {@code CombatOnboardingQuerySpi} (Lane S), {@code TraderStateService},
 * {@code OperationService} (reward, ControlContext via EconomyClient's active-economy
 * pattern), {@code MailboxPendingQuery}, {@code ChatSummaryProbe} and
 * {@code SignShopSalesProbe}. Every lookup fails closed when a provider is absent.
 */
public final class OnboardingSpiBindings {

    static final List<String> TRADER_IDS =
            List.of(
                    "weapons", "armor", "food", "potion", "ores", "magic", "blocks",
                    "blackmarket", "general");

    private final JavaPlugin plugin;
    private final EconomyClient economy;
    private final CurrencyId currencyId;
    private JoinDigestGate registeredGate;

    public OnboardingSpiBindings(JavaPlugin plugin, EconomyClient economy) {
        this.plugin = plugin;
        this.economy = economy;
        this.currencyId =
                new CurrencyId(plugin.getConfig().getString("currency-id", "fugu_coin"));
    }

    /** Registers the JoinDigestGate (enabled && absence &gt;= configured hours lives in the service). */
    public void registerJoinDigestGate(OnboardingService service) {
        try {
            JoinDigestGate gate = service::suppressesLegacyJoinDelivery;
            Bukkit.getServicesManager()
                    .register(JoinDigestGate.class, gate, plugin, ServicePriority.Normal);
            registeredGate = gate;
        } catch (RuntimeException ex) {
            plugin.getLogger()
                    .log(Level.WARNING, "Failed to register JoinDigestGate; legacy delivery unchanged", ex);
        }
    }

    /** Undoes {@link #registerJoinDigestGate(OnboardingService)} (partial-start cleanup). */
    public void unregisterJoinDigestGate() {
        JoinDigestGate gate = registeredGate;
        registeredGate = null;
        if (gate == null) {
            return;
        }
        try {
            Bukkit.getServicesManager().unregister(JoinDigestGate.class, gate);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "JoinDigestGate unregister failed", ex);
        }
    }

    public OnboardingPorts.CombatProbe combatProbe() {
        return new OnboardingPorts.CombatProbe() {
            @Override
            public boolean available() {
                CombatOnboardingQuerySpi spi = combatSpi();
                if (spi == null) {
                    return false;
                }
                try {
                    String id = spi.providerId();
                    return id != null && !id.isBlank() && spi.providerGeneration() > 0L;
                } catch (RuntimeException | LinkageError ex) {
                    return false;
                }
            }

            // Query failures propagate to the caller on purpose (patrol A2 P2-2): the main-
            // thread poll treats them as "not recorded" and the quick-action bridge treats
            // them as fail-closed COMBAT refusals, instead of a silent false = fail-open.
            @Override
            public boolean hasSelectedClass(UUID playerId) {
                return requireSpi().hasSelectedClass(playerId);
            }

            @Override
            public boolean isCombatMode(UUID playerId) {
                return requireSpi().isCombatMode(playerId);
            }

            @Override
            public boolean isInCombat(UUID playerId) {
                return requireSpi().isInCombat(playerId);
            }
        };
    }

    private CombatOnboardingQuerySpi requireSpi() {
        CombatOnboardingQuerySpi spi = combatSpi();
        if (spi == null) {
            throw new IllegalStateException("CombatOnboardingQuerySpi unavailable");
        }
        return spi;
    }

    private CombatOnboardingQuerySpi combatSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(CombatOnboardingQuerySpi.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    public OnboardingPorts.TraderProbe traderProbe() {
        return new OnboardingPorts.TraderProbe() {
            @Override
            public boolean available() {
                return villagerBridgeEnabled() && traderService() != null;
            }

            @Override
            public CompletableFuture<Boolean> anyUnlocked(UUID playerId) {
                TraderStateService state = traderService();
                if (state == null || playerId == null) {
                    return CompletableFuture.completedFuture(Boolean.FALSE);
                }
                PlayerId pid = new PlayerId(playerId.toString());
                List<CompletableFuture<Boolean>> futures = new ArrayList<>(TRADER_IDS.size());
                try {
                    for (String traderId : TRADER_IDS) {
                        CompletableFuture<Boolean> future = state.isUnlockedAsync(pid, traderId);
                        if (future == null) {
                            futures.add(CompletableFuture.completedFuture(Boolean.FALSE));
                        } else {
                            futures.add(future.exceptionally(ex -> Boolean.FALSE));
                        }
                    }
                } catch (UnsupportedOperationException ex) {
                    // Implementations without the async API: sync read off-thread,
                    // same fallback as TraderCatalog (never on the main thread).
                    return CompletableFuture.supplyAsync(
                            () -> anyUnlockedSyncFallback(state, pid, TRADER_IDS));
                } catch (RuntimeException ex) {
                    return CompletableFuture.completedFuture(Boolean.FALSE);
                }
                return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]))
                        .thenApply(
                                ignored -> futures.stream().anyMatch(f -> Boolean.TRUE.equals(f.join())));
            }
        };
    }

    /**
     * Off-thread sync fallback: a failure for one trader never stops the remaining eight
     * from being checked (each failure is skipped; all-fail still fails closed to false).
     */
    static boolean anyUnlockedSyncFallback(
            TraderStateService state, PlayerId playerId, List<String> traderIds) {
        if (state == null || playerId == null || traderIds == null) {
            return false;
        }
        for (String traderId : traderIds) {
            try {
                if (state.isUnlocked(playerId, traderId)) {
                    return true;
                }
            } catch (RuntimeException ignored) {
                // Continue with the remaining traders.
            }
        }
        return false;
    }

    private boolean villagerBridgeEnabled() {
        try {
            var bridge = Bukkit.getPluginManager().getPlugin("FuguVillagerBridge");
            return bridge != null && bridge.isEnabled();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private TraderStateService traderService() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(TraderStateService.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /**
     * Core reward gateway: requires the active economy context (CurrencyService +
     * ControlPlaneService ACTIVE, exactly {@code EconomyClient.activeEconomy()}) and the
     * OperationService. Returns null (temporary) while Core is not ACTIVE.
     */
    public OnboardingPorts.RewardGateway rewardGateway() {
        return (playerId, idempotencyKey, payloadJson, persistedCurrencyId) -> {
            Optional<ControlContext> ctx = economy.activeControlContext();
            if (ctx.isEmpty()) {
                return null;
            }
            OperationService operations = operationService();
            if (operations == null) {
                return null;
            }
            CurrencyId effectiveCurrency =
                    persistedCurrencyId == null || persistedCurrencyId.isBlank()
                            ? currencyId
                            : new CurrencyId(persistedCurrencyId);
            try {
                return operations.executeReward(
                        new OperationService.RewardOperationRequest(
                                new IdempotencyKey(idempotencyKey),
                                new PlayerId(playerId.toString()),
                                Money.ofMinor(effectiveCurrency, 0L),
                                "item",
                                payloadJson,
                                ctx.get()));
            } catch (RuntimeException ex) {
                plugin.getLogger()
                        .log(Level.WARNING, "Onboarding reward executeReward threw player=" + playerId, ex);
                return null;
            }
        };
    }

    private OperationService operationService() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            // Same active-economy precondition as EconomyClient: CurrencyService must also be
            // registered, otherwise Core is not fully ACTIVE for economy operations.
            if (Bukkit.getServicesManager().getRegistration(CurrencyService.class) == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(OperationService.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    public ReturnDigestService.MailboxProbe mailboxProbe() {
        return playerId -> {
            try {
                if (Bukkit.getServer() == null || playerId == null) {
                    return 0;
                }
                MailboxPendingQuery query =
                        Bukkit.getServicesManager().load(MailboxPendingQuery.class);
                return query == null ? 0 : query.availableCount(playerId);
            } catch (RuntimeException | LinkageError ex) {
                return 0;
            }
        };
    }

    public ReturnDigestService.SummaryProbe summaryProbe() {
        return playerId -> {
            try {
                if (Bukkit.getServer() == null || playerId == null) {
                    return false;
                }
                ChatSummaryProbe probe =
                        Bukkit.getServicesManager().load(ChatSummaryProbe.class);
                return probe != null && probe.hasPendingSummary(playerId);
            } catch (RuntimeException | LinkageError ex) {
                return false;
            }
        };
    }

    public ReturnDigestService.SignShopProbe signShopProbe() {
        return new ReturnDigestService.SignShopProbe() {
            @Override
            public boolean hasUnreadOfflineSales(UUID playerId) {
                SignShopSalesProbe probe = signShopSpi();
                if (probe == null || playerId == null) {
                    return false;
                }
                try {
                    return probe.hasUnreadOfflineSales(playerId);
                } catch (RuntimeException | LinkageError ex) {
                    return false;
                }
            }

            @Override
            public int consumeUnreadForDigest(UUID playerId) {
                SignShopSalesProbe probe = signShopSpi();
                if (probe == null || playerId == null) {
                    return 0;
                }
                try {
                    return probe.consumeUnreadForDigest(playerId);
                } catch (RuntimeException | LinkageError ex) {
                    return 0;
                }
            }
        };
    }

    private SignShopSalesProbe signShopSpi() {
        try {
            if (Bukkit.getServer() == null) {
                return null;
            }
            return Bukkit.getServicesManager().load(SignShopSalesProbe.class);
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }
}
