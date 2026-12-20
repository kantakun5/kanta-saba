package dev.fugu.hub;

import dev.fugu.api.companion.CompanionSessionService;
import dev.fugu.api.hub.HubPanelRequest;
import dev.fugu.api.hub.HubPanelView;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * Companion hub transport: {@code fugu:hub_c2s} / {@code fugu:hub_s2c}.
 *
 * <p>Fail-closed rules: raid worlds reject every request, the client can only submit an entry id
 * (never a command), entry ids are re-validated against the server catalogue and visibility rules,
 * and each request type has a per-player cooldown.
 */
public final class HubChannelHandler implements PluginMessageListener, Listener {
    public static final String CHANNEL_C2S = "fugu:hub_c2s";
    public static final String CHANNEL_S2C = "fugu:hub_s2c";

    private static final long OPEN_GAP_MS = 150L;
    private static final long REFRESH_GAP_MS = 500L;
    private static final long EXECUTE_GAP_MS = 250L;
    private static final long INSPECT_GAP_MS = 100L;
    private static final long PANEL_ACTION_GAP_MS = 250L;

    private final JavaPlugin plugin;
    private final HubDashboardService dashboard;
    private final HubPanelService panelService;

    private static final Pattern CLIENT_VERSION_PATTERN =
            Pattern.compile("\"clientVersion\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"");

    /**
     * Client versions considered Companion-compatible for B-302 session verification (patrol A
     * P1-1): {@code "1"} is the {@code HubProtocolClient.encodeHello()} default and {@code
     * "0.1.6-S9"} is the current Fugu Companion mod version ({@code fugu-companion-fabric}
     * build version). Update this set when the Companion mod version bumps. A HELLO is recorded
     * either way (hub protocol behaviour is unchanged), but a missing/unknown version records an
     * incompatible session whose generation never verifies.
     */
    public static final Set<String> COMPATIBLE_CLIENT_VERSIONS = Set.of("1", "0.1.6-S9");

    /** True only for a non-null client version in {@link #COMPATIBLE_CLIENT_VERSIONS}. */
    static boolean isCompatibleClientVersion(String clientVersion) {
        return clientVersion != null && COMPATIBLE_CLIENT_VERSIONS.contains(clientVersion);
    }

    private final Set<UUID> hubClients = ConcurrentHashMap.newKeySet();
    /**
     * B-302 current-session ledger. Injected (or resolved from the FuguCore registration) when
     * available; otherwise a handler-local fallback records HELLOs so session generations still
     * advance. Recording never changes the existing HELLO accept/ack behaviour.
     */
    private volatile CompanionSessionService companionSessionService;

    private final CompanionSessionService.InMemory fallbackCompanionSessions =
            new CompanionSessionService.InMemory();
    private final ConcurrentHashMap<UUID, Long> openTimes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> refreshTimes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> executeTimes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> inspectTimes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> panelActionTimes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, AtomicLong> requestSequences = new ConcurrentHashMap<>();
    private boolean registered;

    public HubChannelHandler(JavaPlugin plugin, HubDashboardService dashboard) {
        this(plugin, dashboard, plugin == null ? null : new HubPanelService(plugin));
    }

    public HubChannelHandler(
            JavaPlugin plugin, HubDashboardService dashboard, HubPanelService panelService) {
        this.plugin = plugin;
        this.dashboard = dashboard;
        this.panelService = panelService;
    }

    public void register() {
        if (registered) {
            return;
        }
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL_S2C);
        Bukkit.getMessenger().registerIncomingPluginChannel(plugin, CHANNEL_C2S, this);
        registered = true;
    }

