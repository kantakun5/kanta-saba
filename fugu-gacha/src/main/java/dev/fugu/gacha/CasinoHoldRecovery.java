package dev.fugu.gacha;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.IdempotencyKey;
import dev.fugu.contracts.ids.OperationId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Shared orphan hold recovery scanner across all casino reasons:
 * {@code slot}, {@code blackjack}, {@code blackjack_insurance}, {@code blackjack_double}, {@code coinflip} (P-009).
 */
final class CasinoHoldRecovery {
    static final Set<String> CASINO_HOLD_REASONS =
            Set.of(
                    "slot",
                    "blackjack",
                    "blackjack_insurance",
                    "blackjack_double",
                    "coinflip");

    private final Plugin plugin;
    private final CasinoWagerGate dailyWagers;
    private final int scale;
    private final Predicate<OperationId> trackedHoldCheck;
    private final Set<String> inFlightReleases = ConcurrentHashMap.newKeySet();

    CasinoHoldRecovery(
            Plugin plugin,
            CasinoWagerGate dailyWagers,
            int scale,
            Predicate<OperationId> trackedHoldCheck) {
        this.plugin = plugin;
        this.dailyWagers = dailyWagers;
        this.scale = scale;
        this.trackedHoldCheck = trackedHoldCheck;
    }

    void scanAllAsync() {
        ActiveEconomy eco = economy();
        if (eco == null) {
            return;
        }
        Set<UUID> targets = new LinkedHashSet<>(dailyWagers.pendingPlayerIds());
        for (Player online : Bukkit.getOnlinePlayers()) {
            targets.add(online.getUniqueId());
        }
        for (UUID playerId : targets) {
            scanPlayerAsync(playerId);
        }
    }

    void scanPlayerAsync(UUID playerId) {
        if (playerId == null) {
            return;
        }
        ActiveEconomy eco = economy();
        if (eco == null) {
            return;
        }
        plugin.getServer()
                .getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> {
                            List<CurrencyService.OpenHold> orphans = findOrphans(playerId, eco);
                            if (orphans.isEmpty()) {
                                return;
                            }
                            Bukkit.getScheduler()
                                    .runTask(
                                            plugin,
                                            () -> releaseOrphans(playerId, eco, orphans, true));
                        });
    }

    /** Synchronous/testable recovery pass for a single player. */
    CompletableFuture<Integer> recoverPlayerOrphans(
            UUID playerId, CurrencyService currency, ControlContext ctx) {
        if (playerId == null || currency == null || ctx == null) {
            return CompletableFuture.completedFuture(0);
        }
        ActiveEconomy eco = new ActiveEconomy(currency, ctx);
        List<CurrencyService.OpenHold> orphans = findOrphans(playerId, eco);
        if (orphans.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        return releaseOrphans(playerId, eco, orphans, false);
    }

    private List<CurrencyService.OpenHold> findOrphans(UUID playerId, ActiveEconomy eco) {
        List<CurrencyService.OpenHold> orphans = new ArrayList<>();
        try {
            for (CurrencyService.OpenHold hold :
                    eco.currency.listOpenHolds(new PlayerId(playerId.toString()), eco.ctx)) {
                if (!CASINO_HOLD_REASONS.contains(hold.reason())) {
                    continue;
                }
                if (trackedHoldCheck != null && trackedHoldCheck.test(hold.operationId())) {
                    continue;
                }
                orphans.add(hold);
            }
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("casino orphan scan failed player=" + playerId + ": " + ex.getMessage());
        }
        return orphans;
    }

    private CompletableFuture<Integer> releaseOrphans(
            UUID playerId,
            ActiveEconomy eco,
            List<CurrencyService.OpenHold> orphans,
            boolean notifyOnMainThread) {
        List<CompletableFuture<Boolean>> futures = new ArrayList<>();
        for (CurrencyService.OpenHold hold : orphans) {
            if (trackedHoldCheck != null && trackedHoldCheck.test(hold.operationId())) {
                continue;
            }
            String opValue = hold.operationId().value();
            if (!inFlightReleases.add(opValue)) {
                continue;
            }
            String idem = orphanReleaseKey(hold);
            CompletableFuture<Boolean> f =
                    eco.currency
                            .releaseHoldAsync(
                                    new CurrencyService.ReleaseRequest(
                                            new IdempotencyKey(idem), hold.operationId(), eco.ctx))
                            .handle(
                                    (result, err) -> {
                                        inFlightReleases.remove(opValue);
                                        if (err != null
                                                || result == null
                                                || result.errorCode() != FuguErrorCode.OK) {
                                            String detail =
                                                    err != null
                                                            ? err.getMessage()
                                                            : (result == null ? "null" : result.errorCode().name());
                                            plugin.getLogger()
                                                    .warning(
                                                            "casino orphan release failed reason="
                                                                    + hold.reason()
                                                                    + " op="
                                                                    + opValue
                                                                    + " "
                                                                    + detail);
                                            return false;
                                        }
                                        Runnable onOk =
                                                () -> {
                                                    dailyWagers.voidHold(opValue);
                                                    plugin.getLogger()
                                                            .info(
                                                                    "casino orphan hold released reason="
                                                                            + hold.reason()
                                                                            + " player="
                                                                            + playerId
                                                                            + " amount="
                                                                            + hold.amount().amountMinor());
                                                    Player online = Bukkit.getPlayer(playerId);
                                                    if (online != null && online.isOnline()) {
                                                        online.sendMessage(
                                                                "§e" + labelForReason(hold.reason())
                                                                        + "の未精算の賭け金 "
                                                                        + BlackjackMath.formatMinor(
                                                                                hold.amount().amountMinor(), scale)
                                                                        + " を返却しました");
                                                    }
                                                };
                                        if (notifyOnMainThread) {
                                            Bukkit.getScheduler().runTask(plugin, onOk);
                                        } else {
                                            onOk.run();
                                        }
                                        return true;
                                    });
            futures.add(f);
        }
        if (futures.isEmpty()) {
            return CompletableFuture.completedFuture(0);
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .thenApply(
                        ignored -> {
                            int released = 0;
                            for (CompletableFuture<Boolean> f : futures) {
                                if (Boolean.TRUE.equals(f.join())) {
                                    released++;
                                }
                            }
                            return released;
                        });
    }

    static String orphanReleaseKey(CurrencyService.OpenHold hold) {
        String prefix =
                switch (hold.reason()) {
                    case "slot" -> "slot-orphan-rel-";
                    case "coinflip" -> "cf-orphan-rel-";
                    case "blackjack", "blackjack_insurance", "blackjack_double" -> "bj-orphan-rel-";
                    default -> "casino-orphan-rel-";
                };
        return prefix + hold.operationId().value();
    }

    private static String labelForReason(String reason) {
        return switch (reason) {
            case "slot" -> "スロット";
            case "coinflip" -> "コイントス";
            case "blackjack", "blackjack_insurance", "blackjack_double" -> "ブラックジャック";
            default -> "カジノ";
        };
    }

    private ActiveEconomy economy() {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null || controlRsp == null) {
            return null;
        }
        ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
        if (status.errorCode() != FuguErrorCode.OK
                || status.localState() != CoreLocalState.ACTIVE
                || status.adoptedContext().isEmpty()) {
            return null;
        }
        return new ActiveEconomy(currencyRsp.getProvider(), status.adoptedContext().get());
    }

    private record ActiveEconomy(CurrencyService currency, ControlContext ctx) {}
}
