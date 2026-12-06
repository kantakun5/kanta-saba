package dev.fugu.hub;

import dev.fugu.api.control.ControlPlaneService;
import dev.fugu.api.currency.CurrencyService;
import dev.fugu.api.difficulty.ServerDayQuery;
import dev.fugu.api.entitlement.MailboxPendingQuery;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.error.FuguErrorCode;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.state.CoreLocalState;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Non-blocking dashboard source for {@code /menu}.
 *
 * <p>Balance and mailbox counts are fetched off the main thread (same service calls as {@code
 * EconomyClient}) and cached for five seconds. The first render never waits: it shows {@code
 * 確認中...} and an {@code UNKNOWN} mailbox count, then the completion callback refreshes the open
 * chest or pushes {@code STATE_UPDATE} to the Companion. The operating day comes from the
 * in-memory {@link ServerDayQuery}, never from SQLite.
 */
public final class HubDashboardService implements Listener {
    private static final long TTL_MS = 5_000L;

    private record Balance(long minor, long fetchedAt) {}

    private record Day(int day, int percent) {}

    private final JavaPlugin plugin;
    private final int scale;
    private final String currencyId;

    private final ConcurrentHashMap<UUID, Integer> mailboxCounts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> mailboxFetchedAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> mailboxGeneration = new ConcurrentHashMap<>();
    private final Set<UUID> mailboxLoading = ConcurrentHashMap.newKeySet();

    private final ConcurrentHashMap<UUID, Balance> balances = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> balanceFetchedAt = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> balanceGeneration = new ConcurrentHashMap<>();
    private final Set<UUID> balanceLoading = ConcurrentHashMap.newKeySet();

    private final AtomicBoolean closed = new AtomicBoolean();

