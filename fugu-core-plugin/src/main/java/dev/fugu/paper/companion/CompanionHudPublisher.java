package dev.fugu.paper.companion;

import dev.fugu.api.currency.CurrencyService;
import dev.fugu.companion.bridge.CompanionHudContracts;
import dev.fugu.companion.bridge.HudStatePublisher;
import dev.fugu.companion.protocol.CompanionChannel;
import dev.fugu.companion.protocol.NoticeS2C;
import dev.fugu.companion.protocol.StateS2C;
import dev.fugu.contracts.control.ControlContext;
import dev.fugu.contracts.ids.CurrencyId;
import dev.fugu.contracts.ids.PlayerId;
import dev.fugu.contracts.money.MoneyFormatter;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Pushes {@link StateS2C} balance snapshots and {@link NoticeS2C} deltas to Fabric Companion.
 * TPS/MSPT is masked for non-OP players (D-044).
 */
public final class CompanionHudPublisher implements Listener, PluginMessageListener {
    private final JavaPlugin plugin;
    private final CurrencyService currencyService;
    private final ControlContext controlContext;
    private final HudStatePublisher publisher;
    private final String currencyIdValue;
    private final int currencyScale;
    private final String stateChannel;
    private final String noticeChannel;
    private final String helloChannel;
    private final Set<UUID> companionClients = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastBalanceMinor = new ConcurrentHashMap<>();
    private final Map<UUID, CachedBalance> balanceCache = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> statsHidden = new ConcurrentHashMap<>();
    private final Map<UUID, DamageNumbers.Hit> lastOutgoingHit = new ConcurrentHashMap<>();
    private final Map<UUID, String> lastEquipPanel = new ConcurrentHashMap<>();
    private final MoneySidebarHud sidebar;
    private final boolean sidebarEnabled;
    private volatile long balanceCacheMs = 5_000L;
    private int taskId = -1;

    private record CachedBalance(long minor, long fetchedAtMs, boolean loading) {}

    public CompanionHudPublisher(
            JavaPlugin plugin,
            CurrencyService currencyService,
            ControlContext controlContext,
            CurrencyId currencyId,
            boolean sidebarEnabled,
            int currencyScale) {
        this.plugin = plugin;
        this.currencyService = currencyService;
        this.controlContext = controlContext;
        this.currencyIdValue = currencyId.value();
        this.currencyScale = Math.max(0, Math.min(6, currencyScale));
        this.stateChannel = CompanionChannel.STATE_S2C.namespacedId();
        this.noticeChannel = CompanionChannel.NOTICE_S2C.namespacedId();
        this.helloChannel = CompanionChannel.HELLO_C2S.namespacedId();
        this.sidebarEnabled = sidebarEnabled;
        this.sidebar = new MoneySidebarHud(plugin.getLogger());
        this.publisher =
                new HudStatePublisher(
                        currencyService,
                        currencyId,
                        CompanionHudContracts.AMOUNT_CONTRACT_VERSION,
                        CompanionHudContracts.DISPLAY_METADATA_VERSION,
                        () -> Bukkit.getServer().getTPS()[0],
                        () -> Bukkit.getServer().getAverageTickTime());
    }

