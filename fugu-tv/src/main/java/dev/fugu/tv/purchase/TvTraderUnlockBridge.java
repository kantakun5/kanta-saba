package dev.fugu.tv.purchase;

import dev.fugu.api.trader.TraderStateService;
import dev.fugu.contracts.ids.PlayerId;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * blocks-unlock check. TraderStateService comes from :fugu-core-api; the
 * FuguVillagerBridgePlugin#traders().get("blocks") existence check is closed
 * inside constant-pool-isolated reflection. Missing softdepend => fail-closed.
 */
public final class TvTraderUnlockBridge {

    public static final String BLOCKS_TRADER_ID = "blocks";

    private final Supplier<TraderStateService> traderService;
    private final Supplier<Object> villagerBridgePlugin;

    public TvTraderUnlockBridge(Supplier<TraderStateService> traderService,
            Supplier<Object> villagerBridgePlugin) {
        this.traderService = traderService;
        this.villagerBridgePlugin = villagerBridgePlugin;
    }

    /** Production wiring: Bukkit plugin lookup wrapped as Object (no implementation type referenced). */
    public static TvTraderUnlockBridge fromBukkit(Supplier<TraderStateService> traderService) {
        return new TvTraderUnlockBridge(traderService, () -> {
            try {
                return org.bukkit.Bukkit.getPluginManager().getPlugin("FuguVillagerBridge");
            } catch (Throwable e) {
                return null;
            }
        });
    }

    public boolean villagerBridgeBlocksPresent() {
        Object plugin = null;
        try {
            plugin = villagerBridgePlugin == null ? null : villagerBridgePlugin.get();
        } catch (Throwable ignored) {
            return false;
        }
        if (plugin == null) {
            return false;
        }
        Optional<Object> traders = TvPluginReflection.invokeNoArg(plugin, "traders");
        if (traders.isEmpty()) {
            return false;
        }
        Object value = traders.get();
        if (value instanceof Map<?, ?> map) {
            return map.get(BLOCKS_TRADER_ID) != null;
        }
        // Live FuguVillagerBridgePlugin#traders() returns a TraderCatalog
        // (get(String) -> Optional<TraderDefinition>), not a Map. Probe the
        // catalog reflectively; any failure stays fail-closed.
        Optional<Object> def = TvPluginReflection.invokeWithStringArg(value, "get", BLOCKS_TRADER_ID);
        if (def.isEmpty()) {
            return false;
        }
        Object result = def.get();
        return result instanceof Optional<?> opt ? opt.isPresent() : result != null;
    }

    public boolean isBlocksUnlocked(UUID playerUuid) {
        if (playerUuid == null || !villagerBridgeBlocksPresent()) {
            return false;
        }
        TraderStateService service;
        try {
            service = traderService == null ? null : traderService.get();
        } catch (Throwable e) {
            return false;
        }
        if (service == null) {
            return false;
        }
        try {
            return service.isUnlocked(new PlayerId(playerUuid.toString()), BLOCKS_TRADER_ID);
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Async unlock check via {@link TraderStateService#isUnlockedAsync} so callers never
     * block the main thread on the Core reader. Every unavailable/null/exceptional path
     * normalizes to {@code false}. Services that only implement the synchronous API
     * (their async default throws {@link UnsupportedOperationException}) fall back to the
     * synchronous check on the already-resolved service off the calling thread; all
     * villager-presence/Bukkit prechecks stay on the calling thread.
     */
    public CompletableFuture<Boolean> isBlocksUnlockedAsync(UUID playerUuid) {
        if (playerUuid == null || !villagerBridgeBlocksPresent()) {
            return CompletableFuture.completedFuture(false);
        }
        TraderStateService service;
        try {
            service = traderService == null ? null : traderService.get();
        } catch (Throwable e) {
            return CompletableFuture.completedFuture(false);
        }
        if (service == null) {
            return CompletableFuture.completedFuture(false);
        }
        PlayerId playerId = new PlayerId(playerUuid.toString());
        CompletableFuture<Boolean> future;
        try {
            future = service.isUnlockedAsync(playerId, BLOCKS_TRADER_ID);
        } catch (UnsupportedOperationException e) {
            // Prechecks already ran on the calling thread; only the Core sync read moves
            // off-thread (no Bukkit API is touched from the worker).
            TraderStateService resolved = service;
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return resolved.isUnlocked(playerId, BLOCKS_TRADER_ID);
                } catch (Throwable fallbackError) {
                    return false;
                }
            });
        } catch (Throwable e) {
            return CompletableFuture.completedFuture(false);
        }
        if (future == null) {
            return CompletableFuture.completedFuture(false);
        }
        return future.handle((unlocked, err) -> err == null && Boolean.TRUE.equals(unlocked));
    }
}