    public HubDashboardService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.scale = Math.max(0, Math.min(6, plugin.getConfig().getInt("currency-scale", 2)));
        String configured = plugin.getConfig().getString("currency-id", "fugu_coin");
        this.currencyId = (configured == null || configured.isBlank()) ? "fugu_coin" : configured;
    }

    HubDashboardService(int scale, String currencyId) {
        this.plugin = null;
        this.scale = Math.max(0, Math.min(6, scale));
        this.currencyId = (currencyId == null || currencyId.isBlank()) ? "fugu_coin" : currencyId;
    }

    /** Last known AVAILABLE mailbox count, or {@link MailboxIcons#UNKNOWN}. */
    public int cachedMailboxPending(UUID playerId) {
        if (playerId == null) {
            return MailboxIcons.UNKNOWN;
        }
        Integer value = mailboxCounts.get(playerId);
        return value == null ? MailboxIcons.UNKNOWN : value;
    }

    /** Last known formatted balance, or {@code 確認中...} while the first fetch runs. */
    public HubDashboard snapshot(Player player, Runnable onUpdate) {
        if (player == null) {
            return HubDashboard.unknown("オーバーワールド", 1);
        }
        UUID playerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        requestMailbox(playerId, now, onUpdate);
        requestBalance(playerId, now, onUpdate);

        Balance balance = balances.get(playerId);
        Day day = currentDay();
        return new HubDashboard(
                balance == null ? "確認中..." : formatMinor(balance.minor(), scale),
                balance != null,
                Math.max(0, cachedMailboxPending(playerId)),
                day.day(),
                day.percent(),
                Bukkit.getOnlinePlayers().size(),
                worldName(player));
    }

    private void requestMailbox(UUID playerId, long now, Runnable onUpdate) {
        Long fetched = mailboxFetchedAt.get(playerId);
        if (fetched != null && now - fetched <= TTL_MS) {
            return;
        }
        if (plugin == null || closed.get() || !mailboxLoading.add(playerId)) {
            return;
        }
        long generation = mailboxGeneration.getOrDefault(playerId, 0L);
        try {
            Bukkit.getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () -> {
                                int count = fetchMailbox(playerId);
                                runMain(
                                        () -> {
                                            mailboxLoading.remove(playerId);
                                            if (closed.get()) {
                                                return;
                                            }
                                            if (mailboxGeneration.getOrDefault(playerId, 0L)
                                                    != generation) {
                                                // A claim or quit invalidated this fetch while it
                                                // was in flight; discard the stale count.
                                                fire(onUpdate);
                                                return;
                                            }
                                            mailboxFetchedAt.put(
                                                    playerId, System.currentTimeMillis());
                                            if (count >= 0) {
                                                mailboxCounts.put(playerId, count);
                                            }
                                            fire(onUpdate);
                                        });
                            });
        } catch (RuntimeException ex) {
            mailboxLoading.remove(playerId);
        }
    }

    private void requestBalance(UUID playerId, long now, Runnable onUpdate) {
        Long fetched = balanceFetchedAt.get(playerId);
        if (fetched != null && now - fetched <= TTL_MS) {
            return;
        }
        if (plugin == null || closed.get() || !balanceLoading.add(playerId)) {
            return;
        }
        long generation = balanceGeneration.getOrDefault(playerId, 0L);
        try {
            Bukkit.getScheduler()
                    .runTaskAsynchronously(
                            plugin,
                            () -> {
                                Long minor = fetchBalance(playerId);
                                runMain(
                                        () -> {
                                            balanceLoading.remove(playerId);
                                            if (closed.get()) {
                                                return;
                                            }
                                            if (balanceGeneration.getOrDefault(playerId, 0L)
                                                    != generation) {
                                                fire(onUpdate);
                                                return;
                                            }
                                            long completedAt = System.currentTimeMillis();
                                            balanceFetchedAt.put(playerId, completedAt);
                                            if (minor != null) {
                                                balances.put(
                                                        playerId, new Balance(minor, completedAt));
                                            }
                                            fire(onUpdate);
                                        });
                            });
        } catch (RuntimeException ex) {
            balanceLoading.remove(playerId);
        }
    }

    private int fetchMailbox(UUID playerId) {
        RegisteredServiceProvider<MailboxPendingQuery> rsp =
                Bukkit.getServicesManager().getRegistration(MailboxPendingQuery.class);
        if (rsp == null || rsp.getProvider() == null) {
            return MailboxIcons.UNKNOWN;
        }
        try {
            return rsp.getProvider().availableCount(playerId);
        } catch (RuntimeException ex) {
            return MailboxIcons.UNKNOWN;
        }
    }

    private Long fetchBalance(UUID playerId) {
        RegisteredServiceProvider<CurrencyService> currencyRsp =
                Bukkit.getServicesManager().getRegistration(CurrencyService.class);
        RegisteredServiceProvider<ControlPlaneService> controlRsp =
                Bukkit.getServicesManager().getRegistration(ControlPlaneService.class);
        if (currencyRsp == null
                || controlRsp == null
                || currencyRsp.getProvider() == null
                || controlRsp.getProvider() == null) {
            return null;
        }
        try {
            ControlPlaneService.StatusResult status = controlRsp.getProvider().status();
            if (status == null
                    || status.errorCode() != FuguErrorCode.OK
                    || status.localState() != CoreLocalState.ACTIVE
                    || status.adoptedContext() == null
                    || status.adoptedContext().isEmpty()) {
                return null;
            }
            ControlContext context = status.adoptedContext().get();
            CurrencyService.BalanceResult result =
                    currencyRsp
                            .getProvider()
                            .getBalance(
                                    new CurrencyService.BalanceRequest(
                                            new PlayerId(playerId.toString()),
                                            new CurrencyId(currencyId),
                                            context));
            if (result == null
                    || result.errorCode() != FuguErrorCode.OK
                    || result.balance() == null
                    || result.balance().isEmpty()) {
                return null;
            }
            return result.balance().get().amountMinor();
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private Day currentDay() {
        ServerDayQuery query = Bukkit.getServicesManager().load(ServerDayQuery.class);
        if (query == null) {
            return new Day(1, 0);
        }
        try {
            return new Day(Math.max(1, query.currentDay()), Math.max(0, query.difficultyPercent()));
        } catch (RuntimeException ex) {
            return new Day(1, 0);
        }
    }

    static String formatMinor(long minor, int scale) {
        BigDecimal value = BigDecimal.valueOf(minor, Math.max(0, scale)).stripTrailingZeros();
        if (value.scale() < 0) {
            value = value.setScale(0);
        }
        String plain = value.toPlainString();
        int dot = plain.indexOf('.');
        String integer = dot < 0 ? plain : plain.substring(0, dot);
        String fraction = dot < 0 ? "" : plain.substring(dot);
        boolean negative = integer.startsWith("-");
        String digits = negative ? integer.substring(1) : integer;
        StringBuilder grouped = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) {
                grouped.append(',');
            }
            grouped.append(digits.charAt(i));
        }
        return (negative ? "-" : "") + grouped + fraction;
    }

    private static String worldName(Player player) {
        return worldDisplayName(player.getWorld() == null ? "" : player.getWorld().getName());
    }

    static String worldDisplayName(String name) {
        if (name == null || name.isBlank() || "world".equals(name)) {
            return "オーバーワールド";
        }
        if ("world_nether".equals(name)) {
            return "ネザー";
        }
        if ("world_the_end".equals(name)) {
            return "エンド";
        }
        if (HubSecurity.isRaidWorldName(name)) {
            return "レイド";
        }
        return name;
    }

    private void runMain(Runnable action) {
        if (plugin == null || closed.get()) {
            return;
        }
        try {
            Bukkit.getScheduler().runTask(plugin, action);
        } catch (RuntimeException ex) {
            // Plugin disabling: drop the callback.
        }
    }

    private static void fire(Runnable callback) {
        if (callback == null) {
            return;
        }
        try {
            callback.run();
        } catch (RuntimeException ex) {
            // A UI refresh must never break the async completion chain.
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        clear(event.getPlayer().getUniqueId());
    }

    /** Drops the cached mailbox count so the next render fetches the post-claim state. */
    public void invalidateMailbox(UUID playerId) {
        if (playerId == null) {
            return;
        }
        mailboxCounts.remove(playerId);
        mailboxFetchedAt.remove(playerId);
        mailboxGeneration.merge(playerId, 1L, Long::sum);
    }

    /**
     * Forces a fresh balance fetch on the next snapshot while keeping the last known balance text
     * to prevent flickering back to {@code 確認中...}.
     */
    public void invalidateBalance(UUID playerId) {
        if (playerId == null) {
            return;
        }
        balanceFetchedAt.remove(playerId);
        balanceGeneration.merge(playerId, 1L, Long::sum);
    }

    /**
     * Forces both mailbox and balance fetches to bypass the 5-second TTL while retaining already
     * known values so manual refresh does not flicker.
     */
    public void invalidateForRefresh(UUID playerId) {
        if (playerId == null) {
            return;
        }
        mailboxFetchedAt.remove(playerId);
        mailboxGeneration.merge(playerId, 1L, Long::sum);
        balanceFetchedAt.remove(playerId);
        balanceGeneration.merge(playerId, 1L, Long::sum);
    }

    void seedCacheForTest(UUID playerId, int pending, long balanceMinor, long fetchedAtMs) {
        mailboxCounts.put(playerId, pending);
        mailboxFetchedAt.put(playerId, fetchedAtMs);
        balances.put(playerId, new Balance(balanceMinor, fetchedAtMs));
        balanceFetchedAt.put(playerId, fetchedAtMs);
    }

    String cachedBalanceText(UUID playerId) {
        Balance balance = playerId == null ? null : balances.get(playerId);
        return balance == null ? "確認中..." : formatMinor(balance.minor(), scale);
    }

    boolean hasFreshMailbox(UUID playerId) {
        return playerId != null && mailboxFetchedAt.containsKey(playerId);
    }

    boolean hasFreshBalance(UUID playerId) {
        return playerId != null && balanceFetchedAt.containsKey(playerId);
    }

    long mailboxGeneration(UUID playerId) {
        return playerId == null ? 0L : mailboxGeneration.getOrDefault(playerId, 0L);
    }

    long balanceGeneration(UUID playerId) {
        return playerId == null ? 0L : balanceGeneration.getOrDefault(playerId, 0L);
    }

    public void clear(UUID playerId) {
        if (playerId == null) {
            return;
        }
        mailboxCounts.remove(playerId);
        mailboxFetchedAt.remove(playerId);
        mailboxGeneration.merge(playerId, 1L, Long::sum);
        mailboxLoading.remove(playerId);
        balances.remove(playerId);
        balanceFetchedAt.remove(playerId);
        balanceGeneration.merge(playerId, 1L, Long::sum);
        balanceLoading.remove(playerId);
    }

    public void shutdown() {
        closed.set(true);
        mailboxCounts.clear();
        mailboxFetchedAt.clear();
        mailboxGeneration.clear();
        mailboxLoading.clear();
        balances.clear();
        balanceFetchedAt.clear();
        balanceGeneration.clear();
        balanceLoading.clear();
    }
}