    public void start(long intervalTicks) {
        balanceCacheMs = Math.max(0L, plugin.getConfig().getLong("companion-hud-balance-cache-ms", 5_000L));
        plugin.getLogger().info("Companion HUD balance cache ms=" + balanceCacheMs);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, stateChannel);
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, noticeChannel);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, helloChannel, this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        long interval = Math.max(1L, intervalTicks);
        taskId =
                Bukkit.getScheduler()
                        .runTaskTimer(plugin, this::broadcast, interval, interval)
                        .getTaskId();
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            for (Player player : Bukkit.getOnlinePlayers()) {
                                lastBalanceMinor.remove(player.getUniqueId());
                                balanceCache.remove(player.getUniqueId());
                                if (!sidebarEnabled) {
                                    sidebar.removeDisplay(player.getUniqueId());
                                }
                                sendToAfterFetch(player);
                            }
                        });
    }

    public void stop() {
        if (taskId >= 0) {
            Bukkit.getScheduler().cancelTask(taskId);
            taskId = -1;
        }
        HandlerList.unregisterAll(this);
        for (UUID id : lastBalanceMinor.keySet()) {
            sidebar.clear(id);
        }
        lastBalanceMinor.clear();
        balanceCache.clear();
        companionClients.clear();
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, stateChannel);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, noticeChannel);
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, helloChannel, this);
    }

    public void refresh(PlayerId playerId) {
        Player player = onlinePlayer(playerId);
        if (player != null) {
            balanceCache.remove(player.getUniqueId());
            sendToAfterFetch(player);
        }
    }

    public void sendHudToggle(Player player, String noticeType) {
        if ("hud_money_toggle".equals(noticeType)) {
            boolean nowHidden = sidebar.toggleHidden(player.getUniqueId());
            if (nowHidden) {
                sidebar.removeDisplay(player.getUniqueId());
            }
        }
        if ("hud_stats_toggle".equals(noticeType)) {
            boolean hidden = Boolean.TRUE.equals(statsHidden.get(player.getUniqueId()));
            statsHidden.put(player.getUniqueId(), !hidden);
        }
        sendPluginBytes(player, noticeChannel, NoticeS2C.plain(noticeType, "").encode());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        lastBalanceMinor.remove(event.getPlayer().getUniqueId());
        balanceCache.remove(event.getPlayer().getUniqueId());
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> sendToAfterFetch(player));
        // TAB assigns a per-player scoreboard shortly after join; re-apply once it exists.
        Bukkit.getScheduler().runTaskLater(plugin, () -> sendToAfterFetch(player), 20L);
        Bukkit.getScheduler().runTaskLater(plugin, () -> sendToAfterFetch(player), 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        lastBalanceMinor.remove(id);
        balanceCache.remove(id);
        statsHidden.remove(id);
        lastOutgoingHit.remove(id);
        lastEquipPanel.remove(id);
        companionClients.remove(id);
        sidebar.clear(id);
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!helloChannel.equals(channel)) {
            return;
        }
        companionClients.add(player.getUniqueId());
        openHudChannels(player);
        plugin.getLogger().info("Companion HUD hello from " + player.getName());
        Bukkit.getScheduler().runTask(plugin, () -> sendToAfterFetch(player));
    }

    private void broadcast() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            try {
                sendTo(player);
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "HUD tick failed for " + player.getName(), ex);
            }
        }
    }

    private static Player onlinePlayer(PlayerId playerId) {
        try {
            return Bukkit.getPlayer(UUID.fromString(playerId.value()));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private void sendTo(Player player) {
        UUID uuid = player.getUniqueId();
        CachedBalance cached = ensureBalance(player);
        long balanceMinor =
                cached == null ? lastBalanceMinor.getOrDefault(uuid, 0L) : cached.minor();
        StateS2C wire = maskPerformance(player, publisher.snapshotWithBalance(balanceMinor));
        Long previous = lastBalanceMinor.get(uuid);
        if (previous != null && previous != balanceMinor) {
            sendBalanceDelta(player, balanceMinor - previous);
        }
        lastBalanceMinor.put(uuid, balanceMinor);
        if (sidebarEnabled) {
            try {
                sidebar.update(player, formatSidebarLine(balanceMinor, currencyScale));
            } catch (RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "HUD sidebar failed for " + player.getName(), ex);
            }
        }
        sendPluginBytes(player, stateChannel, wire.encode());
        sendCombatStats(player);
        // Notice channel already carries ATK; also send absolute yen so money
        // still updates if state_s2c is dropped or not yet registered.
        sendPluginBytes(
                player,
                noticeChannel,
                NoticeS2C.plain("balance_abs", Long.toString(balanceMinor)).encode());
        sendEquipPanel(player);
    }

    /** Sends only when a cached value exists, otherwise waits for the async fetch. */
    private void sendToAfterFetch(Player player) {
        CachedBalance cached = ensureBalance(player);
        if (cached != null && !cached.loading()) {
            sendTo(player);
        }
    }

    /**
     * Returns the cached balance, starting at most one async refresh. The HUD
     * tick never waits on SQLite; a transaction's commit listener calls
     * {@link #refresh(PlayerId)} to invalidate immediately.
     */
    private CachedBalance ensureBalance(Player player) {
        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        CachedBalance current = balanceCache.get(uuid);
        if (current != null
                && (current.loading() || now - current.fetchedAtMs() < balanceCacheMs)) {
            return current;
        }
        long fallback = current == null ? lastBalanceMinor.getOrDefault(uuid, 0L) : current.minor();
        boolean[] started = {false};
        CachedBalance selected =
                balanceCache.compute(
                        uuid,
                        (id, existing) -> {
                            long at = System.currentTimeMillis();
                            if (existing != null
                                    && (existing.loading()
                                            || at - existing.fetchedAtMs() < balanceCacheMs)) {
                                return existing;
                            }
                            started[0] = true;
                            return new CachedBalance(fallback, at, true);
                        });
        if (started[0]) {
            fetchBalanceAsync(player.getUniqueId());
        }
        return selected;
    }

    private void fetchBalanceAsync(UUID uuid) {
        CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                CurrencyService.BalanceResult result =
                                        currencyService.getBalance(
                                                new CurrencyService.BalanceRequest(
                                                        new PlayerId(uuid.toString()),
                                                        new CurrencyId(currencyIdValue),
                                                        controlContext));
                                return result.balance()
                                        .map(m -> m.amountMinor())
                                        .orElse(null);
                            } catch (RuntimeException ex) {
                                plugin.getLogger()
                                        .log(Level.FINE, "HUD balance fetch failed", ex);
                                return null;
                            }
                        })
                .whenComplete(
                        (balance, error) -> {
                            if (!plugin.isEnabled()) {
                                return;
                            }
                            long value =
                                    balance == null
                                            ? lastBalanceMinor.getOrDefault(uuid, 0L)
                                            : balance;
                            balanceCache.put(
                                    uuid,
                                    new CachedBalance(
                                            value, System.currentTimeMillis(), false));
                            Bukkit.getScheduler()
                                    .runTask(
                                            plugin,
                                            () -> {
                                                Player player = Bukkit.getPlayer(uuid);
                                                if (player == null) {
                                                    balanceCache.remove(uuid);
                                                    return;
                                                }
                                                sendTo(player);
                                            });
                        });
    }

    public void recordOutgoingHit(Player player, DamageNumbers.Hit hit) {
        lastOutgoingHit.put(player.getUniqueId(), hit);
        sendPluginBytes(
                player, noticeChannel, NoticeS2C.plain("damage_dealt", DamageNumbers.wire(hit)).encode());
    }

    public void sendEquipPanel(Player player) {
        try {
            DamageNumbers.Hit hit = lastOutgoingHit.get(player.getUniqueId());
            EquipEnchantSummary.LastHit last =
                    hit == null
                            ? null
                            : new EquipEnchantSummary.LastHit(hit.amount(), hit.crit(), hit.fatal());
            String body = EquipEnchantSummary.format(player, last);
            if (body.equals(lastEquipPanel.get(player.getUniqueId()))) {
                return;
            }
            lastEquipPanel.put(player.getUniqueId(), body);
            sendPluginBytes(
                    player, noticeChannel, NoticeS2C.plain("equip_enchants", body).encode());
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "equip panel skipped for " + player.getName(), ex);
        }
    }

    private void sendCombatStats(Player player) {
        if (Boolean.TRUE.equals(statsHidden.get(player.getUniqueId()))) {
            return;
        }
        try {
            String line = CombatStats.formatLine(CombatStats.snapshot(player));
            sendPluginBytes(player, noticeChannel, NoticeS2C.plain("combat_stats", line).encode());
            if (!hasCompanionHud(player)) {
                Long minor = lastBalanceMinor.get(player.getUniqueId());
                String prefix = minor == null ? "" : ("¥" + formatSidebarLine(minor, currencyScale) + "  ");
                player.sendActionBar(
                        net.kyori.adventure.text.Component.text(
                                prefix + line, net.kyori.adventure.text.format.NamedTextColor.AQUA));
            }
        } catch (NoClassDefFoundError | RuntimeException ex) {
            plugin.getLogger().log(Level.FINE, "combat stats skipped for " + player.getName(), ex);
        }
    }

    boolean hasCompanionHud(Player player) {
        return hasCompanionHud(
                companionClients.contains(player.getUniqueId()), player.getListeningPluginChannels());
    }

    static boolean hasCompanionHud(boolean announced, Iterable<String> listening) {
        if (announced) {
            return true;
        }
        for (String channel : listening) {
            if ("fugu:state_s2c".equalsIgnoreCase(channel)
                    || "fugu:notice_s2c".equalsIgnoreCase(channel)
                    || "fugu:hello_c2s".equalsIgnoreCase(channel)) {
                return true;
            }
        }
        return false;
    }

    private void openHudChannels(Player player) {
        addListeningChannel(player, stateChannel);
        addListeningChannel(player, noticeChannel);
    }

    private void addListeningChannel(Player player, String channel) {
        try {
            player.getClass().getMethod("addChannel", String.class).invoke(player, channel);
        } catch (ReflectiveOperationException ex) {
            plugin.getLogger().log(Level.FINE, "HUD addChannel missing for " + channel, ex);
        }
    }

    private void sendBalanceDelta(Player player, long deltaMinor) {
        if (deltaMinor == 0L) {
            return;
        }
        NoticeS2C notice = NoticeS2C.balanceDelta("", currencyIdValue, deltaMinor);
        sendPluginBytes(player, noticeChannel, notice.encode());
    }

    private void sendPluginBytes(Player player, String channel, byte[] payload) {
        try {
            player.sendPluginMessage(plugin, channel, payload);
            return;
        } catch (RuntimeException first) {
            if (!companionClients.contains(player.getUniqueId())) {
                plugin.getLogger().log(Level.FINE, "HUD plugin message skipped channel=" + channel, first);
                return;
            }
            openHudChannels(player);
            try {
                player.sendPluginMessage(plugin, channel, payload);
            } catch (RuntimeException retry) {
                plugin.getLogger().log(Level.FINE, "HUD plugin message retry skipped channel=" + channel, retry);
            }
        }
    }

    static String formatSidebarLine(long balanceMinor, int scale) {
        int digits = Math.max(0, Math.min(6, scale));
        String major = MoneyFormatter.formatMajorExact(balanceMinor, digits);
        String[] parts = major.split("\\.", 2);
        String grouped = groupIntegerPart(parts[0]);
        String decimals = parts.length > 1 ? parts[1] : "";
        return decimals.isEmpty() ? grouped : grouped + "." + decimals;
    }

    private static String groupIntegerPart(String intPart) {
        boolean negative = intPart.startsWith("-");
        String digits = negative ? intPart.substring(1) : intPart;
        StringBuilder sb = new StringBuilder();
        int len = digits.length();
        for (int i = 0; i < len; i++) {
            if (i > 0 && (len - i) % 3 == 0) {
                sb.append(',');
            }
            sb.append(digits.charAt(i));
        }
        return negative ? "-" + sb : sb.toString();
    }

    private StateS2C maskPerformance(Player player, StateS2C state) {
        if (player.isOp()) {
            return state;
        }
        return new StateS2C(
                state.sequence(),
                -1.0d,
                -1.0d,
                state.currencyId(),
                state.balanceMinor(),
                state.amountContractVersion(),
                state.displayMetadataVersion());
    }
}