    public void close() {
        if (registered) {
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(plugin, CHANNEL_S2C);
            Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, CHANNEL_C2S, this);
            registered = false;
        }
        hubClients.clear();
        fallbackCompanionSessions.clear();
        openTimes.clear();
        refreshTimes.clear();
        executeTimes.clear();
        inspectTimes.clear();
        panelActionTimes.clear();
        requestSequences.clear();
    }

    public boolean isHubClient(UUID playerId) {
        return playerId != null && hubClients.contains(playerId);
    }

    /** Injects the Core-owned session ledger (tests / explicit wiring); {@code null} clears it. */
    public void setCompanionSessionService(CompanionSessionService service) {
        this.companionSessionService = service;
    }

    /** The session ledger HELLOs are recorded into (injected, service-registered, or fallback). */
    public CompanionSessionService getCompanionSessionService() {
        return companionSessions();
    }

    private CompanionSessionService companionSessions() {
        CompanionSessionService injected = companionSessionService;
        if (injected != null) {
            return injected;
        }
        try {
            var registration =
                    plugin == null
                            ? null
                            : plugin.getServer()
                                    .getServicesManager()
                                    .getRegistration(CompanionSessionService.class);
            if (registration != null && registration.getProvider() != null) {
                return registration.getProvider();
            }
        } catch (RuntimeException ignored) {
            // No server/services available (unit tests, shutdown): use the local fallback.
        }
        return fallbackCompanionSessions;
    }

    private void recordCompanionHello(UUID playerId, byte[] message) {
        try {
            // The HELLO reaches this point only after HubWireCodec validated wire version v=1
            // and the fixed HELLO key set, so compatibility additionally requires a known
            // clientVersion (B-302 patrol A P1-1). The client kind is fixed by the
            // fugu:hub_c2s channel itself; the payload carries no kind field to verify.
            String clientVersion = extractClientVersion(message);
            companionSessions()
                    .recordHello(
                            playerId,
                            CompanionSessionService.CLIENT_KIND_HUB,
                            clientVersion,
                            System.currentTimeMillis(),
                            isCompatibleClientVersion(clientVersion));
        } catch (RuntimeException ex) {
            if (plugin != null) {
                plugin.getLogger().warning("companion session recording failed: " + ex.getMessage());
            }
        }
    }

    /**
     * Best-effort {@code clientVersion} extraction from an already codec-validated HELLO payload.
     * The wire codec intentionally carries no client version in {@code Inbound}; this metadata
     * read never affects accept/reject decisions. Returns {@code null} when absent or malformed.
     */
    static String extractClientVersion(byte[] message) {
        if (message == null || message.length == 0) {
            return null;
        }
        String text = new String(message, StandardCharsets.UTF_8);
        Matcher matcher = CLIENT_VERSION_PATTERN.matcher(text);
        if (!matcher.find()) {
            return null;
        }
        String raw = matcher.group(1);
        StringBuilder out = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < raw.length()) {
                char next = raw.charAt(++i);
                switch (next) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    default -> {
                        return null;
                    }
                }
            } else {
                out.append(c);
            }
        }
        String version = out.toString();
        if (version.isBlank() || version.length() > 64) {
            return null;
        }
        for (int i = 0; i < version.length(); i++) {
            if (Character.isISOControl(version.charAt(i))) {
                return null;
            }
        }
        return version;
    }

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!CHANNEL_C2S.equals(channel) || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.hub.use")) {
            return;
        }
        HubWireCodec.Inbound inbound = HubWireCodec.decodeC2S(message);
        if (inbound == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
            if (shouldNotifyRaidDenied(inbound.type(), playerId)) {
                player.sendMessage(Component.text(HubSecurity.RAID_DENIED, NamedTextColor.RED));
            }
            return;
        }
        switch (inbound.type()) {
            case HELLO -> {
                hubClients.add(playerId);
                recordCompanionHello(playerId, message);
                send(player, HubWireCodec.helloAck());
            }
            case OPEN_REQUEST -> {
                if (allow(openTimes, playerId, OPEN_GAP_MS)) {
                    sendOpenMenu(player, HubCatalog.HOME);
                }
            }
            case REFRESH_REQUEST -> {
                if (allow(refreshTimes, playerId, REFRESH_GAP_MS)) {
                    if (dashboard != null) {
                        dashboard.invalidateForRefresh(playerId);
                    }
                    sendStateUpdate(player);
                }
            }
            case EXECUTE -> {
                if (allow(executeTimes, playerId, EXECUTE_GAP_MS)) {
                    execute(player, inbound.id());
                }
            }
            case INSPECT -> {
                if (allow(inspectTimes, playerId, INSPECT_GAP_MS)) {
                    handlePanel(player, inbound.id(), null, "");
                }
            }
            case PANEL_ACTION -> {
                if (allow(panelActionTimes, playerId, PANEL_ACTION_GAP_MS)) {
                    handlePanel(player, inbound.id(), inbound.action(), inbound.input());
                }
            }
        }
    }

    static boolean isRaidDeniedNotifiable(HubWireCodec.InboundType type) {
        return type == HubWireCodec.InboundType.OPEN_REQUEST
                || type == HubWireCodec.InboundType.EXECUTE
                || type == HubWireCodec.InboundType.PANEL_ACTION;
    }

    private boolean shouldNotifyRaidDenied(HubWireCodec.InboundType type, UUID playerId) {
        if (!isRaidDeniedNotifiable(type)) {
            return false;
        }
        return switch (type) {
            case OPEN_REQUEST -> allow(openTimes, playerId, OPEN_GAP_MS);
            case EXECUTE -> allow(executeTimes, playerId, EXECUTE_GAP_MS);
            case PANEL_ACTION -> allow(panelActionTimes, playerId, PANEL_ACTION_GAP_MS);
            case HELLO, REFRESH_REQUEST, INSPECT -> false;
        };
    }

    /** Builds and sends OPEN_MENU with only entries this player may currently use. */
    public void sendOpenMenu(Player player, String initialTab) {
        if (!registered || !plugin.isEnabled() || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.hub.use")) {
            return;
        }
        if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
            player.sendMessage(Component.text(HubSecurity.RAID_DENIED, NamedTextColor.RED));
            return;
        }
        HubDashboard dashboardSnapshot =
                dashboard == null
                        ? HubDashboard.unknown("オーバーワールド", Bukkit.getOnlinePlayers().size())
                        : dashboard.snapshot(player, () -> sendStateUpdate(player));
        List<HubCatalog.Entry> visible =
                HubCatalog.entries().stream().filter(entry -> HubGui.visible(player, entry)).toList();
        List<HubCategory> categories = filterCategoriesForVisible(visible);
        String safeInitialTab = safeInitialTab(initialTab, visible);
        byte[] payload =
                HubWireCodec.openMenu(
                        safeInitialTab,
                        dashboardSnapshot,
                        categories,
                        visible,
                        panelService == null ? entryId -> false : panelService::hasProvider);
        send(player, payload);
    }

    static List<HubCategory> filterCategoriesForVisible(List<HubCatalog.Entry> visible) {
        Set<String> visibleCategoryIds =
                visible == null
                        ? Set.of()
                        : visible.stream()
                                .map(HubCatalog.Entry::categoryId)
                                .collect(Collectors.toSet());
        return HubCatalog.categories().stream()
                .filter(cat -> !cat.opOnly() || visibleCategoryIds.contains(cat.id()))
                .toList();
    }

    static String safeInitialTab(String initialTab, List<HubCatalog.Entry> visible) {
        String normalized = HubGui.normalizeTab(initialTab);
        if (!HubCatalog.isOpCategory(normalized)) {
            return normalized;
        }
        boolean hasOp =
                visible != null
                        && visible.stream().anyMatch(e -> normalized.equals(e.categoryId()));
        return hasOp ? normalized : HubCatalog.HOME;
    }

    /** Pushes the current dashboard to the Companion. */
    public void sendStateUpdate(Player player) {
        if (!registered || !plugin.isEnabled() || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.hub.use")) {
            return;
        }
        if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
            return;
        }
        HubDashboard dashboardSnapshot =
                dashboard == null
                        ? HubDashboard.unknown("オーバーワールド", Bukkit.getOnlinePlayers().size())
                        : dashboard.snapshot(player, () -> sendStateUpdate(player));
        send(player, HubWireCodec.stateUpdate(dashboardSnapshot));
    }

    private void execute(Player player, String entryId) {
        if (!registered || !plugin.isEnabled()) {
            return;
        }
        Optional<HubCatalog.Entry> found = HubCatalog.byId(entryId);
        if (found.isEmpty()) {
            return;
        }
        HubCatalog.Entry entry = found.get();
        if (entry.command() == null || entry.command().isBlank()) {
            return;
        }
        if (!HubGui.visible(player, entry)) {
            return;
        }
        Bukkit.getScheduler()
                .runTask(
                        plugin,
                        () -> {
                            if (!registered || !plugin.isEnabled() || !player.isOnline()) {
                                return;
                            }
                            if (!player.hasPermission("fugu.hub.use")) {
                                return;
                            }
                            if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
                                player.sendMessage(
                                        Component.text(HubSecurity.RAID_DENIED, NamedTextColor.RED));
                                return;
                            }
                            if (!HubGui.visible(player, entry)) {
                                return;
                            }
                            String commandToRun = HubGuiListener.effectiveCommand(entry);
                            if (!commandToRun.isBlank()) {
                                player.performCommand(commandToRun);
                            }
                        });
        UUID playerId = player.getUniqueId();
        boolean claim = "fugu_claim".equals(entry.id());
        boolean mailbox = claim || "fugu_mailbox".equals(entry.id());
        invalidateAfterExecute(playerId, mailbox, claim);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            if (registered && plugin.isEnabled() && player.isOnline()) {
                                invalidateAfterExecute(playerId, mailbox, claim);
                                sendStateUpdate(player);
                            }
                        },
                        10L);
        if (mailbox) {
            Bukkit.getScheduler()
                    .runTaskLater(
                            plugin,
                            () -> {
                                if (registered && plugin.isEnabled() && player.isOnline()) {
                                    invalidateAfterExecute(playerId, true, claim);
                                    sendStateUpdate(player);
                                }
                            },
                            30L);
        }
    }

    private void invalidateAfterExecute(UUID playerId, boolean mailbox, boolean claim) {
        if (dashboard == null) {
            return;
        }
        if (mailbox) {
            dashboard.invalidateMailbox(playerId);
        }
        if (claim) {
            dashboard.invalidateBalance(playerId);
        }
    }

    private void send(Player player, byte[] payload) {
        if (!registered || !plugin.isEnabled() || player == null || !player.isOnline()) {
            return;
        }
        if (payload == null) {
            plugin.getLogger().warning("hub payload exceeded " + HubWireCodec.MAX_S2C_BYTES + " bytes");
            return;
        }
        if (payload.length > HubWireCodec.MAX_S2C_BYTES) {
            plugin.getLogger().warning("hub payload rejected: " + payload.length + " bytes");
            return;
        }
        try {
            player.sendPluginMessage(plugin, CHANNEL_S2C, payload);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("hub send failed: " + ex.getMessage());
        }
    }

    private static boolean allow(
            ConcurrentHashMap<UUID, Long> times, UUID playerId, long gapMs) {
        long now = System.currentTimeMillis();
        Long previous = times.get(playerId);
        if (previous != null && now - previous < gapMs) {
            return false;
        }
        times.put(playerId, now);
        return true;
    }

    private void handlePanel(Player player, String entryId, String actionId, String input) {
        if (!registered || !plugin.isEnabled() || panelService == null) {
            return;
        }
        Optional<HubCatalog.Entry> found = HubCatalog.byId(entryId);
        if (found.isEmpty()) {
            return;
        }
        HubCatalog.Entry entry = found.get();
        if (!entry.keepOpen() || !HubGui.visible(player, entry)) {
            return;
        }
        boolean isAction = actionId != null;
        if (isAction && actionId.isBlank()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        long seq = nextRequestSeq(playerId);
        try {
            Bukkit.getScheduler()
                    .runTask(
                            plugin,
                            () -> {
                                if (!registered
                                        || !plugin.isEnabled()
                                        || !player.isOnline()
                                        || !player.hasPermission("fugu.hub.use")) {
                                    return;
                                }
                                if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
                                    if (isAction) {
                                        player.sendMessage(
                                                Component.text(
                                                        HubSecurity.RAID_DENIED,
                                                        NamedTextColor.RED));
                                    }
                                    return;
                                }
                                if (seq != currentRequestSeq(playerId)
                                        || !HubGui.visible(player, entry)) {
                                    return;
                                }
                                HubPanelRequest request =
                                        isAction
                                                ? HubPanelRequest.action(
                                                        playerId,
                                                        player.getName(),
                                                        entry.id(),
                                                        actionId,
                                                        input)
                                                : HubPanelRequest.inspect(
                                                        playerId, player.getName(), entry.id());
                                CompletableFuture<HubPanelView> future;
                                try {
                                    future =
                                            isAction
                                                    ? panelService.act(request)
                                                    : panelService.inspect(request);
                                } catch (RuntimeException ex) {
                                    sendPanelResult(
                                            player,
                                            entry,
                                            seq,
                                            isAction,
                                            HubPanelService.errorView(
                                                    entry.id(),
                                                    entry.title(),
                                                    entry.summary(),
                                                    ex));
                                    return;
                                }
                                if (future == null) {
                                    sendPanelResult(
                                            player,
                                            entry,
                                            seq,
                                            isAction,
                                            HubPanelService.errorView(
                                                    entry.id(),
                                                    entry.title(),
                                                    entry.summary(),
                                                    null));
                                    return;
                                }
                                future.whenComplete(
                                        (view, error) -> {
                                            if (!registered || !plugin.isEnabled()) {
                                                return;
                                            }
                                            HubPanelView safeView =
                                                    (error != null || view == null)
                                                            ? HubPanelService.errorView(
                                                                    entry.id(),
                                                                    entry.title(),
                                                                    entry.summary(),
                                                                    error)
                                                            : view;
                                            try {
                                                Bukkit.getScheduler()
                                                        .runTask(
                                                                plugin,
                                                                () ->
                                                                        sendPanelResult(
                                                                                player,
                                                                                entry,
                                                                                seq,
                                                                                isAction,
                                                                                safeView));
                                            } catch (RuntimeException ignored) {
                                                // Plugin disabling: drop callback.
                                            }
                                        });
                            });
        } catch (RuntimeException ignored) {
            // Plugin disabling: drop scheduled task.
        }
    }

    private void sendPanelResult(
            Player player,
            HubCatalog.Entry entry,
            long seq,
            boolean isAction,
            HubPanelView view) {
        if (!registered || !plugin.isEnabled() || player == null || !player.isOnline()) {
            return;
        }
        if (!player.hasPermission("fugu.hub.use")) {
            return;
        }
        if (HubSecurity.isRaidWorldName(player.getWorld().getName())) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (seq != currentRequestSeq(playerId)) {
            return;
        }
        if (!HubGui.visible(player, entry)) {
            return;
        }
        send(player, HubWireCodec.panelView(view));
        if (view != null && view.refreshDashboard()) {
            invalidateAfterExecute(playerId, true, true);
            sendStateUpdate(player);
            if (isAction) {
                try {
                    Bukkit.getScheduler()
                            .runTaskLater(
                                    plugin,
                                    () -> {
                                        if (registered
                                                && plugin.isEnabled()
                                                && player.isOnline()
                                                && !HubSecurity.isRaidWorldName(
                                                        player.getWorld().getName())) {
                                            invalidateAfterExecute(playerId, true, true);
                                            sendStateUpdate(player);
                                        }
                                    },
                                    10L);
                } catch (RuntimeException ignored) {
                    // Plugin disabling: skip follow-up.
                }
            }
        }
    }

    private long nextRequestSeq(UUID playerId) {
        return requestSequences
                .computeIfAbsent(playerId, ignored -> new AtomicLong())
                .incrementAndGet();
    }

    private long currentRequestSeq(UUID playerId) {
        AtomicLong seq = requestSequences.get(playerId);
        return seq == null ? 0L : seq.get();
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID playerId = event.getPlayer().getUniqueId();
        hubClients.remove(playerId);
        try {
            companionSessions().invalidate(playerId);
        } catch (RuntimeException ignored) {
            // Session revocation is best-effort on quit; hub state cleanup below always runs.
        }
        openTimes.remove(playerId);
        refreshTimes.remove(playerId);
        executeTimes.remove(playerId);
        inspectTimes.remove(playerId);
        panelActionTimes.remove(playerId);
        requestSequences.remove(playerId);
    }
}
